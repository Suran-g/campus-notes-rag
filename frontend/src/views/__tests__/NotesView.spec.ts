import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia, type Pinia } from 'pinia'
import { defineComponent, h, nextTick } from 'vue'
import { ElDialog, ElMessage, ElMessageBox, ElSelect } from 'element-plus'
import ElementPlus from 'element-plus'
import NotesView from '@/views/NotesView.vue'
import { deleteNote as deleteNoteApi, listFolders, listNotes, listTags } from '@/api/notes'
import { getRagSettings, type RagSettings } from '@/api/rag'
import { useNotesStore } from '@/stores/notes'
import { workspace } from '@/state/workspace'
import type { NoteDetail } from '@/api/notes'

vi.mock('@/utils/markdownConfig', () => ({}))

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

vi.mock('@/api/rag', () => ({
  getRagSettings: vi.fn(),
}))

vi.mock('vue-router', () => ({
  useRouter: () => ({ push: vi.fn() }),
  useRoute: () => ({ query: {} }),
}))

const noteA: NoteDetail = {
  noteId: 'n1',
  title: '极限',
  contentMd: '# 极限',
  folderId: null,
  version: 3,
  indexStatus: 'PENDING',
  tags: [],
  outgoingLinks: [],
  backlinks: [],
}
const noteB: NoteDetail = {
  noteId: 'n2',
  title: '积分',
  contentMd: '# 积分',
  folderId: null,
  version: 1,
  indexStatus: 'PENDING',
  tags: [],
  outgoingLinks: [],
  backlinks: [],
}

const ragSettings: RagSettings = {
  provider: 'openai',
  baseUrl: 'http://localhost:11434',
  model: 'bge-m3',
  dimension: 1024,
  totalNotes: 5,
  indexedNotes: 3,
  pendingNotes: 1,
  processingNotes: 0,
  failedNotes: 1,
}

const NoteEditorStub = defineComponent({
  name: 'NoteEditor',
  props: {
    note: { type: Object, default: null },
    folders: { type: Array, default: () => [] },
    tags: { type: Array, default: () => [] },
    saving: { type: Boolean, default: false },
  },
  emits: ['save', 'delete', 'open-wiki', 'dirty-change'],
  render: () => h('div', { class: 'note-editor-stub' }),
})

const NoteExplorerStub = defineComponent({
  name: 'NoteExplorer',
  props: {
    folders: { type: Array, default: () => [] },
    tags: { type: Array, default: () => [] },
    notes: { type: Array, default: () => [] },
    total: { type: Number, default: 0 },
    selectedFolderId: { type: String, default: null },
    selectedTagId: { type: String, default: null },
    selectedNoteId: { type: String, default: null },
    keyword: { type: String, default: '' },
    loading: { type: Boolean, default: false },
  },
  emits: [
    'reset-navigation',
    'select-folder',
    'select-tag',
    'select-note',
    'search',
    'new-note',
    'create-folder',
    'create-tag',
  ],
  render: () => h('div', { class: 'note-explorer-stub' }),
})

let pinia: Pinia

function mountView(options: { attachTo?: HTMLElement } = {}) {
  return mount(NotesView, {
    attachTo: options.attachTo,
    global: {
      plugins: [pinia, ElementPlus],
      stubs: {
        NoteExplorer: NoteExplorerStub,
        NoteEditor: NoteEditorStub,
      },
    },
  })
}

function emitDelete(
  wrapper: ReturnType<typeof mountView>,
  payload: { noteId: string; version: number },
) {
  wrapper.findComponent(NoteEditorStub).vm.$emit('delete', payload)
}

function emitDirty(wrapper: ReturnType<typeof mountView>, dirty: boolean) {
  wrapper.findComponent(NoteEditorStub).vm.$emit('dirty-change', dirty)
}

function emitOpenWiki(wrapper: ReturnType<typeof mountView>, title: string) {
  wrapper.findComponent(NoteEditorStub).vm.$emit('open-wiki', title)
}

function emitSelectNote(wrapper: ReturnType<typeof mountView>, noteId: string) {
  wrapper.findComponent(NoteExplorerStub).vm.$emit('select-note', noteId)
}

function emitNewNote(wrapper: ReturnType<typeof mountView>) {
  wrapper.findComponent(NoteExplorerStub).vm.$emit('new-note')
}

function emitResetNavigation(wrapper: ReturnType<typeof mountView>) {
  wrapper.findComponent(NoteExplorerStub).vm.$emit('reset-navigation')
}

