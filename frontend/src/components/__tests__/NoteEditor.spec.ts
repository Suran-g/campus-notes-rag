import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import ElementPlus, { ElSelect } from 'element-plus'
import NoteEditor from '@/components/NoteEditor.vue'
import { workspace } from '@/state/workspace'
import { setTheme } from '@/state/theme'
import { sanitizeHtml } from '@/utils/markdown'
import type { Folder, NoteDetail, Tag } from '@/api/notes'

vi.mock('md-editor-v3', async () => {
  const { defineComponent, h } = await import('vue')
  return {
    MdEditor: defineComponent({
      name: 'MdEditor',
      props: {
        modelValue: { type: String, default: '' },
        language: { type: String, default: '' },
        theme: { type: String, default: 'light' },
        sanitize: { type: Function, default: undefined },
        noMermaid: { type: Boolean, default: false },
        noEcharts: { type: Boolean, default: false },
        preview: { type: Boolean, default: true },
        disabled: { type: Boolean, default: false },
        footers: { type: Array, default: undefined },
      },
      emits: ['update:modelValue'],
      setup(props, { emit }) {
        // The real editor hides its native scrollbars and scrolls these two
        // containers, so the stub renders them for the at-top checks.
        return () =>
          h('div', { class: 'md-editor-stub-root' }, [
            h('div', { class: 'cm-scroller' }),
            props.preview ? h('div', { class: 'md-editor-preview-wrapper' }) : null,
            h('textarea', {
              class: 'md-editor-stub',
              value: props.modelValue,
              onInput: (event: Event) =>
                emit('update:modelValue', (event.target as HTMLTextAreaElement).value),
            }),
          ])
      },
    }),
    MdPreview: defineComponent({
      name: 'MdPreview',
      props: {
        modelValue: { type: String, default: '' },
        language: { type: String, default: '' },
        theme: { type: String, default: 'light' },
        sanitize: { type: Function, default: undefined },
        noMermaid: { type: Boolean, default: false },
        noEcharts: { type: Boolean, default: false },
      },
      setup(props) {
        return () => h('div', { class: 'md-preview-stub' }, props.modelValue)
      },
    }),
  }
})

const folders: Folder[] = [
  { folderId: 'f1', parentId: null, name: '高数' },
  { folderId: 'f2', parentId: null, name: '英语' },
]
const tags: Tag[] = [
  { tagId: 't1', name: 'Java' },
  { tagId: 't2', name: '算法' },
]
const note: NoteDetail = {
  noteId: 'n1',
  title: '极限',
  contentMd: '# 极限',
  folderId: 'f1',
  version: 3,
  indexStatus: 'PENDING',
  tags: [{ tagId: 't1', name: 'Java' }],
  outgoingLinks: [],
  backlinks: [],
}

interface EditorProps {
  note: NoteDetail | null
  folders: Folder[]
  tags: Tag[]
  saving: boolean
}

const baseProps: EditorProps = {
  note,
  folders,
  tags,
  saving: false,
}

function mountEditor(overrides: Partial<EditorProps> = {}) {
  return mount(NoteEditor, {
    props: { ...baseProps, ...overrides },
    global: { plugins: [ElementPlus] },
  })
}

function findButtonByText(wrapper: ReturnType<typeof mountEditor>, text: string) {
  const button = wrapper.findAll('button').find((item) => item.text().includes(text))
  if (!button) throw new Error(`button ${text} not found`)
  return button
}

function findSelects(wrapper: ReturnType<typeof mountEditor>) {
  const selects = wrapper.findAllComponents(ElSelect)
  const folderSelect = selects[0]
  const tagSelect = selects[1]
  if (!folderSelect || !tagSelect) throw new Error('selects not found')
  return { folderSelect, tagSelect }
}

function lastDirtyChange(wrapper: ReturnType<typeof mountEditor>) {
  const events = wrapper.emitted('dirty-change') ?? []
  return events[events.length - 1]
}

