<script setup lang="ts">
import '@/utils/markdownConfig'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { DArrowLeft, DArrowRight, Menu } from '@element-plus/icons-vue'
import AppLayout from '@/components/AppLayout.vue'
import NoteEditor from '@/components/NoteEditor.vue'
import NoteExplorer from '@/components/NoteExplorer.vue'
import { useNotesStore } from '@/stores/notes'
import { getRagSettings, type RagSettings } from '@/api/rag'
import { workspace } from '@/state/workspace'
import { toErrorMessage } from '@/utils/errors'
import { parseWikiTarget, resolveWikiTarget } from '@/utils/wikiLinks'
import {
  buildFolderOptions,
  MAX_FOLDER_DEPTH,
  resolveFolderParent,
} from '@/utils/folderOptions'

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
const rag = ref<RagSettings | null>(null)

/* ── 新建文件夹：名称 + 父文件夹 ── */

const folderDialogOpen = ref(false)
const folderName = ref('')
const folderParentId = ref<string | null>(null)
const folderFormError = ref('')
const creatingFolder = ref(false)

const folderOptions = computed(() => buildFolderOptions(notes.folders))

const folderParentModel = computed({
  get: () => folderParentId.value,
  set: (value: string | null | undefined) => {
    folderParentId.value = value ? value : null
  },
})

const folderParentLabel = computed(() => {
  const parent = folderOptions.value.find((option) => option.folderId === folderParentId.value)
  return parent ? parent.path : '根目录（顶层）'
})

const EXPLORER_KEY = 'campus_notes_explorer_collapsed'
const SIDE_KEY = 'campus_notes_side_collapsed'
const explorerCollapsed = ref(false)
const sideCollapsed = ref(false)

function readFlag(key: string): boolean {
  try {
    return localStorage.getItem(key) === '1'
  } catch {
    return false
  }
}

function writeFlag(key: string, value: boolean): void {
  try {
    localStorage.setItem(key, value ? '1' : '0')
  } catch {
    // localStorage 不可用时只影响记忆，不影响功能
  }
}

function toggleExplorer() {
  explorerCollapsed.value = !explorerCollapsed.value
  writeFlag(EXPLORER_KEY, explorerCollapsed.value)
}

function toggleSide() {
  sideCollapsed.value = !sideCollapsed.value
  writeFlag(SIDE_KEY, sideCollapsed.value)
}

const selectedNoteId = computed(() => notes.selectedNote?.noteId ?? null)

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

function handleCreateFolder() {
  folderName.value = ''
  folderFormError.value = ''
  // The current folder filter wins, then the open note's folder; a folder at
  // the depth limit falls back to its nearest ancestor that can take a child.
  folderParentId.value = resolveFolderParent(notes.folders, notes.newNoteFolderId)
  folderDialogOpen.value = true
}

function closeFolderDialog() {
  if (creatingFolder.value) return
  folderDialogOpen.value = false
}

function handleFolderNameKeydown(event: KeyboardEvent) {
  // Enter commits an IME candidate while composing; only submit after it.
  if (event.isComposing) return
  if (event.key === 'Enter') {
    event.preventDefault()
    void submitCreateFolder()
  }
}

