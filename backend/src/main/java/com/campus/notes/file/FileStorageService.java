/**
 * 文件作用：实现文件上传、列表、下载、删除的核心业务，并同时维护磁盘文件与 file_asset 元数据。
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. list 按 userId 过滤并按 sortOrder 升序（同值按 fileId 倒序）查询，转成 FileResponse 列表返回，保证用户只能看到自己的文件；reorder 校验 ID 集合完整且都属于当前用户后持久化新顺序。
 * 2. upload 在事务内执行：依次校验空文件、单文件大小、扩展名白名单（大小写归一），再用 UUID 生成 storedName；随后 enforceUserQuota 先对 user 行加 FOR UPDATE 再校验文件数与总容量，使同一用户的并发上传在此串行化，Files.copy 不带 REPLACE_EXISTING 以“仅新建”方式落盘防止跟随符号链接，落盘或 insert 失败时 cleanupFailedUpload 清理残留文件。
 * 3. download/delete 均先经 requireOwnedFile 以 fileId+userId 双条件查询，不存在即抛 RESOURCE_NOT_FOUND，实现越权访问与用户隔离；删除时在事务内先删元数据，提交成功后再物理删除磁盘文件，物理删除失败只记录告警（重试幂等），避免数据库失败导致文件已丢失。
 * 4. 所有路径都经 storageRoot/userDirectory/storedPath/realTarget 做 toAbsolutePath+normalize+startsWith 校验并拒绝符号链接，防止目录穿越逃逸上传根目录。
 * 5. upload/baseName 在落盘前校验原始文件名长度不超过 255（original_name 列上限），超长按 PARAM_INVALID 拒绝。
 * 6. 磁盘 IOException 统一包装为 BusinessException(INTERNAL_ERROR) 抛出，并在清理失败时用 addSuppressed 保留原始异常链，避免静默降级。
 */
package com.campus.notes.file;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.file.dto.FileDeleteResponse;
import com.campus.notes.file.dto.FileDownload;
import com.campus.notes.file.dto.FileResponse;

@Service
public class FileStorageService {

    private static final Logger log = LoggerFactory.getLogger(FileStorageService.class);
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";
    private static final int SNIFF_BYTES = 8192;
    private static final int MAX_ORIGINAL_NAME_LENGTH = 255;
    private static final Map<String, String> FIXED_CONTENT_TYPES = Map.of(
            "pdf", "application/pdf",
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "txt", "text/plain",
            "md", "text/markdown",
            "png", "image/png",
            "jpg", "image/jpeg",
            "jpeg", "image/jpeg",
            "webp", "image/webp");

    private final FileAssetMapper fileAssetMapper;
    private final FileStorageProperties properties;

    public FileStorageService(FileAssetMapper fileAssetMapper, FileStorageProperties properties) {
        this.fileAssetMapper = fileAssetMapper;
        this.properties = properties;
    }

    public List<FileResponse> list(Long userId) {
        return fileAssetMapper.selectList(
                        Wrappers.<FileAsset>lambdaQuery()
                                .eq(FileAsset::getUserId, userId)
                                .orderByAsc(FileAsset::getSortOrder)
                                .orderByDesc(FileAsset::getFileId))
                .stream()
                .map(FileStorageService::toResponse)
                .toList();
    }

