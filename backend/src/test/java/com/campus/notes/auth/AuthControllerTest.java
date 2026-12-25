/**
 * 文件作用：以 WebMvcTest 切片验证 AuthController 的注册、登录、当前用户接口的 HTTP 契约与错误码映射。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 用 @WebMvcTest(AuthController.class) 只加载 MVC 切片，AuthService 由 @MockitoBean 打桩，并 @Import 全局异常处理器。
 * 2. @AutoConfigureMockMvc(addFilters = false) 关闭安全过滤器链，认证信息改由 authentication() 请求后处理器与 TestSecurityContextHolder 直接注入。
 * 3. 覆盖正常路径：注册返回 201 且 userId 序列化为字符串，登录返回 accessToken 且用户信息不含 username。
 * 4. 覆盖验证码端点（200 + no-store + 契约字段）、登录/注册缺验证码字段 400 与 CAPTCHA_INVALID 映射。
 * 5. 覆盖认证限流：注册/验证码超限返回 429 TOO_MANY_REQUESTS 且不再进入业务层；登录限流由服务层判定并传下来源 IP；验证码限流键带来源 IP。
 * 6. me 接口用例手工向 TestSecurityContextHolder 写入认证，使 @AuthenticationPrincipal 能解析出当前用户。
 * 7. 每个用例后清空 TestSecurityContextHolder，防止安全上下文在测试间泄漏。
 */
package com.campus.notes.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.campus.notes.auth.dto.AuthResponse;
import com.campus.notes.auth.dto.CaptchaResponse;
import com.campus.notes.auth.dto.LoginUserResponse;
import com.campus.notes.auth.dto.UserResponse;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ClientIpResolver;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.common.GlobalExceptionHandler;
import com.campus.notes.common.RateLimitService;

