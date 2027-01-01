/**
 * 文件作用：暴露 AI 问答与 AI 服务配置的 HTTP 接口，并负责登录校验、管理员鉴权、用户级限流与并发控制
 * 所属层次：接口层（Controller）
 * 代码逻辑：
 * 1. POST /api/ai/chat：校验请求体与登录用户，按 userId 限流，并用容量 2 的 Semaphore 限制并发，结果用 ApiResponse.ok 包装。
 * 2. GET /api/ai/settings：登录用户可读取生效配置、Key 是否已配置与来源，响应只含固定掩码，不返回明文 Key。
 * 3. PATCH /api/ai/settings：仅 ADMIN 可调用，更新 provider/baseUrl/model/API Key，返回更新后的脱敏配置。
 * 4. DELETE /api/ai/settings：仅 ADMIN 可调用，清除在线覆盖、恢复环境变量配置。
 * 5. POST /api/ai/settings/test：仅 ADMIN 可调用，用草稿或已保存配置做连接测试，失败返回可读错误且不回显 Key/上游响应体。
 */
package com.campus.notes.ai;

import java.time.LocalDate;
import java.util.concurrent.Semaphore;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.campus.notes.ai.dto.AiChatRequest;
import com.campus.notes.ai.dto.AiChatResponse;
import com.campus.notes.ai.dto.AiSettingsResponse;
import com.campus.notes.ai.dto.AiSettingsTestRequest;
import com.campus.notes.ai.dto.AiSettingsTestResponse;
import com.campus.notes.ai.dto.AiSettingsUpdateRequest;
import com.campus.notes.auth.AuthUser;
import com.campus.notes.common.ApiResponse;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.common.RateLimitService;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/ai")
public class AiChatController {

    private static final int MAX_CONCURRENT_REQUESTS = 2;

    private final AiChatService aiChatService;
    private final RateLimitService rateLimitService;
    private final AiSettingsService aiSettingsService;
    private final AiUsageService aiUsageService;

    public AiChatController(AiChatService aiChatService, RateLimitService rateLimitService,
                            AiSettingsService aiSettingsService, AiUsageService aiUsageService) {
        this.aiChatService = aiChatService;
        this.rateLimitService = rateLimitService;
        this.aiSettingsService = aiSettingsService;
        this.aiUsageService = aiUsageService;
    }

    private final Semaphore chatSlots = new Semaphore(MAX_CONCURRENT_REQUESTS);

    @PostMapping("/chat")
    public ApiResponse<AiChatResponse> chat(
            @AuthenticationPrincipal AuthUser authUser,
            @Valid @RequestBody AiChatRequest request) {
        if (request == null) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "请求体不能为空");
        }
        Long userId = currentUserId(authUser);
        if (!rateLimitService.tryAcquire(userId, RateLimitService.Action.AI_CHAT)) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS,
                    "AI 问答请求过于频繁，请稍后再试");
        }
        // 每日配额在请求进入时即计数（即使后续模型调用失败也计入当日额度），并先于并发信号量判断
        if (!aiUsageService.tryRecord(userId, LocalDate.now())) {
            String message = aiUsageService.exceededKind(userId, LocalDate.now())
                    == AiUsageService.QuotaKind.USER
                    ? "您今日的 AI 问答额度已用完，请明天再试"
                    : "全站今日 AI 问答额度已用完，请明天再试";
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, message);
        }
        if (!chatSlots.tryAcquire()) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS,
                    "AI 服务当前繁忙，请稍后再试");
        }
        try {
            return ApiResponse.ok(aiChatService.ask(userId, request.question(), request.topK()));
        } finally {
            chatSlots.release();
        }
    }

    @GetMapping("/settings")
    public ApiResponse<AiSettingsResponse> settings(
            @AuthenticationPrincipal AuthUser authUser) {
        currentUserId(authUser);
        return ApiResponse.ok(aiSettingsService.get(authUser));
    }

    @PatchMapping("/settings")
    public ApiResponse<AiSettingsResponse> updateSettings(
            @AuthenticationPrincipal AuthUser authUser,
            @Valid @RequestBody AiSettingsUpdateRequest request) {
        return ApiResponse.ok(aiSettingsService.update(requireAdmin(authUser), request));
    }

    @DeleteMapping("/settings")
    public ApiResponse<AiSettingsResponse> clearSettings(
            @AuthenticationPrincipal AuthUser authUser) {
        return ApiResponse.ok(aiSettingsService.clear(requireAdmin(authUser)));
    }

    @PostMapping("/settings/test")
    public ApiResponse<AiSettingsTestResponse> testSettings(
            @AuthenticationPrincipal AuthUser authUser,
            @Valid @RequestBody AiSettingsTestRequest request) {
        aiSettingsService.testConnection(requireAdmin(authUser), request);
        return ApiResponse.ok(new AiSettingsTestResponse(true));
    }

    private static Long currentUserId(AuthUser authUser) {
        if (authUser == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return authUser.userId();
    }

    private static AuthUser requireAdmin(AuthUser authUser) {
        currentUserId(authUser);
        if (!"ADMIN".equalsIgnoreCase(authUser.role())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅管理员可以修改 AI 配置");
        }
        return authUser;
    }
}
