import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useNotesStore } from '@/stores/notes'
import { resetSessionState } from '@/stores/session'
import {
  createFolder as createFolderApi,
  createNote as createNoteApi,
  createTag as createTagApi,
  deleteNote as deleteNoteApi,
  getNote,
  listFolders,
  listNotes,
  listTags,
  updateNote,
} from '@/api/notes'
import type { Folder, NoteDetail, NoteList, NoteSummary, Tag } from '@/api/notes'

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

const folder: Folder = { folderId: 'f1', parentId: null, name: '高数' }
const tag: Tag = { tagId: 't1', name: 'Java' }
const summary: NoteSummary = {
  noteId: 'n1',
  title: '极限',
  folderId: 'f1',
  updatedAt: '2026-11-26T10:00:00',
  version: 1,
}
const detail: NoteDetail = {
  noteId: 'n1',
  title: '极限',
  contentMd: '# 极限',
  folderId: 'f1',
  version: 3,
  indexStatus: 'PENDING',
  tags: [tag],
  outgoingLinks: [],
  backlinks: [],
}

function emptyList(): NoteList {
  return { items: [], total: 0, page: 1 }
}

function mockWorkspace() {
  vi.mocked(listFolders).mockResolvedValue({ items: [folder] })
  vi.mocked(listTags).mockResolvedValue({ items: [tag] })
  vi.mocked(listNotes).mockResolvedValue({ items: [summary], total: 1, page: 1 })
}

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((res) => {
    resolve = res
  })
  return { promise, resolve }
}

