/**
 * 文件作用：验证 AI 配置接口的权限边界（学生只读/管理员可写）、请求校验与响应脱敏。
 * 所属层次：测试层（JUnit 测试）
 */
package com.campus.notes.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.campus.notes.ai.dto.AiSettingsResponse;
import com.campus.notes.ai.dto.AiSettingsTestRequest;
import com.campus.notes.ai.dto.AiSettingsUpdateRequest;
import com.campus.notes.auth.AuthUser;
import com.campus.notes.common.GlobalExceptionHandler;
import com.campus.notes.common.RateLimitService;

@WebMvcTest(AiChatController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import(GlobalExceptionHandler.class)
class AiChatControllerTest {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    AiChatService aiChatService;

    @MockitoBean
    RateLimitService rateLimitService;

    @MockitoBean
    AiSettingsService aiSettingsService;

    @MockitoBean
    AiUsageService aiUsageService;

    private static final AuthUser ADMIN = new AuthUser(1L, "admin", "ADMIN");
    private static final AuthUser STUDENT = new AuthUser(2L, "alice", "STUDENT");

    private static Authentication authFor(AuthUser user) {
        return new UsernamePasswordAuthenticationToken(
                user, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + user.role())));
    }

    private static void setUser(AuthUser user) {
        TestSecurityContextHolder.setAuthentication(authFor(user));
    }

    @AfterEach
    void clearSecurityContext() {
        TestSecurityContextHolder.clearContext();
    }

    private static AiSettingsResponse maskedResponse(boolean canEdit) {
        return new AiSettingsResponse("deepseek", "https://api.deepseek.com", "deepseek-chat",
                true, "••••••••", "runtime", true, canEdit,
                LocalDateTime.of(2026, 12, 22, 10, 0));
    }

    @Test
    void quotaDeniedReturnsTooManyRequestsWithoutCallingChatService() throws Exception {
        setUser(STUDENT);
        when(rateLimitService.tryAcquire(any(Long.class), any(RateLimitService.Action.class))).thenReturn(true);
        when(aiUsageService.tryRecord(eq(STUDENT.userId()), any(LocalDate.class)))
                .thenReturn(false);
        when(aiUsageService.exceededKind(eq(STUDENT.userId()), any(LocalDate.class)))
                .thenReturn(AiUsageService.QuotaKind.USER);

        mockMvc.perform(post("/api/ai/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"你好\"}")
                        .with(authentication(authFor(STUDENT))))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"))
                .andExpect(jsonPath("$.message").value("您今日的 AI 问答额度已用完，请明天再试"));

        verifyNoInteractions(aiChatService);
    }

    @Test
    void globalQuotaDeniedUsesGlobalMessage() throws Exception {
        setUser(STUDENT);
        when(rateLimitService.tryAcquire(any(Long.class), any(RateLimitService.Action.class))).thenReturn(true);
        when(aiUsageService.tryRecord(eq(STUDENT.userId()), any(LocalDate.class)))
                .thenReturn(false);
        when(aiUsageService.exceededKind(eq(STUDENT.userId()), any(LocalDate.class)))
                .thenReturn(AiUsageService.QuotaKind.GLOBAL);

        mockMvc.perform(post("/api/ai/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"你好\"}")
                        .with(authentication(authFor(STUDENT))))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.message").value("全站今日 AI 问答额度已用完，请明天再试"));

        verifyNoInteractions(aiChatService);
    }

    @Test
    void studentCanReadSettingsButCannotEdit() throws Exception {
        setUser(STUDENT);
        when(aiSettingsService.get(STUDENT)).thenReturn(maskedResponse(false));

        mockMvc.perform(get("/api/ai/settings").with(authentication(authFor(STUDENT))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.configured").value(true))
                .andExpect(jsonPath("$.data.apiKeyMasked").value("••••••••"))
                .andExpect(jsonPath("$.data.apiKeySource").value("runtime"))
                .andExpect(jsonPath("$.data.runtimeOverride").value(true))
                .andExpect(jsonPath("$.data.canEdit").value(false));

        String body = mockMvc.perform(get("/api/ai/settings")
                        .with(authentication(authFor(STUDENT))))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("sk-real-secret");
    }

    @Test
    void studentCannotUpdateClearOrTestSettings() throws Exception {
        setUser(STUDENT);
        String updateBody = "{\"provider\":\"deepseek\",\"baseUrl\":\"https://api.deepseek.com\","
                + "\"model\":\"deepseek-chat\",\"apiKey\":\"sk-test\"}";

        mockMvc.perform(patch("/api/ai/settings")
                        .contentType(MediaType.APPLICATION_JSON).content(updateBody)
                        .with(authentication(authFor(STUDENT))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(delete("/api/ai/settings").with(authentication(authFor(STUDENT))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(post("/api/ai/settings/test")
                        .contentType(MediaType.APPLICATION_JSON).content("{}")
                        .with(authentication(authFor(STUDENT))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        verifyNoInteractions(aiSettingsService);
    }

    @Test
    void adminCanUpdateSettingsAndResponseStaysMasked() throws Exception {
        setUser(ADMIN);
        when(aiSettingsService.update(eq(ADMIN), any(AiSettingsUpdateRequest.class)))
                .thenReturn(maskedResponse(true));

        mockMvc.perform(patch("/api/ai/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"deepseek\",\"baseUrl\":\"https://api.deepseek.com\","
                                + "\"model\":\"deepseek-chat\",\"apiKey\":\"sk-new-secret\"}")
                        .with(authentication(authFor(ADMIN))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.apiKeyMasked").value("••••••••"))
                .andExpect(jsonPath("$.data.canEdit").value(true))
                .andExpect(jsonPath("$.data.configured").value(true));
    }

    @Test
    void adminUpdateRejectsMissingFields() throws Exception {
        setUser(ADMIN);
        mockMvc.perform(patch("/api/ai/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"deepseek\"}")
                        .with(authentication(authFor(ADMIN))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PARAM_INVALID"));

        verify(aiSettingsService, never()).update(any(), any());
    }

    @Test
    void adminCanClearAndTestSettings() throws Exception {
        setUser(ADMIN);
        when(aiSettingsService.clear(ADMIN)).thenReturn(maskedResponse(true));

        mockMvc.perform(delete("/api/ai/settings").with(authentication(authFor(ADMIN))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.runtimeOverride").value(true));

        mockMvc.perform(post("/api/ai/settings/test")
                        .contentType(MediaType.APPLICATION_JSON).content("{}")
                        .with(authentication(authFor(ADMIN))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ok").value(true));

        verify(aiSettingsService).testConnection(eq(ADMIN), any(AiSettingsTestRequest.class));
    }
}