function emitSelectFolder(wrapper: ReturnType<typeof mountView>, folderId: string) {
  wrapper.findComponent(NoteExplorerStub).vm.$emit('select-folder', folderId)
}

function emitSelectTag(wrapper: ReturnType<typeof mountView>, tagId: string) {
  wrapper.findComponent(NoteExplorerStub).vm.$emit('select-tag', tagId)
}

function emitSearch(wrapper: ReturnType<typeof mountView>, keyword: string) {
  wrapper.findComponent(NoteExplorerStub).vm.$emit('search', keyword)
}

function emitCreateFolder(wrapper: ReturnType<typeof mountView>) {
  wrapper.findComponent(NoteExplorerStub).vm.$emit('create-folder')
}

describe('NotesView workspace load', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    vi.clearAllMocks()
    pinia = createPinia()
    setActivePinia(pinia)
    vi.mocked(listFolders).mockResolvedValue({ items: [] })
    vi.mocked(listTags).mockResolvedValue({ items: [] })
    vi.mocked(listNotes).mockResolvedValue({ items: [], total: 0, page: 1 })
    vi.mocked(getRagSettings).mockResolvedValue(ragSettings)
    vi.spyOn(ElMessage, 'error').mockReturnValue({ close: vi.fn() })
  })

  it('opens the first note after loading the workspace when nothing is selected', async () => {
    vi.mocked(listNotes).mockResolvedValue({
      items: [
        {
          noteId: 'n1',
          title: '极限',
          folderId: null,
          updatedAt: '2026-11-26T12:00:00',
          version: 3,
        },
      ],
      total: 1,
      page: 1,
    })
    const store = useNotesStore()
    const openNote = vi.spyOn(store, 'openNote').mockResolvedValue(noteA)

    mountView()
    await flushPromises()
    await nextTick()
    await flushPromises()

    expect(openNote).toHaveBeenCalledWith('n1')
  })

  it('does not open a note when the workspace has no notes', async () => {
    const store = useNotesStore()
    const openNote = vi.spyOn(store, 'openNote')

    mountView()
    await flushPromises()
    await nextTick()
    await flushPromises()

    expect(openNote).not.toHaveBeenCalled()
  })
})

