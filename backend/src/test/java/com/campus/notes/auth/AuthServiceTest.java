/**
 * 文件作用：用 Mockito 单元测试覆盖 AuthService 的注册、登录、当前用户查询三条主流程及其边界与异常分支。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 用 @Mock 隔离 UserMapper、PasswordEncoder、JwtService，@InjectMocks 注入待测 AuthService。
 * 2. 注册用例先统一打桩验证码通过，验证用户名首尾空格被裁剪、密码经 BCrypt 编码后落库、角色固定为 STUDENT，并用 ArgumentCaptor 断写入参；另有验证码不过时先于用户名检查失败的用例。
 * 3. 参数化用例覆盖保留用户名、非法用户名（空格、连字符、中文、脚本标签、过短）以及超 BCrypt 72 字节和全空白密码的拒绝。
 * 4. 注册用例还验证并发下 insert 抛 DuplicateKeyException 时被映射为 USERNAME_EXISTS，且查重命中后不再执行插入。
 * 5. 登录用例先打桩验证码通过，验证密码匹配后由 JwtService 生成令牌；用户不存在时仍对占位哈希执行一次 matches（#64，
 *    避免计时侧信道）且错误码与限流计数不变、返回 expiresIn 与不带用户名的 LoginUserResponse，用户不存在或密码错误统一抛 AUTH_FAILED，验证码不过抛 CAPTCHA_INVALID。
 * 6. 登录限流用例覆盖：验证码不通过时不触碰限流（#20）；IP+归一化用户名快桶或归一化用户名慢桶达到上限返回 TOO_MANY_REQUESTS；
 *    失败通过同一个原子调用同时推进两个桶，并发下计数不超过上限；成功不消耗失败配额；同出口 IP 不同用户互不连坐（核心验收 1）；
 *    同一账号 50 个不同 IP 各失败 1 次后所有 IP 被慢桶拦截（核心验收 2）；已存在用户的慢桶按 user_id 归键，
 *    大小写/空白变体命中同一快桶与 user_id 慢桶（#164）；重音/全角/非法字符登录名在查库与限流前被拒为 PARAM_INVALID，
 *    不给同一账号制造独立限流桶；保留名账号仍可登录。
 * 7. me 用例验证按主键查询用户，用户已删除时抛 UNAUTHORIZED 而不是返回空对象。
 */
