/**
 * 文件作用：按「每用户每日 + 全站每日」两层配额限制 AI 问答调用量，计数落库以跨重启生效。
 * 所属层次：业务逻辑层（Service）
 * 代码逻辑：
 * 1. tryRecord 先把用户行与 GLOBAL 行（user_id = 0）各原子累加 1，再读取两边计数；任一侧超过
 *    ai.daily-user-limit / ai.daily-global-limit（0 = 不限制）时把两侧各回退 1 并拒绝该请求。
 *    并发下可能短暂少量超发（检查与累加非同一原子操作），按约几个请求的误差可接受。
 * 2. 计数存在共享数据库 ai_usage 表中，应用重启后配额不丢失；单库部署的多实例也共享同一计数。
 * 3. 配额在请求进入时即被消耗：即使后续模型调用失败，当日额度也已被计入（防止失败重试绕过预算）。
 * 4. 机会式清理：每小时至多一次删除 7 天前的旧行，避免表无限增长；用 volatile 时间戳做廉价防抖。
 */
package com.campus.notes.ai;

import java.time.Clock;
import java.time.LocalDate;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class AiUsageService {

    /** ai_usage 中 user_id = 0 的特殊行表示全站 GLOBAL 计数器。 */
    static final long GLOBAL_USER_ID = 0L;

    private static final int CLEANUP_INTERVAL_HOURS = 1;
    private static final int KEEP_DAYS = 7;

    private final AiUsageMapper usageMapper;
    private final AiProperties properties;
    private final Clock clock;
    /** 上次清理所在的小时序号（epoch hour），用于「每小时至多清理一次」的廉价守卫。 */
    private volatile long lastCleanupEpochHour = -1;

    @Autowired
    public AiUsageService(AiUsageMapper usageMapper, AiProperties properties) {
        this(usageMapper, properties, Clock.systemDefaultZone());
    }

    AiUsageService(AiUsageMapper usageMapper, AiProperties properties, Clock clock) {
        this.usageMapper = usageMapper;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * 记录一次调用并判断配额。
     *
     * @return true 表示本次调用在用户与全站两层配额之内；false 表示超出配额（计数已回退），
     *         调用方应返回 TOO_MANY_REQUESTS
     */
    public boolean tryRecord(Long userId, LocalDate today) {
        cleanupIfDue(today);
        usageMapper.increment(userId, today);
        usageMapper.increment(GLOBAL_USER_ID, today);

        int userLimit = properties.getDailyUserLimit();
        int globalLimit = properties.getDailyGlobalLimit();
        int userCount = countOrZero(userId, today);
        int globalCount = countOrZero(GLOBAL_USER_ID, today);

        boolean overUser = userLimit > 0 && userCount > userLimit;
        boolean overGlobal = globalLimit > 0 && globalCount > globalLimit;
        if (overUser || overGlobal) {
            // 回退两侧计数，让被拒绝的请求不占用当日额度
            usageMapper.decrement(userId, today);
            usageMapper.decrement(GLOBAL_USER_ID, today);
            return false;
        }
        return true;
    }

    /** 超出的是哪一层配额，供 Controller 返回更具体的提示信息。 */
    public enum QuotaKind {
        /** 单用户当日额度用尽 */
        USER,
        /** 全站当日额度用尽 */
        GLOBAL
    }

    /**
     * 判断指定用户的当日计数是否已超过用户层配额（只读，不推进计数）。
     * 仅在 tryRecord 返回 false 后调用，用于区分“用户额度用尽”与“全站额度用尽”。
     */
    public QuotaKind exceededKind(Long userId, LocalDate today) {
        int userLimit = properties.getDailyUserLimit();
        boolean overUser = userLimit > 0 && countOrZero(userId, today) > userLimit;
        return overUser ? QuotaKind.USER : QuotaKind.GLOBAL;
    }

    private int countOrZero(long userId, LocalDate today) {
        Integer count = usageMapper.selectCount(userId, today);
        return count == null ? 0 : count;
    }

    private void cleanupIfDue(LocalDate today) {
        long epochHour = clock.instant().getEpochSecond() / 3600;
        long last = lastCleanupEpochHour;
        if (epochHour != last && lastCleanupEpochHourCompareAndSet(last, epochHour)) {
            usageMapper.deleteBefore(today.minusDays(KEEP_DAYS));
        }
    }

    private synchronized boolean lastCleanupEpochHourCompareAndSet(long expect, long update) {
        if (lastCleanupEpochHour != expect) {
            return false;
        }
        lastCleanupEpochHour = update;
        return true;
    }
}
