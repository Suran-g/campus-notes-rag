/**
 * 文件作用：应用启动完成后补扫停留在 PENDING/PROCESSING 的笔记，把它们重新投递到索引队列，修复重启或队列拒绝遗留的索引状态。
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. onApplicationReady 监听 ApplicationReadyEvent，只在启动完成后执行一次，查询所有未删除且 indexStatus 为 PENDING 或 PROCESSING 的笔记
 *    （只取 noteId/userId/contentVersion 三列，避免把正文大字段加载进内存）。
 * 2. 逐篇交给 NoteIndexListener.enqueue 走与正常保存完全相同的投递路径：入队成功交给 indexExecutor 处理，被拒绝则该笔记按同一套逻辑标记 FAILED。
 * 3. 一旦出现拒绝说明队列已饱和，立即停止补扫并记 WARN，剩余笔记保持原状态等待下次启动，避免启动阶段把大量笔记误标为 FAILED。
 * 4. 没有遗留笔记时只产生一条查询，不做任何其他动作；整个补扫在启动线程上同步执行，投递本身只是入队，不会被 embedding 耗时阻塞。
 */
package com.campus.notes.rag;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.notes.note.Note;
import com.campus.notes.note.NoteMapper;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
public class NoteIndexRecovery {

    private static final Logger log = LoggerFactory.getLogger(NoteIndexRecovery.class);
    private static final String PENDING = "PENDING";
    private static final String PROCESSING = "PROCESSING";

    private final NoteMapper noteMapper;
    private final NoteIndexListener noteIndexListener;

    public NoteIndexRecovery(NoteMapper noteMapper, NoteIndexListener noteIndexListener) {
        this.noteMapper = noteMapper;
        this.noteIndexListener = noteIndexListener;
    }

    // 启动完成后把遗留的 PENDING/PROCESSING 笔记重新入队
    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterruptedIndexing() {
        List<Note> notes = noteMapper.selectList(Wrappers.<Note>lambdaQuery()
                .select(Note::getNoteId, Note::getUserId, Note::getContentVersion)
                .eq(Note::getIsDeleted, false)
                .in(Note::getIndexStatus, PENDING, PROCESSING)
                .orderByAsc(Note::getNoteId));
        if (notes == null || notes.isEmpty()) {
            return;
        }

        int queued = 0;
        for (Note note : notes) {
            boolean accepted = noteIndexListener.enqueue(
                    new NoteIndexEvent(note.getUserId(), note.getNoteId(), note.getContentVersion()));
            if (!accepted) {
                log.warn("Index queue saturated during startup recovery: {} of {} leftover notes enqueued, "
                        + "remaining {} notes keep their status until next startup or manual reindex",
                        queued, notes.size(), notes.size() - queued);
                return;
            }
            queued++;
        }
        log.info("Startup recovery enqueued {} leftover notes for indexing", queued);
    }
}
