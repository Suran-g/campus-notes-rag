/**
 * 文件作用：以 Mockito 单元测试覆盖 RagSearchService 的语义检索、索引设置查询与全量重建入口，并验证余弦相似度静态方法的边界情况。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. @Mock 掉 NoteMapper、NoteChunkMapper、EmbeddingClient、ApplicationEventPublisher；service() 手工构造 RagSearchService 并注入 EmbeddingProperties（模型、维度 2）与 ObjectMapper。
 * 2. @BeforeAll 用 TableInfoHelper 预注册 Note、NoteChunk 的 TableInfo，保证 LambdaQueryWrapper 能解析字段名。
 * 3. cosineRanksMostSimilarChunksFirstAndAppliesTopK 断言结果按余弦分数降序并截断到 topK，查询词会被 trim；searchIsScopedToActiveNotesOwnedByTheUser 用其他用户、已删除笔记的分块验证用户隔离与软删除过滤，
 *    并抓取 wrapper 断言分块查询 SQL 含 user_id 与 note_id IN、只 select 打分需要的列；searchWithoutIndexedNotesSkipsEmbeddingAndChunkQuery 断言没有已索引笔记时不调用 embedding、不查分块表。
 * 4. settingsReturnsReadOnlyConfigurationAndStatusCounts 校验按 INDEXED/PENDING/PROCESSING/FAILED 统计的计数，并用 verifyNoInteractions 证明只读查询不会触发 embedding 或分块表访问。
 * 5. reindexMarksAllNotesPendingAndPublishesOneJob 验证把所有笔记状态置为 PENDING 且只发布一次 NoteReindexAllEvent；cosineHandlesZeroVectorsAndDimensionMismatch 覆盖正交向量返回 0、零向量返回 0、维度不一致抛 IllegalArgumentException。
 */
package com.campus.notes.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.campus.notes.note.Note;
import com.campus.notes.note.NoteMapper;
import com.campus.notes.rag.dto.RagSearchResponse;
import com.campus.notes.rag.dto.RagSettingsResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

@ExtendWith(MockitoExtension.class)
class RagSearchServiceTest {

    private static final long USER_ID = 9L;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Mock
    NoteMapper noteMapper;

    @Mock
    NoteChunkMapper noteChunkMapper;

    @Mock
    EmbeddingClient embeddingClient;

