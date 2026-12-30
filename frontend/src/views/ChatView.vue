<script setup lang="ts">
import '@/utils/markdownConfig'
import { computed, nextTick, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Loading, Promotion, Refresh, Search, Setting } from '@element-plus/icons-vue'
import AppLayout from '@/components/AppLayout.vue'
import PageHeader from '@/components/PageHeader.vue'
import { MdPreview } from 'md-editor-v3'
import 'md-editor-v3/lib/style.css'
import { askAi } from '@/api/ai'
import type { AiChatSource } from '@/api/ai'
import { toErrorMessage } from '@/utils/errors'
import { sanitizeAiHtml } from '@/utils/markdown'
import { formatScore } from '@/utils/score'

interface ChatMessage {
  id: number
  role: 'user' | 'assistant'
  content: string
  sources: AiChatSource[]
  status: 'done' | 'error'
  /** Original question kept on failed answers so the user can retry. */
  question?: string
}

const TOP_K_OPTIONS = [3, 5, 10]

const router = useRouter()

const messages = ref<ChatMessage[]>([])
const question = ref('')
const topK = ref(5)
const loading = ref(false)
const messagesEl = ref<HTMLElement | null>(null)

let nextMessageId = 1

const canSend = computed(() => !loading.value && question.value.trim().length > 0)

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

async function askQuestion(questionText: string) {
  loading.value = true
  await scrollToBottom()
  try {
    const response = await askAi(questionText, topK.value)
    const answer = response.answer?.trim()
    if (!answer) throw new Error('AI 未返回内容，请稍后重试')
    messages.value.push({
      id: nextMessageId++,
      role: 'assistant',
      content: answer,
      sources: response.sources ?? [],
      status: 'done',
    })
  } catch (error) {
    messages.value.push({
      id: nextMessageId++,
      role: 'assistant',
      content: toErrorMessage(error, '问答失败，请稍后重试'),
      sources: [],
      status: 'error',
      question: questionText,
    })
  } finally {
    loading.value = false
    await scrollToBottom()
  }
}

async function handleSend() {
  if (loading.value) return
  const questionText = question.value.trim()
  if (!questionText) {
    ElMessage.warning('请输入问题')
    return
  }
  messages.value.push({
    id: nextMessageId++,
    role: 'user',
    content: questionText,
    sources: [],
    status: 'done',
  })
  question.value = ''
  await scrollToBottom()
  await askQuestion(questionText)
}

function handleComposerEnter(event: KeyboardEvent) {
  // Enter commits an IME candidate while composing; only send after it.
  if (event.isComposing) return
  if (event.shiftKey) return
  event.preventDefault()
  void handleSend()
}

async function handleRetry(message: ChatMessage) {
  if (loading.value || !message.question) return
  const index = messages.value.findIndex((item) => item.id === message.id)
  if (index !== -1) messages.value.splice(index, 1)
  await askQuestion(message.question)
}

async function handleClear() {
  if (loading.value || messages.value.length === 0) return
  try {
    await ElMessageBox.confirm('清空后无法恢复，确定清空当前对话？', '清空对话', {
      confirmButtonText: '清空',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  messages.value = []
  question.value = ''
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
</script>

<template>
  <AppLayout fluid>
    <div class="chat-page">
      <div class="fluid-page-header">
        <PageHeader title="AI 问答">
          <template #actions>
            <div class="header-actions">
              <el-button link type="primary" :icon="Search" @click="handleOpenSearch">
                语义搜索
              </el-button>
              <el-button link type="primary" :icon="Setting" @click="handleOpenSettings"
                >设置</el-button
              >
              <el-button
                link
                type="danger"
                :icon="Delete"
                :disabled="messages.length === 0 || loading"
                @click="handleClear"
              >
                清空对话
              </el-button>
            </div>
          </template>
        </PageHeader>
      </div>

      <main class="chat-body">
        <section ref="messagesEl" class="chat-messages" aria-live="polite">
          <div v-if="messages.length === 0 && !loading" class="chat-empty">
            <el-empty description="基于你的笔记提问，AI 会结合检索结果作答并标注来源">
              <p class="empty-hint">
                例如：“极限的定义是什么？”或“帮我总结高数笔记的重点。”<br />
                Enter 发送，Shift+Enter 换行。
              </p>
            </el-empty>
          </div>

          <div
            v-for="message in messages"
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
                    :disabled="loading"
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

          <div v-if="loading" class="chat-message is-assistant">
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
              <el-select v-model="topK" class="topk-select" aria-label="检索数量">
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
              :loading="loading"
              :disabled="!canSend"
              @click="handleSend"
            >
              发送
            </el-button>
          </div>
        </footer>
      </main>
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
