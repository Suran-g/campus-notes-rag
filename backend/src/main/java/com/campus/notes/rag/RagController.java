/**
 * 文件作用：RAG 语义检索的 HTTP 入口，提供检索、配置信息查询与重建索引三个接口。
 * 所属层次：接口层（Controller）
 * 代码逻辑：
 * 1. 类上 @RestController + @RequestMapping("/api/rag")，统一用 ApiResponse 包装返回体。
 * 2. GET /search：从 @AuthenticationPrincipal 取当前用户，先经 RateLimitService.RAG_SEARCH 限流，超限抛 TOO_MANY_REQUESTS，再委托 RagSearchService.search(query, topK 默认 5)。
 * 3. GET /settings：直接返回当前用户的索引统计与 embedding 配置信息。
 * 4. POST /reindex：先按 RAG_REINDEX 动作限流（提示 5 分钟后重试），再触发该用户全量重建并返回受影响笔记数。
 * 5. currentUserId() 对匿名请求统一抛 BusinessException(UNAUTHORIZED)，避免空指针并保证所有操作都绑定真实用户。
 */
package com.campus.notes.rag;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.campus.notes.auth.AuthUser;
import com.campus.notes.common.ApiResponse;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.common.RateLimitService;
import com.campus.notes.rag.dto.RagReindexResponse;
import com.campus.notes.rag.dto.RagSearchResponse;
import com.campus.notes.rag.dto.RagSettingsResponse;

@RestController
@RequestMapping("/api/rag")
public class RagController {

    private final RagSearchService ragSearchService;
    private final RateLimitService rateLimitService;

    public RagController(RagSearchService ragSearchService, RateLimitService rateLimitService) {
        this.ragSearchService = ragSearchService;
        this.rateLimitService = rateLimitService;
    }

    @GetMapping("/search")
    public ApiResponse<RagSearchResponse> search(
            @AuthenticationPrincipal AuthUser authUser,
            @RequestParam("query") String query,
            @RequestParam(name = "topK", defaultValue = "5") int topK) {
        Long userId = currentUserId(authUser);
        if (!rateLimitService.tryAcquire(userId, RateLimitService.Action.RAG_SEARCH)) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS,
                    "检索请求过于频繁，请稍后再试");
        }
        return ApiResponse.ok(ragSearchService.search(userId, query, topK));
    }

    @GetMapping("/settings")
    public ApiResponse<RagSettingsResponse> settings(
            @AuthenticationPrincipal AuthUser authUser) {
        return ApiResponse.ok(ragSearchService.settings(currentUserId(authUser), authUser));
    }

    @PostMapping("/reindex")
    public ApiResponse<RagReindexResponse> reindex(
            @AuthenticationPrincipal AuthUser authUser) {
        Long userId = currentUserId(authUser);
        if (!rateLimitService.tryAcquire(userId, RateLimitService.Action.RAG_REINDEX)) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS,
                    "重建索引过于频繁，请 5 分钟后再试");
        }
        return ApiResponse.ok(ragSearchService.reindex(userId));
    }

    private static Long currentUserId(AuthUser authUser) {
        if (authUser == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return authUser.userId();
    }
}
