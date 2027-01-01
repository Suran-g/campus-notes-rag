<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Search, Setting } from '@element-plus/icons-vue'
import AppLayout from '@/components/AppLayout.vue'
import PageHeader from '@/components/PageHeader.vue'
import { searchNotes } from '@/api/rag'
import type { RagSearchResult } from '@/api/rag'
import { toErrorMessage } from '@/utils/errors'
import { formatScore } from '@/utils/score'

const router = useRouter()

const query = ref('')
const topK = ref(5)
const loading = ref(false)
const hasSearched = ref(false)
const errorMessage = ref<string | null>(null)
const results = ref<RagSearchResult[]>([])
// The keyword the current results belong to; highlighting follows the results
// instead of the input, so editing the box does not rewrite what is on screen.
const resultKeyword = ref('')
const minScore = ref(0)

// Ignore responses from superseded searches so slower requests cannot
// overwrite the results of the latest query.
let latestRequest = 0

/* ── 最近搜索：纯客户端，localStorage 记住最近几次查询 ── */

const RECENT_KEY = 'campus_notes_recent_searches'
const RECENT_LIMIT = 8

function readRecentSearches(): string[] {
  try {
    const parsed: unknown = JSON.parse(localStorage.getItem(RECENT_KEY) ?? '[]')
    if (!Array.isArray(parsed)) return []
    return parsed
      .filter((item): item is string => typeof item === 'string' && item.trim().length > 0)
      .slice(0, RECENT_LIMIT)
  } catch {
    // Storage unavailable or the payload is damaged: behave like an empty history.
    return []
  }
}

function writeRecentSearches(list: string[]) {
  try {
    localStorage.setItem(RECENT_KEY, JSON.stringify(list))
  } catch {
    // Failing to remember the history must never break searching.
  }
}

const recentSearches = ref<string[]>(readRecentSearches())

function rememberSearch(keyword: string) {
  const next = [keyword, ...recentSearches.value.filter((item) => item !== keyword)].slice(
    0,
    RECENT_LIMIT,
  )
  recentSearches.value = next
  writeRecentSearches(next)
}

// Refill and search in one step: the entry goes back into the box and the very
// same path as the search button runs, so keyword validation, history and the
// stale-response guard all behave identically. rememberSearch() de-duplicates,
// so re-running a remembered query never stores a second copy of it.
function applyRecentSearch(keyword: string) {
  query.value = keyword
  void runSearch()
}

/* ── 相关度阈值：只在已返回的结果上按 score 过滤，默认 0 表示不过滤 ── */

const visibleResults = computed(() => {
  const threshold = minScore.value
  if (threshold <= 0) return results.value
  // Scores that cannot be compared (formatScore renders them as "-") stay
  // visible so the default behaviour is never narrowed by the slider.
  return results.value.filter((item) => !Number.isFinite(item.score) || item.score >= threshold)
})

const hiddenCount = computed(() => results.value.length - visibleResults.value.length)

const thresholdFill = computed(() => `--threshold-fill: ${minScore.value * 100}%`)

const resultCountText = computed(() =>
  hasSearched.value && !loading.value && !errorMessage.value
    ? `共 ${visibleResults.value.length} 条结果`
    : '',
)

async function runSearch() {
  const keyword = query.value.trim()
  if (!keyword) {
    ElMessage.warning('请输入搜索关键词')
    return
  }
  const requestId = ++latestRequest
  rememberSearch(keyword)
  loading.value = true
  errorMessage.value = null
  try {
    const response = await searchNotes(keyword, topK.value)
    if (requestId !== latestRequest) return
    results.value = response.results
    resultKeyword.value = keyword
    hasSearched.value = true
  } catch (error) {
    if (requestId !== latestRequest) return
    const message = toErrorMessage(error, '语义搜索失败，请稍后重试')
    results.value = []
    resultKeyword.value = ''
    hasSearched.value = true
    errorMessage.value = message
  } finally {
    if (requestId === latestRequest) loading.value = false
  }
}

function handleSearchKeydown(event: KeyboardEvent) {
  // Enter commits an IME candidate while composing; only search after it.
  if (event.isComposing) return
  void runSearch()
}

