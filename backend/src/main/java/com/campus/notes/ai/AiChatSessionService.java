/**
 * 文件作用：AI 问答会话的持久化：按用户隔离地列出、读取、删除会话，并把每一轮"提问 + 回答"落库。
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. 所有查询都以 sessionId + userId 双条件进行，他人会话一律按 RESOURCE_NOT_FOUND 处理。
 * 2. completeTurn 在一个事务内完成：首次提问时创建会话（标题取问题前 50 字、记录 topK），重试时先删除被重试的失败回答，
 *    再插入用户提问与 AI 回答；回答失败时以 status=error 保存错误信息，供前端展示并提供重试入口。
 *    返回 RecordedTurn（会话 id 与本次 AI 消息 id），接口据此告诉前端后续提问与重试要带哪些 id。
 * 3. 会话数上限 MAX_SESSIONS_PER_USER、单会话消息数上限 MAX_MESSAGES_PER_SESSION，超出按 PARAM_INVALID 拒绝，防止无限增长。
 * 4. sources 以 JSON 字符串保存在 chat_message.sources，读出时反序列化为 AiSourceResponse 列表；损坏的 JSON 退化为空列表而不是报错。
 */
package com.campus.notes.ai;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.notes.ai.dto.AiChatMessageResponse;
import com.campus.notes.ai.dto.AiChatSessionResponse;
import com.campus.notes.ai.dto.AiChatSessionSummaryResponse;
import com.campus.notes.ai.dto.AiSourceResponse;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;

@Service
public class AiChatSessionService {

    static final int MAX_SESSIONS_PER_USER = 50;
    static final int MAX_MESSAGES_PER_SESSION = 200;
    private static final int MAX_TITLE_LENGTH = 50;
    private static final int MAX_ANSWER_LENGTH = 8000;
    private static final int MAX_ERROR_LENGTH = 500;
    private static final TypeReference<List<AiSourceResponse>> SOURCE_LIST = new TypeReference<>() {
    };

    private final ChatSessionMapper sessionMapper;
    private final ChatMessageMapper messageMapper;
    private final ObjectMapper objectMapper;

    public AiChatSessionService(ChatSessionMapper sessionMapper, ChatMessageMapper messageMapper,
                                ObjectMapper objectMapper) {
        this.sessionMapper = sessionMapper;
        this.messageMapper = messageMapper;
        this.objectMapper = objectMapper;
    }

    public List<AiChatSessionSummaryResponse> listSessions(Long userId) {
        return sessionMapper.selectList(Wrappers.<ChatSession>lambdaQuery()
                        .eq(ChatSession::getUserId, userId)
                        .orderByDesc(ChatSession::getUpdatedAt)
                        .orderByDesc(ChatSession::getSessionId)
                        .last("LIMIT " + MAX_SESSIONS_PER_USER))
                .stream()
                .map(session -> new AiChatSessionSummaryResponse(
                        session.getSessionId(),
                        session.getTitle(),
                        session.getTopK(),
                        countMessages(session.getSessionId()),
                        session.getCreatedAt(),
                        session.getUpdatedAt()))
                .toList();
    }

    public AiChatSessionResponse getSession(Long userId, Long sessionId) {
        ChatSession session = requireOwnedSession(userId, sessionId);
        List<AiChatMessageResponse> messages = messageMapper.selectList(
                        Wrappers.<ChatMessage>lambdaQuery()
                                .eq(ChatMessage::getSessionId, sessionId)
                                .orderByAsc(ChatMessage::getMessageId))
                .stream()
                .map(this::toMessageResponse)
                .toList();
        return new AiChatSessionResponse(
                session.getSessionId(),
                session.getTitle(),
                session.getTopK(),
                messages,
                session.getCreatedAt(),
                session.getUpdatedAt());
    }

    @Transactional
    public void deleteSession(Long userId, Long sessionId) {
        ChatSession session = requireOwnedSession(userId, sessionId);
        messageMapper.delete(Wrappers.<ChatMessage>lambdaQuery()
                .eq(ChatMessage::getSessionId, session.getSessionId()));
        sessionMapper.deleteById(session.getSessionId());
    }

    /**
     * 校验将要追加消息的会话属于当前用户。会话为 null 表示本轮新建，直接通过。
     */
    public void requireAppendableSession(Long userId, Long sessionId) {
        if (sessionId != null) {
            requireOwnedSession(userId, sessionId);
        }
    }

    /** 一轮问答落库后的定位信息。 */
    public record RecordedTurn(Long sessionId, Long assistantMessageId) {
    }

