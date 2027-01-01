/**
 * 文件作用：连接真实测试库验证 NoteIndexTx 的“旧任务晚到”场景：旧版本提交不会覆盖新版本分块，也不会改动新版本状态。
 * 所属层次：测试层（JUnit 测试，SpringBootTest + 事务回滚）
 * 代码逻辑：
 * 1. 类上标注 @SpringBootTest 与 @Transactional，测试数据全部回滚；每次用随机用户名新建测试用户，避免污染共享测试库。
 * 2. staleOldVersionCommitCannotOverwriteNewVersionChunksOrStatus：先构造“新版本 v2 已完成索引”的笔记与分块，
 *    再让旧版本 v1 的提交尝试落库；断言 commit 返回 false，分块仍是 v2 内容、状态仍为 INDEXED 且 content_version=2。
 * 3. 随后用正确的 v2 版本提交新分块，断言可以成功替换分块并保持 INDEXED，证明条件锁只拦过期版本、不误伤当前版本。
 */
package com.campus.notes.rag;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.notes.note.Note;
import com.campus.notes.note.NoteMapper;
import com.campus.notes.user.User;
import com.campus.notes.user.UserMapper;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class NoteIndexTxPersistenceTest {

    @Autowired
    UserMapper userMapper;

    @Autowired
    NoteMapper noteMapper;

    @Autowired
    NoteChunkMapper noteChunkMapper;

    @Autowired
    NoteIndexTx noteIndexTx;

    @Test
    void staleOldVersionCommitCannotOverwriteNewVersionChunksOrStatus() {
        User user = createUser();
        Note note = createIndexedNote(user, 2, "new-v2");
        insertChunk(user, note, "new-v2");

        // 旧任务 v1 晚到：按 v1 提交时分块与状态都已是 v2 的结果
        boolean staleCommitted = noteIndexTx.commit(
                user.getUserId(), note.getNoteId(), 1, List.of(chunk(user, note, "old-v1")));

        assertThat(staleCommitted).isFalse();
        assertThat(storedContents(note)).containsExactly("new-v2");
        Note stillNew = noteMapper.selectById(note.getNoteId());
        assertThat(stillNew.getContentVersion()).isEqualTo(2);
        assertThat(stillNew.getIndexStatus()).isEqualTo("INDEXED");

        // 当前版本 v2 的正常提交仍可替换分块并保持 INDEXED
        boolean committed = noteIndexTx.commit(
                user.getUserId(), note.getNoteId(), 2, List.of(chunk(user, note, "fresh-v2")));

        assertThat(committed).isTrue();
        assertThat(storedContents(note)).containsExactly("fresh-v2");
        Note updated = noteMapper.selectById(note.getNoteId());
        assertThat(updated.getContentVersion()).isEqualTo(2);
        assertThat(updated.getIndexStatus()).isEqualTo("INDEXED");
    }

    private List<String> storedContents(Note note) {
        return noteChunkMapper.selectList(Wrappers.<NoteChunk>lambdaQuery()
                        .eq(NoteChunk::getNoteId, note.getNoteId())
                        .eq(NoteChunk::getUserId, note.getUserId())
                        .orderByAsc(NoteChunk::getChunkIndex))
                .stream().map(NoteChunk::getContent).toList();
    }

    private User createUser() {
        User user = new User();
        user.setUsername("idx_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        user.setPasswordHash("x");
        user.setRole("STUDENT");
        userMapper.insert(user);
        return user;
    }

    private Note createIndexedNote(User user, int version, String content) {
        Note note = new Note();
        note.setUserId(user.getUserId());
        note.setTitle("index-race");
        note.setContentMd(content);
        note.setContentVersion(version);
        note.setIndexStatus("INDEXED");
        note.setIsDeleted(false);
        noteMapper.insert(note);
        return note;
    }

    private void insertChunk(User user, Note note, String content) {
        noteChunkMapper.insert(chunk(user, note, content));
    }

    private static NoteChunk chunk(User user, Note note, String content) {
        NoteChunk chunk = new NoteChunk();
        chunk.setUserId(user.getUserId());
        chunk.setNoteId(note.getNoteId());
        chunk.setChunkIndex(0);
        chunk.setHeading("Topic");
        chunk.setContent(content);
        chunk.setEmbedding("[1,0,0]");
        chunk.setEmbeddingModel("test-model");
        chunk.setEmbeddingDim(3);
        return chunk;
    }
}
