<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import type { Component } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ChatDotRound,
  EditPen,
  Files,
  InfoFilled,
  Menu,
  Moon,
  Search,
  Setting,
  Share,
  Sunny,
} from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'
import { useNotesStore } from '@/stores/notes'
import { workspace } from '@/state/workspace'
import { isDark, toggleTheme } from '@/state/theme'
import CommandPalette from '@/components/CommandPalette.vue'
import { confirmDiscardUnsaved } from '@/utils/unsavedChanges'

defineProps<{ fluid?: boolean }>()

interface NavItem {
  name: string
  label: string
  icon: Component
}

const navItems: NavItem[] = [
  { name: 'home', label: '笔记', icon: EditPen },
  { name: 'graph', label: '知识图谱', icon: Share },
  { name: 'chat', label: 'AI 问答', icon: ChatDotRound },
  { name: 'search', label: '语义搜索', icon: Search },
  { name: 'files', label: '资料', icon: Files },
  { name: 'settings', label: '设置', icon: Setting },
  { name: 'about', label: '关于', icon: InfoFilled },
]

const auth = useAuthStore()
const notes = useNotesStore()
const route = useRoute()
const router = useRouter()
const drawerOpen = ref(false)
const paletteOpen = ref(false)
const initialized = ref(false)

const showUser = computed(() => Boolean(auth.user))

const routeLabel = computed(() => navItems.find((item) => item.name === route.name)?.label ?? '')

// 窄屏（≤640px）只有笔记页保留状态栏槽位，其余页面整条回收 30px。
const isNotesPage = computed(() => route.name === 'home')

const crumbs = computed(() => [routeLabel.value, ...workspace.trail].filter(Boolean))

const statusNote = computed(() => notes.selectedNote)

const wordCount = computed(() => (statusNote.value?.contentMd ?? '').replace(/\s/g, '').length)

const updatedAt = computed(() => {
  const noteId = statusNote.value?.noteId
  if (!noteId) return ''
  const summary = notes.notes.find((note) => note.noteId === noteId)
  if (!summary?.updatedAt) return ''
  return summary.updatedAt.slice(5, 16).replace('T', ' ')
})

const indexLabel = computed(() => {
  switch (statusNote.value?.indexStatus) {
    case 'INDEXED':
      return '已索引'
    case 'PROCESSING':
      return '索引中'
    case 'PENDING':
      return '待索引'
    case 'FAILED':
      return '索引失败'
    default:
      return ''
  }
})

const initial = computed(() => (auth.user?.username ?? '').slice(0, 1).toUpperCase())

function isActive(name: string): boolean {
  return route.name === name
}

async function handleLogout() {
  if (!(await confirmDiscardUnsaved('退出登录'))) return
  // The user explicitly discarded the edits; avoid a second prompt from the
  // route guard before the notes workspace unmounts.
  workspace.dirty = false
  auth.logout()
  drawerOpen.value = false
  await router.push({ name: 'login' })
}

async function handleLogin() {
  drawerOpen.value = false
  await router.push({ name: 'login' })
}

function closeDrawer() {
  drawerOpen.value = false
}

function handleGlobalKeydown(event: KeyboardEvent) {
  if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'k') {
    event.preventDefault()
    paletteOpen.value = !paletteOpen.value
  }
}

function handleBeforeUnload(event: BeforeUnloadEvent) {
  if (!workspace.dirty) return
  event.preventDefault()
  event.returnValue = ''
}

onMounted(async () => {
  await auth.initialize()
  initialized.value = true
  window.addEventListener('keydown', handleGlobalKeydown)
  window.addEventListener('beforeunload', handleBeforeUnload)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleGlobalKeydown)
  window.removeEventListener('beforeunload', handleBeforeUnload)
})
</script>

