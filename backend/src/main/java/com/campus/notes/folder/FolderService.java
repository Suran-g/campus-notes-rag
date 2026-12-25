/**
 * 文件作用：文件夹的核心业务逻辑，负责创建时的用户隔离、层级深度限制、同级重名校验，以及按用户列出文件夹。
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. create 先由 normalizeName 去空格并校验非空、长度不超过 50，然后通过 requireOwnedFolder 与 depthOf 计算父级深度，超过 MAX_DEPTH(5) 抛 PARAM_INVALID；同时按 userId 统计文件夹总数，超过 MAX_FOLDER_COUNT(200) 抛 PARAM_INVALID。
 * 2. 创建前用 nameExists 按 userId + parentId（父级为空时用 isNull 匹配根目录）+ name 判重，冲突抛 NAME_CONFLICT；insert 时再捕获 DuplicateKeyException 作为并发兜底，防止两端同时创建同名文件夹。
 * 3. 所有查询都带 userId 条件（requireOwnedFolder 同时校验 folderId 与 userId），保证用户只能操作自己的文件夹，越权或不存在统一返回 RESOURCE_NOT_FOUND。
 * 4. depthOf 沿 parentId 链向上遍历，最多循环 MAX_DEPTH 次，从而在父链出现环时也能终止并返回错误，避免死循环。
 * 5. list 按 userId 过滤并以 name 升序排序，最后经 toResponse 把实体转换为不含 userId 的 FolderResponse。
 */
package com.campus.notes.folder;

import java.util.List;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.folder.dto.CreateFolderRequest;
import com.campus.notes.folder.dto.FolderResponse;

@Service
public class FolderService {

    private static final int MAX_DEPTH = 5;
    private static final int MAX_NAME_LENGTH = 50;
    private static final int MAX_FOLDER_COUNT = 200;

    private final FolderMapper folderMapper;

    public FolderService(FolderMapper folderMapper) {
        this.folderMapper = folderMapper;
    }

    public FolderResponse create(Long userId, CreateFolderRequest request) {
        String name = normalizeName(request.name());
        Long parentId = request.parentId();

        requireBelowFolderLimit(userId);

        int depth = 1;
        if (parentId != null) {
            depth = depthOf(userId, requireOwnedFolder(userId, parentId)) + 1;
        }
        if (depth > MAX_DEPTH) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
        if (nameExists(userId, parentId, name)) {
            throw new BusinessException(ErrorCode.NAME_CONFLICT);
        }

        Folder folder = new Folder();
        folder.setUserId(userId);
        folder.setParentId(parentId);
        folder.setName(name);
        try {
            folderMapper.insert(folder);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ErrorCode.NAME_CONFLICT);
        }
        return toResponse(folder);
    }

    public List<FolderResponse> list(Long userId) {
        return folderMapper.selectList(
                        Wrappers.<Folder>lambdaQuery()
                                .eq(Folder::getUserId, userId)
                                .orderByAsc(Folder::getName))
                .stream()
                .map(FolderService::toResponse)
                .toList();
    }

    private Folder requireOwnedFolder(Long userId, Long folderId) {
        Folder folder = folderMapper.selectOne(
                Wrappers.<Folder>lambdaQuery()
                        .eq(Folder::getFolderId, folderId)
                        .eq(Folder::getUserId, userId));
        if (folder == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        return folder;
    }

    private void requireBelowFolderLimit(Long userId) {
        Long count = folderMapper.selectCount(
                Wrappers.<Folder>lambdaQuery().eq(Folder::getUserId, userId));
        if (count != null && count >= MAX_FOLDER_COUNT) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "文件夹数量已达上限（最多 " + MAX_FOLDER_COUNT + " 个）");
        }
    }

    /**
     * Computes the depth of an already-owned folder (root = 1). Walks the parent chain at
     * most {@link #MAX_DEPTH} times so a cyclic parent chain cannot loop forever; a chain
     * longer than the maximum depth is rejected as PARAM_INVALID.
     */
    private int depthOf(Long userId, Folder folder) {
        int depth = 1;
        Folder current = folder;
        for (int i = 0; i < MAX_DEPTH; i++) {
            Long parentId = current.getParentId();
            if (parentId == null) {
                return depth;
            }
            current = requireOwnedFolder(userId, parentId);
            depth++;
        }
        throw new BusinessException(ErrorCode.PARAM_INVALID);
    }

    private boolean nameExists(Long userId, Long parentId, String name) {
        var query = Wrappers.<Folder>lambdaQuery()
                .eq(Folder::getUserId, userId)
                .eq(Folder::getName, name);
        if (parentId == null) {
            query.isNull(Folder::getParentId);
        } else {
            query.eq(Folder::getParentId, parentId);
        }
        Long count = folderMapper.selectCount(query);
        return count != null && count > 0;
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

    private static FolderResponse toResponse(Folder folder) {
        return new FolderResponse(folder.getFolderId(), folder.getParentId(), folder.getName());
    }
}