    /**
     * 记录一轮问答。answer 为 null 表示回答失败，此时以 status=error 保存 failureMessage。
     */
    @Transactional
    public RecordedTurn completeTurn(Long userId, Long sessionId, String question, int topK,
                                      String answer, List<AiSourceResponse> sources, String failureMessage,
                                      Long retryMessageId) {
        ChatSession session = sessionId == null ? createSession(userId, question, topK)
                : requireOwnedSession(userId, sessionId);
        if (retryMessageId != null) {
            // 只允许替换当前用户会话里 status=error 的回答，避免借重试删除正常消息。
            int removed = messageMapper.delete(Wrappers.<ChatMessage>lambdaQuery()
                    .eq(ChatMessage::getMessageId, retryMessageId)
                    .eq(ChatMessage::getSessionId, session.getSessionId())
                    .eq(ChatMessage::getRole, ChatMessage.ROLE_ASSISTANT)
                    .eq(ChatMessage::getStatus, ChatMessage.STATUS_ERROR));
            if (removed == 0) {
                throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "重试的回答不存在或已被替换");
            }
        } else {
            long count = countMessages(session.getSessionId());
            if (count + 2 > MAX_MESSAGES_PER_SESSION) {
                throw new BusinessException(ErrorCode.PARAM_INVALID,
                        "该会话消息数已达上限（最多 " + MAX_MESSAGES_PER_SESSION + " 条），请新建会话");
            }
        }

        LocalDateTime now = LocalDateTime.now();
        insertMessage(session.getSessionId(), ChatMessage.ROLE_USER, question, null,
                ChatMessage.STATUS_DONE, now);
        ChatMessage assistant = new ChatMessage();
        assistant.setSessionId(session.getSessionId());
        assistant.setRole(ChatMessage.ROLE_ASSISTANT);
        assistant.setCreatedAt(now);
        if (answer != null) {
            assistant.setContent(truncate(answer, MAX_ANSWER_LENGTH));
            assistant.setSources(toJson(sources == null ? List.of() : sources));
            assistant.setStatus(ChatMessage.STATUS_DONE);
        } else {
            assistant.setContent(truncate(
                    failureMessage == null ? "AI 服务暂时不可用，请稍后重试" : failureMessage, MAX_ERROR_LENGTH));
            assistant.setStatus(ChatMessage.STATUS_ERROR);
        }
        messageMapper.insert(assistant);
        session.setUpdatedAt(now);
        sessionMapper.updateById(session);
        return new RecordedTurn(session.getSessionId(), assistant.getMessageId());
    }

    private ChatSession createSession(Long userId, String question, int topK) {
        long existing = sessionMapper.selectCount(Wrappers.<ChatSession>lambdaQuery()
                .eq(ChatSession::getUserId, userId));
        if (existing >= MAX_SESSIONS_PER_USER) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "会话数量已达上限（最多 " + MAX_SESSIONS_PER_USER + " 个），请删除旧会话");
        }
        ChatSession session = new ChatSession();
        session.setUserId(userId);
        session.setTitle(truncate(question.replaceAll("\\s+", " ").trim(), MAX_TITLE_LENGTH));
        session.setTopK(topK);
        sessionMapper.insert(session);
        return session;
    }

    private ChatSession requireOwnedSession(Long userId, Long sessionId) {
        ChatSession session = sessionId == null ? null : sessionMapper.selectOne(
                Wrappers.<ChatSession>lambdaQuery()
                        .eq(ChatSession::getSessionId, sessionId)
                        .eq(ChatSession::getUserId, userId));
        if (session == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        return session;
    }

    private long countMessages(Long sessionId) {
        Long count = messageMapper.selectCount(Wrappers.<ChatMessage>lambdaQuery()
                .eq(ChatMessage::getSessionId, sessionId));
        return count == null ? 0 : count;
    }

    private void insertMessage(Long sessionId, String role, String content, String sources,
                               String status, LocalDateTime now) {
        ChatMessage message = new ChatMessage();
        message.setSessionId(sessionId);
        message.setRole(role);
        message.setContent(content);
        message.setSources(sources);
        message.setStatus(status);
        message.setCreatedAt(now);
        messageMapper.insert(message);
    }

    private AiChatMessageResponse toMessageResponse(ChatMessage message) {
        return new AiChatMessageResponse(
                message.getMessageId(),
                message.getRole(),
                message.getContent(),
                parseSources(message.getSources()),
                message.getStatus(),
                message.getCreatedAt());
    }

    private String toJson(List<AiSourceResponse> sources) {
        try {
            return objectMapper.writeValueAsString(sources);
        } catch (Exception e) {
            return "[]";
        }
    }

    private List<AiSourceResponse> parseSources(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (!node.isArray()) {
                return List.of();
            }
            return objectMapper.convertValue(node, SOURCE_LIST);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
