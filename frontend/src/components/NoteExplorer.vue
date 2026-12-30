<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Document, Folder, Plus, PriceTag } from '@element-plus/icons-vue'
import type { Folder as FolderRecord, NoteSummary, Tag } from '@/api/notes'
import { buildNoteTree, type NoteTreeNode } from '@/utils/noteTree'

const props = defineProps<{
  folders: FolderRecord[]
  tags: Tag[]
  notes: NoteSummary[]
  total: number
  selectedFolderId: string | null
  selectedTagId: string | null
  selectedNoteId: string | null
  keyword: string
  loading: boolean
}>()

const emit = defineEmits<{
  'reset-navigation': []
  'select-folder': [folderId: string]
  'select-tag': [tagId: string]
  'select-note': [noteId: string]
  search: [keyword: string]
  'new-note': []
  'create-folder': []
  'create-tag': []
}>()

const treeProps = { label: 'label', children: 'children' } as const

const searchKeyword = ref(props.keyword)

// Keep the local input in sync when the store trims or clears the keyword.
watch(
  () => props.keyword,
  (value) => {
    searchKeyword.value = value
  },
)

const treeData = computed<NoteTreeNode[]>(() =>
  buildNoteTree(props.folders, props.notes, !!props.keyword || !!props.selectedTagId),
)

const isAllActive = computed(
  () => props.selectedFolderId === null && !props.keyword && props.selectedTagId === null,
)

const showClearFilters = computed(() => !!props.keyword || !!props.selectedTagId)

function nodeClasses(data: NoteTreeNode) {
  return {
    'is-folder-target': data.kind === 'folder' && data.folderId === props.selectedFolderId,
    'is-note-selected': data.kind === 'note' && data.noteId === props.selectedNoteId,
  }
}

function handleNodeClick(data: NoteTreeNode) {
  if (data.kind === 'folder' && data.folderId) {
    emit('select-folder', data.folderId)
    return
  }
  if (data.kind === 'note' && data.noteId) {
    emit('select-note', data.noteId)
  }
}

function handleSearch() {
  emit('search', searchKeyword.value)
}

function handleSearchKeydown(event: KeyboardEvent) {
  // Enter commits an IME candidate while composing; only search after it.
  if (event.isComposing) return
  handleSearch()
}

function handleClear() {
  searchKeyword.value = ''
  emit('search', '')
}

function handleClearFilters() {
  searchKeyword.value = ''
  // The toggle semantics of select-tag let the same tag id clear the filter
  // without disturbing the explicit folder target.
  if (props.keyword) emit('search', '')
  if (props.selectedTagId) emit('select-tag', props.selectedTagId)
}
</script>

<template>
  <aside class="note-explorer">
    <div class="search-section">
      <el-input
        v-model="searchKeyword"
        class="search-input"
        placeholder="搜索笔记"
        clearable
        @keydown.enter="handleSearchKeydown"
        @clear="handleClear"
      />
      <el-button
        v-if="showClearFilters"
        class="clear-filters-link"
        link
        type="primary"
        @click="handleClearFilters"
      >
        清除筛选
      </el-button>
    </div>

    <div class="action-row">
      <button
        type="button"
        class="act act-primary"
        title="新建笔记"
        aria-label="新建笔记"
        @click="emit('new-note')"
      >
        <el-icon><Plus /></el-icon>
        <span class="act-text">新建笔记</span>
      </button>
      <button
        type="button"
        class="act"
        title="新建文件夹"
        aria-label="新建文件夹"
        @click="emit('create-folder')"
      >
        <el-icon><Folder /></el-icon>
        <span class="act-text">文件夹</span>
      </button>
      <button
        type="button"
        class="act"
        title="新建标签"
        aria-label="新建标签"
        @click="emit('create-tag')"
      >
        <el-icon><PriceTag /></el-icon>
        <span class="act-text">标签</span>
      </button>
    </div>

    <section class="tree-section">
      <button
        type="button"
        class="all-notes-row"
        :class="{ 'is-active': isAllActive }"
        @click="emit('reset-navigation')"
      >
        <span class="all-notes-label">全部笔记</span>
        <span class="note-count">{{ total }} 篇笔记</span>
      </button>

      <div v-loading="loading" class="tree-container">
        <el-tree
          class="note-tree"
          :data="treeData"
          node-key="key"
          :props="treeProps"
          default-expand-all
          :expand-on-click-node="true"
          @node-click="handleNodeClick"
        >
          <template #default="{ data }">
            <span class="tree-node" :class="nodeClasses(data)">
              <el-icon class="tree-node-icon">
                <Folder v-if="data.kind === 'folder'" />
                <Document v-else />
              </el-icon>
              <span class="tree-node-label" :title="data.label">{{ data.label }}</span>
            </span>
          </template>
          <template #empty>
            <div v-if="!loading" class="tree-empty">暂无笔记</div>
            <span v-else class="tree-empty-placeholder" />
          </template>
        </el-tree>
      </div>
    </section>

    <footer class="tag-section">
      <span class="tag-title">标签</span>
      <div class="tag-list">
        <el-tag
          v-for="tag in tags"
          :key="tag.tagId"
          class="explorer-tag"
          :class="{ 'is-selected': tag.tagId === selectedTagId }"
          :type="tag.tagId === selectedTagId ? 'primary' : 'info'"
          :effect="tag.tagId === selectedTagId ? 'dark' : 'plain'"
          disable-transitions
          @click="emit('select-tag', tag.tagId)"
        >
          {{ tag.name }}
        </el-tag>
        <span v-if="tags.length === 0" class="tag-empty">暂无标签</span>
      </div>
    </footer>
  </aside>