describe('NotesView explorer navigation', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    vi.clearAllMocks()
    pinia = createPinia()
    setActivePinia(pinia)
    vi.mocked(listFolders).mockResolvedValue({ items: [] })
    vi.mocked(listTags).mockResolvedValue({ items: [] })
    vi.mocked(listNotes).mockResolvedValue({ items: [], total: 0, page: 1 })
    vi.mocked(getRagSettings).mockResolvedValue(ragSettings)
    vi.spyOn(ElMessageBox, 'prompt')
    vi.spyOn(ElMessage, 'success').mockReturnValue({ close: vi.fn() })
    vi.spyOn(ElMessage, 'error').mockReturnValue({ close: vi.fn() })
  })

  it('resets navigation when the explorer asks for all notes', async () => {
    const store = useNotesStore()
    const resetNavigation = vi.spyOn(store, 'resetNavigation').mockResolvedValue(undefined)
    const wrapper = mountView()
    await flushPromises()

    emitResetNavigation(wrapper)
    await flushPromises()

    expect(resetNavigation).toHaveBeenCalled()
  })

  it('selects a folder in the store', async () => {
    const store = useNotesStore()
    const selectFolder = vi.spyOn(store, 'selectFolder').mockResolvedValue(undefined)
    const wrapper = mountView()
    await flushPromises()

    emitSelectFolder(wrapper, 'f1')
    await flushPromises()

    expect(selectFolder).toHaveBeenCalledWith('f1')
  })

  it('selects a tag in the store', async () => {
    const store = useNotesStore()
    const selectTag = vi.spyOn(store, 'selectTag').mockResolvedValue(undefined)
    const wrapper = mountView()
    await flushPromises()

    emitSelectTag(wrapper, 't1')
    await flushPromises()

    expect(selectTag).toHaveBeenCalledWith('t1')
  })

  it('searches with the emitted keyword', async () => {
    const store = useNotesStore()
    const setKeyword = vi.spyOn(store, 'setKeyword').mockResolvedValue(undefined)
    const wrapper = mountView()
    await flushPromises()

    emitSearch(wrapper, '极限')
    await flushPromises()

    expect(setKeyword).toHaveBeenCalledWith('极限')
  })

  it('checks the full note set for duplicate wiki-link targets when filters are active', async () => {
    const store = useNotesStore()
    const wrapper = mountView()
    await flushPromises()
    store.selectedNote = noteA
    store.keyword = '隐藏'
    store.notes = [
      {
        noteId: 'n2',
        title: '重名',
        folderId: 'f1',
        updatedAt: '2026-11-29T10:00:00',
        version: 1,
      },
    ]
    const duplicated = [
      {
        noteId: 'n2',
        title: '重名',
        folderId: 'f1',
        updatedAt: '2026-11-29T10:00:00',
        version: 1,
      },
      {
        noteId: 'n3',
        title: '重名',
        folderId: 'f2',
        updatedAt: '2026-11-29T09:00:00',
        version: 1,
      },
    ]
    const findNotesByTitle = vi.spyOn(store, 'findNotesByTitle').mockResolvedValue(duplicated)
    const openNote = vi.spyOn(store, 'openNote')
    const warning = vi.spyOn(ElMessage, 'warning').mockReturnValue({ close: vi.fn() })

    emitOpenWiki(wrapper, '重名')
    await flushPromises()

    expect(findNotesByTitle).toHaveBeenCalledWith('重名')
    expect(warning).toHaveBeenCalledWith('标题「重名」对应多篇笔记，请从左侧选择')
    expect(openNote).not.toHaveBeenCalled()
  })

  it('opens the folder-qualified note named by a wiki link', async () => {
    const store = useNotesStore()
    const wrapper = mountView()
    await flushPromises()
    store.selectedNote = noteA
    store.folders = [
      { folderId: 'f1', parentId: null, name: '高数' },
      { folderId: 'f2', parentId: null, name: '积分' },
    ]
    store.notes = [
      {
        noteId: 'n2',
        title: '极限',
        folderId: 'f1',
        updatedAt: '2026-11-29T10:00:00',
        version: 1,
      },
      {
        noteId: 'n3',
        title: '极限',
        folderId: 'f2',
        updatedAt: '2026-11-29T09:00:00',
        version: 1,
      },
    ]
    const openNote = vi.spyOn(store, 'openNote').mockResolvedValue(noteB)

    emitOpenWiki(wrapper, '高数/极限')
    await flushPromises()

    expect(openNote).toHaveBeenCalledWith('n2')
  })

})

