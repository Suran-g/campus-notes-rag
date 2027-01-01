<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { UploadRawFile, UploadRequestOptions } from 'element-plus'
import {
  ArrowDown,
  ArrowUp,
  Delete,
  Document,
  Download,
  Rank,
  Refresh,
  UploadFilled,
} from '@element-plus/icons-vue'
import AppLayout from '@/components/AppLayout.vue'
import PageHeader from '@/components/PageHeader.vue'
import {
  FILE_ACCEPT,
  FILE_ALLOWED_EXTENSIONS,
  FILE_MAX_SIZE_BYTES,
  FILE_MAX_SIZE_MB,
  deleteFile,
  downloadFile,
  fileExtension,
  isAllowedExtension,
  listFiles,
  reorderFiles,
  uploadFile,
} from '@/api/files'
import type { FileAsset } from '@/api/files'
import { toErrorMessage } from '@/utils/errors'

const files = ref<FileAsset[]>([])
const loading = ref(true)
const loadError = ref<string | null>(null)
const uploading = ref(false)
const uploadPercent = ref(0)
const deletingId = ref<string | null>(null)
const downloadingId = ref<string | null>(null)
const reordering = ref(false)
const draggingId = ref<string | null>(null)
const dragOverId = ref<string | null>(null)
const DROP_TAIL = '__tail__'

const fileCountText = computed(() => `${files.value.length} 个文件`)
const canReorder = computed(
  () =>
    !loading.value &&
    !uploading.value &&
    !reordering.value &&
    !deletingId.value &&
    files.value.length > 1,
)
const allowedTypesText = computed(() =>
  FILE_ALLOWED_EXTENSIONS.map((extension) => extension.toUpperCase()).join('、'),
)

/*
 * The quota ceilings (max file count and total bytes) are backend configuration
 * and no endpoint returns them, so the side panel only reports what the file
 * list itself proves: how many files exist and what their sizes add up to.
 * No percentage or "used / limit" figure is derived from a guessed ceiling.
 */
const usageReady = computed(() => !loading.value && !loadError.value)
const totalSizeBytes = computed(() =>
  files.value.reduce((sum, file) => sum + (Number.isFinite(file.size) ? file.size : 0), 0),
)
const usageHint = computed(() => (loadError.value ? '加载失败，暂时无法统计用量' : '正在统计用量…'))

async function loadFiles() {
  if (reordering.value) return
  loading.value = true
  loadError.value = null
  try {
    const response = await listFiles()
    files.value = response.items
  } catch (error) {
    const message = toErrorMessage(error, '操作失败，请稍后重试')
    loadError.value = message
    ElMessage.error(message)
  } finally {
    loading.value = false
  }
}

function beforeUpload(file: UploadRawFile): boolean {
  if (!isAllowedExtension(fileExtension(file.name))) {
    ElMessage.error(`仅支持 ${allowedTypesText.value} 格式的文件`)
    return false
  }
  if (file.size > FILE_MAX_SIZE_BYTES) {
    ElMessage.error(`文件大小不能超过 ${FILE_MAX_SIZE_MB}MB`)
    return false
  }
  if (file.size === 0) {
    ElMessage.error('文件不能为空')
    return false
  }
  return true
}

async function handleUpload(options: UploadRequestOptions): Promise<void> {
  uploading.value = true
  uploadPercent.value = 0
  try {
    const created = await uploadFile(options.file, (percent) => {
      uploadPercent.value = percent
    })
    files.value = [created, ...files.value.filter((file) => file.fileId !== created.fileId)]
    loadError.value = null
    ElMessage.success(`已上传「${created.name}」`)
  } catch (error) {
    ElMessage.error(toErrorMessage(error, '操作失败，请稍后重试'))
    throw error
  } finally {
    uploading.value = false
  }
}

