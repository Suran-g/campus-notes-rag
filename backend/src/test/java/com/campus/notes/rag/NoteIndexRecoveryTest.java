/**
 * 文件作用：验证 NoteIndexRecovery 的启动补扫：只挑出 PENDING/PROCESSING 的未删除笔记，并通过 NoteIndexListener 的同一路径重新入队。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. @Mock NoteMapper 与 NoteIndexListener；NoteIndexRecovery 手工 new，直接调用 recoverInterruptedIndexing。
 * 2. startupSweepEnqueuesPendingAndProcessingNotes 让 selectList 返回三篇遗留笔记，断言每篇都以 userId/noteId/contentVersion 生成 NoteIndexEvent 交给 enqueue，
 *    并抓取查询条件断言 SQL 含 index_status、is_deleted，参数里同时有 PENDING 与 PROCESSING。
 * 3. startupSweepStopsWhenQueueIsSaturated 让第二篇入队被拒，断言第三篇不再提交。
 * 4. startupSweepDoesNothingWithoutLeftoverNotes 用 verifyNoInteractions 证明没有遗留笔记时不会触达监听器。
 */
package com.campus.notes.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.campus.notes.note.Note;
import com.campus.notes.note.NoteMapper;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class NoteIndexRecoveryTest {

    @Mock
    NoteMapper noteMapper;

    @Mock
    NoteIndexListener noteIndexListener;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Note.class);
    }

    @Test
    void startupSweepEnqueuesPendingAndProcessingNotes() {
        when(noteMapper.selectList(any())).thenReturn(List.of(
                note(1L, 5L, "PENDING"), note(2L, 9L, "PROCESSING"), note(3L, 9L, "PENDING")));
        when(noteIndexListener.enqueue(any())).thenReturn(true);

        recovery().recoverInterruptedIndexing();

        verify(noteIndexListener).enqueue(new NoteIndexEvent(5L, 1L, 1));
        verify(noteIndexListener).enqueue(new NoteIndexEvent(9L, 2L, 2));
        verify(noteIndexListener).enqueue(new NoteIndexEvent(9L, 3L, 3));

        @SuppressWarnings({"rawtypes", "unchecked"})
        ArgumentCaptor<LambdaQueryWrapper<Note>> queryCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(noteMapper).selectList(queryCaptor.capture());
        assertThat(queryCaptor.getValue().getSqlSegment()).contains("index_status", "is_deleted");
        assertThat(queryCaptor.getValue().getParamNameValuePairs().values())
                .contains("PENDING", "PROCESSING");
    }

    @Test
    void startupSweepStopsWhenQueueIsSaturated() {
        when(noteMapper.selectList(any())).thenReturn(List.of(
                note(1L, 5L, "PENDING"), note(2L, 9L, "PROCESSING"), note(3L, 9L, "PENDING")));
        when(noteIndexListener.enqueue(any())).thenReturn(true, false);

        recovery().recoverInterruptedIndexing();

        verify(noteIndexListener).enqueue(new NoteIndexEvent(5L, 1L, 1));
        verify(noteIndexListener).enqueue(new NoteIndexEvent(9L, 2L, 2));
        org.mockito.Mockito.verify(noteIndexListener, org.mockito.Mockito.never())
                .enqueue(new NoteIndexEvent(9L, 3L, 3));
    }

    @Test
    void startupSweepDoesNothingWithoutLeftoverNotes() {
        when(noteMapper.selectList(any())).thenReturn(List.of());

        recovery().recoverInterruptedIndexing();

        verifyNoInteractions(noteIndexListener);
    }

    private NoteIndexRecovery recovery() {
        return new NoteIndexRecovery(noteMapper, noteIndexListener);
    }

    private static Note note(Long noteId, Long userId, String status) {
        Note note = new Note();
        note.setNoteId(noteId);
        note.setUserId(userId);
        note.setContentVersion(noteId.intValue());
        note.setIndexStatus(status);
        note.setIsDeleted(false);
        return note;
    }
}
