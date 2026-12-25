/**
 * 文件作用：RAG 语义检索的 HTTP 入口，提供检索、配置信息查询与重建索引三个接口。
 * 所属层次：接口层（Controller）
 * 代码逻辑：
 * 1. 类上 @RestController + @RequestMapping("/api/rag")，统一用 ApiResponse 包装返回体。
 * 2. GET /search：从 @AuthenticationPrincipal 取当前用户，先校验 query 长度不超过 1000 个字符（否则 PARAM_INVALID），
 *    再经 RateLimitService.RAG_SEARCH 限流，超限抛 TOO_MANY_REQUESTS；之后用容量 4 的 Semaphore searchSlots 限制同时在执行的检索数，
 *    抢不到名额同样抛 TOO_MANY_REQUESTS，名额在 finally 中归还；最后才委托 RagSearchService.search(query, topK 默认 5)。
 *    检索要一次性加载该用户全部已索引分块的向量做全量余弦计算，内存与 CPU 开销大，必须限制并发与输入规模。
 * 3. GET /settings：直接返回当前用户的索引统计与 embedding 配置信息。
 * 4. POST /reindex：先按 RAG_REINDEX 动作限流（提示 5 分钟后重试），再触发该用户全量重建并返回受影响笔记数。
 * 5. currentUserId() 对匿名请求统一抛 BusinessException(UNAUTHORIZED)，避免空指针并保证所有操作都绑定真实用户。
 */
package com.campus.notes.rag;

import java.util.concurrent.Semaphore;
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

    // 查询文本最大长度（字符）
    private static final int MAX_QUERY_LENGTH = 1000;
    // 同时执行的语义检索上限：每个请求都要把该用户的分块向量全部载入内存做全量打分
    private static final int MAX_CONCURRENT_SEARCHES = 4;

    private final RagSearchService ragSearchService;
    private final RateLimitService rateLimitService;
    private final Semaphore searchSlots = new Semaphore(MAX_CONCURRENT_SEARCHES);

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
        // 查询文本会整体送给 embedding 服务，过长既拖慢向量化，也可能被当作滥用，这里与 topK 一样按 PARAM_INVALID 处理
        if (query.length() > MAX_QUERY_LENGTH) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "检索内容不能超过 " + MAX_QUERY_LENGTH + " 个字符");
        }
        if (!rateLimitService.tryAcquire(userId, RateLimitService.Action.RAG_SEARCH)) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS,
                    "检索请求过于频繁，请稍后再试");
        }
        if (!searchSlots.tryAcquire()) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS,
                    "语义检索服务当前繁忙，请稍后再试");
        }
        try {
            return ApiResponse.ok(ragSearchService.search(userId, query, topK));
        } finally {
            searchSlots.release();
        }
    }

    @GetMapping("/settings")
    public ApiResponse<RagSettingsResponse> settings(
            @AuthenticationPrincipal AuthUser authUser) {
        return ApiResponse.ok(ragSearchService.settings(currentUserId(authUser)));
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