describe('NotesView create folder dialog', () => {
  const folderTree = [
    { folderId: 'f1', parentId: null, name: '生物' },
    { folderId: 'f2', parentId: 'f1', name: '化学' },
    { folderId: 'f3', parentId: 'f2', name: '有机' },
  ]

  beforeEach(() => {
    vi.restoreAllMocks()
    vi.clearAllMocks()
    pinia = createPinia()
    setActivePinia(pinia)
    vi.mocked(listFolders).mockResolvedValue({ items: folderTree })
    vi.mocked(listTags).mockResolvedValue({ items: [] })
    vi.mocked(listNotes).mockResolvedValue({ items: [], total: 0, page: 1 })
    vi.mocked(getRagSettings).mockResolvedValue(ragSettings)
    vi.spyOn(ElMessage, 'success').mockReturnValue({ close: vi.fn() })
    vi.spyOn(ElMessage, 'error').mockReturnValue({ close: vi.fn() })
  })

  async function openDialog(wrapper: ReturnType<typeof mountView>) {
    emitCreateFolder(wrapper)
    await nextTick()
    await flushPromises()
  }

  function createButton(wrapper: ReturnType<typeof mountView>) {
    const button = wrapper
      .findAll('.folder-dialog-actions button')
      .find((item) => item.text().includes('创建'))
    if (!button) throw new Error('create button not found')
    return button
  }

  it("defaults the parent to the open note's folder and shows where it will be created", async () => {
    const store = useNotesStore()
    store.selectedNote = { ...noteA, folderId: 'f2' }
    const wrapper = mountView()
    await flushPromises()

    await openDialog(wrapper)

    expect(wrapper.find('.folder-form').exists()).toBe(true)
    const parentSelect = wrapper.findComponent(ElSelect)
    expect(parentSelect.props('modelValue')).toBe('f2')
    expect(
      parentSelect.findAllComponents({ name: 'ElOption' }).map((option) => option.props('label')),
    ).toEqual(['生物', '生物 / 化学', '生物 / 化学 / 有机'])
    expect(wrapper.find('.folder-target').text()).toContain('生物 / 化学')
  })

  it('prefers the current folder filter over the open note folder', async () => {
    const store = useNotesStore()
    store.selectedNote = { ...noteA, folderId: 'f2' }
    store.folderId = 'f3'
    const wrapper = mountView()
    await flushPromises()

    await openDialog(wrapper)

    expect(wrapper.findComponent(ElSelect).props('modelValue')).toBe('f3')
    expect(wrapper.find('.folder-target').text()).toContain('生物 / 化学 / 有机')
  })

  it('creates under the chosen parent with a trimmed name and closes the dialog', async () => {
    const store = useNotesStore()
    store.selectedNote = { ...noteA, folderId: 'f2' }
    const createFolder = vi.spyOn(store, 'createFolder').mockResolvedValue({
      folderId: 'f9',
      parentId: 'f1',
      name: '生态',
    })
    const wrapper = mountView()
    await flushPromises()
    await openDialog(wrapper)

    await wrapper.find('.folder-name-input input').setValue('  生态  ')
    await wrapper.findComponent(ElSelect).vm.$emit('update:modelValue', 'f1')
    await createButton(wrapper).trigger('click')
    await flushPromises()

    expect(createFolder).toHaveBeenCalledWith('生态', 'f1')
    expect(ElMessage.success).toHaveBeenCalledWith('文件夹已创建')
    expect(wrapper.findComponent(ElDialog).props('modelValue')).toBe(false)
  })

  it('creates at the root when there is no folder context and lets the user clear the parent', async () => {
    const store = useNotesStore()
    const createFolder = vi.spyOn(store, 'createFolder').mockResolvedValue({
      folderId: 'f9',
      parentId: null,
      name: '新分类',
    })
    const wrapper = mountView()
    await flushPromises()
    await openDialog(wrapper)

    const parentSelect = wrapper.findComponent(ElSelect)
    expect(parentSelect.props('modelValue')).toBeNull()
    expect(wrapper.find('.folder-target').text()).toContain('根目录（顶层）')

    await wrapper.find('.folder-name-input input').setValue('新分类')
    await createButton(wrapper).trigger('click')
    await flushPromises()

    expect(createFolder).toHaveBeenCalledWith('新分类', null)
  })

  it('maps a cleared parent selection back to the root', async () => {
    const store = useNotesStore()
    store.selectedNote = { ...noteA, folderId: 'f2' }
    const wrapper = mountView()
    await flushPromises()
    await openDialog(wrapper)

    await wrapper.findComponent(ElSelect).vm.$emit('update:modelValue', '')
    await nextTick()

    expect(wrapper.findComponent(ElSelect).props('modelValue')).toBeNull()
    expect(wrapper.find('.folder-target').text()).toContain('根目录（顶层）')
  })

  it('rejects an empty name and a duplicate name at the same level without calling the API', async () => {
    const store = useNotesStore()
    const createFolder = vi.spyOn(store, 'createFolder')
    const wrapper = mountView()
    await flushPromises()
    await openDialog(wrapper)

    await createButton(wrapper).trigger('click')
    await nextTick()
    expect(wrapper.find('.folder-form-error').text()).toContain('名称长度需为 1-50 个字符')
    expect(createFolder).not.toHaveBeenCalled()

    await wrapper.find('.folder-name-input input').setValue('生物')
    await createButton(wrapper).trigger('click')
    await nextTick()
    expect(wrapper.find('.folder-form-error').text()).toContain('同一层级下已存在同名文件夹')
    expect(createFolder).not.toHaveBeenCalled()
  })

  it('starts one level up when the open note folder is already at the depth limit', async () => {
    const deepFolders = ['一', '二', '三', '四', '五'].map((name, index) => ({
      folderId: `l${index + 1}`,
      parentId: index === 0 ? null : `l${index}`,
      name,
    }))
    vi.mocked(listFolders).mockResolvedValue({ items: deepFolders })
    const store = useNotesStore()
    store.selectedNote = { ...noteA, folderId: 'l5' }
    const wrapper = mountView()
    await flushPromises()

    await openDialog(wrapper)

    const parentSelect = wrapper.findComponent(ElSelect)
    expect(parentSelect.props('modelValue')).toBe('l4')
    expect(wrapper.find('.folder-target').text()).toContain('一 / 二 / 三 / 四')
    const options = parentSelect.findAllComponents({ name: 'ElOption' })
    const deepest = options.find((option) => option.props('value') === 'l5')
    expect(deepest?.props('disabled')).toBe(true)
  })

  it('closes without creating when cancelled', async () => {
    const store = useNotesStore()
    const createFolder = vi.spyOn(store, 'createFolder')
    const wrapper = mountView()
    await flushPromises()
    await openDialog(wrapper)

    await wrapper.find('.folder-name-input input').setValue('不创建')
    const cancel = wrapper
      .findAll('.folder-dialog-actions button')
      .find((item) => item.text().includes('取消'))
    await cancel!.trigger('click')
    await nextTick()

    expect(createFolder).not.toHaveBeenCalled()
    expect(wrapper.findComponent(ElDialog).props('modelValue')).toBe(false)
  })
})

