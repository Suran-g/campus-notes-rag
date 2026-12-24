/**
 * 文件作用：基于内存的固定窗口计数器，按「维度 + 操作类型」限制调用频率，覆盖 AI 对话、RAG 检索、
 * 重建索引与认证链路（登录/注册/验证码），并限制容器大小、清理过期窗口，避免无界内存增长。
 * 所属层次：基础设施（统一响应/异常处理/请求追踪/限流）
 * 代码逻辑：
 * 1. 内部枚举 Action 定义各操作阈值与窗口：AI_CHAT 每分钟 10 次、RAG_SEARCH 每分钟 30 次、
 *    RAG_REINDEX 每 5 分钟 1 次、LOGIN 每分钟 10 次（按 IP 的快桶）、LOGIN_NAME 每小时 50 次
 *    （按用户名的慢桶）、REGISTER 每小时 10 次、CAPTCHA 每分钟 30 次。
 * 2. tryAcquire 以「key:action.name()」为计数键：String 重载支持任意维度（用户名/IP），
 *    Long 重载委托给 String 版本，既有 AI/RAG 按 userId 计数的调用保持不变；isLimited 只查询当前
 *    是否已达上限、不推进计数，供“先验验证码、仅失败计入凭据次数”的登录流程使用。
 * 3. anyLimitedAndRecord 在同一把锁内对多个桶做复合判定与失败计数：任一桶已达上限即拒绝且不推进
 *    计数，否则按需对每个桶各记 1 次；登录流程用它把双桶判定与失败计数分别收进同一把锁，
 *    避免每个桶各自加锁导致的判定/计数交错（详见方法注释中剩余竞态的说明）。
 * 4. 使用访问顺序的 LinkedHashMap 保存窗口，容量上限 maxEntries（默认 10000），超出时淘汰最久未
 *    访问的条目，保证随机 key 泛滥时内存仍有界；按固定间隔惰性清理已过期窗口，避免每个请求都全表扫描。
 * 5. 窗口已过期（now - startMillis 达到窗口长度）则重置计数为 1 并放行；未过期且计数已达 limit 则
 *    拒绝；所有读写在同一把锁内完成，避免并发计数超发。
 * 6. 时钟由构造器注入（默认 Clock.systemUTC()），包级私有构造便于测试操控时间与容量；计数仅存本机内存，
 *    多实例部署不共享。
 */
package com.campus.notes.common;

import java.time.Clock;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Service;

@Service
public class RateLimitService {

    public enum Action {
        AI_CHAT(10, Duration.ofMinutes(1)),
        RAG_SEARCH(30, Duration.ofMinutes(1)),
        RAG_REINDEX(1, Duration.ofMinutes(5)),
        LOGIN(10, Duration.ofMinutes(1)),
        LOGIN_NAME(50, Duration.ofHours(1)),
        REGISTER(10, Duration.ofHours(1)),
        CAPTCHA(30, Duration.ofMinutes(1));

        private final int limit;
        private final long windowMillis;

        Action(int limit, Duration window) {
            this.limit = limit;
            this.windowMillis = window.toMillis();
        }

        int limit() {
            return limit;
        }

        long windowMillis() {
            return windowMillis;
        }
    }

    static final int DEFAULT_MAX_ENTRIES = 10_000;
    private static final long CLEANUP_INTERVAL_MILLIS = 60_000L;

    private final Map<String, Window> windows = new LinkedHashMap<>(16, 0.75f, true);
    private final Clock clock;
    private final int maxEntries;
    private long nextCleanupAtMillis = Long.MIN_VALUE;

    // 无参构造，IOC也会默认调用这个，默认使用 Clock.systemUTC()
    public RateLimitService() {
        this(Clock.systemUTC(), DEFAULT_MAX_ENTRIES);
    }

    // 留给同包下的单元测试调用的构造，可传入固定/可控 Clock
    RateLimitService(Clock clock) {
        this(clock, DEFAULT_MAX_ENTRIES);
    }

    // 测试用：可同时缩小容量上限，验证淘汰行为
    RateLimitService(Clock clock, int maxEntries) {
        this.clock = Objects.requireNonNull(clock, "clock");
        if (maxEntries < 1) {
            throw new IllegalArgumentException("maxEntries must be at least 1");
        }
        this.maxEntries = maxEntries;
    }

