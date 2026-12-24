import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import {
  askAi,
  deleteChatSession,
  getChatSession,
  listChatSessions,
} from '@/api/ai'
import type { AiChatResponse, AiChatSessionSummary, AiChatSource } from '@/api/ai'
import { registerSessionReset } from '@/stores/session'

export interface ChatMessage {
  /** Server message id once persisted; `local-…` while a turn is only in memory. */
  id: string
  role: 'user' | 'assistant'
  content: string
  sources: AiChatSource[]
  status: 'done' | 'error'
  /** Question behind a failed answer, so the UI can retry it. */
  question?: string
}

const DEFAULT_TOP_K = 5

/**
 * AI Q&A state: the list of past sessions plus the one currently open.
 * Conversations are persisted server-side, so switching pages and coming back
 * (or logging in again) restores the session the user was in.
 */
export const useChatStore = defineStore('chat', () => {
  const sessions = ref<AiChatSessionSummary[]>([])
  const activeSessionId = ref<string | null>(null)
  const messages = ref<ChatMessage[]>([])
  const topK = ref(DEFAULT_TOP_K)
  const asking = ref(false)
  const loadingHistory = ref(false)
  const loadingSessions = ref(false)

  const hasMessages = computed(() => messages.value.length > 0)

  let nextLocalId = 1
  let latestOpenRequest = 0
  let latestAskRequest = 0
  let sessionEpoch = 0

  registerSessionReset(() => {
    sessionEpoch += 1
    latestOpenRequest += 1
    latestAskRequest += 1
    sessions.value = []
    activeSessionId.value = null
    messages.value = []
    topK.value = DEFAULT_TOP_K
    asking.value = false
    loadingHistory.value = false
    loadingSessions.value = false
  })

  async function loadSessions() {
    const epoch = sessionEpoch
    loadingSessions.value = true
    try {
      const result = await listChatSessions()
      if (epoch === sessionEpoch) sessions.value = result
    } finally {
      if (epoch === sessionEpoch) loadingSessions.value = false
    }
  }

  function startNewSession() {
    latestOpenRequest += 1
    latestAskRequest += 1
    activeSessionId.value = null
    messages.value = []
    loadingHistory.value = false
  }

  async function openSession(sessionId: string) {
    const epoch = sessionEpoch
    const requestId = ++latestOpenRequest
    latestAskRequest += 1
    loadingHistory.value = true
    try {
      const session = await getChatSession(sessionId)
      if (epoch !== sessionEpoch || requestId !== latestOpenRequest) return
      activeSessionId.value = session.sessionId
      topK.value = session.topK || DEFAULT_TOP_K
      messages.value = session.messages.map((message) => ({
        id: message.messageId,
        role: message.role,
        content: message.content,
        sources: message.sources ?? [],
        status: message.status,
        // A failed answer is retried through the question that preceded it.
        question:
          message.status === 'error'
            ? previousQuestion(session.messages, message.messageId)
            : undefined,
      }))
    } finally {
      if (epoch === sessionEpoch && requestId === latestOpenRequest) loadingHistory.value = false
    }
  }

  async function send(questionText: string) {
    if (asking.value) return
    const text = questionText.trim()
    if (!text) return
    asking.value = true
    try {
      messages.value.push({
        id: `local-${nextLocalId++}`,
        role: 'user',
        content: text,
        sources: [],
        status: 'done',
      })
      await ask(text)
    } finally {
      asking.value = false
    }
  }

  async function retry(message: ChatMessage) {
    if (asking.value || message.status !== 'error' || !message.question) return
    const index = messages.value.findIndex((item) => item.id === message.id)
    if (index === -1) return
    if (isServerId(message.id)) {
      // Recorded failure: the server replaces the failed answer with the new one.
      messages.value.splice(index, 1)
      asking.value = true
      try {
        await ask(message.question, message.id)
      } finally {
        asking.value = false
      }
      return
    }
    // Never reached the server (e.g. rate limited): drop the question bubble as well and send afresh.
    const previous = messages.value[index - 1]
    if (previous?.role === 'user') messages.value.splice(index - 1, 2)
    else messages.value.splice(index, 1)
    await send(message.question)
  }

  /**
   * Sends one question for the open session (creating it when needed). Retry passes the
   * assistantMessageId of the failed answer so the server replaces it instead of appending.
   */
  async function ask(questionText: string, retryMessageId?: string) {
    const epoch = sessionEpoch
    // Answers that arrive after the user switched sessions are dropped.
    const requestId = ++latestAskRequest
    let response: AiChatResponse
    try {
      response = await askAi(questionText, topK.value, {
        sessionId: activeSessionId.value,
        retryMessageId,
      })
    } catch (error) {
      // Not recorded server-side (rate limit, busy, network...): keep it in memory only.
      if (epoch !== sessionEpoch || requestId !== latestAskRequest) return
      messages.value.push({
        id: `local-${nextLocalId++}`,
        role: 'assistant',
        content: error instanceof Error ? error.message : '问答失败，请稍后重试',
        sources: [],
        status: 'error',
        question: questionText,
      })
      return
    }
    if (epoch !== sessionEpoch || requestId !== latestAskRequest) return
    const wasNewSession = activeSessionId.value === null
    activeSessionId.value = response.sessionId
    const failed = response.status === 'error'
    messages.value.push({
      id: response.assistantMessageId,
      role: 'assistant',
      content: failed
        ? response.errorMessage || 'AI 未返回内容，请稍后重试'
        : response.answer?.trim() || 'AI 未返回内容，请稍后重试',
      sources: failed ? [] : response.sources ?? [],
      status: failed ? 'error' : 'done',
      question: failed ? questionText : undefined,
    })
    // The list's titles and order follow the latest turn.
    if (wasNewSession || retryMessageId) void loadSessions()
  }

  /** Deletes the open session server-side and starts a fresh one. */
  async function deleteActiveSession() {
    const sessionId = activeSessionId.value
    startNewSession()
    if (!sessionId) return
    await deleteChatSession(sessionId)
    sessions.value = sessions.value.filter((item) => item.sessionId !== sessionId)
  }

  async function deleteSession(sessionId: string) {
    await deleteChatSession(sessionId)
    sessions.value = sessions.value.filter((item) => item.sessionId !== sessionId)
    if (activeSessionId.value === sessionId) startNewSession()
  }

  return {
    sessions,
    activeSessionId,
    messages,
    topK,
    asking,
    loadingHistory,
    loadingSessions,
    hasMessages,
    loadSessions,
    startNewSession,
    openSession,
    send,
    retry,
    deleteActiveSession,
    deleteSession,
  }
})

/** Persisted ids are numeric strings; `local-*` ids never left this browser. */
function isServerId(id: string): boolean {
  return /^\d+$/.test(id)
}

function previousQuestion(
  messages: { messageId: string; role: string; content: string }[],
  messageId: string,
): string | undefined {
  const index = messages.findIndex((message) => message.messageId === messageId)
  for (let i = index - 1; i >= 0; i -= 1) {
    const candidate = messages[i]
    if (candidate?.role === 'user') return candidate.content
  }
  return undefined
}