describe('notes store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.resetAllMocks()
  })

  it('loadWorkspace loads folders, tags, then all notes without a folder filter', async () => {
    mockWorkspace()
    const store = useNotesStore()

    await store.loadWorkspace()

    expect(store.folders).toEqual([folder])
    expect(store.tags).toEqual([tag])
    expect(store.notes).toEqual([summary])
    expect(store.total).toBe(1)
    expect(store.loading).toBe(false)
    expect(listNotes).toHaveBeenCalledWith({
      keyword: undefined,
      tagId: undefined,
      page: 1,
      pageSize: 100,
    })
    const folderCall = vi.mocked(listFolders).mock.invocationCallOrder[0] ?? 0
    const noteCall = vi.mocked(listNotes).mock.invocationCallOrder[0] ?? 0
    expect(noteCall).toBeGreaterThan(folderCall)
  })

  it('loadWorkspace propagates errors and resets loading', async () => {
    vi.mocked(listFolders).mockRejectedValue(new Error('boom'))
    vi.mocked(listTags).mockResolvedValue({ items: [] })
    const store = useNotesStore()

    await expect(store.loadWorkspace()).rejects.toThrow('boom')

    expect(store.loading).toBe(false)
    expect(listNotes).not.toHaveBeenCalled()
  })

  it('loadNotes loads every page of notes', async () => {
    const allNotes = Array.from({ length: 150 }, (_, index) => ({
      ...summary,
      noteId: `n${index + 1}`,
    }))
    vi.mocked(listNotes)
      .mockResolvedValueOnce({ items: allNotes.slice(0, 100), total: 150, page: 1 })
      .mockResolvedValueOnce({ items: allNotes.slice(100), total: 150, page: 2 })
    const store = useNotesStore()

    await store.loadNotes()

    expect(store.notes).toHaveLength(150)
    expect(store.notes).toEqual(allNotes)
    expect(store.total).toBe(150)
    expect(listNotes).toHaveBeenNthCalledWith(1, {
      keyword: undefined,
      tagId: undefined,
      page: 1,
      pageSize: 100,
    })
    expect(listNotes).toHaveBeenNthCalledWith(2, {
      keyword: undefined,
      tagId: undefined,
      page: 2,
      pageSize: 100,
    })
  })

  it('loadNotes stops paging when a page returns no items even if total is larger', async () => {
    vi.mocked(listNotes)
      .mockResolvedValueOnce({ items: [summary], total: 5, page: 1 })
      .mockResolvedValueOnce({ items: [], total: 5, page: 2 })
    const store = useNotesStore()

    await store.loadNotes()

    expect(listNotes).toHaveBeenCalledTimes(2)
    expect(store.notes).toEqual([summary])
    expect(store.total).toBe(5)
  })

  it('loadNotes sets loading while in flight and resets it after', async () => {
    let resolve!: (value: NoteList) => void
    vi.mocked(listNotes).mockReturnValue(
      new Promise((res) => {
        resolve = res
      }),
    )
    const store = useNotesStore()

    const pending = store.loadNotes()
    expect(store.loading).toBe(true)

    resolve(emptyList())
    await pending

    expect(store.loading).toBe(false)
  })

  it('loadNotes propagates errors and resets loading', async () => {
    vi.mocked(listNotes).mockRejectedValue(new Error('list failed'))
    const store = useNotesStore()

    await expect(store.loadNotes()).rejects.toThrow('list failed')

    expect(store.loading).toBe(false)
  })

  it('ignores a stale list response that resolves after the latest one', async () => {
    const stale = deferred<NoteList>()
    const latest = deferred<NoteList>()
    vi.mocked(listNotes).mockReturnValueOnce(stale.promise).mockReturnValueOnce(latest.promise)
    const store = useNotesStore()
    const staleLoad = store.loadNotes()
    store.keyword = '积分'
    const latestLoad = store.loadNotes()

    const current: NoteSummary = { ...summary, noteId: 'n2', title: '积分' }
    latest.resolve({ items: [current], total: 1, page: 1 })
    await latestLoad

    expect(store.notes).toEqual([current])
    expect(store.total).toBe(1)

    stale.resolve({ items: [summary], total: 9, page: 1 })
    await staleLoad

    expect(store.notes).toEqual([current])
    expect(store.total).toBe(1)
    expect(store.loading).toBe(false)
  })

  it('keeps loading until the latest overlapping list request finishes', async () => {
    const first = deferred<NoteList>()
    const second = deferred<NoteList>()
    vi.mocked(listNotes).mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)
    const store = useNotesStore()
    const firstLoad = store.loadNotes()
    const secondLoad = store.loadNotes()

    first.resolve(emptyList())
    await firstLoad
    expect(store.loading).toBe(true)

    second.resolve({ items: [summary], total: 1, page: 1 })
    await secondLoad
    expect(store.loading).toBe(false)
    expect(store.notes).toEqual([summary])
  })

  it('findNotesByTitle scans every result page and keeps exact title matches', async () => {
    const firstPage = Array.from({ length: 100 }, (_, index) => ({
      ...summary,
      noteId: `p${index}`,
      title: `其他 ${index}`,
    }))
    const match: NoteSummary = { ...summary, noteId: 'n3', title: '目标' }
    vi.mocked(listNotes)
      .mockResolvedValueOnce({ items: firstPage, total: 101, page: 1 })
      .mockResolvedValueOnce({ items: [match], total: 101, page: 2 })
    const store = useNotesStore()

    const matches = await store.findNotesByTitle('目标')

    expect(matches).toEqual([match])
    expect(listNotes).toHaveBeenNthCalledWith(1, {
      keyword: '目标',
      page: 1,
      pageSize: 100,
    })
    expect(listNotes).toHaveBeenNthCalledWith(2, {
      keyword: '目标',
      page: 2,
      pageSize: 100,
    })
  })

  it('selectFolder sets the creation target without listing notes', async () => {
    const store = useNotesStore()
    store.keyword = '极限'
    store.tagId = 't1'

    await store.selectFolder('f1')

    expect(store.folderId).toBe('f1')
    expect(listNotes).not.toHaveBeenCalled()
  })

  it('resetNavigation clears every selection and reloads notes', async () => {
    mockWorkspace()
    const store = useNotesStore()
    store.folderId = 'f1'
    store.keyword = '极限'
    store.tagId = 't1'
    vi.mocked(listNotes).mockResolvedValue(emptyList())

    await store.resetNavigation()

    expect(store.folderId).toBeNull()
    expect(store.keyword).toBe('')
    expect(store.tagId).toBeNull()
    expect(listNotes).toHaveBeenLastCalledWith({
      keyword: undefined,
      tagId: undefined,
      page: 1,
      pageSize: 100,
    })
  })

  it('selectTag toggles the tag filter and keeps the folder target', async () => {
    const store = useNotesStore()
    store.folderId = 'f1'
    vi.mocked(listNotes).mockResolvedValue(emptyList())

    await store.selectTag('t1')

    expect(store.tagId).toBe('t1')
    expect(store.folderId).toBe('f1')
    expect(listNotes).toHaveBeenLastCalledWith({
      keyword: undefined,
      tagId: 't1',
      page: 1,
      pageSize: 100,
    })

    await store.selectTag('t1')

    expect(store.tagId).toBeNull()
    expect(store.folderId).toBe('f1')
    expect(listNotes).toHaveBeenLastCalledWith({
      keyword: undefined,
      tagId: undefined,
      page: 1,
      pageSize: 100,
    })
    expect(listNotes).toHaveBeenCalledTimes(2)
  })

  it('setKeyword trims and reloads', async () => {
    mockWorkspace()
    const store = useNotesStore()
    vi.mocked(listNotes).mockResolvedValue(emptyList())

    await store.setKeyword('  极限  ')

    expect(store.keyword).toBe('极限')
    expect(listNotes).toHaveBeenLastCalledWith({
      keyword: '极限',
      tagId: undefined,
      page: 1,
      pageSize: 100,
    })
  })

  it('setKeyword with blank text clears the keyword filter', async () => {
    mockWorkspace()
    const store = useNotesStore()
    store.keyword = '极限'
    vi.mocked(listNotes).mockResolvedValue(emptyList())

    await store.setKeyword('   ')

    expect(store.keyword).toBe('')
    expect(listNotes).toHaveBeenLastCalledWith({
      keyword: undefined,
      tagId: undefined,
      page: 1,
      pageSize: 100,
    })
  })

  it('openNote fetches the detail into selectedNote without changing the folder target', async () => {
    const otherFolderDetail: NoteDetail = { ...detail, folderId: 'f2' }
    vi.mocked(getNote).mockResolvedValue(otherFolderDetail)
    const store = useNotesStore()
    store.folderId = 'f9'

    await store.openNote('n1')

    expect(getNote).toHaveBeenCalledWith('n1')
    expect(store.selectedNote).toEqual(otherFolderDetail)
    expect(store.folderId).toBe('f9')
  })

  it('newNoteFolderId prefers the explicit folder, then the selected note folder, then null', async () => {
    vi.mocked(getNote).mockResolvedValue(detail)
    const store = useNotesStore()
    store.folderId = 'f9'
    await store.openNote('n1')

    expect(store.newNoteFolderId).toBe('f9')

    store.folderId = null
    expect(store.newNoteFolderId).toBe('f1')

    store.selectedNote = null
    expect(store.newNoteFolderId).toBeNull()
  })

  it('ignores a stale note detail that resolves after a newer selection', async () => {
    const stale = deferred<NoteDetail>()
    const latest = deferred<NoteDetail>()
    vi.mocked(getNote).mockReturnValueOnce(stale.promise).mockReturnValueOnce(latest.promise)
    const store = useNotesStore()

    const staleOpen = store.openNote('n1')
    const latestOpen = store.openNote('n2')
    const current: NoteDetail = { ...detail, noteId: 'n2', title: '积分' }
    latest.resolve(current)
    await latestOpen

    expect(store.selectedNote).toEqual(current)

    const previous: NoteDetail = { ...detail, noteId: 'n1', title: '极限' }
    stale.resolve(previous)
    await expect(staleOpen).resolves.toEqual(previous)

    expect(store.selectedNote).toEqual(current)
  })

  it('createNote creates in the explicit folder, clears filters, reloads, then opens it', async () => {
    const createdDetail: NoteDetail = { ...detail, noteId: 'n9', version: 1 }
    vi.mocked(createNoteApi).mockResolvedValue({
      noteId: 'n9',
      version: 1,
      indexStatus: 'PENDING',
      linkWarnings: [],
    })
    vi.mocked(listNotes).mockResolvedValue({ items: [summary], total: 1, page: 1 })
    vi.mocked(getNote).mockResolvedValue(createdDetail)
    const store = useNotesStore()
    store.folderId = 'f1'
    store.keyword = '极限'
    store.tagId = 't1'

    const result = await store.createNote()

    expect(createNoteApi).toHaveBeenCalledWith({
      title: '未命名笔记',
      contentMd: '',
      folderId: 'f1',
      tagIds: [],
    })
    expect(store.keyword).toBe('')
    expect(store.tagId).toBeNull()
    expect(listNotes).toHaveBeenCalledWith({
      keyword: undefined,
      tagId: undefined,
      page: 1,
      pageSize: 100,
    })
    expect(getNote).toHaveBeenCalledWith('n9')
    expect(store.selectedNote).toEqual(createdDetail)
    expect(result).toEqual(createdDetail)
    const createCall = vi.mocked(createNoteApi).mock.invocationCallOrder[0] ?? 0
    const listCall = vi.mocked(listNotes).mock.invocationCallOrder[0] ?? 0
    const openCall = vi.mocked(getNote).mock.invocationCallOrder[0] ?? 0
    expect(listCall).toBeGreaterThan(createCall)
    expect(openCall).toBeGreaterThan(listCall)
  })

  it('createNote falls back to the selected note folder when no explicit folder is set', async () => {
    vi.mocked(createNoteApi).mockResolvedValue({
      noteId: 'n9',
      version: 1,
      indexStatus: 'PENDING',
      linkWarnings: [],
    })
    vi.mocked(listNotes).mockResolvedValue(emptyList())
    vi.mocked(getNote).mockResolvedValue({ ...detail, noteId: 'n9' })
    const store = useNotesStore()
    store.selectedNote = detail

    await store.createNote()

    expect(createNoteApi).toHaveBeenCalledWith({
      title: '未命名笔记',
      contentMd: '',
      folderId: 'f1',
      tagIds: [],
    })
  })

  it('createNote uses a null folder when neither an explicit nor a note folder exists', async () => {
    vi.mocked(createNoteApi).mockResolvedValue({
      noteId: 'n9',
      version: 1,
      indexStatus: 'PENDING',
      linkWarnings: [],
    })
    vi.mocked(listNotes).mockResolvedValue(emptyList())
    vi.mocked(getNote).mockResolvedValue({ ...detail, noteId: 'n9' })
    const store = useNotesStore()

    await store.createNote()

    expect(createNoteApi).toHaveBeenCalledWith({
      title: '未命名笔记',
      contentMd: '',
      folderId: null,
      tagIds: [],
    })
  })

  it('saveNote PUTs the selected note version then reloads and reopens it', async () => {
    const edited: NoteDetail = { ...detail, title: '极限 2' }
    const saved: NoteDetail = { ...edited, version: 4 }
    vi.mocked(updateNote).mockResolvedValue({
      noteId: 'n1',
      version: 4,
      indexStatus: 'PENDING',
      linkWarnings: [],
    })
    vi.mocked(listNotes).mockResolvedValue({ items: [summary], total: 1, page: 1 })
    vi.mocked(getNote).mockResolvedValue(saved)
    const store = useNotesStore()
    store.selectedNote = edited

    const result = await store.saveNote()

    expect(updateNote).toHaveBeenCalledWith('n1', {
      title: '极限 2',
      contentMd: '# 极限',
      folderId: 'f1',
      tagIds: ['t1'],
      version: 3,
    })
    expect(store.selectedNote).toEqual(saved)
    expect(result).toEqual(saved)
  })

  it('saveNote preserves the explicit folder target even when the saved detail has another folder', async () => {
    const saved: NoteDetail = { ...detail, version: 4, folderId: 'f2' }
    vi.mocked(updateNote).mockResolvedValue({
      noteId: 'n1',
      version: 4,
      indexStatus: 'PENDING',
      linkWarnings: [],
    })
    vi.mocked(listNotes).mockResolvedValue({ items: [summary], total: 1, page: 1 })
    vi.mocked(getNote).mockResolvedValue(saved)
    const store = useNotesStore()
    store.folderId = 'f1'
    store.selectedNote = detail

    await store.saveNote()

    expect(updateNote).toHaveBeenCalledWith('n1', {
      title: '极限',
      contentMd: '# 极限',
      folderId: 'f1',
      tagIds: ['t1'],
      version: 3,
    })
    expect(store.folderId).toBe('f1')
    expect(store.selectedNote).toEqual(saved)
  })

  it('saveNote uses the provided payload instead of the selected note fields', async () => {
    const saved: NoteDetail = { ...detail, title: '极限 3', version: 4, folderId: null }
    vi.mocked(updateNote).mockResolvedValue({
      noteId: 'n1',
      version: 4,
      indexStatus: 'PENDING',
      linkWarnings: [],
    })
    vi.mocked(listNotes).mockResolvedValue({ items: [summary], total: 1, page: 1 })
    vi.mocked(getNote).mockResolvedValue(saved)
    const store = useNotesStore()
    store.selectedNote = detail

    const result = await store.saveNote({
      title: '极限 3',
      contentMd: '## 更新',
      folderId: null,
      tagIds: ['t2'],
    })

    expect(updateNote).toHaveBeenCalledWith('n1', {
      title: '极限 3',
      contentMd: '## 更新',
      folderId: null,
      tagIds: ['t2'],
      version: 3,
    })
    expect(store.selectedNote).toEqual(saved)
    expect(result).toEqual(saved)
  })

  it('saveNote rejects when no note is selected even with a payload', async () => {
    const store = useNotesStore()

    await expect(
      store.saveNote({ title: '标题', contentMd: '', folderId: null, tagIds: [] }),
    ).rejects.toThrow('未选择笔记')

    expect(updateNote).not.toHaveBeenCalled()
  })

  it('saveNote rejects when no note is selected', async () => {
    const store = useNotesStore()

    await expect(store.saveNote()).rejects.toThrow('未选择笔记')

    expect(updateNote).not.toHaveBeenCalled()
  })

  it('saveNote propagates errors', async () => {
    vi.mocked(updateNote).mockRejectedValue(new Error('笔记已更新'))
    const store = useNotesStore()
    store.selectedNote = detail

    await expect(store.saveNote()).rejects.toThrow('笔记已更新')

    expect(store.selectedNote).toEqual(detail)
    expect(listNotes).not.toHaveBeenCalled()
  })

  it('deleteNote deletes with the current version, clears selection and reloads', async () => {
    vi.mocked(deleteNoteApi).mockResolvedValue({ deleted: true })
    vi.mocked(listNotes).mockResolvedValue(emptyList())
    const store = useNotesStore()
    store.selectedNote = detail

    await store.deleteNote()

    expect(deleteNoteApi).toHaveBeenCalledWith('n1', 3)
    expect(store.selectedNote).toBeNull()
    expect(listNotes).toHaveBeenCalledTimes(1)
  })

  it('deleteNote deletes when the expected identity still matches', async () => {
    vi.mocked(deleteNoteApi).mockResolvedValue({ deleted: true })
    vi.mocked(listNotes).mockResolvedValue(emptyList())
    const store = useNotesStore()
    store.selectedNote = detail

    await store.deleteNote({ noteId: 'n1', version: 3 })

    expect(deleteNoteApi).toHaveBeenCalledWith('n1', 3)
    expect(store.selectedNote).toBeNull()
  })

  it('deleteNote refuses a different note than the confirmed one', async () => {
    const other: NoteDetail = { ...detail, noteId: 'n2', title: '积分' }
    const store = useNotesStore()
    store.selectedNote = other

    await expect(store.deleteNote({ noteId: 'n1', version: 3 })).rejects.toThrow(
      '笔记已更新，请重新确认删除',
    )

    expect(deleteNoteApi).not.toHaveBeenCalled()
    expect(store.selectedNote).toEqual(other)
  })

  it('deleteNote refuses a stale confirmed version', async () => {
    const store = useNotesStore()
    store.selectedNote = detail

    await expect(store.deleteNote({ noteId: 'n1', version: 2 })).rejects.toThrow(
      '笔记已更新，请重新确认删除',
    )

    expect(deleteNoteApi).not.toHaveBeenCalled()
    expect(store.selectedNote).toEqual(detail)
  })

  it('deleteNote propagates errors and keeps the selection', async () => {
    vi.mocked(deleteNoteApi).mockRejectedValue(new Error('版本冲突'))
    const store = useNotesStore()
    store.selectedNote = detail

    await expect(store.deleteNote()).rejects.toThrow('版本冲突')

    expect(store.selectedNote).toEqual(detail)
    expect(listNotes).not.toHaveBeenCalled()
  })

  it('deleteNote rejects when no note is selected', async () => {
    const store = useNotesStore()

    await expect(store.deleteNote()).rejects.toThrow('未选择笔记')

    expect(deleteNoteApi).not.toHaveBeenCalled()
  })

  it('createFolder posts under the explicit folder, clears filters and targets the new folder', async () => {
    const created: Folder = { folderId: 'f2', parentId: 'f1', name: '英语' }
    vi.mocked(createFolderApi).mockResolvedValue(created)
    vi.mocked(listFolders).mockResolvedValue({ items: [folder, created] })
    vi.mocked(listNotes).mockResolvedValue(emptyList())
    const store = useNotesStore()
    store.folderId = 'f1'
    store.keyword = '极限'
    store.tagId = 't1'

    const result = await store.createFolder('英语')

    expect(createFolderApi).toHaveBeenCalledWith({ name: '英语', parentId: 'f1' })
    expect(store.keyword).toBe('')
    expect(store.tagId).toBeNull()
    expect(store.folders).toEqual([folder, created])
    expect(store.folderId).toBe('f2')
    expect(listNotes).toHaveBeenCalledWith({
      keyword: undefined,
      tagId: undefined,
      page: 1,
      pageSize: 100,
    })
    expect(result).toEqual(created)
    const createCall = vi.mocked(createFolderApi).mock.invocationCallOrder[0] ?? 0
    const foldersCall = vi.mocked(listFolders).mock.invocationCallOrder[0] ?? 0
    const notesCall = vi.mocked(listNotes).mock.invocationCallOrder[0] ?? 0
    expect(foldersCall).toBeGreaterThan(createCall)
    expect(notesCall).toBeGreaterThan(foldersCall)
  })

  it('createFolder uses a null parent at the root', async () => {
    const created: Folder = { folderId: 'f2', parentId: null, name: '英语' }
    vi.mocked(createFolderApi).mockResolvedValue(created)
    vi.mocked(listFolders).mockResolvedValue({ items: [created] })
    vi.mocked(listNotes).mockResolvedValue(emptyList())
    const store = useNotesStore()

    await store.createFolder('英语')

    expect(createFolderApi).toHaveBeenCalledWith({ name: '英语', parentId: null })
    expect(store.folderId).toBe('f2')
  })

  it('createFolder falls back to the open note folder when no folder filter is set', async () => {
    const created: Folder = { folderId: 'f2', parentId: 'f1', name: '英语' }
    vi.mocked(createFolderApi).mockResolvedValue(created)
    vi.mocked(listFolders).mockResolvedValue({ items: [folder, created] })
    vi.mocked(listNotes).mockResolvedValue(emptyList())
    const store = useNotesStore()
    store.selectedNote = detail

    await store.createFolder('英语')

    expect(createFolderApi).toHaveBeenCalledWith({ name: '英语', parentId: 'f1' })
    expect(store.folderId).toBe('f2')
  })

  it('createFolder respects an explicit parent, including a null root override', async () => {
    const created: Folder = { folderId: 'f2', parentId: null, name: '英语' }
    vi.mocked(createFolderApi).mockResolvedValue(created)
    vi.mocked(listFolders).mockResolvedValue({ items: [folder, created] })
    vi.mocked(listNotes).mockResolvedValue(emptyList())
    const store = useNotesStore()
    store.folderId = 'f1'
    store.selectedNote = detail

    await store.createFolder('英语', null)

    expect(createFolderApi).toHaveBeenCalledWith({ name: '英语', parentId: null })
    expect(store.folderId).toBe('f2')
  })

  it('createTag posts the tag and refreshes tags', async () => {
    const created: Tag = { tagId: 't2', name: '算法' }
    vi.mocked(createTagApi).mockResolvedValue(created)
    vi.mocked(listTags).mockResolvedValue({ items: [tag, created] })
    const store = useNotesStore()

    const result = await store.createTag('算法')

    expect(createTagApi).toHaveBeenCalledWith({ name: '算法' })
    expect(store.tags).toEqual([tag, created])
    expect(result).toEqual(created)
  })

  it('session reset clears every user-scoped field', async () => {
    mockWorkspace()
    const store = useNotesStore()
    await store.loadWorkspace()
    vi.mocked(getNote).mockResolvedValue(detail)
    await store.openNote('n1')
    store.selectFolder('f1')

    resetSessionState()

    expect(store.selectedNote).toBeNull()
    expect(store.notes).toEqual([])
    expect(store.folders).toEqual([])
    expect(store.tags).toEqual([])
    expect(store.total).toBe(0)
    expect(store.keyword).toBe('')
    expect(store.folderId).toBeNull()
    expect(store.lastLinkWarnings).toEqual([])
    expect(store.loading).toBe(false)
  })

  it('session reset discards list and detail responses that resolve afterwards', async () => {
    const list = deferred<NoteList>()
    const detailRequest = deferred<NoteDetail>()
    vi.mocked(listFolders).mockResolvedValue({ items: [] })
    vi.mocked(listTags).mockResolvedValue({ items: [] })
    vi.mocked(listNotes).mockReturnValue(list.promise)
    vi.mocked(getNote).mockReturnValue(detailRequest.promise)
    const store = useNotesStore()
    const workspace = store.loadWorkspace()
    const opening = store.openNote('n1')

    resetSessionState()
    list.resolve({ items: [summary], total: 1, page: 1 })
    detailRequest.resolve(detail)
    await workspace
    await opening

    expect(store.notes).toEqual([])
    expect(store.selectedNote).toBeNull()
    expect(store.loading).toBe(false)
  })

  it('a load finished from the previous session does not clear the new session loading flag', async () => {
    const stale = deferred<NoteList>()
    vi.mocked(listNotes).mockReturnValueOnce(stale.promise)
    const store = useNotesStore()
    const staleLoad = store.loadNotes()

    resetSessionState()
    const fresh = deferred<NoteList>()
    vi.mocked(listNotes).mockReturnValueOnce(fresh.promise)
    const freshLoad = store.loadNotes()
    expect(store.loading).toBe(true)

    stale.resolve(emptyList())
    await staleLoad
    expect(store.loading).toBe(true)

    fresh.resolve(emptyList())
    await freshLoad
    expect(store.loading).toBe(false)
  })

  it('createTag propagates errors', async () => {
    vi.mocked(createTagApi).mockRejectedValue(new Error('标签已存在'))
    const store = useNotesStore()

    await expect(store.createTag('重复')).rejects.toThrow('标签已存在')

    expect(store.tags).toEqual([])
  })
})