describe('NotesView delete flow', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    vi.clearAllMocks()
    pinia = createPinia()
    setActivePinia(pinia)
    vi.mocked(listFolders).mockResolvedValue({ items: [] })
    vi.mocked(listTags).mockResolvedValue({ items: [] })
    vi.mocked(listNotes).mockResolvedValue({ items: [], total: 0, page: 1 })
    vi.mocked(getRagSettings).mockResolvedValue(ragSettings)
    vi.spyOn(ElMessageBox, 'confirm')
    vi.spyOn(ElMessage, 'success').mockReturnValue({ close: vi.fn() })
    vi.spyOn(ElMessage, 'warning').mockReturnValue({ close: vi.fn() })
    vi.spyOn(ElMessage, 'error').mockReturnValue({ close: vi.fn() })
  })

  it('names the note in the confirm dialog and deletes it when unchanged', async () => {
    const store = useNotesStore()
    store.selectedNote = noteA
    vi.mocked(ElMessageBox.confirm).mockResolvedValue('confirm' as never)
    vi.mocked(deleteNoteApi).mockResolvedValue({ deleted: true })
    const wrapper = mountView()
    await flushPromises()

    emitDelete(wrapper, { noteId: noteA.noteId, version: noteA.version })
    await flushPromises()

    expect(ElMessageBox.confirm).toHaveBeenCalledWith(
      '确定删除笔记「极限」？',
      '删除笔记',
      expect.objectContaining({ type: 'warning' }),
    )
    expect(deleteNoteApi).toHaveBeenCalledWith('n1', 3)
    expect(ElMessage.success).toHaveBeenCalledWith('笔记已删除')
    expect(store.selectedNote).toBeNull()
  })

  it('does not delete when the selection changed while the confirm dialog was open', async () => {
    const store = useNotesStore()
    store.selectedNote = noteA
    let resolveConfirm!: (value: unknown) => void
    vi.mocked(ElMessageBox.confirm).mockReturnValue(
      new Promise((resolve) => {
        resolveConfirm = resolve
      }) as never,
    )
    const wrapper = mountView()
    await flushPromises()

    emitDelete(wrapper, { noteId: noteA.noteId, version: noteA.version })
    await nextTick()

    // An in-flight openNote resolves while the modal is still open.
    store.selectedNote = noteB
    resolveConfirm('confirm')
    await flushPromises()

    expect(deleteNoteApi).not.toHaveBeenCalled()
    expect(ElMessage.warning).toHaveBeenCalledWith('当前笔记已切换，已取消删除')
    expect(store.selectedNote).toEqual(noteB)
  })

  it('does not delete when the note version changed while the dialog was open', async () => {
    const store = useNotesStore()
    store.selectedNote = noteA
    let resolveConfirm!: (value: unknown) => void
    vi.mocked(ElMessageBox.confirm).mockReturnValue(
      new Promise((resolve) => {
        resolveConfirm = resolve
      }) as never,
    )
    const wrapper = mountView()
    await flushPromises()

    emitDelete(wrapper, { noteId: noteA.noteId, version: noteA.version })
    await nextTick()

    store.selectedNote = { ...noteA, version: 4 }
    resolveConfirm('confirm')
    await flushPromises()

    expect(deleteNoteApi).not.toHaveBeenCalled()
    expect(ElMessage.warning).toHaveBeenCalledWith('笔记已更新，请重新确认删除')
  })
})

