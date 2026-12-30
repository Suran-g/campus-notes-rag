<script setup lang="ts">
import '@/utils/markdownConfig'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Menu } from '@element-plus/icons-vue'
import AppLayout from '@/components/AppLayout.vue'
import NoteEditor from '@/components/NoteEditor.vue'
import NoteExplorer from '@/components/NoteExplorer.vue'
import { useNotesStore } from '@/stores/notes'
import { workspace } from '@/state/workspace'
import { toErrorMessage } from '@/utils/errors'
import { parseWikiTarget, resolveWikiTarget } from '@/utils/wikiLinks'

interface NoteSavePayload {
  title: string
  contentMd: string
  folderId: string | null
  tagIds: string[]
  version: number
}

interface NoteDeletePayload {
  noteId: string
  version: number
}

const notes = useNotesStore()
const route = useRoute()
const saving = ref(false)
const editorDirty = ref(false)
const explorerOpen = ref(false)

const selectedNoteId = computed(() => notes.selectedNote?.noteId ?? null)

// 状态栏（AppLayout）读取 workspace.dirty，这里把编辑器的脏标记同步过去。
watch(editorDirty, (dirty) => {
  workspace.dirty = dirty
})

onBeforeUnmount(() => {
  workspace.dirty = false
})

async function runNotesAction(action: () => Promise<unknown>) {
  try {
    await action()
  } catch (error) {
    ElMessage.error(toErrorMessage(error, '操作失败，请稍后重试'))
  }
}

async function promptName(title: string): Promise<string | null> {
  try {
    const { value } = await ElMessageBox.prompt('请输入名称', title, {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      inputPlaceholder: '1-50 个字符',
      inputValidator: (value) => {
        const length = value.trim().length
        return length >= 1 && length <= 50 ? true : '名称长度需为 1-50 个字符'
      },
    })
    return value.trim()
  } catch {
    return null
  }
}

async function handleSelectAll() {
  await runNotesAction(() => notes.resetNavigation())
}

function handleSelectFolder(folderId: string) {
  // The explorer already shows the full note tree, so selecting a folder only
  // records the target; it does not need an API call.
  notes.selectFolder(folderId)
}

async function handleSelectTag(tagId: string) {
  await runNotesAction(() => notes.selectTag(tagId))
}

async function handleSearch(keyword: string) {
  await runNotesAction(() => notes.setKeyword(keyword))
}

async function confirmDiscardDirty(action: '切换' | '新建'): Promise<boolean> {
  if (!editorDirty.value) return true
  try {
    await ElMessageBox.confirm(`当前笔记有未保存修改，确定${action}？`, '未保存的修改', {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      type: 'warning',
    })
    return true
  } catch {
    return false
  }
}

async function handleNewNote() {
  if (!(await confirmDiscardDirty('新建'))) return
  await runNotesAction(() => notes.createNote())
  explorerOpen.value = false
}

async function handleSelectNote(noteId: string) {
  if (!(await confirmDiscardDirty('切换'))) return
  await runNotesAction(() => notes.openNote(noteId))
  explorerOpen.value = false
}

async function handleOpenWiki(target: string) {
  const normalized = target.trim()
  if (!normalized) return
  await runNotesAction(async () => {
    const { title } = parseWikiTarget(normalized)
    const hasActiveFilters = !!notes.keyword || !!notes.tagId
    // The explorer list is not filtered by folder, so it is a complete source
    // whenever no keyword/tag filter is active. Otherwise query the API for
    // every note sharing the parsed title before resolving.
    let candidates =
      hasActiveFilters || !title ? [] : notes.notes.filter((note) => note.title === title)
    if (title && candidates.length === 0) {
      candidates = await notes.findNotesByTitle(title)
    }
    const resolution = resolveWikiTarget(
      normalized,
      candidates,
      notes.folders,
      notes.selectedNote?.folderId ?? null,
    )
    if (resolution.status === 'missing') {
      ElMessage.warning(`未找到笔记：${normalized}`)
      return
    }
    if (resolution.status === 'ambiguous') {
      ElMessage.warning(`标题「${resolution.title}」对应多篇笔记，请从左侧选择`)
      return
    }
    await handleSelectNote(resolution.note.noteId)
  })
}

async function handleSave(payload: NoteSavePayload) {
  saving.value = true
  try {
    await notes.saveNote(payload)
    ElMessage.success('笔记已保存')
    if (notes.lastLinkWarnings.length) {
      ElMessage.warning(`链接提示：${notes.lastLinkWarnings.join('；')}`)
    }
  } catch (error) {
    const message = toErrorMessage(error, '操作失败，请稍后重试')
    if (message.includes('版本冲突')) {
      ElMessage.warning('笔记已更新，正在重新加载')
      const noteId = notes.selectedNote?.noteId
      if (noteId) {
        try {
          await notes.openNote(noteId)
        } catch (reloadError) {
          ElMessage.error(toErrorMessage(reloadError, '操作失败，请稍后重试'))
        }
      }
    } else {
      ElMessage.error(message)
    }
  } finally {
    saving.value = false
  }
}

