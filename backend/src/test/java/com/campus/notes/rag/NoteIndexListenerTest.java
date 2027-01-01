/**
 * 文件作用：验证 NoteIndexListener 的投递行为：正常入队后任务在 indexExecutor 上执行；队列满时笔记被显式标记 FAILED 且异常不会传播。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 使用真实的 ThreadPoolTaskExecutor（核心 1、最大 1、队列 1）复现饱和：先用一个阻塞在 CountDownLatch 上的任务占住线程，再用一个任务填满队列。
 * 2. rejectedTaskMarksNoteFailedWithoutPropagating 断言饱和时 onNoteIndex 不抛异常、笔记被写 FAILED；rejectedStaleVersionDoesNotOverwriteStatus 断言版本已变更时写不进去也不触达分块。
 * 3. acceptedTaskRunsIndexNoteOnExecutor 断言正常路径下任务确实在线程池上异步执行 indexNote。
 * 4. NoteIndexService 用真实的 MarkdownChunker 与 Mock 的 NoteMapper 手工构造，便于用 ArgumentCaptor 断言写入的状态值。
 */
package com.campus.notes.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.campus.notes.note.Note;
import com.campus.notes.note.NoteMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@ExtendWith(MockitoExtension.class)
class NoteIndexListenerTest {

    private static final long USER_ID = 9L;
    private static final long NOTE_ID = 7L;
    private static final int VERSION = 4;

    @Mock
    NoteMapper noteMapper;

    @Mock
    NoteChunkStore noteChunkStore;

    @Mock
    NoteIndexTx noteIndexTx;

    @Mock
    EmbeddingClient embeddingClient;

    private ThreadPoolTaskExecutor executor;
    private CountDownLatch threadBlocker;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Note.class);
        TableInfoHelper.initTableInfo(assistant, NoteChunk.class);
    }

    @BeforeEach
    void saturateExecutor() throws InterruptedException {
        // 核心 1、最大 1、队列 1：一个阻塞任务占住线程，另一个任务填满队列，之后的提交都会被拒绝
        executor = newExecutor(1);
        threadBlocker = new CountDownLatch(1);
        executor.execute(() -> await(threadBlocker));
        executor.execute(() -> { });
        assertThat(executor.getThreadPoolExecutor().getQueue().remainingCapacity()).isZero();
    }

    @AfterEach
    void shutdownExecutor() {
        threadBlocker.countDown();
        executor.shutdown();
    }

    @Test
    void rejectedTaskMarksNoteFailedWithoutPropagating() {
        when(noteMapper.update(any(Note.class), any())).thenReturn(1);
        NoteIndexListener listener = new NoteIndexListener(service(), executor);

        assertThatCode(() -> listener.onNoteIndex(new NoteIndexEvent(USER_ID, NOTE_ID, VERSION)))
                .doesNotThrowAnyException();

        ArgumentCaptor<Note> statusCaptor = ArgumentCaptor.forClass(Note.class);
        verify(noteMapper).update(statusCaptor.capture(), any());
        assertThat(statusCaptor.getAllValues()).extracting(Note::getIndexStatus)
                .containsExactly("FAILED");
        assertThat(statusCaptor.getAllValues()).allSatisfy(update -> {
            assertThat(update.getTitle()).isNull();
            assertThat(update.getContentMd()).isNull();
        });
    }

    @Test
    void rejectedStaleVersionDoesNotOverwriteStatus() {
        when(noteMapper.update(any(Note.class), any())).thenReturn(0);
        NoteIndexListener listener = new NoteIndexListener(service(), executor);

        listener.enqueue(new NoteIndexEvent(USER_ID, NOTE_ID, VERSION));

        // 版本已变更时 update 影响 0 行，不抛异常，也不再去触达分块与 embedding
        verify(noteMapper).update(any(Note.class), any());
        verifyNoInteractions(embeddingClient, noteChunkStore, noteIndexTx);
    }

    @Test
    void acceptedTaskRunsIndexNoteOnExecutor() {
        // 换成未饱和的执行器（队列容量 2），验证任务被接受并真正在池线程上执行
        executor.shutdown();
        executor = newExecutor(2);
        NoteIndexService service = spy(service());
        NoteIndexListener listener = new NoteIndexListener(service, executor);

        assertThat(listener.enqueue(new NoteIndexEvent(USER_ID, NOTE_ID, VERSION))).isTrue();

        verify(service, timeout(5000)).indexNote(USER_ID, NOTE_ID, VERSION);
    }

    private NoteIndexService service() {
        EmbeddingProperties properties = new EmbeddingProperties();
        properties.setModel("test-model");
        properties.setDimension(3);
        return new NoteIndexService(noteMapper, noteChunkStore, noteIndexTx, new MarkdownChunker(),
                embeddingClient, properties, new ObjectMapper());
    }

    private static ThreadPoolTaskExecutor newExecutor(int queueCapacity) {
        ThreadPoolTaskExecutor created = new ThreadPoolTaskExecutor();
        created.setCorePoolSize(1);
        created.setMaxPoolSize(1);
        created.setQueueCapacity(queueCapacity);
        created.setThreadNamePrefix("test-index-");
        created.initialize();
        return created;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