describe('NotesView unsaved changes guard', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    vi.clearAllMocks()
    pinia = createPinia()
    setActivePinia(pinia)
    vi.mocked(listFolders).mockResolvedValue({ items: [] })
    vi.mocked(listTags).mockResolvedValue({ items: [] })
    vi.mocked(listNotes).mockResolvedValue({ items: [], total: 0, page: 1 })
    vi.mocked(getRagSettings).mockResolvedValue(ragSettings)
    vi.spyOn(ElMessageBox, 'confirm')
    vi.spyOn(ElMessage, 'success').mockReturnValue({ close: vi.fn() })
    vi.spyOn(ElMessage, 'error').mockReturnValue({ close: vi.fn() })
  })

  it('asks before switching notes when the editor is dirty and opens on confirm', async () => {
    const store = useNotesStore()
    store.selectedNote = noteA
    const openNote = vi.spyOn(store, 'openNote').mockResolvedValue(noteB)
    vi.mocked(ElMessageBox.confirm).mockResolvedValue('confirm' as never)
    const wrapper = mountView()
    await flushPromises()

    emitDirty(wrapper, true)
    emitSelectNote(wrapper, 'n2')
    await flushPromises()

    expect(ElMessageBox.confirm).toHaveBeenCalledWith(
      '当前笔记有未保存修改，确定切换？',
      '未保存的修改',
      expect.objectContaining({ type: 'warning' }),
    )
    expect(openNote).toHaveBeenCalledWith('n2')
  })

  it('does not switch notes when the dirty confirmation is cancelled', async () => {
    const store = useNotesStore()
    store.selectedNote = noteA
    const openNote = vi.spyOn(store, 'openNote').mockResolvedValue(noteB)
    vi.mocked(ElMessageBox.confirm).mockRejectedValue(new Error('cancel'))
    const wrapper = mountView()
    await flushPromises()

    emitDirty(wrapper, true)
    emitSelectNote(wrapper, 'n2')
    await flushPromises()

    expect(ElMessageBox.confirm).toHaveBeenCalled()
    expect(openNote).not.toHaveBeenCalled()
  })

  it('switches notes without prompting when the editor is clean', async () => {
    const store = useNotesStore()
    store.selectedNote = noteA
    const openNote = vi.spyOn(store, 'openNote').mockResolvedValue(noteB)
    const wrapper = mountView()
    await flushPromises()

    emitSelectNote(wrapper, 'n2')
    await flushPromises()

    expect(ElMessageBox.confirm).not.toHaveBeenCalled()
    expect(openNote).toHaveBeenCalledWith('n2')
  })

  it('asks before creating a note when the editor is dirty and creates on confirm', async () => {
    const store = useNotesStore()
    store.selectedNote = noteA
    const createNote = vi.spyOn(store, 'createNote').mockResolvedValue(noteB)
    vi.mocked(ElMessageBox.confirm).mockResolvedValue('confirm' as never)
    const wrapper = mountView()
    await flushPromises()

    emitDirty(wrapper, true)
    emitNewNote(wrapper)
    await flushPromises()

    expect(ElMessageBox.confirm).toHaveBeenCalledWith(
      '当前笔记有未保存修改，确定新建？',
      '未保存的修改',
      expect.objectContaining({ type: 'warning' }),
    )
    expect(createNote).toHaveBeenCalled()
  })

  it('does not create a note when the dirty confirmation is cancelled', async () => {
    const store = useNotesStore()
    store.selectedNote = noteA
    const createNote = vi.spyOn(store, 'createNote').mockResolvedValue(noteB)
    vi.mocked(ElMessageBox.confirm).mockRejectedValue(new Error('cancel'))
    const wrapper = mountView()
    await flushPromises()

    emitDirty(wrapper, true)
    emitNewNote(wrapper)
    await flushPromises()

    expect(ElMessageBox.confirm).toHaveBeenCalled()
    expect(createNote).not.toHaveBeenCalled()
  })
})

