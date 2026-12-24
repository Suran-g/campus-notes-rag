/**
 * 文件作用：以纯 Mockito 验证 AI 问答会话持久化的用户隔离、会话/消息上限、重试替换与来源 JSON 的读写。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 用 @Mock 的两个 Mapper 隔离数据库，并在 @BeforeAll 初始化 MyBatis-Plus 表信息以支持 Lambda 查询包装器。
 * 2. 他人或不存在的会话一律 RESOURCE_NOT_FOUND，且不会触碰消息表。
 * 3. completeTurn：首次提问创建会话（标题为问题前 50 字、空白折叠），重试只替换 status=error 的回答，成功/失败各写入一对消息。
 * 4. 上限：每用户 50 个会话、每会话 200 条消息，超出按 PARAM_INVALID 拒绝且不落库。
 * 5. sources 以 JSON 落库，读出时还原为 AiSourceResponse；损坏或非数组的 JSON 退化为空列表。
 */
package com.campus.notes.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.campus.notes.ai.dto.AiChatSessionResponse;
import com.campus.notes.ai.dto.AiSourceResponse;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AiChatSessionServiceTest {

    private static final long USER_ID = 7L;

    @Mock
    ChatSessionMapper sessionMapper;

    @Mock
    ChatMessageMapper messageMapper;

    private AiChatSessionService service;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ChatSession.class);
        TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ChatMessage.class);
    }

    @BeforeEach
    void setUp() {
        service = new AiChatSessionService(sessionMapper, messageMapper, new ObjectMapper());
        when(messageMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        when(sessionMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        when(sessionMapper.insert(any(ChatSession.class))).thenAnswer(invocation -> {
            invocation.<ChatSession>getArgument(0).setSessionId(100L);
            return 1;
        });
        when(messageMapper.insert(any(ChatMessage.class))).thenAnswer(invocation -> {
            invocation.<ChatMessage>getArgument(0).setMessageId((long) (Math.random() * 1_000_000));
            return 1;
        });
    }

    private static ChatSession ownedSession() {
        ChatSession session = new ChatSession();
        session.setSessionId(9L);
        session.setUserId(USER_ID);
        session.setTitle("极限");
        session.setTopK(5);
        session.setCreatedAt(LocalDateTime.of(2026, 12, 24, 9, 0));
        session.setUpdatedAt(LocalDateTime.of(2026, 12, 24, 9, 0));
        return session;
    }

    private Long messagesIdOfLastAssistant() {
        ArgumentCaptor<ChatMessage> captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(messageMapper, org.mockito.Mockito.atLeastOnce()).insert(captor.capture());
        return captor.getAllValues().stream()
                .filter(m -> m.getRole().equals(ChatMessage.ROLE_ASSISTANT))
                .map(ChatMessage::getMessageId)
                .reduce((first, second) -> second)
                .orElse(null);
    }

    @Test
    void foreignOrMissingSessionIsNotFoundWithoutTouchingMessages() {
        when(sessionMapper.selectOne(any(Wrapper.class))).thenReturn(null);

        assertThatThrownBy(() -> service.getSession(USER_ID, 9L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
        assertThatThrownBy(() -> service.deleteSession(USER_ID, 9L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
        assertThatThrownBy(() -> service.requireAppendableSession(USER_ID, 9L))
                .isInstanceOf(BusinessException.class);

        verify(messageMapper, never()).delete(any(Wrapper.class));
        verify(messageMapper, never()).selectList(any(Wrapper.class));
    }

    @Test
    void nullSessionIsAlwaysAppendable() {
        service.requireAppendableSession(USER_ID, null);

        verify(sessionMapper, never()).selectOne(any(Wrapper.class));
    }

    @Test
    void firstTurnCreatesSessionWithQuestionAsTitle() {
        List<AiSourceResponse> sources = List.of(new AiSourceResponse(3L, "高数", "极限", 0.9123));

        AiChatSessionService.RecordedTurn turn = service.completeTurn(
                USER_ID, null, "  极限的  定义\n是什么？  ", 3, "极限是……", sources, null, null);

        assertThat(turn.sessionId()).isEqualTo(100L);
        assertThat(turn.assistantMessageId()).isEqualTo(messagesIdOfLastAssistant());
        ArgumentCaptor<ChatSession> sessionCaptor = ArgumentCaptor.forClass(ChatSession.class);
        verify(sessionMapper).insert(sessionCaptor.capture());
        assertThat(sessionCaptor.getValue().getUserId()).isEqualTo(USER_ID);
        assertThat(sessionCaptor.getValue().getTitle()).isEqualTo("极限的 定义 是什么？");
        assertThat(sessionCaptor.getValue().getTopK()).isEqualTo(3);

        ArgumentCaptor<ChatMessage> messageCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(messageMapper, org.mockito.Mockito.times(2)).insert(messageCaptor.capture());
        List<ChatMessage> messages = messageCaptor.getAllValues();
        assertThat(messages.get(0).getRole()).isEqualTo(ChatMessage.ROLE_USER);
        assertThat(messages.get(0).getContent()).isEqualTo("  极限的  定义\n是什么？  ");
        assertThat(messages.get(0).getStatus()).isEqualTo(ChatMessage.STATUS_DONE);
        assertThat(messages.get(1).getRole()).isEqualTo(ChatMessage.ROLE_ASSISTANT);
        assertThat(messages.get(1).getStatus()).isEqualTo(ChatMessage.STATUS_DONE);
        assertThat(messages.get(1).getSources()).contains("\"noteId\":\"3\"").contains("0.9123");
    }

    @Test
    void titleIsTruncatedToFiftyCharacters() {
        String longQuestion = "问".repeat(120);

        service.completeTurn(USER_ID, null, longQuestion, 5, "答", List.of(), null, null);

        ArgumentCaptor<ChatSession> captor = ArgumentCaptor.forClass(ChatSession.class);
        verify(sessionMapper).insert(captor.capture());
        assertThat(captor.getValue().getTitle()).hasSize(50);
    }

    @Test
    void failedAnswerIsStoredAsErrorWithMessage() {
        when(sessionMapper.selectOne(any(Wrapper.class))).thenReturn(ownedSession());
        AiChatSessionService.RecordedTurn turn = service.completeTurn(USER_ID, 9L, "问题", 5, null, null,
                "AI 服务暂时不可用，请稍后重试", null);

        assertThat(turn.sessionId()).isEqualTo(9L);
        assertThat(turn.assistantMessageId()).isNotNull();
        ArgumentCaptor<ChatMessage> captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(messageMapper, org.mockito.Mockito.times(2)).insert(captor.capture());
        ChatMessage answer = captor.getAllValues().get(1);
        assertThat(answer.getRole()).isEqualTo(ChatMessage.ROLE_ASSISTANT);
        assertThat(answer.getStatus()).isEqualTo(ChatMessage.STATUS_ERROR);
        assertThat(answer.getContent()).isEqualTo("AI 服务暂时不可用，请稍后重试");
        assertThat(answer.getSources()).isNull();
    }

    @Test
    void retryOnlyReplacesAnErrorMessageOfTheSameSession() {
        when(sessionMapper.selectOne(any(Wrapper.class))).thenReturn(ownedSession());
        when(messageMapper.delete(any(Wrapper.class))).thenReturn(0);

        assertThatThrownBy(() -> service.completeTurn(USER_ID, 9L, "问题", 5, "新回答", List.of(), null, 5L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
        verify(messageMapper, never()).insert(any(ChatMessage.class));

        when(messageMapper.delete(any(Wrapper.class))).thenReturn(1);
        service.completeTurn(USER_ID, 9L, "问题", 5, "新回答", List.of(), null, 5L);
        verify(messageMapper, org.mockito.Mockito.times(2)).insert(any(ChatMessage.class));
    }

    @Test
    void sessionAndMessageLimitsAreEnforced() {
        when(sessionMapper.selectCount(any(Wrapper.class))).thenReturn(
                (long) AiChatSessionService.MAX_SESSIONS_PER_USER);

        assertThatThrownBy(() -> service.completeTurn(USER_ID, null, "问题", 5, "答", List.of(), null, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> {
                            assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                            assertThat(e.getMessage()).contains("会话数量");
                        });
        verify(sessionMapper, never()).insert(any(ChatSession.class));

        when(sessionMapper.selectOne(any(Wrapper.class))).thenReturn(ownedSession());
        when(messageMapper.selectCount(any(Wrapper.class)))
                .thenReturn((long) AiChatSessionService.MAX_MESSAGES_PER_SESSION);
        assertThatThrownBy(() -> service.completeTurn(USER_ID, 9L, "问题", 5, "答", List.of(), null, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> {
                            assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                            assertThat(e.getMessage()).contains("消息数");
                        });
        verify(messageMapper, never()).insert(any(ChatMessage.class));
    }

    @Test
    void getSessionParsesSourcesAndToleratesBrokenJson() {
        when(sessionMapper.selectOne(any(Wrapper.class))).thenReturn(ownedSession());
        ChatMessage ok = new ChatMessage();
        ok.setMessageId(1L);
        ok.setRole(ChatMessage.ROLE_ASSISTANT);
        ok.setContent("答");
        ok.setStatus(ChatMessage.STATUS_DONE);
        ok.setSources("[{\"noteId\":\"3\",\"title\":\"高数\",\"heading\":null,\"score\":0.5}]");
        ChatMessage broken = new ChatMessage();
        broken.setMessageId(2L);
        broken.setRole(ChatMessage.ROLE_ASSISTANT);
        broken.setContent("答2");
        broken.setStatus(ChatMessage.STATUS_DONE);
        broken.setSources("{\"not\":\"an array\"}");
        when(messageMapper.selectList(any(Wrapper.class))).thenReturn(List.of(ok, broken));

        AiChatSessionResponse response = service.getSession(USER_ID, 9L);

        assertThat(response.sessionId()).isEqualTo(9L);
        assertThat(response.messages()).hasSize(2);
        assertThat(response.messages().get(0).sources()).hasSize(1);
        assertThat(response.messages().get(0).sources().get(0).noteId()).isEqualTo(3L);
        assertThat(response.messages().get(1).sources()).isEmpty();
    }

    @Test
    void deleteSessionRemovesMessagesThenSession() {
        when(sessionMapper.selectOne(any(Wrapper.class))).thenReturn(ownedSession());

        service.deleteSession(USER_ID, 9L);

        verify(messageMapper).delete(any(Wrapper.class));
        verify(sessionMapper).deleteById(9L);
    }
}
