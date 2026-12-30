<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { InfoFilled, Refresh, Search } from '@element-plus/icons-vue'
import AppLayout from '@/components/AppLayout.vue'
import PageHeader from '@/components/PageHeader.vue'
import { getRagSettings, reindexNotes } from '@/api/rag'
import type { RagSettings } from '@/api/rag'
import AiConfigCard from '@/components/AiConfigCard.vue'
import { toErrorMessage } from '@/utils/errors'

type StatTone = 'default' | 'success' | 'warning' | 'primary' | 'danger'

interface IndexStat {
  key: string
  label: string
  value: number
  tone: StatTone
}

interface IndexGoal {
  key: string
  label: string
  text: string
  percent: number
  tone: 'green' | 'amber' | 'blue' | 'red'
}

const REINDEX_REFRESH_DELAY = 1500

const router = useRouter()

const loading = ref(true)
const refreshing = ref(false)
const reindexing = ref(false)
const loadError = ref<string | null>(null)
const settings = ref<RagSettings | null>(null)
const queuedCount = ref<number | null>(null)

let refreshTimer: ReturnType<typeof setTimeout> | null = null

const indexStats = computed<IndexStat[]>(() => {
  const data = settings.value
  const pending = data?.pendingNotes ?? 0
  const processing = data?.processingNotes ?? 0
  const failed = data?.failedNotes ?? 0
  return [
    { key: 'total', label: '笔记总数', value: data?.totalNotes ?? 0, tone: 'default' },
    { key: 'indexed', label: '已索引', value: data?.indexedNotes ?? 0, tone: 'success' },
    { key: 'pending', label: '待处理', value: pending, tone: pending > 0 ? 'warning' : 'default' },
    {
      key: 'processing',
      label: '处理中',
      value: processing,
      tone: processing > 0 ? 'primary' : 'default',
    },
    { key: 'failed', label: '失败', value: failed, tone: failed > 0 ? 'danger' : 'default' },
  ]
})

function percent(value: number, total: number): number {
  return total > 0 ? Math.round((value / total) * 100) : 0
}

/*
 * The side panel draws the four counters /api/rag/settings returns and nothing
 * else: that response carries no timestamp, so no "last synced" figure is
 * derived from thin air.
 */
const indexGoals = computed<IndexGoal[]>(() => {
  const data = settings.value
  if (!data) return []
  return [
    {
      key: 'indexed',
      label: '已索引',
      text: `${data.indexedNotes} / ${data.totalNotes}`,
      percent: percent(data.indexedNotes, data.totalNotes),
      tone: 'green',
    },
    {
      key: 'pending',
      label: '待处理',
      text: `${data.pendingNotes}`,
      percent: percent(data.pendingNotes, data.totalNotes),
      tone: 'amber',
    },
    {
      key: 'processing',
      label: '处理中',
      text: `${data.processingNotes}`,
      percent: percent(data.processingNotes, data.totalNotes),
      tone: 'blue',
    },
    {
      key: 'failed',
      label: '失败',
      text: `${data.failedNotes}`,
      percent: percent(data.failedNotes, data.totalNotes),
      tone: 'red',
    },
  ]
})

const progressHint = computed(() =>
  loadError.value ? '索引状态加载失败，暂时无法显示进度' : '正在读取索引进度…',
)

async function loadSettings() {
  loading.value = true
  loadError.value = null
  try {
    settings.value = await getRagSettings()
  } catch (error) {
    const message = toErrorMessage(error, '操作失败，请稍后重试')
    loadError.value = message
    ElMessage.error(message)
  } finally {
    loading.value = false
  }
}

async function refreshSettings() {
  refreshing.value = true
  try {
    settings.value = await getRagSettings()
    loadError.value = null
  } catch (error) {
    ElMessage.error(toErrorMessage(error, '操作失败，请稍后重试'))
  } finally {
    refreshing.value = false
  }
}

function scheduleRefresh() {
  if (refreshTimer) clearTimeout(refreshTimer)
  refreshTimer = setTimeout(() => {
    refreshTimer = null
    void refreshSettings()
  }, REINDEX_REFRESH_DELAY)
}

async function handleReindex() {
  reindexing.value = true
  try {
    const { queued } = await reindexNotes()
    queuedCount.value = queued
    ElMessage.success(`已加入重建队列：${queued} 篇笔记`)
    scheduleRefresh()
  } catch (error) {
    ElMessage.error(toErrorMessage(error, '操作失败，请稍后重试'))
  } finally {
    reindexing.value = false
  }
}

function handleOpenSearch() {
  router.push({ name: 'search' })
}

onMounted(() => {
  void loadSettings()
})

