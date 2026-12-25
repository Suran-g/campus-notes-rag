/**
 * 文件作用：承载文件上传的短事务提交——在用户行锁（FOR UPDATE）与事务提交之间只做配额校验、
 * 元数据插入与临时文件原子改名，不再在事务内执行大文件 I/O，显著缩短锁与数据库连接的持有时间。
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. PreparedUpload 由 FileStorageService 在事务外准备（内容校验、临时落盘完成后传入），本类只负责提交。
 * 2. commitUpload 在事务内依次执行：enforceUserQuota 先对 user 行加 FOR UPDATE 再校验文件数与总容量
 *    （延续 #50 的并发配额串行化语义）→ 插入 file_asset 元数据 → Files.move(ATOMIC_MOVE) 把临时文件
 *    改名为最终文件；整个窗口内没有任何 multipart 流读取或大块拷贝。
 * 3. 任何失败路径（配额拒绝、插入失败、改名失败）都在当前方法内删除临时文件与已改名文件，再抛出异常回滚。
 * 4. 注册 TransactionSynchronization.afterCompletion：若事务最终未提交（提交阶段失败回滚），删除临时文件
 *    与最终文件，补齐“提交失败遗留孤儿文件”的场景（对应 main 分支 issue #56 的上传路径）。
 * 5. 磁盘 IOException 统一包装为 BusinessException(INTERNAL_ERROR)，清理失败用 addSuppressed 保留原始异常链。
 */
package com.campus.notes.file;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.file.dto.FileResponse;

@Service
public class FileStorageTx {

    private static final Logger log = LoggerFactory.getLogger(FileStorageTx.class);

    private final FileAssetMapper fileAssetMapper;
    private final FileStorageProperties properties;

    public FileStorageTx(FileAssetMapper fileAssetMapper, FileStorageProperties properties) {
        this.fileAssetMapper = fileAssetMapper;
        this.properties = properties;
    }

    /**
     * 事务外准备好的上传数据：最终元数据字段、临时文件与目标文件路径。
     */
    record PreparedUpload(
            String originalName,
            String storedName,
            String contentType,
            long sizeBytes,
            Path tempPath,
            Path targetPath) {
    }

    /**
     * 短事务提交：锁用户行 → 配额校验 → 插入元数据 → 原子改名临时文件。
     * 失败时清理临时/最终文件并回滚；提交阶段失败由 afterCompletion 兜底清理。
     */
    @Transactional
    public FileResponse commitUpload(Long userId, PreparedUpload prepared) {
        Path temp = prepared.tempPath();
        Path target = prepared.targetPath();
        try {
            List<FileAsset> existing = enforceUserQuota(userId, prepared.sizeBytes());
            FileAsset asset = new FileAsset();
            asset.setUserId(userId);
            asset.setOriginalName(prepared.originalName());
            asset.setStoredName(prepared.storedName());
            asset.setContentType(prepared.contentType());
            asset.setSizeBytes(prepared.sizeBytes());
            asset.setSortOrder(nextSortOrder(existing));
            asset.setCreatedAt(LocalDateTime.now());
            fileAssetMapper.insert(asset);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target);
            }
            registerRollbackCleanup(temp, target);
            return FileStorageService.toResponse(asset);
        } catch (IOException e) {
            cleanupUploadFiles(temp, target, e);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件保存失败");
        } catch (RuntimeException e) {
            cleanupUploadFiles(temp, target, e);
            throw e;
        }
    }

    private List<FileAsset> enforceUserQuota(Long userId, long newSizeBytes) {
        // 配额校验是"先计数再插入"，必须先锁住用户行，否则并发上传会同时读到旧计数并全部通过。
        if (fileAssetMapper.lockUser(userId) == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        List<FileAsset> assets = fileAssetMapper.selectList(
                Wrappers.<FileAsset>lambdaQuery().eq(FileAsset::getUserId, userId));
        if (assets == null) {
            return List.of();
        }
        if (assets.size() >= properties.getMaxFileCount()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "文件数量已达上限（最多 " + properties.getMaxFileCount() + " 个）");
        }
        long totalBytes = 0;
        for (FileAsset asset : assets) {
            if (asset != null && asset.getSizeBytes() != null) {
                totalBytes += asset.getSizeBytes();
            }
        }
        if (newSizeBytes > properties.getMaxTotalBytes() - totalBytes) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "存储空间已达上限（最多 " + properties.getMaxTotalBytes() + " 字节）");
        }
        return assets;
    }

    /**
     * 新上传的资料排在当前列表最前面：取现有最小 sort_order 再减一。
     * 删除后允许留下空洞，不需要重排既有记录。
     */
    static int nextSortOrder(List<FileAsset> existing) {
        if (existing == null || existing.isEmpty()) {
            return 0;
        }
        int minimum = existing.stream()
                .map(FileAsset::getSortOrder)
                .filter(Objects::nonNull)
                .mapToInt(Integer::intValue)
                .min()
                .orElse(0);
        return minimum - 1;
    }

    /**
     * 事务提交阶段失败（如约束冲突在 flush 时才爆发）不会经过本方法内任何 catch，
     * 用 afterCompletion 在 status != COMMITTED 时删除临时与最终文件，避免残留孤儿文件。
     */
    private void registerRollbackCleanup(Path temp, Path target) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != TransactionSynchronization.STATUS_COMMITTED) {
                    cleanupUploadFiles(temp, target, null);
                }
            }
        });
    }

    private static void cleanupUploadFiles(Path temp, Path target, Exception failure) {
        try {
            Files.deleteIfExists(temp);
        } catch (IOException e) {
            addSuppressed(failure, e);
            log.warn("Failed to delete temp upload file, path={}", temp, e);
        }
        try {
            Files.deleteIfExists(target);
        } catch (IOException e) {
            addSuppressed(failure, e);
            log.warn("Failed to delete uploaded file, path={}", target, e);
        }
    }

    private static void addSuppressed(Exception failure, IOException cleanupException) {
        if (failure != null) {
            failure.addSuppressed(cleanupException);
        }
    }
}
