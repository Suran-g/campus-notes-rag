/**
 * 文件作用：单元测试 NoteLinkService 的重建双链（rebuild）与正反向链接查询（getLinks），覆盖重名、路径消歧、自链和缺失目标等场景。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 用 @ExtendWith(MockitoExtension.class) 声明 NoteLinkMapper/NoteMapper/FolderMapper 三个 @Mock，在 @BeforeEach 中手工 new NoteLinkService 并传入真实 WikiLinkParser；@BeforeAll 用 TableInfoHelper 注册 Note、Folder、NoteLink 的 TableInfo。
 * 2. rebuildsUniqueLinksAndReportsMissingTargets：mock 文件夹与笔记查询，断言能按标题定位目标并 insert 一条带 userId/sourceNoteId/targetNoteId 的 NoteLink，缺失目标返回“未找到笔记：X”告警。
 * 3. duplicateTitlePrefersTheSourceFolder 与 folderPathDisambiguatesDuplicateTitles：验证同名笔记优先命中源笔记所在文件夹，其次按 [[文件夹/标题]] 路径消歧。
 * 4. ambiguousDuplicateTitleIsNotLinkedAndWarns：同名且无法消歧时不写库，只返回提示改用 [[文件夹/重名]] 的告警；selfLinkIsSkippedWithoutWarning 验证指向自身时静默跳过且不产生链接。
 * 5. getLinksReturnsOutgoingAndBacklinks：用连续两次 selectList 返回值分别模拟出链与入链，断言 NoteLinks 中 outgoingLinks、backlinks 的 noteId 与标题都被正确填充。
 */
package com.campus.notes.note;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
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
import com.campus.notes.folder.Folder;
import com.campus.notes.folder.FolderMapper;

@ExtendWith(MockitoExtension.class)
class NoteLinkServiceTest {

    private static final long USER_ID = 9L;
    private static final LocalDateTime UPDATED_AT = LocalDateTime.of(2026, 11, 29, 10, 0);

    @Mock
    NoteLinkMapper noteLinkMapper;

    @Mock
    NoteMapper noteMapper;

    @Mock
    FolderMapper folderMapper;

