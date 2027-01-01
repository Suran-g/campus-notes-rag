/**
 * 文件作用：验证 JwtAuthenticationFilter 在合法/非法 Bearer 令牌、数据库角色变化以及豁免路径下的认证行为是否正确。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 用 MockitoExtension 模拟 JwtService 与 UserMapper，配合 MockHttpServletRequest/Response 手工构造过滤器链调用 doFilter。
 * 2. 合法令牌用例在 FilterChain 断言 SecurityContextHolder 中已写入按数据库记录重建的 AuthUser 主体与 ROLE_STUDENT 权限。
 * 3. 降权用例让令牌 role=ADMIN 而数据库 role=STUDENT，断言主体与权限只保留 STUDENT（旧令牌不能继续行使管理员权限，且 username 也取数据库当前值）。
 * 4. 删除用例让 userMapper.selectById 返回 null，断言上下文为空；提升用例让令牌 role=STUDENT 而数据库 role=ADMIN，断言立即获得 ROLE_ADMIN。
 * 5. 非法令牌用例让 jwtService.parse 抛出 JwtException，断言上下文保持为空且不查库（异常不向链上抛出）。
 * 6. 通过 shouldNotFilter 断言 /api/auth/login 被跳过、/api/notes 需要过滤；每个用例后在 @AfterEach 中清空 SecurityContextHolder。
 */
package com.campus.notes.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import com.campus.notes.user.User;
import com.campus.notes.user.UserMapper;

import io.jsonwebtoken.JwtException;

import jakarta.servlet.FilterChain;

@ExtendWith(MockitoExtension.class)
class JwtAuthenticationFilterTest {

    @Mock
    JwtService jwtService;

    @Mock
    UserMapper userMapper;

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void setsAuthenticationForValidBearerToken() throws Exception {
        when(jwtService.parse("token"))
                .thenReturn(new AuthUser(7L, "alice", "STUDENT"));
        when(userMapper.selectById(7L)).thenReturn(user(7L, "alice", "STUDENT"));
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtService, userMapper);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/notes");
        request.addHeader("Authorization", "Bearer token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        FilterChain chain = (req, res) -> {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            assertThat(auth).isNotNull();
            assertThat(auth.getPrincipal()).isEqualTo(new AuthUser(7L, "alice", "STUDENT"));
            assertThat(auth.getAuthorities())
                    .extracting("authority")
                    .containsExactly("ROLE_STUDENT");
        };

        filter.doFilter(request, response, chain);
    }

    @Test
    void downgradedAdminTokenOnlyGetsCurrentDatabaseRole() throws Exception {
        // 令牌签发时是 ADMIN，但数据库中该用户已被降为 STUDENT
        when(jwtService.parse("stale-admin-token"))
                .thenReturn(new AuthUser(7L, "old-name", "ADMIN"));
        when(userMapper.selectById(7L)).thenReturn(user(7L, "alice", "STUDENT"));
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtService, userMapper);
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/ai/settings");
        request.addHeader("Authorization", "Bearer stale-admin-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        FilterChain chain = (req, res) -> {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            assertThat(auth).isNotNull();
            // 主体按数据库当前记录重建：username 与 role 都不采用令牌声明
            assertThat(auth.getPrincipal()).isEqualTo(new AuthUser(7L, "alice", "STUDENT"));
            assertThat(auth.getAuthorities())
                    .extracting("authority")
                    .containsExactly("ROLE_STUDENT");
        };

        filter.doFilter(request, response, chain);
    }

    @Test
    void promotedUserGetsDatabaseAdminRoleWithoutReLogin() throws Exception {
        // 令牌签发时是 STUDENT，但数据库中该用户已被提升为 ADMIN
        when(jwtService.parse("old-student-token"))
                .thenReturn(new AuthUser(7L, "alice", "STUDENT"));
        when(userMapper.selectById(7L)).thenReturn(user(7L, "alice", "ADMIN"));
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtService, userMapper);
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/ai/settings");
        request.addHeader("Authorization", "Bearer old-student-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        FilterChain chain = (req, res) -> {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            assertThat(auth).isNotNull();
            assertThat(auth.getPrincipal()).isEqualTo(new AuthUser(7L, "alice", "ADMIN"));
            assertThat(auth.getAuthorities())
                    .extracting("authority")
                    .containsExactly("ROLE_ADMIN");
        };

        filter.doFilter(request, response, chain);
    }

    @Test
    void deletedUserTokenLeavesContextEmpty() throws Exception {
        when(jwtService.parse("deleted-user-token"))
                .thenReturn(new AuthUser(8L, "gone", "ADMIN"));
        when(userMapper.selectById(8L)).thenReturn(null);
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtService, userMapper);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/notes");
        request.addHeader("Authorization", "Bearer deleted-user-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        FilterChain chain = (req, res) ->
                assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        filter.doFilter(request, response, chain);
    }

    @Test
    void invalidTokenLeavesContextEmpty() throws Exception {
        when(jwtService.parse("bad")).thenThrow(new JwtException("bad") {});
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtService, userMapper);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/notes");
        request.addHeader("Authorization", "Bearer bad");
        MockHttpServletResponse response = new MockHttpServletResponse();

        FilterChain chain = (req, res) ->
                assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        filter.doFilter(request, response, chain);
        verifyNoInteractions(userMapper);
    }

    @Test
    void skipsAuthEndpoints() {
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtService, userMapper);
        assertThat(filter.shouldNotFilter(new MockHttpServletRequest("POST", "/api/auth/login")))
                .isTrue();
        assertThat(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/api/notes")))
                .isFalse();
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