/** jsdom has no `matchMedia`; this stands in for a narrow-screen viewport. */
function stubMatchMedia(matches: boolean) {
  const listeners = new Set<(event: MediaQueryListEvent) => void>()
  const query = {
    matches,
    media: '(max-width: 640px)',
    addEventListener: (_type: string, listener: (event: MediaQueryListEvent) => void) => {
      listeners.add(listener)
    },
    removeEventListener: (_type: string, listener: (event: MediaQueryListEvent) => void) => {
      listeners.delete(listener)
    },
  }
  window.matchMedia = vi.fn(() => query) as unknown as typeof window.matchMedia
  return { query, listeners }
}

/** The at-top check is debounced, so a test has to outlive the debounce. */
function afterDebounce() {
  return new Promise((resolve) => setTimeout(resolve, 220))
}

// Every editor registers a window keydown listener, so wrappers must be torn
// down between tests or a later test would see ⌘S handled by an old editor.
enableAutoUnmount(afterEach)

describe('NoteEditor', () => {
  beforeEach(() => {
    workspace.dirty = false
    workspace.editorAtTop = true
    // jsdom leaves `matchMedia` undefined; keep it that way unless a test stubs it.
    Reflect.deleteProperty(window, 'matchMedia')
    // 主题是模块级状态：每个用例从浅色开始。
    setTheme('light')
  })

  it('renders the note title, content, folder and tags', () => {
    const wrapper = mountEditor()
    const titleInput = wrapper.find('.title-input input')
    const editor = wrapper.findComponent({ name: 'MdEditor' })
    const { folderSelect, tagSelect } = findSelects(wrapper)

    expect((titleInput.element as HTMLInputElement).value).toBe('极限')
    expect(editor.props('modelValue')).toBe('# 极限')
    expect(editor.props('language')).toBe('zh-CN')
    expect(editor.props('sanitize')).toBe(sanitizeHtml)
    expect(editor.props('noMermaid')).toBe(false)
    expect(editor.props('noEcharts')).toBe(true)
    expect(folderSelect.props('modelValue')).toBe('f1')
    expect(tagSelect.props('modelValue')).toEqual(['t1'])
    expect(tagSelect.props('multiple')).toBe(true)
    expect(tagSelect.props('collapseTags')).toBe(true)
    expect(tagSelect.props('collapseTagsTooltip')).toBe(true)
    expect(tagSelect.props('maxCollapseTags')).toBe(2)
    expect(folderSelect.props('clearable')).toBe(true)
  })

  it('switches between split, edit and preview modes', async () => {
    const wrapper = mountEditor()
    let editor = wrapper.findComponent({ name: 'MdEditor' })
    expect(editor.props('preview')).toBe(true)
    expect(wrapper.findComponent({ name: 'MdPreview' }).exists()).toBe(false)

    const modeButtons = wrapper.findAll('.editor-mode button')

    await modeButtons[1]!.trigger('click')
    editor = wrapper.findComponent({ name: 'MdEditor' })
    expect(editor.props('preview')).toBe(false)
    expect(wrapper.findComponent({ name: 'MdPreview' }).exists()).toBe(false)

    await modeButtons[2]!.trigger('click')
    expect(wrapper.findComponent({ name: 'MdEditor' }).exists()).toBe(false)
    const preview = wrapper.findComponent({ name: 'MdPreview' })
    expect(preview.props('modelValue')).toBe('# 极限')
    expect(preview.props('language')).toBe('zh-CN')
    expect(preview.props('sanitize')).toBe(sanitizeHtml)
    expect(preview.props('noMermaid')).toBe(false)
    expect(preview.props('noEcharts')).toBe(true)

    await modeButtons[0]!.trigger('click')
    editor = wrapper.findComponent({ name: 'MdEditor' })
    expect(editor.props('preview')).toBe(true)
    expect(wrapper.findComponent({ name: 'MdPreview' }).exists()).toBe(false)
  })

  it('previews the current draft including unsaved edits', async () => {
    const wrapper = mountEditor()

    await wrapper.find('.md-editor-stub').setValue('## 新内容')
    await wrapper.findAll('.editor-mode button')[2]!.trigger('click')

    expect(wrapper.findComponent({ name: 'MdPreview' }).props('modelValue')).toBe('## 新内容')
  })

  it('lists folder and tag options', () => {
    const wrapper = mountEditor()
    const { folderSelect, tagSelect } = findSelects(wrapper)
    const folderOptions = folderSelect.findAllComponents({ name: 'ElOption' })
    const tagOptions = tagSelect.findAllComponents({ name: 'ElOption' })

    expect(folderOptions.map((option) => option.props('value'))).toEqual(['f1', 'f2'])
    expect(folderOptions.map((option) => option.props('label'))).toEqual(['高数', '英语'])
    expect(tagOptions.map((option) => option.props('value'))).toEqual(['t1', 't2'])
    expect(tagOptions.map((option) => option.props('label'))).toEqual(['Java', '算法'])
  })

  it('shows both selected tags instead of collapsing the second one', async () => {
    const wrapper = mountEditor({
      note: {
        ...note,
        tags: [
          { tagId: 't1', name: 'Java' },
          { tagId: 't2', name: '算法' },
        ],
      },
    })
    const { tagSelect } = findSelects(wrapper)
    await flushPromises()
    const text = tagSelect.text()

    expect(text).toContain('Java')
    expect(text).toContain('算法')
    expect(text).not.toContain('+ 1')
    expect(tagSelect.attributes('title')).toBe('Java、算法')
  })

  it('collapses only after two tags and keeps every selected name in the tooltip title', async () => {
    const manyTags: Tag[] = [
      { tagId: 't1', name: 'Java' },
      { tagId: 't2', name: '算法' },
      { tagId: 't3', name: '数据库' },
      { tagId: 't4', name: '网络' },
    ]
    const wrapper = mountEditor({
      tags: manyTags,
      note: { ...note, tags: manyTags },
    })
    const { tagSelect } = findSelects(wrapper)
    await flushPromises()
    const text = tagSelect.text()

    expect(text).toContain('Java')
    expect(text).toContain('算法')
    expect(text).toContain('+ 2')
    expect(text).not.toContain('数据库')
    expect(tagSelect.attributes('title')).toBe('Java、算法、数据库、网络')
  })

  it('keeps removing one of two selected tags working', async () => {
    const wrapper = mountEditor({
      note: {
        ...note,
        tags: [
          { tagId: 't1', name: 'Java' },
          { tagId: 't2', name: '算法' },
        ],
      },
    })
    const { tagSelect } = findSelects(wrapper)
    await flushPromises()
    const closes = tagSelect.findAll('.el-tag__close')

    expect(closes).toHaveLength(2)
    await closes[0]!.trigger('click')
    await nextTick()

    expect(tagSelect.props('modelValue')).toEqual(['t2'])
    expect(lastDirtyChange(wrapper)).toEqual([true])
  })

  it('emits save with the edited form values and current version', async () => {
    const wrapper = mountEditor()
    const { folderSelect, tagSelect } = findSelects(wrapper)

    await wrapper.find('.title-input input').setValue('  极限 2  ')
    await wrapper.find('.md-editor-stub').setValue('## 新内容')
    await folderSelect.vm.$emit('update:modelValue', 'f2')
    await tagSelect.vm.$emit('update:modelValue', ['t2'])
    await findButtonByText(wrapper, '保存').trigger('click')

    expect(wrapper.emitted('save')).toEqual([
      [
        {
          title: '极限 2',
          contentMd: '## 新内容',
          folderId: 'f2',
          tagIds: ['t2'],
          version: 3,
        },
      ],
    ])
  })

  it('normalizes a cleared folder to null in the save payload', async () => {
    const wrapper = mountEditor()
    const { folderSelect } = findSelects(wrapper)

    await folderSelect.vm.$emit('update:modelValue', '')
    await findButtonByText(wrapper, '保存').trigger('click')

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({ folderId: null })
  })

  it('emits delete with the note id and version', async () => {
    const wrapper = mountEditor()

    await findButtonByText(wrapper, '删除').trigger('click')

    expect(wrapper.emitted('delete')).toEqual([[{ noteId: 'n1', version: 3 }]])
  })

  it('disables save when the title is blank', async () => {
    const wrapper = mountEditor()

    expect(findButtonByText(wrapper, '保存').attributes('disabled')).toBeUndefined()

    await wrapper.find('.title-input input').setValue('   ')

    expect(findButtonByText(wrapper, '保存').attributes('disabled')).toBeDefined()
  })

  it('disables save and delete while saving', () => {
    const wrapper = mountEditor({ saving: true })

    expect(findButtonByText(wrapper, '保存').attributes('disabled')).toBeDefined()
    expect(findButtonByText(wrapper, '删除').attributes('disabled')).toBeDefined()
  })

  it('resets the form when the note prop changes', async () => {
    const wrapper = mountEditor()

    await wrapper.find('.title-input input').setValue('草稿')
    const other: NoteDetail = {
      noteId: 'n2',
      title: '积分',
      contentMd: '# 积分',
      folderId: null,
      version: 7,
      indexStatus: 'INDEXED',
      tags: [{ tagId: 't2', name: '算法' }],
      outgoingLinks: [],
      backlinks: [],
    }
    await wrapper.setProps({ note: other })

    const { folderSelect, tagSelect } = findSelects(wrapper)
    expect((wrapper.find('.title-input input').element as HTMLInputElement).value).toBe('积分')
    expect(wrapper.findComponent({ name: 'MdEditor' }).props('modelValue')).toBe('# 积分')
    expect(folderSelect.props('modelValue')).toBeNull()
    expect(tagSelect.props('modelValue')).toEqual(['t2'])
  })

  it('reports dirty when the title diverges from the note and clean when reverted', async () => {
    const wrapper = mountEditor()

    await wrapper.find('.title-input input').setValue('极限 2')

    expect(lastDirtyChange(wrapper)).toEqual([true])

    await wrapper.find('.title-input input').setValue('极限')

    expect(lastDirtyChange(wrapper)).toEqual([false])
  })

  it('reports dirty when the content changes', async () => {
    const wrapper = mountEditor()

    await wrapper.find('.md-editor-stub').setValue('## 新内容')

    expect(lastDirtyChange(wrapper)).toEqual([true])
  })

  it('reports dirty when the folder changes', async () => {
    const wrapper = mountEditor()
    const { folderSelect } = findSelects(wrapper)

    await folderSelect.vm.$emit('update:modelValue', 'f2')

    expect(lastDirtyChange(wrapper)).toEqual([true])
  })

  it('reports dirty when the tags change', async () => {
    const wrapper = mountEditor()
    const { tagSelect } = findSelects(wrapper)

    await tagSelect.vm.$emit('update:modelValue', ['t2'])

    expect(lastDirtyChange(wrapper)).toEqual([true])
  })

  it('reports clean for title whitespace and reordered unchanged tags', async () => {
    const wrapper = mountEditor({
      note: {
        ...note,
        tags: [
          { tagId: 't2', name: '算法' },
          { tagId: 't1', name: 'Java' },
        ],
      },
    })
    const { tagSelect } = findSelects(wrapper)

    await wrapper.find('.title-input input').setValue('  极限  ')
    await tagSelect.vm.$emit('update:modelValue', ['t1', 't2'])

    expect(wrapper.emitted('dirty-change') ?? []).not.toContainEqual([true])
  })

  it('clears dirty state when another note is opened', async () => {
    const wrapper = mountEditor()
    await wrapper.find('.title-input input').setValue('草稿')
    expect(lastDirtyChange(wrapper)).toEqual([true])

    const other: NoteDetail = {
      noteId: 'n2',
      title: '积分',
      contentMd: '# 积分',
      folderId: null,
      version: 7,
      indexStatus: 'INDEXED',
      tags: [{ tagId: 't2', name: '算法' }],
      outgoingLinks: [],
      backlinks: [],
    }
    await wrapper.setProps({ note: other })

    expect(lastDirtyChange(wrapper)).toEqual([false])
  })

  it('keeps the mode switch, save and delete in one action group', () => {
    const wrapper = mountEditor()
    const actions = wrapper.find('.editor-actions')

    expect(actions.findAll('.editor-mode button').map((button) => button.text())).toEqual([
      '分栏',
      '编辑',
      '预览',
    ])
    expect(actions.findAll('button').some((button) => button.text() === '保存')).toBe(true)
    expect(actions.findAll('button').some((button) => button.text() === '删除')).toBe(true)
  })

  it('leaves the note status and links to the shell status bar and the side panel', () => {
    const wrapper = mountEditor({
      note: {
        ...note,
        outgoingLinks: [{ noteId: 'n2', title: '积分' }],
        backlinks: [{ noteId: 'n3', title: '导数' }],
      },
    })

    expect(wrapper.text()).not.toContain('出链')
    expect(wrapper.text()).not.toContain('反链')
    expect(wrapper.text()).not.toContain('积分')
    expect(wrapper.text()).not.toContain('导数')
    expect(wrapper.text()).not.toContain('未保存')
    expect(wrapper.text()).not.toContain('PENDING')
  })

  it('saves with ⌘S and Ctrl+S but not with a plain s', async () => {
    const wrapper = mountEditor()
    await wrapper.find('.title-input input').setValue('极限 2')

    const plain = new KeyboardEvent('keydown', { key: 's', cancelable: true })
    window.dispatchEvent(plain)
    expect(plain.defaultPrevented).toBe(false)
    expect(wrapper.emitted('save')).toBeUndefined()

    const meta = new KeyboardEvent('keydown', { key: 's', metaKey: true, cancelable: true })
    window.dispatchEvent(meta)
    expect(meta.defaultPrevented).toBe(true)

    const ctrl = new KeyboardEvent('keydown', { key: 'S', ctrlKey: true, cancelable: true })
    window.dispatchEvent(ctrl)
    expect(ctrl.defaultPrevented).toBe(true)

    const payload = {
      title: '极限 2',
      contentMd: '# 极限',
      folderId: 'f1',
      tagIds: ['t1'],
      version: 3,
    }
    expect(wrapper.emitted('save')).toEqual([[payload], [payload]])
  })

  it('stops handling ⌘S once the editor is unmounted', () => {
    const wrapper = mountEditor()
    wrapper.unmount()

    const event = new KeyboardEvent('keydown', { key: 's', metaKey: true, cancelable: true })
    window.dispatchEvent(event)

    expect(event.defaultPrevented).toBe(false)
  })

  it('disables the title, folder, tags and markdown editor while saving', () => {
    const wrapper = mountEditor({ saving: true })
    const { folderSelect, tagSelect } = findSelects(wrapper)

    expect(wrapper.find('.title-input input').attributes('disabled')).toBeDefined()
    expect(folderSelect.props('disabled')).toBe(true)
    expect(tagSelect.props('disabled')).toBe(true)
    expect(wrapper.findComponent({ name: 'MdEditor' }).props('disabled')).toBe(true)
  })

  it('shows an empty state and clears the form when no note is selected', async () => {
    const wrapper = mountEditor()

    expect(wrapper.find('.md-editor-stub').exists()).toBe(true)

    await wrapper.setProps({ note: null })

    expect(wrapper.find('.md-editor-stub').exists()).toBe(false)
    expect(wrapper.find('.title-input').exists()).toBe(false)
    expect(wrapper.text()).toContain('选择或新建笔记')
  })

  it('marks the title as unsaved only while the workspace is dirty', async () => {
    const wrapper = mountEditor()

    expect(wrapper.find('.title-dirty').exists()).toBe(false)

    workspace.dirty = true
    await nextTick()

    const marker = wrapper.find('.title-dirty')
    expect(marker.text()).toContain('未保存')
    // A plain span, not a control: the marker is a hint, not something to click.
    expect(marker.element.tagName).toBe('SPAN')

    workspace.dirty = false
    await nextTick()

    expect(wrapper.find('.title-dirty').exists()).toBe(false)
  })

  it('passes the current theme to the editor and the preview', async () => {
    const wrapper = mountEditor()
    expect(wrapper.findComponent({ name: 'MdEditor' }).props('theme')).toBe('light')

    setTheme('dark')
    await nextTick()
    expect(wrapper.findComponent({ name: 'MdEditor' }).props('theme')).toBe('dark')

    await wrapper.findAll('.editor-mode button')[2]!.trigger('click')
    expect(wrapper.findComponent({ name: 'MdPreview' }).props('theme')).toBe('dark')
  })

  it('drops the md-editor footers on narrow screens and keeps them on desktop', async () => {
    stubMatchMedia(true)
    const narrow = mountEditor()
    await nextTick()
    expect(narrow.findComponent({ name: 'MdEditor' }).props('footers')).toEqual([])

    stubMatchMedia(false)
    const desktop = mountEditor()
    await nextTick()
    expect(desktop.findComponent({ name: 'MdEditor' }).props('footers')).toBeUndefined()
  })

  it('follows the narrow-screen media query and stops listening when unmounted', async () => {
    const { query, listeners } = stubMatchMedia(false)
    const wrapper = mountEditor()

    expect(listeners.size).toBe(1)

    query.matches = true
    listeners.forEach((listener) => listener({ matches: true } as MediaQueryListEvent))
    await nextTick()

    expect(wrapper.findComponent({ name: 'MdEditor' }).props('footers')).toEqual([])

    wrapper.unmount()
    expect(listeners.size).toBe(0)
  })

  it('reports the editor as below the top only when every scroll container left it', async () => {
    const wrapper = mountEditor()
    const input = wrapper.find('.cm-scroller').element
    const preview = wrapper.find('.md-editor-preview-wrapper').element

    expect(workspace.editorAtTop).toBe(true)

    input.scrollTop = 120
    input.dispatchEvent(new Event('scroll'))
    await afterDebounce()
    expect(workspace.editorAtTop).toBe(false)

    // 分栏：输入区回到顶端，但预览区还在下面 → 仍然算离开顶端
    preview.scrollTop = 80
    preview.dispatchEvent(new Event('scroll'))
    await afterDebounce()
    expect(workspace.editorAtTop).toBe(false)

    input.scrollTop = 0
    input.dispatchEvent(new Event('scroll'))
    await afterDebounce()
    expect(workspace.editorAtTop).toBe(false)

    preview.scrollTop = 0
    preview.dispatchEvent(new Event('scroll'))
    await afterDebounce()
    expect(workspace.editorAtTop).toBe(true)
  })

  it('tracks the preview scroller in preview mode', async () => {
    const wrapper = mountEditor()
    await wrapper.findAll('.editor-mode button')[2]!.trigger('click')
    await nextTick()

    const preview = wrapper.find('.markdown-preview').element
    preview.scrollTop = 60
    preview.dispatchEvent(new Event('scroll'))
    await afterDebounce()

    expect(workspace.editorAtTop).toBe(false)
  })

  it('reports the editor as at the top while no note is selected', async () => {
    workspace.editorAtTop = false
    const wrapper = mountEditor({ note: null })

    wrapper.find('.note-editor').element.dispatchEvent(new Event('scroll'))
    await afterDebounce()

    expect(workspace.editorAtTop).toBe(true)
  })

  it('resets the shared at-top flag when the editor unmounts', () => {
    const wrapper = mountEditor()

    workspace.editorAtTop = false
    wrapper.unmount()

    expect(workspace.editorAtTop).toBe(true)
  })
})
