import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus, { ElMessage } from 'element-plus'
import SettingsView from '@/views/SettingsView.vue'
import type { RagSettings } from '@/api/rag'

const { getRagSettings, reindexNotes, push } = vi.hoisted(() => ({
  getRagSettings: vi.fn(),
  reindexNotes: vi.fn(),
  push: vi.fn(),
}))

vi.mock('@/api/rag', () => ({ getRagSettings, reindexNotes }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push }) }))

const settings: RagSettings = {
  provider: 'openai-compatible',
  baseUrl: 'https://embed.example.com/v1',
  model: 'text-embedding-3-small',
  dimension: 1536,
  totalNotes: 12,
  indexedNotes: 9,
  pendingNotes: 2,
  processingNotes: 1,
  failedNotes: 0,
}

function mountView() {
  return mount(SettingsView, {
    global: {
      plugins: [ElementPlus],
      stubs: {
        AppLayout: { template: '<div><slot /></div>' },
        AiConfigCard: { template: '<div class="ai-config-card-stub" />' },
      },
    },
  })
}

function findButton(wrapper: ReturnType<typeof mountView>, label: string) {
  const button = wrapper.findAll('button').find((item) => item.text().includes(label))
  if (!button) throw new Error(`button ${label} not found`)
  return button
}

function indexStats(wrapper: ReturnType<typeof mountView>): string[] {
  return wrapper.findAll('.index-stat').map((stat) => stat.text())
}

describe('SettingsView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    getRagSettings.mockResolvedValue(settings)
    reindexNotes.mockResolvedValue({ queued: 3 })
    vi.spyOn(ElMessage, 'success').mockReturnValue({ close: vi.fn() })
    vi.spyOn(ElMessage, 'error').mockReturnValue({ close: vi.fn() })
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('shows the read-only RAG config and index stats after loading', async () => {
    const wrapper = mountView()
    await flushPromises()

    expect(getRagSettings).toHaveBeenCalledTimes(1)
    expect(wrapper.text()).toContain('配置分为在线可编辑（AI）与只读（RAG / 索引）两部分')
    expect(wrapper.text()).toContain('只读')
    expect(wrapper.text()).toContain('openai-compatible')
    expect(wrapper.text()).toContain('https://embed.example.com/v1')
    expect(wrapper.text()).toContain('text-embedding-3-small')
    expect(wrapper.text()).toContain('1536 维')
    expect(indexStats(wrapper)).toEqual(['笔记总数12', '已索引9', '待处理2', '处理中1', '失败0'])
  })

  it('hides the service address when the backend masks it', async () => {
    getRagSettings.mockResolvedValue({ ...settings, baseUrl: '' })
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.text()).toContain('已配置（地址仅管理员可见）')
    expect(wrapper.text()).not.toContain('embed.example.com')
  })

  it('shows the load failure and reloads on retry', async () => {
    getRagSettings.mockRejectedValueOnce(new Error('设置服务不可用'))
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.text()).toContain('设置加载失败：设置服务不可用')
    expect(ElMessage.error).toHaveBeenCalledWith('设置服务不可用')
    expect(indexStats(wrapper)).toEqual([])

    await findButton(wrapper, '重试').trigger('click')
    await flushPromises()

    expect(getRagSettings).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).not.toContain('设置加载失败')
    expect(indexStats(wrapper)).toEqual(['笔记总数12', '已索引9', '待处理2', '处理中1', '失败0'])
  })

  it('refreshes the index stats on demand and keeps the last stats when refreshing fails', async () => {
    const wrapper = mountView()
    await flushPromises()

    getRagSettings.mockResolvedValueOnce({
      ...settings,
      indexedNotes: 11,
      pendingNotes: 1,
      processingNotes: 0,
    })
    await findButton(wrapper, '刷新').trigger('click')
    await flushPromises()

    expect(getRagSettings).toHaveBeenCalledTimes(2)
    expect(indexStats(wrapper)).toEqual(['笔记总数12', '已索引11', '待处理1', '处理中0', '失败0'])

    getRagSettings.mockRejectedValueOnce(new Error('刷新失败'))
    await findButton(wrapper, '刷新').trigger('click')
    await flushPromises()

    expect(ElMessage.error).toHaveBeenCalledWith('刷新失败')
    expect(indexStats(wrapper)).toEqual(['笔记总数12', '已索引11', '待处理1', '处理中0', '失败0'])
  })

  it('queues a full reindex and refreshes the stats afterwards', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    const wrapper = mountView()
    await flushPromises()

    await findButton(wrapper, '重建全部索引').trigger('click')
    await flushPromises()

    expect(reindexNotes).toHaveBeenCalledTimes(1)
    expect(ElMessage.success).toHaveBeenCalledWith('已加入重建队列：3 篇笔记')
    expect(wrapper.text()).toContain('已加入队列：3 篇笔记')
    expect(getRagSettings).toHaveBeenCalledTimes(1)

    await vi.advanceTimersByTimeAsync(1500)
    await flushPromises()

    expect(getRagSettings).toHaveBeenCalledTimes(2)
  })

  it('reports a failed reindex without queueing anything', async () => {
    reindexNotes.mockRejectedValue(new Error('重建队列不可用'))
    const wrapper = mountView()
    await flushPromises()

    await findButton(wrapper, '重建全部索引').trigger('click')
    await flushPromises()

    expect(reindexNotes).toHaveBeenCalledTimes(1)
    expect(ElMessage.error).toHaveBeenCalledWith('重建队列不可用')
    expect(ElMessage.success).not.toHaveBeenCalled()
    expect(wrapper.text()).not.toContain('已加入队列')
  })
})