<template>
  <div class="app-layout">
    <header class="app-header">
      <RouterLink :to="{ name: 'home' }" class="app-brand" aria-label="校园笔记首页">
        <span class="brand-mark" aria-hidden="true">校</span>
        <span class="brand-text">校园笔记</span>
      </RouterLink>

      <nav class="app-crumbs" aria-label="面包屑">
        <template v-for="(crumb, index) in crumbs" :key="`${crumb}-${index}`">
          <i v-if="index > 0" aria-hidden="true">/</i>
          <span v-if="index < crumbs.length - 1">{{ crumb }}</span>
          <b v-else>{{ crumb }}</b>
        </template>
      </nav>

      <button type="button" class="app-cmdk" aria-label="打开命令面板" @click="paletteOpen = true">
        <el-icon><Search /></el-icon>
        <span>搜索笔记或输入命令</span>
        <kbd>⌘K</kbd>
      </button>

      <div v-if="showUser" class="app-user">
        <span class="app-avatar" aria-hidden="true">{{ initial }}</span>
        <span class="app-username" :title="auth.user?.username">{{ auth.user?.username }}</span>
        <span class="app-online" aria-hidden="true"></span>
        <span class="app-role">{{ auth.user?.role }}</span>
        <!-- 桌面便捷入口；手机端顶栏整体隐藏，切换走命令面板的同名命令 -->
        <button type="button" class="app-theme" aria-label="切换深色模式" @click="toggleTheme">
          <el-icon><component :is="isDark ? Sunny : Moon" /></el-icon>
        </button>
        <button type="button" class="app-logout" @click="handleLogout">退出</button>
      </div>
      <div v-else-if="initialized" class="app-user">
        <button type="button" class="app-logout" @click="handleLogin">登录</button>
      </div>

      <el-button
        class="nav-toggle"
        circle
        :icon="Menu"
        aria-label="打开导航"
        @click="drawerOpen = true"
      />
    </header>

    <!--
      手机端（≤640px）整条顶栏隐藏，搜索与导航改由这两个悬浮按钮提供；样式表在
      640px 以上把它们 `display: none`，桌面与平板的顶栏保持原样。
    -->
    <button
      type="button"
      class="floating-action is-search"
      aria-label="打开命令面板"
      @click="paletteOpen = true"
    >
      <el-icon><Search /></el-icon>
    </button>
    <button
      type="button"
      class="floating-action is-nav"
      aria-label="打开导航"
      @click="drawerOpen = true"
    >
      <el-icon><Menu /></el-icon>
    </button>

    <div class="app-body">
      <nav class="app-rail" aria-label="主导航">
        <RouterLink
          v-for="item in navItems"
          :key="item.name"
          :to="{ name: item.name }"
          class="app-rail-link"
          :class="{ 'is-active': isActive(item.name) }"
          :title="item.label"
          :aria-label="item.label"
        >
          <el-icon><component :is="item.icon" /></el-icon>
        </RouterLink>
      </nav>

      <main class="app-main" :class="{ 'is-fluid': fluid }">
        <slot />
      </main>
    </div>

    <footer
      class="app-status"
      :class="{ 'is-notes-page': isNotesPage, 'is-away': !workspace.editorAtTop }"
    >
      <span class="status-ok" :class="{ 'is-dirty': workspace.dirty }">
        <i class="status-dot" aria-hidden="true"></i>{{ workspace.dirty ? '未保存' : '已保存' }}
      </span>
      <template v-if="statusNote">
        <span>字数 <b>{{ wordCount }}</b></span>
        <span v-if="updatedAt">更新 <b>{{ updatedAt }}</b></span>
        <span v-if="indexLabel">索引 <b>{{ indexLabel }}</b></span>
      </template>
      <span class="status-spacer"></span>
      <span>⌘K 命令 · ⌘S 保存</span>
    </footer>

    <CommandPalette v-model="paletteOpen" />

    <el-drawer v-model="drawerOpen" direction="ltr" size="280px" title="导航" class="nav-drawer">
      <nav class="drawer-nav" aria-label="移动端导航">
        <RouterLink
          v-for="item in navItems"
          :key="item.name"
          :to="{ name: item.name }"
          class="drawer-link"
          :class="{ 'is-active': isActive(item.name) }"
          @click="closeDrawer"
        >
          <el-icon><component :is="item.icon" /></el-icon>
          <span>{{ item.label }}</span>
        </RouterLink>
      </nav>

      <div v-if="showUser" class="drawer-user">
        <div class="drawer-user-info">
          <span class="app-username">{{ auth.user?.username }}</span>
          <span class="app-role">{{ auth.user?.role }}</span>
        </div>
        <el-button type="danger" plain @click="handleLogout">退出登录</el-button>
      </div>
      <div v-else-if="initialized" class="drawer-user">
        <el-button type="primary" @click="handleLogin">登录</el-button>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.app-layout {
  display: flex;
  flex-direction: column;
  height: 100dvh;
  overflow: hidden;
  color: var(--cn-ink);
  background: var(--cn-canvas);
}

