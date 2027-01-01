import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import ElementPlus, { ElMessageBox } from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import AppLayout from '@/components/AppLayout.vue'
import { useAuthStore } from '@/stores/auth'
import { useNotesStore } from '@/stores/notes'
import { workspace } from '@/state/workspace'
import { THEME_STORAGE_KEY, initTheme } from '@/state/theme'
import type { NoteDetail, NoteSummary } from '@/api/notes'

const push = vi.hoisted(() => vi.fn())
const routeName = vi.hoisted(() => ({ current: 'graph' }))

vi.mock('vue-router', () => ({
  useRouter: () => ({ push }),
  useRoute: () => ({ name: routeName.current }),
}))

const RouterLinkStub = {
  name: 'RouterLink',
  props: ['to'],
  template: '<a><slot /></a>',
}

const NAV_LABELS = ['笔记', '知识图谱', 'AI 问答', '语义搜索', '资料', '设置', '关于']

const note: NoteDetail = {
  noteId: 'n1',
  title: '极限',
  contentMd: '# 极限',
  folderId: null,
  version: 1,
  indexStatus: 'INDEXED',
  tags: [],
  outgoingLinks: [],
  backlinks: [],
}

const noteSummary: NoteSummary = {
  noteId: 'n1',
  title: '极限',
  folderId: null,
  updatedAt: '2026-01-02T03:04:05',
  version: 1,
}

function mountLayout(pinia: ReturnType<typeof createPinia>) {
  return mount(AppLayout, {
    global: {
      plugins: [pinia, ElementPlus],
      stubs: { RouterLink: RouterLinkStub },
    },
  })
}

function normalize(text: string): string {
  return text.replace(/\s+/g, ' ').trim()
}

// Every wrapper registers a window keydown listener, so they must be torn down
// between tests or a later test would see the shortcut handled by an old shell.
enableAutoUnmount(afterEach)

