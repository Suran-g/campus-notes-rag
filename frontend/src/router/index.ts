import { createRouter, createWebHistory } from 'vue-router'
import type { RouteLocationNormalized, RouteLocationRaw, RouterHistory } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

export const SITE_NAME = '校园笔记'
export const DEFAULT_PAGE_TITLE = SITE_NAME

/** 页面标题（`meta.title` 优先，未声明时回退到站点名，避免出现构建工具默认标题）。 */
export function pageTitleFor(to: Pick<RouteLocationNormalized, 'meta'>): string {
  const title = to.meta?.title
  return typeof title === 'string' && title.trim() ? title.trim() : DEFAULT_PAGE_TITLE
}

/** 供路由 `afterEach` 与测试调用：把当前路由的标题同步到 `document.title`。 */
export function applyPageTitle(to: Pick<RouteLocationNormalized, 'meta'>): void {
  if (typeof document !== 'undefined') {
    document.title = pageTitleFor(to)
  }
}

export async function authGuard(to: RouteLocationNormalized): Promise<true | RouteLocationRaw> {
  const auth = useAuthStore()
  await auth.initialize()

  if (to.meta.requiresAuth && !auth.isAuthenticated) {
    return { name: 'login', query: { redirect: to.fullPath } }
  }
  if ((to.name === 'login' || to.name === 'register') && auth.isAuthenticated) {
    return { name: 'home' }
  }
  return true
}

export function createAppRouter(
  history: RouterHistory = createWebHistory(import.meta.env.BASE_URL),
) {
  const router = createRouter({
    history,
    routes: [
      {
        path: '/',
        name: 'home',
        component: () => import('@/views/NotesView.vue'),
        meta: { requiresAuth: true, title: '笔记 · 校园笔记' },
      },
      {
        path: '/graph',
        name: 'graph',
        component: () => import('@/views/GraphView.vue'),
        meta: { requiresAuth: true, title: '知识图谱 · 校园笔记' },
      },
      {
        path: '/search',
        name: 'search',
        component: () => import('@/views/SearchView.vue'),
        meta: { requiresAuth: true, title: '语义搜索 · 校园笔记' },
      },
      {
        path: '/chat',
        name: 'chat',
        component: () => import('@/views/ChatView.vue'),
        meta: { requiresAuth: true, title: 'AI 问答 · 校园笔记' },
      },
      {
        path: '/files',
        name: 'files',
        component: () => import('@/views/FilesView.vue'),
        meta: { requiresAuth: true, title: '资料 · 校园笔记' },
      },
      {
        path: '/settings',
        name: 'settings',
        component: () => import('@/views/SettingsView.vue'),
        meta: { requiresAuth: true, title: '设置 · 校园笔记' },
      },
      {
        path: '/about',
        name: 'about',
        component: () => import('@/views/AboutView.vue'),
        meta: { title: '关于 · 校园笔记' },
      },
      {
        path: '/login',
        name: 'login',
        component: () => import('@/views/LoginView.vue'),
        meta: { title: '登录 · 校园笔记' },
      },
      {
        path: '/register',
        name: 'register',
        component: () => import('@/views/RegisterView.vue'),
        meta: { title: '注册 · 校园笔记' },
      },
    ],
  })

  router.beforeEach(authGuard)
  // 每次导航成功后同步页面标题；catch-all（#145）等后续路由只要声明 meta.title 即可自动生效。
  router.afterEach((to) => {
    applyPageTitle(to)
  })
  return router
}

const router = createAppRouter()
export default router
