/**
 * 文件作用：暴露注册、登录与当前用户查询的 REST 接口，是认证模块对外的 HTTP 入口。
 * 所属层次：接口层（Controller）
 * 代码逻辑：
 * 1. 构造器注入 AuthService、CaptchaService、RateLimitService 与 ClientIpResolver，控制器负责限流判定与参数绑定，不承载业务逻辑。
 * 2. captcha 是公开接口：按来源 IP 限流后透传 CaptchaService.next() 返回 {captchaId, image}，并设置 Cache-Control: no-store 防止浏览器缓存旧验证码。
 * 3. register 用 @Valid 校验 RegisterRequest，先按来源 IP 限流再透传 AuthService.register，成功后返回 201 CREATED。
 * 4. login 接收 @Valid LoginRequest，解析来源 IP 后透传 AuthService.login；登录限流在服务层验证码校验通过之后执行，避免无效验证码消耗配额。
 * 5. me 通过 @AuthenticationPrincipal 取过滤器写入的 AuthUser，为 null 时抛 BusinessException(UNAUTHORIZED) 兜底。
 */
package com.campus.notes.auth;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.campus.notes.auth.dto.AuthResponse;
import com.campus.notes.auth.dto.CaptchaResponse;
import com.campus.notes.auth.dto.LoginRequest;
import com.campus.notes.auth.dto.RegisterRequest;
import com.campus.notes.auth.dto.UserResponse;
import com.campus.notes.common.ApiResponse;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ClientIpResolver;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.common.RateLimitService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    private final CaptchaService captchaService;

    private final RateLimitService rateLimitService;

    private final ClientIpResolver clientIpResolver;

    public AuthController(AuthService authService, CaptchaService captchaService,
                          RateLimitService rateLimitService, ClientIpResolver clientIpResolver) {
        this.authService = authService;
        this.captchaService = captchaService;
        this.rateLimitService = rateLimitService;
        this.clientIpResolver = clientIpResolver;
    }

    // 获取图像验证码（公开接口，no-store 防止缓存旧图；按来源 IP 限流防刷）
    @GetMapping("/captcha")
    public ResponseEntity<ApiResponse<CaptchaResponse>> captcha(HttpServletRequest request) {
        requireCaptchaQuota(request);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(captchaService.next()));
    }

    // 注册
    // @RequestBody反序列化请求体
    // @Valid参数校验，校验规则有对应的参数的注解定义
    // ResponseEntity<T> 是 Spring Framework 提供的一个类（位于 org.springframework.http
    // 包），用来完整地表示一个 HTTP 响应。包含响应头、响应体、状态码等信息。
    @PostMapping("/register")
    public ResponseEntity<ApiResponse<UserResponse>> register(
            HttpServletRequest request,
            @Valid @RequestBody RegisterRequest body) {
        // 按来源 IP 限流（注册前先做便宜的检查），防批量灌号
        if (!rateLimitService.tryAcquire("register:" + clientIpResolver.resolve(request),
                RateLimitService.Action.REGISTER)) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "注册请求过于频繁，请稍后重试");
        }
        //一版return不用设置响应头，spb会自动设置标准响应头，只有在需要传令牌、文件等特殊情况才需要自己设置
        //设置状态码为201，201 Created：专门表示“请求成功，并且服务器新建了一个持久化资源”。
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(authService.register(body)));
    }

    // 登录
    @PostMapping("/login")
    public ApiResponse<AuthResponse> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest) {
        // 解析来源 IP 传给服务层；限流在服务层验证码校验通过后执行，避免无效验证码消耗登录配额
        return ApiResponse.ok(authService.login(request, clientIpResolver.resolve(httpRequest)));
    }

    // 查询当前用户信息
    //使用的是apiresponse而不是responseentity，这是因为我们这里不需要设置状态码为201而是使用默认的200即可
    //200 OK：表示“请求成功了”（最通用的成功状态）。适合查询（如 GET /me）或校验/执行动作（如 POST /login 登录换令牌）。
    //apiresponse封装了响应体，返回给前端
    @GetMapping("/me")
    public ApiResponse<UserResponse> me(@AuthenticationPrincipal AuthUser authUser) {
        if (authUser == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return ApiResponse.ok(authService.me(authUser));
    }

    // 验证码接口的按 IP 限流：图像生成有一定 CPU 成本，防止被脚本刷爆
    private void requireCaptchaQuota(HttpServletRequest request) {
        if (!rateLimitService.tryAcquire("captcha:" + clientIpResolver.resolve(request),
                RateLimitService.Action.CAPTCHA)) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "验证码请求过于频繁，请稍后重试");
        }
    }
}
