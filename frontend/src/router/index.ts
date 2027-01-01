import { createRouter, createWebHistory } from 'vue-router'
import type { RouteLocationNormalized, RouteLocationRaw, RouterHistory } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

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
        meta: { requiresAuth: true },
      },
      {
        path: '/graph',
        name: 'graph',
        component: () => import('@/views/GraphView.vue'),
        meta: { requiresAuth: true },
      },
      {
        path: '/search',
        name: 'search',
        component: () => import('@/views/SearchView.vue'),
        meta: { requiresAuth: true },
      },
      {
        path: '/chat',
        name: 'chat',
        component: () => import('@/views/ChatView.vue'),
        meta: { requiresAuth: true },
      },
      {
        path: '/files',
        name: 'files',
        component: () => import('@/views/FilesView.vue'),
        meta: { requiresAuth: true },
      },
      {
        path: '/settings',
        name: 'settings',
        component: () => import('@/views/SettingsView.vue'),
        meta: { requiresAuth: true },
      },
      {
        path: '/about',
        name: 'about',
        component: () => import('@/views/AboutView.vue'),
      },
      {
        path: '/login',
        name: 'login',
        component: () => import('@/views/LoginView.vue'),
      },
      {
        path: '/register',
        name: 'register',
        component: () => import('@/views/RegisterView.vue'),
      },
      {
        // Keep this record last: every unknown path falls through to the 404
        // page instead of rendering an empty router-view with a no-match warning.
        path: '/:pathMatch(.*)*',
        name: 'not-found',
        component: () => import('@/views/NotFoundView.vue'),
        meta: { title: '页面不存在 · 校园笔记' },
      },
    ],
  })

  router.beforeEach(authGuard)
  return router
}

const router = createAppRouter()
export default router