    /**
     * Fixed-window counter scoped to one dimension (username, IP or user id) and one action.
     *
     * @return true when the call is within the limit, false when it should be rejected
     */
    public synchronized boolean tryAcquire(String key, Action action) {
        long now = clock.millis();
        purgeExpiredIfNeeded(now);
        return recordOne(key, action, now);
    }

    /**
     * Checks whether the counter has already reached the limit without incrementing it.
     */
    public synchronized boolean isLimited(String key, Action action) {
        long now = clock.millis();
        purgeExpiredIfNeeded(now);
        return isLimited(key, action, now);
    }

    /**
     * 复合判定 + 计数：在同一个 synchronized 调用内检查所有桶；任一桶已达上限立即返回 true
     * （不推进任何计数）；否则当 record 为 true 时对每个桶各记 1 次失败并返回 false，record 为
     * false 时只做检查。登录流程用它把「双桶判定」与「失败计数」分别收进同一把锁，避免每个桶
     * 各自加锁导致的判定/计数交错。注意：检查（record=false）与失败计数（record=true）仍是两次
     * 独立的加锁调用，因为登录成功时不能推进任何计数，只能在校验凭据失败后补记；预存验证码后
     * 并发一批请求仍可能在首次失败落桶前全部通过检查，窗口内可轻微超发 —— 该竞态被认定为良性：
     * 每次失败仍会推进计数，IP 快桶足以压制持续喷发。
     */
    public synchronized boolean anyLimitedAndRecord(String[] keys, Action[] actions, boolean record) {
        Objects.requireNonNull(keys, "keys");
        Objects.requireNonNull(actions, "actions");
        if (keys.length != actions.length) {
            throw new IllegalArgumentException("keys and actions must have the same length");
        }
        long now = clock.millis();
        purgeExpiredIfNeeded(now);
        boolean limited = false;
        for (int i = 0; i < keys.length; i++) {
            if (isLimited(keys[i], actions[i], now)) {
                limited = true;
            }
        }
        if (limited || !record) {
            return limited;
        }
        for (int i = 0; i < keys.length; i++) {
            recordOne(keys[i], actions[i], now);
        }
        return false;
    }

    /**
     * Fixed-window counter scoped to one logged-in user id, kept for existing AI/RAG callers.
     */
    public boolean tryAcquire(Long userId, Action action) {
        return tryAcquire(String.valueOf(userId), action);
    }

    /**
     * Number of counters currently held in memory; exposed package-private for tests.
     */
    synchronized int trackedKeyCount() {
        return windows.size();
    }

    private boolean isLimited(String key, Action action, long now) {
        Window window = windows.get(key + ":" + action.name());
        return window != null
                && now - window.startMillis() < window.windowMillis()
                && window.count() >= action.limit();
    }

    private boolean recordOne(String key, Action action, long now) {
        String counterKey = key + ":" + action.name();
        Window window = windows.get(counterKey);
        if (window == null || now - window.startMillis() >= window.windowMillis()) {
            putBounded(counterKey, new Window(now, action.windowMillis(), 1));
            return true;
        }
        if (window.count() >= action.limit()) {
            return false;
        }
        putBounded(counterKey, new Window(window.startMillis(), window.windowMillis(), window.count() + 1));
        return true;
    }

    private void purgeExpiredIfNeeded(long now) {
        if (now < nextCleanupAtMillis) {
            return;
        }
        windows.entrySet().removeIf(entry ->
                now - entry.getValue().startMillis() >= entry.getValue().windowMillis());
        nextCleanupAtMillis = now + CLEANUP_INTERVAL_MILLIS;
    }

    private void putBounded(String key, Window window) {
        windows.put(key, window);
        while (windows.size() > maxEntries) {
            Iterator<String> iterator = windows.keySet().iterator();
            if (!iterator.hasNext()) {
                break;
            }
            iterator.next();
            iterator.remove();
        }
    }

    //record：不可变对象，包含窗口起点、窗口长度与计数；保存 windowMillis 以便清理时判断各自过期时间
    private record Window(long startMillis, long windowMillis, int count) {
    }
}