async function handleDelete(payload: NoteDeletePayload) {
  const current = notes.selectedNote
  if (!current || current.noteId !== payload.noteId) return
  try {
    await ElMessageBox.confirm(`确定删除笔记「${current.title}」？`, '删除笔记', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  // The selection can change while the dialog is open (an in-flight openNote
  // may resolve and replace it), so re-check right before deleting. There is
  // no await between this check and store.deleteNote reading the selection.
  const latest = notes.selectedNote
  if (!latest || latest.noteId !== payload.noteId) {
    ElMessage.warning('当前笔记已切换，已取消删除')
    return
  }
  if (latest.version !== payload.version) {
    ElMessage.warning('笔记已更新，请重新确认删除')
    return
  }
  saving.value = true
  try {
    await notes.deleteNote({ noteId: payload.noteId, version: payload.version })
    ElMessage.success('笔记已删除')
  } catch (error) {
    ElMessage.error(toErrorMessage(error, '操作失败，请稍后重试'))
  } finally {
    saving.value = false
  }
}

async function handleCreateFolder() {
  const name = await promptName('新建文件夹')
  if (name === null) return
  try {
    await notes.createFolder(name)
    ElMessage.success('文件夹已创建')
  } catch (error) {
    ElMessage.error(toErrorMessage(error, '操作失败，请稍后重试'))
  }
}

async function handleCreateTag() {
  const name = await promptName('新建标签')
  if (name === null) return
  try {
    await notes.createTag(name)
    ElMessage.success('标签已创建')
  } catch (error) {
    ElMessage.error(toErrorMessage(error, '操作失败，请稍后重试'))
  }
}

const explorerProps = computed(() => ({
  folders: notes.folders,
  tags: notes.tags,
  notes: notes.notes,
  total: notes.total,
  selectedFolderId: notes.folderId,
  selectedTagId: notes.tagId,
  selectedNoteId: selectedNoteId.value,
  keyword: notes.keyword,
  loading: notes.loading,
}))

const explorerListeners = {
  'reset-navigation': handleSelectAll,
  'select-folder': handleSelectFolder,
  'select-tag': handleSelectTag,
  'select-note': handleSelectNote,
  search: handleSearch,
  'new-note': handleNewNote,
  'create-folder': handleCreateFolder,
  'create-tag': handleCreateTag,
}

onMounted(async () => {
  await runNotesAction(async () => {
    await notes.loadWorkspace()
    // The graph deep-links here with ?note=<id>; honor it when the note is in
    // the loaded list, otherwise fall back to the normal auto-open below.
    const requestedNoteId = typeof route.query.note === 'string' ? route.query.note : null
    const requestedNote = requestedNoteId
      ? notes.notes.find((note) => note.noteId === requestedNoteId)
      : undefined
    if (requestedNote) {
      if (notes.selectedNote?.noteId !== requestedNote.noteId) {
        await notes.openNote(requestedNote.noteId)
      }
      return
    }
    const first = notes.notes[0]
    if (!notes.selectedNote && first) {
      await notes.openNote(first.noteId)
    }
  })
})
</script>

<template>
  <AppLayout fluid>
    <div class="notes-workspace">
      <aside class="explorer-panel">
        <NoteExplorer v-bind="explorerProps" v-on="explorerListeners" />
      </aside>

      <section class="note-editor-panel">
        <div class="mobile-explorer-bar">
          <el-button size="small" :icon="Menu" @click="explorerOpen = true"> 笔记列表 </el-button>
          <span class="mobile-current-note">
            {{ notes.selectedNote?.title ?? '未选择笔记' }}
          </span>
        </div>
        <NoteEditor
          :note="notes.selectedNote"
          :folders="notes.folders"
          :tags="notes.tags"
          :saving="saving"
          @save="handleSave"
          @delete="handleDelete"
          @open-note="handleSelectNote"
          @open-wiki="handleOpenWiki"
          @dirty-change="editorDirty = $event"
        />
      </section>
    </div>

    <el-drawer
      v-model="explorerOpen"
      direction="ltr"
      size="min(88vw, 340px)"
      title="笔记库"
      class="explorer-drawer"
    >
      <NoteExplorer v-bind="explorerProps" v-on="explorerListeners" />
    </el-drawer>
  </AppLayout>
</template>

<style scoped>
.notes-workspace {
  display: flex;
  flex: 1 1 auto;
  min-height: 0;
  overflow: hidden;
  background: var(--cn-canvas);
}

.explorer-panel {
  flex: 0 0 300px;
  width: 300px;
  min-height: 0;
  overflow: hidden;
}

.note-editor-panel {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  background: var(--cn-surface);
}

.mobile-explorer-bar {
  display: none;
  flex: 0 0 auto;
  gap: 10px;
  align-items: center;
  min-width: 0;
  padding: 8px 12px;
  background: var(--cn-surface);
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.mobile-current-note {
  overflow: hidden;
  font-size: 13px;
  color: var(--el-text-color-secondary);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.explorer-drawer :deep(.el-drawer__body) {
  padding: 0;
}

@media (max-width: 900px) {
  .explorer-panel {
    display: none;
  }

  .mobile-explorer-bar {
    display: flex;
  }
}
</style>
