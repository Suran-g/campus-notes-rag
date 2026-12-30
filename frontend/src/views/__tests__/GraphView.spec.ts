import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus, { ElMessage } from 'element-plus'
import GraphView from '@/views/GraphView.vue'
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

describe('GraphView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    chart = createChart()
    init.mockReturnValue(chart)
    getGraph.mockResolvedValue(graph)
    vi.spyOn(ElMessage, 'error').mockReturnValue({ close: vi.fn() })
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
})
