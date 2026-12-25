/**
 * 文件作用：对外暴露 /api/files 下的文件列表、上传、下载、删除 REST 接口。
 * 所属层次：接口层（Controller）
 * 代码逻辑：
 * 1. 构造注入 FileStorageService 与 RateLimitService，全部接口通过 @AuthenticationPrincipal 取 AuthUser，再由 currentUserId 统一提取 userId，为 null 时抛 UNAUTHORIZED。
 * 2. list 返回 ApiResponse 包裹的 FileListResponse；upload 接收 multipart 的 file 字段，先按用户走 FILE_UPLOAD 限流（每分钟 20 次，超限抛 TOO_MANY_REQUESTS），成功后以 201 CREATED 返回 FileResponse。
 * 3. download 先用服务层完成归属校验拿到 FileDownload，再拼 Content-Disposition（UTF-8 文件名）与 contentLength，contentType 解析失败降级为 application/octet-stream。
 * 4. delete 直接返回服务层删除结果包装的 FileDeleteResponse；所有业务异常由全局异常处理器统一转成 ApiResponse/BusinessException 语义。
 */
package com.campus.notes.file;

import java.nio.charset.StandardCharsets;

import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.campus.notes.auth.AuthUser;
import com.campus.notes.common.ApiResponse;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.common.RateLimitService;
import com.campus.notes.file.dto.FileDeleteResponse;
import com.campus.notes.file.dto.FileDownload;
import com.campus.notes.file.dto.FileListResponse;
import com.campus.notes.file.dto.FileOrderRequest;
import com.campus.notes.file.dto.FileResponse;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/files")
public class FileController {

    private final FileStorageService fileStorageService;
    private final RateLimitService rateLimitService;

    public FileController(FileStorageService fileStorageService, RateLimitService rateLimitService) {
        this.fileStorageService = fileStorageService;
        this.rateLimitService = rateLimitService;
    }

    @GetMapping
    public ApiResponse<FileListResponse> list(@AuthenticationPrincipal AuthUser authUser) {
        return ApiResponse.ok(new FileListResponse(
                fileStorageService.list(currentUserId(authUser))));
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<FileResponse>> upload(
            @AuthenticationPrincipal AuthUser authUser,
            @RequestParam(name = "file", required = false) MultipartFile file) {
        Long userId = currentUserId(authUser);
        if (!rateLimitService.tryAcquire(userId, RateLimitService.Action.FILE_UPLOAD)) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS,
                    "上传过于频繁，请稍后再试");
        }
        FileResponse response = fileStorageService.upload(userId, file);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(response));
    }

    @GetMapping("/{fileId}/download")
    public ResponseEntity<Resource> download(
            @AuthenticationPrincipal AuthUser authUser,
            @PathVariable("fileId") Long fileId) {
        FileDownload download = fileStorageService.download(currentUserId(authUser), fileId);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(download.originalName(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .contentType(parseMediaType(download.contentType()))
                .contentLength(download.contentLength())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .body(download.resource());
    }

    @DeleteMapping("/{fileId}")
    public ApiResponse<FileDeleteResponse> delete(
            @AuthenticationPrincipal AuthUser authUser,
            @PathVariable("fileId") Long fileId) {
        return ApiResponse.ok(fileStorageService.delete(currentUserId(authUser), fileId));
    }

    @PutMapping("/order")
    public ApiResponse<FileListResponse> reorder(
            @AuthenticationPrincipal AuthUser authUser,
            @Valid @RequestBody FileOrderRequest request) {
        return ApiResponse.ok(new FileListResponse(
                fileStorageService.reorder(currentUserId(authUser), request.fileIds())));
    }

    private static MediaType parseMediaType(String value) {
        try {
            return MediaType.parseMediaType(value);
        } catch (InvalidMediaTypeException e) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    private static Long currentUserId(AuthUser authUser) {
        if (authUser == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return authUser.userId();
    }
}