package com.campus.notes.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.campus.notes.auth.dto.AuthResponse;
import com.campus.notes.auth.dto.LoginRequest;
import com.campus.notes.auth.dto.LoginUserResponse;
import com.campus.notes.auth.dto.RegisterRequest;
import com.campus.notes.auth.dto.UserResponse;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.common.RateLimitService;
import com.campus.notes.user.User;
import com.campus.notes.user.UserMapper;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock
    UserMapper userMapper;

    @Mock
    PasswordEncoder passwordEncoder;

    @Mock
    JwtService jwtService;

    @Mock
    CaptchaService captchaService;

    @Mock
    RateLimitService rateLimitService;

    @InjectMocks
    AuthService authService;

    @Test
    void registerCreatesStudent() {
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectCount(any())).thenReturn(0L);
        when(passwordEncoder.encode("password123")).thenReturn("hashed-password");
        when(userMapper.insert(any(User.class))).thenAnswer(invocation -> {
            User user = invocation.getArgument(0);
            user.setUserId(9L);
            return 1;
        });

        UserResponse response = authService.register(new RegisterRequest("  alice  ", "password123", "captcha-1", "9K7A"));

        assertThat(response.userId()).isEqualTo(9L);
        assertThat(response.username()).isEqualTo("alice");
        assertThat(response.role()).isEqualTo("STUDENT");

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userMapper).insert(captor.capture());
        assertThat(captor.getValue().getUsername()).isEqualTo("alice");
        assertThat(captor.getValue().getPasswordHash()).isEqualTo("hashed-password");
    }

    @Test
    void registerRejectsExistingUsername() {
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> authService.register(new RegisterRequest("alice", "password123", "captcha-1", "9K7A")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.USERNAME_EXISTS));

        verify(userMapper, never()).insert(any(User.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"admin", "Admin", "ROOT", "administrator", "system", "support", "moderator", "superadmin"})
    void registerRejectsReservedUsername(String username) {
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        assertThatThrownBy(() -> authService.register(new RegisterRequest(username, "password123", "captcha-1", "9K7A")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verify(userMapper, never()).insert(any(User.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"bad name", "bad-name", "名字abc", "<script>", "ab"})
    void registerRejectsInvalidUsername(String username) {
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        assertThatThrownBy(() -> authService.register(new RegisterRequest(username, "password123", "captcha-1", "9K7A")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verify(userMapper, never()).insert(any(User.class));
    }

    @Test
    void registerAcceptsUnderscoreUsername() {
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectCount(any())).thenReturn(0L);
        when(passwordEncoder.encode("password123")).thenReturn("hashed-password");
        when(userMapper.insert(any(User.class))).thenAnswer(invocation -> {
            User user = invocation.getArgument(0);
            user.setUserId(10L);
            return 1;
        });

        UserResponse response = authService.register(new RegisterRequest("alice_01", "password123", "captcha-1", "9K7A"));

        assertThat(response.userId()).isEqualTo(10L);
        assertThat(response.username()).isEqualTo("alice_01");
        assertThat(response.role()).isEqualTo("STUDENT");
    }

    @Test
    void registerMapsDuplicateKeyException() {
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectCount(any())).thenReturn(0L);
        when(passwordEncoder.encode(anyString())).thenReturn("hashed-password");
        when(userMapper.insert(any(User.class))).thenThrow(new DuplicateKeyException("duplicate"));

        assertThatThrownBy(() -> authService.register(new RegisterRequest("alice", "password123", "captcha-1", "9K7A")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.USERNAME_EXISTS));
    }

    @Test
    void registerRejectsPasswordOverBcryptByteLimit() {
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        String password = "密".repeat(25);

        assertThatThrownBy(() -> authService.register(new RegisterRequest("alice", password, "captcha-1", "9K7A")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
    }

    @Test
    void registerRejectsBlankPassword() {
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        assertThatThrownBy(() -> authService.register(new RegisterRequest("alice", "        ", "captcha-1", "9K7A")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
    }

    @Test
    void loginReturnsToken() {
        User user = existingUser();
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectOne(any())).thenReturn(user);
        when(passwordEncoder.matches("password123", "hashed-password")).thenReturn(true);
        when(jwtService.generate(user)).thenReturn(new JwtToken("jwt-token", 86400));

        AuthResponse response = authService.login(new LoginRequest(" alice ", "password123", "captcha-1", "9K7A"), "203.0.113.10");

        assertThat(response.accessToken()).isEqualTo("jwt-token");
        assertThat(response.expiresIn()).isEqualTo(86400);
        assertThat(response.user()).isEqualTo(new LoginUserResponse(9L, "STUDENT"));
    }

    @Test
    void loginRejectsInvalidCaptchaBeforePasswordCheck() {
        when(captchaService.verify("captcha-1", "ZZZZ")).thenReturn(false);

        assertThatThrownBy(() -> authService.login(
                new LoginRequest("alice", "password123", "captcha-1", "ZZZZ"), "203.0.113.10"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.CAPTCHA_INVALID));

        // 验证码不过就不查库、不比对密码、不进入限流计数（#20），便宜的检查在前
        verify(userMapper, never()).selectOne(any());
        verify(passwordEncoder, never()).matches(anyString(), anyString());
        verify(jwtService, never()).generate(any(User.class));
        verifyNoInteractions(rateLimitService);
    }

    @Test
    void loginRejectsWhenIpRateLimitedAfterCaptcha() {
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectOne(any())).thenReturn(existingUser());
        when(rateLimitService.anyLimitedAndRecord(
                argThat(keys -> Arrays.equals(keys,
                        new String[]{"login:ip:203.0.113.10:alice", "login:user:9"})),
                argThat(actions -> Arrays.equals(actions, new RateLimitService.Action[]{
                        RateLimitService.Action.LOGIN, RateLimitService.Action.LOGIN_NAME})),
                eq(false)))
                .thenReturn(true);

        assertThatThrownBy(() -> authService.login(
                new LoginRequest("alice", "password123", "captcha-1", "9K7A"), "203.0.113.10"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS));

        // 限流命中后不再校验密码或签发令牌，也不推进任何失败计数
        verify(passwordEncoder, never()).matches(anyString(), anyString());
        verify(jwtService, never()).generate(any(User.class));
        verify(rateLimitService, never()).anyLimitedAndRecord(any(String[].class), any(RateLimitService.Action[].class), eq(true));
    }

    @Test
    void loginRejectsWhenNameBucketRateLimited() {
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectOne(any())).thenReturn(existingUser());
        when(rateLimitService.anyLimitedAndRecord(
                argThat(keys -> Arrays.equals(keys,
                        new String[]{"login:ip:203.0.113.10:alice", "login:user:9"})),
                any(RateLimitService.Action[].class),
                eq(false)))
                .thenReturn(true);

        assertThatThrownBy(() -> authService.login(
                new LoginRequest("  ALICE  ", "password123", "captcha-1", "9K7A"), "203.0.113.10"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS));

        // 慢桶按 user_id 归键：账号已存在时大小写/空白变体都落到同一个桶，且在密码校验前被拦截
        verify(passwordEncoder, never()).matches(anyString(), anyString());
    }

    @Test
    void loginRecordsFailureInBothBucketsInOneCall() {
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectOne(any())).thenReturn(existingUser());
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(false);

        assertThatThrownBy(() -> authService.login(
                new LoginRequest("  ALICE  ", "wrongpass", "captcha-1", "9K7A"), "203.0.113.10"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_FAILED));

        // 预检查（record=false）只判定；失败路径用同一次原子调用（record=true）完成判定+计数，
        // key 为 IP + 归一化用户名快桶与归一化用户名慢桶
        verify(rateLimitService).anyLimitedAndRecord(
                argThat(keys -> Arrays.equals(keys,
                        new String[]{"login:ip:203.0.113.10:alice", "login:user:9"})),
                argThat(actions -> Arrays.equals(actions, new RateLimitService.Action[]{
                        RateLimitService.Action.LOGIN, RateLimitService.Action.LOGIN_NAME})),
                eq(false));
        verify(rateLimitService).anyLimitedAndRecord(
                argThat(keys -> Arrays.equals(keys,
                        new String[]{"login:ip:203.0.113.10:alice", "login:user:9"})),
                argThat(actions -> Arrays.equals(actions, new RateLimitService.Action[]{
                        RateLimitService.Action.LOGIN, RateLimitService.Action.LOGIN_NAME})),
                eq(true));
    }

    @Test
    void loginReturns429WhenAtomicFailureCheckFindsBucketFilledConcurrently() {
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(rateLimitService.anyLimitedAndRecord(any(String[].class), any(RateLimitService.Action[].class), eq(false)))
                .thenReturn(false);
        when(rateLimitService.anyLimitedAndRecord(any(String[].class), any(RateLimitService.Action[].class), eq(true)))
                .thenReturn(true);
        when(userMapper.selectOne(any())).thenReturn(existingUser());
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(false);

        assertThatThrownBy(() -> authService.login(
                new LoginRequest("alice", "wrongpass", "captcha-1", "9K7A"), "203.0.113.10"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS));
    }

    @Test
    void loginHashesPasswordAgainstDummyHashWhenUserDoesNotExist() {
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> authService.login(
                new LoginRequest("ghost", "password123", "captcha-1", "9K7A"), "203.0.113.10"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_FAILED));

        // 用户不存在也走一次 BCrypt 比对（#64），并且失败仍通过原子复合调用写入两个桶
        verify(passwordEncoder).matches(eq("password123"), argThat(hash -> hash.startsWith("$2a$10$")));
        verify(rateLimitService).anyLimitedAndRecord(
                argThat(keys -> Arrays.equals(keys,
                        new String[]{"login:ip:203.0.113.10:ghost", "login:name:ghost"})),
                argThat(actions -> Arrays.equals(actions, new RateLimitService.Action[]{
                        RateLimitService.Action.LOGIN, RateLimitService.Action.LOGIN_NAME})),
                eq(true));
        verify(jwtService, never()).generate(any(User.class));
    }

    @Test
    void loginSkipsDummyHashWhenPasswordExceedsBcryptByteLimit() {
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectOne(any())).thenReturn(null);
        String tooLong = "x".repeat(73);

        assertThatThrownBy(() -> authService.login(
                new LoginRequest("ghost", tooLong, "captcha-1", "9K7A"), "203.0.113.10"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_FAILED));

        // 72 字节保护对占位哈希同样生效：超长口令不做 BCrypt 运算，但仍计入失败限流
        verify(passwordEncoder, never()).matches(anyString(), anyString());
        verify(rateLimitService).anyLimitedAndRecord(
                argThat(keys -> Arrays.equals(keys,
                        new String[]{"login:ip:203.0.113.10:ghost", "login:name:ghost"})),
                any(RateLimitService.Action[].class),
                eq(true));
    }

    @Test
    void loginSuccessDoesNotConsumeFailureQuota() {
        User user = existingUser();
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectOne(any())).thenReturn(user);
        when(passwordEncoder.matches("password123", "hashed-password")).thenReturn(true);
        when(jwtService.generate(user)).thenReturn(new JwtToken("jwt-token", 86400));

        authService.login(new LoginRequest("alice", "password123", "captcha-1", "9K7A"), "203.0.113.10");

        // 登录成功不推进任何失败桶（只发生 record=false 的检查调用）
        verify(rateLimitService, never()).anyLimitedAndRecord(any(String[].class), any(RateLimitService.Action[].class), eq(true));
    }

    @Test
    void sameNatIpFailureOfUserADoesNotBlockUserBSuccess() {
        RateLimitService realLimiter = new RateLimitService();
        AuthService service = new AuthService(userMapper, passwordEncoder, jwtService,
                captchaService, realLimiter);
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        User alice = existingUser();
        User bob = new User();
        bob.setUserId(10L);
        bob.setUsername("bob");
        bob.setPasswordHash("hashed-bob");
        bob.setRole("STUDENT");
        when(userMapper.selectOne(any())).thenReturn(alice);
        when(passwordEncoder.matches("wrongpass", "hashed-password")).thenReturn(false);
        String sharedIp = "198.51.100.7";

        // 同一出口 IP 下 alice 连续失败 10 次打满 IP+alice 快桶
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> service.login(
                    new LoginRequest("alice", "wrongpass", "captcha-1", "9K7A"), sharedIp))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_FAILED));
        }
        // alice 自己第 11 次被快桶拦截
        assertThatThrownBy(() -> service.login(
                new LoginRequest("alice", "wrongpass", "captcha-1", "9K7A"), sharedIp))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS));

        // 同一出口 IP 的 bob 用正确密码仍可登录成功（核心验收 1：校园 NAT 不连坐）
        when(userMapper.selectOne(any())).thenReturn(bob);
        when(passwordEncoder.matches("password123", "hashed-bob")).thenReturn(true);
        when(jwtService.generate(bob)).thenReturn(new JwtToken("jwt-bob", 86400));
        AuthResponse response = service.login(
                new LoginRequest("bob", "password123", "captcha-1", "9K7A"), sharedIp);
        assertThat(response.accessToken()).isEqualTo("jwt-bob");
        assertThat(response.user()).isEqualTo(new LoginUserResponse(10L, "STUDENT"));
    }

    @Test
    void ipUserBucketBlocksSameIpAndUsernameButNotOtherIpsForSameUsername() {
        RateLimitService realLimiter = new RateLimitService();
        AuthService service = new AuthService(userMapper, passwordEncoder, jwtService,
                captchaService, realLimiter);
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectOne(any())).thenReturn(existingUser());
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(false);
        String blockedIp = "198.51.100.1";

        // 同一 IP 连续 10 次失败打满 IP 快桶
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> service.login(
                    new LoginRequest("alice", "wrongpass", "captcha-1", "9K7A"), blockedIp))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_FAILED));
        }
        assertThatThrownBy(() -> service.login(
                new LoginRequest("alice", "wrongpass", "captcha-1", "9K7A"), blockedIp))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS));

        // 换一个 IP 登录同一个用户名不受影响（name 慢桶只累计了 10 次，远低于 50 次/小时）
        assertThatThrownBy(() -> service.login(
                new LoginRequest("alice", "wrongpass", "captcha-1", "9K7A"), "198.51.100.2"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_FAILED));
    }

    @Test
    void nameBucketTriggersForEveryIpAfterFiftyFailuresOnOneUsername() {
        RateLimitService realLimiter = new RateLimitService();
        AuthService service = new AuthService(userMapper, passwordEncoder, jwtService,
                captchaService, realLimiter);
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectOne(any())).thenReturn(existingUser());
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(false);

        // 50 个不同 IP 各对同一账号失败 1 次（大小写/空白变体混用）：打满按 user_id 归键的慢桶（50 次/小时，跨 IP 共享）
        for (int i = 1; i <= 50; i++) {
            final String ip = "203.0.113." + i;
            final String username = i % 2 == 0 ? "alice" : " ALICE ";
            assertThatThrownBy(() -> service.login(
                    new LoginRequest(username, "wrongpass", "captcha-1", "9K7A"), ip))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_FAILED));
        }
        assertThat(realLimiter.isLimited("login:user:9", RateLimitService.Action.LOGIN_NAME)).isTrue();
        assertThat(realLimiter.isLimited("login:name:alice", RateLimitService.Action.LOGIN_NAME)).isFalse();

        // 之后任意 IP（包括全新 IP）请求 alice 都被用户名慢桶拦截（核心验收 2）
        assertThatThrownBy(() -> service.login(
                new LoginRequest("  Alice  ", "password123", "captcha-1", "9K7A"), "203.0.200.1"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS));
        // 但同一全新 IP 登录别的账号不受牵连（该 IP+bob 快桶与 bob 的 user_id 慢桶均未满）
        User bob = existingUser();
        bob.setUserId(10L);
        bob.setUsername("bob");
        when(userMapper.selectOne(any())).thenReturn(bob);
        assertThatThrownBy(() -> service.login(
                new LoginRequest("bob", "wrongpass", "captcha-1", "9K7A"), "203.0.200.1"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_FAILED));
    }

    @Test
    void concurrentFailuresStopAtLimitViaAtomicCheckAndRecord() throws Exception {
        RateLimitService realLimiter = new RateLimitService();
        AuthService service = new AuthService(userMapper, passwordEncoder, jwtService,
                captchaService, realLimiter);
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectOne(any())).thenReturn(existingUser());
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(false);
        String ip = "198.51.100.42";
        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ErrorCode>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        service.login(new LoginRequest("alice", "wrongpass", "captcha-1", "9K7A"), ip);
                        return null;
                    } catch (BusinessException e) {
                        return e.getErrorCode();
                    }
                }));
            }
            start.countDown();
            int authFailed = 0;
            int tooManyRequests = 0;
            for (Future<ErrorCode> future : futures) {
                ErrorCode code = future.get(10, TimeUnit.SECONDS);
                if (code == ErrorCode.AUTH_FAILED) {
                    authFailed++;
                } else if (code == ErrorCode.TOO_MANY_REQUESTS) {
                    tooManyRequests++;
                }
            }
            // 原子判定+计数保证最多只有 10 次失败真正落桶，其余并发请求返回 429
            assertThat(authFailed).isEqualTo(10);
            assertThat(tooManyRequests).isEqualTo(10);
            assertThat(realLimiter.isLimited("login:ip:" + ip + ":alice",
                    RateLimitService.Action.LOGIN)).isTrue();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void successfulLoginStillWorksAfterFailuresUnderLimits() {
        RateLimitService realLimiter = new RateLimitService();
        AuthService service = new AuthService(userMapper, passwordEncoder, jwtService,
                captchaService, realLimiter);
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        User user = existingUser();
        when(userMapper.selectOne(any())).thenReturn(user);
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(false);
        String ip = "203.0.113.50";

        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> service.login(
                    new LoginRequest("alice", "wrongpass", "captcha-1", "9K7A"), ip))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_FAILED));
        }

        // 未达上限时密码改对即可成功登录，成功不消耗失败配额
        when(passwordEncoder.matches("password123", "hashed-password")).thenReturn(true);
        when(jwtService.generate(user)).thenReturn(new JwtToken("jwt-token", 86400));
        AuthResponse response = service.login(
                new LoginRequest("alice", "password123", "captcha-1", "9K7A"), ip);
        assertThat(response.accessToken()).isEqualTo("jwt-token");
    }

    @Test
    void loginNormalizesUsernameForKeyCheck() {
        RateLimitService realLimiter = new RateLimitService();
        // 预填同一账号按 user_id 归键的慢桶（LOGIN_NAME 50 次/小时）至打满
        for (int i = 0; i < 50; i++) {
            realLimiter.tryAcquire("login:user:9",
                    RateLimitService.Action.LOGIN_NAME);
        }
        AuthService service = new AuthService(userMapper, passwordEncoder, jwtService,
                captchaService, realLimiter);
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectOne(any())).thenReturn(existingUser());

        // 大小写/首尾空白变体都必须命中同一个 user_id 慢桶，在密码校验前被拦截
        for (String variant : List.of("alice", "ALICE", "  Alice  ")) {
            assertThatThrownBy(() -> service.login(
                    new LoginRequest(variant, "password123", "captcha-1", "9K7A"),
                    "198.51.100.8"))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS));
        }

        verify(passwordEncoder, never()).matches(anyString(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "qá_student_20261230",
            "álice",
            "ａｌｉｃｅ",
            "alice\u0301",
            "名字abc",
            "bad-name",
            "bad name",
            "  ab  ",
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    })
    void loginRejectsInvalidUsernameBeforeLookupAndRateLimit(String username) {
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);

        assertThatThrownBy(() -> authService.login(
                new LoginRequest(username, "password123", "captcha-1", "9K7A"), "203.0.113.10"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        // 重音/全角等变体在查库、查限流与密码校验前即被拒，无法获得任何独立限流桶
        verify(userMapper, never()).selectOne(any());
        verify(passwordEncoder, never()).matches(anyString(), anyString());
        verifyNoInteractions(rateLimitService);
        verify(jwtService, never()).generate(any(User.class));
    }

    @Test
    void loginAllowsReservedNameAccountCreatedOutsideRegistration() {
        User admin = new User();
        admin.setUserId(1L);
        admin.setUsername("admin");
        admin.setPasswordHash("hashed-admin");
        admin.setRole("ADMIN");
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectOne(any())).thenReturn(admin);
        when(passwordEncoder.matches("password123", "hashed-admin")).thenReturn(true);
        when(jwtService.generate(admin)).thenReturn(new JwtToken("jwt-admin", 86400));

        AuthResponse response = authService.login(
                new LoginRequest("admin", "password123", "captcha-1", "9K7A"), "203.0.113.10");

        // 保留名只限制新注册；直接写库创建的管理员账号仍能用保留名登录
        assertThat(response.accessToken()).isEqualTo("jwt-admin");
        assertThat(response.user()).isEqualTo(new LoginUserResponse(1L, "ADMIN"));
    }

    @Test
    void invalidCaptchaRequestsDoNotConsumeLoginQuotaOnThisInstance() {
        RateLimitService realLimiter = new RateLimitService();
        AuthService service = new AuthService(userMapper, passwordEncoder, jwtService,
                captchaService, realLimiter);
        String ip = "203.0.113.99";

        // 连续 10 次无效验证码：应全部 CAPTCHA_INVALID，且不写入限流计数
        when(captchaService.verify("captcha-1", "ZZZZ")).thenReturn(false);
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> service.login(
                    new LoginRequest("alice", "password123", "captcha-1", "ZZZZ"), ip))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.CAPTCHA_INVALID));
        }

        // 之后正确验证码 + 错误密码仍可进入凭据校验（返回 AUTH_FAILED，而不是 429）
        when(captchaService.verify("captcha-1", "9K7A")).thenReturn(true);
        when(userMapper.selectOne(any())).thenReturn(existingUser());
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(false);

        assertThatThrownBy(() -> service.login(
                new LoginRequest("alice", "wrongpass", "captcha-1", "9K7A"), ip))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_FAILED));
    }

    @Test
    void meReturnsUser() {
        when(userMapper.selectById(9L)).thenReturn(existingUser());

        UserResponse response = authService.me(new AuthUser(9L, "alice", "STUDENT"));

        assertThat(response.userId()).isEqualTo(9L);
        assertThat(response.username()).isEqualTo("alice");
        assertThat(response.role()).isEqualTo("STUDENT");
    }

    @Test
    void meRejectsMissingUser() {
        when(userMapper.selectById(9L)).thenReturn(null);

        assertThatThrownBy(() -> authService.me(new AuthUser(9L, "alice", "STUDENT")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));
    }

    @Test
    void registerRejectsInvalidCaptchaBeforeUsernameCheck() {
        when(captchaService.verify("captcha-1", "ZZZZ")).thenReturn(false);

        assertThatThrownBy(() -> authService.register(
                new RegisterRequest("alice", "password123", "captcha-1", "ZZZZ")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.CAPTCHA_INVALID));

        // 验证码不过就不查重、不落库，便宜的检查在前
        verify(userMapper, never()).selectCount(any());
        verify(userMapper, never()).insert(any(User.class));
    }

    private static User existingUser() {
        User user = new User();
        user.setUserId(9L);
        user.setUsername("alice");
        user.setPasswordHash("hashed-password");
        user.setRole("STUDENT");
        return user;
    }
}