describe('AppLayout', () => {
  let pinia: ReturnType<typeof createPinia>

  beforeEach(() => {
    vi.clearAllMocks()
    localStorage.clear()
    workspace.trail = []
    workspace.dirty = false
    workspace.editorAtTop = true
    routeName.current = 'graph'
    pinia = createPinia()
    setActivePinia(pinia)
    // 主题是模块级状态：每个用例从「未持久化 + 浅色」开始。
    initTheme()
  })

  it('renders every navigation entry in the icon rail and marks the current route', async () => {
    await useAuthStore(pinia).initialize()
    const wrapper = mountLayout(pinia)
    await flushPromises()

    const links = wrapper.find('nav[aria-label="主导航"]').findAll('a')
    expect(links.map((link) => link.attributes('aria-label'))).toEqual(NAV_LABELS)

    const active = links.filter((link) => link.classes().includes('is-active'))
    expect(active.map((link) => link.attributes('aria-label'))).toEqual(['知识图谱'])
  })

  it('shows the current page and the page trail in the breadcrumb', async () => {
    await useAuthStore(pinia).initialize()
    workspace.trail = ['高等数学', '极限']
    const wrapper = mountLayout(pinia)
    await flushPromises()

    const crumbs = wrapper.find('nav[aria-label="面包屑"]')
    expect(normalize(crumbs.text())).toContain('知识图谱')
    expect(normalize(crumbs.text())).toContain('高等数学')
    expect(crumbs.find('b').text()).toBe('极限')
  })

  it('offers a command palette entry and handles the ⌘K / Ctrl+K shortcut', async () => {
    await useAuthStore(pinia).initialize()
    const wrapper = mountLayout(pinia)
    await flushPromises()

    expect(wrapper.find('button[aria-label="打开命令面板"]').exists()).toBe(true)

    const shortcut = new KeyboardEvent('keydown', { key: 'k', ctrlKey: true, cancelable: true })
    window.dispatchEvent(shortcut)
    expect(shortcut.defaultPrevented).toBe(true)

    const plainKey = new KeyboardEvent('keydown', { key: 'k', cancelable: true })
    window.dispatchEvent(plainKey)
    expect(plainKey.defaultPrevented).toBe(false)

    wrapper.unmount()
    const afterUnmount = new KeyboardEvent('keydown', { key: 'k', metaKey: true, cancelable: true })
    window.dispatchEvent(afterUnmount)
    expect(afterUnmount.defaultPrevented).toBe(false)
  })

  it('shows the current user and logs out from the header', async () => {
    const auth = useAuthStore(pinia)
    auth.user = { userId: '2', username: 'alice', role: 'STUDENT' }
    const wrapper = mountLayout(pinia)
    await flushPromises()

    const header = wrapper.find('header')
    expect(header.text()).toContain('alice')
    expect(header.text()).toContain('STUDENT')
    expect(header.text()).toContain('A')

    const logout = header.findAll('button').find((button) => button.text() === '退出')
    expect(logout).toBeTruthy()
    await logout!.trigger('click')
    await flushPromises()

    expect(auth.user).toBeNull()
    expect(push).toHaveBeenCalledWith({ name: 'login' })
  })

  it('asks before logging out while the note has unsaved changes', async () => {
    const auth = useAuthStore(pinia)
    auth.user = { userId: '2', username: 'alice', role: 'STUDENT' }
    workspace.dirty = true
    const confirm = vi
      .spyOn(ElMessageBox, 'confirm')
      .mockResolvedValue('confirm' as never)
    const wrapper = mountLayout(pinia)
    await flushPromises()

    const logout = wrapper.find('header').findAll('button').find((button) => button.text() === '退出')
    await logout!.trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalledWith(
      '当前笔记有未保存修改，确定退出登录？',
      '未保存的修改',
      expect.objectContaining({ type: 'warning' }),
    )
    expect(auth.user).toBeNull()
    expect(workspace.dirty).toBe(false)
    expect(push).toHaveBeenCalledWith({ name: 'login' })
    confirm.mockRestore()
  })

  it('stays signed in when the logout confirmation is cancelled', async () => {
    const auth = useAuthStore(pinia)
    auth.user = { userId: '2', username: 'alice', role: 'STUDENT' }
    workspace.dirty = true
    const confirm = vi
      .spyOn(ElMessageBox, 'confirm')
      .mockRejectedValue(new Error('cancel'))
    const wrapper = mountLayout(pinia)
    await flushPromises()

    const logout = wrapper.find('header').findAll('button').find((button) => button.text() === '退出')
    await logout!.trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalled()
    expect(auth.user).not.toBeNull()
    expect(workspace.dirty).toBe(true)
    expect(push).not.toHaveBeenCalled()
    confirm.mockRestore()
  })

  it('guards the page against leaving with unsaved changes', async () => {
    const auth = useAuthStore(pinia)
    auth.user = { userId: '2', username: 'alice', role: 'STUDENT' }
    const wrapper = mountLayout(pinia)
    await flushPromises()
    workspace.dirty = true

    const event = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(event)

    expect(event.defaultPrevented).toBe(true)
    wrapper.unmount()
  })

  it('shows a login entry for anonymous visitors', async () => {
    await useAuthStore(pinia).initialize()
    const wrapper = mountLayout(pinia)
    await flushPromises()

    const buttons = wrapper.find('header').findAll('button')
    expect(buttons.some((button) => button.text() === '登录')).toBe(true)
    expect(buttons.some((button) => button.text() === '退出')).toBe(false)
  })

  it('switches the theme from the header user area', async () => {
    const auth = useAuthStore(pinia)
    auth.user = { userId: '2', username: 'alice', role: 'STUDENT' }
    const wrapper = mountLayout(pinia)
    await flushPromises()

    const toggle = wrapper.find('header .app-user button[aria-label="切换深色模式"]')
    expect(toggle.exists()).toBe(true)
    expect(document.documentElement.classList.contains('dark')).toBe(false)

    await toggle.trigger('click')
    expect(document.documentElement.classList.contains('dark')).toBe(true)
    expect(localStorage.getItem(THEME_STORAGE_KEY)).toBe('dark')

    await toggle.trigger('click')
    expect(document.documentElement.classList.contains('dark')).toBe(false)
    expect(localStorage.getItem(THEME_STORAGE_KEY)).toBe('light')
  })

  it('reflects the editor dirty flag in the status bar', async () => {
    await useAuthStore(pinia).initialize()
    const wrapper = mountLayout(pinia)
    await flushPromises()

    const status = wrapper.find('footer')
    expect(status.text()).toContain('已保存')
    expect(status.text()).not.toContain('未保存')
    expect(status.text()).not.toContain('字数')

    workspace.dirty = true
    await nextTick()
    expect(status.text()).toContain('未保存')
  })

  it('shows word count, update time and index status for the selected note', async () => {
    await useAuthStore(pinia).initialize()
    const notes = useNotesStore(pinia)
    notes.notes = [noteSummary]
    notes.selectedNote = note
    const wrapper = mountLayout(pinia)
    await flushPromises()

    const status = normalize(wrapper.find('footer').text())
    expect(status).toContain('字数 3')
    expect(status).toContain('更新 01-02 03:04')
    expect(status).toContain('索引 已索引')
  })

  it('keeps navigation and the user area reachable through the drawer', async () => {
    const auth = useAuthStore(pinia)
    auth.user = { userId: '2', username: 'alice', role: 'STUDENT' }
    const wrapper = mountLayout(pinia)
    await flushPromises()

    expect(wrapper.find('nav[aria-label="移动端导航"]').exists()).toBe(false)

    await wrapper.find('button[aria-label="打开导航"]').trigger('click')
    await flushPromises()

    const drawerNav = wrapper.find('nav[aria-label="移动端导航"]')
    expect(drawerNav.exists()).toBe(true)
    expect(drawerNav.findAll('a').map((link) => link.text())).toEqual(NAV_LABELS)
    expect(wrapper.findAll('button').some((button) => button.text() === '退出登录')).toBe(true)
  })

  // 悬浮按钮在 640px 以上由样式表隐藏，jsdom 跑不了媒体查询，所以这里只断言它们
  // 存在，并且仍然只是打开现有的命令面板与导航抽屉。
  it('opens the command palette and the drawer from the floating buttons', async () => {
    await useAuthStore(pinia).initialize()
    const wrapper = mountLayout(pinia)
    await flushPromises()

    const floating = wrapper.findAll('button.floating-action')
    expect(floating.map((button) => button.attributes('aria-label'))).toEqual([
      '打开命令面板',
      '打开导航',
    ])

    const [search, nav] = floating
    expect(document.querySelector('[role="dialog"]')).toBeNull()
    await search!.trigger('click')
    await flushPromises()
    expect(document.querySelector('[role="dialog"]')).not.toBeNull()

    await nav!.trigger('click')
    await flushPromises()
    expect(wrapper.find('nav[aria-label="移动端导航"]').exists()).toBe(true)
  })

  // jsdom 没有布局，也不跑媒体查询，所以这里只断言外壳交给样式表的两个钩子：
  // 窄屏据此在笔记页之外丢弃状态栏、在笔记页把它淡出。
  it('keeps the status bar on the notes page and drops it everywhere else on narrow screens', async () => {
    await useAuthStore(pinia).initialize()
    const other = mountLayout(pinia)
    await flushPromises()

    expect(other.find('footer.app-status').classes()).not.toContain('is-notes-page')

    routeName.current = 'home'
    const notesPage = mountLayout(pinia)
    await flushPromises()

    expect(notesPage.find('footer.app-status').classes()).toContain('is-notes-page')
  })

  it('marks the status bar as scrolled away while the editor is below the top', async () => {
    await useAuthStore(pinia).initialize()
    routeName.current = 'home'
    const wrapper = mountLayout(pinia)
    await flushPromises()
    const status = wrapper.find('footer.app-status')

    expect(status.classes()).not.toContain('is-away')

    workspace.editorAtTop = false
    await nextTick()
    expect(status.classes()).toContain('is-away')

    workspace.editorAtTop = true
    await nextTick()
    expect(status.classes()).not.toContain('is-away')
  })
})
