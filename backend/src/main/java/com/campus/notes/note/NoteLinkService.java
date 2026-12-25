/**
 * 文件作用：笔记双向链接服务，解析正文中的 Wiki 链接，在笔记保存时重建出链并在详情查询时组装出链与反向链接
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. rebuild 先按 userId 与 sourceNoteId 删除旧链接，再调用 WikiLinkParser 解析出去重后的目标标题；目标数超过 MAX_LINK_TARGETS(500) 时仅解析前 500 个并附中文警告。
 * 2. 解析改为批量：按标题分块（每块 500 个）用 IN 查询一次性取回当前用户未删除的候选笔记，再在内存里完成「文件夹/标题」路径过滤与同文件夹消歧，避免每个目标单独 SELECT。
 * 3. 标题找不到或命中多篇时不抛异常，而是收集为中文警告文本返回，实现异常降级；警告列表去重且最多保留 MAX_WARNINGS(20) 条。
 * 4. getLinks 分别查出链与入链后批量加载未删除的目标笔记（用户隔离），出链按查询顺序返回，反向链接按 updatedAt 降序、noteId 倒序排列。
 * 5. folderPath 递归回溯父目录并用 Map 缓存已算路径，避免重复计算与重复遍历。
 */
package com.campus.notes.note;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.notes.folder.Folder;
import com.campus.notes.folder.FolderMapper;
import com.campus.notes.note.dto.NoteLinkResponse;

@Service
public class NoteLinkService {

    private static final int MAX_LINK_TARGETS = 500;
    private static final int MAX_WARNINGS = 20;
    private static final int TITLE_BATCH_SIZE = 500;

    private final NoteLinkMapper noteLinkMapper;
    private final NoteMapper noteMapper;
    private final FolderMapper folderMapper;
    private final WikiLinkParser parser;

    public NoteLinkService(NoteLinkMapper noteLinkMapper, NoteMapper noteMapper,
                           FolderMapper folderMapper, WikiLinkParser parser) {
        this.noteLinkMapper = noteLinkMapper;
        this.noteMapper = noteMapper;
        this.folderMapper = folderMapper;
        this.parser = parser;
    }

    /**
     * Rebuilds the outgoing links of a note and returns human-readable
     * warnings for targets that are missing or ambiguous.
     */
    public List<String> rebuild(Long userId, Long sourceNoteId, Long sourceFolderId,
                                String contentMd) {
        noteLinkMapper.delete(Wrappers.<NoteLink>lambdaQuery()
                .eq(NoteLink::getUserId, userId)
                .eq(NoteLink::getSourceNoteId, sourceNoteId));

        List<String> targets = parser.parse(contentMd);
        if (targets.isEmpty()) {
            return List.of();
        }
        boolean truncated = targets.size() > MAX_LINK_TARGETS;
        if (truncated) {
            targets = targets.subList(0, MAX_LINK_TARGETS);
        }

        List<Folder> folders = folderMapper.selectList(Wrappers.<Folder>lambdaQuery()
                .eq(Folder::getUserId, userId));
        Map<Long, Folder> folderById = folders.stream()
                .collect(Collectors.toMap(Folder::getFolderId, folder -> folder));
        Map<Long, String> folderPaths = new HashMap<>();
        Map<String, List<Note>> notesByTitle = loadNotesByTitle(userId, targets);
        Set<Long> linkedTargets = new HashSet<>();
        LinkedHashSet<String> warnings = new LinkedHashSet<>();
        if (truncated) {
            warnings.add("链接数超过上限，仅解析前 " + MAX_LINK_TARGETS + " 个");
        }

        for (String target : targets) {
            Resolution resolution = resolve(sourceFolderId, target,
                    notesByTitle, folderById, folderPaths);
            if (resolution.targetNoteId() != null
                    && !Objects.equals(sourceNoteId, resolution.targetNoteId())
                    && linkedTargets.add(resolution.targetNoteId())) {
                NoteLink link = new NoteLink();
                link.setUserId(userId);
                link.setSourceNoteId(sourceNoteId);
                link.setTargetNoteId(resolution.targetNoteId());
                noteLinkMapper.insert(link);
            }
            if (resolution.warning() != null && warnings.size() < MAX_WARNINGS) {
                warnings.add(resolution.warning());
            }
        }
        return List.copyOf(warnings);
    }

    private Map<String, List<Note>> loadNotesByTitle(Long userId, List<String> targets) {
        Map<String, List<Note>> notesByTitle = new HashMap<>();
        for (int from = 0; from < targets.size(); from += TITLE_BATCH_SIZE) {
            List<String> chunk = targets.subList(from,
                    Math.min(from + TITLE_BATCH_SIZE, targets.size()));
            List<Note> notes = noteMapper.selectList(Wrappers.<Note>lambdaQuery()
                    .select(Note::getNoteId, Note::getTitle, Note::getFolderId)
                    .eq(Note::getUserId, userId)
                    .eq(Note::getIsDeleted, false)
                    .in(Note::getTitle, chunk));
            for (Note note : notes) {
                notesByTitle.computeIfAbsent(note.getTitle(), key -> new ArrayList<>())
                        .add(note);
            }
        }
        return notesByTitle;
    }

