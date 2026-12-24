import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { askAi, deleteChatSession, getChatSession, listChatSessions } from '@/api/ai'
import type { AiChatResponse, AiChatSession } from '@/api/ai'
import { useChatStore } from '@/stores/chat'
import { resetSessionState } from '@/stores/session'

vi.mock('@/api/ai', () => ({
  askAi: vi.fn(),
  listChatSessions: vi.fn(),
  getChatSession: vi.fn(),
  deleteChatSession: vi.fn(),
}))

const source = { noteId: '3', title: '高数', heading: '极限', score: 0.9 }

function done(sessionId: string, answer = '极限是……', assistantMessageId = '2'): AiChatResponse {
  return { sessionId, status: 'done', answer, sources: [source], errorMessage: null, assistantMessageId }
}

function failed(sessionId: string, assistantMessageId = '2'): AiChatResponse {
  return {
    sessionId,
    status: 'error',
    answer: null,
    sources: [],
    errorMessage: 'AI 服务暂时不可用，请稍后重试',
    assistantMessageId,
  }
}

function session(id: string, messages: AiChatSession['messages']): AiChatSession {
  return {
    sessionId: id,
    title: '极限',
    topK: 3,
    messages,
    createdAt: '2026-12-24T09:00:00',
    updatedAt: '2026-12-24T09:00:00',
  }
}

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((res) => {
    resolve = res
  })
  return { promise, resolve }
}

describe('chat store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.resetAllMocks()
    vi.mocked(listChatSessions).mockResolvedValue([])
  })

  it('send appends the question, records a new session and stores the answer', async () => {
    vi.mocked(askAi).mockResolvedValue(done('77'))
    const store = useChatStore()

    await store.send('  极限的定义是什么？ ')

    expect(askAi).toHaveBeenCalledWith('极限的定义是什么？', 5, { sessionId: null, retryMessageId: undefined })
    expect(store.activeSessionId).toBe('77')
    expect(store.messages.map((m) => [m.role, m.content, m.id])).toEqual([
      ['user', '极限的定义是什么？', 'local-1'],
      ['assistant', '极限是……', '2'],
    ])
    expect(store.messages[1]?.sources).toEqual([source])
    expect(store.asking).toBe(false)
    expect(listChatSessions).toHaveBeenCalled()
  })

  it('continues an open session by passing its id', async () => {
    vi.mocked(askAi).mockResolvedValue(done('77', '答', '4'))
    const store = useChatStore()
    store.activeSessionId = '77'
    store.topK = 3

    await store.send('继续')

    expect(askAi).toHaveBeenCalledWith('继续', 3, { sessionId: '77', retryMessageId: undefined })
  })

  it('keeps a recorded failure with its server id and retries by replacing it', async () => {
    vi.mocked(askAi).mockResolvedValueOnce(failed('77', '2')).mockResolvedValueOnce(done('77', '新回答', '4'))
    const store = useChatStore()

    await store.send('问题')
    expect(store.messages[1]).toMatchObject({ status: 'error', id: '2', question: '问题', content: 'AI 服务暂时不可用，请稍后重试' })

    await store.retry(store.messages[1]!)
    expect(askAi).toHaveBeenLastCalledWith('问题', 5, { sessionId: '77', retryMessageId: '2' })
    expect(store.messages.map((m) => [m.status, m.id])).toEqual([
      ['done', 'local-1'],
      ['done', '4'],
    ])
  })

  it('keeps an unrecorded failure in memory and retries by sending the question afresh', async () => {
    vi.mocked(askAi)
      .mockRejectedValueOnce(new Error('AI 问答请求过于频繁，请稍后再试'))
      .mockResolvedValueOnce(done('77', '答', '2'))
    const store = useChatStore()

    await store.send('问题')
    expect(store.activeSessionId).toBeNull()
    expect(store.messages[1]).toMatchObject({ status: 'error', id: 'local-2', question: '问题' })

    await store.retry(store.messages[1]!)
    expect(askAi).toHaveBeenLastCalledWith('问题', 5, { sessionId: null, retryMessageId: undefined })
    expect(store.messages.map((m) => [m.role, m.status])).toEqual([
      ['user', 'done'],
      ['assistant', 'done'],
    ])
  })

  it('ignores answers that arrive after the user started a new session', async () => {
    const pending = deferred<AiChatResponse>()
    vi.mocked(askAi).mockReturnValueOnce(pending.promise)
    const store = useChatStore()
    const sending = store.send('问题')

    store.startNewSession()
    pending.resolve(done('77'))
    await sending

    expect(store.activeSessionId).toBeNull()
    expect(store.messages).toEqual([])
  })

  it('openSession restores messages and the question behind failed answers', async () => {
    vi.mocked(getChatSession).mockResolvedValue(
      session('9', [
        { messageId: '1', role: 'user', content: '问题', sources: [], status: 'done', createdAt: '' },
        { messageId: '2', role: 'assistant', content: '失败', sources: [], status: 'error', createdAt: '' },
        { messageId: '3', role: 'assistant', content: '成功', sources: [source], status: 'done', createdAt: '' },
      ]),
    )
    const store = useChatStore()

    await store.openSession('9')

    expect(store.activeSessionId).toBe('9')
    expect(store.topK).toBe(3)
    expect(store.messages.map((m) => [m.id, m.status, m.question])).toEqual([
      ['1', 'done', undefined],
      ['2', 'error', '问题'],
      ['3', 'done', undefined],
    ])
    expect(store.loadingHistory).toBe(false)
  })

  it('ignores a session that loads after a newer one was opened', async () => {
    const slow = deferred<AiChatSession>()
    vi.mocked(getChatSession).mockReturnValueOnce(slow.promise).mockResolvedValueOnce(
      session('10', [
        { messageId: '1', role: 'user', content: '新', sources: [], status: 'done', createdAt: '' },
      ]),
    )
    const store = useChatStore()
    const openingSlow = store.openSession('9')
    await store.openSession('10')
    slow.resolve(
      session('9', [
        { messageId: '5', role: 'user', content: '旧', sources: [], status: 'done', createdAt: '' },
      ]),
    )
    await openingSlow

    expect(store.activeSessionId).toBe('10')
    expect(store.messages.map((m) => m.content)).toEqual(['新'])
  })

  it('deleting the active session clears it locally and remotely', async () => {
    vi.mocked(deleteChatSession).mockResolvedValue({ deleted: true })
    vi.mocked(listChatSessions).mockResolvedValue([
      { sessionId: '9', title: '极限', topK: 5, messageCount: 2, createdAt: '', updatedAt: '' },
      { sessionId: '10', title: '其它', topK: 5, messageCount: 2, createdAt: '', updatedAt: '' },
    ])
    const store = useChatStore()
    await store.loadSessions()
    store.activeSessionId = '9'
    store.messages = [{ id: '1', role: 'user', content: '问题', sources: [], status: 'done' }]

    await store.deleteActiveSession()
    expect(deleteChatSession).toHaveBeenCalledWith('9')
    expect(store.activeSessionId).toBeNull()
    expect(store.messages).toEqual([])
    expect(store.sessions.map((s) => s.sessionId)).toEqual(['10'])

    await store.deleteSession('10')
    expect(store.sessions).toEqual([])
  })

  it('session reset drops every conversation', async () => {
    vi.mocked(askAi).mockResolvedValue(done('77'))
    const store = useChatStore()
    await store.send('问题')

    resetSessionState()

    expect(store.activeSessionId).toBeNull()
    expect(store.messages).toEqual([])
    expect(store.topK).toBe(5)
  })
})
