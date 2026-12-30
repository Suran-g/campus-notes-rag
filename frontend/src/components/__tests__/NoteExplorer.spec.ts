import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import ElementPlus, { ElInput, ElTag, ElTree } from 'element-plus'
import NoteExplorer from '@/components/NoteExplorer.vue'
import type { Folder, NoteSummary, Tag } from '@/api/notes'
import type { NoteTreeNode } from '@/utils/noteTree'

const folders: Folder[] = [
  { folderId: 'f1', parentId: null, name: '高数' },
  { folderId: 'f2', parentId: 'f1', name: '极限' },
  { folderId: 'f3', parentId: null, name: '英语' },
]
const notes: NoteSummary[] = [
  {
    noteId: 'n1',
    title: '极限笔记',
    folderId: 'f2',
    updatedAt: '2026-11-26T10:00:00',
    version: 1,
  },
  {
    noteId: 'n2',
    title: '高数笔记',
    folderId: 'f1',
    updatedAt: '2026-11-25T09:30:00',
    version: 2,
  },
  {
    noteId: 'n3',
    title: '根笔记',
    folderId: null,
    updatedAt: '2026-11-24T08:00:00',
    version: 1,
  },
]
const tags: Tag[] = [
  { tagId: 't1', name: 'Java' },
  { tagId: 't2', name: '算法' },
]

interface ExplorerProps {
  folders: Folder[]
  tags: Tag[]
  notes: NoteSummary[]
  total: number
  selectedFolderId: string | null
  selectedTagId: string | null
  selectedNoteId: string | null
  keyword: string
  loading: boolean
}

const baseProps: ExplorerProps = {
  folders,
  tags,
  notes,
  total: notes.length,
  selectedFolderId: null,
  selectedTagId: null,
  selectedNoteId: null,
  keyword: '',
  loading: false,
}

function mountExplorer(overrides: Partial<ExplorerProps> = {}) {
  return mount(NoteExplorer, {
    props: { ...baseProps, ...overrides },
    global: { plugins: [ElementPlus] },
  })
}

function findTreeNode(wrapper: ReturnType<typeof mountExplorer>, label: string) {
  const node = wrapper
    .findAll('.tree-node')
    .find((item) => item.find('.tree-node-label').text() === label)
  if (!node) throw new Error(`tree node ${label} not found`)
  return node
}

function searchInputValue(wrapper: ReturnType<typeof mountExplorer>) {
  return (wrapper.find('input').element as HTMLInputElement).value
}

