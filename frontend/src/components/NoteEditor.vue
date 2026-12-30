<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { MdEditor, MdPreview } from 'md-editor-v3'
import 'md-editor-v3/lib/style.css'
import { sanitizeHtml } from '@/utils/markdown'
import type { Folder, NoteDetail, Tag } from '@/api/notes'

const props = defineProps<{
  note: NoteDetail | null
  folders: Folder[]
  tags: Tag[]
  saving: boolean
}>()

const emit = defineEmits<{
  save: [
    payload: {
      title: string
      contentMd: string
      folderId: string | null
      tagIds: string[]
      version: number
    },
  ]
  delete: [payload: { noteId: string; version: number }]
  'open-note': [noteId: string]
  'open-wiki': [title: string]
  'dirty-change': [dirty: boolean]
}>()

const title = ref('')
const contentMd = ref('')
const folderId = ref<string | null>(null)
const tagIds = ref<string[]>([])
type EditorMode = 'split' | 'edit' | 'preview'
const mode = ref<EditorMode>('split')

// The editor form is local so typing never mutates the store's selected note.
// Reset it whenever another note is opened (or the selection is cleared).
watch(
  () => props.note,
  (note) => {
    title.value = note?.title ?? ''
    contentMd.value = note?.contentMd ?? ''
    folderId.value = note?.folderId ?? null
    tagIds.value = note?.tags.map((tag) => tag.tagId) ?? []
  },
  { immediate: true },
)

// ElSelect clears a single select with an empty value; map that back to null
// so the note is saved without a folder.
const folderModel = computed({
  get: () => folderId.value,
  set: (value: string | null | undefined) => {
    folderId.value = value ? value : null
  },
})

const canSave = computed(() => !!props.note && title.value.trim().length > 0 && !props.saving)
const canDelete = computed(() => !!props.note && !props.saving)

function sameTagIds(current: string[], original: string[]): boolean {
  if (current.length !== original.length) return false
  const sortedCurrent = [...current].sort()
  const sortedOriginal = [...original].sort()
  return sortedCurrent.every((tagId, index) => tagId === sortedOriginal[index])
}

// Compare the local form against the saved note so the workspace can warn
// before the user switches away from unsaved edits.
const dirty = computed(() => {
  const note = props.note
  if (!note) return false
  return (
    title.value.trim() !== note.title ||
    contentMd.value !== note.contentMd ||
    folderId.value !== note.folderId ||
    !sameTagIds(
      tagIds.value,
      note.tags.map((tag) => tag.tagId),
    )
  )
})

watch(dirty, (value) => emit('dirty-change', value))

function handleSave() {
  const note = props.note
  if (!note || !canSave.value) return
  emit('save', {
    title: title.value.trim(),
    contentMd: contentMd.value,
    folderId: folderId.value,
    tagIds: [...tagIds.value],
    version: note.version,
  })
}

function handleDelete() {
  const note = props.note
  if (!note || !canDelete.value) return
  emit('delete', { noteId: note.noteId, version: note.version })
}

function handleEditorClick(event: MouseEvent) {
  const target = event.target instanceof Element ? event.target.closest('a.wiki-link') : null
  if (!target) return
  event.preventDefault()
  const title = target.getAttribute('data-wiki-title')?.trim()
  if (title) emit('open-wiki', title)
}

function handleGlobalKeydown(event: KeyboardEvent) {
  if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 's') {
    event.preventDefault()
    handleSave()
  }
}

onMounted(() => window.addEventListener('keydown', handleGlobalKeydown))
onBeforeUnmount(() => window.removeEventListener('keydown', handleGlobalKeydown))
</script>

