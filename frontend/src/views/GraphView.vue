<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Aim } from '@element-plus/icons-vue'
import AppLayout from '@/components/AppLayout.vue'
import PageHeader from '@/components/PageHeader.vue'
import { init, use } from 'echarts/core'
import type { ComposeOption, ECElementEvent, EChartsType } from 'echarts/core'
import { GraphChart } from 'echarts/charts'
import type { GraphSeriesOption } from 'echarts/charts'
import { TooltipComponent } from 'echarts/components'
import type { TooltipComponentOption } from 'echarts/components'
import { SVGRenderer } from 'echarts/renderers'
import { getGraph } from '@/api/graph'
import type { GraphData } from '@/api/graph'
import { isDark } from '@/state/theme'
import { toErrorMessage } from '@/utils/errors'
import {
  buildGraphLinks,
  computeGraphStats,
  describeGraphNode,
  formatGraphTooltip,
} from '@/utils/graph'
import type { GraphTooltipParams } from '@/utils/graph'
import { GRAPH_LAYOUT, computeGraphLayout } from '@/utils/graphLayout'

use([GraphChart, TooltipComponent, SVGRenderer])

type GraphOption = ComposeOption<GraphSeriesOption | TooltipComponentOption>

const router = useRouter()
const loading = ref(true)
const loadError = ref<string | null>(null)
const graph = ref<GraphData>({ nodes: [], edges: [] })
const selectedNoteId = ref<string | null>(null)
const chartContainer = ref<HTMLDivElement | null>(null)
const chart = shallowRef<EChartsType | null>(null)

const nodeCount = computed(() => graph.value.nodes.length)
const edgeCount = computed(() => graph.value.edges.length)
const hasGraph = computed(() => !loading.value && !loadError.value && nodeCount.value > 0)
const subtitle = computed(() =>
  loading.value ? '' : `${nodeCount.value} 篇笔记 · ${edgeCount.value} 条链接`,
)
const stats = computed(() => computeGraphStats(graph.value))
const linkedPercent = computed(() =>
  stats.value.nodeCount > 0
    ? Math.round((stats.value.linkedNodeCount / stats.value.nodeCount) * 100)
    : 0,
)
const selectedNode = computed(() =>
  selectedNoteId.value ? describeGraphNode(graph.value, selectedNoteId.value) : null,
)

/**
 * ECharts paints with plain colour strings, so the `--cn-*` tokens are read
 * from the document when the chart is drawn instead of being duplicated as
 * literals here. An unresolved token leaves the property undefined and ECharts
 * falls back to its own default.
 */
function readToken(name: string): string | undefined {
  if (typeof window === 'undefined') return undefined
  const value = getComputedStyle(document.documentElement).getPropertyValue(name).trim()
  return value || undefined
}

/**
 * Size the bounded layout uses. The canvas element is authoritative once it has
 * been laid out; the fallback only matters for the very first call in jsdom or
 * before the container gets its box.
 */
function currentViewport(): { width: number; height: number } {
  const container = chartContainer.value
  const width = container?.clientWidth || chart.value?.getWidth?.() || 0
  const height = container?.clientHeight || chart.value?.getHeight?.() || 0
  if (width > 0 && height > 0) return { width, height }
  return { width: 960, height: 560 }
}

