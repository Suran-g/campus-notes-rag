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

// Ignore responses from superseded searches so slower requests cannot
// overwrite the results of the latest query.
let latestRequest = 0

const resultCountText = computed(() =>
  hasSearched.value && !loading.value && !errorMessage.value
    ? `共 ${results.value.length} 条结果`
    : '',
)

async function runSearch() {
  const keyword = query.value.trim()
  if (!keyword) {
    ElMessage.warning('请输入搜索关键词')
    return
  }
  const requestId = ++latestRequest
  loading.value = true
  errorMessage.value = null
  try {
    const response = await searchNotes(keyword, topK.value)
    if (requestId !== latestRequest) return
    results.value = response.results
    hasSearched.value = true
  } catch (error) {
    if (requestId !== latestRequest) return
    const message = toErrorMessage(error, '语义搜索失败，请稍后重试')
    results.value = []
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
</script>

<template>
  <AppLayout>
    <div class="page-shell">
      <PageHeader title="语义搜索" :subtitle="resultCountText">
        <template #actions>
          <el-button link type="primary" :icon="Setting" @click="handleOpenSettings"
            >设置</el-button
          >
        </template>
      </PageHeader>

      <main class="search-body">
        <el-card class="search-panel" shadow="never">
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
        </el-card>

        <section v-loading="loading" class="results-section">
          <div v-if="errorMessage" class="result-state page-state is-error">
            <el-empty :description="`搜索失败：${errorMessage}`">
              <el-button type="primary" @click="runSearch">重试</el-button>
            </el-empty>
          </div>
          <div v-else-if="!hasSearched" class="result-state page-state">
            <el-empty description="输入问题或关键词，开始语义搜索" />
          </div>
          <div v-else-if="results.length === 0" class="result-state page-state">
            <el-empty description="没有找到相关笔记片段，换个说法试试" />
          </div>
          <div v-else class="result-list">
            <el-card
              v-for="(item, index) in results"
              :key="`${item.noteId}-${index}`"
              class="result-card"
              shadow="hover"
              tabindex="0"
              @click="openResult(item.noteId)"
              @keydown.enter.self="openResult(item.noteId)"
            >
              <div class="result-card-header">
                <span class="result-title">{{ item.title }}</span>
                <el-tag class="score-tag" type="success" effect="plain">
                  {{ formatScore(item.score) }}
                </el-tag>
              </div>
              <div v-if="item.heading" class="result-heading">{{ item.heading }}</div>
              <p class="result-snippet">{{ item.content }}</p>
              <div class="result-footer">
                <el-button link type="primary" @click.stop="openResult(item.noteId)">
                  打开笔记
                </el-button>
              </div>
            </el-card>
          </div>
        </section>
      </main>
    </div>
  </AppLayout>
</template>

<style scoped>
.search-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.search-panel :deep(.el-card__body) {
  padding: 20px;
}

.search-row {
  display: flex;
  gap: 8px;
}

.query-input {
  flex: 1;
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
  margin: 10px 0 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.results-section {
  position: relative;
  min-height: 260px;
}

.result-state {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 260px;
  background: var(--el-bg-color, #fff);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
}

.result-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.result-card {
  cursor: pointer;
  transition: border-color 0.2s ease;
}

.result-card:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}

.result-card-header {
  display: flex;
  align-items: center;
  gap: 12px;
  justify-content: space-between;
}

.result-title {
  overflow: hidden;
  font-size: 16px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.score-tag {
  flex: 0 0 auto;
  font-variant-numeric: tabular-nums;
}

.result-heading {
  margin-top: 6px;
  overflow: hidden;
  font-size: 12px;
  color: var(--el-color-primary);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.result-snippet {
  display: -webkit-box;
  margin: 8px 0 0;
  overflow: hidden;
  font-size: 13px;
  line-height: 1.7;
  color: var(--el-text-color-regular);
  word-break: break-word;
  white-space: pre-wrap;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 4;
}

.result-footer {
  display: flex;
  justify-content: flex-end;
  margin-top: 4px;
}

@media (max-width: 640px) {
  .search-row {
    flex-wrap: wrap;
  }

  .query-input {
    flex: 1 1 100%;
  }

  .topk-select {
    flex: 1;
  }
}
</style>
