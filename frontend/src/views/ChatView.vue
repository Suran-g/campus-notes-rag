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

/**
 * Sources cited anywhere in the conversation, for the side panel.
 *
 * The panel only re-lists what the answers already returned: a fragment
 * (note + heading) appears once, the first citation fixes its position and the
 * highest score seen for it wins. Nothing is aggregated or invented here.
 */
const citedSources = computed(() => {
  const byKey = new Map<string, AiChatSource>()
  for (const message of messages.value) {
    if (message.role !== 'assistant') continue
    for (const source of message.sources) {
      const key = JSON.stringify([source.noteId, source.heading ?? ''])
      const known = byKey.get(key)
      // A score that cannot be compared (formatScore renders it as "-") never
      // replaces a comparable one, and never overrides the first entry either.
      if (!known) {
        byKey.set(key, source)
      } else if (Number.isFinite(source.score) && !(source.score <= known.score)) {
        byKey.set(key, source)
      }
    }
  }
  return [...byKey.values()]
})

const sourcesHint = computed(() =>
  messages.value.length === 0 ? '提问后在这里显示引用来源' : '回答还没有标注引用来源',
)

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
    <div class="chat-workspace">
      <section class="chat-main">
        <div class="chat-head">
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

            <div v-if="loading" class="chat-message is-assistant">
              <div class="assistant-bubble loading-bubble">
                <el-icon class="is-loading"><Loading /></el-icon>
                正在检索笔记并生成回答…
              </div>
            </div>
          </section>

          <footer class="chat-composer">
            <el-input
              v-model="question"
              class="question-input"
              type="textarea"
              :autosize="{ minRows: 1, maxRows: 4 }"
              maxlength="1000"
              show-word-limit
              resize="none"
              placeholder="输入问题，Enter 发送，Shift+Enter 换行"
              aria-label="输入问题"
              @keydown.enter="handleComposerEnter"
            />
            <span class="topk-label">检索数量</span>
            <el-select v-model="topK" class="topk-select" aria-label="检索数量">
              <el-option
                v-for="value in TOP_K_OPTIONS"
                :key="value"
                :value="value"
                :label="`Top ${value}`"
              />
            </el-select>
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
          </footer>
        </main>
      </section>

      <aside class="chat-side">
        <section>
          <h4>引用来源</h4>
          <div v-if="citedSources.length" class="side-sources">
            <div
              v-for="(source, index) in citedSources"
              :key="`${source.noteId}-${source.heading ?? ''}-${index}`"
              class="side-source"
            >
              <span class="side-source-title">{{ source.title }}</span>
              <span class="side-source-meta">
                <span v-if="source.heading" class="side-source-heading">{{ source.heading }}</span>
                <span class="side-source-score">相关度 {{ formatScore(source.score) }}</span>
              </span>
            </div>
          </div>
          <p v-else class="side-empty">{{ sourcesHint }}</p>
        </section>

        <section>
          <h4>会话设置</h4>
          <div class="side-card">
            <div class="side-row">
              <span>检索数量</span>
              <b>Top {{ topK }}</b>
            </div>
          </div>
        </section>

        <section>
          <h4>提示</h4>
          <p class="side-empty">回答中的来源标签可以点击，打开对应笔记。</p>
          <p class="side-empty">Enter 发送，Shift+Enter 换行。</p>
        </section>
      </aside>
    </div>
  </AppLayout>
</template>

<style scoped>
.chat-workspace {
  display: grid;
  flex: 1 1 auto;
  grid-template-columns: minmax(0, 1fr) clamp(200px, 22vw, 268px);
  gap: 8px;
  min-height: 0;
  overflow: hidden;
}

.chat-main,
.chat-side {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  background: var(--cn-surface);
  border-radius: var(--cn-r-lg);
  box-shadow: var(--cn-shadow);
}

/* ── 主区：标题 + 消息流 + 输入行 ── */
.chat-head {
  flex: 0 0 auto;
  padding: 16px 20px 12px;
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 4px;
}

.header-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.chat-body {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 12px;
  min-height: 0;
  padding: 0 20px 16px;
  overflow: hidden;
}

/*
 * The stream is the only scrolling box of the page: it takes whatever height
 * the header and the composer leave over. `overflow-x: hidden` keeps wide
 * answer content (code blocks and tables scroll inside the renderer) from
 * turning the stream into a horizontally draggable area.
 */
.chat-messages {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 14px;
  min-height: 0;
  padding: 4px 4px 8px;
  overflow-x: hidden;
  overflow-y: auto;
}

.chat-empty {
  display: flex;
  flex: 1 1 auto;
  align-items: center;
  justify-content: center;
  min-height: 0;
}

