/**
 * 文件作用：笔记索引的核心流程，负责把 Markdown 正文切块、向量化并整篇替换写入 note_chunk，同时维护索引状态。
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. indexNote() 先按 userId + noteId + isDeleted=false + contentVersion 查出当前笔记，再以同样条件把 indexStatus 置为 PROCESSING，靠更新影响行数为 0 判定版本已过期或已被他人处理并直接返回（乐观并发控制）。
 * 2. 调用 MarkdownChunker 切块，标题非空时拼成“标题 + 换行 + 正文”再交给 EmbeddingClient，随后 validateEmbeddings 校验条数、维度与数值有限性，并用 ObjectMapper 序列化为 JSON 字符串。
 * 3. 组装 NoteChunk 时写入 userId/noteId/chunkIndex/heading/content/embedding 以及 embeddingModel、embeddingDim，便于识别模型变更。
 * 4. 落库前再次复查版本是否仍然有效；随后由 NoteIndexTx 在同一事务内锁定当前版本的 note 行、替换分块并把状态写为 INDEXED（#166）。
 *    版本过期时 NoteIndexTx 返回 false，不触碰分块也不改状态；提交抛异常则按版本条件把状态写为 FAILED 并记录 error 日志。
 * 5. reindexAll() 查出该用户所有未删除笔记按 noteId 升序逐篇重建，单篇异常只记日志不影响后续；deleteChunks() 委托 NoteChunkStore 清理分块。
 * 6. markIndexFailed() 供 NoteIndexListener 在索引队列满、任务被拒绝时调用，复用 updateStatus 的版本号条件，只把仍是当前版本的笔记写成 FAILED，
 *    版本已被更新的笔记由新事件负责，不会被旧事件误标。
 */