describe('NoteExplorer', () => {
  it('renders folders, notes, tags and note count', () => {
    const wrapper = mountExplorer()

    for (const folder of folders) expect(wrapper.text()).toContain(folder.name)
    for (const note of notes) expect(wrapper.text()).toContain(note.title)
    for (const tag of tags) expect(wrapper.text()).toContain(tag.name)
    expect(wrapper.text()).toContain('3 篇笔记')
  })

  it('nests notes under their folder and keeps root notes at the top level', () => {
    const wrapper = mountExplorer()
    const tree = wrapper.findComponent(ElTree)

    expect(tree.props('nodeKey')).toBe('key')
    expect(tree.props('props')).toEqual({ label: 'label', children: 'children' })
    expect(tree.props('defaultExpandAll')).toBe(true)

    const data = tree.props('data') as NoteTreeNode[]
    expect(data.map((node) => node.label)).toEqual(['高数', '英语', '根笔记'])
    const math = data.find((node) => node.label === '高数')
    expect(math?.children?.map((node) => node.label)).toEqual(['极限', '高数笔记'])
    const limit = math?.children?.find((node) => node.label === '极限')
    expect(limit?.children?.map((node) => node.label)).toEqual(['极限笔记'])

    // All folders start expanded, so nested rows are rendered.
    const rendered = wrapper.findAll('.tree-node-label').map((node) => node.text())
    expect(rendered).toEqual(
      expect.arrayContaining(['高数', '极限', '极限笔记', '高数笔记', '英语']),
    )
  })

  it('emits select-folder when a folder row is clicked', async () => {
    const wrapper = mountExplorer()

    await findTreeNode(wrapper, '高数').trigger('click')

    expect(wrapper.emitted('select-folder')).toEqual([['f1']])
  })

  it('emits select-note when a note row is clicked', async () => {
    const wrapper = mountExplorer()

    await findTreeNode(wrapper, '根笔记').trigger('click')

    expect(wrapper.emitted('select-note')).toEqual([['n3']])
  })

  it('keeps the folder target and selected note highlights separate', () => {
    const wrapper = mountExplorer({ selectedFolderId: 'f1', selectedNoteId: 'n2' })
    const targets = wrapper.findAll('.is-folder-target')
    const selectedNotes = wrapper.findAll('.is-note-selected')

    expect(targets).toHaveLength(1)
    expect(targets[0]?.text()).toContain('高数')
    expect(selectedNotes).toHaveLength(1)
    expect(selectedNotes[0]?.text()).toContain('高数笔记')
    expect(findTreeNode(wrapper, '高数').classes()).not.toContain('is-note-selected')
    expect(findTreeNode(wrapper, '高数笔记').classes()).not.toContain('is-folder-target')
  })

  it('emits reset-navigation from 全部笔记 and marks it active only without any filter', async () => {
    const wrapper = mountExplorer()
    const allNotes = wrapper.find('.all-notes-row')

    expect(allNotes.classes()).toContain('is-active')

    await allNotes.trigger('click')

    expect(wrapper.emitted('reset-navigation')).toHaveLength(1)

    const withFolder = mountExplorer({ selectedFolderId: 'f1' })
    const withKeyword = mountExplorer({ keyword: '极限' })
    const withTag = mountExplorer({ selectedTagId: 't1' })

    expect(withFolder.find('.all-notes-row').classes()).not.toContain('is-active')
    expect(withKeyword.find('.all-notes-row').classes()).not.toContain('is-active')
    expect(withTag.find('.all-notes-row').classes()).not.toContain('is-active')
  })

  it('prefills the search input from the keyword prop and syncs later changes', async () => {
    const wrapper = mountExplorer({ keyword: '极限' })

    expect(searchInputValue(wrapper)).toBe('极限')

    await wrapper.setProps({ keyword: '积分' })

    expect(searchInputValue(wrapper)).toBe('积分')
  })

  it('emits search when Enter is pressed in the search input', async () => {
    const wrapper = mountExplorer()
    const input = wrapper.find('input')

    await input.setValue('极限')
    await input.trigger('keydown.enter')

    expect(wrapper.emitted('search')).toEqual([['极限']])
  })

  it('does not emit search when Enter is pressed during IME composition', async () => {
    const wrapper = mountExplorer()
    const input = wrapper.find('input')

    await input.setValue('jixian')
    await input.trigger('keydown.enter', { isComposing: true })

    expect(wrapper.emitted('search')).toBeUndefined()
  })

  it('emits search with an empty keyword when the input is cleared', async () => {
    const wrapper = mountExplorer({ keyword: '极限' })

    await wrapper.findComponent(ElInput).vm.$emit('clear')

    expect(searchInputValue(wrapper)).toBe('')
    expect(wrapper.emitted('search')).toEqual([['']])
  })

  it('shows the clear-filters link only while a keyword or tag is active', () => {
    expect(mountExplorer().find('.clear-filters-link').exists()).toBe(false)
    expect(mountExplorer({ keyword: '极限' }).find('.clear-filters-link').exists()).toBe(true)
    expect(mountExplorer({ selectedTagId: 't1' }).find('.clear-filters-link').exists()).toBe(true)
  })

  it('clears the keyword and tag filters when the clear-filters link is clicked', async () => {
    const wrapper = mountExplorer({ keyword: '极限', selectedTagId: 't2', selectedFolderId: 'f1' })

    await wrapper.find('.clear-filters-link').trigger('click')

    expect(searchInputValue(wrapper)).toBe('')
    expect(wrapper.emitted('search')).toEqual([['']])
    expect(wrapper.emitted('select-tag')).toEqual([['t2']])
  })

  it('emits new-note, create-folder and create-tag from their buttons', async () => {
    const wrapper = mountExplorer()

    await wrapper.find('button[aria-label="新建笔记"]').trigger('click')
    await wrapper.find('button[aria-label="新建文件夹"]').trigger('click')
    await wrapper.find('button[aria-label="新建标签"]').trigger('click')

    expect(wrapper.emitted('new-note')).toHaveLength(1)
    expect(wrapper.emitted('create-folder')).toHaveLength(1)
    expect(wrapper.emitted('create-tag')).toHaveLength(1)
  })

  it('keeps every action button identifiable when its text collapses to an icon', () => {
    const wrapper = mountExplorer()
    const buttons = wrapper.findAll('.action-row .act')

    expect(buttons.map((button) => button.attributes('aria-label'))).toEqual([
      '新建笔记',
      '新建文件夹',
      '新建标签',
    ])
    for (const button of buttons) {
      // The visible label is hidden in a narrow column, so title and aria-label
      // are the only things left to name the icon button.
      expect(button.attributes('title')).toBe(button.attributes('aria-label'))
      expect(button.find('.act-text').exists()).toBe(true)
      expect(button.find('.el-icon').exists()).toBe(true)
    }
  })

  it('keeps the search box in its own section outside the wrapping action row', () => {
    const wrapper = mountExplorer()

    expect(wrapper.find('.search-section input').exists()).toBe(true)
    expect(wrapper.find('.action-row input').exists()).toBe(false)
  })

  it('emits select-tag when a tag is clicked and highlights the selected tag', async () => {
    const wrapper = mountExplorer({ selectedTagId: 't2' })
    const tagElements = wrapper.findAll('.explorer-tag')
    const java = tagElements.find((item) => item.text() === 'Java')
    const algorithm = tagElements.find((item) => item.text() === '算法')
    if (!java || !algorithm) throw new Error('tag elements not found')

    expect(algorithm.classes()).toContain('is-selected')
    expect(java.classes()).not.toContain('is-selected')

    const algorithmTag = wrapper.findAllComponents(ElTag).find((item) => item.text() === '算法')
    expect(algorithmTag?.props('type')).toBe('primary')
    expect(algorithmTag?.props('effect')).toBe('dark')

    await java.trigger('click')

    expect(wrapper.emitted('select-tag')).toEqual([['t1']])
  })

  it('shows the empty states when there are no notes and no tags', () => {
    const wrapper = mountExplorer({ folders: [], notes: [], tags: [], total: 0 })

    expect(wrapper.find('.tree-empty').text()).toContain('暂无笔记')
    expect(wrapper.find('.tag-empty').text()).toContain('暂无标签')
    expect(wrapper.find('.el-tree__empty-text').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('No Data')
  })

  it('applies the Element Plus loading class while loading', () => {
    const wrapper = mountExplorer({ loading: true, folders: [], notes: [], total: 0 })

    expect(wrapper.find('.tree-container').classes()).toContain('el-loading-parent--relative')
    expect(wrapper.find('.tree-empty').exists()).toBe(false)
    expect(wrapper.find('.el-tree__empty-text').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('No Data')
  })
})