    NoteLinkService service;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Note.class);
        TableInfoHelper.initTableInfo(assistant, Folder.class);
        TableInfoHelper.initTableInfo(assistant, NoteLink.class);
    }

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        service = new NoteLinkService(noteLinkMapper, noteMapper, folderMapper,
                new WikiLinkParser());
    }

    @Test
    void rebuildsUniqueLinksAndReportsMissingTargets() {
        when(folderMapper.selectList(any())).thenReturn(List.of(folder(1L, null, "课程")));
        when(noteMapper.selectList(any())).thenReturn(List.of(note(20L, "目标", 1L)));

        List<String> warnings = service.rebuild(USER_ID, 10L, 1L, "[[目标]] [[缺失]]");

        assertThat(warnings).containsExactly("未找到笔记：缺失");
        ArgumentCaptor<NoteLink> captor = ArgumentCaptor.forClass(NoteLink.class);
        verify(noteLinkMapper).insert(captor.capture());
        assertThat(captor.getValue().getUserId()).isEqualTo(USER_ID);
        assertThat(captor.getValue().getSourceNoteId()).isEqualTo(10L);
        assertThat(captor.getValue().getTargetNoteId()).isEqualTo(20L);
    }

    @Test
    void duplicateTitlePrefersTheSourceFolder() {
        when(folderMapper.selectList(any())).thenReturn(List.of(
                folder(1L, null, "课程"),
                folder(2L, null, "其他")));
        when(noteMapper.selectList(any())).thenReturn(List.of(
                note(20L, "重名", 2L),
                note(21L, "重名", 1L)));

        List<String> warnings = service.rebuild(USER_ID, 10L, 1L, "[[重名]]");

        assertThat(warnings).isEmpty();
        ArgumentCaptor<NoteLink> captor = ArgumentCaptor.forClass(NoteLink.class);
        verify(noteLinkMapper).insert(captor.capture());
        assertThat(captor.getValue().getTargetNoteId()).isEqualTo(21L);
    }

    @Test
    void ambiguousDuplicateTitleIsNotLinkedAndWarns() {
        when(folderMapper.selectList(any())).thenReturn(List.of(
                folder(1L, null, "课程"),
                folder(2L, null, "甲"),
                folder(3L, null, "乙")));
        when(noteMapper.selectList(any())).thenReturn(List.of(
                note(20L, "重名", 2L),
                note(21L, "重名", 3L)));

        List<String> warnings = service.rebuild(USER_ID, 10L, 1L, "[[重名]]");

        assertThat(warnings).containsExactly("标题「重名」对应多篇笔记，请使用 [[文件夹/重名]]");
        verify(noteLinkMapper, never()).insert(any(NoteLink.class));
    }

    @Test
    void folderPathDisambiguatesDuplicateTitles() {
        when(folderMapper.selectList(any())).thenReturn(List.of(
                folder(2L, null, "甲"),
                folder(3L, null, "乙")));
        when(noteMapper.selectList(any())).thenReturn(List.of(
                note(20L, "重名", 2L),
                note(21L, "重名", 3L)));

        List<String> warnings = service.rebuild(USER_ID, 10L, 1L, "[[乙/重名]]");

        assertThat(warnings).isEmpty();
        ArgumentCaptor<NoteLink> captor = ArgumentCaptor.forClass(NoteLink.class);
        verify(noteLinkMapper).insert(captor.capture());
        assertThat(captor.getValue().getTargetNoteId()).isEqualTo(21L);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void resolvesTargetsInBatchedInQueries() {
        when(folderMapper.selectList(any())).thenReturn(List.of());
        when(noteMapper.selectList(any())).thenReturn(List.of(
                note(20L, "甲", null),
                note(21L, "乙", null)));

        List<String> warnings = service.rebuild(USER_ID, 10L, null, "[[甲]] [[乙]]");

        assertThat(warnings).isEmpty();
        ArgumentCaptor<LambdaQueryWrapper<Note>> captor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(noteMapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("IN");
        assertThat(captor.getValue().getParamNameValuePairs().values())
                .contains(USER_ID, "甲", "乙");
        verify(noteLinkMapper, times(2)).insert(any(NoteLink.class));
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void rebuildWarnsWhenLinkTargetsExceedLimit() {
        when(folderMapper.selectList(any())).thenReturn(List.of());
        StringBuilder content = new StringBuilder();
        for (int i = 0; i < 501; i++) {
            content.append("[[标题").append(i).append("]]");
        }
        when(noteMapper.selectList(any())).thenReturn(List.of());

        List<String> warnings = service.rebuild(USER_ID, 10L, null, content.toString());

        assertThat(warnings).hasSize(20);
        assertThat(warnings.get(0)).isEqualTo("链接数超过上限，仅解析前 500 个");
        assertThat(warnings.get(1)).isEqualTo("未找到笔记：标题0");
        ArgumentCaptor<LambdaQueryWrapper<Note>> captor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(noteMapper).selectList(captor.capture());
        // MyBatis-Plus binds wrapper params lazily; reading the SQL segment first
        // materializes paramNameValuePairs before we count them.
        assertThat(captor.getValue().getSqlSegment()).contains("IN");
        assertThat(captor.getValue().getParamNameValuePairs()).hasSize(502);
    }

    @Test
    void rebuildCapsWarningsAtTwenty() {
        when(folderMapper.selectList(any())).thenReturn(List.of());
        when(noteMapper.selectList(any())).thenReturn(List.of());
        StringBuilder content = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            content.append("[[缺失").append(i).append("]]");
        }

        List<String> warnings = service.rebuild(USER_ID, 10L, null, content.toString());

        assertThat(warnings).hasSize(20);
        assertThat(warnings.get(0)).isEqualTo("未找到笔记：缺失0");
    }

    @Test
    void selfLinkIsSkippedWithoutWarning() {
        when(folderMapper.selectList(any())).thenReturn(List.of());
        when(noteMapper.selectList(any()))
                .thenReturn(List.of(note(10L, "自己", null)));

        List<String> warnings = service.rebuild(USER_ID, 10L, null, "[[自己]]");

        assertThat(warnings).isEmpty();
        verify(noteLinkMapper, never()).insert(any(NoteLink.class));
    }

    @Test
    void getLinksReturnsOutgoingAndBacklinks() {
        NoteLink outgoing = link(10L, 20L);
        NoteLink incoming = link(21L, 10L);
        when(noteLinkMapper.selectList(any())).thenReturn(List.of(outgoing)).thenReturn(List.of(incoming));
        when(noteMapper.selectList(any())).thenReturn(List.of(
                note(20L, "目标", 1L),
                note(21L, "来源", 2L)));

        NoteLinkService.NoteLinks links = service.getLinks(USER_ID, 10L);

        assertThat(links.outgoingLinks()).extracting("noteId").containsExactly(20L);
        assertThat(links.outgoingLinks()).extracting("title").containsExactly("目标");
        assertThat(links.backlinks()).extracting("noteId").containsExactly(21L);
        assertThat(links.backlinks()).extracting("title").containsExactly("来源");
    }

    private static Folder folder(Long id, Long parentId, String name) {
        Folder folder = new Folder();
        folder.setFolderId(id);
        folder.setUserId(USER_ID);
        folder.setParentId(parentId);
        folder.setName(name);
        return folder;
    }

    private static Note note(Long id, String title, Long folderId) {
        Note note = new Note();
        note.setNoteId(id);
        note.setUserId(USER_ID);
        note.setFolderId(folderId);
        note.setTitle(title);
        note.setUpdatedAt(UPDATED_AT);
        note.setIsDeleted(false);
        return note;
    }

    private static NoteLink link(Long sourceId, Long targetId) {
        NoteLink link = new NoteLink();
        link.setUserId(USER_ID);
        link.setSourceNoteId(sourceId);
        link.setTargetNoteId(targetId);
        return link;
    }
}
