/**
 * 文件作用：监听索引相关事件，把建索引动作从业务事务中解耦到独立线程池异步执行，并在队列满时显式标记失败而非静默丢弃。
* 所属层次：业务层（Service）
* 代码逻辑：
 * 1. onNoteIndex 监听 NoteIndexEvent，用 @TransactionalEventListener(AFTER_COMMIT, fallbackExecution = true) 保证事务提交后（无事务时也执行）再投递。
 *    这里不再使用 @Async：@Async 的提交动作发生在代理层，队列满时抛出的 TaskRejectedException 拿不到事件上下文，只会被 Spring 记录日志，笔记永久停在 PENDING。
 * 2. enqueue() 自己把任务提交到 indexExecutor：入队成功返回 true；被拒绝（队列满）时记 WARN 日志并调用 NoteIndexService.markIndexFailed
 *    按版本号把笔记写成 FAILED，返回 false，异常不会传播到请求线程；执行器已关闭（应用停机中）时不改状态，留给下次启动的补扫处理。
 * 3. 任务体内部再兜底捕获 RuntimeException 记 error 日志，等价于原先 @Async 的未捕获异常处理器。
 * 4. onReindexAll 监听 NoteReindexAllEvent，仍用单线程的 reindexExecutor，避免全量重建任务彼此并发抢占。
 * 5. 两个方法都只做转发，具体分块、向量化、落库逻辑全部委托给 NoteIndexService，异常由 Service 内部记录日志并写 FAILED 状态。
 */
package com.campus.notes.rag;

import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class NoteIndexListener {

    private static final Logger log = LoggerFactory.getLogger(NoteIndexListener.class);

    private final NoteIndexService noteIndexService;
    private final Executor indexExecutor;

    public NoteIndexListener(NoteIndexService noteIndexService,
            @Qualifier("indexExecutor") Executor indexExecutor) {
        this.noteIndexService = noteIndexService;
        this.indexExecutor = indexExecutor;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onNoteIndex(NoteIndexEvent event) {
        enqueue(event);
    }

    // 把单篇索引任务投递到 indexExecutor；队列满时显式标记 FAILED，返回是否成功入队
    public boolean enqueue(NoteIndexEvent event) {
        try {
            indexExecutor.execute(() -> runSafely(event));
            return true;
        } catch (TaskRejectedException ex) {
            log.warn("Index queue full, note {} (user {}) rejected", event.noteId(), event.userId());
            markFailedQuietly(event);
            return false;
        }
    }

    private void runSafely(NoteIndexEvent event) {
        try {
            noteIndexService.indexNote(event.userId(), event.noteId(), event.contentVersion());
        } catch (RuntimeException ex) {
            log.error("Unexpected index failure for note {} version {} (user {})",
                    event.noteId(), event.contentVersion(), event.userId(), ex);
        }
    }

    // 执行器已关闭说明应用正在停机，此时保持 PENDING，交给下次启动的补扫；其余拒绝原因按版本号写 FAILED
    private void markFailedQuietly(NoteIndexEvent event) {
        try {
            if (isShutdown()) {
                log.warn("Index executor is shutting down, note {} (user {}) left for startup recovery",
                        event.noteId(), event.userId());
                return;
            }
            noteIndexService.markIndexFailed(event.userId(), event.noteId(), event.contentVersion());
        } catch (RuntimeException ex) {
            log.error("Could not mark rejected note {} (user {}) as FAILED",
                    event.noteId(), event.userId(), ex);
        }
    }

    private boolean isShutdown() {
        return indexExecutor instanceof ThreadPoolTaskExecutor taskExecutor
                && taskExecutor.getThreadPoolExecutor() != null
                && taskExecutor.getThreadPoolExecutor().isShutdown();
    }

    @Async("reindexExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onReindexAll(NoteReindexAllEvent event) {
        noteIndexService.reindexAll(event.userId());
    }
}