    public NoteLinks getLinks(Long userId, Long noteId) {
        List<NoteLink> outgoing = noteLinkMapper.selectList(Wrappers.<NoteLink>lambdaQuery()
                .eq(NoteLink::getUserId, userId)
                .eq(NoteLink::getSourceNoteId, noteId));
        List<NoteLink> incoming = noteLinkMapper.selectList(Wrappers.<NoteLink>lambdaQuery()
                .eq(NoteLink::getUserId, userId)
                .eq(NoteLink::getTargetNoteId, noteId));

        Set<Long> noteIds = new HashSet<>();
        outgoing.forEach(link -> noteIds.add(link.getTargetNoteId()));
        incoming.forEach(link -> noteIds.add(link.getSourceNoteId()));
        if (noteIds.isEmpty()) {
            return NoteLinks.empty();
        }

        Map<Long, Note> notesById = noteMapper.selectList(Wrappers.<Note>lambdaQuery()
                        .eq(Note::getUserId, userId)
                        .eq(Note::getIsDeleted, false)
                        .in(Note::getNoteId, noteIds))
                .stream()
                .collect(Collectors.toMap(Note::getNoteId, note -> note));

        List<NoteLinkResponse> outgoingLinks = new ArrayList<>();
        for (NoteLink link : outgoing) {
            Note target = notesById.get(link.getTargetNoteId());
            if (target != null) {
                outgoingLinks.add(new NoteLinkResponse(target.getNoteId(), target.getTitle()));
            }
        }

        List<NoteLinkResponse> backlinks = incoming.stream()
                .map(link -> notesById.get(link.getSourceNoteId()))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(Note::getUpdatedAt,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .reversed()
                        .thenComparing(Note::getNoteId, Comparator.reverseOrder()))
                .map(note -> new NoteLinkResponse(note.getNoteId(), note.getTitle()))
                .toList();

        return new NoteLinks(outgoingLinks, backlinks);
    }

    private Resolution resolve(Long sourceFolderId, String target,
                               Map<String, List<Note>> notesByTitle,
                               Map<Long, Folder> folderById, Map<Long, String> folderPaths) {
        int slash = target.lastIndexOf('/');
        String linkedFolderPath = slash >= 0 ? target.substring(0, slash).trim() : null;
        String title = (slash >= 0 ? target.substring(slash + 1) : target).trim();
        if (title.isEmpty()) {
            return Resolution.warning("未找到笔记：" + target);
        }
        List<Note> candidates = notesByTitle.getOrDefault(title, List.of());

        if (linkedFolderPath != null) {
            String wantedPath = linkedFolderPath;
            candidates = candidates.stream()
                    .filter(note -> wantedPath.equalsIgnoreCase(folderPath(note.getFolderId(),
                            folderById, folderPaths)))
                    .toList();
        }

        if (candidates.isEmpty()) {
            return Resolution.warning("未找到笔记：" + target);
        }
        if (candidates.size() == 1) {
            return Resolution.link(candidates.get(0).getNoteId());
        }
        if (linkedFolderPath == null) {
            List<Note> sameFolder = candidates.stream()
                    .filter(note -> Objects.equals(note.getFolderId(), sourceFolderId))
                    .toList();
            if (sameFolder.size() == 1) {
                return Resolution.link(sameFolder.get(0).getNoteId());
            }
        }
        return Resolution.warning("标题「" + title + "」对应多篇笔记，请使用 [[文件夹/" + title + "]]");
    }

    private String folderPath(Long folderId, Map<Long, Folder> folderById,
                              Map<Long, String> folderPaths) {
        if (folderId == null) {
            return "";
        }
        String cached = folderPaths.get(folderId);
        if (cached != null) {
            return cached;
        }
        Folder folder = folderById.get(folderId);
        if (folder == null) {
            return "";
        }
        String parent = folderPath(folder.getParentId(), folderById, folderPaths);
        String path = parent.isEmpty() ? folder.getName() : parent + "/" + folder.getName();
        folderPaths.put(folderId, path);
        return path;
    }

    private record Resolution(Long targetNoteId, String warning) {
        static Resolution link(Long targetNoteId) {
            return new Resolution(targetNoteId, null);
        }

        static Resolution warning(String warning) {
            return new Resolution(null, warning);
        }
    }

    public record NoteLinks(List<NoteLinkResponse> outgoingLinks,
                            List<NoteLinkResponse> backlinks) {
        public static NoteLinks empty() {
            return new NoteLinks(List.of(), List.of());
        }
    }
}
