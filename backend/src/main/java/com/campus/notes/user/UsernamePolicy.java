/**
 * 文件作用：集中定义用户名合法性规则并在注册/改名前统一校验与规范化，防止非法或冒用保留名注册。
 * 所属层次：基础设施（通用校验工具）
 * 代码逻辑：
 * 1. 通过私有构造器声明为工具类，暴露 MIN_LENGTH=3、MAX_LENGTH=50 两个长度边界常量供外部复用。
 * 2. normalizeForLogin 先对入参做判空与 trim 归一化，空值统一按空串处理，再校验长度与字符集，
 *    供登录在查库与限流前复用同一套 ASCII 字母/数字/下划线规则，避免重音/全角变体产生独立的限流桶（#164）。
 * 3. 用预编译正则 ALLOWED 校验字符集仅允许字母、数字、下划线，避免特殊字符进入账号体系。
 * 4. normalize 在 normalizeForLogin 基础上将用户名转小写（Locale.ROOT）后比对 RESERVED 保留名单，
 *    拦截 admin、root、system 等易冒充名称；登录不校验保留名，避免锁死直接写库创建的管理员账号。
 * 5. 所有违规情况统一抛出 BusinessException(PARAM_INVALID) 并携带中文提示，由上层异常处理转换为统一响应。
 */
package com.campus.notes.user;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;

public final class UsernamePolicy {

    public static final int MIN_LENGTH = 3;
    public static final int MAX_LENGTH = 50;

    private static final Pattern ALLOWED = Pattern.compile("^[A-Za-z0-9_]{" + MIN_LENGTH + "," + MAX_LENGTH + "}$");

    private static final Set<String> RESERVED = Set.of(
            "admin",
            "administrator",
            "root",
            "system",
            "support",
            "moderator",
            "superadmin");

    private UsernamePolicy() {
    }

    public static String normalize(String rawUsername) {
        String username = normalizeForLogin(rawUsername);
        if (RESERVED.contains(username.toLowerCase(Locale.ROOT))) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "该用户名不可用");
        }
        return username;
    }

    /**
     * 登录用归一化：字符集与长度规则与注册一致，但不检查保留名（保留名只约束新注册）。
     */
    public static String normalizeForLogin(String rawUsername) {
        String username = rawUsername == null ? "" : rawUsername.trim();
        if (username.length() < MIN_LENGTH || username.length() > MAX_LENGTH) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "用户名长度需为 3-50 个字符");
        }
        if (!ALLOWED.matcher(username).matches()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "用户名只能包含字母、数字、下划线");
        }
        return username;
    }
}