onBeforeUnmount(() => {
  if (refreshTimer) {
    clearTimeout(refreshTimer)
    refreshTimer = null
  }
})
</script>

<template>
  <AppLayout fluid>
    <div class="settings-workspace">
      <section class="settings-main">
        <div class="settings-head">
          <PageHeader title="设置">
            <template #actions>
              <el-button link type="primary" :icon="Search" @click="handleOpenSearch">
                语义搜索
              </el-button>
              <el-button
                :icon="Refresh"
                :loading="refreshing"
                :disabled="loading"
                @click="refreshSettings"
              >
                刷新
              </el-button>
              <el-button :loading="reindexing" :disabled="loading" @click="handleReindex">
                重建全部索引
              </el-button>
            </template>
          </PageHeader>
          <p v-if="queuedCount !== null" class="queued-note">
            已加入队列：{{ queuedCount }} 篇笔记，索引状态将稍后自动刷新。
          </p>
        </div>

        <main v-loading="loading" class="settings-body">
          <p class="config-notice">
            <el-icon class="notice-icon"><InfoFilled /></el-icon>
            <span class="notice-text">
              <b>配置分为在线可编辑（AI）与只读（RAG / 索引）两部分</b>
              AI 配置保存后立即生效，无需重启；RAG 与索引配置由后端环境变量统一管理，本页只读展示。
            </span>
          </p>

          <section class="block">
            <div class="block-head">
              <h2 class="block-title">索引状态</h2>
            </div>
            <div v-if="loadError && !settings" class="settings-state">
              <el-empty :description="`设置加载失败：${loadError}`">
                <el-button type="primary" @click="loadSettings">重试</el-button>
              </el-empty>
            </div>
            <div v-else class="index-grid">
              <div v-for="stat in indexStats" :key="stat.key" class="index-stat">
                <span class="index-label">{{ stat.label }}</span>
                <span class="index-value" :class="`is-${stat.tone}`">{{ stat.value }}</span>
              </div>
            </div>
          </section>

          <section class="block">
            <div class="block-head">
              <h2 class="block-title">RAG / 索引配置</h2>
              <span class="tag">只读</span>
            </div>
            <dl class="config-list">
              <div class="config-row">
                <dt>提供方</dt>
                <dd :title="settings?.provider">{{ settings?.provider ?? '—' }}</dd>
              </div>
              <div class="config-row">
                <dt>服务地址</dt>
                <dd :title="settings?.baseUrl">
                  {{ settings ? settings.baseUrl || '已配置（地址仅管理员可见）' : '—' }}
                </dd>
              </div>
              <div class="config-row">
                <dt>模型</dt>
                <dd :title="settings?.model">{{ settings?.model ?? '—' }}</dd>
              </div>
              <div class="config-row">
                <dt>向量维度</dt>
                <dd>{{ settings ? `${settings.dimension} 维` : '—' }}</dd>
              </div>
            </dl>
          </section>

          <AiConfigCard />
        </main>
      </section>

      <aside class="settings-side">
        <section>
          <h4>索引进度</h4>
          <template v-if="indexGoals.length">
            <div v-for="goal in indexGoals" :key="goal.key" class="goal">
              <div class="goal-head">
                <span>{{ goal.label }}</span>
                <b>{{ goal.text }}</b>
              </div>
              <div class="track">
                <i :class="`is-${goal.tone}`" :style="{ width: `${goal.percent}%` }"></i>
              </div>
            </div>
          </template>
          <p v-else class="side-empty">{{ progressHint }}</p>
        </section>

        <section>
          <h4>操作说明</h4>
          <p class="side-note">
            重建会为当前账号的全部非空笔记重新切分并生成向量。索引在后台异步执行，不影响笔记编辑与其他功能。
          </p>
          <p class="side-note">
            在线保存的 AI Key 使用 AES-256-GCM 加密后入库，页面不会回显完整值。
          </p>
        </section>
      </aside>
    </div>
  </AppLayout>
</template>

<style scoped>
.settings-workspace {
  display: grid;
  flex: 1 1 auto;
  grid-template-columns: minmax(0, 1fr) clamp(200px, 22vw, 268px);
  gap: 8px;
  min-height: 0;
  overflow: hidden;
}

.settings-main,
.settings-side {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  background: var(--cn-surface);
  border-radius: var(--cn-r-lg);
  box-shadow: var(--cn-shadow);
}

/* ── 主区：标题 + 提示 + 统计卡 + RAG 配置 + AI 服务商 ── */
.settings-head {
  flex: 0 0 auto;
  padding: 12px 20px 10px;
}

.queued-note {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--cn-ink-3);
}

.settings-body {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 10px;
  min-height: 0;
  padding: 0 20px 12px;
  overflow: hidden;
}

