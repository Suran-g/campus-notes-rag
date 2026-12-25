/**
 * 文件作用：用可控时钟验证 RateLimitService 在固定时间窗口内的限流判定，包括超限拒绝、维度与动作隔离、
 * 窗口过期后恢复，以及认证链路新增的字符串键（用户名/IP）与小时级注册窗口。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 注入 Clock.fixed(START, ZoneOffset.UTC) 构造 RateLimitService，固定当前时间使限流窗口判定可重复。
 * 2. 首个用例在配额为 1 时断言同一用户同一 Action 第二次调用返回 false，而不同用户或不同 Action 仍返回 true，验证按用户与动作分别计数。
 * 3. 第二个用例使用内部自定义 MutableClock 推进 5 分钟，断言窗口滑动（或重置）后同一 key 重新放行。
 * 4. 字符串键用例验证登录按用户名、验证码按 IP 分别计数互不干扰；注册用例验证 10 次/小时窗口到期后恢复；
 *    Long 重载用例验证与等值字符串键共用计数，既有 AI/RAG 调用语义不变。
 * 5. 容量/清理用例验证 maxEntries 限制、过期窗口惰性清理且区分各 Action 窗口长度；isLimited 用例验证查询不推进计数、过期后复位。
 * 6. 分区用例验证存储按 Action 隔离：验证码表被随机 key 刷满不会淘汰注册窗口；登录表满后新 key 被 fail-closed
 *    拒绝而已有窗口照常工作；各 Action 合计条目数有界。
 * 6. 内部静态类 MutableClock 继承 Clock，仅实现 getZone / withZone / instant，通过 advance 方法手动前移时间，避免测试中 sleep。
 */
package com.campus.notes.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import com.campus.notes.common.RateLimitService.Action;

class RateLimitServiceTest {

    private static final Instant START = Instant.parse("2026-11-30T00:00:00Z");

    @Test
    void deniesTheSecondCallWhenTheLimitIsOne() {
        RateLimitService limiter = new RateLimitService(Clock.fixed(START, ZoneOffset.UTC));

        assertThat(limiter.tryAcquire(1L, Action.RAG_REINDEX)).isTrue();
        assertThat(limiter.tryAcquire(1L, Action.RAG_REINDEX)).isFalse();

        assertThat(limiter.tryAcquire(2L, Action.RAG_REINDEX)).isTrue();
        assertThat(limiter.tryAcquire(1L, Action.AI_CHAT)).isTrue();
    }

    @Test
    void allowsAgainAfterTheWindowElapses() {
        MutableClock clock = new MutableClock(START);
        RateLimitService limiter = new RateLimitService(clock);

        assertThat(limiter.tryAcquire(1L, Action.RAG_REINDEX)).isTrue();
        assertThat(limiter.tryAcquire(1L, Action.RAG_REINDEX)).isFalse();

        clock.advance(Duration.ofMinutes(5));

        assertThat(limiter.tryAcquire(1L, Action.RAG_REINDEX)).isTrue();
    }

    @Test
    void countsStringKeysIndependently() {
        RateLimitService limiter = new RateLimitService(Clock.fixed(START, ZoneOffset.UTC));

        // LOGIN 配额是 10 次/分钟
        for (int i = 0; i < 10; i++) {
            assertThat(limiter.tryAcquire("login:alice", Action.LOGIN)).isTrue();
        }
        assertThat(limiter.tryAcquire("login:alice", Action.LOGIN)).isFalse();

        // 不同用户名 / 不同维度互不影响
        assertThat(limiter.tryAcquire("login:bob", Action.LOGIN)).isTrue();
        assertThat(limiter.tryAcquire("captcha:10.0.0.8", Action.CAPTCHA)).isTrue();
    }