function openResult(noteId: string) {
  router.push({ name: 'home', query: { note: noteId } })
}

function handleOpenSettings() {
  router.push({ name: 'settings' })
}

/* ── 结果卡片：相关度连续渐变与摘要关键词高亮 ── */

// Gradient anchors calibrated against the relevance scores actually observed in
// real queries (0.39 – 0.68): the former fixed tiers at 0.8 / 0.6 never matched
// that data, so the colour now follows the score continuously across this
// range and is clamped outside it.
const SCORE_RED_AT = 0.35
const SCORE_AMBER_AT = 0.525
const SCORE_GREEN_AT = 0.7

// One decimal keeps the generated custom property readable; the colour stays
// continuous across the whole range.
function toPercent(ratio: number): number {
  return Math.round(ratio * 1000) / 10
}

// The tag derives both its text and its background from --score-color, so only
// this one value changes per result. The colour is interpolated between tokens
// with color-mix(); no colour literal is written here.
function scoreStyle(score: number): string {
  // A score that cannot be compared (formatScore renders it as "-") stays
  // neutral instead of being pushed to one end of the gradient.
  if (!Number.isFinite(score)) return '--score-color: var(--cn-ink-3)'
  const clamped = Math.min(Math.max(score, SCORE_RED_AT), SCORE_GREEN_AT)
  if (clamped <= SCORE_AMBER_AT) {
    const percent = toPercent((clamped - SCORE_RED_AT) / (SCORE_AMBER_AT - SCORE_RED_AT))
    return `--score-color: color-mix(in srgb, var(--cn-amber) ${percent}%, var(--cn-red))`
  }
  const percent = toPercent((clamped - SCORE_AMBER_AT) / (SCORE_GREEN_AT - SCORE_AMBER_AT))
  return `--score-color: color-mix(in srgb, var(--cn-green) ${percent}%, var(--cn-amber))`
}

interface SnippetSegment {
  text: string
  hit: boolean
}

function escapeRegExp(value: string): string {
  return value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}

const highlightTerms = computed(() => {
  const terms = resultKeyword.value.trim().split(/\s+/).filter(Boolean)
  return [...new Set(terms)].sort((a, b) => b.length - a.length)
})

// Segments instead of v-html: the snippet is rendered as text nodes plus
// <mark>, so note content can never be interpreted as markup.
function snippetSegments(content: string): SnippetSegment[] {
  const terms = highlightTerms.value
  if (!content || terms.length === 0) return [{ text: content, hit: false }]
  const pattern = new RegExp(`(${terms.map(escapeRegExp).join('|')})`, 'gi')
  return content
    .split(pattern)
    .filter((text) => text.length > 0)
    .map((text) => ({
      text,
      hit: terms.some((term) => term.toLowerCase() === text.toLowerCase()),
    }))
}
</script>

