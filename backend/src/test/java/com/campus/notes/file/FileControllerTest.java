/**
 * 文件作用：以 MockMvc 切片测试文件接口 FileController 的路由、响应包装与异常映射是否正确。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 用 @WebMvcTest(FileController.class) 只装配该控制器，并用 @MockitoBean 替换 FileStorageService，避免真实落盘。
 * 2. 配置 @AutoConfigureMockMvc(addFilters = false) 关闭安全过滤器链，再由 @BeforeEach 直接向 TestSecurityContextHolder 放入 AuthUser(9L) 认证对象，让控制器拿到当前用户；@AfterEach 清理上下文。
 * 3. list/upload/download/delete 分别断言 JSON 包装体的 code 与 data 字段，重点校验 Long 型 fileId 被序列化为字符串（如 "12"）。
 * 4. download 用例校验 Content-Type、Content-Length 以及 Content-Disposition 中的 attachment 与 filename*=UTF-8'' 编码。
 * 5. 通过 @Import(GlobalExceptionHandler.class) 引入全局异常处理器，验证跨用户访问时抛出的 BusinessException(RESOURCE_NOT_FOUND) 被映射为 404 与对应错误码。
 * 6. upload 用例同时覆盖 FILE_UPLOAD 限流：放行时返回 201，超限（tryAcquire 返回 false）被映射为 429 TOO_MANY_REQUESTS 且不再触达服务层。
 */
package com.campus.notes.file;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.multipart.MultipartFile;

import com.campus.notes.auth.AuthUser;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.common.GlobalExceptionHandler;
import com.campus.notes.common.RateLimitService;
import com.campus.notes.file.dto.FileDeleteResponse;
import com.campus.notes.file.dto.FileDownload;
import com.campus.notes.file.dto.FileResponse;

@WebMvcTest(FileController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import(GlobalExceptionHandler.class)
class FileControllerTest {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    FileStorageService fileStorageService;

    @MockitoBean
    RateLimitService rateLimitService;

    private Authentication authentication;

    @BeforeEach
    void setUpSecurityContext() {
        authentication = new UsernamePasswordAuthenticationToken(
                new AuthUser(9L, "alice", "STUDENT"), null,
                List.of(new SimpleGrantedAuthority("ROLE_STUDENT")));
        TestSecurityContextHolder.setAuthentication(authentication);
        // 默认放行限流；个别用例按需覆盖为 false。lenient 避免未走到上传的用例报未使用打桩
        lenient().when(rateLimitService.tryAcquire(anyLong(), eq(RateLimitService.Action.FILE_UPLOAD)))
                .thenReturn(true);
    }

    @AfterEach
    void clearSecurityContext() {
        TestSecurityContextHolder.clearContext();
    }

    @Test
    void listReturnsItemsWithStringFileId() throws Exception {
        when(fileStorageService.list(9L)).thenReturn(List.of(new FileResponse(
                12L, "notes.txt", "text/plain", 7L, LocalDateTime.of(2026, 11, 30, 10, 0))));

        mockMvc.perform(get("/api/files").with(authentication(authentication)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.items[0].fileId").value("12"))
                .andExpect(jsonPath("$.data.items[0].name").value("notes.txt"))
                .andExpect(jsonPath("$.data.items[0].size").value(7));
    }

    @Test
    void uploadReturnsCreatedMetadata() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "notes.txt", "text/plain", "content".getBytes(StandardCharsets.UTF_8));
        when(fileStorageService.upload(eq(9L), any(MultipartFile.class)))
                .thenReturn(new FileResponse(12L, "notes.txt", "text/plain", 7L, LocalDateTime.now()));

        mockMvc.perform(multipart("/api/files").file(file).with(authentication(authentication)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.fileId").value("12"))
                .andExpect(jsonPath("$.data.name").value("notes.txt"));
    }

    @Test
    void uploadRejectsWith429WhenUploadRateLimitReached() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "notes.txt", "text/plain", "content".getBytes(StandardCharsets.UTF_8));
        when(rateLimitService.tryAcquire(9L, RateLimitService.Action.FILE_UPLOAD)).thenReturn(false);

        mockMvc.perform(multipart("/api/files").file(file).with(authentication(authentication)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));

        verifyNoInteractions(fileStorageService);
    }

    @Test
    void downloadReturnsAttachmentWithUtf8Filename() throws Exception {
        ByteArrayResource resource = new ByteArrayResource("content".getBytes(StandardCharsets.UTF_8));
        when(fileStorageService.download(9L, 12L)).thenReturn(new FileDownload(
                resource, "课程 笔记.txt", "text/plain", 7L));

        mockMvc.perform(get("/api/files/12/download").with(authentication(authentication)))
                .andExpect(status().isOk())
                .andExpect(content().contentType("text/plain"))
                .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, 7L))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("attachment")))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("filename*=UTF-8''")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", containsString("sandbox")))
                .andExpect(content().bytes(resource.getByteArray()));
    }

    @Test
    void deleteReturnsDeletedFlag() throws Exception {
        when(fileStorageService.delete(9L, 12L)).thenReturn(new FileDeleteResponse(true));

        mockMvc.perform(delete("/api/files/12").with(authentication(authentication)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(true));
    }

    @Test
    void reorderReturnsItemsInSubmittedOrder() throws Exception {
        when(fileStorageService.reorder(9L, List.of(2L, 1L)))
                .thenReturn(List.of(
                        new FileResponse(2L, "b.txt", "text/plain", 2L,
                                LocalDateTime.of(2026, 12, 1, 10, 0)),
                        new FileResponse(1L, "a.txt", "text/plain", 1L,
                                LocalDateTime.of(2026, 12, 2, 10, 0))));

        mockMvc.perform(put("/api/files/order")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fileIds\":[\"2\",\"1\"]}")
                        .with(authentication(authentication)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.items[0].fileId").value("2"))
                .andExpect(jsonPath("$.data.items[1].fileId").value("1"));
    }

    @Test
    void reorderRejectsEmptyList() throws Exception {
        mockMvc.perform(put("/api/files/order")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fileIds\":[]}")
                        .with(authentication(authentication)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PARAM_INVALID"));
    }

    @Test
    void foreignFileReturns404() throws Exception {
        when(fileStorageService.download(9L, 99L))
                .thenThrow(new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));

        mockMvc.perform(get("/api/files/99/download").with(authentication(authentication)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
    }
}
