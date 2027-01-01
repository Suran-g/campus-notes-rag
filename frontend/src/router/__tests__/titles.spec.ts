import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory } from 'vue-router'
import {
  DEFAULT_PAGE_TITLE,
  SITE_NAME,
  applyPageTitle,
  createAppRouter,
  pageTitleFor,
} from '@/router'

const auth = vi.hoisted(() => ({
  initialize: vi.fn(),
  isAuthenticated: false,
}))

vi.mock('@/stores/auth', () => ({
  useAuthStore: () => auth,
}))
// 标题逻辑不依赖页面实现；用空组件替换页面，避免测试把各视图及其依赖一起编译。
vi.mock('@/views/AboutView.vue', () => ({ default: { name: 'AboutView', render: () => null } }))
vi.mock('@/views/LoginView.vue', () => ({ default: { name: 'LoginView', render: () => null } }))
vi.mock('@/views/RegisterView.vue', () => ({ default: { name: 'RegisterView', render: () => null } }))

const ROUTE_TITLES: Record<string, string> = {
  home: '笔记 · 校园笔记',
  graph: '知识图谱 · 校园笔记',
  search: '语义搜索 · 校园笔记',
  chat: 'AI 问答 · 校园笔记',
  files: '资料 · 校园笔记',
  settings: '设置 · 校园笔记',
  about: '关于 · 校园笔记',
  login: '登录 · 校园笔记',
  register: '注册 · 校园笔记',
}

describe('page language and titles', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    auth.initialize.mockResolvedValue(undefined)
    auth.isAuthenticated = false
    document.title = 'Vite App'
  })

  it('declares zh-CN and a non-placeholder default title in index.html', () => {
    const html = readFileSync(resolve(process.cwd(), 'index.html'), 'utf8')
    expect(html).toContain('<html lang="zh-CN">')
    expect(html).toContain('<title>校园笔记</title>')
    expect(html).not.toContain('Vite App')
  })

  it('declares a distinct title for every named route', () => {
    const router = createAppRouter(createMemoryHistory())
    const routes = new Map(router.getRoutes().map((route) => [String(route.name), route]))

    for (const [name, title] of Object.entries(ROUTE_TITLES)) {
      expect(routes.get(name)?.meta.title, `route ${name} title`).toBe(title)
    }

    const titles = [...routes.values()].map((route) => route.meta.title)
    expect(new Set(titles).size).toBe(routes.size)
    expect(routes.size).toBe(Object.keys(ROUTE_TITLES).length)
  })

  it('falls back to the site name when a route has no usable title', () => {
    expect(pageTitleFor({ meta: {} } as never)).toBe(DEFAULT_PAGE_TITLE)
    expect(pageTitleFor({ meta: { title: '   ' } } as never)).toBe(DEFAULT_PAGE_TITLE)
    expect(pageTitleFor({ meta: { title: 42 } } as never)).toBe(DEFAULT_PAGE_TITLE)
    expect(pageTitleFor({ meta: { title: ' 页面不存在 · 校园笔记 ' } } as never)).toBe(
      '页面不存在 · 校园笔记',
    )
    expect(SITE_NAME).toBe('校园笔记')
  })

  it('updates document.title through the router afterEach hook', async () => {
    const router = createAppRouter(createMemoryHistory())

    await router.push('/about')
    expect(document.title).toBe('关于 · 校园笔记')

    await router.push('/login')
    expect(document.title).toBe('登录 · 校园笔记')

    await router.push('/register')
    expect(document.title).toBe('注册 · 校园笔记')

    // 未匹配的路由也必须有标题，不能回退到构建工具默认值。
    await router.push('/definitely-not-a-route')
    expect(document.title).toBe(DEFAULT_PAGE_TITLE)
    expect(document.title).not.toBe('Vite App')
  })

  it('keeps the composed site suffix when applying a route title', () => {
    applyPageTitle({ meta: { title: '页面不存在 · 校园笔记' } } as never)
    expect(document.title).toBe('页面不存在 · 校园笔记')
  })
})
