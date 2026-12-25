/**
 * 文件作用：file_asset 表的 MyBatis-Plus 数据访问入口，提供文件元数据的增删查能力。
 * 所属层次：数据访问层（Mapper）
 * 代码逻辑：
 * 1. 继承 BaseMapper<FileAsset>，直接获得 selectList、selectOne、insert、delete 等通用 CRUD 方法，无需手写 SQL。
 * 2. 标注 @Mapper 交由 MyBatis 扫描注册为 Spring Bean，供 FileStorageService 构造注入。
 * 3. 实际调用方用 LambdaQueryWrapper 按 userId 做归属过滤，按 sortOrder 升序、fileId 倒序排序，并在删除时附加 fileId + userId 双条件防止越权。
 * 4. lockUser 在事务内对 user 行加 FOR UPDATE，用于把同一用户的并发上传在配额校验处串行化（见 FileStorageService.upload）。
 */
package com.campus.notes.file;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface FileAssetMapper extends BaseMapper<FileAsset> {

    /**
     * 锁定用户行直到当前事务结束；用户不存在时返回 null。
     * user 行一定存在且每个用户只有一行，比锁 file_asset 行更适合做"每用户串行"的互斥点
     * （file_asset 为空时没有行可锁，无法阻止并发首次上传同时通过配额校验）。
     */
    @Select("SELECT user_id FROM `user` WHERE user_id = #{userId} FOR UPDATE")
    Long lockUser(@Param("userId") Long userId);
}