/* ── 顶栏：品牌 · 面包屑 · ⌘K · 用户 ── */
.app-header {
  display: flex;
  flex: 0 0 52px;
  align-items: center;
  gap: 16px;
  height: 52px;
  padding: 0 18px;
  background: var(--cn-surface);
  border-bottom: 1px solid var(--cn-line);
}

.app-brand {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  gap: 9px;
  font-size: 14.5px;
  font-weight: 700;
  color: var(--cn-ink);
  text-decoration: none;
}

.brand-mark {
  display: grid;
  place-items: center;
  width: 26px;
  height: 26px;
  font-size: 12px;
  font-weight: 700;
  color: #fff;
  background: var(--cn-grad);
  border-radius: 9px;
}

.app-crumbs {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  overflow: hidden;
  font-size: 12.5px;
  color: var(--cn-ink-3);
  white-space: nowrap;
}

.app-crumbs i {
  font-style: normal;
  color: var(--cn-separator);
}

.app-crumbs b {
  overflow: hidden;
  font-weight: 600;
  color: var(--cn-ink);
  text-overflow: ellipsis;
}

.app-cmdk {
  display: flex;
  flex: 1 1 auto;
  align-items: center;
  gap: 9px;
  max-width: 430px;
  height: 34px;
  padding: 0 8px 0 14px;
  margin: 0 auto;
  font-size: 12.5px;
  color: var(--cn-ink-3);
  cursor: pointer;
  background: var(--cn-surface-2);
  border: 1px solid var(--cn-line);
  border-radius: var(--cn-r-pill);
}

.app-cmdk:hover {
  color: var(--cn-ink-2);
  border-color: var(--cn-line-strong);
}

.app-cmdk kbd {
  padding: 3px 7px;
  margin-left: auto;
  font-family: var(--cn-mono);
  font-size: 11px;
  color: var(--cn-purple);
  background: var(--cn-purple-soft);
  border-radius: 7px;
}

.app-user {
  display: flex;
  flex: 0 0 auto;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
  color: var(--cn-ink-2);
  white-space: nowrap;
}

.app-avatar {
  display: grid;
  place-items: center;
  width: 28px;
  height: 28px;
  font-size: 12px;
  font-weight: 700;
  color: #fff;
  background: var(--cn-grad);
  border-radius: 50%;
}

.app-username {
  max-width: 160px;
  overflow: hidden;
  text-overflow: ellipsis;
}

.app-online {
  width: 7px;
  height: 7px;
  background: var(--cn-green);
  border-radius: 50%;
  box-shadow: 0 0 0 3px rgba(34, 197, 94, 0.16);
}

.app-role {
  padding: 2px 9px;
  font-size: 11px;
  color: var(--cn-ink-2);
  background: var(--cn-surface-3);
  border-radius: var(--cn-r-pill);
}

.app-theme {
  display: grid;
  place-items: center;
  width: 28px;
  height: 28px;
  padding: 0;
  font-size: 15px;
  color: var(--cn-ink-2);
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 9px;
}

.app-theme:hover {
  color: var(--cn-ink);
  background: var(--cn-surface-3);
}

.app-logout {
  padding: 0;
  font-size: 12.5px;
  color: var(--cn-ink-2);
  cursor: pointer;
  background: transparent;
  border: 0;
}

.app-logout:hover {
  color: var(--cn-blue);
}

.nav-toggle {
  display: none;
  flex: 0 0 auto;
  margin-left: auto;
}

/* ── 手机悬浮按钮：搜索（左）/ 导航（右） ── */
.floating-action {
  position: fixed;
  top: 12px;
  z-index: 1200;
  display: none;
  place-items: center;
  width: 44px;
  height: 44px;
  padding: 0;
  font-size: 18px;
  color: var(--cn-ink-2);
  cursor: pointer;
  background: color-mix(in srgb, var(--cn-surface) 88%, transparent);
  border: 0;
  border-radius: 50%;
  box-shadow: var(--cn-shadow-lg);
}

