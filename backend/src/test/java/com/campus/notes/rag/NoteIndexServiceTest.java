/**
 * 文件作用：以 Mockito 单元测试覆盖 NoteIndexService 的笔记索引流程，校验状态流转（PENDING→PROCESSING→INDEXED/FAILED）、分块落库以及陈旧/晚到任务的防护。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. @ExtendWith(MockitoExtension.class) 加 @Mock 隔离 NoteMapper、NoteChunkStore、NoteIndexTx、EmbeddingClient；service() 手工 new NoteIndexService 并注入测试用 EmbeddingProperties（模型 test-model、维度 3）与 ObjectMapper。
 * 2. @BeforeAll initTableInfo 通过 MapperBuilderAssistant 与 TableInfoHelper 手动注册 Note、NoteChunk 的 TableInfo，否则 Lambda 条件构造器无法解析列名。
 * 3. indexesChunksAndCommitsCurrentVersion 校验调用 embedding 后按 userId/noteId/chunkIndex/heading/content 组装 NoteChunk，并以 expectedVersion 交给 noteIndexTx.commit 原子替换分块与写 INDEXED；状态写入 PROCESSING 后不再由本服务直接写 INDEXED。
 * 4. embeddingFailureMarksCurrentVersionFailedWithoutReplacingChunks、chunkPersistenceFailureMarksCurrentVersionFailed 模拟异常，断言状态落到 FAILED 且不提交分块；staleJob* 用例让 selectOne 返回 null 或第二次查不到，验证版本号与软删除条件失效时提前返回、既不更新状态也不触达分块/提交。
 * 5. staleCommitRejectedByTxDoesNotMarkIndexedOrFailed 模拟“旧任务晚到”：两次版本检查都看到旧版本仍有效（检查后、替换前的新版本先完成并写入），
 *    noteIndexTx.commit 返回 false（锁不到旧版本行）时只保留 PROCESSING，不再写 INDEXED/FAILED，也不直接触碰分块。
 * 6. 辅助方法 assertStatuses 用 ArgumentCaptor 抓取每次 noteMapper.update 的 Note 与 LambdaUpdateWrapper，断言只更新 index_status（标题与正文为 null）、
 *    SQL 含 content_version、is_deleted 与 updated_at = updated_at；reindexAllContinuesAfterOneNoteFails 用 spy 抛异常验证单条失败不影响后续笔记。
 */