.config-notice {
  display: flex;
  flex: 0 0 auto;
  gap: 8px;
  align-items: flex-start;
  padding: 8px 12px;
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--cn-ink-2);
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-md);
}

.notice-icon {
  flex: 0 0 auto;
  margin-top: 2px;
  color: var(--cn-blue);
}

.notice-text b {
  margin-right: 6px;
  font-weight: 600;
  color: var(--cn-ink);
}

.block {
  display: flex;
  flex: 0 0 auto;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.block-head {
  display: flex;
  gap: 8px;
  align-items: center;
  min-width: 0;
}

.block-title {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--cn-ink);
}

.tag {
  padding: 2px 9px;
  font-size: 11.5px;
  color: var(--cn-ink-2);
  white-space: nowrap;
  background: var(--cn-surface-3);
  border-radius: var(--cn-r-pill);
}

.settings-state {
  display: flex;
  flex: 0 0 auto;
  align-items: center;
  justify-content: center;
  padding: 8px 0;
}

.index-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(104px, 1fr));
  gap: 8px;
}

.index-stat {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 8px 12px;
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-md);
}

.index-label {
  font-size: 11.5px;
  color: var(--cn-ink-3);
}

.index-value {
  font-size: 18px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: var(--cn-ink);
}

/* 数值用 token 混出可读的深色，避免直接铺语义原色 */
.index-value.is-success {
  color: color-mix(in srgb, var(--cn-green) 72%, var(--cn-ink));
}

.index-value.is-warning {
  color: color-mix(in srgb, var(--cn-amber) 72%, var(--cn-ink));
}

.index-value.is-primary {
  color: color-mix(in srgb, var(--cn-blue) 72%, var(--cn-ink));
}

.index-value.is-danger {
  color: color-mix(in srgb, var(--cn-red) 72%, var(--cn-ink));
}

.config-list {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 20px;
  margin: 0;
}

.config-row {
  display: grid;
  grid-template-columns: 76px minmax(0, 1fr);
  gap: 10px;
  align-items: baseline;
  min-width: 0;
  padding: 7px 0;
  font-size: 12.5px;
  border-top: 1px solid var(--cn-line);
}

.config-row dt {
  font-weight: 600;
  color: var(--cn-ink);
}

.config-row dd {
  min-width: 0;
  margin: 0;
  overflow: hidden;
  font-family: var(--cn-mono);
  font-size: 11.5px;
  color: var(--cn-ink-2);
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* ── 右侧栏：索引进度 / 操作说明 ── */
.settings-side {
  gap: 18px;
  padding: 16px;
  overflow-y: auto;
  font-size: 12px;
  color: var(--cn-ink-2);
}

.settings-side h4 {
  margin: 0 0 8px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--cn-ink-3);
}

.goal {
  display: flex;
  flex-direction: column;
  gap: 5px;
  margin-bottom: 10px;
}

.goal-head {
  display: flex;
  gap: 8px;
  justify-content: space-between;
  font-size: 12px;
}

.goal-head b {
  font-weight: 600;
  color: var(--cn-ink);
}

.track {
  height: 7px;
  overflow: hidden;
  background: var(--cn-track);
  border-radius: var(--cn-r-pill);
}

.track i {
  display: block;
  height: 100%;
  background: var(--cn-blue);
  border-radius: var(--cn-r-pill);
}

.track i.is-green {
  background: var(--cn-green);
}

.track i.is-amber {
  background: var(--cn-amber);
}

.track i.is-red {
  background: var(--cn-red);
}

.side-empty {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--cn-ink-3);
}

.side-note {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--cn-ink-3);
}

.side-note + .side-note {
  margin-top: 6px;
}

/* 窄屏：与笔记页、图谱页、搜索页、问答页、资料页一致直接隐藏侧栏 */
@media (max-width: 1180px) {
  .settings-workspace {
    grid-template-columns: minmax(0, 1fr);
  }

  .settings-side {
    display: none;
  }
}

@media (max-width: 640px) {
  .settings-head {
    padding: 12px 14px 8px;
  }

  .settings-body {
    padding: 0 14px 14px;
  }

  .config-list {
    grid-template-columns: minmax(0, 1fr);
  }
}

/*
 * 矮视口兜底：主区内容会超出可用高度且没有滚动条，AI 表单底部的
 * 保存 / 测试连接 / 恢复环境变量配置会变得不可操作，因此只在矮屏允许主区内部滚动。
 * 常规高度下仍然零滚动，外壳与顶栏 / 状态栏依然钉住。
 */
@media (max-height: 700px) {
  .settings-body {
    overflow-y: auto;
  }
}
</style>
