import { api } from '@/api/http'

export interface AiChatSource {
  noteId: string
  title: string
  heading: string | null
  score: number
}

export interface AiChatResponse {
  /** Session the turn was recorded in; new when the request carried no sessionId. */
  sessionId: string
  /** `error` means the AI call failed; the failed answer is still recorded and retryable. */
  status: 'done' | 'error'
  answer: string | null
  sources: AiChatSource[]
  errorMessage: string | null
  /** Id of the recorded assistant message; pass it as retryMessageId to retry a failed one. */
  assistantMessageId: string
}

export interface AiChatSessionSummary {
  sessionId: string
  title: string
  topK: number
  messageCount: number
  createdAt: string
  updatedAt: string
}

export interface AiChatMessage {
  messageId: string
  role: 'user' | 'assistant'
  content: string
  sources: AiChatSource[]
  status: 'done' | 'error'
  createdAt: string
}

export interface AiChatSession {
  sessionId: string
  title: string
  topK: number
  messages: AiChatMessage[]
  createdAt: string
  updatedAt: string
}

export type AiApiKeySource = 'runtime' | 'environment' | 'none'

export interface AiSettings {
  provider: string
  baseUrl: string
  model: string
  configured: boolean
  /** Fixed mask when a key is configured; never contains the real key. */
  apiKeyMasked: string
  apiKeySource: AiApiKeySource
  runtimeOverride: boolean
  canEdit: boolean
  updatedAt: string | null
}

export interface AiSettingsUpdatePayload {
  provider: string
  baseUrl: string
  model: string
  apiKey?: string
  clearApiKey?: boolean
}

export interface AiSettingsTestPayload {
  provider?: string
  baseUrl?: string
  model?: string
  apiKey?: string
}

export interface AiSettingsTestResponse {
  ok: boolean
}

export interface AiChatTurnOptions {
  /** Append to an existing session; omit to start a new one. */
  sessionId?: string | null
  /** Replace a failed answer (must belong to sessionId) instead of appending. */
  retryMessageId?: string | null
}

export function askAi(
  question: string,
  topK: number,
  options: AiChatTurnOptions = {},
): Promise<AiChatResponse> {
  return api.post<AiChatResponse>('/ai/chat', {
    question,
    topK,
    ...(options.sessionId ? { sessionId: options.sessionId } : {}),
    ...(options.retryMessageId ? { retryMessageId: options.retryMessageId } : {}),
  })
}

export function listChatSessions(): Promise<AiChatSessionSummary[]> {
  return api.get<AiChatSessionSummary[]>('/ai/sessions')
}

export function getChatSession(sessionId: string): Promise<AiChatSession> {
  return api.get<AiChatSession>(`/ai/sessions/${sessionId}`)
}

export function deleteChatSession(sessionId: string): Promise<{ deleted: boolean }> {
  return api.del<{ deleted: boolean }>(`/ai/sessions/${sessionId}`)
}

export function getAiSettings(): Promise<AiSettings> {
  return api.get<AiSettings>('/ai/settings')
}

export function updateAiSettings(payload: AiSettingsUpdatePayload): Promise<AiSettings> {
  return api.patch<AiSettings>('/ai/settings', payload)
}

export function clearAiSettings(): Promise<AiSettings> {
  return api.del<AiSettings>('/ai/settings')
}

export function testAiSettings(payload: AiSettingsTestPayload): Promise<AiSettingsTestResponse> {
  return api.post<AiSettingsTestResponse>('/ai/settings/test', payload)
}