<template>
  <AppLayout fluid>
    <div class="search-workspace">
      <section class="search-main">
        <div class="search-head">
          <PageHeader title="语义搜索" :subtitle="resultCountText">
            <template #actions>
              <el-button link type="primary" :icon="Setting" @click="handleOpenSettings"
                >设置</el-button
              >
            </template>
          </PageHeader>
        </div>

        <main class="search-body">
          <div class="search-row">
            <el-input
              v-model="query"
              class="query-input"
              size="large"
              placeholder="输入问题或关键词，例如：极限的定义"
              clearable
              @keydown.enter="handleSearchKeydown"
            />
            <el-select v-model="topK" class="topk-select" size="large" aria-label="返回结果数量">
              <el-option :value="3" label="Top 3" />
              <el-option :value="5" label="Top 5" />
              <el-option :value="10" label="Top 10" />
            </el-select>
            <el-button
              class="search-button"
              type="primary"
              size="large"
              :icon="Search"
              :loading="loading"
              @click="runSearch"
            >
              搜索
            </el-button>
          </div>
          <p class="search-tip">基于笔记片段的语义相似度检索，分数越高越相关。</p>

          <section v-loading="loading" class="results-section">
            <div v-if="errorMessage" class="result-state">
              <el-empty :description="`搜索失败：${errorMessage}`">
                <el-button type="primary" @click="runSearch">重试</el-button>
              </el-empty>
            </div>
            <div v-else-if="!hasSearched" class="result-state">
              <el-empty description="输入问题或关键词，开始语义搜索" />
            </div>
            <div v-else-if="results.length === 0" class="result-state">
              <el-empty description="没有找到相关笔记片段，换个说法试试" />
            </div>
            <div v-else-if="visibleResults.length === 0" class="result-state">
              <el-empty description="没有达到当前相关度阈值的结果，调低阈值后再试" />
            </div>
            <div v-else class="result-list">
              <article
                v-for="(item, index) in visibleResults"
                :key="`${item.noteId}-${index}`"
                class="result-card"
                tabindex="0"
                @click="openResult(item.noteId)"
                @keydown.enter.self="openResult(item.noteId)"
              >
                <div class="result-card-header">
                  <span class="result-title">{{ item.title }}</span>
                  <span class="score-tag" :style="scoreStyle(item.score)">
                    相关度 {{ formatScore(item.score) }}
                  </span>
                </div>
                <div v-if="item.heading" class="result-heading">{{ item.heading }}</div>
                <p class="result-snippet">
                  <template
                    v-for="(segment, segmentIndex) in snippetSegments(item.content)"
                    :key="segmentIndex"
                  >
                    <mark v-if="segment.hit">{{ segment.text }}</mark>
                    <template v-else>{{ segment.text }}</template>
                  </template>
                </p>
                <div class="result-footer">
                  <el-button link type="primary" @click.stop="openResult(item.noteId)">
                    打开笔记
                  </el-button>
                </div>
              </article>
            </div>
          </section>
        </main>
      </section>

      <aside class="search-side">
        <section>
          <h4>最近搜索</h4>
          <div v-if="recentSearches.length" class="recent-list">
            <button
              v-for="term in recentSearches"
              :key="term"
              type="button"
              class="recent-item"
              :title="term"
              @click="applyRecentSearch(term)"
            >
              {{ term }}
            </button>
          </div>
          <p v-else class="side-empty">还没有搜索记录</p>
        </section>

        <section>
          <h4>相关度阈值</h4>
          <div class="goal">
            <div class="goal-head">
              <span>最低相关度</span>
              <b>{{ minScore.toFixed(2) }}</b>
            </div>
            <input
              v-model.number="minScore"
              class="threshold-range"
              type="range"
              min="0"
              max="1"
              step="0.05"
              aria-label="最低相关度"
              :style="thresholdFill"
            />
          </div>
          <p class="side-empty">
            {{
              hiddenCount > 0
                ? `已隐藏 ${hiddenCount} 条低于阈值的结果`
                : '只过滤当前结果，不会重新检索'
            }}
          </p>
        </section>
      </aside>
    </div>
  </AppLayout>
</template>

<style scoped>
.search-workspace {
  display: grid;
  flex: 1 1 auto;
  grid-template-columns: minmax(0, 1fr) clamp(200px, 22vw, 268px);
  gap: 8px;
  min-height: 0;
  overflow: hidden;
}

.search-main,
.search-side {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  background: var(--cn-surface);
  border-radius: var(--cn-r-lg);
  box-shadow: var(--cn-shadow);
}

/* ── 主区：标题 + 搜索框 + 结果 ── */
.search-head {
  flex: 0 0 auto;
  padding: 16px 20px 12px;
}

.search-body {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 10px;
  min-height: 0;
  padding: 0 20px 16px;
  overflow: hidden;
}

.search-row {
  display: flex;
  flex: 0 0 auto;
  gap: 8px;
}

.query-input {
  flex: 1 1 auto;
  min-width: 0;
}

.topk-select {
  flex: 0 0 110px;
  width: 110px;
}

.search-button {
  flex: 0 0 auto;
}

.search-tip {
  flex: 0 0 auto;
  margin: 0;
  font-size: 12px;
  color: var(--cn-ink-3);
}

.results-section {
  position: relative;
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
}

.result-state {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 12px;
  align-items: center;
  justify-content: center;
  min-height: 0;
  padding: 24px;
  color: var(--cn-ink-2);
  text-align: center;
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-md);
}

.result-list {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 10px;
  min-height: 0;
  overflow-y: auto;
}

