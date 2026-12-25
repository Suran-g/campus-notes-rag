/**
 * 文件作用：ai_usage 表的数据访问入口，提供「插入即累加」的原子 upsert、计数查询与过期清理。
 * 所属层次：数据访问层（Mapper）
 * 代码逻辑：
 * 1. increment：INSERT ... ON DUPLICATE KEY UPDATE 原子地把 (user_id, usage_date) 行的
 *    request_count 加 1，行不存在则插入初始计数 1，并发安全由数据库唯一键 + 原子自增保证。
 * 2. decrement：把指定 (user_id, usage_date) 行的计数减 1，仅在超限回退时调用，使被拒绝的请求不占用配额。
 * 3. selectCount：查询当日已累计的调用次数；行不存在（从未调用过）视为 0。
 * 4. deleteBefore：删除早于指定日期的旧行，由 AiUsageService 每小时至多触发一次做机会式清理。
 */
package com.campus.notes.ai;

import java.time.LocalDate;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AiUsageMapper {

    @Insert("INSERT INTO ai_usage (user_id, usage_date, request_count) "
            + "VALUES (#{userId}, #{usageDate}, 1) "
            + "ON DUPLICATE KEY UPDATE request_count = request_count + 1")
    int increment(@Param("userId") long userId, @Param("usageDate") LocalDate usageDate);

    @Update("UPDATE ai_usage SET request_count = request_count - 1 "
            + "WHERE user_id = #{userId} AND usage_date = #{usageDate} AND request_count > 0")
    int decrement(@Param("userId") long userId, @Param("usageDate") LocalDate usageDate);

    @Select("SELECT request_count FROM ai_usage "
            + "WHERE user_id = #{userId} AND usage_date = #{usageDate}")
    Integer selectCount(@Param("userId") long userId, @Param("usageDate") LocalDate usageDate);

    @Delete("DELETE FROM ai_usage WHERE usage_date < #{before}")
    int deleteBefore(@Param("before") LocalDate before);
}
