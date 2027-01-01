import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { registerSessionReset } from '@/stores/session'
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
import type { Folder, NoteDetail, NoteSummary, Tag } from '@/api/notes'

const NOTE_PAGE_SIZE = 100

export const useNotesStore = defineStore('notes', () => {
  const folders = ref<Folder[]>([])
  const tags = ref<Tag[]>([])
  const notes = ref<NoteSummary[]>([])
  const total = ref(0)
  const keyword = ref('')
  const folderId = ref<string | null>(null)
  const tagId = ref<string | null>(null)
  const selectedNote = ref<NoteDetail | null>(null)
  const loading = ref(false)
  const lastLinkWarnings = ref<string[]>([])

  // The folder an explicitly created note should go into: the selected folder
  // wins, then the open note's folder, then the root.
  const newNoteFolderId = computed<string | null>(
    () => folderId.value ?? selectedNote.value?.folderId ?? null,
  )

  let latestListRequest = 0
  let latestOpenRequest = 0
  let pendingLoads = 0
  // Bumped on session reset so responses requested by the previous account
  // cannot write that account's data back into the store.
  let sessionEpoch = 0

  // Runs from auth.logout(): nothing of the previous user may stay in memory.
  registerSessionReset(() => {
    sessionEpoch += 1
    latestListRequest += 1
    latestOpenRequest += 1
    pendingLoads = 0
    loading.value = false
    folders.value = []
    tags.value = []
    notes.value = []
    total.value = 0
    keyword.value = ''
    folderId.value = null
    tagId.value = null
    selectedNote.value = null
    lastLinkWarnings.value = []
  })

  function beginLoading(): number {
    pendingLoads += 1
    loading.value = true
    return sessionEpoch
  }

  // Loads started before a session reset must not touch the new session's counter.
  function endLoading(epoch: number) {
    if (epoch !== sessionEpoch) return
    pendingLoads -= 1
    if (pendingLoads <= 0) {
      pendingLoads = 0
      loading.value = false
    }
  }

  async function loadNotes() {
    const requestId = ++latestListRequest
    const epoch = beginLoading()
    try {
      const collected: NoteSummary[] = []
      let page = 1
      let totalCount = 0
      while (true) {
        const result = await listNotes({
          keyword: keyword.value.trim() || undefined,
          tagId: tagId.value ?? undefined,
          page,
          pageSize: NOTE_PAGE_SIZE,
        })
        if (epoch !== sessionEpoch || requestId !== latestListRequest) return
        collected.push(...result.items)
        totalCount = result.total
        if (result.items.length === 0 || collected.length >= totalCount) break
        page += 1
      }
      notes.value = collected
      total.value = totalCount
    } finally {
      endLoading(epoch)
    }
  }

  async function loadWorkspace() {
    const epoch = beginLoading()
    try {
      const [folderResult, tagResult] = await Promise.all([listFolders(), listTags()])
      if (epoch !== sessionEpoch) return
      folders.value = folderResult.items
      tags.value = tagResult.items
      await loadNotes()
    } finally {
      endLoading(epoch)
    }
  }

  async function selectFolder(id: string | null) {
    folderId.value = id
  }

  // Clears only the list filters; callers reload once their own sequence of
  // writes is complete.
  function clearFilters() {
    keyword.value = ''
    tagId.value = null
  }

  async function resetNavigation() {
    folderId.value = null
    clearFilters()
    await loadNotes()
  }

  async function selectTag(id: string | null) {
    tagId.value = tagId.value === id ? null : id
    await loadNotes()
  }

  async function setKeyword(value: string) {
    keyword.value = value.trim()
    await loadNotes()
  }

  async function openNote(id: string) {
    const epoch = sessionEpoch
    const requestId = ++latestOpenRequest
    const note = await getNote(id)
    if (epoch === sessionEpoch && requestId === latestOpenRequest) selectedNote.value = note
    return note
  }

  async function findNotesByTitle(title: string) {
    const matches = new Map<string, NoteSummary>()
    let page = 1
    while (true) {
      const result = await listNotes({
        keyword: title,
        page,
        pageSize: NOTE_PAGE_SIZE,
      })
      for (const note of result.items) {
        if (note.title === title) matches.set(note.noteId, note)
      }
      if (result.items.length === 0 || page * NOTE_PAGE_SIZE >= result.total) break
      page += 1
    }
    return [...matches.values()]
  }

  async function createNote() {
    const saved = await createNoteApi({
      title: '未命名笔记',
      contentMd: '',
      folderId: newNoteFolderId.value,
      tagIds: [],
    })
    // The new note must be visible in the reloaded tree, so drop the filters
    // that could hide it before refreshing.
    clearFilters()
    await loadNotes()
    return openNote(saved.noteId)
  }

  async function saveNote(payload?: {
    title: string
    contentMd: string
    folderId: string | null
    tagIds: string[]
  }) {
    const current = selectedNote.value
    if (!current) throw new Error('未选择笔记')
    lastLinkWarnings.value = []
    const saved = await updateNote(current.noteId, {
      title: payload ? payload.title : current.title,
      contentMd: payload ? payload.contentMd : current.contentMd,
      folderId: payload ? payload.folderId : current.folderId,
      tagIds: payload ? payload.tagIds : current.tags.map((tag) => tag.tagId),
      version: current.version,
    })
    lastLinkWarnings.value = saved.linkWarnings
    await loadNotes()
    return openNote(saved.noteId)
  }

  async function deleteNote(expected?: { noteId: string; version: number }) {
    const current = selectedNote.value
    if (!current) throw new Error('未选择笔记')
    // Guard against deleting a note other than the one the user confirmed:
    // an in-flight openNote may have replaced the selection by now.
    if (expected && (current.noteId !== expected.noteId || current.version !== expected.version)) {
      throw new Error('笔记已更新，请重新确认删除')
    }
    await deleteNoteApi(current.noteId, current.version)
    selectedNote.value = null
    await loadNotes()
  }

  // The caller may pick an explicit parent (including the root as null). When
  // it does not, reuse the new-note rule: current folder filter, then the open
  // note's folder, then the root — an open note is enough context to nest.
  async function createFolder(name: string, parentId: string | null = newNoteFolderId.value) {
    const created = await createFolderApi({ name, parentId })
    clearFilters()
    const result = await listFolders()
    folders.value = result.items
    folderId.value = created.folderId
    await loadNotes()
    return created
  }

  async function createTag(name: string) {
    const created = await createTagApi({ name })
    const result = await listTags()
    tags.value = result.items
    return created
  }

  return {
    folders,
    tags,
    notes,
    total,
    keyword,
    folderId,
    tagId,
    selectedNote,
    loading,
    lastLinkWarnings,
    newNoteFolderId,
    loadWorkspace,
    loadNotes,
    selectFolder,
    resetNavigation,
    selectTag,
    setKeyword,
    clearFilters,
    openNote,
    findNotesByTitle,
    createNote,
    saveNote,
    deleteNote,
    createFolder,
    createTag,
  }
})