.empty-hint {
  margin: 0;
  font-size: 13px;
  line-height: 1.8;
  color: var(--cn-ink-3);
  text-align: center;
}

.chat-message {
  display: flex;
  flex: 0 0 auto;
  flex-direction: column;
  min-width: 0;
}

.chat-message.is-user {
  align-items: flex-end;
}

.chat-message.is-assistant {
  align-items: flex-start;
}

.user-bubble {
  max-width: 62%;
  padding: 10px 14px;
  font-size: 13.5px;
  line-height: 1.7;
  color: var(--cn-surface);
  word-break: break-word;
  white-space: pre-wrap;
  background: var(--cn-grad);
  border-radius: 18px 18px 6px 18px;
}

.assistant-bubble {
  max-width: 78%;
  min-width: 0;
  padding: 12px 16px;
  background: var(--cn-surface-2);
  border-radius: 18px 18px 18px 6px;
}

.assistant-bubble.is-error {
  background: color-mix(in srgb, var(--cn-red) 8%, var(--cn-surface));
}

/* The answer keeps the renderer's own typography: only the bubble is themed. */
.answer-markdown {
  min-width: 0;
}

.source-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  padding-top: 10px;
  margin-top: 10px;
  border-top: 1px dashed var(--cn-line);
}

.source-label {
  font-size: 12px;
  color: var(--cn-ink-3);
}

.source-chip {
  max-width: 280px;
  cursor: pointer;
  --el-tag-bg-color: var(--cn-purple-soft);
  --el-tag-border-color: transparent;
  --el-tag-text-color: var(--cn-purple);
  border-radius: var(--cn-r-pill);
}

.source-chip:hover {
  --el-tag-border-color: var(--cn-purple);
}

.source-chip:focus-visible {
  outline: 2px solid var(--cn-blue);
  outline-offset: 2px;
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
  color: var(--cn-red);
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
  color: var(--cn-ink-2);
}

.chat-composer {
  display: flex;
  flex: 0 0 auto;
  flex-wrap: wrap;
  gap: 8px;
  align-items: flex-end;
}

.question-input {
  flex: 1 1 240px;
  min-width: 0;
}

.question-input :deep(.el-textarea__inner) {
  min-height: 40px;
  padding: 9px 12px;
  font-size: 14px;
  line-height: 1.6;
  border-radius: var(--cn-r-md);
}

.topk-label {
  flex: 0 0 auto;
  font-size: 12px;
  line-height: 40px;
  color: var(--cn-ink-3);
}

.topk-select {
  flex: 0 0 110px;
  width: 110px;
}

.topk-select :deep(.el-select__wrapper) {
  min-height: 40px;
  border-radius: var(--cn-r-md);
}

.send-button {
  flex: 0 0 auto;
  height: 40px;
  border-radius: var(--cn-r-md);
}

/* ── 右侧栏：引用来源 / 会话设置 / 提示 ── */
.chat-side {
  gap: 18px;
  padding: 16px;
  overflow-y: auto;
  font-size: 12px;
  color: var(--cn-ink-2);
}

.chat-side h4 {
  margin: 0 0 8px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--cn-ink-3);
}

.side-sources {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.side-source {
  display: flex;
  flex: 0 0 auto;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  padding: 8px 10px;
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-md);
}

.side-source-title {
  overflow: hidden;
  font-size: 12px;
  font-weight: 600;
  color: var(--cn-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.side-source-meta {
  display: flex;
  gap: 8px;
  align-items: baseline;
  justify-content: space-between;
  min-width: 0;
}

.side-source-heading {
  overflow: hidden;
  color: var(--cn-blue);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.side-source-score {
  flex: 0 0 auto;
  color: var(--cn-ink-3);
  white-space: nowrap;
}

.side-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 14px;
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-md);
}

.side-row {
  display: flex;
  gap: 8px;
  justify-content: space-between;
}

.side-row b {
  font-weight: 600;
  color: var(--cn-ink);
}

.side-empty {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--cn-ink-3);
}

.side-empty + .side-empty {
  margin-top: 6px;
}

/* 窄屏：与笔记页、图谱页、搜索页一致直接隐藏侧栏，主区占满可用高度 */
@media (max-width: 1180px) {
  .chat-workspace {
    grid-template-columns: minmax(0, 1fr);
  }

  .chat-side {
    display: none;
  }
}

@media (max-width: 640px) {
  .chat-head {
    padding: 12px 14px 8px;
  }

  .chat-body {
    padding: 0 14px 14px;
  }

  .user-bubble,
  .assistant-bubble {
    max-width: 100%;
  }
}
</style>
