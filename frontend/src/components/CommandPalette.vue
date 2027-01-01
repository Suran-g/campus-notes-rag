<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import type { Component } from 'vue'
import { useRouter } from 'vue-router'
import {
  ChatDotRound,
  Document,
  Files,
  InfoFilled,
  Moon,
  Plus,
  Search,
  Setting,
  Share,
  Sunny,
} from '@element-plus/icons-vue'
import { useNotesStore } from '@/stores/notes'
import { isDark, toggleTheme } from '@/state/theme'

const props = defineProps<{ modelValue: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [value: boolean] }>()

interface PaletteItem {
  id: string
  group: '建议' | '最近笔记'
  label: string
  sub?: string
  kbd?: string
  icon?: Component
  run: () => void
}

const router = useRouter()
const notes = useNotesStore()
const query = ref('')
const activeIndex = ref(0)
const inputRef = ref<HTMLInputElement | null>(null)

function go(name: string) {
  router.push({ name })
}

const commands = computed<PaletteItem[]>(() => [
  { id: 'new', group: '建议', label: '新建笔记', kbd: '⌘N', icon: Plus, run: () => void createNote() },
  { id: 'graph', group: '建议', label: '打开知识图谱', kbd: '⌘G', icon: Share, run: () => go('graph') },
  { id: 'search', group: '建议', label: '打开语义搜索', icon: Search, run: () => go('search') },
  { id: 'chat', group: '建议', label: '打开 AI 问答', icon: ChatDotRound, run: () => go('chat') },
  { id: 'files', group: '建议', label: '打开资料', icon: Files, run: () => go('files') },
  { id: 'settings', group: '建议', label: '打开设置', icon: Setting, run: () => go('settings') },
  { id: 'about', group: '建议', label: '打开关于', icon: InfoFilled, run: () => go('about') },
  // 追加在最后：手机端顶栏整体隐藏，这是那里唯一的切换入口。
  {
    id: 'theme',
    group: '建议',
    label: '切换深色模式',
    icon: isDark.value ? Sunny : Moon,
    run: () => toggleTheme(),
  },
])

async function createNote() {
  await router.push({ name: 'home' })
  await notes.createNote()
}

const noteItems = computed<PaletteItem[]>(() => {
  const keyword = query.value.trim().toLowerCase()
  return notes.notes
    .filter((note) => !keyword || note.title.toLowerCase().includes(keyword))
    .slice(0, 6)
    .map((note) => ({
      id: `note-${note.noteId}`,
      group: '最近笔记' as const,
      label: note.title,
      sub: '笔记',
      icon: Document,
      run: () => router.push({ name: 'home', query: { note: note.noteId } }),
    }))
})

const items = computed<PaletteItem[]>(() => {
  const keyword = query.value.trim().toLowerCase()
  const filtered = commands.value.filter((item) => !keyword || item.label.toLowerCase().includes(keyword))
  return [...filtered, ...noteItems.value]
})

const groups = computed(() => {
  const buckets: { name: string; items: (PaletteItem & { index: number })[] }[] = []
  items.value.forEach((item, index) => {
    const bucket = buckets.find((b) => b.name === item.group)
    if (bucket) bucket.items.push({ ...item, index })
    else buckets.push({ name: item.group, items: [{ ...item, index }] })
  })
  return buckets
})

function close() {
  emit('update:modelValue', false)
}

function run(item: PaletteItem | undefined) {
  if (!item) return
  close()
  item.run()
}

function handleKeydown(event: KeyboardEvent) {
  // Enter commits an IME candidate while composing; only act after it.
  if (event.isComposing) return
  const total = items.value.length
  if (event.key === 'Escape') {
    event.preventDefault()
    close()
    return
  }
  if (!total) return
  if (event.key === 'ArrowDown') {
    event.preventDefault()
    activeIndex.value = (activeIndex.value + 1) % total
  } else if (event.key === 'ArrowUp') {
    event.preventDefault()
    activeIndex.value = (activeIndex.value - 1 + total) % total
  } else if (event.key === 'Enter') {
    event.preventDefault()
    run(items.value[activeIndex.value])
  }
}

watch(
  () => props.modelValue,
  async (open) => {
    if (!open) return
    // The palette can be opened from any route (or a deep link); make sure the
    // note list is available instead of showing a misleading "no matches".
    if (!notes.notes.length && !notes.loading) {
      void notes.loadWorkspace().catch(() => {})
    }
    query.value = ''
    activeIndex.value = 0
    await nextTick()
    inputRef.value?.focus()
  },
)

watch(query, () => {
  activeIndex.value = 0
})
</script>

