/**
 * 文件作用：暴露 AI 问答与 AI 服务配置的 HTTP 接口，并负责登录校验、管理员鉴权、用户级限流与并发控制
 * 所属层次：接口层（Controller）
 * 代码逻辑：
 * 1. POST /api/ai/chat：校验请求体与登录用户，按 userId 限流，并用容量 2 的 Semaphore 限制并发，结果用 ApiResponse.ok 包装；
 *    每轮问答写入会话（sessionId 为空时新建）并返回 sessionId 与 assistantMessageId；AI 调用失败时以 200 + status=error 返回，
 *    失败回答同样已记录，可用 assistantMessageId 重试；限流、并发、归属校验等失败不记录。
 * 1a. GET /api/ai/sessions、GET/DELETE /api/ai/sessions/{sessionId}：按用户隔离地列出、查看、删除历史会话。
 * 2. GET /api/ai/settings：登录用户可读取生效配置、Key 是否已配置与来源，响应只含固定掩码，不返回明文 Key。
 * 3. PATCH /api/ai/settings：仅 ADMIN 可调用，更新 provider/baseUrl/model/API Key，返回更新后的脱敏配置。
 * 4. DELETE /api/ai/settings：仅 ADMIN 可调用，清除在线覆盖、恢复环境变量配置。
 * 5. POST /api/ai/settings/test：仅 ADMIN 可调用，用草稿或已保存配置做连接测试，失败返回可读错误且不回显 Key/上游响应体。
 */
package com.campus.notes.ai;

import java.util.concurrent.Semaphore;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.campus.notes.ai.dto.AiChatRequest;
import com.campus.notes.ai.dto.AiChatResponse;
import com.campus.notes.ai.dto.AiChatSessionDeleteResponse;
import com.campus.notes.ai.dto.AiChatSessionResponse;
import com.campus.notes.ai.dto.AiChatSessionSummaryResponse;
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
    private final AiChatSessionService aiChatSessionService;

    /** 与 AiChatService 的默认检索条数保持一致，用于记录会话使用的 topK。 */
    private static final int DEFAULT_TOP_K = 5;

    public AiChatController(AiChatService aiChatService, RateLimitService rateLimitService,
                            AiSettingsService aiSettingsService,
                            AiChatSessionService aiChatSessionService) {
        this.aiChatService = aiChatService;
        this.rateLimitService = rateLimitService;
        this.aiSettingsService = aiSettingsService;
        this.aiChatSessionService = aiChatSessionService;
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
        if (!chatSlots.tryAcquire()) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS,
                    "AI 服务当前繁忙，请稍后再试");
        }
        try {
            return ApiResponse.ok(askAndRecord(userId, request));
        } finally {
            chatSlots.release();
        }
    }

    // 问答落库：先校验会话归属与重试目标，再调用模型，最后把"提问 + 回答"写入会话。
    // 回答因 AI 服务异常失败时也记录一轮（status=error）并以 200 返回 status=error，
    // 这样页面重载后仍能看到并重试该问题；限流、并发、归属、上限等非 AI 失败不记录，按原错误码抛出。
    private AiChatResponse askAndRecord(Long userId, AiChatRequest request) {
        if (request.retryMessageId() != null && request.sessionId() == null) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "重试必须指明所属会话");
        }
        aiChatSessionService.requireAppendableSession(userId, request.sessionId());
        int topK = request.topK() == null ? DEFAULT_TOP_K : request.topK();
        String question = request.question().trim();

        AiChatResponse result;
        try {
            result = aiChatService.ask(userId, question, topK);
        } catch (BusinessException failure) {
            if (failure.getErrorCode() != ErrorCode.INTERNAL_ERROR) {
                throw failure;
            }
            AiChatSessionService.RecordedTurn turn = aiChatSessionService.completeTurn(
                    userId, request.sessionId(), question, topK, null, null, failure.getMessage(),
                    request.retryMessageId());
            return new AiChatResponse(turn.sessionId(), AiChatResponse.STATUS_ERROR, null,
                    List.of(), failure.getMessage(), turn.assistantMessageId());
        }
        AiChatSessionService.RecordedTurn turn = aiChatSessionService.completeTurn(
                userId, request.sessionId(), question, topK, result.answer(), result.sources(), null,
                request.retryMessageId());
        return new AiChatResponse(turn.sessionId(), AiChatResponse.STATUS_DONE, result.answer(),
                result.sources(), null, turn.assistantMessageId());
    }

    @GetMapping("/sessions")
    public ApiResponse<List<AiChatSessionSummaryResponse>> sessions(
            @AuthenticationPrincipal AuthUser authUser) {
        return ApiResponse.ok(aiChatSessionService.listSessions(currentUserId(authUser)));
    }

    @GetMapping("/sessions/{sessionId}")
    public ApiResponse<AiChatSessionResponse> session(
            @AuthenticationPrincipal AuthUser authUser,
            @PathVariable("sessionId") Long sessionId) {
        return ApiResponse.ok(aiChatSessionService.getSession(currentUserId(authUser), sessionId));
    }

    @DeleteMapping("/sessions/{sessionId}")
    public ApiResponse<AiChatSessionDeleteResponse> deleteSession(
            @AuthenticationPrincipal AuthUser authUser,
            @PathVariable("sessionId") Long sessionId) {
        currentUserId(authUser);
        aiChatSessionService.deleteSession(authUser.userId(), sessionId);
        return ApiResponse.ok(new AiChatSessionDeleteResponse(true));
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