    @Mock
    ApplicationEventPublisher eventPublisher;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Note.class);
        TableInfoHelper.initTableInfo(assistant, NoteChunk.class);
    }

    @Test
    void cosineRanksMostSimilarChunksFirstAndAppliesTopK() {
        when(embeddingClient.embed(List.of("semantic"))).thenReturn(List.of(new float[] {1, 0}));
        when(noteMapper.selectList(any())).thenReturn(List.of(
                note(1L, "First"), note(2L, "Second")));
        when(noteChunkMapper.selectList(any())).thenReturn(List.of(
                chunk(USER_ID, 1L, 0, "Root", "exact", new float[] {1, 0}),
                chunk(USER_ID, 2L, 0, "Other", "unrelated", new float[] {0, 1}),
                chunk(USER_ID, 1L, 1, "Root > Child", "close", new float[] {0.8f, 0.2f})));

        RagSearchResponse response = service().search(USER_ID, " semantic ", 2);

        assertThat(response.results()).hasSize(2);
        assertThat(response.results().get(0).noteId()).isEqualTo(1L);
        assertThat(response.results().get(0).title()).isEqualTo("First");
        assertThat(response.results().get(0).heading()).isEqualTo("Root");
        assertThat(response.results().get(0).content()).isEqualTo("exact");
        assertThat(response.results().get(0).score()).isEqualTo(1.0);
        assertThat(response.results().get(1).heading()).isEqualTo("Root > Child");
        assertThat(response.results().get(0).score())
                .isGreaterThan(response.results().get(1).score());
    }

    @Test
    void searchIsScopedToActiveNotesOwnedByTheUser() {
        when(embeddingClient.embed(List.of("query"))).thenReturn(List.of(new float[] {1, 0}));
        when(noteMapper.selectList(any())).thenReturn(List.of(note(1L, "Active")));
        when(noteChunkMapper.selectList(any())).thenReturn(List.of(
                chunk(USER_ID, 1L, 0, "Mine", "mine", new float[] {1, 0}),
                chunk(USER_ID, 2L, 0, "Deleted", "deleted note", new float[] {1, 0}),
                chunk(8L, 1L, 1, "Foreign", "foreign user", new float[] {1, 0})));

        RagSearchResponse response = service().search(USER_ID, "query", 5);

        assertThat(response.results()).hasSize(1);
        assertThat(response.results().get(0).content()).isEqualTo("mine");

        @SuppressWarnings({"rawtypes", "unchecked"})
        ArgumentCaptor<LambdaQueryWrapper<NoteChunk>> chunkQuery =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(noteChunkMapper).selectList(chunkQuery.capture());
        assertThat(chunkQuery.getValue().getSqlSegment()).contains("user_id", "note_id");
        assertThat(chunkQuery.getValue().getParamNameValuePairs().values())
                .contains(USER_ID, 1L);
        assertThat(chunkQuery.getValue().getSqlSelect())
                .contains("chunk_id", "note_id", "heading", "content", "embedding")
                .doesNotContain("embedding_model", "created_at");
    }

    @Test
    void searchWithoutIndexedNotesSkipsEmbeddingAndChunkQuery() {
        // 有笔记但都未建好索引：不应调用 embedding，也不应查询分块表
        when(noteMapper.selectList(any())).thenReturn(List.of(
                note(1L, "Pending", "PENDING"), note(2L, "Failed", "FAILED")));

        RagSearchResponse response = service().search(USER_ID, "query", 5);

        assertThat(response.results()).isEmpty();
        verifyNoInteractions(embeddingClient, noteChunkMapper);
    }

    @Test
    void searchWithoutAnyNoteSkipsEmbeddingAndChunkQuery() {
        when(noteMapper.selectList(any())).thenReturn(List.of());

        RagSearchResponse response = service().search(USER_ID, "query", 5);

        assertThat(response.results()).isEmpty();
        verifyNoInteractions(embeddingClient, noteChunkMapper);
    }

    @Test
    void settingsReturnsReadOnlyConfigurationAndStatusCounts() {
        when(noteMapper.selectList(any())).thenReturn(List.of(
                note(1L, "Indexed", "INDEXED"),
                note(2L, "Indexed too", "INDEXED"),
                note(3L, "Pending", "PENDING"),
                note(4L, "Processing", "PROCESSING"),
                note(5L, "Failed", "FAILED")));

        RagSettingsResponse response = service().settings(USER_ID);

        assertThat(response.provider()).isEqualTo("local");
        assertThat(response.baseUrl()).isEqualTo("http://localhost:11434");
        assertThat(response.model()).isEqualTo("test-model");
        assertThat(response.dimension()).isEqualTo(2);
        assertThat(response.totalNotes()).isEqualTo(5);
        assertThat(response.indexedNotes()).isEqualTo(2);
        assertThat(response.pendingNotes()).isEqualTo(1);
        assertThat(response.processingNotes()).isEqualTo(1);
        assertThat(response.failedNotes()).isEqualTo(1);
        verifyNoInteractions(embeddingClient, noteChunkMapper);
    }

    @Test
    void reindexMarksAllNotesPendingAndPublishesOneJob() {
        Note empty = note(1L, "Empty");
        empty.setContentMd("");
        Note body = note(2L, "Body");
        when(noteMapper.selectList(any())).thenReturn(List.of(empty, body));

        var response = service().reindex(USER_ID);

        assertThat(response.queued()).isEqualTo(2);
        ArgumentCaptor<Note> noteCaptor = ArgumentCaptor.forClass(Note.class);
        verify(noteMapper).update(noteCaptor.capture(), any());
        assertThat(noteCaptor.getValue().getIndexStatus()).isEqualTo("PENDING");
        verify(eventPublisher).publishEvent(new NoteReindexAllEvent(USER_ID));
        verifyNoMoreInteractions(eventPublisher);
    }

    @Test
    void cosineHandlesZeroVectorsAndDimensionMismatch() {
        assertThat(RagSearchService.cosine(new float[] {1, 0}, new float[] {0, 1})).isZero();
        assertThat(RagSearchService.cosine(new float[] {0, 0}, new float[] {1, 0})).isZero();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> RagSearchService.cosine(new float[] {1}, new float[] {1, 2}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private RagSearchService service() {
        EmbeddingProperties properties = new EmbeddingProperties();
        properties.setModel("test-model");
        properties.setDimension(2);
        return new RagSearchService(noteMapper, noteChunkMapper, embeddingClient,
                properties, OBJECT_MAPPER, eventPublisher);
    }

    private static Note note(Long noteId, String title) {
        return note(noteId, title, "INDEXED");
    }

    private static Note note(Long noteId, String title, String status) {
        Note note = new Note();
        note.setNoteId(noteId);
        note.setUserId(USER_ID);
        note.setTitle(title);
        note.setContentMd("body");
        note.setContentVersion(noteId.intValue());
        note.setIndexStatus(status);
        note.setIsDeleted(false);
        return note;
    }

    private static NoteChunk chunk(Long userId, Long noteId, int index, String heading,
                                   String content, float[] embedding) {
        NoteChunk chunk = new NoteChunk();
        chunk.setChunkId(noteId * 10 + index);
        chunk.setUserId(userId);
        chunk.setNoteId(noteId);
        chunk.setChunkIndex(index);
        chunk.setHeading(heading);
        chunk.setContent(content);
        chunk.setEmbeddingDim(embedding.length);
        try {
            chunk.setEmbedding(OBJECT_MAPPER.writeValueAsString(embedding));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        return chunk;
    }
}