function buildOption(data: GraphData): GraphOption {
  const degree = new Map<string, number>()
  for (const edge of data.edges) {
    degree.set(edge.sourceNoteId, (degree.get(edge.sourceNoteId) ?? 0) + 1)
    degree.set(edge.targetNoteId, (degree.get(edge.targetNoteId) ?? 0) + 1)
  }

  const symbolSizes = data.nodes.map((node) =>
    Math.min(44, 18 + (degree.get(node.noteId) ?? 0) * 2.5),
  )
  const layout = computeGraphLayout(currentViewport(), symbolSizes)

  const blue = readToken('--cn-blue')
  const purple = readToken('--cn-purple')
  const surface = readToken('--cn-surface')
  const line = readToken('--cn-line')
  const ink = readToken('--cn-ink')
  const inkMuted = readToken('--cn-ink-2')
  const inkFaint = readToken('--cn-ink-3')

  return {
    tooltip: {
      trigger: 'item',
      confine: true,
      // Long titles are truncated in the label; the tooltip must wrap instead of
      // running past the right edge of a phone screen so the full title stays
      // readable. `confine` keeps the wrapped box inside the canvas.
      extraCssText:
        'max-width: min(320px, calc(100vw - 32px)); white-space: normal; overflow-wrap: anywhere;',
      // ECharts 默认是浅色浮层，深色下要跟着 token 走。
      backgroundColor: surface,
      borderColor: line,
      textStyle: { color: ink },
      formatter: (params: unknown) => formatGraphTooltip(params as GraphTooltipParams, data),
    },
    series: [
      {
        type: 'graph',
        // A bounded grid instead of the unbounded force simulation: every node
        // and label stays inside the canvas on every viewport and never drifts.
        layout: 'none',
        roam: true,
        draggable: true,
        // The margins equal the bounding box of the computed node positions, so
        // ECharts maps data coordinates to chart pixels 1:1. Labels extend past
        // that box but stay inside the canvas; resetting roam returns here.
        top: layout.margins.top,
        right: layout.margins.right,
        bottom: layout.margins.bottom,
        left: layout.margins.left,
        zoom: 1,
        label: {
          show: layout.showLabels,
          position: 'bottom',
          distance: GRAPH_LAYOUT.labelGap,
          width: layout.labelWidth > 0 ? layout.labelWidth : undefined,
          overflow: 'truncate',
          ellipsis: '…',
          fontSize: layout.labelFontSize,
          lineHeight: layout.labelLineHeight,
          color: inkMuted,
          formatter: '{b}',
        },
        labelLayout: {
          hideOverlap: true,
        },
        // Direction is fixed by the backend: referencing note -> referenced note.
        edgeSymbol: ['none', 'arrow'],
        edgeSymbolSize: 8,
        lineStyle: {
          color: inkFaint,
          width: 1.4,
          opacity: 0.65,
        },
        itemStyle: {
          color: blue,
          borderColor: surface,
          borderWidth: 1.5,
        },
        emphasis: {
          focus: 'adjacency',
          itemStyle: { color: purple },
          label: { fontWeight: 'bold', color: ink },
          lineStyle: { color: purple, width: 2.5, opacity: 1 },
        },
        data: data.nodes.map((node, index) => {
          const position = layout.nodes[index]
          return {
            id: node.noteId,
            name: node.title,
            x: position?.x ?? 0,
            y: position?.y ?? 0,
            symbolSize: Math.max(4, position?.size ?? 18),
          }
        }),
        links: buildGraphLinks(data.edges),
      },
    ],
  }
}

function noteIdOf(params: ECElementEvent): string | null {
  if (params.dataType !== 'node') return null
  const data = params.data as unknown as { id?: string }
  return data.id ?? null
}

function handleChartClick(params: ECElementEvent) {
  const noteId = noteIdOf(params)
  if (!noteId) return
  selectedNoteId.value = noteId
  router.push({ name: 'home', query: { note: noteId } })
}

// Clicking a node leaves for the note, so the detail card follows the pointer
// instead: hovering a node is the only way to inspect it while staying here.
function handleChartHover(params: ECElementEvent) {
  const noteId = noteIdOf(params)
  if (noteId) selectedNoteId.value = noteId
}

/** Draw (or redraw) the current graph using the latest canvas size and theme. */
function applyChartOption() {
  chart.value?.setOption(buildOption(graph.value), { notMerge: true })
}

/**
 * Reset zoom and pan and recompute the bounded layout for the current canvas.
 * ECharts syncs roam changes back into the series' `center`/`zoom`, so a
 * notMerge setOption restores the initial fitted view.
 */
function fitView() {
  const instance = chart.value
  if (!instance || graph.value.nodes.length === 0) return
  instance.resize()
  applyChartOption()
}