<template>
  <Teleport to="body">
    <div v-if="modelValue" class="cn-mask" @click.self="close">
      <div class="cn-palette" role="dialog" aria-label="命令面板">
        <div class="cn-palette-input">
          <el-icon><Search /></el-icon>
          <input
            ref="inputRef"
            v-model="query"
            type="text"
            placeholder="输入命令或搜索笔记…"
            aria-label="输入命令或搜索笔记"
            @keydown="handleKeydown"
          />
          <kbd>esc</kbd>
        </div>

        <div class="cn-palette-body">
          <template v-for="group in groups" :key="group.name">
            <div class="cn-palette-group">{{ group.name }}</div>
            <button
              v-for="item in group.items"
              :key="item.id"
              type="button"
              class="cn-palette-item"
              :class="{ 'is-active': item.index === activeIndex }"
              @mouseenter="activeIndex = item.index"
              @click="run(item)"
            >
              <el-icon v-if="item.icon"><component :is="item.icon" /></el-icon>
              <span class="label">{{ item.label }}</span>
              <span v-if="item.sub" class="sub">{{ item.sub }}</span>
              <kbd v-if="item.kbd">{{ item.kbd }}</kbd>
            </button>
          </template>
          <p v-if="!items.length" class="cn-palette-empty">
            {{ notes.loading ? '正在加载笔记…' : '没有匹配的结果' }}
          </p>
        </div>

        <div class="cn-palette-foot">↑↓ 选择 · ↵ 打开 · esc 关闭</div>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.cn-mask {
  position: fixed;
  inset: 0;
  z-index: 3000;
  display: grid;
  place-items: start center;
  padding-top: 118px;
  background: rgba(31, 41, 55, 0.26);
  backdrop-filter: blur(3px);
}

.cn-palette {
  width: min(560px, calc(100vw - 32px));
  overflow: hidden;
  background: var(--cn-surface);
  border-radius: 20px;
  box-shadow: var(--cn-shadow-lg);
}

.cn-palette-input {
  display: flex;
  gap: 10px;
  align-items: center;
  padding: 16px 18px;
  color: var(--cn-ink-3);
  border-bottom: 1px solid var(--cn-line);
}

.cn-palette-input input {
  flex: 1;
  min-width: 0;
  font-size: 14px;
  color: var(--cn-ink);
  background: transparent;
  border: 0;
  outline: 0;
}

.cn-palette-input kbd,
.cn-palette-item kbd {
  padding: 3px 7px;
  font-family: var(--cn-mono);
  font-size: 11px;
  color: var(--cn-ink-3);
  background: var(--cn-surface-2);
  border-radius: 7px;
}

.cn-palette-body {
  max-height: 360px;
  overflow: auto;
  padding-bottom: 6px;
}

.cn-palette-group {
  padding: 12px 18px 4px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--cn-ink-3);
}

.cn-palette-item {
  display: flex;
  gap: 10px;
  align-items: center;
  width: 100%;
  padding: 9px 18px;
  font-size: 13px;
  color: var(--cn-ink);
  text-align: left;
  cursor: pointer;
  background: transparent;
  border: 0;
}

.cn-palette-item .label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cn-palette-item .sub,
.cn-palette-item kbd {
  margin-left: auto;
}

.cn-palette-item .sub {
  font-size: 11.5px;
  color: var(--cn-ink-3);
}

.cn-palette-item.is-active {
  font-weight: 600;
  color: var(--cn-blue);
  background: var(--cn-blue-soft);
}

.cn-palette-empty {
  padding: 18px;
  margin: 0;
  font-size: 13px;
  color: var(--cn-ink-3);
  text-align: center;
}

.cn-palette-foot {
  padding: 10px 18px;
  font-size: 11.5px;
  color: var(--cn-ink-3);
  background: var(--cn-surface-2);
  border-top: 1px solid var(--cn-line);
}

/*
 * 手机（≤640px）：118px 的顶部留白在矮屏上会把面板底部挤出屏幕，所以改成随视口
 * 高度的 8vh，并让遮罩自身可滚；手机没有键盘，页脚的按键提示不再需要。
 */
@media (max-width: 640px) {
  .cn-mask {
    padding-top: 8vh;
    overflow-y: auto;
  }

  .cn-palette-foot {
    display: none;
  }
}

/*
 * 矮视口（例如 844×390 / 915×412 横屏手机）：只按宽度判断会漏掉这类窗口。
 * 让面板整体受视口高度约束，条目区内部滚动，末尾命令仍然可达。
 */
@media (max-height: 640px) {
  .cn-mask {
    padding-top: 8vh;
    overflow-y: auto;
  }

  .cn-palette {
    display: flex;
    flex-direction: column;
    max-height: calc(100dvh - 16vh);
  }

  .cn-palette-body {
    flex: 1 1 auto;
    min-height: 0;
    overflow-y: auto;
  }
}
</style>