<template>
  <div class="note-editor">
    <template v-if="note">
      <header class="editor-header">
        <el-input
          v-model="title"
          class="title-input"
          placeholder="笔记标题"
          maxlength="200"
          clearable
          :disabled="saving"
        />

        <div class="editor-toolbar">
          <el-select
            v-model="folderModel"
            class="folder-select"
            placeholder="无文件夹"
            clearable
            :disabled="saving"
          >
            <el-option
              v-for="folder in folders"
              :key="folder.folderId"
              :label="folder.name"
              :value="folder.folderId"
            />
          </el-select>

          <el-select
            v-model="tagIds"
            class="tag-select"
            placeholder="选择标签"
            multiple
            collapse-tags
            clearable
            :disabled="saving"
          >
            <el-option v-for="tag in tags" :key="tag.tagId" :label="tag.name" :value="tag.tagId" />
          </el-select>

          <span class="toolbar-spacer"></span>

          <div class="editor-actions">
            <div class="editor-mode" role="group" aria-label="Markdown 视图模式">
              <button type="button" :class="{ 'is-on': mode === 'split' }" @click="mode = 'split'">
                分栏
              </button>
              <button type="button" :class="{ 'is-on': mode === 'edit' }" @click="mode = 'edit'">
                编辑
              </button>
              <button
                type="button"
                :class="{ 'is-on': mode === 'preview' }"
                @click="mode = 'preview'"
              >
                预览
              </button>
            </div>

            <el-button type="primary" :disabled="!canSave" :loading="saving" @click="handleSave">
              保存
            </el-button>
            <el-button type="danger" plain :disabled="!canDelete" @click="handleDelete">
              删除
            </el-button>
          </div>
        </div>
      </header>

      <div class="editor-body" @click="handleEditorClick">
        <!-- MdEditor reads `preview` only when it mounts, so split and edit
             use separate instances (`:key`); preview is its own component. -->
        <MdPreview
          v-if="mode === 'preview'"
          class="markdown-editor markdown-preview"
          :model-value="contentMd"
          language="zh-CN"
          :sanitize="sanitizeHtml"
          :no-echarts="true"
        />
        <MdEditor
          v-else
          :key="mode"
          v-model="contentMd"
          class="markdown-editor"
          language="zh-CN"
          :sanitize="sanitizeHtml"
          :no-echarts="true"
          :preview="mode === 'split'"
          :disabled="saving"
        />
      </div>
    </template>

    <div v-else class="editor-empty">
      <p class="empty-title">选择或新建笔记</p>
      <p class="empty-hint">在左侧列表选择一条笔记，或点击“新建笔记”开始编辑</p>
    </div>
  </div>
</template>

<style scoped>
.note-editor {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  width: 100%;
  min-width: 0;
  min-height: 0;
  background: var(--cn-surface);
}

.editor-header {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px 18px 12px;
  border-bottom: 1px solid var(--cn-line);
}

.title-input :deep(.el-input__wrapper) {
  padding: 0;
  background: transparent;
  box-shadow: none;
}

.title-input :deep(.el-input__inner) {
  height: 30px;
  font-size: 20px;
  font-weight: 700;
  letter-spacing: 0.01em;
  color: var(--cn-ink);
}

.editor-toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}

.folder-select {
  width: 150px;
}

.tag-select {
  flex: 0 1 180px;
  min-width: 140px;
}

.toolbar-spacer {
  flex: 1;
}

/* 模式切换 + 保存 + 删除 作为一组，换行时整组一起走 */
.editor-actions {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}

.editor-mode {
  display: inline-flex;
  padding: 3px;
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-pill);
}

.editor-mode button {
  height: 26px;
  padding: 0 11px;
  font-size: 12px;
  color: var(--cn-ink-2);
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--cn-r-pill);
}

.editor-mode button.is-on {
  font-weight: 600;
  color: var(--cn-blue);
  background: var(--cn-surface);
  box-shadow: var(--cn-shadow);
}

.editor-body {
  display: flex;
  flex: 1 1 auto;
  min-height: 0;
  padding: 14px 18px 16px;
}

.markdown-editor {
  flex: 1 1 auto;
  min-height: 0;
  height: 100%;
}

.markdown-preview {
  overflow: auto;
}

.markdown-editor :deep(.footnotes) {
  margin-top: 24px;
  padding-top: 12px;
  border-top: 1px solid var(--el-border-color-lighter);
  font-size: 13px;
}

.markdown-editor :deep(.footnotes ol) {
  padding-left: 20px;
}

.markdown-editor :deep(.md-editor-mermaid) {
  overflow-x: auto;
}

.markdown-editor :deep(.wiki-link) {
  color: var(--el-color-primary);
  text-decoration: underline;
  text-underline-offset: 2px;
  cursor: pointer;
}

.markdown-editor :deep(.wiki-link:hover) {
  color: var(--el-color-primary-dark-2);
}

.editor-empty {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 8px;
  align-items: center;
  justify-content: center;
  padding: 24px;
  color: var(--cn-ink-2);
}

.empty-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  color: var(--cn-ink);
}

.empty-hint {
  margin: 0;
  font-size: 13px;
}
</style>
