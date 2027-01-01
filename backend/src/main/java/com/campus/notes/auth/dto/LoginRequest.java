/**
 * 文件作用：承载登录接口的请求参数，在进入业务层前完成基础格式校验。
 * 所属层次：数据传输对象（DTO/record）
 * 代码逻辑：
 * 1. 以 record 定义 username 与 password 两个字段，均由 @NotBlank 保证非空。
 * 2. username 限制长度 3-50，password 限制长度 8-64，越界时由 @Valid 拦截并返回参数校验失败。
 * 3. captchaId 与 captchaCode 为图像验证码必填字段：captchaId 来自 GET /api/auth/captcha 返回，
 *    captchaCode 是用户输入的 4 位字符；缺失或长度不对时由 @Valid 拦截，防止旧客户端绕过人机校验。
 * 4. 更细的用户名 trim 与字符集校验（仅 ASCII 字母/数字/下划线，3-50，与注册一致；重音/全角变体直接拒绝）、
 *    密码字节数校验与验证码一次性校验由 AuthService 在业务层继续完成。
 */
package com.campus.notes.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record LoginRequest(
        @NotBlank @Size(min = 3, max = 50) String username,
        @NotBlank @Size(min = 8, max = 64) String password,
        @NotBlank @Size(max = 64) String captchaId,
        @NotBlank @Size(min = 4, max = 8) String captchaCode) {
}
