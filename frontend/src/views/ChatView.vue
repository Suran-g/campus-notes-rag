<script setup lang="ts">
import '@/utils/markdownConfig'
import { computed, nextTick, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  ChatDotRound,
  ChatLineRound,
  Delete,
  Loading,
  Promotion,
  Refresh,
  Search,
  Setting,
} from '@element-plus/icons-vue'
import AppLayout from '@/components/AppLayout.vue'
import PageHeader from '@/components/PageHeader.vue'
import { MdPreview } from 'md-editor-v3'
import 'md-editor-v3/lib/style.css'
import { useChatStore } from '@/stores/chat'
import type { ChatMessage } from '@/stores/chat'
import type { AiChatSessionSummary, AiChatSource } from '@/api/ai'
import { sanitizeAiHtml } from '@/utils/markdown'

const TOP_K_OPTIONS = [3, 5, 10]

const router = useRouter()
const chat = useChatStore()

const question = ref('')
const messagesEl = ref<HTMLElement | null>(null)
const historyOpen = ref(false)

const canSend = computed(() => !chat.asking && question.value.trim().length > 0)
// Switching or clearing while an answer is in flight would attribute it to the wrong session.
const canSwitchSession = computed(() => !chat.asking)

function formatTime(value: string): string {
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  return date.toLocaleString('zh-CN', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit' })
}

function formatScore(score: number): string {
  return Number.isFinite(score) ? score.toFixed(3) : '-'
}

function sourceLabel(source: AiChatSource, index: number): string {
  return `[${index + 1}] ${source.title}${source.heading ? ` · ${source.heading}` : ''}`
}

function sourceTooltip(source: AiChatSource, index: number): string {
  return `${sourceLabel(source, index)}（匹配度 ${formatScore(source.score)}）`
}

async function scrollToBottom() {
  await nextTick()
  const el = messagesEl.value
  if (el) el.scrollTop = el.scrollHeight
}

async function handleSend() {
  if (!canSend.value) return
  const questionText = question.value.trim()
  question.value = ''
  await chat.send(questionText)
  await scrollToBottom()
}

function handleComposerEnter(event: KeyboardEvent) {
  // Enter commits an IME candidate while composing; only send after it.
  if (event.isComposing) return
  if (event.shiftKey) return
  event.preventDefault()
  void handleSend()
}

async function handleRetry(message: ChatMessage) {
  await chat.retry(message)
  await scrollToBottom()
}

async function handleClear() {
  if (!canSwitchSession.value || !chat.hasMessages) return
  const deleting = chat.activeSessionId !== null
  try {
    await ElMessageBox.confirm(
      deleting ? '将删除当前会话的全部记录并开始新对话，确定继续？' : '清空后无法恢复，确定清空当前对话？',
      deleting ? '删除当前会话' : '清空对话',
      { confirmButtonText: deleting ? '删除并新建' : '清空', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  question.value = ''
  try {
    await chat.deleteActiveSession()
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '删除会话失败')
  }
}

function handleNewSession() {
  if (!canSwitchSession.value) return
  chat.startNewSession()
  historyOpen.value = false
}

async function handleOpenSession(session: AiChatSessionSummary) {
  if (!canSwitchSession.value) return
  if (session.sessionId === chat.activeSessionId) {
    historyOpen.value = false
    return
  }
  try {
    await chat.openSession(session.sessionId)
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载会话失败')
    return
  }
  historyOpen.value = false
  await scrollToBottom()
}

async function handleDeleteSession(session: AiChatSessionSummary) {
  try {
    await ElMessageBox.confirm(`确定删除会话「${session.title}」？`, '删除会话', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    await chat.deleteSession(session.sessionId)
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '删除会话失败')
  }
}

function openSource(source: AiChatSource) {
  router.push({ name: 'home', query: { note: source.noteId } })
}

function handleOpenSearch() {
  router.push({ name: 'search' })
}

function handleOpenSettings() {
  router.push({ name: 'settings' })
}

onMounted(async () => {
  // Coming back from another page restores the session the user was in.
  void chat.loadSessions()
  if (chat.activeSessionId) await scrollToBottom()
})
</script>

<template>
  <AppLayout fluid>
    <div class="chat-page">
      <div class="fluid-page-header">
        <PageHeader :title="chat.activeSessionId ? 'AI 问答' : '新对话'">
          <template #actions>
            <div class="header-actions">
              <el-button link type="primary" :icon="ChatDotRound" @click="historyOpen = true">
                历史会话
                <span v-if="chat.sessions.length" class="history-count">{{ chat.sessions.length }}</span>
              </el-button>
              <el-button
                link
                type="primary"
                :icon="ChatLineRound"
                :disabled="!canSwitchSession || !chat.activeSessionId"
                @click="handleNewSession"
              >
                新对话
              </el-button>
              <el-button link type="primary" :icon="Search" @click="handleOpenSearch">
                语义搜索
              </el-button>
              <el-button link type="primary" :icon="Setting" @click="handleOpenSettings">
                设置
              </el-button>
              <el-button
                link
                type="danger"
                :icon="Delete"
                :disabled="!chat.hasMessages || !canSwitchSession"
                @click="handleClear"
              >
                {{ chat.activeSessionId ? '删除当前会话' : '清空对话' }}
              </el-button>
            </div>
          </template>
        </PageHeader>
      </div>

      <main class="chat-body">
        <section ref="messagesEl" class="chat-messages" aria-live="polite">
          <div v-if="chat.loadingHistory" class="chat-empty">
            <el-icon class="is-loading history-loading"><Loading /></el-icon>
          </div>

          <div v-else-if="chat.messages.length === 0 && !chat.asking" class="chat-empty">
            <el-empty description="基于你的笔记提问，AI 会结合检索结果作答并标注来源">
              <p class="empty-hint">
                例如：“极限的定义是什么？”或“帮我总结高数笔记的重点。”<br />
                Enter 发送，Shift+Enter 换行。对话会自动保存，可在「历史会话」中继续。
              </p>
            </el-empty>
          </div>

          <div
            v-for="message in chat.messages"
            :key="message.id"
            class="chat-message"
            :class="`is-${message.role}`"
          >
            <div class="message-avatar">{{ message.role === 'user' ? '我' : 'AI' }}</div>
            <div class="message-content">
              <div v-if="message.role === 'user'" class="user-bubble">{{ message.content }}</div>
              <div
                v-else
                class="assistant-bubble"
                :class="{ 'is-error': message.status === 'error' }"
              >
                <template v-if="message.status === 'error'">
                  <p class="error-message">{{ message.content }}</p>
                  <el-button
                    v-if="message.question"
                    class="retry-button"
                    link
                    type="primary"
                    :icon="Refresh"
                    :disabled="chat.asking"
                    @click="handleRetry(message)"
                  >
                    重试
                  </el-button>
                </template>
                <template v-else>
                  <MdPreview
                    :id="`chat-answer-${message.id}`"
                    class="answer-markdown"
                    :model-value="message.content"
                    language="zh-CN"
                    :sanitize="sanitizeAiHtml"
                    :no-echarts="true"
                  />
                  <div v-if="message.sources.length" class="source-row">
                    <span class="source-label">来源</span>
                    <el-tag
                      v-for="(source, index) in message.sources"
                      :key="`${source.noteId}-${index}`"
                      class="source-chip"
                      type="primary"
                      effect="plain"
                      role="button"
                      tabindex="0"
                      :title="sourceTooltip(source, index)"
                      @click="openSource(source)"
                      @keydown.enter="openSource(source)"
                    >
                      {{ sourceLabel(source, index) }}
                    </el-tag>
                  </div>
                </template>
              </div>
            </div>
          </div>

          <div v-if="chat.asking" class="chat-message is-assistant">
            <div class="message-avatar">AI</div>
            <div class="message-content">
              <div class="assistant-bubble loading-bubble">
                <el-icon class="is-loading"><Loading /></el-icon>
                正在检索笔记并生成回答…
              </div>
            </div>
          </div>
        </section>

        <footer class="chat-composer">
          <el-input
            v-model="question"
            class="question-input"
            type="textarea"
            :autosize="{ minRows: 2, maxRows: 4 }"
            maxlength="1000"
            show-word-limit
            resize="none"
            placeholder="输入问题，Enter 发送，Shift+Enter 换行"
            aria-label="输入问题"
            @keydown.enter="handleComposerEnter"
          />
          <div class="composer-footer">
            <div class="composer-settings">
              <span class="topk-label">检索数量</span>
              <el-select v-model="chat.topK" class="topk-select" aria-label="检索数量">
                <el-option
                  v-for="value in TOP_K_OPTIONS"
                  :key="value"
                  :value="value"
                  :label="`Top ${value}`"
                />
              </el-select>
            </div>
            <el-button
              class="send-button"
              type="primary"
              :icon="Promotion"
              :loading="chat.asking"
              :disabled="!canSend"
              @click="handleSend"
            >
              发送
            </el-button>
          </div>
        </footer>
      </main>

      <el-drawer
        v-model="historyOpen"
        class="history-drawer"
        title="历史会话"
        direction="rtl"
        size="min(360px, 90vw)"
      >
        <div class="history-toolbar">
          <el-button type="primary" plain :icon="ChatLineRound" :disabled="!canSwitchSession" @click="handleNewSession">
            新对话
          </el-button>
        </div>
        <div v-if="chat.loadingSessions && chat.sessions.length === 0" class="history-empty">
          <el-icon class="is-loading"><Loading /></el-icon>
        </div>
        <el-empty v-else-if="chat.sessions.length === 0" description="还没有历史会话" :image-size="80" />
        <ul v-else class="history-list">
          <li
            v-for="session in chat.sessions"
            :key="session.sessionId"
            class="history-item"
            :class="{ 'is-active': session.sessionId === chat.activeSessionId }"
          >
            <button
              type="button"
              class="history-main"
              :disabled="!canSwitchSession"
              :title="session.title"
              @click="handleOpenSession(session)"
            >
              <span class="history-title">{{ session.title }}</span>
              <span class="history-meta">
                {{ formatTime(session.updatedAt) }} · {{ session.messageCount }} 条
              </span>
            </button>
            <el-button
              link
              type="danger"
              :icon="Delete"
              :disabled="!canSwitchSession"
              aria-label="删除会话"
              @click.stop="handleDeleteSession(session)"
            />
          </li>
        </ul>
      </el-drawer>
    </div>
  </AppLayout>
</template>

<style scoped>
.chat-page {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
  color: var(--el-text-color-primary);
  background: var(--el-bg-color-page, #f5f7fa);
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-left: auto;
}

.header-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.chat-body {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  width: 100%;
  max-width: 900px;
  min-height: 0;
  padding: 16px 24px 0;
  margin: 0 auto;
  box-sizing: border-box;
}

.chat-messages {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 16px;
  min-height: 0;
  padding: 8px 4px 16px;
  overflow-y: auto;
}

.chat-empty {
  display: flex;
  flex: 1 1 auto;
  align-items: center;
  justify-content: center;
}

.empty-hint {
  margin: 0;
  font-size: 13px;
  line-height: 1.8;
  color: var(--el-text-color-secondary);
  text-align: center;
}

.chat-message {
  display: flex;
  gap: 10px;
  min-width: 0;
}

.chat-message.is-user {
  flex-direction: row-reverse;
}

.message-avatar {
  display: flex;
  flex: 0 0 32px;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  font-size: 12px;
  font-weight: 600;
  border-radius: 50%;
}

.chat-message.is-user .message-avatar {
  color: #fff;
  background: var(--el-color-primary);
}

.chat-message.is-assistant .message-avatar {
  color: var(--el-color-success);
  background: var(--el-color-success-light-9);
}

.message-content {
  display: flex;
  flex-direction: column;
  min-width: 0;
  max-width: min(100%, 720px);
}

.chat-message.is-user .message-content {
  align-items: flex-end;
}

.user-bubble {
  padding: 10px 14px;
  font-size: 14px;
  line-height: 1.7;
  word-break: break-word;
  white-space: pre-wrap;
  background: var(--el-color-primary-light-9);
  border-radius: 12px 2px 12px 12px;
}

.assistant-bubble {
  min-width: 0;
  padding: 12px 16px;
  background: var(--el-bg-color, #fff);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 2px 12px 12px 12px;
}

.assistant-bubble.is-error {
  background: var(--el-color-danger-light-9);
  border-color: var(--el-color-danger-light-5);
}

.answer-markdown {
  font-size: 14px;
}

.answer-markdown :deep(.md-editor-preview-wrapper) {
  padding: 0;
  overflow: visible;
}

.answer-markdown :deep(.md-editor-preview) {
  padding: 0;
  font-size: 14px;
}

.source-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  padding-top: 10px;
  margin-top: 10px;
  border-top: 1px dashed var(--el-border-color-lighter);
}

.source-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.source-chip {
  max-width: 280px;
  cursor: pointer;
}

.source-chip :deep(.el-tag__content) {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.error-message {
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--el-color-danger);
  word-break: break-word;
}

.retry-button {
  margin-top: 6px;
}

.history-count {
  margin-left: 2px;
  font-size: 12px;
  opacity: 0.8;
}

.history-loading {
  font-size: 22px;
  color: var(--el-text-color-secondary);
}

.history-toolbar {
  margin-bottom: 12px;
}

.history-empty {
  display: flex;
  justify-content: center;
  padding: 24px 0;
  color: var(--el-text-color-secondary);
}

.history-list {
  padding: 0;
  margin: 0;
  list-style: none;
}

.history-item {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 4px 4px 4px 0;
  border-radius: 8px;
}

.history-item:hover,
.history-item.is-active {
  background: var(--el-fill-color-light);
}

.history-main {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  padding: 8px 10px;
  font: inherit;
  text-align: left;
  cursor: pointer;
  background: none;
  border: 0;
}

.history-main:disabled {
  cursor: not-allowed;
  opacity: 0.6;
}

.history-title {
  overflow: hidden;
  font-size: 14px;
  color: var(--el-text-color-primary);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.history-meta {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.loading-bubble {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.chat-composer {
  flex: 0 0 auto;
  padding: 12px 0 20px;
}

.question-input :deep(.el-textarea__inner) {
  font-size: 14px;
  line-height: 1.7;
  border-radius: 8px;
}

.composer-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 10px;
}

.composer-settings {
  display: flex;
  align-items: center;
  gap: 8px;
}

.topk-label {
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.topk-select {
  width: 110px;
}

@media (max-width: 640px) {
  .header-actions {
    width: 100%;
    margin-left: 0;
  }

  .chat-body {
    padding: 12px 12px 0;
  }

  .message-avatar {
    display: none;
  }

  .message-content {
    max-width: 100%;
  }
}
</style>