async function submitCreateFolder() {
  if (creatingFolder.value) return
  const name = folderName.value.trim()
  if (name.length < 1 || name.length > 50) {
    folderFormError.value = '名称长度需为 1-50 个字符'
    return
  }
  const parentId = folderParentId.value
  const parent = folderOptions.value.find((option) => option.folderId === parentId)
  if (parent && parent.depth >= MAX_FOLDER_DEPTH) {
    folderFormError.value = '文件夹最多支持 5 层，请选择更上层的父文件夹'
    return
  }
  if (
    notes.folders.some(
      (folder) => (folder.parentId ?? null) === parentId && folder.name === name,
    )
  ) {
    folderFormError.value = '同一层级下已存在同名文件夹'
    return
  }
  creatingFolder.value = true
  folderFormError.value = ''
  try {
    await notes.createFolder(name, parentId)
    folderDialogOpen.value = false
    ElMessage.success('文件夹已创建')
  } catch (error) {
    folderFormError.value = toErrorMessage(error, '操作失败，请稍后重试')
  } finally {
    creatingFolder.value = false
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

/* ── 外壳联动：面包屑与脏标记 ── */

function folderPath(folderId: string | null): string[] {
  const names: string[] = []
  let current = notes.folders.find((folder) => folder.folderId === folderId) ?? null
  let guard = 0
  while (current && guard < 20) {
    names.unshift(current.name)
    const parentId = current.parentId
    current = parentId
      ? (notes.folders.find((folder) => folder.folderId === parentId) ?? null)
      : null
    guard += 1
  }
  return names
}

// 面包屑（AppLayout）读取 workspace.trail，这里填入文件夹路径与笔记标题。
watch(
  () => [notes.selectedNote?.noteId, notes.selectedNote?.title, notes.folders.length],
  () => {
    const note = notes.selectedNote
    workspace.trail = note ? [...folderPath(note.folderId), note.title] : []
  },
  { immediate: true },
)

// 状态栏（AppLayout）读取 workspace.dirty，这里把编辑器的脏标记同步过去。
watch(editorDirty, (dirty) => {
  workspace.dirty = dirty
})

/* ── 右侧栏：目录 / 链接 / 索引状态 ── */

const toc = computed(() => {
  const markdown = notes.selectedNote?.contentMd ?? ''
  return markdown
    .split('\n')
    .map((line) => {
      const match = /^(#{1,3})\s+(.+)$/.exec(line.trim())
      if (!match) return null
      const level = (match[1] ?? '').length
      const text = (match[2] ?? '').trim()
      return { level, text }
    })
    .filter((item): item is { level: number; text: string } => !!item && item.text.length > 0)
})

function scrollToHeading(text: string) {
  const root = document.querySelector('.note-editor-panel')
  if (!root) return
  for (const element of root.querySelectorAll('h1, h2, h3, h4, h5, h6')) {
    if (element.textContent?.trim() === text) {
      element.scrollIntoView({ behavior: 'smooth', block: 'start' })
      return
    }
  }
}

function percent(value: number, total: number): number {
  return total > 0 ? Math.round((value / total) * 100) : 0
}

// 索引状态只读：失败时侧栏不显示该区块，不影响笔记编辑。
async function loadRag() {
  try {
    rag.value = await getRagSettings()
  } catch {
    rag.value = null
  }
}

onMounted(async () => {
  explorerCollapsed.value = readFlag(EXPLORER_KEY)
  sideCollapsed.value = readFlag(SIDE_KEY)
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
  await loadRag()
})

onBeforeUnmount(() => {
  workspace.trail = []
  workspace.dirty = false
})
</script>

<template>
  <AppLayout fluid>
    <div
      class="notes-workspace"
      :class="{ 'is-no-explorer': explorerCollapsed, 'is-no-side': sideCollapsed }"
    >
      <aside v-if="!explorerCollapsed" class="explorer-panel">
        <NoteExplorer v-bind="explorerProps" v-on="explorerListeners" />
      </aside>

      <section class="note-editor-panel">
        <button
          type="button"
          class="col-toggle is-left"
          :title="explorerCollapsed ? '展开笔记树' : '收起笔记树'"
          :aria-label="explorerCollapsed ? '展开笔记树' : '收起笔记树'"
          @click="toggleExplorer"
        >
          <el-icon>
            <DArrowRight v-if="explorerCollapsed" />
            <DArrowLeft v-else />
          </el-icon>
        </button>
        <button
          type="button"
          class="col-toggle is-right"
          :title="sideCollapsed ? '展开侧栏' : '收起侧栏'"
          :aria-label="sideCollapsed ? '展开侧栏' : '收起侧栏'"
          @click="toggleSide"
        >
          <el-icon>
            <DArrowLeft v-if="sideCollapsed" />
            <DArrowRight v-else />
          </el-icon>
        </button>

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

      <aside v-if="!sideCollapsed" class="side-panel">
        <section>
          <h4>目录</h4>
          <ol v-if="toc.length" class="toc">
            <li
              v-for="(item, index) in toc"
              :key="`${item.text}-${index}`"
              :style="{ paddingLeft: `${(item.level - 1) * 12}px` }"
              @click="scrollToHeading(item.text)"
            >
              {{ item.text }}
            </li>
          </ol>
          <p v-else class="side-empty">这篇笔记还没有小标题</p>
        </section>

        <section v-if="notes.selectedNote">
          <h4>链接</h4>
          <div class="side-links">
            <span class="side-link-label">出链</span>
            <button
              v-for="link in notes.selectedNote.outgoingLinks"
              :key="`out-${link.noteId}`"
              type="button"
              class="side-link"
              @click="handleSelectNote(link.noteId)"
            >
              {{ link.title }}
            </button>
            <span v-if="!notes.selectedNote.outgoingLinks.length" class="side-empty">暂无出链</span>
          </div>
          <div class="side-links">
            <span class="side-link-label">反链</span>
            <button
              v-for="link in notes.selectedNote.backlinks"
              :key="`back-${link.noteId}`"
              type="button"
              class="side-link"
              @click="handleSelectNote(link.noteId)"
            >
              {{ link.title }}
            </button>
            <span v-if="!notes.selectedNote.backlinks.length" class="side-empty">暂无反链</span>
          </div>
        </section>

        <section v-if="rag">
          <h4>索引状态</h4>
          <div class="goal">
            <div class="goal-head">
              <span>已索引</span><b>{{ rag.indexedNotes }} / {{ rag.totalNotes }}</b>
            </div>
            <div class="track">
              <i :style="{ width: `${percent(rag.indexedNotes, rag.totalNotes)}%` }"></i>
            </div>
          </div>
          <div class="goal">
            <div class="goal-head">
              <span>待处理</span><b>{{ rag.pendingNotes }}</b>
            </div>
            <div class="track">
              <i
                class="is-amber"
                :style="{ width: `${percent(rag.pendingNotes, rag.totalNotes)}%` }"
              ></i>
            </div>
          </div>
          <div class="goal">
            <div class="goal-head">
              <span>失败</span><b>{{ rag.failedNotes }}</b>
            </div>
            <div class="track">
              <i
                class="is-red"
                :style="{ width: `${percent(rag.failedNotes, rag.totalNotes)}%` }"
              ></i>
            </div>
          </div>
        </section>
      </aside>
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

    <el-dialog
      v-model="folderDialogOpen"
      title="新建文件夹"
      width="min(92vw, 420px)"
      class="folder-dialog"
      :close-on-click-modal="!creatingFolder"
      :close-on-press-escape="!creatingFolder"
      :show-close="!creatingFolder"
    >
      <form class="folder-form" @submit.prevent="submitCreateFolder">
        <label class="folder-field">
          <span class="folder-field-label">文件夹名称</span>
          <el-input
            v-model="folderName"
            class="folder-name-input"
            placeholder="1-50 个字符"
            maxlength="50"
            show-word-limit
            autofocus
            :disabled="creatingFolder"
            @input="folderFormError = ''"
            @keydown="handleFolderNameKeydown"
          />
        </label>

        <label class="folder-field">
          <span class="folder-field-label">父文件夹</span>
          <el-select
            v-model="folderParentModel"
            class="folder-parent-select"
            placeholder="根目录（顶层）"
            clearable
            :disabled="creatingFolder"
          >
            <el-option
              v-for="option in folderOptions"
              :key="option.folderId"
              :label="option.path"
              :value="option.folderId"
              :disabled="option.depth >= MAX_FOLDER_DEPTH"
            >
              <span
                class="folder-option"
                :style="{ paddingLeft: `${(option.depth - 1) * 14}px` }"
              >
                {{ option.path }}
              </span>
            </el-option>
          </el-select>
          <span class="folder-field-hint">
            不选则创建在根目录；文件夹最多 5 层（根目录算第 1 层）
          </span>
        </label>

        <p class="folder-target">
          将创建在：<strong>{{ folderParentLabel }}</strong>
        </p>
        <p v-if="folderFormError" class="folder-form-error" role="alert">
          {{ folderFormError }}
        </p>

        <div class="folder-dialog-actions">
          <el-button :disabled="creatingFolder" @click="closeFolderDialog">取消</el-button>
          <el-button type="primary" :loading="creatingFolder" @click="submitCreateFolder">
            创建
          </el-button>
        </div>
      </form>
    </el-dialog>
  </AppLayout>
</template>

<style scoped>
.notes-workspace {
  /*
   * 列宽随窗口自适应：宽屏保持设计稿宽度（树 300px / 侧栏 268px），窗口收窄时平滑变窄。
   * 侧栏的取值与其它页面一致；笔记树多给 20px 下限，保证文件夹名还有可读的宽度。
   */
  --notes-tree-width: clamp(220px, 22vw, 300px);
  --notes-side-width: clamp(200px, 22vw, 268px);

  display: grid;
  flex: 1 1 auto;
  grid-template-columns: var(--notes-tree-width) minmax(0, 1fr) var(--notes-side-width);
  gap: 8px;
  min-height: 0;
  overflow: hidden;
}

.notes-workspace.is-no-explorer {
  grid-template-columns: minmax(0, 1fr) var(--notes-side-width);
}

.notes-workspace.is-no-side {
  grid-template-columns: var(--notes-tree-width) minmax(0, 1fr);
}

.notes-workspace.is-no-explorer.is-no-side {
  grid-template-columns: minmax(0, 1fr);
}

.explorer-panel,
.note-editor-panel,
.side-panel {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  background: var(--cn-surface);
  border-radius: var(--cn-r-lg);
  box-shadow: var(--cn-shadow);
}

.note-editor-panel {
  position: relative;
  border: 1px solid var(--cn-line);
}

/* ── 两栏折叠开关：贴在编辑卡片的左右边缘 ── */
.col-toggle {
  position: absolute;
  top: 50%;
  z-index: 2;
  display: grid;
  place-items: center;
  width: 14px;
  height: 36px;
  padding: 0;
  color: var(--cn-ink-3);
  cursor: pointer;
  background: var(--cn-surface);
  border: 1px solid var(--cn-line);
  transform: translateY(-50%);
}

.col-toggle:hover {
  color: var(--cn-blue);
  border-color: color-mix(in srgb, var(--cn-ink-3) 35%, var(--cn-surface));
}

.col-toggle :deep(.el-icon) {
  font-size: 10px;
}

.col-toggle.is-left {
  left: 0;
  border-left: 0;
  border-radius: 0 8px 8px 0;
}

.col-toggle.is-right {
  right: 0;
  border-right: 0;
  border-radius: 8px 0 0 8px;
}

.mobile-explorer-bar {
  display: none;
  flex: 0 0 auto;
  gap: 10px;
  align-items: center;
  min-width: 0;
  padding: 8px 12px;
  border-bottom: 1px solid var(--cn-line);
}

.mobile-current-note {
  overflow: hidden;
  font-size: 13px;
  color: var(--cn-ink-2);
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* ── 右侧栏 ── */
.side-panel {
  gap: 18px;
  padding: 16px;
  overflow-y: auto;
  font-size: 12px;
  color: var(--cn-ink-2);
}

.side-panel h4 {
  margin: 0 0 8px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--cn-ink-3);
}

.toc {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 0;
  margin: 0;
  list-style: none;
}

.toc li {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  cursor: pointer;
}

.toc li:hover {
  color: var(--cn-blue);
}

.side-empty {
  margin: 0;
  font-size: 12px;
  color: var(--cn-ink-3);
}

.side-links {
  display: flex;
  flex-direction: column;
  gap: 5px;
  align-items: flex-start;
  margin-bottom: 10px;
}

.side-link-label {
  font-size: 11px;
  color: var(--cn-ink-3);
}

.side-link {
  padding: 0;
  font-size: 12px;
  color: var(--cn-purple);
  cursor: pointer;
  background: transparent;
  border: 0;
  border-bottom: 1px solid color-mix(in srgb, var(--cn-purple) 35%, transparent);
}

.side-link:hover {
  color: var(--cn-blue);
  border-bottom-color: var(--cn-blue);
}

.goal {
  display: flex;
  flex-direction: column;
  gap: 5px;
  margin-bottom: 10px;
}

.goal-head {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
}

.goal-head b {
  color: var(--cn-ink);
}

.track {
  height: 7px;
  overflow: hidden;
  background: var(--cn-track);
  border-radius: var(--cn-r-pill);
}

.track i {
  display: block;
  height: 100%;
  background: var(--cn-blue);
  border-radius: var(--cn-r-pill);
}

.track i.is-amber {
  background: var(--cn-amber);
}

.track i.is-red {
  background: var(--cn-red);
}

.explorer-drawer :deep(.el-drawer__body) {
  padding: 0;
}

/* ── 新建文件夹弹窗 ── */
.folder-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.folder-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.folder-field-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--cn-ink-2);
}

.folder-name-input,
.folder-parent-select {
  width: 100%;
}

.folder-field-hint {
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--cn-ink-3);
}

