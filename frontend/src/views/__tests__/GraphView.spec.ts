import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus, { ElMessage } from 'element-plus'
import GraphView from '@/views/GraphView.vue'
import { setTheme } from '@/state/theme'
import type { GraphData } from '@/api/graph'

const { getGraph, push, init } = vi.hoisted(() => ({
  getGraph: vi.fn(),
  push: vi.fn(),
  init: vi.fn(),
}))

vi.mock('@/api/graph', () => ({ getGraph }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push }) }))
// The chart itself is drawn by ECharts; the view only has to hand it the data and
// react to node clicks, so a fake instance keeps the assertions on view behaviour.
vi.mock('echarts/core', () => ({ init, use: vi.fn() }))
vi.mock('echarts/charts', () => ({ GraphChart: {} }))
vi.mock('echarts/components', () => ({ TooltipComponent: {} }))
vi.mock('echarts/renderers', () => ({ SVGRenderer: {} }))

const graph: GraphData = {
  nodes: [
    { noteId: 'n1', title: '极限', folderId: null },
    { noteId: 'n2', title: '积分', folderId: null },
  ],
  edges: [{ sourceNoteId: 'n1', targetNoteId: 'n2' }],
}

function createChart() {
  const handlers = new Map<string, (params: unknown) => void>()
  return {
    setOption: vi.fn(),
    on: vi.fn((event: string, handler: (params: unknown) => void) => {
      handlers.set(event, handler)
    }),
    dispose: vi.fn(),
    resize: vi.fn(),
    click(params: unknown) {
      handlers.get('click')?.(params)
    },
    over(params: unknown) {
      handlers.get('mouseover')?.(params)
    },
  }
}

let chart: ReturnType<typeof createChart>

function mountView() {
  return mount(GraphView, {
    global: {
      plugins: [ElementPlus],
      stubs: {
        AppLayout: { template: '<div><slot /></div>' },
      },
    },
  })
}

function findButton(wrapper: ReturnType<typeof mountView>, label: string) {
  const button = wrapper.findAll('button').find((item) => item.text().includes(label))
  if (!button) throw new Error(`button ${label} not found`)
  return button
}

/** Rendered text without the template's indentation, so label/value pairs can be matched. */
function compactText(wrapper: ReturnType<typeof mountView>) {
  return wrapper.text().replace(/\s+/g, '')
}

interface GraphSeriesLike {
  layout: string
  force?: unknown
  roam: boolean
  draggable: boolean
  label: {
    show: boolean
    position: string
    overflow: string
    width?: number
    ellipsis?: string
  }
  data: Array<{ id: string; name: string; x: number; y: number; symbolSize: number }>
  links: unknown[]
}

interface GraphOptionLike {
  series: GraphSeriesLike[]
  tooltip: { formatter: (params: unknown) => string; extraCssText?: string }
}

/** The option handed to the latest setOption call of the fake ECharts instance. */
function lastOption(): GraphOptionLike {
  const calls = chart.setOption.mock.calls
  const call = calls[calls.length - 1]
  if (!call) throw new Error('setOption was not called')
  return call[0] as GraphOptionLike
}

