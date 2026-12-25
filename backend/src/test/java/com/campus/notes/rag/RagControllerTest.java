/**
 * 文件作用：以 @WebMvcTest 验证 RagController 检索接口的查询长度校验与并发闸门：过长的 query 直接 400，并发满了返回 429，名额用完会归还。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. @MockitoBean 替换 RagSearchService 与 RateLimitService（放行所有限流），导入 GlobalExceptionHandler 以获得与线上一致的状态码与 code；
 *    因为关闭了过滤器链，search() 辅助方法直接往当前线程的 SecurityContextHolder 写入登录用户，池线程里同样可用。
 * 2. searchRejectsQueryLongerThanLimit 断言超过 1000 字符的 query 返回 400 / PARAM_INVALID，且既不消耗限流名额也不触达检索服务；恰好 1000 字符放行。
 * 3. searchRejectsWhenConcurrencySlotsAreExhausted 用 latch 让 4 个检索请求卡在服务层占满名额，第 5 个请求应得到 429 / TOO_MANY_REQUESTS；
 *    释放 latch 后 4 个请求全部 200，再补一次请求验证名额已在 finally 中归还。
 */
package com.campus.notes.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.campus.notes.auth.AuthUser;
import com.campus.notes.common.GlobalExceptionHandler;
import com.campus.notes.common.RateLimitService;
import com.campus.notes.rag.dto.RagSearchResponse;

@WebMvcTest(RagController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import(GlobalExceptionHandler.class)
class RagControllerTest {

    private static final AuthUser STUDENT = new AuthUser(2L, "alice", "STUDENT");
    private static final int MAX_QUERY_LENGTH = 1000;
    private static final int MAX_CONCURRENT_SEARCHES = 4;

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    RagSearchService ragSearchService;

    @MockitoBean
    RateLimitService rateLimitService;

    @Test
    void searchRejectsQueryLongerThanLimit() throws Exception {
        when(rateLimitService.tryAcquire(anyLong(), any())).thenReturn(true);
        when(ragSearchService.search(anyLong(), any(), anyInt()))
                .thenReturn(new RagSearchResponse(List.of()));

        search("a".repeat(MAX_QUERY_LENGTH + 1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PARAM_INVALID"));
        // 超长请求不消耗限流名额，也不触达检索服务
        verify(rateLimitService, never()).tryAcquire(anyLong(), any());
        verify(ragSearchService, never()).search(anyLong(), any(), anyInt());

        search("a".repeat(MAX_QUERY_LENGTH)).andExpect(status().isOk());
    }

    @Test
    void searchRejectsWhenConcurrencySlotsAreExhausted() throws Exception {
        when(rateLimitService.tryAcquire(anyLong(), any())).thenReturn(true);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(MAX_CONCURRENT_SEARCHES);
        when(ragSearchService.search(anyLong(), any(), anyInt())).thenAnswer(invocation -> {
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
            return new RagSearchResponse(List.of());
        });

        ExecutorService clients = Executors.newFixedThreadPool(MAX_CONCURRENT_SEARCHES);
        try {
            List<Future<MvcResult>> running = new ArrayList<>();
            for (int i = 0; i < MAX_CONCURRENT_SEARCHES; i++) {
                String query = "q" + i;
                running.add(clients.submit(() -> search(query).andReturn()));
            }
            // 等 4 个请求都进入服务层，把名额占满
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

            search("overflow")
                    .andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
            verify(ragSearchService, never()).search(eq(STUDENT.userId()), eq("overflow"), anyInt());

            release.countDown();
            for (Future<MvcResult> result : running) {
                assertThat(result.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
            }
        } finally {
            release.countDown();
            clients.shutdownNow();
        }
        verify(ragSearchService, times(MAX_CONCURRENT_SEARCHES)).search(anyLong(), any(), anyInt());

        // 名额在 finally 中归还：之后的新请求可以正常进入服务层
        search("after-release")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"));
    }

    // 以 STUDENT 身份发起一次检索请求，请求结束后清理线程绑定的安全上下文
    private ResultActions search(String query) throws Exception {
        SecurityContextHolder.getContext().setAuthentication(authFor(STUDENT));
        try {
            return mockMvc.perform(get("/api/rag/search").param("query", query));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static UsernamePasswordAuthenticationToken authFor(AuthUser user) {
        return new UsernamePasswordAuthenticationToken(user, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + user.role())));
    }
}