</template>

<style scoped>
.note-explorer {
  display: flex;
  flex-direction: column;
  gap: 10px;
  box-sizing: border-box;
  width: 100%;
  height: 100%;
  min-height: 0;
  padding: 12px;
  background: var(--cn-surface);
  container-type: inline-size;
}

.search-section {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.search-input :deep(.el-input__wrapper) {
  height: 34px;
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-md);
  box-shadow: 0 0 0 1px var(--cn-line) inset;
}

.clear-filters-link {
  align-self: flex-start;
  font-size: 12px;
}

/* ── 自适应按钮组：宽度不够时收成纯图标，再窄则换行 ── */
.action-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.act {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  height: 32px;
  padding: 0 10px;
  font-size: 12px;
  color: var(--cn-ink-2);
  white-space: nowrap;
  cursor: pointer;
  background: var(--cn-surface-2);
  border: 1px solid var(--cn-line);
  border-radius: var(--cn-r-md);
}

.act:hover {
  color: var(--cn-ink);
  border-color: color-mix(in srgb, var(--cn-ink-3) 35%, var(--cn-surface));
}

.act-primary {
  flex: 1 1 auto;
  font-weight: 600;
  color: var(--cn-surface);
  background: var(--cn-blue);
  border-color: var(--cn-blue);
  box-shadow: 0 10px 20px -12px color-mix(in srgb, var(--cn-blue) 95%, transparent);
}

.act-primary:hover {
  color: var(--cn-surface);
}

@container (max-width: 250px) {
  .act-text {
    display: none;
  }

  .act {
    padding: 0 9px;
  }

  .act-primary {
    flex: 0 0 auto;
  }
}

.tree-section {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
}

.all-notes-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  padding: 7px 8px;
  font: inherit;
  font-size: 12.5px;
  color: var(--cn-ink-2);
  text-align: left;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--cn-r-sm);
}

.all-notes-row:hover {
  background: var(--cn-row-hover);
}

.all-notes-row.is-active {
  font-weight: 600;
  color: var(--cn-ink);
  background: var(--cn-row-selected);
}

.note-count {
  font-size: 11.5px;
  color: var(--cn-ink-3);
}

.tree-container {
  position: relative;
  flex: 1;
  min-height: 0;
  padding: 4px 0;
  overflow: auto;
}

.note-tree :deep(.el-tree-node__content) {
  height: 30px;
  border-radius: var(--cn-r-sm);
}

.note-tree :deep(.el-tree-node__content:hover) {
  background: var(--cn-row-hover);
}

/* 选中行：整行圆角浅底（含左侧缩进区域），文字保持深色 */
.note-tree :deep(.el-tree-node__content:has(.tree-node.is-note-selected)),
.note-tree :deep(.el-tree-node__content:has(.tree-node.is-note-selected):hover) {
  background: var(--cn-row-selected);
}

.tree-node {
  display: flex;
  flex: 1;
  align-items: center;
  gap: 7px;
  min-width: 0;
  height: 100%;
  padding: 0 6px;
  border-radius: var(--cn-r-sm);
}

.tree-node-icon {
  flex: 0 0 auto;
  color: var(--cn-ink-3);
}

.tree-node-label {
  overflow: hidden;
  font-size: 12.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tree-node.is-folder-target {
  font-weight: 600;
}

.tree-node.is-note-selected {
  font-weight: 500;
  color: var(--cn-ink);
  background: var(--cn-row-selected);
}

.tree-empty {
  padding: 24px 0;
  font-size: 12.5px;
  color: var(--cn-ink-3);
  text-align: center;
}

.tag-section {
  flex: 0 0 auto;
  padding-top: 10px;
  border-top: 1px solid var(--cn-line);
}

.tag-title {
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--cn-ink-3);
}

.tag-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}

.explorer-tag {
  cursor: pointer;
  border-radius: var(--cn-r-pill);
}

.tag-empty {
  font-size: 12px;
  color: var(--cn-ink-3);
}
</style>