.result-card {
  flex: 0 0 auto;
  padding: 12px 14px;
  cursor: pointer;
  background: var(--cn-surface-2);
  border: 1px solid transparent;
  border-radius: var(--cn-r-md);
  transition: border-color 0.2s ease;
}

.result-card:hover {
  border-color: var(--cn-blue);
}

.result-card:focus-visible {
  outline: 2px solid var(--cn-blue);
  outline-offset: 2px;
}

.result-card-header {
  display: flex;
  gap: 12px;
  align-items: center;
  justify-content: space-between;
}

.result-title {
  overflow: hidden;
  font-size: 14px;
  font-weight: 600;
  color: var(--cn-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.score-tag {
  flex: 0 0 auto;
  padding: 3px 14px;
  font-size: 17px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  color: color-mix(in srgb, var(--score-color, var(--cn-ink-3)) 72%, var(--cn-ink));
  background: color-mix(in srgb, var(--score-color, var(--cn-ink-3)) 12%, var(--cn-surface));
  border-radius: var(--cn-r-pill);
}

.result-heading {
  margin-top: 6px;
  overflow: hidden;
  font-size: 12px;
  color: var(--cn-blue);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.result-snippet {
  display: -webkit-box;
  margin: 6px 0 8px;
  overflow: hidden;
  font-size: 13px;
  line-height: 1.7;
  color: var(--cn-ink-2);
  word-break: break-word;
  white-space: pre-wrap;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 4;
}

.result-snippet mark {
  padding: 0 2px;
  /* 用正文主色而不是继承摘要的次级色：暗色下摘要色在琥珀高亮底上只有 4.43:1 */
  color: var(--cn-ink);
  background: color-mix(in srgb, var(--cn-amber) 22%, transparent);
  border-radius: 4px;
}

.result-footer {
  display: flex;
  justify-content: flex-end;
}

/* ── 右侧栏：最近搜索 / 相关度阈值 ── */
.search-side {
  gap: 18px;
  padding: 16px;
  overflow-y: auto;
  font-size: 12px;
  color: var(--cn-ink-2);
}

.search-side h4 {
  margin: 0 0 8px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--cn-ink-3);
}

.recent-list {
  display: flex;
  flex-direction: column;
  gap: 5px;
  align-items: flex-start;
}

.recent-item {
  max-width: 100%;
  padding: 0;
  overflow: hidden;
  font-size: 12px;
  color: var(--cn-ink-2);
  text-align: left;
  text-overflow: ellipsis;
  white-space: nowrap;
  cursor: pointer;
  background: transparent;
  border: 0;
}

.recent-item:hover {
  color: var(--cn-blue);
}

.side-empty {
  margin: 0;
  font-size: 12px;
  color: var(--cn-ink-3);
}

.goal {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.goal-head {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
}

.goal-head b {
  color: var(--cn-ink);
}

.threshold-range {
  width: 100%;
  height: 7px;
  margin: 0;
  appearance: none;
  cursor: pointer;
  background: linear-gradient(
    to right,
    var(--cn-blue) var(--threshold-fill, 0%),
    var(--cn-track) var(--threshold-fill, 0%)
  );
  border-radius: var(--cn-r-pill);
}

.threshold-range::-webkit-slider-thumb {
  width: 14px;
  height: 14px;
  appearance: none;
  background: var(--cn-surface);
  border: 2px solid var(--cn-blue);
  border-radius: 50%;
}

.threshold-range::-moz-range-thumb {
  width: 14px;
  height: 14px;
  background: var(--cn-surface);
  border: 2px solid var(--cn-blue);
  border-radius: 50%;
}

/* 窄屏：与笔记页、图谱页一致直接隐藏侧栏，主区占满可用高度，内容区不出现内部滚动 */
@media (max-width: 1180px) {
  .search-workspace {
    grid-template-columns: minmax(0, 1fr);
  }

  .search-side {
    display: none;
  }
}

@media (max-width: 640px) {
  .search-head {
    padding: 12px 14px 8px;
  }

  .search-body {
    padding: 0 14px 14px;
  }

  .search-row {
    flex-wrap: wrap;
  }

  .query-input {
    flex: 1 1 100%;
  }

  .topk-select {
    flex: 1 1 auto;
  }
}
</style>
