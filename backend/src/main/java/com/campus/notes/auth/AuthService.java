/**
 * 文件作用：实现用户注册、登录与当前用户查询的认证业务流程，负责密码校验、落库与令牌签发。
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. register 先用 UsernamePolicy.normalize 归一化用户名并校验密码长度与 UTF-8 字节数，再查询重名，存在则抛 USERNAME_EXISTS。
 * 2. register 先校验图像验证码（一次性消费，失败抛 CAPTCHA_INVALID），再把密码经 BCrypt 编码后写入 User，角色固定为 STUDENT；并发插入冲突由 DuplicateKeyException 兜底转为 USERNAME_EXISTS。
 * 3. login 先用 CaptchaService 校验图像验证码（一次性消费，失败抛 CAPTCHA_INVALID），再按
 *    「IP + ASCII 归一化用户名」快桶（LOGIN 10 次/分钟）与慢桶（LOGIN_NAME 50 次/小时，查到用户后按 user_id 归键，
 *    用户不存在时回退到归一化用户名）
 *    复合检查失败凭据限流：验证码无效不消耗配额；只有账号或密码校验失败才在 RateLimitService 的
 *    同一个锁内原子判定并对两个桶各累加一次计数；并发打满时抛 429，否则用户不存在或密码不匹配统一
 *    抛 AUTH_FAILED，避免暴露用户名是否注册。
 *    登录名在查库前先按注册同名规则（trim、3–50、仅 ASCII 字母/数字/下划线）校验，重音/全角等变体直接按参数错误拒绝，
 *    无法获得独立限流桶（#164）；保留名仍允许登录，避免锁死直接写库创建的管理员账号。
 *    快桶防同一出口下单个用户名的喷发而不牵连共享 NAT IP 的其他用户；慢桶按账号（user_id）跨 IP 防分布式爆破（#65、#164）。
 * 4. passwordMatches 对超过 72 字节的密码直接判失败，并捕获 IllegalArgumentException 把异常哈希降级为认证失败而非 500。
 *    用户不存在时同样对 DUMMY_BCRYPT_HASH 执行一次 matches，使响应耗时与密码错误的路径一致，避免通过计时判断用户名是否已注册（#64）。
 * 5. me 依据 AuthUser 的 userId 回查数据库，用户已被删除时抛 UNAUTHORIZED。
 */
package com.campus.notes.auth;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.notes.auth.dto.AuthResponse;
import com.campus.notes.auth.dto.LoginRequest;
import com.campus.notes.auth.dto.LoginUserResponse;
import com.campus.notes.auth.dto.RegisterRequest;
import com.campus.notes.auth.dto.UserResponse;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.common.RateLimitService;
import com.campus.notes.user.Role;
import com.campus.notes.user.User;
import com.campus.notes.user.UserMapper;
import com.campus.notes.user.UsernamePolicy;

@Service
public class AuthService {

    private final UserMapper userMapper;
    // 用户不存在时用于“陪跑”的 BCrypt 哈希：由 BCryptPasswordEncoder(cost=10) 对一个随机口令生成，
    // 不对应任何真实账号；作用是让 AUTH_FAILED 的两条分支耗时一致，不暴露用户名是否存在（#64）
    private static final String DUMMY_BCRYPT_HASH =
            "$2a$10$d3UhzMDz9vr9g2ViETFT2ubK962RthZF0QQTlsBMjDJq4Y5oHDqEe";

    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final CaptchaService captchaService;
    private final RateLimitService rateLimitService;