/* 导航贴右上角，搜索在它左边，两颗之间留 8px */
.floating-action.is-nav {
  right: 12px;
}

.floating-action.is-search {
  right: 64px;
}

.floating-action:hover {
  color: var(--cn-ink);
}

/* ── 主体：图标栏卡片 + 内容区 ── */
.app-body {
  display: flex;
  flex: 1 1 auto;
  gap: 8px;
  min-height: 0;
  padding: 8px;
  overflow: hidden;
}

.app-rail {
  display: flex;
  flex: 0 0 52px;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  width: 52px;
  padding: 12px 0;
  background: var(--cn-surface);
  border-radius: var(--cn-r-lg);
  box-shadow: var(--cn-shadow);
}

.app-rail-link {
  display: grid;
  place-items: center;
  width: 36px;
  height: 36px;
  color: var(--cn-ink-3);
  border-radius: 12px;
  transition:
    color 0.15s ease,
    background-color 0.15s ease;
}

.app-rail-link:hover {
  color: var(--cn-ink);
  background: var(--cn-surface-3);
}

.app-rail-link.is-active {
  color: #fff;
  background: var(--cn-grad);
  box-shadow: 0 10px 18px -10px rgba(91, 141, 239, 0.9);
}

.app-main {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: auto;
}

.app-main.is-fluid {
  overflow: hidden;
}

/* ── 底部状态栏 ── */
.app-status {
  display: flex;
  flex: 0 0 30px;
  align-items: center;
  gap: 16px;
  height: 30px;
  padding: 0 18px;
  font-size: 11.5px;
  color: var(--cn-ink-3);
  background: var(--cn-surface);
  border-top: 1px solid var(--cn-line);
}

.app-status b {
  font-weight: 600;
  color: var(--cn-ink-2);
}

.status-ok {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-weight: 600;
  color: var(--cn-green);
}

.status-ok.is-dirty {
  color: var(--cn-amber);
}

.status-dot {
  width: 7px;
  height: 7px;
  background: currentcolor;
  border-radius: 50%;
}

.status-spacer {
  flex: 1;
}

/* ── 移动端抽屉 ── */
.drawer-nav {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.drawer-link {
  display: flex;
  gap: 8px;
  align-items: center;
  padding: 10px 12px;
  font-size: 14px;
  color: var(--cn-ink-2);
  text-decoration: none;
  border-radius: var(--cn-r-sm);
}

.drawer-link:hover,
.drawer-link.is-active {
  font-weight: 600;
  color: var(--cn-blue);
  background: var(--cn-blue-soft);
}

.drawer-user {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding-top: 16px;
  margin-top: 20px;
  border-top: 1px solid var(--cn-line);
}

.drawer-user-info {
  display: flex;
  gap: 8px;
  align-items: center;
}

@media (max-width: 900px) {
  .app-rail,
  .app-crumbs,
  .app-user {
    display: none;
  }

  .nav-toggle {
    display: inline-flex;
  }

  .app-body {
    padding: 8px;
  }
}

@media (max-width: 640px) {
  /*
   * 搜索与导航改成悬浮按钮后，顶栏里剩下的品牌标、「校园笔记」、⌘K 徽标、面包屑
   * 与用户区（后两者在 ≤900px 本来就已隐藏）都不再需要，整条顶栏直接回收 52px。
   */
  .app-header {
    display: none;
  }

  .floating-action {
    display: grid;
  }

  /*
   * 手机没有 ⌘K / ⌘S 快捷键，字数与 md-editor 页脚重复，状态栏在这里没有用处。
   * 笔记页之外整条不渲染，把 30px 还给内容区。
   */
  .app-status:not(.is-notes-page) {
    display: none;
  }

  /*
   * 笔记页保留 30px 槽位，只做淡入淡出：编辑区在顶端时出现，往下滑时让位，
   * 内容高度不会跟着跳变。
   */
  .app-status.is-notes-page {
    transition:
      opacity 0.2s ease,
      visibility 0.2s;
  }

  .app-status.is-notes-page.is-away {
    visibility: hidden;
    opacity: 0;
  }
}
</style>
