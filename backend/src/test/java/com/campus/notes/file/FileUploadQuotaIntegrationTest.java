/**
 * 文件作用：在真实 MySQL 上验证同一用户的并发上传不能绕过文件数量配额（issue #32）。
 * 所属层次：测试层（@SpringBootTest 集成测试，连接 campus_notes_test）
 * 代码逻辑：
 * 1. 建一个临时用户并直接插入 quota-1 条 file_asset 记录，把用户填到只差 1 个文件即达上限。
 * 2. 用线程池同时发起 20 路上传：upload 在事务内先对 user 行加 FOR UPDATE 再计数，因此只有 1 路成功，
 *    其余 19 路在配额校验处被 PARAM_INVALID 拒绝，最终文件数恰好等于上限。
 * 3. 测试不使用 @Transactional（并发需要各自独立的事务），数据在 finally 中显式清理，不影响其他用例；
 *    同时断言用户目录里只有被接受的那一个文件，被拒绝的上传没有残留落盘。
 */
package com.campus.notes.file;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.util.FileSystemUtils;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.file.dto.FileResponse;
import com.campus.notes.user.Role;
import com.campus.notes.user.User;
import com.campus.notes.user.UserMapper;

@SpringBootTest
class FileUploadQuotaIntegrationTest {

    private static final Path UPLOAD_DIR = createUploadDir();

    private static final int CONCURRENT_UPLOADS = 20;

    @DynamicPropertySource
    static void isolatedUploadDir(DynamicPropertyRegistry registry) {
        registry.add("file.upload-dir", () -> UPLOAD_DIR.toString());
    }

    @Autowired
    FileStorageService fileStorageService;

    @Autowired
    FileAssetMapper fileAssetMapper;

    @Autowired
    UserMapper userMapper;

    @Autowired
    FileStorageProperties properties;

    @Test
    void concurrentUploadsCannotExceedFileCountQuota() throws Exception {
        User user = insertUser();
        int quota = properties.getMaxFileCount();
        try {
            for (int i = 0; i < quota - 1; i++) {
                insertAsset(user.getUserId(), i);
            }

            ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_UPLOADS);
            List<Future<FileResponse>> futures = new ArrayList<>();
            try {
                for (int i = 0; i < CONCURRENT_UPLOADS; i++) {
                    futures.add(pool.submit(() -> fileStorageService.upload(user.getUserId(), textFile())));
                }
            } finally {
                pool.shutdown();
                assertThat(pool.awaitTermination(60, TimeUnit.SECONDS)).isTrue();
            }

            int accepted = 0;
            int rejected = 0;
            for (Future<FileResponse> future : futures) {
                try {
                    future.get();
                    accepted++;
                } catch (ExecutionException e) {
                    assertThat(e.getCause()).isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
                    rejected++;
                }
            }

            assertThat(accepted).isEqualTo(1);
            assertThat(rejected).isEqualTo(CONCURRENT_UPLOADS - 1);
            assertThat(fileStorageService.list(user.getUserId())).hasSize(quota);
        } finally {
            fileAssetMapper.delete(Wrappers.<FileAsset>lambdaQuery().eq(FileAsset::getUserId, user.getUserId()));
            userMapper.deleteById(user.getUserId());
            // Only the accepted upload ever reached disk; the rejected ones must not have left anything behind.
            Path userDir = UPLOAD_DIR.resolve(String.valueOf(user.getUserId()));
            try (var stream = Files.list(userDir)) {
                assertThat(stream).hasSize(1);
            }
            FileSystemUtils.deleteRecursively(userDir);
        }
    }

    private User insertUser() {
        User user = new User();
        user.setUsername("quota_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        user.setPasswordHash("$2a$10$abcdefghijklmnopqrstuv");
        user.setRole(Role.STUDENT.name());
        userMapper.insert(user);
        return user;
    }

    private void insertAsset(Long userId, int index) {
        FileAsset asset = new FileAsset();
        asset.setUserId(userId);
        asset.setOriginalName("existing-" + index + ".txt");
        asset.setStoredName(UUID.randomUUID() + ".txt");
        asset.setContentType("text/plain");
        asset.setSizeBytes(1L);
        asset.setSortOrder(index);
        asset.setCreatedAt(LocalDateTime.now());
        fileAssetMapper.insert(asset);
    }

    private static MockMultipartFile textFile() {
        return new MockMultipartFile(
                "file", "notes.md", "text/markdown", "hello".getBytes(StandardCharsets.UTF_8));
    }

    private static Path createUploadDir() {
        try {
            return Files.createTempDirectory("campus-notes-quota-test");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot create temp upload dir", e);
        }
    }
}
