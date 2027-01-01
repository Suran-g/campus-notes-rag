<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { MdEditor, MdPreview } from 'md-editor-v3'
import 'md-editor-v3/lib/style.css'
import { sanitizeHtml } from '@/utils/markdown'
import { workspace } from '@/state/workspace'
import { theme } from '@/state/theme'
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

// Full list of the selected tag names for the select's native tooltip. The
// collapsed `+N` tooltip only lists the tags that did not fit, so this keeps
// every selected name reachable from the input itself.
const selectedTagNames = computed(() => {
  const selected = new Set(tagIds.value)
  return props.tags
    .filter((tag) => selected.has(tag.tagId))
    .map((tag) => tag.name)
    .join('、')
})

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

/* ── 窄屏（≤640px）：关掉 md-editor 页脚 ── */

const NARROW_QUERY = '(max-width: 640px)'
const isNarrow = ref(false)
let narrowQuery: MediaQueryList | null = null

function handleNarrowChange(event: MediaQueryListEvent) {
  isNarrow.value = event.matches
}

/* ── 编辑区是否在顶端：外壳据此在窄屏淡入淡出状态栏 ── */

/** 滚动停止后多久才重新判定，避免滚动过程中反复触发状态栏显隐。 */
const AT_TOP_DEBOUNCE_MS = 150

const rootRef = ref<HTMLElement | null>(null)
let scrollTarget: HTMLElement | null = null
let atTopTimer: ReturnType<typeof setTimeout> | undefined

/**
 * 当前模式下参与判定的滚动容器：分栏要求输入区与预览区都在顶端，
 * 编辑只看输入区，预览看 NoteEditor 自己的滚动容器。
 * 没有选中笔记或容器尚未挂载（加载中）时返回空数组，按「在顶端」处理。
 */
function scrollContainers(): HTMLElement[] {
  const root = rootRef.value
  if (!root || !props.note) return []
  const selectors =
    mode.value === 'preview'
      ? ['.markdown-preview']
      : mode.value === 'split'
        ? ['.cm-scroller', '.md-editor-preview-wrapper']
        : ['.cm-scroller']
  return selectors
    .map((selector) => root.querySelector<HTMLElement>(selector))
    .filter((element): element is HTMLElement => element !== null)
}

function applyEditorAtTop() {
  const atTop = scrollContainers().every((element) => element.scrollTop <= 0)
  if (workspace.editorAtTop !== atTop) workspace.editorAtTop = atTop
}

function scheduleEditorAtTop() {
  if (atTopTimer !== undefined) clearTimeout(atTopTimer)
  atTopTimer = setTimeout(() => {
    atTopTimer = undefined
    applyEditorAtTop()
  }, AT_TOP_DEBOUNCE_MS)
}

// `scroll` 不冒泡，捕获阶段才能在根节点上收到所有子容器的滚动事件。
function handleEditorScroll() {
  scheduleEditorAtTop()
}

// 切换笔记或模式会换掉滚动容器（模式变化时 MdEditor 整体重挂载），重新量一次。
watch(
  () => props.note,
  async () => {
    await nextTick()
    applyEditorAtTop()
  },
)

watch(mode, async () => {
  await nextTick()
  applyEditorAtTop()
})

onMounted(() => {
  window.addEventListener('keydown', handleGlobalKeydown)

  // jsdom 没有 matchMedia；缺失时按桌面处理，页脚保持默认。
  if (typeof window.matchMedia === 'function') {
    narrowQuery = window.matchMedia(NARROW_QUERY)
    isNarrow.value = narrowQuery.matches
    narrowQuery.addEventListener('change', handleNarrowChange)
  }

  scrollTarget = rootRef.value
  scrollTarget?.addEventListener('scroll', handleEditorScroll, { capture: true, passive: true })
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleGlobalKeydown)

  narrowQuery?.removeEventListener('change', handleNarrowChange)
  narrowQuery = null

  scrollTarget?.removeEventListener('scroll', handleEditorScroll, { capture: true })
  scrollTarget = null
  if (atTopTimer !== undefined) clearTimeout(atTopTimer)
  atTopTimer = undefined
  // 离开笔记页后外壳不再需要这个标记，回到默认的「在顶端」。
  workspace.editorAtTop = true
})
</script>

<template>
  <div ref="rootRef" class="note-editor">
    <template v-if="note">
      <header class="editor-header">
        <div class="title-row">
          <el-input
            v-model="title"
            class="title-input"
            placeholder="笔记标题"
            maxlength="200"
            clearable
            :disabled="saving"
          />
          <span v-if="workspace.dirty" class="title-dirty">
            <i class="title-dirty-dot" aria-hidden="true"></i>未保存
          </span>
        </div>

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
            collapse-tags-tooltip
            :max-collapse-tags="2"
            :title="selectedTagNames || undefined"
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
          :theme="theme"
          :sanitize="sanitizeHtml"
          :no-echarts="true"
        />
        <MdEditor
          v-else
          :key="mode"
          v-model="contentMd"
          class="markdown-editor"
          language="zh-CN"
          :theme="theme"
          :sanitize="sanitizeHtml"
          :no-echarts="true"
          :preview="mode === 'split'"
          :disabled="saving"
          :footers="isNarrow ? [] : undefined"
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

.title-row {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.title-input {
  flex: 1 1 auto;
  min-width: 0;
}

/* 状态栏在窄屏会淡出，「未保存」不能跟着丢：标题旁留一个不可点的极简标记。 */
.title-dirty {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  font-weight: 600;
  color: var(--cn-amber);
  white-space: nowrap;
  pointer-events: none;
  user-select: none;
}

.title-dirty-dot {
  width: 7px;
  height: 7px;
  background: currentcolor;
  border-radius: 50%;
}

/*
 * 桌面与平板（>640px）状态栏一直显示「未保存」，标题旁不需要重复；
 * 只有手机档（状态栏会淡出）才需要这个标记。
 */
@media (min-width: 641px) {
  .title-dirty {
    display: none;
  }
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

/*
 * 默认 180px 只放得下一个标签，第二个会立刻折叠成 `+1`，看不出选了什么。
 * 这里适当加宽，并允许在窄屏换行；配合 `max-collapse-tags=2`，两个标签时全部
 * 展示，更多标签才折叠成 `+N`（悬停 tooltip + 原生 title 给出完整名单）。
 * 工具栏本身是 flex-wrap，标签换行只会让工具栏增高，不会横向裁切。
 */
.tag-select {
  flex: 1 1 220px;
  min-width: 160px;
  max-width: 360px;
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
