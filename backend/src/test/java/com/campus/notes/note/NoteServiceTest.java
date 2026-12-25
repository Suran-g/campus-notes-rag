/**
 * 文件作用：用纯 Mockito 单元测试覆盖 NoteService 的创建、更新、删除、详情与列表逻辑，重点锁定用户隔离、乐观锁与参数边界。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 用 @ExtendWith(MockitoExtension.class) 与 @Mock 模拟 NoteMapper、NoteTagMapper、FolderMapper、TagMapper、NoteLinkService、NoteIndexService、ApplicationEventPublisher，再通过 @InjectMocks 注入 NoteService，不启动 Spring 容器。
 * 2. @BeforeAll 借助 MapperBuilderAssistant 与 TableInfoHelper.initTableInfo 手工注册 Note、NoteTag 的 TableInfo，否则 LambdaQueryWrapper/LambdaUpdateWrapper 无法把方法引用解析成列名。
 * 3. 围绕 Mapper 返回值断言：版本不一致抛 VERSION_CONFLICT，update 影响行数为 0 视为并发落败同样抛 VERSION_CONFLICT，文件夹或标签不属于当前用户时抛 RESOURCE_NOT_FOUND。
 * 4. 用 ArgumentCaptor 抓取 Wrapper，检查 SQL 片段是否包含 user_id、is_deleted、content_version 等条件，确认删除只把 isDeleted 置真做软删除、标签关系先删后插、创建与更新后发布 NoteIndexEvent、删除后调用 deleteChunks。
 * 5. 覆盖标题去空格后为空、标题超过 200 字、正文超长、标签数超过 20 个、keyword 超过 100 字以及 page<1、pageSize 越界等边界，验证这些非法请求在落库前即被拦截。
 */
package com.campus.notes.note;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.LongStream;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.folder.Folder;
import com.campus.notes.folder.FolderMapper;
import com.campus.notes.note.dto.CreateNoteRequest;
import com.campus.notes.note.dto.NoteDeleteResponse;
import com.campus.notes.note.dto.NoteDetailResponse;
import com.campus.notes.note.dto.NoteListResponse;
import com.campus.notes.note.dto.NoteSaveResponse;
import com.campus.notes.note.dto.NoteSummaryResponse;
import com.campus.notes.note.dto.NoteTagResponse;
import com.campus.notes.note.dto.UpdateNoteRequest;
import com.campus.notes.rag.NoteIndexEvent;
import com.campus.notes.rag.NoteIndexService;
import com.campus.notes.tag.Tag;
import com.campus.notes.tag.TagMapper;

@ExtendWith(MockitoExtension.class)
class NoteServiceTest {

    private static final long USER_ID = 9L;
    private static final LocalDateTime UPDATED_AT = LocalDateTime.of(2026, 11, 26, 10, 0);

    @Mock
    NoteMapper noteMapper;

    @Mock
    NoteTagMapper noteTagMapper;

    @Mock
    FolderMapper folderMapper;

    @Mock
    TagMapper tagMapper;

    @Mock
    NoteLinkService noteLinkService;

    @Mock
    NoteIndexService noteIndexService;

    @Mock
    ApplicationEventPublisher eventPublisher;

    @InjectMocks
    NoteService noteService;

