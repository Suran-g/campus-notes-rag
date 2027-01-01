/**
 * 文件作用：笔记核心业务服务，负责笔记的创建、更新、软删除、详情与分页查询，并联动标签、双向链接和 RAG 索引
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. create/update 先用 normalizeTitle、normalizeContent、normalizeTagIds 做长度与去重校验，再经 requireOwnedFolder/requireOwnedTags 校验文件夹与标签归属当前用户。
 * 2. 更新与删除采用乐观锁：LambdaUpdateWrapper 同时匹配 noteId、userId、isDeleted=false 与旧 contentVersion，影响行数为 0 时抛 VERSION_CONFLICT。
 * 3. 删除为软删除，仅置 isDeleted=true 并递增版本号，同时清理 note_tag 关联并调用 noteIndexService.deleteChunks 下线索引分片。
 * 4. 写入后重建 Wiki 双向链接（noteLinkService.rebuild）并发布 NoteIndexEvent，由索引服务异步处理，链接警告随响应返回。
 * 5. 查询一律附加 userId 与 isDeleted=false 条件实现用户隔离，list 对 page/pageSize 做边界校验并限制 pageSize 不超过 100、page 不超过 1000，keyword 中的 LIKE 通配符会先转义避免通配注入。
 * 6. create 前按 userId 统计未删除笔记数量，超过 MAX_NOTE_COUNT(1000) 抛 PARAM_INVALID，防止单用户无界增长。
 */
package com.campus.notes.note;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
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

@Service
public class NoteService {

    private static final int MAX_TITLE_LENGTH = 200;
    private static final int MAX_CONTENT_LENGTH = 100000;
    private static final int MAX_TAG_COUNT = 20;
    private static final int MAX_KEYWORD_LENGTH = 100;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_PAGE = 1000;
    private static final int MAX_NOTE_COUNT = 1000;
    private static final int FIRST_VERSION = 1;
    private static final String INDEX_STATUS_PENDING = "PENDING";

    private final NoteMapper noteMapper;
    private final NoteTagMapper noteTagMapper;
    private final FolderMapper folderMapper;
    private final TagMapper tagMapper;
    private final NoteLinkService noteLinkService;
    private final NoteIndexService noteIndexService;
    private final ApplicationEventPublisher eventPublisher;

