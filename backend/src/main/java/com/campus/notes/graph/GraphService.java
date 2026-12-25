/**
 * 文件作用：按用户维度查询笔记及其引用关系，组装成前端知识图谱所需的节点与边结构。
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. 依赖 NoteMapper 与 NoteLinkMapper，构造器注入，无额外事务或缓存。
 * 2. getGraph 先按 userId 且 isDeleted=false 查询未删除笔记，仅投影 note_id/title/folder_id 三列（不加载 content_md 等大字段），并 orderByAsc(noteId) 保证输出顺序稳定，再映射为 GraphNodeResponse。
 * 3. 节点为空时直接返回空的 GraphResponse，避免做无意义的边查询。
 * 4. 收集有效节点 id 集合后按 userId 查询 NoteLink，过滤掉任一端已删除或不在节点集合内的边，剔除悬挂边与跨用户脏数据。
 * 5. 最终返回 GraphResponse(nodes, edges)，所有查询都带 userId 条件以实现用户数据隔离。
 */
package com.campus.notes.graph;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.notes.graph.dto.GraphEdgeResponse;
import com.campus.notes.graph.dto.GraphNodeResponse;
import com.campus.notes.graph.dto.GraphResponse;
import com.campus.notes.note.Note;
import com.campus.notes.note.NoteLink;
import com.campus.notes.note.NoteLinkMapper;
import com.campus.notes.note.NoteMapper;

@Service
public class GraphService {

    private final NoteMapper noteMapper;
    private final NoteLinkMapper noteLinkMapper;

    public GraphService(NoteMapper noteMapper, NoteLinkMapper noteLinkMapper) {
        this.noteMapper = noteMapper;
        this.noteLinkMapper = noteLinkMapper;
    }

    public GraphResponse getGraph(Long userId) {
        List<Note> notes = noteMapper.selectList(Wrappers.<Note>lambdaQuery()
                .select(Note::getNoteId, Note::getTitle, Note::getFolderId)
                .eq(Note::getUserId, userId)
                .eq(Note::getIsDeleted, false)
                .orderByAsc(Note::getNoteId));

        List<GraphNodeResponse> nodes = notes.stream()
                .map(note -> new GraphNodeResponse(
                        note.getNoteId(), note.getTitle(), note.getFolderId()))
                .toList();
        if (nodes.isEmpty()) {
            return new GraphResponse(List.of(), List.of());
        }

        Set<Long> activeNoteIds = nodes.stream()
                .map(GraphNodeResponse::noteId)
                .collect(Collectors.toSet());
        List<NoteLink> links = noteLinkMapper.selectList(Wrappers.<NoteLink>lambdaQuery()
                .eq(NoteLink::getUserId, userId)
                .orderByAsc(NoteLink::getLinkId));
        List<GraphEdgeResponse> edges = links.stream()
                .filter(link -> activeNoteIds.contains(link.getSourceNoteId())
                        && activeNoteIds.contains(link.getTargetNoteId()))
                .map(link -> new GraphEdgeResponse(
                        link.getSourceNoteId(), link.getTargetNoteId()))
                .toList();

        return new GraphResponse(nodes, edges);
    }
}
