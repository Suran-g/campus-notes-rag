<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import type { Component } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ChatDotRound,
  EditPen,
  Files,
  InfoFilled,
  Menu,
  Search,
  Setting,
  Share,
} from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'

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
const route = useRoute()
const router = useRouter()
const drawerOpen = ref(false)
const initialized = ref(false)

const showUser = computed(() => Boolean(auth.user))

function isActive(name: string): boolean {
  return route.name === name
}

async function handleLogout() {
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

onMounted(async () => {
  await auth.initialize()
  initialized.value = true
})
</script>

<template>
  <div class="app-layout">
    <header class="app-header">
      <RouterLink :to="{ name: 'home' }" class="app-brand" aria-label="校园笔记首页">
        <span class="brand-mark" aria-hidden="true">校</span>
        <span class="brand-text">校园笔记</span>
      </RouterLink>

      <nav class="app-nav" aria-label="主导航">
        <RouterLink
          v-for="item in navItems"
          :key="item.name"
          :to="{ name: item.name }"
          class="app-nav-link"
          :class="{ 'is-active': isActive(item.name) }"
        >
          <el-icon><component :is="item.icon" /></el-icon>
          <span>{{ item.label }}</span>
        </RouterLink>
      </nav>

      <div v-if="showUser" class="app-user">
        <span class="app-username" :title="auth.user?.username">{{ auth.user?.username }}</span>
        <el-tag size="small" type="info" effect="plain">{{ auth.user?.role }}</el-tag>
        <el-button link type="danger" @click="handleLogout">退出登录</el-button>
      </div>
      <div v-else-if="initialized" class="app-user">
        <el-button link type="primary" @click="handleLogin">登录</el-button>
      </div>

      <el-button
        class="nav-toggle"
        circle
        :icon="Menu"
        aria-label="打开导航"
        @click="drawerOpen = true"
      />
    </header>

    <main class="app-main" :class="{ 'is-fluid': fluid }">
      <slot />
    </main>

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
          <el-tag size="small" type="info" effect="plain">{{ auth.user?.role }}</el-tag>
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
  color: var(--el-text-color-primary);
  background: var(--cn-canvas);
}

.app-header {
  position: sticky;
  top: 0;
  z-index: 20;
  display: flex;
  flex: 0 0 56px;
  align-items: center;
  gap: 16px;
  height: 56px;
  padding: 0 20px;
  background: var(--cn-surface);
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.app-brand {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  gap: 8px;
  color: var(--el-text-color-primary);
  text-decoration: none;
}

.brand-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  font-size: 15px;
  font-weight: 700;
  color: var(--cn-surface);
  background: var(--el-color-primary);
  border-radius: 7px;
}

.brand-text {
  font-size: 17px;
  font-weight: 600;
  white-space: nowrap;
}

.app-nav {
  display: flex;
  flex: 1 1 auto;
  gap: 2px;
  align-items: center;
  min-width: 0;
  margin-left: 8px;
  overflow: hidden;
}

.app-nav-link {
  display: inline-flex;
  flex: 0 0 auto;
  gap: 5px;
  align-items: center;
  padding: 6px 10px;
  font-size: 13px;
  color: var(--el-text-color-regular);
  text-decoration: none;
  border-radius: 6px;
  transition:
    color 0.15s ease,
    background-color 0.15s ease;
}

.app-nav-link:hover {
  color: var(--el-color-primary);
  background: var(--el-fill-color-light);
}

.app-nav-link.is-active {
  font-weight: 600;
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}

.app-user {
  display: flex;
  flex: 0 0 auto;
  gap: 8px;
  align-items: center;
  margin-left: auto;
}

.app-username {
  max-width: 160px;
  overflow: hidden;
  font-size: 13px;
  color: var(--el-text-color-regular);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.nav-toggle {
  display: none;
  flex: 0 0 auto;
  margin-left: auto;
}

.app-main {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  min-height: 0;
  overflow: auto;
}

.app-main.is-fluid {
  overflow: hidden;
}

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
  color: var(--el-text-color-regular);
  text-decoration: none;
  border-radius: 6px;
}

.drawer-link:hover,
.drawer-link.is-active {
  font-weight: 600;
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}

.drawer-user {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding-top: 16px;
  margin-top: 20px;
  border-top: 1px solid var(--el-border-color-lighter);
}

.drawer-user-info {
  display: flex;
  gap: 8px;
  align-items: center;
}

@media (max-width: 960px) {
  .app-nav,
  .app-user {
    display: none;
  }

  .nav-toggle {
    display: inline-flex;
  }
}

@media (max-width: 640px) {
  .app-header {
    gap: 10px;
    padding: 0 12px;
  }

  .brand-text {
    font-size: 16px;
  }
}
</style>