    @Test
    void registerWindowLastsOneHour() {
        MutableClock clock = new MutableClock(START);
        RateLimitService limiter = new RateLimitService(clock);

        for (int i = 0; i < 10; i++) {
            assertThat(limiter.tryAcquire("register:10.0.0.8", Action.REGISTER)).isTrue();
        }
        assertThat(limiter.tryAcquire("register:10.0.0.8", Action.REGISTER)).isFalse();

        clock.advance(Duration.ofMinutes(61));

        assertThat(limiter.tryAcquire("register:10.0.0.8", Action.REGISTER)).isTrue();
    }

    @Test
    void longKeyOverloadSharesCounterWithStringKey() {
        RateLimitService limiter = new RateLimitService(Clock.fixed(START, ZoneOffset.UTC));

        assertThat(limiter.tryAcquire(1L, Action.RAG_REINDEX)).isTrue();
        // Long 重载与等值 String 键共用同一计数窗口，既有 AI/RAG 调用语义不变
        assertThat(limiter.tryAcquire("1", Action.RAG_REINDEX)).isFalse();
    }

    @Test
    void boundsMapSizeAndPurgesExpiredKeys() {
        MutableClock clock = new MutableClock(START);
        RateLimitService limiter = new RateLimitService(clock, 3);

        for (int i = 0; i < 5; i++) {
            assertThat(limiter.tryAcquire("random:" + i, Action.RAG_SEARCH)).isTrue();
        }
        assertThat(limiter.trackedKeyCount()).isEqualTo(3);

        clock.advance(Duration.ofMinutes(2));
        assertThat(limiter.tryAcquire("after-cleanup", Action.RAG_SEARCH)).isTrue();
        assertThat(limiter.trackedKeyCount()).isEqualTo(1);
    }

    @Test
    void cleanupRespectsPerActionWindowLength() {
        MutableClock clock = new MutableClock(START);
        RateLimitService limiter = new RateLimitService(clock, 10);

        limiter.tryAcquire("register:1.2.3.4", Action.REGISTER);
        limiter.tryAcquire("login:ip:1.2.3.4", Action.LOGIN);
        clock.advance(Duration.ofMinutes(2));
        limiter.tryAcquire("captcha:1.2.3.4", Action.CAPTCHA);

        // 登录窗口 1 分钟已过期被清理；注册窗口 1 小时仍保留
        assertThat(limiter.trackedKeyCount()).isEqualTo(2);
    }

    @Test
    void isLimitedChecksWithoutIncrementingAndResetsAfterWindow() {
        MutableClock clock = new MutableClock(START);
        RateLimitService limiter = new RateLimitService(clock);

        for (int i = 0; i < 10; i++) {
            assertThat(limiter.tryAcquire("login:ip:1.2.3.4", Action.LOGIN)).isTrue();
        }
        assertThat(limiter.isLimited("login:ip:1.2.3.4", Action.LOGIN)).isTrue();
        assertThat(limiter.isLimited("login:ip:1.2.3.5", Action.LOGIN)).isFalse();
        // 查询不会额外推进计数（仍保持 10 次）
        assertThat(limiter.tryAcquire("login:ip:1.2.3.4", Action.LOGIN)).isFalse();

        clock.advance(Duration.ofMinutes(2));
        assertThat(limiter.isLimited("login:ip:1.2.3.4", Action.LOGIN)).isFalse();
        assertThat(limiter.tryAcquire("login:ip:1.2.3.4", Action.LOGIN)).isTrue();
    }

    @Test
    void fullCaptchaStoreDoesNotEvictRegisterWindows() {
        RateLimitService limiter = new RateLimitService(Clock.fixed(START, ZoneOffset.UTC), 100);

        assertThat(limiter.tryAcquire("register:198.51.100.8", Action.REGISTER)).isTrue();
        for (int i = 0; i < 500; i++) {
            assertThat(limiter.tryAcquire("captcha:10.0." + i / 250 + "." + i, Action.CAPTCHA)).isTrue();
        }
        assertThat(limiter.trackedKeyCount(Action.CAPTCHA)).isEqualTo(100);

        // 注册窗口未被验证码洪泛挤掉：10 次后仍应拒绝
        for (int i = 0; i < 9; i++) {
            assertThat(limiter.tryAcquire("register:198.51.100.8", Action.REGISTER)).isTrue();
        }
        assertThat(limiter.tryAcquire("register:198.51.100.8", Action.REGISTER)).isFalse();
    }