    public AuthService(UserMapper userMapper, PasswordEncoder passwordEncoder,
                        JwtService jwtService, CaptchaService captchaService,
                        RateLimitService rateLimitService) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.captchaService = captchaService;
        this.rateLimitService = rateLimitService;
    }

    // 用户注册
    public UserResponse register(RegisterRequest request) {
        // 先校验验证码（一次性：无论对错都会作废），再执行用户名/密码注册逻辑
        if (!captchaService.verify(request.captchaId(), request.captchaCode())) {
            throw new BusinessException(ErrorCode.CAPTCHA_INVALID);
        }
        // 获取用户名并且交给usernamepolicy进行用户名格式校验
        String username = UsernamePolicy.normalize(request.username());
        // 密码格式校验
        validatePassword(request.password());

        // 检查用户名是否已存在
        //MyBatis-Plus 的条件构造器语法，Wrappers：MyBatis-Plus 提供的工具类
        Long existing = userMapper.selectCount(
                Wrappers.<User>lambdaQuery().eq(User::getUsername, username));
        if (existing != null && existing > 0) {
            throw new BusinessException(ErrorCode.USERNAME_EXISTS);
        }

        User user = new User();
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setRole(Role.STUDENT.name());
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ErrorCode.USERNAME_EXISTS);
        }
        return new UserResponse(user.getUserId(), user.getUsername(), user.getRole());
    }

    public AuthResponse login(LoginRequest request, String clientIp) {
        // 先校验验证码（一次性：无论对错都会作废）；验证码失败不进入限流计数，避免消耗正确用户的登录配额
        if (!captchaService.verify(request.captchaId(), request.captchaCode())) {
            throw new BusinessException(ErrorCode.CAPTCHA_INVALID);
        }
        // 登录名按注册同名规则限制为 ASCII 字母/数字/下划线（3-50），重音、全角等变体在查库前直接拒绝，
        // 不可能再为同一账号制造独立的限流桶；保留名不在登录时拦截（管理员账号可能直接写库创建）
        String username = UsernamePolicy.normalizeForLogin(request.username());
        // ASCII 用户名转小写后作为快桶键，与数据库大小写不敏感排序规则保持一致
        String normalizedUsername = username.toLowerCase(Locale.ROOT);
        String ipLimitKey = loginIpLimitKey(clientIp, normalizedUsername);
        User user = userMapper.selectOne(
                Wrappers.<User>lambdaQuery().eq(User::getUsername, username));
        // 慢桶在查到用户后按 user_id 归键：同一账号的大小写/写法变体都落到同一个跨 IP 慢桶；
        // 用户不存在时回退到归一化用户名，使针对不存在账号的分布式尝试同样受限。
        String slowLimitKey = user != null
                ? loginUserLimitKey(user.getUserId())
                : loginNameLimitKey(normalizedUsername);
        // 密码校验前的提前拒绝检查（只读，不计数）：避免已限流请求继续做 BCrypt。
        // 真正的失败判定与计数在下方失败路径通过 anyLimitedAndRecord(..., true) 一次原子完成，
        // 因此即便并发请求同时通过这里的预检查，计数也不会超过上限。
        if (anyLoginBucketLimited(ipLimitKey, slowLimitKey, false)) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "登录请求过于频繁，请稍后重试");
        }
        if (user == null) {
            // 用户不存在：仍执行一次哈希比对，保证与“密码错误”分支耗时一致（#64），结果同样为 AUTH_FAILED
            passwordMatches(request.password(), DUMMY_BCRYPT_HASH);
            throwLoginFailure(ipLimitKey, slowLimitKey);
        }
        if (!passwordMatches(request.password(), user.getPasswordHash())) {
            throwLoginFailure(ipLimitKey, slowLimitKey);
        }
        JwtToken token = jwtService.generate(user);
        return new AuthResponse(token.accessToken(), token.expiresIn(),
                new LoginUserResponse(user.getUserId(), user.getRole()));
    }

    /**
     * 复合判定登录双桶：IP + 归一化用户名快桶（LOGIN 10 次/分钟）+ 按 user_id（不存在时按归一化用户名）
     * 归键的慢桶（LOGIN_NAME 50 次/小时）。
     * 快桶额外带用户名，同一校园 NAT 出口下各用户互不连坐；慢桶按账号跨 IP 共享，限制对同一账号的分布式爆破。
     * record=false 只做检查，登录成功路径不消耗任何配额；record=true 表示本次凭据校验失败，
     * 由 RateLimitService 在同一把锁内原子判定并对未超限的两个桶各记 1 次，若并发下已达上限则返回 true。
     */
    private boolean anyLoginBucketLimited(String ipLimitKey, String slowLimitKey, boolean record) {
        String[] keys = {ipLimitKey, slowLimitKey};
        RateLimitService.Action[] actions = {RateLimitService.Action.LOGIN, RateLimitService.Action.LOGIN_NAME};
        return rateLimitService.anyLimitedAndRecord(keys, actions, record);
    }

    // 失败路径：判定与计数在同一原子调用内完成，已超限返回 429，否则记录失败并返回 AUTH_FAILED
    private void throwLoginFailure(String ipLimitKey, String slowLimitKey) {
        if (anyLoginBucketLimited(ipLimitKey, slowLimitKey, true)) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "登录请求过于频繁，请稍后重试");
        }
        throw new BusinessException(ErrorCode.AUTH_FAILED);
    }

    private static String loginIpLimitKey(String clientIp, String normalizedUsername) {
        return "login:ip:" + clientIp + ":" + normalizedUsername;
    }

    private static String loginNameLimitKey(String normalizedUsername) {
        return "login:name:" + normalizedUsername;
    }

    private static String loginUserLimitKey(Long userId) {
        return "login:user:" + userId;
    }

    public UserResponse me(AuthUser authUser) {
        User user = userMapper.selectById(authUser.userId());
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return new UserResponse(user.getUserId(), user.getUsername(), user.getRole());
    }

    private boolean passwordMatches(String rawPassword, String passwordHash) {
        if (rawPassword == null
                || rawPassword.getBytes(StandardCharsets.UTF_8).length > 72) {
            return false;
        }
        try {
            return passwordEncoder.matches(rawPassword, passwordHash);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static void validatePassword(String password) {
        // 密码长度8-64位，且不超过72字节，为什么限制72字节，这是因为Spring Security 默认常用的密码加密
        // 算法 BCrypt最多只处理 72 字节的输入。
        if (password == null || password.isBlank()
                || password.length() < 8 || password.length() > 64
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
    }
}
