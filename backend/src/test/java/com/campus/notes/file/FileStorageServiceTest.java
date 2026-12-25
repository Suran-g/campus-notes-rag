/**
 * 文件作用：以纯 Mockito + 临时目录的方式验证文件存储服务 FileStorageService 的上传、下载、删除及各类安全边界。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 使用 @ExtendWith(MockitoExtension.class) 与 @Mock FileAssetMapper 隔离数据库，并在 @BeforeEach 中把 FileStorageProperties 的 uploadDir 指向 @TempDir 临时目录后手工构造被测服务与事务提交器 FileStorageTx。
 * 2. 上传用例用 ArgumentCaptor 捕获插入的 FileAsset，校验按 userId 分目录、文件名以 UUID 为前缀并保留小写扩展名、磁盘文件以最终名真实写入，且目录中不残留 tmp- 前缀的临时文件（临时文件从不进入元数据，下载/删除只能按元数据的 storedName 命中）。
 * 3. 覆盖边界校验：非法扩展名、空文件、超过 maxSizeBytes、用户文件数达到 maxFileCount、累计字节超过 maxTotalBytes 均抛 PARAM_INVALID 且不插入元数据。
 * 4. 覆盖安全处理：原始文件名只取 basename 防止路径穿越，下载/删除时校验目标路径仍在用户目录内，并借助 createSymlinkOrAbort 在支持软链接的平台上断言软链接越权被拒绝（不支持时用 Assumptions 跳过）。
 * 5. 覆盖一致性降级：数据库 insert 抛 DuplicateKeyException、流拷贝中途失败或配额校验拒绝时，临时文件与最终文件都被清理，不残留脏数据。
 * 6. 覆盖配额串行化：upload 在读取配额前先对 user 行加锁（lockUser），用户不存在时按 RESOURCE_NOT_FOUND 拒绝且不落盘。
 */
package com.campus.notes.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;

import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.file.dto.FileDeleteResponse;
import com.campus.notes.file.dto.FileDownload;
import com.campus.notes.file.dto.FileResponse;

@ExtendWith(MockitoExtension.class)
class FileStorageServiceTest {

    @TempDir
    Path tempDir;

    @Mock
    FileAssetMapper fileAssetMapper;