describe('GraphView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    chart = createChart()
    init.mockReturnValue(chart)
    getGraph.mockResolvedValue(graph)
    vi.spyOn(ElMessage, 'error').mockReturnValue({ close: vi.fn() })
    // 主题是模块级状态：每个用例从浅色开始。
    setTheme('light')
  })

  it('waits for the graph before drawing anything', async () => {
    let resolveGraph!: (value: GraphData) => void
    getGraph.mockReturnValue(
      new Promise<GraphData>((resolve) => {
        resolveGraph = resolve
      }),
    )
    const wrapper = mountView()
    await flushPromises()

    expect(init).not.toHaveBeenCalled()
    expect(wrapper.text()).not.toContain('暂无笔记')
    expect(wrapper.text()).not.toContain('知识图谱加载失败')

    resolveGraph(graph)
    await flushPromises()

    expect(init).toHaveBeenCalledTimes(1)
    expect(wrapper.text()).toContain('2 篇笔记 · 1 条链接')
  })

  it('shows the note and link counts with the direction legend', async () => {
    const wrapper = mountView()
    await flushPromises()

    expect(getGraph).toHaveBeenCalledTimes(1)
    expect(wrapper.text()).toContain('2 篇笔记 · 1 条链接')
    expect(wrapper.text()).toContain('箭头：引用者 → 被引用者')
    expect(wrapper.text()).toContain('双向引用以两条曲线区分')
  })

  it('explains how to build a graph when there are no notes', async () => {
    getGraph.mockResolvedValue({ nodes: [], edges: [] })
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.text()).toContain('0 篇笔记 · 0 条链接')
    expect(wrapper.text()).toContain('暂无笔记')
    expect(init).not.toHaveBeenCalled()
    expect(findButton(wrapper, '适应视图').attributes('disabled')).toBeDefined()
  })

  it('shows the load failure and reloads on retry', async () => {
    getGraph.mockRejectedValueOnce(new Error('图谱服务不可用'))
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.text()).toContain('知识图谱加载失败：图谱服务不可用')
    expect(ElMessage.error).toHaveBeenCalledWith('图谱服务不可用')
    expect(init).not.toHaveBeenCalled()

    await findButton(wrapper, '重试').trigger('click')
    await flushPromises()

    expect(getGraph).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).not.toContain('知识图谱加载失败')
    expect(wrapper.text()).toContain('2 篇笔记 · 1 条链接')
  })

  it('opens the note behind a clicked node', async () => {
    mountView()
    await flushPromises()

    chart.click({ dataType: 'node', data: { id: 'n1', name: '极限' } })
    await flushPromises()

    expect(push).toHaveBeenCalledWith({ name: 'home', query: { note: 'n1' } })
  })

  it('does not navigate when a link is clicked', async () => {
    mountView()
    await flushPromises()

    chart.click({ dataType: 'edge', data: { source: 'n1', target: 'n2' } })
    await flushPromises()

    expect(push).not.toHaveBeenCalled()
  })

  it('derives the side panel figures from the payload', async () => {
    getGraph.mockResolvedValue({
      nodes: [
        { noteId: 'n1', title: '极限', folderId: null },
        { noteId: 'n2', title: '积分', folderId: null },
        { noteId: 'n3', title: '孤立', folderId: null },
      ],
      edges: [{ sourceNoteId: 'n1', targetNoteId: 'n2' }],
    })
    const wrapper = mountView()
    await flushPromises()

    const text = compactText(wrapper)
    expect(text).toContain('节点3')
    expect(text).toContain('链接1')
    expect(text).toContain('孤立节点1')
    expect(text).toContain('最大连通2')
    expect(text).toContain('已建立链接67%')
  })

  it('describes the hovered node without leaving the page', async () => {
    const wrapper = mountView()
    await flushPromises()

    expect(compactText(wrapper)).toContain('把鼠标移到节点上')

    chart.over({ dataType: 'node', data: { id: 'n1', name: '极限' } })
    await flushPromises()

    const text = compactText(wrapper)
    expect(text).toContain('极限')
    expect(text).toContain('出链1·反链0')
    expect(text).toContain('积分')
    expect(push).not.toHaveBeenCalled()
  })

  it('keeps the node detail empty when a link is hovered', async () => {
    const wrapper = mountView()
    await flushPromises()

    chart.over({ dataType: 'edge', data: { source: 'n1', target: 'n2' } })
    await flushPromises()

    expect(compactText(wrapper)).toContain('把鼠标移到节点上')
  })

  // 颜色在 setOption 时读 token，所以主题切换后必须重画。
  it('redraws the chart when the theme changes', async () => {
    mountView()
    await flushPromises()
    expect(chart.setOption).toHaveBeenCalledTimes(1)

    setTheme('dark')
    await flushPromises()

    expect(chart.setOption).toHaveBeenCalledTimes(2)
    expect(push).not.toHaveBeenCalled()
  })

  it('lays out nodes in bounds with truncated labels instead of a force layout', async () => {
    const longTitle = '英语作文范文与常用句型汇总及写作模板整理——四级六级考研通用版'
    getGraph.mockResolvedValue({
      nodes: [
        { noteId: 'n1', title: longTitle, folderId: null },
        { noteId: 'n2', title: '高等数学第一章笔记', folderId: null },
        { noteId: 'n3', title: '极限的定义与性质', folderId: null },
        { noteId: 'n4', title: '线性代数复习提纲', folderId: null },
        { noteId: 'n5', title: '大学英语作文范文', folderId: null },
        { noteId: 'n6', title: '概率论与数理统计', folderId: null },
      ],
      edges: [
        { sourceNoteId: 'n1', targetNoteId: 'n2' },
        { sourceNoteId: 'n1', targetNoteId: 'n3' },
        { sourceNoteId: 'n2', targetNoteId: 'n3' },
        { sourceNoteId: 'n3', targetNoteId: 'n2' },
        { sourceNoteId: 'n4', targetNoteId: 'n5' },
        { sourceNoteId: 'n5', targetNoteId: 'n6' },
        { sourceNoteId: 'n6', targetNoteId: 'n4' },
      ],
    })
    mountView()
    await flushPromises()

    const option = lastOption()
    const series = option.series[0]!
    expect(series.layout).toBe('none')
    expect(series.force).toBeUndefined()
    expect(series.roam).toBe(true)
    expect(series.draggable).toBe(true)
    expect(series.label).toMatchObject({ show: true, position: 'bottom', overflow: 'truncate' })
    expect(series.label.width).toBeGreaterThanOrEqual(48)
    expect(series.label.width).toBeLessThanOrEqual(160)
    expect(series.data).toHaveLength(6)
    expect(series.links).toHaveLength(7)

    // jsdom has no layout box, so the view falls back to 960x560; every node
    // must sit inside that canvas rather than at an unbounded force position.
    for (const node of series.data) {
      expect(node.x).toBeGreaterThanOrEqual(0)
      expect(node.x).toBeLessThanOrEqual(960)
      expect(node.y).toBeGreaterThanOrEqual(0)
      expect(node.y).toBeLessThanOrEqual(560)
      expect(node.symbolSize).toBeGreaterThan(0)
    }

    // Long tooltips wrap inside the viewport instead of running off a phone screen.
    expect(option.tooltip.extraCssText).toContain('max-width')
    expect(option.tooltip.extraCssText).toContain('white-space: normal')

    // The label is truncated, but the hover tooltip still shows the full title.
    const tooltip = option.tooltip.formatter({
      dataType: 'node',
      data: { id: 'n1', name: longTitle },
    })
    expect(tooltip).toContain(longTitle)
  })

  it('offers a fit-view action that resizes and redraws the fitted layout', async () => {
    const wrapper = mountView()
    await flushPromises()
    expect(chart.setOption).toHaveBeenCalledTimes(1)

    await findButton(wrapper, '适应视图').trigger('click')
    await flushPromises()

    expect(chart.resize).toHaveBeenCalledTimes(1)
    expect(chart.setOption).toHaveBeenCalledTimes(2)
    expect(chart.setOption.mock.calls[1]![1]).toEqual({ notMerge: true })
    expect(push).not.toHaveBeenCalled()
  })

  it('recomputes the bounded layout after a window resize', async () => {
    mountView()
    await flushPromises()
    expect(chart.setOption).toHaveBeenCalledTimes(1)

    window.dispatchEvent(new Event('resize'))
    await flushPromises()

    expect(chart.resize).toHaveBeenCalledTimes(1)
    expect(chart.setOption).toHaveBeenCalledTimes(2)
    expect(chart.setOption.mock.calls[1]![1]).toEqual({ notMerge: true })
  })
})
