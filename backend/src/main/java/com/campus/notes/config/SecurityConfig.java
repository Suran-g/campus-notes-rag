/**
 * 文件作用：集中定义 Spring Security 过滤链与跨域策略，为后端接口提供基于 JWT 的无状态认证与路径级授权
 * 所属层次：配置层（@Configuration/@ConfigurationProperties）
 * 代码逻辑：
 * 1. securityFilterChain() 构建过滤链：关闭 CSRF、启用默认 CORS、会话策略设为 STATELESS，避免产生服务端会话。
 * 2. 授权规则按顺序匹配：放行 OPTIONS 预检请求与 /api/auth/register、/api/auth/login、/api/auth/captcha、/error，其余 /api/** 要求已认证，未匹配请求一律 denyAll。
 * 3. 异常处理分别挂载 RestAuthenticationEntryPoint（未认证返回 401）与 RestAccessDeniedHandler（无权限返回 403），二者复用 ObjectMapper 输出统一 JSON。
 * 4. 通过 addFilterBefore 把 JwtAuthenticationFilter 插到 UsernamePasswordAuthenticationFilter 之前，使其先解析 Bearer Token、
 *    再按 userId 回查数据库当前用户与角色并写入 SecurityContext（#167）。
 * 5. corsConfigurationSource() 读取 app.cors.allowed-origins 配置按逗号拆分白名单，限定请求方法、请求头并暴露 X-Request-Id 与 Content-Disposition，同时关闭凭证携带。
 */
package com.campus.notes.config;

import java.util.Arrays;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import com.campus.notes.auth.JwtAuthenticationFilter;
import com.campus.notes.auth.JwtService;
import com.campus.notes.auth.RestAccessDeniedHandler;
import com.campus.notes.auth.RestAuthenticationEntryPoint;
import com.campus.notes.user.UserMapper;
import com.fasterxml.jackson.databind.ObjectMapper;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http,
                                            JwtService jwtService,
                                            UserMapper userMapper,
                                            ObjectMapper objectMapper) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/api/auth/register", "/api/auth/login", "/api/auth/captcha", "/error").permitAll()
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().denyAll())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(new RestAuthenticationEntryPoint(objectMapper))
                        .accessDeniedHandler(new RestAccessDeniedHandler(objectMapper)))
                .addFilterBefore(new JwtAuthenticationFilter(jwtService, userMapper),
                        UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(
            @Value("${app.cors.allowed-origins}") String origins) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(Arrays.stream(origins.split(",")).map(String::trim).toList());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        config.setExposedHeaders(List.of("X-Request-Id", "Content-Disposition"));
        config.setAllowCredentials(false);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
