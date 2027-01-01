<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { MdEditor, MdPreview } from 'md-editor-v3'
import 'md-editor-v3/lib/style.css'
import { sanitizeHtml } from '@/utils/markdown'
import { workspace } from '@/state/workspace'
import { theme } from '@/state/theme'
import type { Folder, NoteDetail, Tag } from '@/api/notes'
import { CopyDocument, Link } from '@element-plus/icons-vue'
import type { ExposeParam } from 'md-editor-v3'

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
  'copy-link': []
}>()

const title = ref('')
const contentMd = ref('')
const folderId = ref<string | null>(null)
const tagIds = ref<string[]>([])
type EditorMode = 'split' | 'edit' | 'preview'
const mode = ref<EditorMode>('split')
const editorRef = ref<ExposeParam | null>(null)
const helpPopoverRef = ref<{ hide: () => void } | null>(null)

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

const WIKI_LINK_TEMPLATE = '[[标题]]'

// Inserts the wiki-link template at the caret when the CodeMirror view is
// available; in preview mode (or a stubbed editor) it appends to the draft so
// the action still works instead of silently doing nothing.
function insertWikiTemplate() {
  const snippet = WIKI_LINK_TEMPLATE
  const view = editorRef.value?.getEditorView?.()
  if (view) {
    const { from, to } = view.state.selection.main
    view.dispatch({
      changes: { from, to, insert: snippet },
      // Select the placeholder so typing immediately replaces “标题”.
      selection: { anchor: from + 2, head: from + 4 },
    })
    view.focus()
  } else {
    const current = contentMd.value
    const separator = current && !current.endsWith('\n') ? '\n' : ''
    contentMd.value = `${current}${separator}${snippet}`
  }
  helpPopoverRef.value?.hide()
}

function handleCopyFromHelp() {
  helpPopoverRef.value?.hide()
  emit('copy-link')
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

          <div class="title-tools">
            <el-popover
              ref="helpPopoverRef"
              placement="bottom-end"
              :width="340"
              trigger="click"
              popper-class="wiki-help-popper"
            >
              <template #reference>
                <button
                  type="button"
                  class="title-tool"
                  aria-label="双链帮助"
                  title="双链帮助：如何用 [[标题]] 链接其它笔记"
                >
                  <el-icon><Link /></el-icon>
                  <span class="title-tool-text">双链</span>
                </button>
              </template>

              <div class="wiki-help" role="region" aria-label="双链语法帮助">
                <p class="wiki-help-title">在正文中用双链引用其它笔记</p>
                <ul class="wiki-help-list">
                  <li>
                    <code>[[标题]]</code>
                    <span>按标题链接；同名时优先当前笔记所在文件夹里的那篇</span>
                  </li>
                  <li>
                    <code>[[文件夹/标题]]</code>
                    <span>
                      用文件夹路径区分同名笔记（不区分大小写），如
                      <code>[[生物/化学/笛卡尔积]]</code>
                    </span>
                  </li>
                  <li>
                    <code>[[标题|显示文字]]</code>
                    <span>给链接换一个显示文字</span>
                  </li>
                  <li>
                    <code>[[标题#章节]]</code>
                    <span><code>#</code> 及之后不参与匹配，链接仍打开整篇笔记</span>
                  </li>
                </ul>
                <p class="wiki-help-note">
                  代码块和行内代码中的 <code>[[…]]</code> 不算链接；目标不存在或重名时保存只提示，不会阻止保存。
                </p>
                <div class="wiki-help-actions">
                  <el-button type="primary" size="small" @click="insertWikiTemplate">
                    插入 [[标题]] 模板
                  </el-button>
                  <el-button size="small" @click="handleCopyFromHelp">复制笔记链接</el-button>
                </div>
              </div>
            </el-popover>

            <button
              type="button"
              class="title-tool"
              aria-label="复制笔记链接"
              title="复制这篇笔记的链接"
              @click="emit('copy-link')"
            >
              <el-icon><CopyDocument /></el-icon>
              <span class="title-tool-text">复制链接</span>
            </button>
          </div>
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
          ref="editorRef"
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

/* ── 标题右侧：双链帮助 + 复制笔记链接 ── */
.title-tools {
  display: inline-flex;
  flex: 0 0 auto;
  gap: 6px;
  align-items: center;
}

.title-tool {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 30px;
  padding: 0 10px;
  font: inherit;
  font-size: 12px;
  color: var(--cn-ink-2);
  white-space: nowrap;
  cursor: pointer;
  background: var(--cn-surface-2);
  border: 1px solid var(--cn-line);
  border-radius: var(--cn-r-md);
}

.title-tool:hover {
  color: var(--cn-blue);
  border-color: color-mix(in srgb, var(--cn-ink-3) 35%, var(--cn-surface));
}

.title-tool:focus-visible {
  outline: 2px solid var(--cn-blue);
  outline-offset: 2px;
}

.title-tool :deep(.el-icon) {
  font-size: 14px;
}

/* 窄屏只留图标（仍有 aria-label / title），给标题输入框让出宽度。 */
@media (max-width: 380px) {
  .title-tool {
    padding: 0 8px;
  }

  .title-tool-text {
    display: none;
  }
}

:global(.wiki-help-popper) {
  max-width: calc(100vw - 24px);
}

.wiki-help {
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 12.5px;
  line-height: 1.55;
  color: var(--cn-ink-2);
}

.wiki-help-title {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--cn-ink);
}

.wiki-help-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 0;
  margin: 0;
  list-style: none;
}

.wiki-help-list li {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.wiki-help code {
  padding: 1px 5px;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 11.5px;
  color: var(--cn-ink);
  overflow-wrap: anywhere;
  background: var(--cn-surface-2);
  border-radius: 4px;
}

.wiki-help-list li > code {
  align-self: flex-start;
}

.wiki-help-note {
  margin: 0;
  font-size: 11.5px;
  line-height: 1.55;
  color: var(--cn-ink-3);
}

.wiki-help-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 2px;
}

.wiki-help-actions :deep(.el-button + .el-button) {
  margin-left: 0;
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
