/**
 * 文件作用：标签业务逻辑层，负责标签名称规范化与校验、同用户下重名校验、创建标签及按用户查询标签列表
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. create 先调用 normalizeName 做边界校验：名称为 null、trim 后为空或长度超过 MAX_NAME_LENGTH(50) 时抛 BusinessException(PARAM_INVALID)；同时按 userId 统计标签总数，超过 MAX_TAG_COUNT_LIMIT(200) 抛 PARAM_INVALID。
 * 2. 再用 nameExists 按 userId + name 统计数量做重名校验，命中则抛 BusinessException(NAME_CONFLICT)；insert 时捕获 DuplicateKeyException 同样转为 NAME_CONFLICT，兜住并发插入导致的唯一索引冲突。
 * 3. 创建时把当前 userId 写入实体实现用户隔离，插入成功后由数据库自增主键回填，再经 toResponse 转为 TagResponse。
 * 4. list 使用 lambdaQuery 按 userId 过滤并按 name 升序排序，再通过 stream 映射为 TagResponse 列表，只返回当前用户的标签。
 */
package com.campus.notes.tag;

import java.util.List;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.tag.dto.CreateTagRequest;
import com.campus.notes.tag.dto.TagResponse;

@Service
public class TagService {

    private static final int MAX_NAME_LENGTH = 50;
    private static final int MAX_TAG_COUNT_LIMIT = 200;

    private final TagMapper tagMapper;

    public TagService(TagMapper tagMapper) {
        this.tagMapper = tagMapper;
    }

    public TagResponse create(Long userId, CreateTagRequest request) {
        String name = normalizeName(request.name());
        requireBelowTagLimit(userId);
        if (nameExists(userId, name)) {
            throw new BusinessException(ErrorCode.NAME_CONFLICT);
        }

        Tag tag = new Tag();
        tag.setUserId(userId);
        tag.setName(name);
        try {
            tagMapper.insert(tag);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ErrorCode.NAME_CONFLICT);
        }
        return toResponse(tag);
    }

    public List<TagResponse> list(Long userId) {
        return tagMapper.selectList(
                        Wrappers.<Tag>lambdaQuery()
                                .eq(Tag::getUserId, userId)
                                .orderByAsc(Tag::getName))
                .stream()
                .map(TagService::toResponse)
                .toList();
    }

    private boolean nameExists(Long userId, String name) {
        Long count = tagMapper.selectCount(
                Wrappers.<Tag>lambdaQuery()
                        .eq(Tag::getUserId, userId)
                        .eq(Tag::getName, name));
        return count != null && count > 0;
    }

    private void requireBelowTagLimit(Long userId) {
        Long count = tagMapper.selectCount(
                Wrappers.<Tag>lambdaQuery().eq(Tag::getUserId, userId));
        if (count != null && count >= MAX_TAG_COUNT_LIMIT) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "标签数量已达上限（最多 " + MAX_TAG_COUNT_LIMIT + " 个）");
        }
    }

    private static String normalizeName(String name) {
        if (name == null) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_NAME_LENGTH) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
        return trimmed;
    }

    private static TagResponse toResponse(Tag tag) {
        return new TagResponse(tag.getTagId(), tag.getName());
    }
}