package com.campus.notes.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.campus.notes.note.Note;
import com.campus.notes.note.NoteMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class NoteIndexServiceTest {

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

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Note.class);
        TableInfoHelper.initTableInfo(assistant, NoteChunk.class);
    }

    @Test
    void indexesChunksAndCommitsCurrentVersion() {
        when(noteMapper.selectOne(any())).thenReturn(note());
        when(noteMapper.update(any(Note.class), any())).thenReturn(1);
        when(embeddingClient.embed(any())).thenReturn(List.of(new float[] {1, 0, 0}));
        when(noteIndexTx.commit(eq(USER_ID), eq(NOTE_ID), eq(VERSION), any())).thenReturn(true);

        service().indexNote(USER_ID, NOTE_ID, VERSION);

        assertStatuses("PROCESSING");
        ArgumentCaptor<List<NoteChunk>> chunksCaptor = listCaptor();
        verify(noteIndexTx).commit(eq(USER_ID), eq(NOTE_ID), eq(VERSION), chunksCaptor.capture());
        assertThat(chunksCaptor.getValue()).hasSize(1);
        NoteChunk chunk = chunksCaptor.getValue().get(0);
        assertThat(chunk.getUserId()).isEqualTo(USER_ID);
        assertThat(chunk.getNoteId()).isEqualTo(NOTE_ID);
        assertThat(chunk.getChunkIndex()).isZero();
        assertThat(chunk.getHeading()).isEqualTo("Topic");
        assertThat(chunk.getContent()).isEqualTo("alpha");
        assertThat(chunk.getEmbeddingModel()).isEqualTo("test-model");
        assertThat(chunk.getEmbeddingDim()).isEqualTo(3);
    }

    @Test
    void embeddingFailureMarksCurrentVersionFailedWithoutReplacingChunks() {
        when(noteMapper.selectOne(any())).thenReturn(note());
        when(noteMapper.update(any(Note.class), any())).thenReturn(1);
        when(embeddingClient.embed(any())).thenThrow(new IllegalStateException("Ollama offline"));

        service().indexNote(USER_ID, NOTE_ID, VERSION);

        assertStatuses("PROCESSING", "FAILED");
        verifyNoInteractions(noteIndexTx);
        verify(noteChunkStore, never()).replace(any(), any(), any());
    }

    @Test
    void staleJobDoesNotStartProcessingOrTouchChunks() {
        when(noteMapper.selectOne(any())).thenReturn(null);

        service().indexNote(USER_ID, NOTE_ID, VERSION);

        verify(noteMapper, never()).update(any(Note.class), any());
        verifyNoInteractions(embeddingClient, noteChunkStore, noteIndexTx);
    }

    @Test
    void jobStaleAfterEmbeddingDoesNotReplaceChunksOrFinishStatus() {
        when(noteMapper.selectOne(any())).thenReturn(note(), null);
        when(noteMapper.update(any(Note.class), any())).thenReturn(1);
        when(embeddingClient.embed(any())).thenReturn(List.of(new float[] {1, 0, 0}));

        service().indexNote(USER_ID, NOTE_ID, VERSION);

        assertStatuses("PROCESSING");
        verifyNoInteractions(noteIndexTx);
        verify(noteChunkStore, never()).replace(any(), any(), any());
    }

    @Test
    void staleCommitRejectedByTxDoesNotMarkIndexedOrFailed() {
        // 旧任务晚到：处理前与落库前两次检查都看到旧版本仍是当前版本（检查后、替换前新版本已写入并完成），
        // 但真正提交时 NoteIndexTx 的版本条件/行锁已锁不到旧版本，返回 false。
        when(noteMapper.selectOne(any())).thenReturn(note());
        when(noteMapper.update(any(Note.class), any())).thenReturn(1);
        when(embeddingClient.embed(any())).thenReturn(List.of(new float[] {1, 0, 0}));
        when(noteIndexTx.commit(eq(USER_ID), eq(NOTE_ID), eq(VERSION), any())).thenReturn(false);

        service().indexNote(USER_ID, NOTE_ID, VERSION);

        // 只留下开头抢到的 PROCESSING；旧任务不能再写 INDEXED 或 FAILED，也不能删除/覆盖新版本分块
        assertStatuses("PROCESSING");
        verify(noteIndexTx).commit(eq(USER_ID), eq(NOTE_ID), eq(VERSION), any());
        verify(noteChunkStore, never()).replace(any(), any(), any());
    }

    @Test
    void chunkPersistenceFailureMarksCurrentVersionFailed() {
        when(noteMapper.selectOne(any())).thenReturn(note());
        when(noteMapper.update(any(Note.class), any())).thenReturn(1);
        when(embeddingClient.embed(any())).thenReturn(List.of(new float[] {1, 0, 0}));
        when(noteIndexTx.commit(eq(USER_ID), eq(NOTE_ID), eq(VERSION), any()))
                .thenThrow(new IllegalStateException("database unavailable"));

        service().indexNote(USER_ID, NOTE_ID, VERSION);

        assertStatuses("PROCESSING", "FAILED");
        verify(noteChunkStore, never()).replace(any(), any(), any());
    }

    @Test
    void emptyNoteBecomesIndexedWithNoChunksOrEmbeddingCall() {
        Note empty = note();
        empty.setContentMd("");
        when(noteMapper.selectOne(any())).thenReturn(empty);
        when(noteMapper.update(any(Note.class), any())).thenReturn(1);
        when(noteIndexTx.commit(eq(USER_ID), eq(NOTE_ID), eq(VERSION), any())).thenReturn(true);

        service().indexNote(USER_ID, NOTE_ID, VERSION);

        assertStatuses("PROCESSING");
        verifyNoInteractions(embeddingClient);
        ArgumentCaptor<List<NoteChunk>> chunksCaptor = listCaptor();
        verify(noteIndexTx).commit(eq(USER_ID), eq(NOTE_ID), eq(VERSION), chunksCaptor.capture());
        assertThat(chunksCaptor.getValue()).isEmpty();
    }

    @Test
    void reindexAllContinuesAfterOneNoteFails() {
        Note first = note();
        first.setNoteId(1L);
        first.setContentVersion(1);
        Note second = note();
        second.setNoteId(2L);
        second.setContentVersion(2);
        when(noteMapper.selectList(any())).thenReturn(List.of(first, second));
        NoteIndexService service = spy(service());
        doThrow(new IllegalStateException("boom"))
                .doNothing()
                .when(service).indexNote(USER_ID, 1L, 1);

        service.reindexAll(USER_ID);

        verify(service).indexNote(USER_ID, 1L, 1);
        verify(service).indexNote(USER_ID, 2L, 2);
    }

    private void assertStatuses(String... statuses) {
        ArgumentCaptor<Note> statusCaptor = ArgumentCaptor.forClass(Note.class);
        @SuppressWarnings({"rawtypes", "unchecked"})
        ArgumentCaptor<LambdaUpdateWrapper<Note>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(noteMapper, times(statuses.length))
                .update(statusCaptor.capture(), wrapperCaptor.capture());
        assertThat(statusCaptor.getAllValues()).extracting(Note::getIndexStatus)
                .containsExactly(statuses);
        assertThat(statusCaptor.getAllValues()).allSatisfy(update -> {
            assertThat(update.getTitle()).isNull();
            assertThat(update.getContentMd()).isNull();
        });
        assertThat(wrapperCaptor.getAllValues()).allSatisfy(wrapper -> {
            assertThat(wrapper.getSqlSegment()).contains("content_version", "is_deleted");
            assertThat(wrapper.getSqlSet()).contains("updated_at = updated_at");
            assertThat(wrapper.getParamNameValuePairs().values()).contains(VERSION);
        });
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static ArgumentCaptor<List<NoteChunk>> listCaptor() {
        return ArgumentCaptor.forClass((Class) List.class);
    }

    private NoteIndexService service() {
        EmbeddingProperties properties = new EmbeddingProperties();
        properties.setModel("test-model");
        properties.setDimension(3);
        return new NoteIndexService(noteMapper, noteChunkStore, noteIndexTx, new MarkdownChunker(),
                embeddingClient, properties, objectMapper);
    }

    private static Note note() {
        Note note = new Note();
        note.setNoteId(NOTE_ID);
        note.setUserId(USER_ID);
        note.setTitle("Note");
        note.setContentMd("# Topic\n\nalpha");
        note.setContentVersion(VERSION);
        note.setIndexStatus("PENDING");
        note.setIsDeleted(false);
        return note;
    }
}
