import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { createAppRouter } from '@/router'

const auth = vi.hoisted(() => ({
  initialize: vi.fn(),
  isAuthenticated: false,
}))

vi.mock('@/stores/auth', () => ({
  useAuthStore: () => auth,
}))

describe('not-found route', () => {
  beforeEach(() => {
    auth.initialize.mockReset()
    auth.initialize.mockResolvedValue(undefined)
    auth.isAuthenticated = false
    document.title = 'Vite App'
  })

  it('keeps every known route resolving to its original name', () => {
    const router = createAppRouter(createMemoryHistory())
    const names: Array<[string, string]> = [
      ['/', 'home'],
      ['/graph', 'graph'],
      ['/search', 'search'],
      ['/chat', 'chat'],
      ['/files', 'files'],
      ['/settings', 'settings'],
      ['/about', 'about'],
      ['/login', 'login'],
      ['/register', 'register'],
    ]

    for (const [path, name] of names) {
      expect(router.resolve(path).name).toBe(name)
    }
  })

  it('resolves unknown paths, including nested and query paths, to the 404 page', () => {
    const router = createAppRouter(createMemoryHistory())

    for (const path of [
      '/definitely-not-a-route-qa',
      '/notes/123/unknown',
      '/search/extra?q=极限',
    ]) {
      const resolved = router.resolve(path)
      expect(resolved.name).toBe('not-found')
      expect(resolved.meta.title).toBe('页面不存在 · 校园笔记')
    }
  })

  it('renders a readable 404 page with home and about links for an anonymous visitor', async () => {
    const router = createAppRouter(createMemoryHistory())
    await router.push('/definitely-not-a-route-qa')
    await router.isReady()

    const wrapper = mount({ template: '<RouterView />' }, { global: { plugins: [router] } })
    await flushPromises()

    expect(wrapper.text()).toContain('404')
    expect(wrapper.text()).toContain('页面不存在')
    expect(wrapper.text()).toContain('/definitely-not-a-route-qa')

    const links = wrapper.findAll('a')
    const home = links.find((link) => link.text().includes('返回首页'))
    const about = links.find((link) => link.text().includes('关于本站'))
    expect(home?.attributes('href')).toBe('/')
    expect(about?.attributes('href')).toBe('/about')
    expect(document.title).toBe('页面不存在 · 校园笔记')
  })

  it('falls back to the default title when the route record has no title', async () => {
    const { default: NotFoundView } = await import('@/views/NotFoundView.vue')
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/', name: 'home', component: { template: '<div />' } },
        { path: '/about', name: 'about', component: { template: '<div />' } },
        { path: '/:pathMatch(.*)*', component: NotFoundView },
      ],
    })
    await router.push('/missing')
    await router.isReady()

    const wrapper = mount({ template: '<RouterView />' }, { global: { plugins: [router] } })
    await flushPromises()

    expect(wrapper.text()).toContain('页面不存在')
    expect(wrapper.find('h1').text()).toBe('页面不存在')
    expect(document.title).toBe('页面不存在 · 校园笔记')
  })

  it('restores the previous title when leaving the 404 page', async () => {
    const router = createAppRouter(createMemoryHistory())
    await router.push('/still-not-a-route')
    await router.isReady()

    const wrapper = mount({ template: '<RouterView />' }, { global: { plugins: [router] } })
    await flushPromises()
    expect(document.title).toBe('页面不存在 · 校园笔记')

    wrapper.unmount()
    expect(document.title).toBe('Vite App')
  })
})