describe('NotesView side panel', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    vi.clearAllMocks()
    pinia = createPinia()
    setActivePinia(pinia)
    workspace.trail = []
    workspace.dirty = false
    vi.mocked(listFolders).mockResolvedValue({ items: [] })
    vi.mocked(listTags).mockResolvedValue({ items: [] })
    vi.mocked(listNotes).mockResolvedValue({ items: [], total: 0, page: 1 })
    vi.mocked(getRagSettings).mockResolvedValue(ragSettings)
    vi.spyOn(ElMessage, 'warning').mockReturnValue({ close: vi.fn() })
    vi.spyOn(ElMessage, 'error').mockReturnValue({ close: vi.fn() })
  })

  it('lists the level 1-3 headings of the open note and scrolls to the clicked one', async () => {
    const store = useNotesStore()
    store.selectedNote = {
      ...noteA,
      contentMd: '# 极限\n\n## 定义\n\n### 例题\n\n#### 习题\n\n正文',
    }
    const wrapper = mountView({ attachTo: document.body })
    await flushPromises()

    const items = wrapper.findAll('.toc li')
    expect(items.map((item) => item.text())).toEqual(['极限', '定义', '例题'])

    const heading = document.createElement('h2')
    heading.textContent = '定义'
    const scrollIntoView = vi.fn()
    heading.scrollIntoView = scrollIntoView
    wrapper.find('.note-editor-panel').element.appendChild(heading)

    await items[1]!.trigger('click')

    expect(scrollIntoView).toHaveBeenCalledWith({ behavior: 'smooth', block: 'start' })
    wrapper.unmount()
  })

  it('shows an outline hint when the open note has no headings', async () => {
    const store = useNotesStore()
    store.selectedNote = { ...noteA, contentMd: '只有正文' }
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.find('.toc').exists()).toBe(false)
    expect(wrapper.find('.side-panel').text()).toContain('这篇笔记还没有小标题')
  })

  it('opens the note behind an outgoing link and a backlink', async () => {
    const store = useNotesStore()
    store.selectedNote = {
      ...noteA,
      outgoingLinks: [{ noteId: 'n2', title: '积分' }],
      backlinks: [{ noteId: 'n3', title: '导数' }],
    }
    const openNote = vi.spyOn(store, 'openNote').mockResolvedValue(noteB)
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.findAll('.side-link').map((link) => link.text())).toEqual(['积分', '导数'])

    await wrapper.findAll('.side-link')[0]!.trigger('click')
    await flushPromises()
    expect(openNote).toHaveBeenCalledWith('n2')

    await wrapper.findAll('.side-link')[1]!.trigger('click')
    await flushPromises()
    expect(openNote).toHaveBeenCalledWith('n3')
  })

  it('reports the read-only index status from the RAG settings', async () => {
    const wrapper = mountView()
    await flushPromises()

    const side = wrapper.find('.side-panel')
    expect(getRagSettings).toHaveBeenCalled()
    expect(side.text()).toContain('索引状态')
    expect(side.text()).toContain('已索引')
    expect(side.text()).toContain('3 / 5')
    expect(side.text()).toContain('待处理')
    expect(side.text()).toContain('失败')
  })

  it('hides the index status when the RAG settings cannot be read', async () => {
    vi.mocked(getRagSettings).mockRejectedValue(new Error('rag unavailable'))
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.find('.side-panel').text()).not.toContain('索引状态')
  })
})

describe('NotesView breadcrumb trail', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    vi.clearAllMocks()
    pinia = createPinia()
    setActivePinia(pinia)
    workspace.trail = []
    workspace.dirty = false
    vi.mocked(listFolders).mockResolvedValue({
      items: [
        { folderId: 'f1', parentId: null, name: '高数' },
        { folderId: 'f2', parentId: 'f1', name: '上册' },
      ],
    })
    vi.mocked(listTags).mockResolvedValue({ items: [] })
    vi.mocked(listNotes).mockResolvedValue({ items: [], total: 0, page: 1 })
    vi.mocked(getRagSettings).mockResolvedValue(ragSettings)
    vi.spyOn(ElMessage, 'error').mockReturnValue({ close: vi.fn() })
  })

  it('fills the shell trail with the folder path and the note title', async () => {
    const store = useNotesStore()
    store.selectedNote = { ...noteA, folderId: 'f2' }
    const wrapper = mountView()
    await flushPromises()

    expect(workspace.trail).toEqual(['高数', '上册', '极限'])

    wrapper.unmount()
    expect(workspace.trail).toEqual([])
  })

  it('keeps the trail empty while no note is selected', async () => {
    const wrapper = mountView()
    await flushPromises()

    expect(workspace.trail).toEqual([])
  })
})

