import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia, type Pinia } from 'pinia'
import CommandPalette from '@/components/CommandPalette.vue'
import { createNote as createNoteApi, getNote, listNotes } from '@/api/notes'
import { useNotesStore } from '@/stores/notes'
import { THEME_STORAGE_KEY, initTheme } from '@/state/theme'
import { workspace } from '@/state/workspace'
import { ElMessageBox } from 'element-plus'
import type { NoteDetail, NoteSummary } from '@/api/notes'

const push = vi.hoisted(() => vi.fn())

vi.mock('vue-router', () => ({
  useRouter: () => ({ push }),
}))

vi.mock('@/api/notes', () => ({
  listNotes: vi.fn(),
  getNote: vi.fn(),
  createNote: vi.fn(),
  updateNote: vi.fn(),
  deleteNote: vi.fn(),
  listFolders: vi.fn(),
  createFolder: vi.fn(),
  listTags: vi.fn(),
  createTag: vi.fn(),
}))

const limitNote: NoteSummary = {
  noteId: 'n1',
  title: '极限与连续',
  folderId: null,
  updatedAt: '2026-01-02T03:04:05',
  version: 1,
}

const integralNote: NoteSummary = {
  noteId: 'n2',
  title: '不定积分',
  folderId: null,
  updatedAt: '2026-01-03T03:04:05',
  version: 1,
}

const createdNote: NoteDetail = {
  noteId: 'n9',
  title: '未命名笔记',
  contentMd: '',
  folderId: null,
  version: 1,
  indexStatus: 'PENDING',
  tags: [],
  outgoingLinks: [],
  backlinks: [],
}

// The palette teleports into <body>, so its DOM is outside the wrapper.
function dialog(): HTMLElement {
  const element = document.querySelector<HTMLElement>('[role="dialog"]')
  if (!element) throw new Error('命令面板没有渲染')
  return element
}

function searchInput(): HTMLInputElement {
  const element = dialog().querySelector('input')
  if (!element) throw new Error('命令面板没有输入框')
  return element
}

function itemTexts(): string[] {
  return [...dialog().querySelectorAll('button')].map((button) => button.textContent ?? '')
}

function type(value: string) {
  const element = searchInput()
  element.value = value
  element.dispatchEvent(new Event('input', { bubbles: true }))
}

function press(key: string, isComposing = false) {
  searchInput().dispatchEvent(
    new KeyboardEvent('keydown', { key, isComposing, bubbles: true, cancelable: true }),
  )
}

function clickItem(fragment: string) {
  const button = [...dialog().querySelectorAll('button')].find((candidate) =>
    (candidate.textContent ?? '').includes(fragment),
  )
  if (!button) throw new Error(`没有找到包含「${fragment}」的条目`)
  button.dispatchEvent(new MouseEvent('click', { bubbles: true }))
}

function mountPalette(pinia: Pinia) {
  return mount(CommandPalette, {
    props: { modelValue: false },
    global: { plugins: [pinia] },
  })
}

function lastCloseEvent(wrapper: ReturnType<typeof mountPalette>) {
  const events = wrapper.emitted('update:modelValue') ?? []
  return events[events.length - 1]
}

async function openPalette(pinia: Pinia) {
  const wrapper = mountPalette(pinia)
  await wrapper.setProps({ modelValue: true })
  await flushPromises()
  return wrapper
}

// Teleported nodes live in <body>, so every wrapper must be torn down or a
// later test would query the panel of an earlier one.
enableAutoUnmount(afterEach)

