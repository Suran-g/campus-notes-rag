import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus, { ElMessage } from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import SearchView from '@/views/SearchView.vue'
import { useAuthStore } from '@/stores/auth'
import type { RagSearchResponse, RagSearchResult } from '@/api/rag'

const { searchNotes, push } = vi.hoisted(() => ({
  searchNotes: vi.fn(),
  push: vi.fn(),
}))

vi.mock('@/api/rag', () => ({ searchNotes }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push }) }))

const results: RagSearchResult[] = [
  { noteId: 'n1', title: '极限', heading: '定义', content: 'ε-δ 定义', score: 0.87 },
  { noteId: 'n2', title: '积分', heading: null, content: '牛顿-莱布尼茨公式', score: 0.5 },
]

let pinia: ReturnType<typeof createPinia>

function signIn(userId: string, username: string) {
  const auth = useAuthStore()
  auth.token = `token-${userId}`
  auth.user = { userId, username, role: 'STUDENT' }
}

function mountView() {
  return mount(SearchView, {
    global: {
      plugins: [ElementPlus, pinia],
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

function resultTitles(wrapper: ReturnType<typeof mountView>): string[] {
  return wrapper.findAll('.result-title').map((title) => title.text())
}

function recentItems(wrapper: ReturnType<typeof mountView>): string[] {
  return wrapper.findAll('.recent-item').map((item) => item.text())
}

describe('SearchView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    // The recent-search history lives in localStorage; each case starts clean.
    localStorage.clear()
    pinia = createPinia()
    setActivePinia(pinia)
    signIn('user-a', 'alice')
    searchNotes.mockResolvedValue({ results })
    vi.spyOn(ElMessage, 'warning').mockReturnValue({ close: vi.fn() })
  })

  it('prompts for a keyword and refuses to search without one', async () => {
    const warning = vi.mocked(ElMessage.warning)
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.text()).toContain('输入问题或关键词，开始语义搜索')
    expect(searchNotes).not.toHaveBeenCalled()

    await findButton(wrapper, '搜索').trigger('click')
    await flushPromises()

    expect(warning).toHaveBeenCalledWith('请输入搜索关键词')
    expect(searchNotes).not.toHaveBeenCalled()
  })

  it('lists matching fragments with their score and result count', async () => {
    const wrapper = mountView()
    await flushPromises()

    await wrapper.find('.query-input input').setValue('  极限的定义  ')
    await findButton(wrapper, '搜索').trigger('click')
    await flushPromises()

    expect(searchNotes).toHaveBeenCalledWith('极限的定义', 5)
    expect(wrapper.text()).toContain('共 2 条结果')
    expect(resultTitles(wrapper)).toEqual(['极限', '积分'])
    expect(wrapper.text()).toContain('定义')
    expect(wrapper.text()).toContain('ε-δ 定义')
    expect(wrapper.text()).toContain('0.870')
    expect(wrapper.text()).toContain('0.500')
  })

  it('tells the user when nothing matches', async () => {
    searchNotes.mockResolvedValue({ results: [] })
    const wrapper = mountView()
    await flushPromises()

    await wrapper.find('.query-input input').setValue('不存在的关键词')
    await findButton(wrapper, '搜索').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('没有找到相关笔记片段，换个说法试试')
    expect(wrapper.text()).toContain('共 0 条结果')
    expect(resultTitles(wrapper)).toEqual([])
  })

  it('shows why the search failed and searches again on retry', async () => {
    searchNotes.mockRejectedValueOnce(new Error('向量服务不可用'))
    const wrapper = mountView()
    await flushPromises()

    await wrapper.find('.query-input input').setValue('极限的定义')
    await findButton(wrapper, '搜索').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('搜索失败：向量服务不可用')
    expect(resultTitles(wrapper)).toEqual([])

    await findButton(wrapper, '重试').trigger('click')
    await flushPromises()

    expect(searchNotes).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).not.toContain('搜索失败')
    expect(resultTitles(wrapper)).toEqual(['极限', '积分'])
  })

  it('opens the note behind a result', async () => {
    const wrapper = mountView()
    await flushPromises()

    await wrapper.find('.query-input input').setValue('极限的定义')
    await findButton(wrapper, '搜索').trigger('click')
    await flushPromises()

    const openButtons = wrapper.findAll('button').filter((item) => item.text().includes('打开笔记'))
    expect(openButtons).toHaveLength(2)
    await openButtons[1]!.trigger('click')

    expect(push).toHaveBeenCalledWith({ name: 'home', query: { note: 'n2' } })
  })

  it('ignores a slow earlier search that finishes after a newer one', async () => {
    let resolveFirst!: (value: RagSearchResponse) => void
    searchNotes.mockImplementationOnce(
      () =>
        new Promise<RagSearchResponse>((resolve) => {
          resolveFirst = resolve
        }),
    )
    const wrapper = mountView()
    await flushPromises()

    const input = wrapper.find('.query-input input')
    await input.setValue('旧查询')
    await input.trigger('keydown.enter')
    await input.setValue('新查询')
    await input.trigger('keydown.enter')
    await flushPromises()

    expect(searchNotes).toHaveBeenCalledTimes(2)
    expect(resultTitles(wrapper)).toEqual(['极限', '积分'])

    resolveFirst({
      results: [{ noteId: 'n9', title: '过期结果', heading: null, content: '旧', score: 0.1 }],
    })
    await flushPromises()

    expect(resultTitles(wrapper)).toEqual(['极限', '积分'])
    expect(wrapper.text()).not.toContain('过期结果')
  })

  it('remembers recent searches and searches again when one is clicked', async () => {
    const wrapper = mountView()
    await flushPromises()

    await wrapper.find('.query-input input').setValue('极限的定义')
    await findButton(wrapper, '搜索').trigger('click')
    await flushPromises()
    wrapper.unmount()

    // A fresh visit still shows the history, and clicking an entry puts it back
    // into the box and runs the same search the button would.
    const next = mountView()
    await flushPromises()

    const recent = next.findAll('button').filter((item) => item.text().includes('极限的定义'))
    expect(recent).toHaveLength(1)

    await next.find('.query-input input').setValue('')
    await recent[0]!.trigger('click')
    await flushPromises()

    expect((next.find('.query-input input').element as HTMLInputElement).value).toBe('极限的定义')
    expect(searchNotes).toHaveBeenCalledTimes(2)
    expect(searchNotes).toHaveBeenLastCalledWith('极限的定义', 5)
    expect(resultTitles(next)).toEqual(['极限', '积分'])
    // Re-running a remembered query must not store a second copy of it.
    expect(
      next.findAll('button').filter((item) => item.text().includes('极限的定义')),
    ).toHaveLength(1)
  })

  it('hides results below the relevance threshold without searching again', async () => {
    const wrapper = mountView()
    await flushPromises()

    await wrapper.find('.query-input input').setValue('极限的定义')
    await findButton(wrapper, '搜索').trigger('click')
    await flushPromises()

    expect(resultTitles(wrapper)).toEqual(['极限', '积分'])

    await wrapper.find('input[aria-label="最低相关度"]').setValue('0.8')
    await flushPromises()

    expect(resultTitles(wrapper)).toEqual(['极限'])
    expect(wrapper.text()).toContain('共 1 条结果')
    expect(searchNotes).toHaveBeenCalledTimes(1)
  })

  it('stores recent searches under the signed-in account key', async () => {
    const wrapper = mountView()
    await flushPromises()

    await wrapper.find('.query-input input').setValue('极限')
    await findButton(wrapper, '搜索').trigger('click')
    await flushPromises()

    expect(recentItems(wrapper)).toEqual(['极限'])
    expect(localStorage.getItem('campus_notes_recent_searches:user-a')).toBe(
      JSON.stringify(['极限']),
    )
    // The old unscoped key must not be written anymore.
    expect(localStorage.getItem('campus_notes_recent_searches')).toBeNull()
  })

  it('does not show account A history after logout and sign-in as account B', async () => {
    const first = mountView()
    await flushPromises()
    await first.find('.query-input input').setValue('极限')
    await findButton(first, '搜索').trigger('click')
    await flushPromises()
    expect(recentItems(first)).toEqual(['极限'])
    first.unmount()

    const auth = useAuthStore()
    auth.logout()
    expect(localStorage.getItem('campus_notes_recent_searches:user-a')).toBeNull()

    signIn('user-b', 'bob')
    const second = mountView()
    await flushPromises()

    expect(recentItems(second)).toEqual([])
    expect(second.text()).toContain('还没有搜索记录')
    expect(second.text()).not.toContain('极限')
  })

  it('clears account A history on logout, so signing back in starts empty', async () => {
    const first = mountView()
    await flushPromises()
    await first.find('.query-input input').setValue('极限')
    await findButton(first, '搜索').trigger('click')
    await flushPromises()
    first.unmount()

    const auth = useAuthStore()
    auth.logout()
    signIn('user-a', 'alice')

    const again = mountView()
    await flushPromises()

    expect(recentItems(again)).toEqual([])
    expect(again.text()).toContain('还没有搜索记录')
  })

  it('reloads the history when the signed-in account changes without remounting', async () => {
    const wrapper = mountView()
    await flushPromises()
    await wrapper.find('.query-input input').setValue('极限')
    await findButton(wrapper, '搜索').trigger('click')
    await flushPromises()
    expect(recentItems(wrapper)).toEqual(['极限'])

    useAuthStore().user = { userId: 'user-b', username: 'bob', role: 'STUDENT' }
    await flushPromises()

    expect(recentItems(wrapper)).toEqual([])
    expect(wrapper.text()).toContain('还没有搜索记录')
  })

  it('ignores and removes the legacy unscoped history', async () => {
    localStorage.setItem('campus_notes_recent_searches', JSON.stringify(['旧账号的私密问题']))

    const wrapper = mountView()
    await flushPromises()

    expect(recentItems(wrapper)).toEqual([])
    expect(wrapper.text()).not.toContain('旧账号的私密问题')
    expect(localStorage.getItem('campus_notes_recent_searches')).toBeNull()
  })
})
