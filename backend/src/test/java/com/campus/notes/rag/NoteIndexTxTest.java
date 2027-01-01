/**
 * 文件作用：以 Mockito 单元测试覆盖 NoteIndexTx 的原子提交语义：只有锁到当前版本才替换分块并写 INDEXED，过期版本不触碰任何数据。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 用 @Mock 隔离 NoteMapper 与 NoteChunkStore；@BeforeAll 注册 Note、NoteChunk 的 TableInfo，便于断言 Lambda 条件与 SQL 片段。
 * 2. commitsChunksAndIndexedStatusOnlyAfterLockingCurrentVersion：断言调用顺序为“按版本锁行（FOR UPDATE）→ 替换分块 → 写 INDEXED”，
 *    锁行条件包含 note_id/user_id/is_deleted/content_version，状态更新同样带版本与软删除条件且只写 index_status。
 * 3. staleVersionReturnsFalseWithoutTouchingChunksOrStatus：锁行查询返回 null（新版本已写入/已删除）时返回 false，
 *    不调用分块替换、不执行状态更新。
 * 4. statusUpdateMissThrowsSoChunkReplacementRollsBack：锁到行后状态更新意外影响 0 行时抛 IllegalStateException，让事务回滚分块改动。
 */
package com.campus.notes.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.campus.notes.note.Note;
import com.campus.notes.note.NoteMapper;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class NoteIndexTxTest {

    private static final long USER_ID = 9L;
    private static final long NOTE_ID = 7L;
    private static final int VERSION = 4;

    @Mock
    NoteMapper noteMapper;

    @Mock
    NoteChunkStore noteChunkStore;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Note.class);
        TableInfoHelper.initTableInfo(assistant, NoteChunk.class);
    }

    @Test
    void commitsChunksAndIndexedStatusOnlyAfterLockingCurrentVersion() {
        when(noteMapper.selectOne(any())).thenReturn(lockedNote());
        when(noteMapper.update(any(Note.class), any())).thenReturn(1);
        List<NoteChunk> chunks = List.of(chunk("alpha"));

        boolean committed = tx().commit(USER_ID, NOTE_ID, VERSION, chunks);

        assertThat(committed).isTrue();

        @SuppressWarnings({"rawtypes", "unchecked"})
        ArgumentCaptor<LambdaQueryWrapper<Note>> lockCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        ArgumentCaptor<Note> statusCaptor = ArgumentCaptor.forClass(Note.class);
        @SuppressWarnings({"rawtypes", "unchecked"})
        ArgumentCaptor<LambdaUpdateWrapper<Note>> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        InOrder order = inOrder(noteMapper, noteChunkStore);
        order.verify(noteMapper).selectOne(lockCaptor.capture());
        order.verify(noteChunkStore).replace(USER_ID, NOTE_ID, chunks);
        order.verify(noteMapper).update(statusCaptor.capture(), updateCaptor.capture());

        // 先按当前版本锁行：条件必须同时包含归属、软删除、版本号，并以 FOR UPDATE 串行化同一笔记的保存/提交
        assertThat(lockCaptor.getValue().getSqlSegment())
                .contains("note_id", "user_id", "is_deleted", "content_version", "FOR UPDATE");
        assertThat(lockCaptor.getValue().getParamNameValuePairs().values())
                .contains(USER_ID, NOTE_ID, VERSION, false);

        // 状态更新与锁行在同一事务内且同样带版本条件，只写 index_status，不触碰标题/正文
        assertThat(statusCaptor.getValue().getIndexStatus()).isEqualTo("INDEXED");
        assertThat(statusCaptor.getValue().getTitle()).isNull();
        assertThat(statusCaptor.getValue().getContentMd()).isNull();
        assertThat(updateCaptor.getValue().getSqlSegment())
                .contains("note_id", "user_id", "is_deleted", "content_version");
        assertThat(updateCaptor.getValue().getSqlSet()).contains("updated_at = updated_at");
        assertThat(updateCaptor.getValue().getParamNameValuePairs().values())
                .contains(USER_ID, NOTE_ID, VERSION);
    }

    @Test
    void staleVersionReturnsFalseWithoutTouchingChunksOrStatus() {
        // 新版本已写入（或笔记已删除）时，按旧版本 + FOR UPDATE 查不到行
        when(noteMapper.selectOne(any())).thenReturn(null);

        boolean committed = tx().commit(USER_ID, NOTE_ID, VERSION, List.of(chunk("old-content")));

        assertThat(committed).isFalse();
        verifyNoInteractions(noteChunkStore);
        verify(noteMapper, never()).update(any(Note.class), any());
    }

    @Test
    void statusUpdateMissThrowsSoChunkReplacementRollsBack() {
        when(noteMapper.selectOne(any())).thenReturn(lockedNote());
        when(noteMapper.update(any(Note.class), any())).thenReturn(0);
        List<NoteChunk> chunks = List.of(chunk("alpha"));

        assertThatThrownBy(() -> tx().commit(USER_ID, NOTE_ID, VERSION, chunks))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("version changed");

        // 状态没写成说明数据在锁外被异常改写，必须抛异常让整个事务（含刚做的分块替换）一起回滚
        verify(noteChunkStore).replace(USER_ID, NOTE_ID, chunks);
    }

    private NoteIndexTx tx() {
        return new NoteIndexTx(noteMapper, noteChunkStore);
    }

    private static Note lockedNote() {
        Note note = new Note();
        note.setNoteId(NOTE_ID);
        note.setUserId(USER_ID);
        note.setContentVersion(VERSION);
        note.setIndexStatus("PROCESSING");
        note.setIsDeleted(false);
        return note;
    }

    private static NoteChunk chunk(String content) {
        NoteChunk chunk = new NoteChunk();
        chunk.setUserId(USER_ID);
        chunk.setNoteId(NOTE_ID);
        chunk.setChunkIndex(0);
        chunk.setHeading("Topic");
        chunk.setContent(content);
        chunk.setEmbedding("[1,0,0]");
        chunk.setEmbeddingModel("test-model");
        chunk.setEmbeddingDim(3);
        return chunk;
    }
}