@WebMvcTest(AuthController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import({GlobalExceptionHandler.class, ClientIpResolver.class})
class AuthControllerTest {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    AuthService authService;

    @MockitoBean
    CaptchaService captchaService;

    @MockitoBean
    RateLimitService rateLimitService;

    @BeforeEach
    void allowAuthRateLimits() {
        // 默认放行限流，个别用例按需覆盖为 false；lenient 避免参数校验先失败时产生未使用打桩
        lenient().when(rateLimitService.tryAcquire(anyString(), any())).thenReturn(true);
    }

    @AfterEach
    void clearSecurityContext() {
        TestSecurityContextHolder.clearContext();
    }

    @Test
    void registerReturns201AndStringUserId() throws Exception {
        when(authService.register(any()))
                .thenReturn(new UserResponse(9L, "alice", "STUDENT"));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"12345678\","
                                + "\"captchaId\":\"captcha-1\",\"captchaCode\":\"9K7A\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.userId").value("9"))
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    void registerWithoutCaptchaFieldsReturns400() throws Exception {
        // 旧客户端不带验证码字段的请求体必须被拒绝，防止绕过人机校验
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"12345678\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PARAM_INVALID"));
    }

    @Test
    void registerInvalidCaptchaReturns400() throws Exception {
        when(authService.register(any()))
                .thenThrow(new BusinessException(ErrorCode.CAPTCHA_INVALID));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"12345678\","
                                + "\"captchaId\":\"captcha-1\",\"captchaCode\":\"ZZZZ\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CAPTCHA_INVALID"));
    }

    @Test
    void loginReturnsUserWithoutUsername() throws Exception {
        when(authService.login(any(), anyString()))
                .thenReturn(new AuthResponse("token", 86400, new LoginUserResponse(9L, "STUDENT")));

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"12345678\","
                                + "\"captchaId\":\"captcha-1\",\"captchaCode\":\"9K7A\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").value("token"))
                .andExpect(jsonPath("$.data.user.userId").value("9"))
                .andExpect(jsonPath("$.data.user.username").doesNotExist());

        verify(authService).login(any(), eq("127.0.0.1"));
    }

    @Test
    void loginWithoutCaptchaFieldsReturns400() throws Exception {
        // 旧客户端不带验证码字段的请求体必须被拒绝，防止绕过人机校验
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"12345678\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PARAM_INVALID"));
    }

    @Test
    void invalidCaptchaReturns400() throws Exception {
        when(authService.login(any(), anyString()))
                .thenThrow(new BusinessException(ErrorCode.CAPTCHA_INVALID));

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"12345678\","
                                + "\"captchaId\":\"captcha-1\",\"captchaCode\":\"ZZZZ\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CAPTCHA_INVALID"));
    }

    @Test
    void invalidBodyReturns400() throws Exception {
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"ab\",\"password\":\"short\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PARAM_INVALID"));
    }

    @Test
    void invalidUsernameCharactersReturns400() throws Exception {
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"bad name\",\"password\":\"12345678\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PARAM_INVALID"));
    }

    @Test
    void missingFieldsReturns400() throws Exception {
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PARAM_INVALID"));
    }

    @Test
    void malformedJsonReturns400() throws Exception {
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PARAM_INVALID"));
    }

    @Test
    void duplicateUsernameReturns409() throws Exception {
        when(authService.register(any()))
                .thenThrow(new BusinessException(ErrorCode.USERNAME_EXISTS));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"12345678\","
                                + "\"captchaId\":\"captcha-1\",\"captchaCode\":\"9K7A\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USERNAME_EXISTS"));
    }

    @Test
    void wrongPasswordReturns401() throws Exception {
        when(authService.login(any(), anyString()))
                .thenThrow(new BusinessException(ErrorCode.AUTH_FAILED));

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"wrong-pass\","
                                + "\"captchaId\":\"captcha-1\",\"captchaCode\":\"9K7A\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_FAILED"));
    }

    @Test
    void captchaReturnsImageWithNoStoreHeader() throws Exception {
        when(captchaService.next())
                .thenReturn(new CaptchaResponse("captcha-1", "data:image/png;base64,QUJD"));

        mockMvc.perform(get("/api/auth/captcha"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.captchaId").value("captcha-1"))
                .andExpect(jsonPath("$.data.image").value("data:image/png;base64,QUJD"))
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    void captchaRateLimitIsKeyedByClientIp() throws Exception {
        when(captchaService.next())
                .thenReturn(new CaptchaResponse("captcha-1", "data:image/png;base64,QUJD"));

        mockMvc.perform(get("/api/auth/captcha"))
                .andExpect(status().isOk());

        // MockMvc 默认直连地址 127.0.0.1，验证限流键带上了来源 IP
        verify(rateLimitService).tryAcquire("captcha:127.0.0.1", RateLimitService.Action.CAPTCHA);
    }

    @Test
    void captchaRateLimitedReturns429() throws Exception {
        when(rateLimitService.tryAcquire(eq("captcha:127.0.0.1"), eq(RateLimitService.Action.CAPTCHA)))
                .thenReturn(false);

        mockMvc.perform(get("/api/auth/captcha"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
    }

    @Test
    void loginRateLimitedByServiceReturns429() throws Exception {
        // 登录限流由服务层在验证码校验通过后判定，控制器负责传递来源 IP 并映射错误码
        when(authService.login(any(), eq("127.0.0.1")))
                .thenThrow(new BusinessException(ErrorCode.TOO_MANY_REQUESTS,
                        "登录请求过于频繁，请稍后重试"));

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"12345678\","
                                + "\"captchaId\":\"captcha-1\",\"captchaCode\":\"9K7A\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));

        verify(authService).login(any(), eq("127.0.0.1"));
    }

    @Test
    void registerRateLimitedReturns429() throws Exception {
        when(rateLimitService.tryAcquire(eq("register:127.0.0.1"), eq(RateLimitService.Action.REGISTER)))
                .thenReturn(false);

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"12345678\","
                                + "\"captchaId\":\"captcha-1\",\"captchaCode\":\"9K7A\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));

        verify(authService, never()).register(any());
    }

    @Test
    void meReturnsCurrentUser() throws Exception {
        when(authService.me(any()))
                .thenReturn(new UserResponse(9L, "alice", "STUDENT"));
        var authentication = new UsernamePasswordAuthenticationToken(
                new AuthUser(9L, "alice", "STUDENT"), null,
                List.of(new SimpleGrantedAuthority("ROLE_STUDENT")));
        // addFilters = false skips SecurityContextHolderFilter, which would normally load
        // the context saved by the authentication(...) post-processor. Populate the holder
        // directly so @AuthenticationPrincipal can resolve the principal.
        TestSecurityContextHolder.setAuthentication(authentication);

        mockMvc.perform(get("/api/auth/me").with(authentication(authentication)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").value("9"))
                .andExpect(jsonPath("$.data.username").value("alice"));
    }
}