    @BeforeAll
    static void initTableInfo() {
        // Lambda wrappers resolve Note::getUserId and friends to columns through TableInfo;
        // a plain Mockito test has no MyBatis-Plus bootstrap to register it.
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Note.class);
        TableInfoHelper.initTableInfo(assistant, NoteTag.class);
    }

    // ---------------------------------------------------------------- create

    @Test
    void createNote() {
        when(folderMapper.selectById(5L)).thenReturn(folder(5L, USER_ID));
        when(tagMapper.selectById(1L)).thenReturn(tag(1L, USER_ID, "java"));
        when(tagMapper.selectById(2L)).thenReturn(tag(2L, USER_ID, "rust"));
        when(noteMapper.insert(any(Note.class))).thenAnswer(invocation -> {
            Note note = invocation.getArgument(0);
            note.setNoteId(7L);
            return 1;
        });
        when(noteTagMapper.insert(any(NoteTag.class))).thenReturn(1);

        NoteSaveResponse response = noteService.create(USER_ID,
                new CreateNoteRequest("  My note  ", null, 5L, List.of(1L, 2L, 1L)));

        assertThat(response.noteId()).isEqualTo(7L);
        assertThat(response.version()).isEqualTo(1);
        assertThat(response.indexStatus()).isEqualTo("PENDING");
        assertThat(response.linkWarnings()).isEmpty();

        ArgumentCaptor<Note> noteCaptor = ArgumentCaptor.forClass(Note.class);
        verify(noteMapper).insert(noteCaptor.capture());
        Note saved = noteCaptor.getValue();
        assertThat(saved.getUserId()).isEqualTo(USER_ID);
        assertThat(saved.getFolderId()).isEqualTo(5L);
        assertThat(saved.getTitle()).isEqualTo("My note");
        assertThat(saved.getContentMd()).isEmpty();
        assertThat(saved.getContentVersion()).isEqualTo(1);
        assertThat(saved.getIndexStatus()).isEqualTo("PENDING");
        assertThat(saved.getIsDeleted()).isFalse();

        ArgumentCaptor<NoteTag> tagCaptor = ArgumentCaptor.forClass(NoteTag.class);
        verify(noteTagMapper, times(2)).insert(tagCaptor.capture());
        assertThat(tagCaptor.getAllValues()).extracting(NoteTag::getNoteId).containsOnly(7L);
        assertThat(tagCaptor.getAllValues()).extracting(NoteTag::getTagId)
                .containsExactly(1L, 2L);
        verify(eventPublisher).publishEvent(new NoteIndexEvent(USER_ID, 7L, 1));
    }

    @Test
    void createRejectsForeignFolder() {
        when(folderMapper.selectById(5L)).thenReturn(folder(5L, 99L));

        assertThatThrownBy(() -> noteService.create(USER_ID,
                new CreateNoteRequest("note", null, 5L, null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        verify(noteMapper, never()).insert(any(Note.class));
        verifyNoInteractions(tagMapper);
    }

    @Test
    void createRejectsMissingFolder() {
        when(folderMapper.selectById(5L)).thenReturn(null);

        assertThatThrownBy(() -> noteService.create(USER_ID,
                new CreateNoteRequest("note", null, 5L, null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        verify(noteMapper, never()).insert(any(Note.class));
    }

    @Test
    void createRejectsForeignTag() {
        when(tagMapper.selectById(3L)).thenReturn(tag(3L, 99L, "theirs"));

        assertThatThrownBy(() -> noteService.create(USER_ID,
                new CreateNoteRequest("note", null, null, List.of(3L))))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        verify(noteMapper, never()).insert(any(Note.class));
        verify(noteTagMapper, never()).insert(any(NoteTag.class));
    }

    @Test
    void createRejectsMissingTag() {
        when(tagMapper.selectById(3L)).thenReturn(null);

        assertThatThrownBy(() -> noteService.create(USER_ID,
                new CreateNoteRequest("note", null, null, List.of(3L))))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        verify(noteMapper, never()).insert(any(Note.class));
    }

    @Test
    void createRejectsMoreThanTwentyTags() {
        List<Long> tagIds = LongStream.rangeClosed(1, 21).boxed().toList();

        assertThatThrownBy(() -> noteService.create(USER_ID,
                new CreateNoteRequest("note", null, null, tagIds)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(noteMapper, noteTagMapper, folderMapper, tagMapper);
    }

    @Test
    void createRejectsBlankTitle() {
        assertThatThrownBy(() -> noteService.create(USER_ID,
                new CreateNoteRequest("   ", null, null, null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(noteMapper, noteTagMapper, folderMapper, tagMapper);
    }

    @Test
    void createRejectsTitleLongerThanTwoHundredChars() {
        assertThatThrownBy(() -> noteService.create(USER_ID,
                new CreateNoteRequest("a".repeat(201), null, null, null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(noteMapper, noteTagMapper, folderMapper, tagMapper);
    }

    @Test
    void createRejectsContentLongerThanLimit() {
        assertThatThrownBy(() -> noteService.create(USER_ID,
                new CreateNoteRequest("note", "a".repeat(100001), null, null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(noteMapper, noteTagMapper, folderMapper, tagMapper);
    }

    // ---------------------------------------------------------------- update

    @Test
    void updateNote() {
        when(noteMapper.selectOne(any())).thenReturn(note(7L, 1));
        when(folderMapper.selectById(6L)).thenReturn(folder(6L, USER_ID));
        when(tagMapper.selectById(3L)).thenReturn(tag(3L, USER_ID, "java"));
        when(tagMapper.selectById(4L)).thenReturn(tag(4L, USER_ID, "rust"));
        when(noteMapper.update(any(Note.class), any())).thenReturn(1);

        NoteSaveResponse response = noteService.update(USER_ID, 7L,
                new UpdateNoteRequest(" New title ", "new body", 6L, List.of(3L, 4L), 1));

        assertThat(response.noteId()).isEqualTo(7L);
        assertThat(response.version()).isEqualTo(2);
        assertThat(response.indexStatus()).isEqualTo("PENDING");
        assertThat(response.linkWarnings()).isEmpty();

        ArgumentCaptor<Note> entityCaptor = ArgumentCaptor.forClass(Note.class);
        @SuppressWarnings({"rawtypes", "unchecked"})
        ArgumentCaptor<LambdaUpdateWrapper<Note>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(noteMapper).update(entityCaptor.capture(), wrapperCaptor.capture());

        assertThat(entityCaptor.getValue().getTitle()).isEqualTo("New title");
        assertThat(entityCaptor.getValue().getContentMd()).isEqualTo("new body");

        LambdaUpdateWrapper<Note> wrapper = wrapperCaptor.getValue();
        assertThat(wrapper.getSqlSegment())
                .contains("note_id")
                .contains("user_id")
                .contains("is_deleted")
                .contains("content_version");
        assertThat(wrapper.getSqlSet())
                .contains("folder_id")
                .contains("content_version");
        assertThat(wrapper.getParamNameValuePairs().values())
                .contains(7L, USER_ID, false, 1, 2, 6L);

        verify(noteTagMapper).delete(any());
        ArgumentCaptor<NoteTag> tagCaptor = ArgumentCaptor.forClass(NoteTag.class);
        verify(noteTagMapper, times(2)).insert(tagCaptor.capture());
        assertThat(tagCaptor.getAllValues()).extracting(NoteTag::getTagId)
                .containsExactly(3L, 4L);
        assertThat(tagCaptor.getAllValues()).extracting(NoteTag::getNoteId).containsOnly(7L);
        verify(eventPublisher).publishEvent(new NoteIndexEvent(USER_ID, 7L, 2));
    }

    @Test
    void updateRejectsStaleVersion() {
        when(noteMapper.selectOne(any())).thenReturn(note(7L, 2));

        assertThatThrownBy(() -> noteService.update(USER_ID, 7L,
                new UpdateNoteRequest("title", null, null, null, 1)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VERSION_CONFLICT));

        verify(noteMapper, never()).update(any(Note.class), any());
        verifyNoInteractions(noteTagMapper);
    }

    @Test
    void updateRejectsMissingNote() {
        when(noteMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> noteService.update(USER_ID, 7L,
                new UpdateNoteRequest("title", null, null, null, 1)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        verify(noteMapper, never()).update(any(Note.class), any());
    }

    @Test
    void updateRejectsForeignFolder() {
        when(noteMapper.selectOne(any())).thenReturn(note(7L, 1));
        when(folderMapper.selectById(6L)).thenReturn(folder(6L, 99L));

        assertThatThrownBy(() -> noteService.update(USER_ID, 7L,
                new UpdateNoteRequest("title", null, 6L, null, 1)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        verify(noteMapper, never()).update(any(Note.class), any());
    }

    @Test
    void updateRejectsForeignTag() {
        when(noteMapper.selectOne(any())).thenReturn(note(7L, 1));
        when(tagMapper.selectById(3L)).thenReturn(tag(3L, 99L, "theirs"));

        assertThatThrownBy(() -> noteService.update(USER_ID, 7L,
                new UpdateNoteRequest("title", null, null, List.of(3L), 1)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        verify(noteMapper, never()).update(any(Note.class), any());
        verify(noteTagMapper, never()).delete(any());
    }

    @Test
    void updateLosingOptimisticLockIsVersionConflict() {
        when(noteMapper.selectOne(any())).thenReturn(note(7L, 1));
        when(noteMapper.update(any(Note.class), any())).thenReturn(0);

        assertThatThrownBy(() -> noteService.update(USER_ID, 7L,
                new UpdateNoteRequest("title", null, null, null, 1)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VERSION_CONFLICT));

        verify(noteTagMapper, never()).delete(any());
        verify(noteTagMapper, never()).insert(any(NoteTag.class));
    }

    // ---------------------------------------------------------------- delete

    @Test
    void deleteSoftDeletesNote() {
        when(noteMapper.selectOne(any())).thenReturn(note(7L, 3));
        when(noteMapper.update(any(Note.class), any())).thenReturn(1);

        NoteDeleteResponse response = noteService.delete(USER_ID, 7L, 3);

        assertThat(response.deleted()).isTrue();

        ArgumentCaptor<Note> entityCaptor = ArgumentCaptor.forClass(Note.class);
        @SuppressWarnings({"rawtypes", "unchecked"})
        ArgumentCaptor<LambdaUpdateWrapper<Note>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(noteMapper).update(entityCaptor.capture(), wrapperCaptor.capture());

        assertThat(entityCaptor.getValue().getIsDeleted()).isTrue();
        LambdaUpdateWrapper<Note> wrapper = wrapperCaptor.getValue();
        assertThat(wrapper.getSqlSegment())
                .contains("note_id")
                .contains("user_id")
                .contains("is_deleted")
                .contains("content_version");
        assertThat(wrapper.getParamNameValuePairs().values())
                .contains(7L, USER_ID, false, 3, 4);

        verify(noteTagMapper).delete(any());
        verify(noteIndexService).deleteChunks(USER_ID, 7L);
    }

    @Test
    void deleteRejectsStaleVersion() {
        when(noteMapper.selectOne(any())).thenReturn(note(7L, 3));

        assertThatThrownBy(() -> noteService.delete(USER_ID, 7L, 2))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VERSION_CONFLICT));

        verify(noteMapper, never()).update(any(Note.class), any());
        verifyNoInteractions(noteTagMapper);
    }

    @Test
    void deleteRejectsMissingNote() {
        when(noteMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> noteService.delete(USER_ID, 7L, 3))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        verify(noteMapper, never()).update(any(Note.class), any());
        verifyNoInteractions(noteTagMapper);
    }

    @Test
    void deleteLosingOptimisticLockIsVersionConflict() {
        when(noteMapper.selectOne(any())).thenReturn(note(7L, 3));
        when(noteMapper.update(any(Note.class), any())).thenReturn(0);

        assertThatThrownBy(() -> noteService.delete(USER_ID, 7L, 3))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VERSION_CONFLICT));

        verify(noteTagMapper, never()).delete(any());
    }

    // ---------------------------------------------------------------- get

    @Test
    void getReturnsDetailWithTags() {
        Note stored = note(7L, 2);
        stored.setFolderId(5L);
        stored.setTitle("Title");
        stored.setContentMd("Body");
        when(noteMapper.selectOne(any())).thenReturn(stored);
        when(noteTagMapper.selectList(any())).thenReturn(List.of(
                noteTag(7L, 3L),
                noteTag(7L, 4L)));
        when(tagMapper.selectByIds(any())).thenReturn(List.of(
                tag(4L, USER_ID, "rust"),
                tag(3L, USER_ID, "java")));

        NoteDetailResponse response = noteService.get(USER_ID, 7L);

        assertThat(response.noteId()).isEqualTo(7L);
        assertThat(response.title()).isEqualTo("Title");
        assertThat(response.contentMd()).isEqualTo("Body");
        assertThat(response.folderId()).isEqualTo(5L);
        assertThat(response.version()).isEqualTo(2);
        assertThat(response.indexStatus()).isEqualTo("PENDING");
        assertThat(response.tags()).containsExactly(
                new NoteTagResponse(3L, "java"),
                new NoteTagResponse(4L, "rust"));
    }

    @Test
    void getReturnsEmptyTagsWhenNoteHasNone() {
        when(noteMapper.selectOne(any())).thenReturn(note(7L, 1));
        when(noteTagMapper.selectList(any())).thenReturn(List.of());

        NoteDetailResponse response = noteService.get(USER_ID, 7L);

        assertThat(response.tags()).isEmpty();
        verifyNoInteractions(tagMapper);
    }

    @Test
    void getRejectsForeignOrDeletedNote() {
        when(noteMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> noteService.get(USER_ID, 7L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        @SuppressWarnings({"rawtypes", "unchecked"})
        ArgumentCaptor<LambdaQueryWrapper<Note>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(noteMapper).selectOne(wrapperCaptor.capture());
        LambdaQueryWrapper<Note> wrapper = wrapperCaptor.getValue();
        assertThat(wrapper.getSqlSegment())
                .contains("note_id")
                .contains("user_id")
                .contains("is_deleted");
        assertThat(wrapper.getParamNameValuePairs().values()).contains(7L, USER_ID, false);

        verifyNoInteractions(noteTagMapper, tagMapper);
    }

    // ---------------------------------------------------------------- list

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void listAppliesPageKeywordAndFolderFilter() {
        when(folderMapper.selectById(5L)).thenReturn(folder(5L, USER_ID));
        Page<Note> page = new Page<>(2, 2);
        page.setTotal(5);
        page.setRecords(List.of(note(7L, 2), note(8L, 1)));
        page.getRecords().forEach(n -> {
            n.setFolderId(5L);
            n.setUpdatedAt(UPDATED_AT);
        });
        when(noteMapper.selectPage(any(Page.class), any())).thenReturn(page);

        NoteListResponse response = noteService.list(USER_ID, "  alpha  ", 5L, null, 2, 2);

        assertThat(response.page()).isEqualTo(2);
        assertThat(response.total()).isEqualTo(5);
        assertThat(response.items()).hasSize(2);
        assertThat(response.items().get(0))
                .isEqualTo(new NoteSummaryResponse(7L, "note-7", 5L, UPDATED_AT, 2));
        assertThat(response.items().get(0).folderId()).isEqualTo(5L);
        assertThat(response.items().get(1).noteId()).isEqualTo(8L);

        ArgumentCaptor<LambdaQueryWrapper<Note>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(noteMapper).selectPage(any(Page.class), wrapperCaptor.capture());
        LambdaQueryWrapper<Note> wrapper = wrapperCaptor.getValue();
        assertThat(wrapper.getSqlSegment())
                .contains("user_id")
                .contains("is_deleted")
                .contains("folder_id")
                .contains("LIKE")
                .contains("ORDER BY updated_at DESC");
        assertThat(wrapper.getParamNameValuePairs().values())
                .contains(USER_ID, 5L, "%alpha%");
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void listOrdersByUpdatedAtThenNoteIdDescToBreakTies() {
        Page<Note> page = new Page<>(1, 20);
        page.setTotal(0);
        page.setRecords(List.of());
        when(noteMapper.selectPage(any(Page.class), any())).thenReturn(page);

        noteService.list(USER_ID, null, null, null, 1, 20);

        ArgumentCaptor<LambdaQueryWrapper<Note>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(noteMapper).selectPage(any(Page.class), wrapperCaptor.capture());
        String sql = wrapperCaptor.getValue().getSqlSegment();
        assertThat(sql)
                .contains("updated_at DESC")
                .contains("note_id DESC");
        assertThat(sql.indexOf("updated_at DESC"))
                .as("updated_at must be the primary sort key")
                .isLessThan(sql.indexOf("note_id DESC"));
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void listWithoutFiltersReturnsAllOwnNotes() {
        Page<Note> page = new Page<>(1, 20);
        page.setTotal(1);
        page.setRecords(List.of(note(7L, 1)));
        when(noteMapper.selectPage(any(Page.class), any())).thenReturn(page);

        NoteListResponse response = noteService.list(USER_ID, null, null, null, 1, 20);

        assertThat(response.page()).isEqualTo(1);
        assertThat(response.total()).isEqualTo(1);
        assertThat(response.items()).hasSize(1);

        ArgumentCaptor<LambdaQueryWrapper<Note>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(noteMapper).selectPage(any(Page.class), wrapperCaptor.capture());
        LambdaQueryWrapper<Note> wrapper = wrapperCaptor.getValue();
        assertThat(wrapper.getSqlSegment())
                .doesNotContain("folder_id")
                .doesNotContain("LIKE");
        verifyNoInteractions(folderMapper, tagMapper);
    }

    @Test
    void listRejectsInvalidPaging() {
        assertThatThrownBy(() -> noteService.list(USER_ID, null, null, null, 0, 20))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        assertThatThrownBy(() -> noteService.list(USER_ID, null, null, null, 1, 0))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        assertThatThrownBy(() -> noteService.list(USER_ID, null, null, null, 1, 101))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        assertThatThrownBy(() -> noteService.list(USER_ID, null, null, null, 1001, 20))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(noteMapper, noteTagMapper, folderMapper, tagMapper);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void listEscapesLikeWildcardsInKeyword() {
        Page<Note> page = new Page<>(1, 20);
        page.setTotal(0);
        page.setRecords(List.of());
        when(noteMapper.selectPage(any(Page.class), any())).thenReturn(page);

        noteService.list(USER_ID, "a%b_c\\d", null, null, 1, 20);

        ArgumentCaptor<LambdaQueryWrapper<Note>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(noteMapper).selectPage(any(Page.class), wrapperCaptor.capture());
        assertThat(wrapperCaptor.getValue().getSqlSegment()).contains("LIKE");
        assertThat(wrapperCaptor.getValue().getParamNameValuePairs().values())
                .contains("%a\\%b\\_c\\\\d%");
    }

    @Test
    void createRejectsWhenNoteLimitReached() {
        when(noteMapper.selectCount(any())).thenReturn(1000L);

        assertThatThrownBy(() ->
                noteService.create(USER_ID, new CreateNoteRequest("标题", "内容", null, null)))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(e.getMessage()).contains("笔记数量已达上限");
                });
        verify(noteMapper, never()).insert(any(Note.class));
    }

    @Test
    void listRejectsKeywordLongerThanHundredChars() {
        assertThatThrownBy(() -> noteService.list(USER_ID, "k".repeat(101), null, null, 1, 20))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(noteMapper, noteTagMapper, folderMapper, tagMapper);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void listRejectsForeignFolder() {
        when(folderMapper.selectById(5L)).thenReturn(folder(5L, 99L));

        assertThatThrownBy(() -> noteService.list(USER_ID, null, 5L, null, 1, 20))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        verify(noteMapper, never()).selectPage(any(Page.class), any());
    }

    @Test
    void listRejectsForeignTag() {
        when(tagMapper.selectById(5L)).thenReturn(tag(5L, 99L, "theirs"));

        assertThatThrownBy(() -> noteService.list(USER_ID, null, null, 5L, 1, 20))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        verify(noteMapper, never()).selectPage(any(Page.class), any());
        verify(noteTagMapper, never()).selectList(any());
    }

    @Test
    void listRejectsMissingTag() {
        when(tagMapper.selectById(5L)).thenReturn(null);

        assertThatThrownBy(() -> noteService.list(USER_ID, null, null, 5L, 1, 20))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        verify(noteMapper, never()).selectPage(any(Page.class), any());
        verify(noteTagMapper, never()).selectList(any());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void listFiltersByOwnedTag() {
        when(tagMapper.selectById(5L)).thenReturn(tag(5L, USER_ID, "java"));
        when(noteTagMapper.selectList(any())).thenReturn(List.of(
                noteTag(7L, 5L),
                noteTag(8L, 5L)));
        Page<Note> page = new Page<>(1, 20);
        page.setTotal(2);
        page.setRecords(List.of(note(7L, 2), note(8L, 1)));
        when(noteMapper.selectPage(any(Page.class), any())).thenReturn(page);

        NoteListResponse response = noteService.list(USER_ID, null, null, 5L, 1, 20);

        assertThat(response.page()).isEqualTo(1);
        assertThat(response.total()).isEqualTo(2);
        assertThat(response.items()).extracting(NoteSummaryResponse::noteId)
                .containsExactly(7L, 8L);

        ArgumentCaptor<LambdaQueryWrapper<NoteTag>> noteTagCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(noteTagMapper).selectList(noteTagCaptor.capture());
        assertThat(noteTagCaptor.getValue().getSqlSegment()).contains("tag_id");
        assertThat(noteTagCaptor.getValue().getParamNameValuePairs().values())
                .containsExactly(5L);

        ArgumentCaptor<LambdaQueryWrapper<Note>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(noteMapper).selectPage(any(Page.class), wrapperCaptor.capture());
        LambdaQueryWrapper<Note> wrapper = wrapperCaptor.getValue();
        assertThat(wrapper.getSqlSegment())
                .contains("user_id")
                .contains("is_deleted")
                .contains("note_id IN");
        assertThat(wrapper.getParamNameValuePairs().values())
                .contains(USER_ID, 7L, 8L);
    }

    @Test
    void listReturnsEmptyWhenTagHasNoNotes() {
        when(tagMapper.selectById(5L)).thenReturn(tag(5L, USER_ID, "java"));
        when(noteTagMapper.selectList(any())).thenReturn(List.of());

        NoteListResponse response = noteService.list(USER_ID, null, null, 5L, 2, 20);

        assertThat(response.items()).isEmpty();
        assertThat(response.total()).isZero();
        assertThat(response.page()).isEqualTo(2);
        verify(noteMapper, never()).selectPage(any(Page.class), any());
    }

    // ---------------------------------------------------------------- fixtures

    private static Note note(Long noteId, int version) {
        Note note = new Note();
        note.setNoteId(noteId);
        note.setUserId(USER_ID);
        note.setTitle("note-" + noteId);
        note.setContentMd("body");
        note.setContentVersion(version);
        note.setIndexStatus("PENDING");
        note.setIsDeleted(false);
        note.setUpdatedAt(UPDATED_AT);
        return note;
    }

    private static NoteTag noteTag(Long noteId, Long tagId) {
        NoteTag noteTag = new NoteTag();
        noteTag.setNoteId(noteId);
        noteTag.setTagId(tagId);
        return noteTag;
    }

    private static Folder folder(Long folderId, Long userId) {
        Folder folder = new Folder();
        folder.setFolderId(folderId);
        folder.setUserId(userId);
        folder.setName("folder-" + folderId);
        return folder;
    }

    private static Tag tag(Long tagId, Long userId, String name) {
        Tag tag = new Tag();
        tag.setTagId(tagId);
        tag.setUserId(userId);
        tag.setName(name);
        return tag;
    }
}