async function handleDownload(file: FileAsset) {
  if (downloadingId.value) return
  downloadingId.value = file.fileId
  try {
    await downloadFile(file.fileId, file.name)
    ElMessage.success('下载已开始')
  } catch (error) {
    ElMessage.error(toErrorMessage(error, '操作失败，请稍后重试'))
  } finally {
    downloadingId.value = null
  }
}

async function handleDelete(file: FileAsset) {
  if (deletingId.value || reordering.value) return
  try {
    await ElMessageBox.confirm(`确定删除资料「${file.name}」？删除后无法恢复。`, '删除资料', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  deletingId.value = file.fileId
  try {
    await deleteFile(file.fileId)
    files.value = files.value.filter((item) => item.fileId !== file.fileId)
    ElMessage.success('资料已删除')
  } catch (error) {
    ElMessage.error(toErrorMessage(error, '操作失败，请稍后重试'))
  } finally {
    deletingId.value = null
  }
}

function moveRelative(
  list: FileAsset[],
  draggedId: string,
  targetId: string,
  placeAfter: boolean,
): FileAsset[] | null {
  const dragged = list.find((item) => item.fileId === draggedId)
  if (!dragged || draggedId === targetId) return null
  const withoutDragged = list.filter((item) => item.fileId !== draggedId)
  const targetIndex = withoutDragged.findIndex((item) => item.fileId === targetId)
  if (targetIndex < 0) return null
  const insertAt = placeAfter ? targetIndex + 1 : targetIndex
  return [...withoutDragged.slice(0, insertAt), dragged, ...withoutDragged.slice(insertAt)]
}

function moveToEnd(list: FileAsset[], draggedId: string): FileAsset[] | null {
  const dragged = list.find((item) => item.fileId === draggedId)
  if (!dragged) return null
  const withoutDragged = list.filter((item) => item.fileId !== draggedId)
  if (list[list.length - 1]?.fileId === draggedId) {
    return null
  }
  return [...withoutDragged, dragged]
}

function moveByOffset(list: FileAsset[], fileId: string, offset: number): FileAsset[] | null {
  const index = list.findIndex((item) => item.fileId === fileId)
  const targetIndex = index + offset
  if (index < 0 || targetIndex < 0 || targetIndex >= list.length) return null
  const next = [...list]
  const [item] = next.splice(index, 1)
  if (!item) return null
  next.splice(targetIndex, 0, item)
  return next
}

async function persistOrder(next: FileAsset[], previous: FileAsset[]) {
  if (reordering.value) return
  files.value = next
  reordering.value = true
  try {
    const response = await reorderFiles(next.map((item) => item.fileId))
    files.value = response.items
    ElMessage.success('排序已保存')
  } catch (error) {
    files.value = previous
    ElMessage.error(toErrorMessage(error, '操作失败，请稍后重试'))
  } finally {
    reordering.value = false
  }
}

function handleDragStart(event: DragEvent, file: FileAsset) {
  if (!canReorder.value) {
    event.preventDefault()
    return
  }
  draggingId.value = file.fileId
  dragOverId.value = null
  if (event.dataTransfer) {
    event.dataTransfer.effectAllowed = 'move'
    event.dataTransfer.setData('text/plain', file.fileId)
  }
}

function handleDragOver(event: DragEvent, file: FileAsset) {
  if (!draggingId.value && !reordering.value) return
  if (draggingId.value === file.fileId) return
  event.preventDefault()
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'move'
  dragOverId.value = file.fileId
}

function handleDragLeave(event: DragEvent, file: FileAsset) {
  const current = event.currentTarget as HTMLElement | null
  if (current && event.relatedTarget instanceof Node && current.contains(event.relatedTarget)) {
    return
  }
  if (dragOverId.value === file.fileId) dragOverId.value = null
}

async function handleDrop(event: DragEvent, target: FileAsset) {
  event.preventDefault()
  const draggedId = draggingId.value ?? event.dataTransfer?.getData('text/plain') ?? null
  draggingId.value = null
  dragOverId.value = null
  if (!draggedId || draggedId === target.fileId || !canReorder.value) return
  const previous = files.value
  const row = event.currentTarget as HTMLElement | null
  const rect = row?.getBoundingClientRect()
  const placeAfter = rect ? event.clientY > rect.top + rect.height / 2 : false
  const next = moveRelative(previous, draggedId, target.fileId, placeAfter)
  if (!next) return
  await persistOrder(next, previous)
}

function handleTailDragOver(event: DragEvent) {
  if (!draggingId.value || reordering.value) return
  event.preventDefault()
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'move'
  dragOverId.value = DROP_TAIL
}

function handleTailDragLeave() {
  if (dragOverId.value === DROP_TAIL) dragOverId.value = null
}

async function handleDropTail(event: DragEvent) {
  event.preventDefault()
  const draggedId = draggingId.value ?? event.dataTransfer?.getData('text/plain') ?? null
  draggingId.value = null
  dragOverId.value = null
  if (!draggedId || !canReorder.value) return
  const previous = files.value
  const next = moveToEnd(previous, draggedId)
  if (!next) return
  await persistOrder(next, previous)
}

function handleDragEnd() {
  draggingId.value = null
  dragOverId.value = null
}

async function handleMove(file: FileAsset, offset: number) {
  if (!canReorder.value) return
  const previous = files.value
  const next = moveByOffset(previous, file.fileId, offset)
  if (!next) return
  await persistOrder(next, previous)
}

function typeLabel(file: FileAsset): string {
  const extension = fileExtension(file.name)
  return extension ? extension.toUpperCase() : '文件'
}

function formatSizeValue(value: number): string {
  return value >= 10 ? value.toFixed(0) : value.toFixed(1)
}

function formatSize(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return '-'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${formatSizeValue(bytes / 1024)} KB`
  if (bytes < 1024 * 1024 * 1024) return `${formatSizeValue(bytes / (1024 * 1024))} MB`
  return `${formatSizeValue(bytes / (1024 * 1024 * 1024))} GB`
}

function pad(value: number): string {
  return String(value).padStart(2, '0')
}

function formatDateTime(value: string): string {
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  return (
    `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}` +
    ` ${pad(date.getHours())}:${pad(date.getMinutes())}`
  )
}

onMounted(loadFiles)
</script>

<template>
  <AppLayout fluid>
    <div class="files-workspace">
      <section class="files-main">
        <div class="files-head">
          <PageHeader title="课程资料" subtitle="上传、下载与管理你的课程资料" />
        </div>

        <main class="files-body">
          <section class="upload-block">
            <h2 class="block-title">上传资料</h2>
            <el-upload
              class="upload-uploader"
              drag
              :accept="FILE_ACCEPT"
              :show-file-list="false"
              :disabled="uploading || reordering"
              :before-upload="beforeUpload"
              :http-request="handleUpload"
            >
              <el-icon class="upload-icon"><UploadFilled /></el-icon>
              <div class="upload-copy">
                <div class="upload-text">将文件拖到此处，或 <em>点击上传</em></div>
                <div class="upload-hint">
                  支持 {{ allowedTypesText }}，单个文件不超过 {{ FILE_MAX_SIZE_MB }}MB
                </div>
              </div>
            </el-upload>
            <el-progress
              v-if="uploading"
              class="upload-progress"
              :percentage="uploadPercent"
              :stroke-width="6"
            />
          </section>

          <section class="list-block">
            <div class="list-head">
              <h2 class="block-title">我的资料</h2>
              <span class="list-spacer"></span>
              <span v-if="!loading" class="file-count">{{ fileCountText }}</span>
              <el-button
                class="refresh-button"
                link
                type="primary"
                :icon="Refresh"
                :loading="loading"
                :disabled="reordering"
                @click="loadFiles"
              >
                刷新
              </el-button>
            </div>

            <el-alert
              v-if="loadError"
              class="load-error"
              type="error"
              :closable="false"
              show-icon
              :title="`资料加载失败：${loadError}`"
            />

            <p v-if="!loading && !loadError && files.length > 1" class="sort-hint">
              拖动左侧手柄调整顺序（落在目标行上半区插到前面、下半区插到后面，或拖到底部区域移到末尾），也可用上下按钮微调；排序结果会自动保存。
            </p>

            <div v-loading="loading || reordering" class="table-wrap">
              <div v-if="!loading && !loadError && files.length === 0" class="table-empty">
                <el-empty description="暂无资料，上传第一份课程资料吧" :image-size="80" />
              </div>
              <span v-else-if="!loading && loadError" class="table-empty-text">
                资料加载失败，请点击“刷新”重试
              </span>
              <ul v-else-if="!loading" class="file-list" aria-label="资料列表">
                <li class="file-row file-row-header" aria-hidden="true">
                  <span class="col-handle">排序</span>
                  <span class="col-name">名称</span>
                  <span class="col-meta">
                    <span class="col-type">类型</span>
                    <span class="col-size">大小</span>
                    <span class="col-time">创建时间</span>
                  </span>
                  <span class="col-actions">操作</span>
                </li>
                <li
                  v-for="(row, index) in files"
                  :key="row.fileId"
                  class="file-row"
                  :class="{
                    'is-dragging': draggingId === row.fileId,
                    'is-drag-over': dragOverId === row.fileId,
                    'is-reordering': reordering,
                  }"
                  @dragover="handleDragOver($event, row)"
                  @dragleave="handleDragLeave($event, row)"
                  @drop="handleDrop($event, row)"
                >
                  <span class="col-handle">
                    <button
                      type="button"
                      class="drag-handle"
                      :draggable="canReorder"
                      :disabled="!canReorder"
                      :aria-label="`拖动调整 ${row.name} 的顺序`"
                      title="拖动排序"
                      @dragstart="handleDragStart($event, row)"
                      @dragend="handleDragEnd"
                    >
                      <el-icon><Rank /></el-icon>
                    </button>
                    <span class="order-buttons">
                      <button
                        type="button"
                        class="order-button"
                        :disabled="!canReorder || index === 0"
                        :aria-label="`上移 ${row.name}`"
                        title="上移"
                        @click="handleMove(row, -1)"
                      >
                        <el-icon><ArrowUp /></el-icon>
                      </button>
                      <button
                        type="button"
                        class="order-button"
                        :disabled="!canReorder || index === files.length - 1"
                        :aria-label="`下移 ${row.name}`"
                        title="下移"
                        @click="handleMove(row, 1)"
                      >
                        <el-icon><ArrowDown /></el-icon>
                      </button>
                    </span>
                  </span>
                  <span class="col-name">
                    <el-icon class="file-name-icon"><Document /></el-icon>
                    <span class="file-name-text" :title="row.name">{{ row.name }}</span>
                  </span>
                  <span class="col-meta">
                    <span class="col-type">
                      <el-tag class="type-tag" size="small" type="info" disable-transitions>
                        {{ typeLabel(row) }}
                      </el-tag>
                    </span>
                    <span class="col-size">{{ formatSize(row.size) }}</span>
                    <span class="col-time">{{ formatDateTime(row.createdAt) }}</span>
                  </span>
                  <span class="col-actions">
                    <el-button
                      link
                      type="primary"
                      :icon="Download"
                      :loading="downloadingId === row.fileId"
                      :disabled="deletingId === row.fileId || reordering"
                      @click="handleDownload(row)"
                    >
                      下载
                    </el-button>
                    <el-button
                      link
                      type="danger"
                      :icon="Delete"
                      :loading="deletingId === row.fileId"
                      :disabled="downloadingId === row.fileId || reordering"
                      @click="handleDelete(row)"
                    >
                      删除
                    </el-button>
                  </span>
                </li>
                <li
                  v-if="draggingId"
                  class="file-drop-tail"
                  :class="{ 'is-drag-over': dragOverId === DROP_TAIL }"
                  @dragover="handleTailDragOver"
                  @dragleave="handleTailDragLeave"
                  @drop="handleDropTail"
                >
                  拖到此处移动到末尾
                </li>
              </ul>
            </div>
          </section>
        </main>
      </section>

      <aside class="files-side">
        <section>
          <h4>配额用量</h4>
          <div v-if="usageReady" class="side-card">
            <div class="side-row">
              <span>已用文件数</span>
              <b>{{ files.length }} 个</b>
            </div>
            <div class="side-row">
              <span>已用总大小</span>
              <b>{{ formatSize(totalSizeBytes) }}</b>
            </div>
          </div>
          <p v-else class="side-empty">{{ usageHint }}</p>
        </section>

        <section>
          <h4>允许格式</h4>
          <div class="ext-list">
            <span v-for="extension in FILE_ALLOWED_EXTENSIONS" :key="extension" class="ext-chip">
              {{ extension }}
            </span>
          </div>
          <p class="side-empty">单个文件不超过 {{ FILE_MAX_SIZE_MB }}MB</p>
        </section>

        <section>
          <h4>说明</h4>
          <p class="side-empty">上传的文件保存在你的账号下，可随时下载或删除；删除后无法恢复。</p>
          <p class="side-empty">拖动左侧手柄或使用上下按钮可调整顺序，排序结果会自动保存。</p>
        </section>
      </aside>
    </div>
  </AppLayout>
</template>

<style scoped>
.files-workspace {
  display: grid;
  flex: 1 1 auto;
  grid-template-columns: minmax(0, 1fr) clamp(200px, 22vw, 268px);
  gap: 8px;
  min-height: 0;
  overflow: hidden;
}

.files-main,
.files-side {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  background: var(--cn-surface);
  border-radius: var(--cn-r-lg);
  box-shadow: var(--cn-shadow);
}

/* ── 主区：标题 + 上传区 + 文件表格 ── */
.files-head {
  flex: 0 0 auto;
  padding: 16px 20px 12px;
}

.files-body {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 14px;
  min-height: 0;
  padding: 0 20px 16px;
  overflow: hidden;
}

.block-title {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--cn-ink);
}

/* ── 上传区 ── */
.upload-block {
  display: flex;
  flex: 0 0 auto;
  flex-direction: column;
  gap: 8px;
}

.upload-uploader {
  width: 100%;
}

/* The dragger reads these two for its padding, drag-over state included. */
.upload-uploader :deep(.el-upload) {
  --el-upload-dragger-padding-vertical: 18px;
  --el-upload-dragger-padding-horizontal: 20px;
  width: 100%;
}

.upload-uploader :deep(.el-upload-dragger) {
  display: flex;
  gap: 16px;
  align-items: center;
  text-align: left;
  background: var(--cn-surface-2);
  border: 1.5px dashed color-mix(in srgb, var(--cn-ink-3) 45%, var(--cn-surface));
  border-radius: var(--cn-r-md);
}

.upload-uploader :deep(.el-upload:focus .el-upload-dragger),
.upload-uploader :deep(.el-upload-dragger:hover) {
  border-color: var(--cn-blue);
}

.upload-uploader :deep(.el-upload-dragger.is-dragover) {
  background: var(--cn-blue-soft);
  border-color: var(--cn-blue);
}

.upload-icon {
  display: grid;
  flex: 0 0 auto;
  place-items: center;
  width: 40px;
  height: 40px;
  font-size: 20px;
  color: var(--cn-blue);
  background: var(--cn-blue-soft);
  border-radius: var(--cn-r-md);
}

.upload-copy {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.upload-text {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--cn-ink);
}

.upload-text em {
  font-style: normal;
  color: var(--cn-blue);
}

.upload-hint {
  font-size: 12px;
  color: var(--cn-ink-3);
}

/* ── 文件表格 ── */
.list-block {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 8px;
  min-height: 0;
}

.list-head {
  display: flex;
  flex: 0 0 auto;
  gap: 12px;
  align-items: center;
}

.list-spacer {
  flex: 1 1 auto;
}

.file-count {
  font-size: 12px;
  color: var(--cn-ink-3);
}

.load-error {
  flex: 0 0 auto;
}

.sort-hint {
  flex: 0 0 auto;
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--cn-ink-3);
}

/*
 * The list is the only scrolling box of the page: it takes whatever height the
 * header, the upload zone and the toolbar leave over. `overflow-x: hidden` keeps
 * long file names from turning the table into a horizontally draggable area.
 */
.table-wrap {
  position: relative;
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  min-height: 0;
  overflow-x: hidden;
  overflow-y: auto;
}

.table-empty {
  display: flex;
  flex: 1 1 auto;
  align-items: center;
  justify-content: center;
  min-height: 0;
  padding: 8px 0;
}

.table-empty-text {
  flex: 0 0 auto;
  font-size: 13px;
  color: var(--cn-ink-2);
}

.file-list {
  flex: 0 0 auto;
  padding: 0;
  margin: 0;
  list-style: none;
}

.file-row {
  display: grid;
  grid-template-columns: 96px minmax(140px, 1fr) minmax(260px, 360px) 150px;
  gap: 12px;
  align-items: center;
  padding: 9px 10px;
  background: var(--cn-surface);
  border-top: 1px solid var(--cn-line);
  transition:
    background-color 0.15s ease,
    box-shadow 0.15s ease,
    opacity 0.15s ease;
}

.file-row:not(.file-row-header):hover {
  background: var(--cn-row-hover);
}

.file-row-header {
  position: sticky;
  top: 0;
  z-index: 1;
  padding: 0 10px 8px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.06em;
  color: var(--cn-ink-3);
  background: var(--cn-surface);
  border-top: none;
}

.file-row.is-dragging {
  opacity: 0.45;
}

.file-row.is-drag-over {
  background: var(--cn-blue-soft);
  box-shadow: inset 0 2px 0 var(--cn-blue);
}

.file-row.is-reordering {
  cursor: progress;
}

.file-drop-tail {
  padding: 10px;
  font-size: 12px;
  color: var(--cn-ink-3);
  text-align: center;
  background: var(--cn-surface-2);
  border-top: 1px dashed var(--cn-line);
  transition:
    color 0.15s ease,
    background-color 0.15s ease;
}

.file-drop-tail.is-drag-over {
  font-weight: 600;
  color: var(--cn-blue);
  background: var(--cn-blue-soft);
}

.col-handle {
  display: flex;
  align-items: center;
  gap: 2px;
}

.drag-handle,
.order-button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 24px;
  padding: 0;
  color: var(--cn-ink-3);
  cursor: grab;
  background: transparent;
  border: 0;
  border-radius: var(--cn-r-sm);
}

.drag-handle:hover:not(:disabled),
.order-button:hover:not(:disabled) {
  color: var(--cn-blue);
  background: var(--cn-surface-2);
}

.drag-handle:focus-visible,
.order-button:focus-visible {
  outline: 2px solid var(--cn-blue);
  outline-offset: 1px;
}

.drag-handle:disabled,
.order-button:disabled {
  cursor: not-allowed;
  opacity: 0.35;
}

.order-buttons {
  display: inline-flex;
}

.order-button {
  cursor: pointer;
  font-size: 12px;
}

.col-name {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.col-meta {
  display: grid;
  grid-template-columns: 64px 80px minmax(0, 1fr);
  gap: 12px;
  align-items: center;
  min-width: 0;
  font-size: 12.5px;
  color: var(--cn-ink-2);
}

.col-type {
  min-width: 0;
}

.col-size,
.col-time {
  font-family: var(--cn-mono);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.col-actions {
  display: flex;
  justify-content: flex-end;
  gap: 4px;
}

.col-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.file-name-icon {
  flex: 0 0 auto;
  color: var(--cn-blue);
}

.file-name-text {
  overflow: hidden;
  font-weight: 600;
  color: var(--cn-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.type-tag {
  --el-tag-bg-color: var(--cn-surface-3);
  --el-tag-border-color: transparent;
  --el-tag-text-color: var(--cn-ink-2);
  border-radius: var(--cn-r-pill);
}

/* ── 右侧栏：配额用量 / 允许格式 / 说明 ── */
.files-side {
  gap: 18px;
  padding: 16px;
  overflow-y: auto;
  font-size: 12px;
  color: var(--cn-ink-2);
}

.files-side h4 {
  margin: 0 0 8px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--cn-ink-3);
}

.side-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 14px;
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-md);
}

.side-row {
  display: flex;
  gap: 8px;
  justify-content: space-between;
}

.side-row b {
  font-weight: 600;
  color: var(--cn-ink);
}

.ext-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.ext-chip {
  padding: 2px 9px;
  font-size: 11.5px;
  color: var(--cn-ink-2);
  white-space: nowrap;
  background: var(--cn-surface-3);
  border-radius: var(--cn-r-pill);
}

.side-empty {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--cn-ink-3);
}

.side-empty + .side-empty {
  margin-top: 6px;
}

.ext-list + .side-empty {
  margin-top: 8px;
}

/* 窄屏：与笔记页、图谱页、搜索页、问答页一致直接隐藏侧栏，主区占满可用高度 */
@media (max-width: 1180px) {
  .files-workspace {
    grid-template-columns: minmax(0, 1fr);
  }

  .files-side {
    display: none;
  }
}

@media (max-width: 860px) {
  .file-row-header {
    display: none;
  }

  .file-row {
    grid-template-columns: auto minmax(0, 1fr) auto;
    grid-template-areas:
      'handle name actions'
      'meta meta meta';
    row-gap: 6px;
    padding: 10px 12px;
  }

  .col-handle {
    grid-area: handle;
  }

  .col-name {
    grid-area: name;
  }

  .col-meta {
    grid-area: meta;
    display: flex;
    flex-wrap: wrap;
    gap: 6px 12px;
    padding-left: 4px;
  }

  .col-actions {
    grid-area: actions;
  }
}

@media (max-width: 640px) {
  .files-head {
    padding: 12px 14px 8px;
  }

  .files-body {
    padding: 0 14px 14px;
  }

  .upload-uploader :deep(.el-upload) {
    --el-upload-dragger-padding-vertical: 14px;
    --el-upload-dragger-padding-horizontal: 14px;
  }

  .upload-uploader :deep(.el-upload-dragger) {
    gap: 12px;
  }
}

/*
 * 320/360/390 视口：排序手柄（3 个按钮）与下载/删除会占掉大半行宽，名称列只剩
 * 40/80/110px，长文件名不可读。此处把操作按钮挪到单独一行，让名称独占剩余宽度；
 * 手柄与操作按钮维持/放大触控目标，长文件名最多换行两行。430 及以上布局不变。
 */
@media (max-width: 420px) {
  .file-row {
    grid-template-columns: auto minmax(0, 1fr);
    grid-template-areas:
      'handle name'
      'meta meta'
      'actions actions';
  }

  .drag-handle,
  .order-button {
    width: 30px;
    height: 32px;
  }

  .col-actions {
    justify-content: flex-start;
    gap: 8px;
    padding-left: 2px;
  }

  .col-actions :deep(.el-button) {
    min-height: 36px;
    padding: 0 8px;
  }

  .file-name-text {
    display: -webkit-box;
    line-height: 1.45;
    white-space: normal;
    overflow-wrap: anywhere;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
  }
}
</style>
