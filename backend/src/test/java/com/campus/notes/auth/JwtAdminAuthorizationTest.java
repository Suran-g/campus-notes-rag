/**
 * 文件作用：用真实 Spring Security 过滤链 + 控制器切片验证旧令牌在角色降权/用户删除后的管理员端点访问结果（#167）。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. @WebMvcTest(AiChatController.class) 并导入 SecurityConfig 与 GlobalExceptionHandler，开启安全过滤链；
 *    JwtService、UserMapper 与 AI 服务均用 @MockitoBean 隔离，不连接数据库、不修改真实用户角色。
 * 2. downgradedAdminTokenIsForbiddenOnAdminEndpoints：令牌 role=ADMIN，但 userMapper 返回数据库当前 role=STUDENT，
 *    断言 PATCH/DELETE /api/ai/settings 返回 403 FORBIDDEN，且不会调用 AiSettingsService。
 * 3. deletedUserTokenIsUnauthorized：userMapper.selectById 返回 null，断言旧令牌访问读取与写入端点均为 401 UNAUTHORIZED。
 * 4. promotedUserGetsAdminRightsImmediately：令牌 role=STUDENT，但数据库 role=ADMIN，断言 GET 响应 canEdit=true，
 *    且传给 AiSettingsService 的主体角色为数据库当前值 ADMIN，证明 /auth/me 与权限判断使用同一份数据库角色。
 */
package com.campus.notes.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.campus.notes.ai.AiChatController;
import com.campus.notes.ai.AiChatService;
import com.campus.notes.ai.AiSettingsService;
import com.campus.notes.ai.dto.AiSettingsResponse;
import com.campus.notes.common.GlobalExceptionHandler;
import com.campus.notes.common.RateLimitService;
import com.campus.notes.config.SecurityConfig;
import com.campus.notes.user.User;
import com.campus.notes.user.UserMapper;

@WebMvcTest(AiChatController.class)
@AutoConfigureMockMvc
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
class JwtAdminAuthorizationTest {

    private static final String UPDATE_BODY = "{\"provider\":\"deepseek\","
            + "\"baseUrl\":\"https://api.deepseek.com\",\"model\":\"deepseek-chat\","
            + "\"apiKey\":\"sk-test\"}";

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    JwtService jwtService;

    @MockitoBean
    UserMapper userMapper;

    @MockitoBean
    AiChatService aiChatService;

    @MockitoBean
    RateLimitService rateLimitService;

    @MockitoBean
    AiSettingsService aiSettingsService;

    @Test
    void downgradedAdminTokenIsForbiddenOnAdminEndpoints() throws Exception {
        when(jwtService.parse("stale-admin-token"))
                .thenReturn(new AuthUser(7L, "alice", "ADMIN"));
        when(userMapper.selectById(7L)).thenReturn(user(7L, "alice", "STUDENT"));

        mockMvc.perform(patch("/api/ai/settings")
                        .header("Authorization", "Bearer stale-admin-token")
                        .contentType(MediaType.APPLICATION_JSON).content(UPDATE_BODY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(delete("/api/ai/settings")
                        .header("Authorization", "Bearer stale-admin-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        verifyNoInteractions(aiSettingsService);
    }

    @Test
    void deletedUserTokenIsUnauthorized() throws Exception {
        when(jwtService.parse("deleted-user-token"))
                .thenReturn(new AuthUser(8L, "gone", "ADMIN"));
        when(userMapper.selectById(8L)).thenReturn(null);

        mockMvc.perform(get("/api/ai/settings")
                        .header("Authorization", "Bearer deleted-user-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mockMvc.perform(patch("/api/ai/settings")
                        .header("Authorization", "Bearer deleted-user-token")
                        .contentType(MediaType.APPLICATION_JSON).content(UPDATE_BODY))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        verifyNoInteractions(aiSettingsService);
    }

    @Test
    void promotedUserGetsAdminRightsImmediately() throws Exception {
        when(jwtService.parse("old-student-token"))
                .thenReturn(new AuthUser(7L, "alice", "STUDENT"));
        when(userMapper.selectById(7L)).thenReturn(user(7L, "alice", "ADMIN"));
        when(aiSettingsService.get(any(AuthUser.class))).thenReturn(new AiSettingsResponse(
                "deepseek", "https://api.deepseek.com", "deepseek-chat", true,
                "••••••••", "runtime", true, true, null));

        mockMvc.perform(get("/api/ai/settings")
                        .header("Authorization", "Bearer old-student-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canEdit").value(true))
                .andExpect(jsonPath("$.data.baseUrl").value("https://api.deepseek.com"));

        ArgumentCaptor<AuthUser> actorCaptor = ArgumentCaptor.forClass(AuthUser.class);
        verify(aiSettingsService).get(actorCaptor.capture());
        assertThat(actorCaptor.getValue()).isEqualTo(new AuthUser(7L, "alice", "ADMIN"));
    }

    private static User user(Long userId, String username, String role) {
        User user = new User();
        user.setUserId(userId);
        user.setUsername(username);
        user.setRole(role);
        user.setPasswordHash("hashed");
        return user;
    }
}