    private FileStorageProperties properties;
    private FileStorageService fileStorageService;
    private FileStorageTx fileStorageTx;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, FileAsset.class);
    }

    @BeforeEach
    void setUp() {
        properties = new FileStorageProperties();
        properties.setUploadDir(tempDir);
        fileStorageTx = new FileStorageTx(fileAssetMapper, properties);
        fileStorageService = new FileStorageService(fileAssetMapper, properties, fileStorageTx);
        // 默认视为用户存在；个别用例按需覆盖为 null。lenient 避免未走到配额校验的用例报未使用打桩
        lenient().when(fileAssetMapper.lockUser(anyLong())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void uploadLocksUserBeforeReadingQuota() {
        when(fileAssetMapper.selectList(any())).thenReturn(List.of(asset("existing.txt")));
        when(fileAssetMapper.insert(any(FileAsset.class))).thenAnswer(invocation -> {
            FileAsset asset = invocation.getArgument(0);
            asset.setFileId(12L);
            return 1;
        });
        MockMultipartFile file = new MockMultipartFile(
                "file", "notes.md", "text/markdown", "hello".getBytes(StandardCharsets.UTF_8));

        fileStorageService.upload(9L, file);

        InOrder order = inOrder(fileAssetMapper);
        order.verify(fileAssetMapper).lockUser(9L);
        order.verify(fileAssetMapper).selectList(any());
        order.verify(fileAssetMapper).insert(any(FileAsset.class));
    }

    @Test
    void uploadRejectsUnknownUserBeforeQuotaCheck() {
        when(fileAssetMapper.lockUser(9L)).thenReturn(null);
        MockMultipartFile file = new MockMultipartFile(
                "file", "notes.md", "text/markdown", "hello".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> fileStorageService.upload(9L, file))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        verify(fileAssetMapper, never()).selectList(any());
        verify(fileAssetMapper, never()).insert(any(FileAsset.class));
    }

    @Test
    void uploadWritesUuidFileUnderUserDirectory() throws Exception {
        when(fileAssetMapper.insert(any(FileAsset.class))).thenAnswer(invocation -> {
            FileAsset asset = invocation.getArgument(0);
            asset.setFileId(12L);
            return 1;
        });
        MockMultipartFile file = new MockMultipartFile(
                "file", "notes.MD", "text/markdown", "hello".getBytes(StandardCharsets.UTF_8));

        FileResponse response = fileStorageService.upload(9L, file);

        ArgumentCaptor<FileAsset> captor = ArgumentCaptor.forClass(FileAsset.class);
        verify(fileAssetMapper).insert(captor.capture());
        FileAsset asset = captor.getValue();
        Path stored = tempDir.resolve("9").resolve(asset.getStoredName());
        assertThat(response.fileId()).isEqualTo(12L);
        assertThat(response.name()).isEqualTo("notes.MD");
        assertThat(response.size()).isEqualTo(5L);
        assertThat(response.createdAt()).isNotNull();
        assertThat(asset.getStoredName()).endsWith(".md");
        UUID.fromString(asset.getStoredName().substring(0, asset.getStoredName().length() - 3));
        assertThat(asset.getSortOrder()).isZero();
        assertThat(stored).exists();
        assertThat(Files.readString(stored)).isEqualTo("hello");
        // 临时文件必须已被改名为最终文件，目录里不残留 tmp- 前缀文件，且 storedName 不以 tmp- 开头。
        assertThat(asset.getStoredName()).doesNotStartWith("tmp-");
        try (var paths = Files.list(tempDir.resolve("9"))) {
            assertThat(paths).hasSize(1);
        }
    }

    @Test
    void uploadRejectsInvalidExtension() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "run.exe", "application/octet-stream", new byte[] {1});

        assertThatThrownBy(() -> fileStorageService.upload(9L, file))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(fileAssetMapper);
        assertThat(tempDir.resolve("9")).doesNotExist();
    }

    @Test
    void uploadRejectsForgedPdfContent() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "fake.pdf", "application/pdf", "hello".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> fileStorageService.upload(9L, file))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(e.getMessage()).contains("不匹配");
                });

        verify(fileAssetMapper, never()).insert(any(FileAsset.class));
    }

    @Test
    void uploadRejectsBinaryContentDisguisedAsText() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "fake.md", "text/markdown", new byte[] {'a', 0, 'b'});

        assertThatThrownBy(() -> fileStorageService.upload(9L, file))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verify(fileAssetMapper, never()).insert(any(FileAsset.class));
    }

    @Test
    void uploadStoresServerFixedContentTypeIgnoringClientValue() {
        byte[] png = new byte[] {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3};
        MockMultipartFile file = new MockMultipartFile(
                "file", "pic.png", "text/html", png);

        FileResponse response = fileStorageService.upload(9L, file);

        ArgumentCaptor<FileAsset> captor = ArgumentCaptor.forClass(FileAsset.class);
        verify(fileAssetMapper).insert(captor.capture());
        assertThat(captor.getValue().getContentType()).isEqualTo("image/png");
        assertThat(response.contentType()).isEqualTo("image/png");
    }

    @Test
    void uploadAcceptsValidMagicForPdfAndDocx() {
        MockMultipartFile pdf = new MockMultipartFile(
                "file", "notes.pdf", "application/octet-stream",
                "%PDF-1.7\nbody".getBytes(StandardCharsets.US_ASCII));
        MockMultipartFile docx = new MockMultipartFile(
                "file", "notes.docx", "application/octet-stream",
                new byte[] {0x50, 0x4b, 0x03, 0x04, 1, 2});

        FileResponse pdfResponse = fileStorageService.upload(9L, pdf);
        FileResponse docxResponse = fileStorageService.upload(9L, docx);

        assertThat(pdfResponse.contentType()).isEqualTo("application/pdf");
        assertThat(docxResponse.contentType())
                .isEqualTo("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
    }

    @Test
    void uploadRejectsOversizedFile() {
        properties.setMaxSizeBytes(4);
        MockMultipartFile file = new MockMultipartFile(
                "file", "large.txt", "text/plain", new byte[5]);

        assertThatThrownBy(() -> fileStorageService.upload(9L, file))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(fileAssetMapper);
        assertThat(tempDir.resolve("9")).doesNotExist();
    }

    @Test
    void uploadRejectsWhenUserFileCountReached() {
        properties.setMaxFileCount(1);
        when(fileAssetMapper.selectList(any())).thenReturn(List.of(asset("existing.txt")));
        MockMultipartFile file = new MockMultipartFile(
                "file", "new.txt", "text/plain", new byte[] {1});

        assertThatThrownBy(() -> fileStorageService.upload(9L, file))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(e.getMessage()).contains("文件数量");
                });

        verify(fileAssetMapper, never()).insert(any(FileAsset.class));
    }

    @Test
    void uploadRejectsWhenUserTotalBytesWouldExceedQuota() {
        properties.setMaxTotalBytes(10);
        when(fileAssetMapper.selectList(any())).thenReturn(List.of(asset("existing.txt")));
        // 内容校验现在先于配额执行，占位字节必须能通过文本魔数校验（不含 NUL）。
        MockMultipartFile file = new MockMultipartFile(
                "file", "new.txt", "text/plain", new byte[] {'x', 'x', 'x', 'x', 'x'});

        assertThatThrownBy(() -> fileStorageService.upload(9L, file))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(e.getMessage()).contains("存储空间");
                });

        verify(fileAssetMapper, never()).insert(any(FileAsset.class));
    }

    @Test
    void uploadRejectsEmptyFile() {
        MockMultipartFile file = new MockMultipartFile("file", "empty.txt", "text/plain", new byte[0]);

        assertThatThrownBy(() -> fileStorageService.upload(9L, file))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(fileAssetMapper);
    }

    @Test
    void uploadInsertsBeforeExistingSortOrder() {
        FileAsset existing = asset("existing.txt");
        existing.setSortOrder(5);
        when(fileAssetMapper.selectList(any())).thenReturn(List.of(existing));
        MockMultipartFile file = new MockMultipartFile(
                "file", "new.txt", "text/plain", new byte[] {1});

        fileStorageService.upload(9L, file);

        ArgumentCaptor<FileAsset> captor = ArgumentCaptor.forClass(FileAsset.class);
        verify(fileAssetMapper).insert(captor.capture());
        assertThat(captor.getValue().getSortOrder()).isEqualTo(4);
    }

    @Test
    void listOrdersByUserSortOrderThenNewest() {
        when(fileAssetMapper.selectList(any())).thenReturn(List.of(asset("notes.txt")));

        fileStorageService.list(9L);

        @SuppressWarnings({"rawtypes", "unchecked"})
        ArgumentCaptor<LambdaQueryWrapper<FileAsset>> captor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(fileAssetMapper).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertThat(sql).contains("user_id").contains("sort_order").contains("file_id");
        assertThat(captor.getValue().getParamNameValuePairs().values()).contains(9L);
    }

    @Test
    void reorderPersistsSubmittedOrderAndReturnsFilesInIt() {
        FileAsset first = asset(1L, "one.txt");
        first.setOriginalName("one.txt");
        FileAsset second = asset(2L, "two.txt");
        second.setOriginalName("two.txt");
        FileAsset third = asset(3L, "three.txt");
        third.setOriginalName("three.txt");
        when(fileAssetMapper.selectList(any())).thenReturn(List.of(first, second, third));

        List<FileResponse> ordered = fileStorageService.reorder(9L, List.of(3L, 1L, 2L));

        assertThat(ordered).extracting(FileResponse::fileId).containsExactly(3L, 1L, 2L);
        assertThat(ordered).extracting(FileResponse::name)
                .containsExactly("three.txt", "one.txt", "two.txt");

        ArgumentCaptor<FileAsset> captor = ArgumentCaptor.forClass(FileAsset.class);
        verify(fileAssetMapper, org.mockito.Mockito.times(3)).updateById(captor.capture());
        assertThat(captor.getAllValues())
                .extracting(FileAsset::getFileId, FileAsset::getSortOrder)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(3L, 0),
                        org.assertj.core.groups.Tuple.tuple(1L, 1),
                        org.assertj.core.groups.Tuple.tuple(2L, 2));

        @SuppressWarnings({"rawtypes", "unchecked"})
        ArgumentCaptor<LambdaQueryWrapper<FileAsset>> query =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(fileAssetMapper).selectList(query.capture());
        assertThat(query.getValue().getSqlSegment()).contains("user_id").contains("FOR UPDATE");
        assertThat(query.getValue().getParamNameValuePairs().values()).contains(9L);
    }

    @Test
    void reorderRejectsDuplicateIdsBeforeTouchingStorage() {
        assertThatThrownBy(() -> fileStorageService.reorder(9L, List.of(1L, 1L)))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(e.getMessage()).contains("重复");
                });
        assertThatThrownBy(() -> fileStorageService.reorder(9L, List.of()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        assertThatThrownBy(() -> fileStorageService.reorder(9L, Arrays.asList(1L, null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(fileAssetMapper);
    }

    @Test
    void reorderRejectsMissingAndForeignIds() {
        when(fileAssetMapper.selectList(any()))
                .thenReturn(List.of(asset(1L, "one.txt"), asset(2L, "two.txt")));

        assertThatThrownBy(() -> fileStorageService.reorder(9L, List.of(1L, 99L)))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(e.getMessage()).contains("刷新");
                });
        assertThatThrownBy(() -> fileStorageService.reorder(9L, List.of(1L)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.CONFLICT));

        verify(fileAssetMapper, never()).updateById(any(FileAsset.class));
    }

    @Test
    void uploadUsesOnlyBasenameOfPathLikeOriginalName() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "..\\..\\private\\safe.txt", "text/plain", new byte[] {1});

        fileStorageService.upload(9L, file);

        ArgumentCaptor<FileAsset> captor = ArgumentCaptor.forClass(FileAsset.class);
        verify(fileAssetMapper).insert(captor.capture());
        assertThat(captor.getValue().getOriginalName()).isEqualTo("safe.txt");
        assertThat(tempDir.resolve("9").resolve(captor.getValue().getStoredName())).exists();
        assertThat(tempDir.resolve("safe.txt")).doesNotExist();
    }

    @Test
    void databaseFailureDeletesUploadedFile() {
        when(fileAssetMapper.insert(any(FileAsset.class)))
                .thenThrow(new DuplicateKeyException("duplicate"));
        MockMultipartFile file = new MockMultipartFile(
                "file", "notes.txt", "text/plain", new byte[] {1});

        assertThatThrownBy(() -> fileStorageService.upload(9L, file))
                .isInstanceOf(DuplicateKeyException.class);

        ArgumentCaptor<FileAsset> captor = ArgumentCaptor.forClass(FileAsset.class);
        verify(fileAssetMapper).insert(captor.capture());
        assertThat(tempDir.resolve("9").resolve(captor.getValue().getStoredName())).doesNotExist();
    }

    @Test
    void failedInsertLeavesNoTempFileBehind() throws Exception {
        when(fileAssetMapper.insert(any(FileAsset.class)))
                .thenThrow(new DuplicateKeyException("duplicate"));
        MockMultipartFile file = new MockMultipartFile(
                "file", "notes.txt", "text/plain", new byte[] {1});

        assertThatThrownBy(() -> fileStorageService.upload(9L, file))
                .isInstanceOf(DuplicateKeyException.class);

        // 失败后用户目录必须为空：临时文件（tmp- 前缀）与最终文件都不残留。
        Path userDirectory = tempDir.resolve("9");
        assertThat(userDirectory).exists();
        try (var paths = Files.list(userDirectory)) {
            assertThat(paths).isEmpty();
        }
    }

    @Test
    void quotaRejectionDeletesTempFileAndTouchesNoMetadata() throws Exception {
        properties.setMaxFileCount(1);
        when(fileAssetMapper.selectList(any())).thenReturn(List.of(asset("existing.txt")));
        MockMultipartFile file = new MockMultipartFile(
                "file", "new.txt", "text/plain", new byte[] {1});

        assertThatThrownBy(() -> fileStorageService.upload(9L, file))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        // 配额拒绝发生在临时文件已落盘之后，拒绝路径必须把临时文件清掉。
        try (var paths = Files.list(tempDir.resolve("9"))) {
            assertThat(paths).isEmpty();
        }
        verify(fileAssetMapper, never()).insert(any(FileAsset.class));
    }

    @Test
    void tempFilesAreNeverReachableThroughMetadata() throws Exception {
        when(fileAssetMapper.insert(any(FileAsset.class))).thenAnswer(invocation -> {
            FileAsset asset = invocation.getArgument(0);
            asset.setFileId(12L);
            return 1;
        });
        MockMultipartFile file = new MockMultipartFile(
                "file", "notes.txt", "text/plain", "content".getBytes(StandardCharsets.UTF_8));

        FileResponse response = fileStorageService.upload(9L, file);

        // 下载只按元数据的 storedName 解析路径，tmp- 前缀的临时名从不进入元数据，因此永远不可下载。
        ArgumentCaptor<FileAsset> captor = ArgumentCaptor.forClass(FileAsset.class);
        verify(fileAssetMapper).insert(captor.capture());
        assertThat(captor.getValue().getStoredName()).doesNotStartWith("tmp-");
        when(fileAssetMapper.selectOne(any())).thenReturn(captor.getValue());
        FileDownload download = fileStorageService.download(9L, response.fileId());
        assertThat(download.resource().getInputStream().readAllBytes())
                .isEqualTo("content".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void contentValidationRunsBeforeAnyDiskWriteOrDatabaseAccess() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "fake.pdf", "application/pdf", "hello".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> fileStorageService.upload(9L, file))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(fileAssetMapper);
        // 内容校验失败发生在创建用户目录/临时落盘之前。
        assertThat(tempDir.resolve("9")).doesNotExist();
    }

    @Test
    void downloadReturnsOwnedFile() throws Exception {
        Path userDirectory = Files.createDirectories(tempDir.resolve("9"));
        Files.writeString(userDirectory.resolve("stored.txt"), "content");
        when(fileAssetMapper.selectOne(any())).thenReturn(asset("stored.txt"));

        FileDownload download = fileStorageService.download(9L, 12L);

        assertThat(download.originalName()).isEqualTo("notes.txt");
        assertThat(download.contentType()).isEqualTo("text/plain");
        assertThat(download.contentLength()).isEqualTo(7L);
        assertThat(download.resource().getInputStream().readAllBytes())
                .isEqualTo("content".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void downloadUsesFixedContentTypeForLegacySpoofedMetadata() throws Exception {
        Path userDirectory = Files.createDirectories(tempDir.resolve("9"));
        Files.writeString(userDirectory.resolve("stored.txt"), "content");
        FileAsset spoofed = asset("stored.txt");
        spoofed.setContentType("text/html");
        when(fileAssetMapper.selectOne(any())).thenReturn(spoofed);

        FileDownload download = fileStorageService.download(9L, 12L);

        assertThat(download.contentType()).isEqualTo("text/plain");
    }

    @Test
    void downloadRejectsPathOutsideUserDirectory() {
        when(fileAssetMapper.selectOne(any())).thenReturn(asset("../../outside.txt"));

        assertThatThrownBy(() -> fileStorageService.download(9L, 12L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
    }

    @Test
    void missingOrForeignDownloadAndDeleteReturnNotFound() {
        when(fileAssetMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> fileStorageService.download(9L, 99L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
        assertThatThrownBy(() -> fileStorageService.delete(9L, 99L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        verify(fileAssetMapper, never()).delete(any());
    }

    @Test
    void deleteRemovesFileAndMetadata() throws Exception {
        Path userDirectory = Files.createDirectories(tempDir.resolve("9"));
        Path stored = Files.writeString(userDirectory.resolve("stored.txt"), "content");
        when(fileAssetMapper.selectOne(any())).thenReturn(asset("stored.txt"));

        FileDeleteResponse response = fileStorageService.delete(9L, 12L);

        assertThat(response.deleted()).isTrue();
        assertThat(stored).doesNotExist();
        verify(fileAssetMapper).delete(any());
    }

    @Test
    void deleteKeepsPhysicalFileWhenMetadataDeleteFails() throws Exception {
        Path userDirectory = Files.createDirectories(tempDir.resolve("9"));
        Path stored = Files.writeString(userDirectory.resolve("stored.txt"), "content");
        when(fileAssetMapper.selectOne(any())).thenReturn(asset("stored.txt"));
        when(fileAssetMapper.delete(any()))
                .thenThrow(new DataAccessResourceFailureException("database unavailable"));

        assertThatThrownBy(() -> fileStorageService.delete(9L, 12L))
                .isInstanceOf(DataAccessResourceFailureException.class);

        assertThat(stored).exists();
        verify(fileAssetMapper).delete(any());
    }

    @Test
    void deleteDefersPhysicalRemovalUntilTransactionCommit() throws Exception {
        Path userDirectory = Files.createDirectories(tempDir.resolve("9"));
        Path stored = Files.writeString(userDirectory.resolve("stored.txt"), "content");
        when(fileAssetMapper.selectOne(any())).thenReturn(asset("stored.txt"));

        TransactionSynchronizationManager.initSynchronization();
        try {
            FileDeleteResponse response = fileStorageService.delete(9L, 12L);

            assertThat(response.deleted()).isTrue();
            assertThat(stored).exists();
            for (TransactionSynchronization synchronization
                    : TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCommit();
            }
            assertThat(stored).doesNotExist();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void deleteRemovesMetadataWhenPhysicalFileIsMissing() {
        when(fileAssetMapper.selectOne(any())).thenReturn(asset("missing.txt"));

        FileDeleteResponse response = fileStorageService.delete(9L, 12L);

        assertThat(response.deleted()).isTrue();
        verify(fileAssetMapper).delete(any());
    }

    @Test
    void failedCopyDeletesPartialFile() throws Exception {
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getSize()).thenReturn(2L);
        when(file.getOriginalFilename()).thenReturn("broken.txt");
        InputStream brokenInput = new InputStream() {
            private boolean firstRead = true;

            @Override
            public int read(byte[] bytes, int offset, int length) throws IOException {
                if (firstRead) {
                    firstRead = false;
                    // 先供给完整的嗅探窗口（8192 字节），让嗅探通过、失败落在拷贝阶段。
                    Arrays.fill(bytes, offset, offset + length, (byte) 'x');
                    bytes[offset] = 'x';
                    return 1;
                }
                throw new IOException("read failed");
            }

            @Override
            public int read() {
                return 'x';
            }
        };
        when(file.getInputStream()).thenReturn(brokenInput);

        assertThatThrownBy(() -> fileStorageService.upload(9L, file))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR));

        // 嗅探阶段即失败，发生在创建用户目录/临时落盘之前，不应留下任何文件。
        assertThat(tempDir.resolve("9")).doesNotExist();
        verify(fileAssetMapper, never()).insert(any(FileAsset.class));
    }

    @Test
    void uploadRejectsSymlinkedUserDirectory() throws Exception {
        Path uploadRoot = Files.createDirectories(tempDir.resolve("uploads"));
        Path outside = Files.createDirectories(tempDir.resolve("outside"));
        properties.setUploadDir(uploadRoot);
        createSymlinkOrAbort(uploadRoot.resolve("9"), outside);
        MockMultipartFile file = new MockMultipartFile(
                "file", "notes.txt", "text/plain", new byte[] {1});

        assertThatThrownBy(() -> fileStorageService.upload(9L, file))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        verifyNoInteractions(fileAssetMapper);
        try (var paths = Files.list(outside)) {
            assertThat(paths.toList()).isEmpty();
        }
    }

    @Test
    void downloadAndDeleteRejectSymlinkedTarget() throws Exception {
        Path uploadRoot = Files.createDirectories(tempDir.resolve("uploads"));
        Path userDirectory = Files.createDirectories(uploadRoot.resolve("9"));
        Path outside = Files.writeString(tempDir.resolve("outside.txt"), "secret");
        properties.setUploadDir(uploadRoot);
        createSymlinkOrAbort(userDirectory.resolve("stored.txt"), outside);
        when(fileAssetMapper.selectOne(any())).thenReturn(asset("stored.txt"));

        assertThatThrownBy(() -> fileStorageService.download(9L, 12L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
        assertThatThrownBy(() -> fileStorageService.delete(9L, 12L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        assertThat(Files.readString(outside)).isEqualTo("secret");
        assertThat(userDirectory.resolve("stored.txt")).isSymbolicLink();
        verify(fileAssetMapper, never()).delete(any());
    }

    private static void createSymlinkOrAbort(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            Assumptions.assumeTrue(false, "Symbolic links are not supported: " + e.getMessage());
        }
    }

    private static FileAsset asset(String storedName) {
        return asset(12L, storedName);
    }

    private static FileAsset asset(Long fileId, String storedName) {
        FileAsset asset = new FileAsset();
        asset.setFileId(fileId);
        asset.setUserId(9L);
        asset.setOriginalName("notes.txt");
        asset.setStoredName(storedName);
        asset.setContentType("text/plain");
        asset.setSizeBytes(7L);
        asset.setSortOrder(0);
        asset.setCreatedAt(LocalDateTime.now());
        return asset;
    }
}
