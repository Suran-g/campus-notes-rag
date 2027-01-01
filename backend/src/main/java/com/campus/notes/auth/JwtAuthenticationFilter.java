/**
 * 文件作用：逐个请求解析 Authorization 中的 Bearer JWT，按数据库当前用户与角色重建认证身份并写入 SecurityContext。
 * 所属层次：安全组件（过滤器/认证入口/鉴权处理器）
 * 代码逻辑：
 * 1. 继承 OncePerRequestFilter，shouldNotFilter 对 /api/auth/register 与 /api/auth/login 放行，公开接口不解析令牌。
 * 2. 读取 Authorization 头，缺失或不以 "Bearer " 开头时直接放行，交由后续安全链判断是否需要认证。
 * 3. 截取并 trim 令牌后调用 JwtService.parse 校验签名、有效期并取得 userId；随后按 userId 回查数据库，
 *    用户仍存在则以数据库当前的 username/role 重建 AuthUser 与带 ROLE_ 前缀的权限（不信任令牌里的 role 声明，#167）。
 * 4. 用户已被删除时清空 SecurityContext（后续受保护接口返回 401）；管理员被降权后旧令牌只拥有数据库当前角色的权限
 *    （管理员端点返回 403）；角色提升同样即时生效，无需重新登录。
 * 5. 令牌非法、过期或 subject 非数字时捕获 JwtException/IllegalArgumentException，清空 SecurityContext 后继续放行，
 *    不中断请求；数据库异常不吞掉，请求失败关闭而不是回退到令牌声明。
 */
package com.campus.notes.auth;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

import com.campus.notes.user.User;
import com.campus.notes.user.UserMapper;

import io.jsonwebtoken.JwtException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";
    private static final Set<String> PUBLIC_AUTH_ENDPOINTS =
            Set.of("/api/auth/register", "/api/auth/login");

    private final JwtService jwtService;
    private final UserMapper userMapper;

    public JwtAuthenticationFilter(JwtService jwtService, UserMapper userMapper) {
        this.jwtService = jwtService;
        this.userMapper = userMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return PUBLIC_AUTH_ENDPOINTS.contains(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = header.substring(BEARER_PREFIX.length()).trim();
        try {
            AuthUser tokenUser = jwtService.parse(token);
            // 每次都按 userId 回查数据库：token 只证明“是谁”，权限以数据库当前角色为准，
            // 使降权、删除用户与提升管理员即时生效，并保证与 /api/auth/me 的角色视图一致。
            User currentUser = userMapper.selectById(tokenUser.userId());
            if (currentUser == null) {
                SecurityContextHolder.clearContext();
            } else {
                AuthUser authUser = new AuthUser(
                        currentUser.getUserId(), currentUser.getUsername(), currentUser.getRole());
                var authentication = new UsernamePasswordAuthenticationToken(
                        authUser, null,
                        List.of(new SimpleGrantedAuthority("ROLE_" + authUser.role())));
                authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
        } catch (JwtException | IllegalArgumentException ex) {
            SecurityContextHolder.clearContext();
        }
        filterChain.doFilter(request, response);
    }
}