    /**
     * 按前端提交的顺序重排当前用户的全部资料。必须提交完整且不重复的 ID 集合；
     * 任何不属于当前用户、缺失或多余的 ID 都按“列表已变化”拒绝，避免越权重排或只排一部分。
     *
     * <p>TODO(#50)：尚未与上传串行化。upload 按“现有最小 sort_order - 1”计算新文件的排序值，
     * 但在 main 上既不在事务内也不持有任何锁；本方法只锁已存在的 file_asset 行，拦不住并发的 insert。
     * 两者交错时会出现重复的 sort_order（列表退回按 fileId 倒序）。#50 合入后在此处、
     * FOR UPDATE 查询之前先调用 fileAssetMapper.lockUser(userId)，与 enforceUserQuota 锁同一行。
     */
    @Transactional
    public List<FileResponse> reorder(Long userId, List<Long> fileIds) {
        if (fileIds == null || fileIds.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "文件顺序不能为空");
        }
        if (fileIds.stream().anyMatch(Objects::isNull)) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "文件 ID 不能为空");
        }
        Set<Long> requestedIds = new LinkedHashSet<>(fileIds);
        if (requestedIds.size() != fileIds.size()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "文件顺序包含重复项");
        }

        List<FileAsset> owned = fileAssetMapper.selectList(
                Wrappers.<FileAsset>lambdaQuery()
                        .eq(FileAsset::getUserId, userId)
                        .last("FOR UPDATE"));
        if (owned == null) {
            owned = List.of();
        }
        Map<Long, FileAsset> ownedById = owned.stream()
                .collect(Collectors.toMap(FileAsset::getFileId, asset -> asset));
        if (ownedById.size() != requestedIds.size()
                || !ownedById.keySet().containsAll(requestedIds)) {
            throw new BusinessException(ErrorCode.CONFLICT, "文件列表已变化，请刷新后重试");
        }

        List<FileResponse> ordered = new ArrayList<>(requestedIds.size());
        int position = 0;
        for (Long fileId : requestedIds) {
            FileAsset asset = ownedById.get(fileId);
            asset.setSortOrder(position++);
            fileAssetMapper.updateById(asset);
            ordered.add(toResponse(asset));
        }
        return List.copyOf(ordered);
    }

    @Transactional
    public FileResponse upload(Long userId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "文件不能为空");
        }
        if (file.getSize() > properties.getMaxSizeBytes()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "文件大小超过限制");
        }

        String originalName = baseName(file.getOriginalFilename());
        String extension = extensionOf(originalName);
        Set<String> allowedExtensions = properties.getAllowedExtensions().stream()
                .filter(Objects::nonNull)
                .map(value -> value.trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        if (!allowedExtensions.contains(extension)) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "不支持的文件类型");
        }

        String storedName = UUID.randomUUID() + "." + extension;
        Path uploadRoot = storageRoot();
        Path userDirectory = userDirectory(uploadRoot, userId);
        Path target = storedPath(userDirectory, storedName);
        List<FileAsset> existing = enforceUserQuota(userId, file.getSize());
        validateContent(file, extension);
        try (InputStream input = file.getInputStream()) {
            // Without REPLACE_EXISTING this is a create-new copy and will not follow an
            // existing target, including a symbolic link.
            Files.copy(input, target);
        } catch (FileAlreadyExistsException e) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件保存失败");
        } catch (IOException e) {
            cleanupFailedUpload(target, e);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件保存失败");
        }

        FileAsset asset = new FileAsset();
        asset.setUserId(userId);
        asset.setOriginalName(originalName);
        asset.setStoredName(storedName);
        asset.setContentType(fixedContentType(extension));
        asset.setSizeBytes(file.getSize());
        asset.setSortOrder(nextSortOrder(existing));
        asset.setCreatedAt(LocalDateTime.now());
        try {
            fileAssetMapper.insert(asset);
        } catch (RuntimeException e) {
            cleanupFailedUpload(target, e);
            throw e;
        }
        return toResponse(asset);
    }

    public FileDownload download(Long userId, Long fileId) {
        FileAsset asset = requireOwnedFile(userId, fileId);
        Path uploadRoot = storageRoot();
        Path userDirectory = userDirectory(uploadRoot, userId);
        Path target = storedPath(userDirectory, asset.getStoredName());
        Path realTarget = realTarget(uploadRoot, userDirectory, target);
        if (!Files.isRegularFile(realTarget, LinkOption.NOFOLLOW_LINKS)) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        try {
            return new FileDownload(
                    new FileSystemResource(realTarget),
                    asset.getOriginalName(),
                    fixedContentType(extensionOf(asset.getOriginalName())),
                    Files.size(realTarget));
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件读取失败");
        }
    }

    @Transactional
    public FileDeleteResponse delete(Long userId, Long fileId) {
        FileAsset asset = requireOwnedFile(userId, fileId);
        Path uploadRoot = storageRoot();
        Path userDirectory = userDirectory(uploadRoot, userId);
        Path target = storedPath(userDirectory, asset.getStoredName());
        Path fileToDelete = null;
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            Path realTarget = realTarget(uploadRoot, userDirectory, target);
            if (!Files.isRegularFile(realTarget, LinkOption.NOFOLLOW_LINKS)) {
                throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
            }
            fileToDelete = realTarget;
        }
        fileAssetMapper.delete(Wrappers.<FileAsset>lambdaQuery()
                .eq(FileAsset::getFileId, fileId)
                .eq(FileAsset::getUserId, userId));
        if (fileToDelete != null) {
            Path physicalFile = fileToDelete;
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        deletePhysicalFile(physicalFile);
                    }
                });
            } else {
                deletePhysicalFile(physicalFile);
            }
        }
        return new FileDeleteResponse(true);
    }

    private void deletePhysicalFile(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            // 元数据已在事务中删除；文件留着最多成为孤儿文件，后续可通过日志重试清理，不能回滚已提交的删除。
            log.warn("Failed to delete physical file after metadata deletion, path={}", path, e);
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

    private FileAsset requireOwnedFile(Long userId, Long fileId) {
        FileAsset asset = fileAssetMapper.selectOne(
                Wrappers.<FileAsset>lambdaQuery()
                        .eq(FileAsset::getFileId, fileId)
                        .eq(FileAsset::getUserId, userId));
        if (asset == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        return asset;
    }

    private Path storageRoot() {
        try {
            Path configuredRoot = properties.getUploadDir().toAbsolutePath().normalize();
            Files.createDirectories(configuredRoot);
            return configuredRoot.toRealPath();
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件存储不可用");
        }
    }

    private Path userDirectory(Path uploadRoot, Long userId) {
        Path directory = uploadRoot.resolve(String.valueOf(userId)).normalize();
        if (directory.equals(uploadRoot)
                || !directory.startsWith(uploadRoot)
                || Files.isSymbolicLink(directory)) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        try {
            Files.createDirectories(directory);
            if (Files.isSymbolicLink(directory)) {
                throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
            }
            Path realDirectory = directory.toRealPath();
            if (realDirectory.equals(uploadRoot) || !realDirectory.startsWith(uploadRoot)) {
                throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
            }
            return realDirectory;
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件存储不可用");
        }
    }

    private Path storedPath(Path userDirectory, String storedName) {
        Path target = userDirectory.resolve(storedName).normalize();
        if (target.equals(userDirectory) || !target.startsWith(userDirectory)) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        return target;
    }

    private Path realTarget(Path uploadRoot, Path userDirectory, Path target) {
        if (Files.isSymbolicLink(target)) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        try {
            Path realTarget = target.toRealPath();
            if (!realTarget.startsWith(uploadRoot) || !realTarget.startsWith(userDirectory)) {
                throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
            }
            return realTarget;
        } catch (NoSuchFileException e) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件读取失败");
        }
    }

    private static void cleanupFailedUpload(Path target, Exception failure) {
        try {
            Files.deleteIfExists(target);
        } catch (IOException cleanupException) {
            failure.addSuppressed(cleanupException);
        }
    }

    private static String baseName(String originalName) {
        if (originalName == null || originalName.isBlank()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "文件名不能为空");
        }
        String normalized = originalName.replace('\\', '/');
        String baseName = normalized.substring(normalized.lastIndexOf('/') + 1);
        if (baseName.isBlank()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "文件名不能为空");
        }
        // file_asset.original_name 为 VARCHAR(255)，按字符数（与 MySQL utf8mb4 语义一致）在落盘前拦截。
        if (baseName.length() > MAX_ORIGINAL_NAME_LENGTH) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "文件名过长");
        }
        return baseName;
    }

    private static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static void validateContent(MultipartFile file, String extension) {
        byte[] header;
        try (InputStream input = file.getInputStream()) {
            header = input.readNBytes(SNIFF_BYTES);
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件读取失败");
        }
        boolean valid = switch (extension) {
            case "pdf" -> matchesAt(header, 0, "%PDF-".getBytes(StandardCharsets.US_ASCII));
            case "docx" -> matchesAt(header, 0, new byte[] {0x50, 0x4b, 0x03, 0x04});
            case "png" -> matchesAt(header, 0,
                    new byte[] {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a});
            case "jpg", "jpeg" -> matchesAt(header, 0,
                    new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff});
            case "webp" -> matchesAt(header, 0, "RIFF".getBytes(StandardCharsets.US_ASCII))
                    && matchesAt(header, 8, "WEBP".getBytes(StandardCharsets.US_ASCII));
            case "txt", "md" -> !containsNul(header);
            default -> false;
        };
        if (!valid) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "文件内容与扩展名不匹配");
        }
    }

    private static boolean matchesAt(byte[] data, int offset, byte[] magic) {
        if (data.length < offset + magic.length) {
            return false;
        }
        for (int i = 0; i < magic.length; i++) {
            if (data[offset + i] != magic[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean containsNul(byte[] header) {
        for (byte value : header) {
            if (value == 0) {
                return true;
            }
        }
        return false;
    }

    private static String fixedContentType(String extension) {
        return FIXED_CONTENT_TYPES.getOrDefault(extension, DEFAULT_CONTENT_TYPE);
    }

    private static FileResponse toResponse(FileAsset asset) {
        return new FileResponse(
                asset.getFileId(),
                asset.getOriginalName(),
                asset.getContentType(),
                asset.getSizeBytes(),
                asset.getCreatedAt());
    }
}
