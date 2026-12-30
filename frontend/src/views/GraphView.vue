<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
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
import { toErrorMessage } from '@/utils/errors'
import { buildGraphLinks, formatGraphTooltip } from '@/utils/graph'
import type { GraphTooltipParams } from '@/utils/graph'

use([GraphChart, TooltipComponent, SVGRenderer])

type GraphOption = ComposeOption<GraphSeriesOption | TooltipComponentOption>

const router = useRouter()
const loading = ref(true)
const loadError = ref<string | null>(null)
const graph = ref<GraphData>({ nodes: [], edges: [] })
const chartContainer = ref<HTMLDivElement | null>(null)
const chart = shallowRef<EChartsType | null>(null)

const nodeCount = computed(() => graph.value.nodes.length)
const edgeCount = computed(() => graph.value.edges.length)
const subtitle = computed(() =>
  loading.value ? '' : `${nodeCount.value} 篇笔记 · ${edgeCount.value} 条链接`,
)

function buildOption(data: GraphData): GraphOption {
  const degree = new Map<string, number>()
  for (const edge of data.edges) {
    degree.set(edge.sourceNoteId, (degree.get(edge.sourceNoteId) ?? 0) + 1)
    degree.set(edge.targetNoteId, (degree.get(edge.targetNoteId) ?? 0) + 1)
  }

  return {
    tooltip: {
      trigger: 'item',
      confine: true,
      formatter: (params: unknown) => formatGraphTooltip(params as GraphTooltipParams, data),
    },
    series: [
      {
        type: 'graph',
        layout: 'force',
        roam: true,
        draggable: true,
        top: 56,
        right: 56,
        bottom: 56,
        left: 56,
        label: {
          show: true,
          position: 'right',
          distance: 6,
          fontSize: 11,
          color: '#303133',
          formatter: '{b}',
        },
        labelLayout: {
          hideOverlap: true,
        },
        // Direction is fixed by the backend: referencing note -> referenced note.
        edgeSymbol: ['none', 'arrow'],
        edgeSymbolSize: 8,
        lineStyle: {
          color: '#8c939d',
          width: 1.4,
          opacity: 0.65,
        },
        itemStyle: {
          color: '#409eff',
          borderColor: '#ffffff',
          borderWidth: 1.5,
        },
        emphasis: {
          focus: 'adjacency',
          label: { fontWeight: 'bold' },
          lineStyle: { color: '#409eff', width: 2.5, opacity: 1 },
        },
        force: {
          repulsion: Math.min(5000, 1000 + data.nodes.length * 100),
          edgeLength: [100, 220],
          gravity: 0.03,
          friction: 0.2,
          initLayout: 'circular',
        },
        data: data.nodes.map((node) => ({
          id: node.noteId,
          name: node.title,
          symbolSize: Math.min(44, 18 + (degree.get(node.noteId) ?? 0) * 2.5),
        })),
        links: buildGraphLinks(data.edges),
      },
    ],
  }
}

function handleChartClick(params: ECElementEvent) {
  if (params.dataType !== 'node') return
  const data = params.data as unknown as { id?: string }
  if (!data.id) return
  router.push({ name: 'home', query: { note: data.id } })
}

function handleResize() {
  chart.value?.resize()
}

function renderChart() {
  if (!chartContainer.value || chart.value) return
  const instance = init(chartContainer.value, null, { renderer: 'svg' })
  instance.setOption(buildOption(graph.value))
  instance.on('click', handleChartClick)
  chart.value = instance
}

async function loadGraph() {
  loading.value = true
  loadError.value = null
  chart.value?.dispose()
  chart.value = null
  graph.value = { nodes: [], edges: [] }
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
    <div class="graph-page">
      <div class="fluid-page-header">
        <PageHeader title="知识图谱" :subtitle="subtitle" />
      </div>

      <main v-loading="loading" class="graph-body">
      <div v-if="!loading && !loadError && nodeCount > 0" class="graph-legend">
        <span class="legend-item">
          <span class="legend-arrow">→</span>
          箭头：引用者 → 被引用者
        </span>
        <span class="legend-item">
          <span class="legend-curve">⇄</span>
          双向引用以两条曲线区分
        </span>
      </div>
      <div
        v-show="!loading && !loadError && nodeCount > 0"
        ref="chartContainer"
        class="graph-canvas"
      />
      <div v-if="!loading && loadError" class="graph-state page-state is-error">
        <el-empty :description="`知识图谱加载失败：${loadError}`">
          <el-button type="primary" @click="loadGraph">重试</el-button>
        </el-empty>
      </div>
      <div v-else-if="!loading && nodeCount === 0" class="graph-state page-state">
        <el-empty description="暂无笔记，创建笔记并用 [[标题]] 建立双链后即可看到知识图谱" />
      </div>
      </main>
    </div>
  </AppLayout>
</template>

<style scoped>
.graph-page {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
  background: var(--el-bg-color-page, #f5f7fa);
}

.graph-body {
  position: relative;
  flex: 1 1 auto;
  min-height: 0;
}

.graph-legend {
  position: absolute;
  top: 12px;
  left: 16px;
  z-index: 2;
  display: flex;
  flex-wrap: wrap;
  gap: 6px 16px;
  padding: 6px 12px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  pointer-events: none;
  background: color-mix(in srgb, var(--el-bg-color, #fff) 88%, transparent);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  white-space: nowrap;
}

.legend-arrow,
.legend-curve {
  color: var(--el-color-primary);
  font-weight: 600;
}

.graph-canvas {
  width: 100%;
  height: 100%;
}

.graph-state {
  margin: 16px 24px 24px;
}
</style>