describe('CommandPalette', () => {
  let pinia: Pinia

  beforeEach(() => {
    vi.clearAllMocks()
    push.mockResolvedValue(undefined)
    vi.mocked(createNoteApi).mockResolvedValue({
      noteId: 'n9',
      version: 1,
      indexStatus: 'PENDING',
      linkWarnings: [],
    })
    vi.mocked(listNotes).mockResolvedValue({ items: [], total: 0, page: 1 })
    vi.mocked(getNote).mockResolvedValue(createdNote)
    pinia = createPinia()
    setActivePinia(pinia)
    useNotesStore(pinia).notes = [limitNote, integralNote]
    workspace.dirty = false
    // 主题是模块级状态：每个用例从「未持久化 + 浅色」开始。
    localStorage.removeItem(THEME_STORAGE_KEY)
    initTheme()
  })

  it('renders nothing until it is opened, then focuses the input', async () => {
    const wrapper = mountPalette(pinia)
    await flushPromises()
    expect(document.querySelector('[role="dialog"]')).toBeNull()

    await wrapper.setProps({ modelValue: true })
    await flushPromises()

    expect(dialog().getAttribute('aria-label')).toBe('命令面板')
    expect(document.activeElement).toBe(searchInput())
  })

  it('resets the query and the highlighted item every time it opens', async () => {
    const wrapper = await openPalette(pinia)

    type('图谱')
    press('ArrowDown')
    await flushPromises()
    expect(searchInput().value).toBe('图谱')

    await wrapper.setProps({ modelValue: false })
    await flushPromises()
    await wrapper.setProps({ modelValue: true })
    await flushPromises()

    expect(searchInput().value).toBe('')
    // The highlight went back to the first entry, so Enter runs 新建笔记.
    press('Enter')
    await flushPromises()
    expect(push).toHaveBeenCalledWith({ name: 'home' })
    expect(createNoteApi).toHaveBeenCalledTimes(1)
  })

  it('offers the page commands and the recent notes when the query is empty', async () => {
    await openPalette(pinia)

    const text = dialog().textContent ?? ''
    for (const label of [
      '新建笔记',
      '打开知识图谱',
      '打开语义搜索',
      '打开 AI 问答',
      '打开资料',
      '打开设置',
      '打开关于',
      '切换深色模式',
    ]) {
      expect(text).toContain(label)
    }
    expect(text).toContain('建议')
    expect(text).toContain('最近笔记')
    expect(text).toContain('极限与连续')
    expect(text).toContain('不定积分')
  })

  it('switches the theme from its command and persists the choice', async () => {
    const wrapper = await openPalette(pinia)

    expect(document.documentElement.classList.contains('dark')).toBe(false)

    clickItem('切换深色模式')
    await flushPromises()

    expect(document.documentElement.classList.contains('dark')).toBe(true)
    expect(localStorage.getItem(THEME_STORAGE_KEY)).toBe('dark')
    expect(push).not.toHaveBeenCalled()
    expect(lastCloseEvent(wrapper)).toEqual([false])
  })

  it('filters commands by label and notes by title', async () => {
    await openPalette(pinia)

    type('图谱')
    await flushPromises()
    expect(itemTexts()).toHaveLength(1)
    expect(itemTexts()[0]).toContain('打开知识图谱')

    type('积分')
    await flushPromises()
    expect(itemTexts()).toHaveLength(1)
    expect(itemTexts()[0]).toContain('不定积分')

    type('不存在的关键字')
    await flushPromises()
    expect(itemTexts()).toHaveLength(0)
    expect(dialog().textContent).toContain('没有匹配的结果')
  })

  it('moves the highlight with the arrow keys and runs the highlighted entry on Enter', async () => {
    const wrapper = await openPalette(pinia)

    press('ArrowDown')
    press('Enter')
    await flushPromises()
    expect(push).toHaveBeenCalledWith({ name: 'graph' })
    expect(lastCloseEvent(wrapper)).toEqual([false])

    push.mockClear()
    await wrapper.setProps({ modelValue: false })
    await flushPromises()
    await wrapper.setProps({ modelValue: true })
    await flushPromises()

    // ArrowUp from the first entry wraps around to the last recent note.
    press('ArrowUp')
    press('Enter')
    await flushPromises()
    expect(push).toHaveBeenCalledWith({ name: 'home', query: { note: 'n2' } })
  })

  it('opens a recent note when its entry is clicked', async () => {
    const wrapper = await openPalette(pinia)

    clickItem('极限与连续')
    await flushPromises()

    expect(push).toHaveBeenCalledWith({ name: 'home', query: { note: 'n1' } })
    expect(lastCloseEvent(wrapper)).toEqual([false])
  })

  it('creates a note from the first command', async () => {
    const wrapper = await openPalette(pinia)

    press('Enter')
    await flushPromises()

    expect(push).toHaveBeenCalledWith({ name: 'home' })
    expect(createNoteApi).toHaveBeenCalledTimes(1)
    expect(lastCloseEvent(wrapper)).toEqual([false])
  })

  it('asks before creating a note while the current note has unsaved edits', async () => {
    const confirm = vi
      .spyOn(ElMessageBox, 'confirm')
      .mockResolvedValue('confirm' as never)
    workspace.dirty = true
    await openPalette(pinia)

    press('Enter')
    await flushPromises()

    expect(confirm).toHaveBeenCalledWith(
      '当前笔记有未保存修改，确定新建？',
      '未保存的修改',
      expect.objectContaining({ type: 'warning' }),
    )
    expect(createNoteApi).toHaveBeenCalledTimes(1)
    confirm.mockRestore()
  })

  it('keeps the current note when the new-note confirmation is cancelled', async () => {
    const confirm = vi
      .spyOn(ElMessageBox, 'confirm')
      .mockRejectedValue(new Error('cancel'))
    workspace.dirty = true
    await openPalette(pinia)

    press('Enter')
    await flushPromises()

    expect(confirm).toHaveBeenCalled()
    expect(createNoteApi).not.toHaveBeenCalled()
    expect(workspace.dirty).toBe(true)
    confirm.mockRestore()
  })

  it('asks before switching notes while the current note has unsaved edits', async () => {
    const confirm = vi
      .spyOn(ElMessageBox, 'confirm')
      .mockResolvedValue('confirm' as never)
    workspace.dirty = true
    await openPalette(pinia)

    clickItem('极限与连续')
    await flushPromises()

    expect(confirm).toHaveBeenCalledWith(
      '当前笔记有未保存修改，确定切换？',
      '未保存的修改',
      expect.objectContaining({ type: 'warning' }),
    )
    expect(push).toHaveBeenCalledWith({ name: 'home', query: { note: 'n1' } })
    confirm.mockRestore()
  })

  it('closes on Escape and on a click outside the panel', async () => {
    const wrapper = await openPalette(pinia)

    press('Escape')
    await flushPromises()
    expect(lastCloseEvent(wrapper)).toEqual([false])

    await wrapper.setProps({ modelValue: true })
    await flushPromises()

    dialog().parentElement?.dispatchEvent(new MouseEvent('click', { bubbles: true }))
    await flushPromises()
    expect(lastCloseEvent(wrapper)).toEqual([false])
  })

  it('ignores key presses while an IME composition is active', async () => {
    const wrapper = await openPalette(pinia)

    press('ArrowDown', true)
    press('Enter', true)
    press('Escape', true)
    await flushPromises()

    expect(push).not.toHaveBeenCalled()
    expect(wrapper.emitted('update:modelValue')).toBeUndefined()
    expect(document.querySelector('[role="dialog"]')).not.toBeNull()

    // The composing arrow key left the highlight on the first entry.
    press('Enter')
    await flushPromises()
    expect(push).toHaveBeenCalledWith({ name: 'home' })
  })
})