function handleResize() {
  // Recompute cell sizes and label widths for the new canvas instead of only
  // scaling the old layout; this is also the "fit" path after rotating a phone.
  fitView()
}

// 颜色是 setOption 时读 token 得到的，主题切换后必须重画一次（节点 / 连线 / 标签 /
// tooltip 才会跟着换）。`state/theme` 先落 `dark` class 再改响应式状态，所以这里读到的
// 计算样式已经是新的。
watch(isDark, () => {
  applyChartOption()
})

function renderChart() {
  if (!chartContainer.value || chart.value) return
  const instance = init(chartContainer.value, null, { renderer: 'svg' })
  chart.value = instance
  applyChartOption()
  instance.on('click', handleChartClick)
  instance.on('mouseover', handleChartHover)
}

async function loadGraph() {
  loading.value = true
  loadError.value = null
  chart.value?.dispose()
  chart.value = null
  graph.value = { nodes: [], edges: [] }
  selectedNoteId.value = null
  try {
    graph.value = await getGraph()
  } catch (error) {
    const message = toErrorMessage(error, '知识图谱加载失败')
    loadError.value = message
    ElMessage.error(message)
  } finally {
    loading.value = false
  }
  if (graph.value.nodes.length > 0) {
    await nextTick()
    renderChart()
  }
}

onMounted(() => {
  window.addEventListener('resize', handleResize)
  void loadGraph()
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  chart.value?.dispose()
  chart.value = null
})
</script>

<template>
  <AppLayout fluid>
    <div class="graph-workspace">
      <section class="graph-main">
        <div class="graph-head">
          <PageHeader title="知识图谱" :subtitle="subtitle">
            <template #actions>
              <el-button
                link
                type="primary"
                :icon="Aim"
                :disabled="!hasGraph"
                @click="fitView"
              >
                适应视图
              </el-button>
            </template>
          </PageHeader>
        </div>

        <main v-loading="loading" class="graph-body">
          <div v-show="hasGraph" ref="chartContainer" class="graph-canvas" />
          <div v-if="!loading && loadError" class="graph-state">
            <el-empty :description="`知识图谱加载失败：${loadError}`">
              <el-button type="primary" @click="loadGraph">重试</el-button>
            </el-empty>
          </div>
          <div v-else-if="!loading && nodeCount === 0" class="graph-state">
            <el-empty description="暂无笔记，创建笔记并用 [[标题]] 建立链接后即可看到知识图谱" />
          </div>
        </main>
      </section>

      <aside class="graph-side">
        <section>
          <h4>图例</h4>
          <ul class="legend">
            <li><i class="legend-dot" aria-hidden="true"></i>节点大小随引用数变化</li>
            <li><span class="legend-mark">→</span>箭头：引用者 → 被引用者</li>
            <li><span class="legend-mark">⇄</span>双向引用以两条曲线区分</li>
            <li><span class="legend-mark">⌖</span>滚轮缩放、拖动平移，可用“适应视图”复位</li>
          </ul>
        </section>

        <section>
          <h4>图谱统计</h4>
          <div class="stats">
            <div class="stat">
              <span>节点</span>
              <b>{{ stats.nodeCount }}</b>
            </div>
            <div class="stat">
              <span>链接</span>
              <b>{{ stats.edgeCount }}</b>
            </div>
            <div class="stat">
              <span>孤立节点</span>
              <b>{{ stats.isolatedCount }}</b>
            </div>
            <div class="stat">
              <span>最大连通</span>
              <b>{{ stats.largestComponentSize }}</b>
            </div>
          </div>
        </section>

        <section>
          <h4>链接覆盖</h4>
          <div class="goal">
            <div class="goal-head">
              <span>已建立链接</span>
              <b>{{ linkedPercent }}%</b>
            </div>
            <div class="track">
              <i :style="{ width: `${linkedPercent}%` }"></i>
            </div>
          </div>
        </section>

        <section>
          <h4>当前节点</h4>
          <div v-if="selectedNode" class="node-card">
            <b class="node-title">{{ selectedNode.title }}</b>
            <p class="node-meta">
              出链 {{ selectedNode.outgoing.length }} · 反链 {{ selectedNode.incoming.length }}
            </p>
            <div class="node-links">
              <span class="node-links-label">出链</span>
              <span
                v-for="(title, index) in selectedNode.outgoing"
                :key="`out-${index}`"
                class="node-link"
                >{{ title }}</span
              >
              <span v-if="!selectedNode.outgoing.length" class="side-empty">暂无出链</span>
            </div>
            <div class="node-links">
              <span class="node-links-label">反链</span>
              <span
                v-for="(title, index) in selectedNode.incoming"
                :key="`in-${index}`"
                class="node-link"
                >{{ title }}</span
              >
              <span v-if="!selectedNode.incoming.length" class="side-empty">暂无反链</span>
            </div>
          </div>
          <p v-else class="side-empty">把鼠标移到节点上查看引用关系，点击节点打开笔记</p>
        </section>
      </aside>
    </div>
  </AppLayout>