    @Test
    void fullLoginStoreRejectsNewKeysWithoutEvictingExistingWindows() {
        RateLimitService limiter = new RateLimitService(Clock.fixed(START, ZoneOffset.UTC), 3);

        assertThat(limiter.tryAcquire("login:ip:10.0.0.1", Action.LOGIN)).isTrue();
        assertThat(limiter.tryAcquire("login:ip:10.0.0.2", Action.LOGIN)).isTrue();
        assertThat(limiter.tryAcquire("login:ip:10.0.0.3", Action.LOGIN)).isTrue();
        assertThat(limiter.trackedKeyCount(Action.LOGIN)).isEqualTo(3);

        // 表满：新 key 不被记录，直接按超限处理（fail-closed）
        assertThat(limiter.tryAcquire("login:ip:10.0.0.4", Action.LOGIN)).isFalse();
        assertThat(limiter.isLimited("login:ip:10.0.0.4", Action.LOGIN)).isTrue();
        assertThat(limiter.trackedKeyCount(Action.LOGIN)).isEqualTo(3);

        // 已有窗口照常工作：最久未访问的 10.0.0.1 没有被淘汰，其余额度仍可用
        for (int i = 0; i < 9; i++) {
            assertThat(limiter.tryAcquire("login:ip:10.0.0.1", Action.LOGIN)).isTrue();
        }
        assertThat(limiter.tryAcquire("login:ip:10.0.0.1", Action.LOGIN)).isFalse();
        assertThat(limiter.isLimited("login:ip:10.0.0.1", Action.LOGIN)).isTrue();
        assertThat(limiter.tryAcquire("login:ip:10.0.0.2", Action.LOGIN)).isTrue();
    }

    @Test
    void lruActionsStillEvictWhenTheirStoreIsFull() {
        RateLimitService limiter = new RateLimitService(Clock.fixed(START, ZoneOffset.UTC), 2);

        assertThat(limiter.tryAcquire("captcha:10.0.0.1", Action.CAPTCHA)).isTrue();
        assertThat(limiter.tryAcquire("captcha:10.0.0.2", Action.CAPTCHA)).isTrue();
        assertThat(limiter.tryAcquire("captcha:10.0.0.3", Action.CAPTCHA)).isTrue();

        // 最久未访问的 10.0.0.1 被淘汰，而不是拒绝新 key
        assertThat(limiter.isLimited("captcha:10.0.0.3", Action.CAPTCHA)).isFalse();
        assertThat(limiter.isLimited("captcha:10.0.0.1", Action.CAPTCHA)).isFalse();
        assertThat(limiter.trackedKeyCount(Action.CAPTCHA)).isEqualTo(2);
    }

    @Test
    void totalEntriesStayBoundedAcrossActions() {
        RateLimitService limiter = new RateLimitService(Clock.fixed(START, ZoneOffset.UTC), 50);

        for (int i = 0; i < 200; i++) {
            String key = "key:" + i;
            limiter.tryAcquire(key, Action.CAPTCHA);
            limiter.tryAcquire(key, Action.AI_CHAT);
            limiter.tryAcquire(key, Action.RAG_SEARCH);
            limiter.tryAcquire(key, Action.RAG_REINDEX);
            limiter.tryAcquire(key, Action.LOGIN);
            limiter.tryAcquire(key, Action.REGISTER);
        }

        // 每个分区最多 maxEntries 条，合计最多 Action 数 × maxEntries
        assertThat(limiter.trackedKeyCount()).isEqualTo(Action.values().length * 50);
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