describe('NotesView column collapse', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    vi.clearAllMocks()
    localStorage.clear()
    pinia = createPinia()
    setActivePinia(pinia)
    vi.mocked(listFolders).mockResolvedValue({ items: [] })
    vi.mocked(listTags).mockResolvedValue({ items: [] })
    vi.mocked(listNotes).mockResolvedValue({ items: [], total: 0, page: 1 })
    vi.mocked(getRagSettings).mockResolvedValue(ragSettings)
    vi.spyOn(ElMessage, 'error').mockReturnValue({ close: vi.fn() })
  })

  it('collapses and re-expands the explorer column from the left edge toggle', async () => {
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.find('.explorer-panel').exists()).toBe(true)
    expect(wrapper.find('.col-toggle.is-left').attributes('title')).toBe('收起笔记树')
    expect(wrapper.find('.col-toggle.is-left').attributes('aria-label')).toBe('收起笔记树')

    await wrapper.find('.col-toggle.is-left').trigger('click')

    expect(wrapper.find('.explorer-panel').exists()).toBe(false)
    expect(wrapper.find('.notes-workspace').classes()).toContain('is-no-explorer')
    expect(wrapper.find('.col-toggle.is-left').attributes('title')).toBe('展开笔记树')
    expect(wrapper.find('.col-toggle.is-left').attributes('aria-label')).toBe('展开笔记树')
    expect(localStorage.getItem('campus_notes_explorer_collapsed')).toBe('1')

    await wrapper.find('.col-toggle.is-left').trigger('click')

    expect(wrapper.find('.explorer-panel').exists()).toBe(true)
    expect(wrapper.find('.notes-workspace').classes()).not.toContain('is-no-explorer')
    expect(localStorage.getItem('campus_notes_explorer_collapsed')).toBe('0')
  })

  it('collapses and re-expands the side column from the right edge toggle', async () => {
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.find('.side-panel').exists()).toBe(true)
    expect(wrapper.find('.col-toggle.is-right').attributes('aria-label')).toBe('收起侧栏')

    await wrapper.find('.col-toggle.is-right').trigger('click')

    expect(wrapper.find('.side-panel').exists()).toBe(false)
    expect(wrapper.find('.notes-workspace').classes()).toContain('is-no-side')
    expect(wrapper.find('.col-toggle.is-right').attributes('aria-label')).toBe('展开侧栏')
    expect(localStorage.getItem('campus_notes_side_collapsed')).toBe('1')

    await wrapper.find('.col-toggle.is-right').trigger('click')

    expect(wrapper.find('.side-panel').exists()).toBe(true)
    expect(wrapper.find('.notes-workspace').classes()).not.toContain('is-no-side')
    expect(localStorage.getItem('campus_notes_side_collapsed')).toBe('0')
  })

  it('collapses each column independently', async () => {
    const wrapper = mountView()
    await flushPromises()

    await wrapper.find('.col-toggle.is-left').trigger('click')

    expect(wrapper.find('.explorer-panel').exists()).toBe(false)
    expect(wrapper.find('.side-panel').exists()).toBe(true)
    expect(wrapper.find('.notes-workspace').classes()).not.toContain('is-no-side')

    await wrapper.find('.col-toggle.is-right').trigger('click')

    expect(wrapper.find('.explorer-panel').exists()).toBe(false)
    expect(wrapper.find('.side-panel').exists()).toBe(false)
    expect(wrapper.find('.notes-workspace').classes()).toEqual(
      expect.arrayContaining(['is-no-explorer', 'is-no-side']),
    )
  })

  it('restores the collapsed columns from localStorage on mount', async () => {
    localStorage.setItem('campus_notes_explorer_collapsed', '1')
    localStorage.setItem('campus_notes_side_collapsed', '1')

    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.find('.explorer-panel').exists()).toBe(false)
    expect(wrapper.find('.side-panel').exists()).toBe(false)
    expect(wrapper.find('.notes-workspace').classes()).toEqual(
      expect.arrayContaining(['is-no-explorer', 'is-no-side']),
    )
  })

  it('still collapses both columns when localStorage is unavailable', async () => {
    const originalGetItem = Storage.prototype.getItem
    const originalSetItem = Storage.prototype.setItem
    const collapsedKeys = ['campus_notes_explorer_collapsed', 'campus_notes_side_collapsed']
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(function (
      this: Storage,
      key: string,
    ) {
      if (collapsedKeys.includes(key)) throw new Error('localStorage unavailable')
      return originalGetItem.call(this, key)
    })
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(function (
      this: Storage,
      key: string,
      value: string,
    ) {
      if (collapsedKeys.includes(key)) throw new Error('localStorage unavailable')
      originalSetItem.call(this, key, value)
    })

    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.find('.explorer-panel').exists()).toBe(true)
    expect(wrapper.find('.side-panel').exists()).toBe(true)

    await wrapper.find('.col-toggle.is-left').trigger('click')
    await wrapper.find('.col-toggle.is-right').trigger('click')

    expect(wrapper.find('.explorer-panel').exists()).toBe(false)
    expect(wrapper.find('.side-panel').exists()).toBe(false)
  })
})