</template>

<style scoped>
.graph-workspace {
  display: grid;
  flex: 1 1 auto;
  grid-template-columns: minmax(0, 1fr) clamp(200px, 22vw, 268px);
  gap: 8px;
  min-height: 0;
  overflow: hidden;
}

.graph-main,
.graph-side {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  background: var(--cn-surface);
  border-radius: var(--cn-r-lg);
  box-shadow: var(--cn-shadow);
}

/* ── 主区：标题 + 画布 ── */
.graph-head {
  flex: 0 0 auto;
  padding: 16px 20px 12px;
}

.graph-body {
  position: relative;
  flex: 1 1 auto;
  min-height: 0;
  margin: 0 20px 20px;
  overflow: hidden;
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-md);
}

.graph-canvas {
  width: 100%;
  height: 100%;
}

.graph-state {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
  align-items: center;
  justify-content: center;
  padding: 24px;
  color: var(--cn-ink-2);
  text-align: center;
}

/* ── 右侧栏：图例 / 统计 / 覆盖 / 当前节点 ── */
.graph-side {
  gap: 18px;
  padding: 16px;
  overflow-y: auto;
  font-size: 12px;
  color: var(--cn-ink-2);
}

.graph-side h4 {
  margin: 0 0 8px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--cn-ink-3);
}

.legend {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 0;
  margin: 0;
  list-style: none;
}

.legend li {
  display: flex;
  gap: 6px;
  align-items: center;
}

.legend-dot {
  flex: 0 0 auto;
  width: 9px;
  height: 9px;
  background: var(--cn-blue);
  border-radius: 50%;
}

.legend-mark {
  color: var(--cn-blue);
  font-weight: 600;
}

.stats {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.stat {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 10px 12px;
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-md);
}

.stat span {
  font-size: 11.5px;
  color: var(--cn-ink-3);
}

.stat b {
  font-size: 18px;
  color: var(--cn-ink);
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

.node-card {
  padding: 12px 14px;
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-md);
}

.node-title {
  display: block;
  font-size: 13px;
  color: var(--cn-ink);
}

.node-meta {
  margin: 6px 0 0;
  color: var(--cn-ink-3);
}

.node-links {
  display: flex;
  flex-direction: column;
  gap: 5px;
  align-items: flex-start;
  margin-top: 10px;
}

.node-links-label {
  font-size: 11px;
  color: var(--cn-ink-3);
}

.node-link {
  color: var(--cn-ink-2);
}

.side-empty {
  margin: 0;
  font-size: 12px;
  color: var(--cn-ink-3);
}

/* 窄屏：与笔记页一致直接隐藏侧栏，画布占满可用高度，内容区不出现内部滚动 */
@media (max-width: 1180px) {
  .graph-workspace {
    grid-template-columns: minmax(0, 1fr);
  }

  .graph-side {
    display: none;
  }
}

@media (max-width: 640px) {
  .graph-head {
    padding: 12px 14px 8px;
  }

  .graph-body {
    margin: 0 14px 14px;
  }
}
</style>
