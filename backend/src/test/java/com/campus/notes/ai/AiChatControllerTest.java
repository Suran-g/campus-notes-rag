/**
 * 文件作用：验证 AI 配置接口的权限边界（学生只读/管理员可写）、请求校验与响应脱敏。
 * 所属层次：测试层（JUnit 测试）
 */
package com.campus.notes.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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

import com.campus.notes.ai.dto.AiChatMessageResponse;
import com.campus.notes.ai.dto.AiChatResponse;
import com.campus.notes.ai.dto.AiChatSessionResponse;
import com.campus.notes.ai.dto.AiChatSessionSummaryResponse;
import com.campus.notes.ai.dto.AiSettingsResponse;
import com.campus.notes.ai.dto.AiSourceResponse;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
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
    AiChatSessionService aiChatSessionService;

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

    private void allowRateLimit() {
        lenient().when(rateLimitService.tryAcquire(anyLong(), any())).thenReturn(true);
    }

    private static AiSettingsResponse maskedResponse(boolean canEdit) {
        return new AiSettingsResponse("deepseek", "https://api.deepseek.com", "deepseek-chat",
                true, "••••••••", "runtime", true, canEdit,
                LocalDateTime.of(2026, 12, 22, 10, 0));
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

    private static String chatBody(String extra) {
        return "{\"question\":\"极限的定义是什么？\",\"topK\":3" + extra + "}";
    }

    private static final AiChatSessionService.RecordedTurn TURN = new AiChatSessionService.RecordedTurn(77L, 78L);

    @Test
    void chatCreatesSessionAndReturnsIds() throws Exception {
        setUser(STUDENT);
        allowRateLimit();
        when(aiChatService.ask(eq(2L), eq("极限的定义是什么？"), eq(3)))
                .thenReturn(new AiChatResponse("极限是……", List.of()));
        when(aiChatSessionService.completeTurn(eq(2L), isNull(), eq("极限的定义是什么？"), eq(3),
                eq("极限是……"), any(), isNull(), isNull())).thenReturn(TURN);

        mockMvc.perform(post("/api/ai/chat")
                        .contentType(MediaType.APPLICATION_JSON).content(chatBody(""))
                        .with(authentication(authFor(STUDENT))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("done"))
                .andExpect(jsonPath("$.data.sessionId").value("77"))
                .andExpect(jsonPath("$.data.assistantMessageId").value("78"))
                .andExpect(jsonPath("$.data.answer").value("极限是……"));
    }

    @Test
    void chatRecordsFailedAnswerAndReturnsItAsRetryable() throws Exception {
        setUser(STUDENT);
        allowRateLimit();
        when(aiChatService.ask(eq(2L), any(), anyInt()))
                .thenThrow(new BusinessException(ErrorCode.INTERNAL_ERROR, "AI 服务暂时不可用，请稍后重试"));
        when(aiChatSessionService.completeTurn(eq(2L), eq(9L), any(), eq(3), isNull(), isNull(),
                eq("AI 服务暂时不可用，请稍后重试"), eq(5L)))
                .thenReturn(new AiChatSessionService.RecordedTurn(9L, 12L));

        mockMvc.perform(post("/api/ai/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(chatBody(",\"sessionId\":9,\"retryMessageId\":5"))
                        .with(authentication(authFor(STUDENT))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("error"))
                .andExpect(jsonPath("$.data.sessionId").value("9"))
                .andExpect(jsonPath("$.data.assistantMessageId").value("12"))
                .andExpect(jsonPath("$.data.errorMessage").value("AI 服务暂时不可用，请稍后重试"))
                .andExpect(jsonPath("$.data.answer").doesNotExist());
    }

    @Test
    void chatDoesNotRecordNonAiFailures() throws Exception {
        setUser(STUDENT);
        allowRateLimit();
        when(aiChatService.ask(eq(2L), any(), anyInt()))
                .thenThrow(new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "AI 问答请求过于频繁"));

        mockMvc.perform(post("/api/ai/chat")
                        .contentType(MediaType.APPLICATION_JSON).content(chatBody(""))
                        .with(authentication(authFor(STUDENT))))
                .andExpect(status().isTooManyRequests());

        verify(aiChatSessionService, never()).completeTurn(anyLong(), any(), any(), anyInt(), any(),
                any(), any(), any());
    }

    @Test
    void chatRejectsRetryWithoutSession() throws Exception {
        setUser(STUDENT);
        allowRateLimit();
        mockMvc.perform(post("/api/ai/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(chatBody(",\"retryMessageId\":5"))
                        .with(authentication(authFor(STUDENT))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PARAM_INVALID"));

        verify(aiChatService, never()).ask(anyLong(), any(), any());
        verify(aiChatSessionService, never()).completeTurn(anyLong(), any(), any(), anyInt(), any(),
                any(), any(), any());
    }

    @Test
    void foreignSessionIsRejectedBeforeCallingTheModel() throws Exception {
        setUser(STUDENT);
        allowRateLimit();
        doThrow(new BusinessException(ErrorCode.RESOURCE_NOT_FOUND))
                .when(aiChatSessionService).requireAppendableSession(2L, 9L);

        mockMvc.perform(post("/api/ai/chat")
                        .contentType(MediaType.APPLICATION_JSON).content(chatBody(",\"sessionId\":9"))
                        .with(authentication(authFor(STUDENT))))
                .andExpect(status().isNotFound());

        verify(aiChatService, never()).ask(anyLong(), any(), any());
    }

    @Test
    void sessionsEndpointsAreUserScoped() throws Exception {
        setUser(STUDENT);
        setUser(STUDENT);
        LocalDateTime now = LocalDateTime.of(2026, 12, 24, 9, 0);
        when(aiChatSessionService.listSessions(2L)).thenReturn(List.of(
                new AiChatSessionSummaryResponse(9L, "极限的定义", 3, 2, now, now)));
        when(aiChatSessionService.getSession(2L, 9L)).thenReturn(new AiChatSessionResponse(
                9L, "极限的定义", 3,
                List.of(new AiChatMessageResponse(1L, "user", "极限的定义是什么？", List.of(), "done", now),
                        new AiChatMessageResponse(2L, "assistant", "极限是……",
                                List.of(new AiSourceResponse(3L, "高数", "极限", 0.9)), "done", now)),
                now, now));

        mockMvc.perform(get("/api/ai/sessions").with(authentication(authFor(STUDENT))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].sessionId").value("9"))
                .andExpect(jsonPath("$.data[0].messageCount").value(2));

        mockMvc.perform(get("/api/ai/sessions/9").with(authentication(authFor(STUDENT))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.messages[1].sources[0].noteId").value("3"));

        mockMvc.perform(delete("/api/ai/sessions/9").with(authentication(authFor(STUDENT))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(true));
        verify(aiChatSessionService).deleteSession(2L, 9L);
    }
}
