/**
 * 文件作用：以 @SpringBootTest 集成测试验证 AiUsageService 的落库计数、累加、两层配额拒绝、回退、
 * 0 = 不限制与机会式清理（全部走真实 MySQL）。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 类级 @Transactional 保证每个测试结束后回滚，不污染测试库。
 * 2. insertAndIncrement：首次 tryRecord 后 (user, today) 行计数为 1，再记一次为 2，GLOBAL 行同步累加。
 * 3. userLimitDenied：daily-user-limit=2 时第 3 次被拒，且两侧计数都被回退到 2。
 * 4. globalLimitDenied：daily-global-limit=1 时第 2 次被拒。
 * 5. zeroMeansUnlimited：两层 limit 均为 0 时多次记录全部放行。
 * 6. cleanupRemovesOldRows：手工插入 8 天前的旧行并触发清理（把内部时间戳拨到新的一小时），断言行被删除。
 */
package com.campus.notes.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class AiUsageServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 24);

    @Autowired
    AiUsageMapper usageMapper;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void insertAndIncrementCounts() {
        AiProperties properties = new AiProperties();
        AiUsageService service = new AiUsageService(usageMapper, properties, Clock.systemUTC());

        assertThat(service.tryRecord(7L, TODAY)).isTrue();
        assertThat(service.tryRecord(7L, TODAY)).isTrue();

        assertThat(usageMapper.selectCount(7L, TODAY)).isEqualTo(2);
        assertThat(usageMapper.selectCount(AiUsageService.GLOBAL_USER_ID, TODAY)).isEqualTo(2);
    }

    @Test
    void userLimitDeniedAndRolledBack() {
        AiProperties properties = new AiProperties();
        properties.setDailyUserLimit(2);
        AiUsageService service = new AiUsageService(usageMapper, properties, Clock.systemUTC());

        assertThat(service.tryRecord(7L, TODAY)).isTrue();
        assertThat(service.tryRecord(7L, TODAY)).isTrue();
        assertThat(service.tryRecord(7L, TODAY)).isFalse();

        // 被拒绝的请求不占用额度：两侧都回到 2
        assertThat(usageMapper.selectCount(7L, TODAY)).isEqualTo(2);
        assertThat(usageMapper.selectCount(AiUsageService.GLOBAL_USER_ID, TODAY)).isEqualTo(2);
    }

    @Test
    void globalLimitDenied() {
        AiProperties properties = new AiProperties();
        properties.setDailyGlobalLimit(1);
        AiUsageService service = new AiUsageService(usageMapper, properties, Clock.systemUTC());

        assertThat(service.tryRecord(7L, TODAY)).isTrue();
        assertThat(service.tryRecord(8L, TODAY)).isFalse();
        assertThat(usageMapper.selectCount(8L, TODAY)).isEqualTo(0);
        assertThat(usageMapper.selectCount(AiUsageService.GLOBAL_USER_ID, TODAY)).isEqualTo(1);
    }

    @Test
    void zeroLimitMeansUnlimited() {
        AiProperties properties = new AiProperties();
        properties.setDailyUserLimit(0);
        properties.setDailyGlobalLimit(0);
        AiUsageService service = new AiUsageService(usageMapper, properties, Clock.systemUTC());

        for (int i = 0; i < 5; i++) {
            assertThat(service.tryRecord(7L, TODAY)).isTrue();
        }
        assertThat(usageMapper.selectCount(7L, TODAY)).isEqualTo(5);
    }

    @Test
    void cleanupRemovesRowsOlderThanSevenDays() {
        AiProperties properties = new AiProperties();
        // 用固定在“今天”的时钟构造服务
        Clock fixed = Clock.fixed(Instant.parse("2026-12-24T10:00:00Z"), ZoneId.of("UTC"));
        AiUsageService service = new AiUsageService(usageMapper, properties, fixed);

        jdbcTemplate.update(
                "INSERT INTO ai_usage (user_id, usage_date, request_count) VALUES (?, ?, ?)",
                7L, LocalDate.parse("2026-12-15"), 9);
        jdbcTemplate.update(
                "INSERT INTO ai_usage (user_id, usage_date, request_count) VALUES (?, ?, ?)",
                7L, TODAY, 3);

        // 首次调用即触发清理（守卫时间戳初始为 -1），7 天前的旧行被删除，今日行保留并累加两次
        service.tryRecord(7L, TODAY);
        AiUsageService nextHourService = new AiUsageService(usageMapper, properties,
                Clock.fixed(Instant.parse("2026-12-24T11:30:00Z"), ZoneId.of("UTC")));
        nextHourService.tryRecord(7L, TODAY);

        Integer oldCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ai_usage WHERE usage_date = ?",
                Integer.class, LocalDate.parse("2026-12-15"));
        assertThat(oldCount).isZero();
        assertThat(usageMapper.selectCount(7L, TODAY)).isEqualTo(5);
    }
}
