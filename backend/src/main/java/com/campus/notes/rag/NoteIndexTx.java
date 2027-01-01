/**
 * 文件作用：承载索引落库的短事务——在同一事务内锁定当前版本的笔记行、替换分块并把索引状态置为 INDEXED。
 * 所属层次：业务层（Service 事务边界）
 * 代码逻辑：
 * 1. commit() 先在事务内按 noteId + userId + isDeleted=false + contentVersion=expectedVersion 查询 note 行并加
 *    FOR UPDATE 行锁，用“仍是当前版本”作为继续提交的前提（#166）。
 * 2. 只有锁到当前版本的行才调用 NoteChunkStore.replace 先删旧分块再插新分块，并在同一事务内把 index_status 写成 INDEXED。
 * 3. 版本已过期（新版本已保存、笔记已删除或已软删）时锁不到行，直接返回 false：不删除、不覆盖任何分块，也不修改状态；
 *    旧任务因此不可能再把新版本分块覆盖回旧内容，也不会把新版本状态改成 INDEXED/FAILED。
 * 4. 同一 note 行的更新（NoteService.update/delete）与索引提交都会锁该行，所以二者串行化：提交事务先拿到锁则写完旧版本后
 *    新保存再推进版本；新保存先推进版本则旧提交锁不到过期版本而放弃。
 * 5. 替换分块或状态更新任一失败都会抛出异常让整个事务回滚；若锁行后状态更新意外影响 0 行，也抛 IllegalStateException 回滚分块改动。
 */
package com.campus.notes.rag;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.notes.note.Note;
import com.campus.notes.note.NoteMapper;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NoteIndexTx {

    private static final String INDEXED = "INDEXED";

    private final NoteMapper noteMapper;
    private final NoteChunkStore noteChunkStore;

    public NoteIndexTx(NoteMapper noteMapper, NoteChunkStore noteChunkStore) {
        this.noteMapper = noteMapper;
        this.noteChunkStore = noteChunkStore;
    }

    /**
     * 原子提交某个版本的索引分块与 INDEXED 状态。
     *
     * @return true 已替换为当前版本分块并置 INDEXED；false 版本已过期，未做任何写入
     */
    @Transactional
    public boolean commit(Long userId, Long noteId, Integer expectedVersion, List<NoteChunk> chunks) {
        // 行锁与版本条件必须同时满足：锁住的行就是即将替换分块的当前版本，直到本事务提交前别人无法推进该行版本
        Note locked = noteMapper.selectOne(Wrappers.<Note>lambdaQuery()
                .eq(Note::getNoteId, noteId)
                .eq(Note::getUserId, userId)
                .eq(Note::getIsDeleted, false)
                .eq(Note::getContentVersion, expectedVersion)
                .last("FOR UPDATE"));
        if (locked == null) {
            return false;
        }
        noteChunkStore.replace(userId, noteId, chunks);
        Note update = new Note();
        update.setIndexStatus(INDEXED);
        int updated = noteMapper.update(update, Wrappers.<Note>lambdaUpdate()
                .eq(Note::getNoteId, noteId)
                .eq(Note::getUserId, userId)
                .eq(Note::getIsDeleted, false)
                .eq(Note::getContentVersion, expectedVersion)
                .setSql("updated_at = updated_at"));
        if (updated == 0) {
            // 行锁已持有，正常不会发生；若数据被异常改写，抛异常让整个事务回滚，避免分块与状态不一致
            throw new IllegalStateException("Note version changed while committing index");
        }
        return true;
    }
}