    public NoteService(NoteMapper noteMapper, NoteTagMapper noteTagMapper,
                       FolderMapper folderMapper, TagMapper tagMapper,
                       NoteLinkService noteLinkService, NoteIndexService noteIndexService,
                       ApplicationEventPublisher eventPublisher) {
        this.noteMapper = noteMapper;
        this.noteTagMapper = noteTagMapper;
        this.folderMapper = folderMapper;
        this.tagMapper = tagMapper;
        this.noteLinkService = noteLinkService;
        this.noteIndexService = noteIndexService;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public NoteSaveResponse create(Long userId, CreateNoteRequest request) {
        String title = normalizeTitle(request.title());
        String contentMd = normalizeContent(request.contentMd());
        List<Long> tagIds = normalizeTagIds(request.tagIds());
        Long folderId = request.folderId();
        if (folderId != null) {
            requireOwnedFolder(userId, folderId);
        }
        requireOwnedTags(userId, tagIds);
        requireBelowNoteLimit(userId);

        Note note = new Note();
        note.setUserId(userId);
        note.setFolderId(folderId);
        note.setTitle(title);
        note.setContentMd(contentMd);
        note.setContentVersion(FIRST_VERSION);
        note.setIndexStatus(INDEX_STATUS_PENDING);
        note.setIsDeleted(false);
        noteMapper.insert(note);

        insertNoteTags(note.getNoteId(), tagIds);
        List<String> linkWarnings = noteLinkService.rebuild(
                userId, note.getNoteId(), folderId, contentMd);
        eventPublisher.publishEvent(new NoteIndexEvent(
                userId, note.getNoteId(), FIRST_VERSION));

        return new NoteSaveResponse(note.getNoteId(), FIRST_VERSION, INDEX_STATUS_PENDING,
                linkWarnings == null ? List.of() : linkWarnings);
    }

    @Transactional
    public NoteSaveResponse update(Long userId, Long noteId, UpdateNoteRequest request) {
        Note note = findActiveNote(userId, noteId);
        if (note == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        Integer version = request.version();
        if (version == null) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
        if (!Objects.equals(note.getContentVersion(), version)) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT);
        }

        String title = normalizeTitle(request.title());
        String contentMd = normalizeContent(request.contentMd());
        List<Long> tagIds = normalizeTagIds(request.tagIds());
        Long folderId = request.folderId();
        if (folderId != null) {
            requireOwnedFolder(userId, folderId);
        }
        requireOwnedTags(userId, tagIds);

        int nextVersion = version + 1;
        Note update = new Note();
        update.setTitle(title);
        update.setContentMd(contentMd);
        LambdaUpdateWrapper<Note> wrapper = Wrappers.<Note>lambdaUpdate()
                .eq(Note::getNoteId, noteId)
                .eq(Note::getUserId, userId)
                .eq(Note::getIsDeleted, false)
                .eq(Note::getContentVersion, version)
                .set(Note::getFolderId, folderId)
                .set(Note::getContentVersion, nextVersion)
                .set(Note::getIndexStatus, INDEX_STATUS_PENDING);
        int updated = noteMapper.update(update, wrapper);
        if (updated == 0) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT);
        }

        noteTagMapper.delete(Wrappers.<NoteTag>lambdaQuery()
                .eq(NoteTag::getNoteId, noteId));
        insertNoteTags(noteId, tagIds);
        List<String> linkWarnings = noteLinkService.rebuild(userId, noteId, folderId, contentMd);
        eventPublisher.publishEvent(new NoteIndexEvent(userId, noteId, nextVersion));

        return new NoteSaveResponse(noteId, nextVersion, INDEX_STATUS_PENDING,
                linkWarnings == null ? List.of() : linkWarnings);
    }

    @Transactional
    public NoteDeleteResponse delete(Long userId, Long noteId, int version) {
        Note note = findOwnedNote(userId, noteId);
        if (note == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        if (!Objects.equals(note.getContentVersion(), version)) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT);
        }

        Note update = new Note();
        update.setIsDeleted(true);
        LambdaUpdateWrapper<Note> wrapper = Wrappers.<Note>lambdaUpdate()
                .eq(Note::getNoteId, noteId)
                .eq(Note::getUserId, userId)
                .eq(Note::getIsDeleted, false)
                .eq(Note::getContentVersion, version)
                .set(Note::getContentVersion, version + 1);
        int updated = noteMapper.update(update, wrapper);
        if (updated == 0) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT);
        }

        noteTagMapper.delete(Wrappers.<NoteTag>lambdaQuery()
                .eq(NoteTag::getNoteId, noteId));
        noteIndexService.deleteChunks(userId, noteId);

        return new NoteDeleteResponse(true);
    }

    public NoteDetailResponse get(Long userId, Long noteId) {
        Note note = findActiveNote(userId, noteId);
        if (note == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }

        List<NoteTag> noteTags = noteTagMapper.selectList(
                Wrappers.<NoteTag>lambdaQuery().eq(NoteTag::getNoteId, noteId));
        NoteLinkService.NoteLinks links = noteLinkService.getLinks(userId, noteId);
        if (links == null) {
            links = NoteLinkService.NoteLinks.empty();
        }

        return new NoteDetailResponse(
                note.getNoteId(),
                note.getTitle(),
                note.getContentMd(),
                note.getFolderId(),
                note.getContentVersion(),
                note.getIndexStatus(),
                toTagResponses(noteTags),
                links.outgoingLinks(),
                links.backlinks());
    }

    public NoteListResponse list(Long userId, String keyword, Long folderId, Long tagId,
                                 int page, int pageSize) {
        if (page < 1 || page > MAX_PAGE || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
        if (folderId != null) {
            requireOwnedFolder(userId, folderId);
        }
        String normalizedKeyword = normalizeKeyword(keyword);
        List<Long> taggedNoteIds = null;
        if (tagId != null) {
            requireOwnedTag(userId, tagId);
            taggedNoteIds = noteTagMapper.selectList(
                    Wrappers.<NoteTag>lambdaQuery().eq(NoteTag::getTagId, tagId))
                    .stream()
                    .map(NoteTag::getNoteId)
                    .toList();
            if (taggedNoteIds.isEmpty()) {
                return new NoteListResponse(List.of(), 0L, page);
            }
        }

        LambdaQueryWrapper<Note> query = Wrappers.<Note>lambdaQuery()
                .eq(Note::getUserId, userId)
                .eq(Note::getIsDeleted, false);
        if (folderId != null) {
            query.eq(Note::getFolderId, folderId);
        }
        if (taggedNoteIds != null) {
            query.in(Note::getNoteId, taggedNoteIds);
        }
        if (normalizedKeyword != null) {
            String likeKeyword = escapeLike(normalizedKeyword);
            query.and(nested -> nested
                    .like(Note::getTitle, likeKeyword)
                    .or()
                    .like(Note::getContentMd, likeKeyword));
        }
        query.orderByDesc(Note::getUpdatedAt)
                .orderByDesc(Note::getNoteId);

        Page<Note> result = noteMapper.selectPage(new Page<>(page, pageSize), query);
        List<NoteSummaryResponse> items = result.getRecords().stream()
                .map(stored -> new NoteSummaryResponse(stored.getNoteId(), stored.getTitle(),
                        stored.getFolderId(), stored.getUpdatedAt(), stored.getContentVersion()))
                .toList();

        return new NoteListResponse(items, result.getTotal(), page);
    }

    private Note findActiveNote(Long userId, Long noteId) {
        return noteMapper.selectOne(Wrappers.<Note>lambdaQuery()
                .eq(Note::getNoteId, noteId)
                .eq(Note::getUserId, userId)
                .eq(Note::getIsDeleted, false));
    }

    private Note findOwnedNote(Long userId, Long noteId) {
        return noteMapper.selectOne(Wrappers.<Note>lambdaQuery()
                .eq(Note::getNoteId, noteId)
                .eq(Note::getUserId, userId));
    }

    private void requireOwnedFolder(Long userId, Long folderId) {
        Folder folder = folderMapper.selectById(folderId);
        if (folder == null || !userId.equals(folder.getUserId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }
    }

    private void requireOwnedTag(Long userId, Long tagId) {
        Tag tag = tagMapper.selectById(tagId);
        if (tag == null || !userId.equals(tag.getUserId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }
    }

    private void requireOwnedTags(Long userId, List<Long> tagIds) {
        for (Long tagId : tagIds) {
            Tag tag = tagMapper.selectById(tagId);
            if (tag == null || !userId.equals(tag.getUserId())) {
                throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
            }
        }
    }

    private void requireBelowNoteLimit(Long userId) {
        Long count = noteMapper.selectCount(Wrappers.<Note>lambdaQuery()
                .eq(Note::getUserId, userId)
                .eq(Note::getIsDeleted, false));
        if (count != null && count >= MAX_NOTE_COUNT) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "笔记数量已达上限（最多 " + MAX_NOTE_COUNT + " 个）");
        }
    }

    private void insertNoteTags(Long noteId, List<Long> tagIds) {
        for (Long tagId : tagIds) {
            NoteTag noteTag = new NoteTag();
            noteTag.setNoteId(noteId);
            noteTag.setTagId(tagId);
            noteTagMapper.insert(noteTag);
        }
    }

    private List<NoteTagResponse> toTagResponses(List<NoteTag> noteTags) {
        if (noteTags == null || noteTags.isEmpty()) {
            return List.of();
        }
        List<Long> tagIds = noteTags.stream().map(NoteTag::getTagId).toList();
        List<Tag> tags = tagMapper.selectByIds(tagIds);
        if (tags == null || tags.isEmpty()) {
            return List.of();
        }
        Map<Long, Tag> tagsById = tags.stream()
                .collect(Collectors.toMap(Tag::getTagId, tag -> tag, (left, right) -> left));
        return noteTags.stream()
                .map(noteTag -> tagsById.get(noteTag.getTagId()))
                .filter(Objects::nonNull)
                .map(tag -> new NoteTagResponse(tag.getTagId(), tag.getName()))
                .toList();
    }

    private static List<Long> normalizeTagIds(List<Long> tagIds) {
        if (tagIds == null) {
            return List.of();
        }
        if (tagIds.size() > MAX_TAG_COUNT) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
        Set<Long> unique = new LinkedHashSet<>();
        for (Long tagId : tagIds) {
            if (tagId == null) {
                throw new BusinessException(ErrorCode.PARAM_INVALID);
            }
            unique.add(tagId);
        }
        return List.copyOf(unique);
    }

    private static String normalizeTitle(String title) {
        if (title == null) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
        String trimmed = title.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_TITLE_LENGTH) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
        return trimmed;
    }

    private static String normalizeContent(String contentMd) {
        String content = contentMd == null ? "" : contentMd;
        if (content.length() > MAX_CONTENT_LENGTH) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
        return content;
    }

    static String normalizeKeyword(String keyword) {
        if (keyword == null) {
            return null;
        }
        String trimmed = keyword.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_KEYWORD_LENGTH) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
        return trimmed;
    }

    /**
     * Escapes LIKE wildcards so user keyword input is matched literally. MySQL's
     * default LIKE escape character is the backslash, so no explicit ESCAPE clause
     * is needed.
     */
    static String escapeLike(String keyword) {
        return keyword.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