package com.campus.notes.rag;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.notes.note.Note;
import com.campus.notes.note.NoteMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class NoteIndexService {

    private static final Logger log = LoggerFactory.getLogger(NoteIndexService.class);
    private static final String PROCESSING = "PROCESSING";
    private static final String FAILED = "FAILED";

    private final NoteMapper noteMapper;
    private final NoteChunkStore noteChunkStore;
    private final NoteIndexTx noteIndexTx;
    private final MarkdownChunker markdownChunker;
    private final EmbeddingClient embeddingClient;
    private final EmbeddingProperties properties;
    private final ObjectMapper objectMapper;

    public NoteIndexService(NoteMapper noteMapper, NoteChunkStore noteChunkStore,
                            NoteIndexTx noteIndexTx,
                            MarkdownChunker markdownChunker, EmbeddingClient embeddingClient,
                            EmbeddingProperties properties, ObjectMapper objectMapper) {
        this.noteMapper = noteMapper;
        this.noteChunkStore = noteChunkStore;
        this.noteIndexTx = noteIndexTx;
        this.markdownChunker = markdownChunker;
        this.embeddingClient = embeddingClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public void indexNote(Long userId, Long noteId, Integer expectedVersion) {
        Note note = findCurrentNote(userId, noteId, expectedVersion);
        if (note == null || updateStatus(userId, noteId, expectedVersion, PROCESSING) == 0) {
            return;
        }

        List<MarkdownChunker.Chunk> chunks = markdownChunker.chunk(note.getContentMd());
        List<String> serializedEmbeddings = new ArrayList<>(chunks.size());
        if (!chunks.isEmpty()) {
            try {
                List<float[]> embeddings = embeddingClient.embed(chunks.stream()
                        .map(chunk -> chunk.heading() == null || chunk.heading().isBlank()
                                ? chunk.content()
                                : chunk.heading() + "\n" + chunk.content())
                        .toList());
                validateEmbeddings(embeddings, chunks.size());
                for (float[] embedding : embeddings) {
                    serializedEmbeddings.add(objectMapper.writeValueAsString(embedding));
                }
            } catch (Exception ex) {
                updateStatus(userId, noteId, expectedVersion, FAILED);
                log.error("Embedding/index preparation failed for note {} version {} (user {})",
                        noteId, expectedVersion, userId, ex);
                return;
            }
        }

        List<NoteChunk> replacements = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            MarkdownChunker.Chunk source = chunks.get(i);
            NoteChunk chunk = new NoteChunk();
            chunk.setUserId(userId);
            chunk.setNoteId(noteId);
            chunk.setChunkIndex(i);
            chunk.setHeading(source.heading());
            chunk.setContent(source.content());
            chunk.setEmbedding(serializedEmbeddings.get(i));
            chunk.setEmbeddingModel(properties.getModel());
            chunk.setEmbeddingDim(properties.getDimension());
            replacements.add(chunk);
        }

        try {
            if (findCurrentNote(userId, noteId, expectedVersion) == null) {
                return;
            }
            // 原子提交：事务内对当前版本 note 行加 FOR UPDATE → 替换分块 → 写 INDEXED。
            // 旧任务晚到、版本已被新任务推进时返回 false，不删除/覆盖新分块，也不修改索引状态。
            if (!noteIndexTx.commit(userId, noteId, expectedVersion, replacements)) {
                log.info("Skipping stale index commit for note {} version {} (user {})",
                        noteId, expectedVersion, userId);
                return;
            }
        } catch (Exception ex) {
            updateStatus(userId, noteId, expectedVersion, FAILED);
            log.error("Chunk persistence failed for note {} version {} (user {})",
                    noteId, expectedVersion, userId, ex);
            return;
        }
    }

    public void reindexAll(Long userId) {
        List<Note> notes = noteMapper.selectList(Wrappers.<Note>lambdaQuery()
                .eq(Note::getUserId, userId)
                .eq(Note::getIsDeleted, false)
                .orderByAsc(Note::getNoteId));
        if (notes == null) {
            return;
        }
        for (Note note : notes) {
            try {
                indexNote(userId, note.getNoteId(), note.getContentVersion());
            } catch (RuntimeException ex) {
                log.error("Reindex failed for note {} (user {})",
                        note.getNoteId(), userId, ex);
            }
        }
    }

    public void deleteChunks(Long userId, Long noteId) {
        noteChunkStore.deleteByNote(userId, noteId);
    }

    public void markIndexFailed(Long userId, Long noteId, Integer expectedVersion) {
        updateStatus(userId, noteId, expectedVersion, FAILED);
    }

    private Note findCurrentNote(Long userId, Long noteId, Integer expectedVersion) {
        return noteMapper.selectOne(Wrappers.<Note>lambdaQuery()
                .eq(Note::getNoteId, noteId)
                .eq(Note::getUserId, userId)
                .eq(Note::getIsDeleted, false)
                .eq(Note::getContentVersion, expectedVersion));
    }

    private int updateStatus(Long userId, Long noteId, Integer expectedVersion, String status) {
        Note update = new Note();
        update.setIndexStatus(status);
        return noteMapper.update(update, Wrappers.<Note>lambdaUpdate()
                .eq(Note::getNoteId, noteId)
                .eq(Note::getUserId, userId)
                .eq(Note::getIsDeleted, false)
                .eq(Note::getContentVersion, expectedVersion)
                .setSql("updated_at = updated_at"));
    }

    private void validateEmbeddings(List<float[]> embeddings, int expectedCount) {
        if (embeddings == null || embeddings.size() != expectedCount) {
            throw new IllegalStateException("Embedding count does not match chunk count");
        }
        for (float[] embedding : embeddings) {
            if (embedding == null || embedding.length != properties.getDimension()) {
                int actual = embedding == null ? 0 : embedding.length;
                throw new IllegalStateException("Embedding dimension mismatch: expected "
                        + properties.getDimension() + ", got " + actual);
            }
            for (float value : embedding) {
                if (!Float.isFinite(value)) {
                    throw new IllegalStateException("Embedding contains a non-finite value");
                }
            }
        }
    }
}
