/**
 * 文件作用：验证知识图谱服务 GraphService 组装节点与边的规则，以及查询条件中的用户隔离与软删除过滤。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 使用 @ExtendWith(MockitoExtension.class)，@Mock 掉 NoteMapper 与 NoteLinkMapper，再用 @InjectMocks 注入被测的 GraphService。
 * 2. 在 @BeforeAll 中通过 TableInfoHelper.initTableInfo 为 Note、NoteLink 预初始化 MyBatis-Plus 表元数据，使 LambdaQueryWrapper 能解析列名。
 * 3. 主用例同时打桩笔记与链接列表，断言 nodes/edges 的顺序与内容，并验证悬空边（指向不存在笔记）被过滤掉。
 * 4. 用 ArgumentCaptor 捕获两个 LambdaQueryWrapper，检查生成的 SQL 片段含 user_id 与 is_deleted、参数值包含当前用户 ID 和 false，确保用户隔离与软删除条件生效。
 * 5. 当用户没有未删除笔记时，断言返回空的 nodes/edges 且完全不查询链接表（verifyNoInteractions）。
 */
package com.campus.notes.graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.campus.notes.graph.dto.GraphEdgeResponse;
import com.campus.notes.graph.dto.GraphNodeResponse;
import com.campus.notes.graph.dto.GraphResponse;
import com.campus.notes.note.Note;
import com.campus.notes.note.NoteLink;
import com.campus.notes.note.NoteLinkMapper;
import com.campus.notes.note.NoteMapper;

@ExtendWith(MockitoExtension.class)
class GraphServiceTest {

    private static final long USER_ID = 9L;

    @Mock
    NoteMapper noteMapper;

    @Mock
    NoteLinkMapper noteLinkMapper;

    @InjectMocks
    GraphService graphService;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Note.class);
        TableInfoHelper.initTableInfo(assistant, NoteLink.class);
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void returnsActiveNodesAndOnlyEdgesBetweenActiveNotes() {
        when(noteMapper.selectList(any())).thenReturn(List.of(
                note(10L, "Alpha", 2L),
                note(11L, "Beta", null),
                note(12L, "Gamma", 3L)));
        when(noteLinkMapper.selectList(any())).thenReturn(List.of(
                link(10L, 11L),
                link(11L, 12L),
                link(10L, 99L),
                link(98L, 12L)));

        GraphResponse response = graphService.getGraph(USER_ID);

        assertThat(response.nodes()).containsExactly(
                new GraphNodeResponse(10L, "Alpha", 2L),
                new GraphNodeResponse(11L, "Beta", null),
                new GraphNodeResponse(12L, "Gamma", 3L));
        assertThat(response.edges()).containsExactly(
                new GraphEdgeResponse(10L, 11L),
                new GraphEdgeResponse(11L, 12L));

        ArgumentCaptor<LambdaQueryWrapper<Note>> noteQuery =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(noteMapper).selectList(noteQuery.capture());
        assertThat(noteQuery.getValue().getSqlSelect())
                .contains("note_id")
                .contains("title")
                .contains("folder_id")
                .doesNotContain("content_md");
        assertThat(noteQuery.getValue().getSqlSegment())
                .contains("user_id")
                .contains("is_deleted");
        assertThat(noteQuery.getValue().getParamNameValuePairs().values())
                .contains(USER_ID, false);

        ArgumentCaptor<LambdaQueryWrapper<NoteLink>> linkQuery =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(noteLinkMapper).selectList(linkQuery.capture());
        assertThat(linkQuery.getValue().getSqlSegment()).contains("user_id");
        assertThat(linkQuery.getValue().getParamNameValuePairs().values())
                .containsExactly(USER_ID);
    }

    @Test
    void returnsEmptyListsWhenUserHasNoActiveNotes() {
        when(noteMapper.selectList(any())).thenReturn(List.of());

        GraphResponse response = graphService.getGraph(USER_ID);

        assertThat(response.nodes()).isNotNull().isEmpty();
        assertThat(response.edges()).isNotNull().isEmpty();
        verifyNoInteractions(noteLinkMapper);
    }

    private static Note note(Long noteId, String title, Long folderId) {
        Note note = new Note();
        note.setNoteId(noteId);
        note.setUserId(USER_ID);
        note.setFolderId(folderId);
        note.setTitle(title);
        note.setIsDeleted(false);
        return note;
    }

    private static NoteLink link(Long sourceNoteId, Long targetNoteId) {
        NoteLink link = new NoteLink();
        link.setUserId(USER_ID);
        link.setSourceNoteId(sourceNoteId);
        link.setTargetNoteId(targetNoteId);
        return link;
    }
}
