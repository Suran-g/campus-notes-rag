<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Document, Folder, Plus, Search } from '@element-plus/icons-vue'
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
      <div class="search-row">
        <el-input
          v-model="searchKeyword"
          class="search-input"
          placeholder="搜索笔记"
          clearable
          @keydown.enter="handleSearchKeydown"
          @clear="handleClear"
        />
        <el-button class="search-button" :icon="Search" @click="handleSearch">搜索</el-button>
      </div>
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
      <el-button class="new-note-button" type="primary" :icon="Plus" @click="emit('new-note')">
        新建笔记
      </el-button>
      <el-button class="new-folder-button" :icon="Plus" @click="emit('create-folder')">
        新建文件夹
      </el-button>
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
      <div class="tag-header">
        <span class="tag-title">标签</span>
        <el-button
          class="add-tag-button"
          size="small"
          circle
          aria-label="新建标签"
          @click="emit('create-tag')"
        >
          ＋
        </el-button>
      </div>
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
  width: 100%;
  height: 100%;
  min-height: 0;
  background: var(--cn-surface);
  border-right: 1px solid var(--el-border-color-lighter);
}

.search-section {
  padding: 16px 12px 0;
}

.search-row {
  display: flex;
  gap: 8px;
}

.search-input {
  flex: 1;
  min-width: 0;
}

.search-button {
  flex: 0 0 auto;
}

.clear-filters-link {
  margin-top: 4px;
}

.action-row {
  display: flex;
  gap: 8px;
  padding: 12px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.new-note-button {
  flex: 1;
}

.new-folder-button {
  flex: 0 0 auto;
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
  padding: 8px 12px;
  font: inherit;
  font-size: 13px;
  color: var(--el-text-color-primary);
  text-align: left;
  cursor: pointer;
  background: transparent;
  border: none;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.all-notes-row:hover {
  background: var(--el-fill-color-light);
}

.all-notes-row.is-active {
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
  font-weight: 600;
}

.note-count {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.tree-container {
  position: relative;
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 8px;
}

.note-tree :deep(.el-tree-node__content) {
  height: 30px;
  border-radius: 4px;
}

.tree-node {
  display: flex;
  flex: 1;
  align-items: center;
  gap: 6px;
  min-width: 0;
  height: 100%;
  padding: 0 6px;
  border-radius: 4px;
}

.tree-node-icon {
  flex: 0 0 auto;
  color: var(--el-text-color-secondary);
}

.tree-node-label {
  overflow: hidden;
  font-size: 13px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tree-node.is-folder-target {
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-8);
  font-weight: 600;
}

.tree-node.is-note-selected {
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}

.tree-empty {
  padding: 24px 0;
  font-size: 13px;
  color: var(--el-text-color-placeholder);
  text-align: center;
}

.tag-section {
  flex: 0 0 auto;
  padding: 12px;
  border-top: 1px solid var(--el-border-color-lighter);
}

.tag-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}

.tag-title {
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.add-tag-button {
  font-size: 14px;
  line-height: 1;
}

.tag-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.explorer-tag {
  cursor: pointer;
}

.tag-empty {
  font-size: 12px;
  color: var(--el-text-color-placeholder);
}
</style>
