/**
 * 文件作用：封装笔记分块的写入与清理，保证“整篇替换”在事务内完成且始终按用户隔离。
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. replace() 标注 @Transactional，先删除该笔记旧分块再逐条插入新分块，失败整体回滚，避免出现新旧分块混杂；
 *    索引流程由 NoteIndexTx.commit 在持有当前版本 note 行锁的同一事务内调用（#166），使分块替换与版本校验、INDEXED 状态原子提交。
 * 2. deleteByNote() 供笔记删除或索引失效时清理分块，同样包在事务中。
 * 3. 私有 delete() 统一用 Wrappers.lambdaQuery 以 noteId + userId 双条件删除，防止跨用户误删他人分块。
 */
package com.campus.notes.rag;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NoteChunkStore {

    private final NoteChunkMapper noteChunkMapper;

    public NoteChunkStore(NoteChunkMapper noteChunkMapper) {
        this.noteChunkMapper = noteChunkMapper;
    }

    @Transactional
    public void replace(Long userId, Long noteId, List<NoteChunk> chunks) {
        delete(userId, noteId);
        for (NoteChunk chunk : chunks) {
            noteChunkMapper.insert(chunk);
        }
    }

    @Transactional
    public void deleteByNote(Long userId, Long noteId) {
        delete(userId, noteId);
    }

    private void delete(Long userId, Long noteId) {
        noteChunkMapper.delete(Wrappers.<NoteChunk>lambdaQuery()
                .eq(NoteChunk::getNoteId, noteId)
                .eq(NoteChunk::getUserId, userId));
    }
}