.folder-target {
  padding: 8px 10px;
  margin: 0;
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--cn-ink-2);
  overflow-wrap: anywhere;
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-sm);
}

.folder-target strong {
  font-weight: 600;
  color: var(--cn-ink);
}

.folder-form-error {
  margin: 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--cn-red);
}

.folder-dialog-actions {
  display: flex;
  gap: 8px;
  justify-content: flex-end;
}

.folder-option {
  display: inline-block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

@media (max-width: 1180px) {
  .notes-workspace {
    grid-template-columns: var(--notes-tree-width) minmax(0, 1fr);
  }

  /* 侧栏在这里已经隐藏，收起笔记树后不能再留出它的轨道 */
  .notes-workspace.is-no-explorer {
    grid-template-columns: minmax(0, 1fr);
  }

  .side-panel {
    display: none;
  }

  /* 侧栏已隐藏，收起它的开关没有意义 */
  .col-toggle.is-right {
    display: none;
  }
}

@media (max-width: 900px) {
  /* 两栏都已隐藏，四种折叠组合一律单列 */
  .notes-workspace,
  .notes-workspace.is-no-explorer,
  .notes-workspace.is-no-side,
  .notes-workspace.is-no-explorer.is-no-side {
    grid-template-columns: minmax(0, 1fr);
  }

  .explorer-panel {
    display: none;
  }

  /* 笔记树改走抽屉，收起它的开关没有意义 */
  .col-toggle.is-left {
    display: none;
  }

  .mobile-explorer-bar {
    display: flex;
  }
}

/*
 * 手机（≤640px）：右上角两颗悬浮按钮占住 12–56px，笔记列表条让出这段高度，
 * 「笔记列表」与当前笔记标题才不会被按钮盖住。
 */
@media (max-width: 640px) {
  .mobile-explorer-bar {
    padding-top: 56px;
  }
}
</style>
