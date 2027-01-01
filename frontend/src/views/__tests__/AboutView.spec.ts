import { DOMWrapper, flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'
import { createPinia } from 'pinia'
import AboutView from '@/views/AboutView.vue'
import { api } from '@/api/http'
import { TOKEN_KEY } from '@/api/token'
import { useAuthStore } from '@/stores/auth'

const push = vi.hoisted(() => vi.fn())

vi.mock('vue-router', () => ({
  useRouter: () => ({ push }),
  useRoute: () => ({ name: 'about' }),
}))

const RouterLinkStub = {
  name: 'RouterLink',
  props: ['to'],
  template: '<a><slot /></a>',
}

const SHELL_SELECTORS = [
  '.app-layout',
  '.app-header',
  '.app-rail',
  '.app-status',
  'button[aria-label="打开命令面板"]',
]

const CONTENT_HEADINGS = [
  '版本信息',
  '项目简介',
  '开源使用原则',
  '架构',
  '依赖与许可',
  '前端依赖',
  '后端依赖',
  '开发与测试依赖',
]

/**
 * The real shell is mounted on purpose: whether a visitor gets it is the whole
 * point of the page, so the specs look at what is actually rendered.
 */
async function mountView({ signedIn = false } = {}) {
  const pinia = createPinia()
  if (signedIn) {
    const auth = useAuthStore(pinia)
    auth.token = 'token'
    auth.user = { userId: '1', username: 'alice', role: 'STUDENT' }
    auth.initialized = true
  }

  const wrapper = mount(AboutView, {
    global: {
      plugins: [pinia, ElementPlus],
      stubs: { RouterLink: RouterLinkStub },
    },
  })
  await flushPromises()
  return wrapper
}

type View = Awaited<ReturnType<typeof mountView>>

/*
 * Every block of the page is a heading plus its own content, so the specs look a
 * block up by the heading text a reader sees and read the rendered content back
 * from it. Nothing here asserts a style.
 */
function blockByHeading(wrapper: View, heading: string) {
  const found = wrapper.findAll('h2, h3').find((item) => item.text() === heading)
  if (!found) throw new Error(`heading ${heading} not found`)
  const block = found.element.parentElement
  if (!block) throw new Error(`heading ${heading} has no block`)
  return new DOMWrapper(block)
}

function dependencyRows(wrapper: View, heading: string): string[][] {
  return blockByHeading(wrapper, heading)
    .findAll('tbody tr')
    .map((row) => row.findAll('td').map((cell) => cell.text()))
}

function normalize(text: string): string {
  return text.replace(/\s+/g, ' ').trim()
}

/** The rendered text of every content block, in page order. */
function contentBlocks(wrapper: View): string[] {
  return CONTENT_HEADINGS.map((heading) => normalize(blockByHeading(wrapper, heading).text()))
}

describe('AboutView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    localStorage.clear()
  })

  it('shows the page title, version and project summary', async () => {
    const wrapper = await mountView()

    expect(wrapper.find('h1').text()).toBe('关于校园笔记')
    expect(wrapper.text()).toContain('版本 v0.0.1')
    expect(blockByHeading(wrapper, '项目简介').text()).toContain(
      '基于 RAG 与双向链接笔记的校园个人知识管理系统',
    )
  })

  it('states the open-source license policy', async () => {
    const policy = blockByHeading(await mountView(), '开源使用原则').text()

    expect(policy).toContain('MIT / Apache-2.0 / BSD')
    expect(policy).toContain('不新增 copyleft 依赖')
    expect(policy).toContain('THIRD_PARTY_NOTICES.md')
  })

  it('lists the frontend runtime dependencies', async () => {
    const wrapper = await mountView()
    const rows = dependencyRows(wrapper, '前端依赖')

    expect(rows.length).toBeGreaterThan(0)
    expect(rows).toContainEqual(['Vue', '3.5.46', 'MIT', 'https://github.com/vuejs/core'])
    expect(rows).toContainEqual([
      'Apache ECharts',
      '6.1.0',
      'Apache-2.0',
      'https://github.com/apache/echarts',
    ])
    expect(rows.every((row) => row.length === 4 && row.every((cell) => cell.length > 0))).toBe(true)
  })

  it('lists the backend dependencies', async () => {
    const rows = dependencyRows(await mountView(), '后端依赖')

    expect(rows).toContainEqual([
      'Spring Boot',
      '3.5.16',
      'Apache-2.0',
      'https://github.com/spring-projects/spring-boot',
    ])
    expect(rows).toContainEqual([
      'MySQL Connector/J',
      '9.7.0',
      'GPL-2.0 with FOSS exception',
      'https://github.com/mysql/mysql-connector-j',
    ])
  })

  it('lists the development and test dependencies', async () => {
    const rows = dependencyRows(await mountView(), '开发与测试依赖')

    expect(rows).toContainEqual(['Vitest', '4.1.12', 'MIT', 'https://github.com/vitest-dev/vitest'])
    expect(rows).toContainEqual([
      'Vue Test Utils',
      '2.6.0',
      'MIT',
      'https://github.com/vuejs/test-utils',
    ])
  })

  it('links every dependency to its project page in a new tab', async () => {
    const wrapper = await mountView()
    const links = wrapper.findAll('table a')

    expect(links.length).toBeGreaterThan(0)
    for (const link of links) {
      expect(link.attributes('href')).toMatch(/^https:\/\//)
      expect(link.attributes('target')).toBe('_blank')
      expect(link.attributes('rel')).toBe('noopener noreferrer')
    }
  })

  it('renders a standalone page for anonymous visitors', async () => {
    const wrapper = await mountView()

    for (const selector of SHELL_SELECTORS) {
      expect(wrapper.find(selector).exists()).toBe(false)
    }
    expect(wrapper.find('nav[aria-label="主导航"]').exists()).toBe(false)
    // The side panel (table of contents / license) belongs to the shell.
    expect(wrapper.find('aside').exists()).toBe(false)

    expect(wrapper.find('h1').text()).toBe('关于校园笔记')
    expect(contentBlocks(wrapper).every((block) => block.length > 0)).toBe(true)
  })

  it('gives anonymous visitors a way back to login and register', async () => {
    const wrapper = await mountView()
    const nav = wrapper.find('nav[aria-label="匿名关于页导航"]')

    expect(nav.exists()).toBe(true)
    const links = nav.findAllComponents({ name: 'RouterLink' })
    expect(links.map((link: { text(): string }) => link.text())).toEqual(['返回登录', '注册'])
    expect(links.map((link: { props(name: string): unknown }) => link.props('to'))).toEqual([
      { name: 'login' },
      { name: 'register' },
    ])
  })

  it('does not add the anonymous return navigation for signed-in users', async () => {
    const wrapper = await mountView({ signedIn: true })

    expect(wrapper.find('nav[aria-label="匿名关于页导航"]').exists()).toBe(false)
  })

  it('keeps the shell and the side panel for signed-in users', async () => {
    const wrapper = await mountView({ signedIn: true })

    for (const selector of SHELL_SELECTORS) {
      expect(wrapper.find(selector).exists()).toBe(true)
    }
    expect(wrapper.find('nav[aria-label="主导航"]').exists()).toBe(true)
    expect(wrapper.find('aside').exists()).toBe(true)
  })

  it('shows the same content whether or not the visitor is signed in', async () => {
    const anonymous = await mountView()
    const signedIn = await mountView({ signedIn: true })

    expect(contentBlocks(anonymous)).toEqual(contentBlocks(signedIn))
    expect(dependencyRows(anonymous, '前端依赖')).toEqual(dependencyRows(signedIn, '前端依赖'))
  })

  it('offers a table of contents that scrolls to every block of the page', async () => {
    const wrapper = await mountView({ signedIn: true })
    const entries = wrapper.findAll('aside button')
    expect(entries.map((entry) => entry.text())).toEqual([
      '版本信息',
      '项目简介',
      '开源使用原则',
      '架构',
      '依赖与许可',
    ])

    // jsdom does not implement scrollIntoView, so record the calls instead.
    const scrollIntoView = vi.fn()
    const original = Element.prototype.scrollIntoView
    Element.prototype.scrollIntoView = scrollIntoView

    try {
      for (const entry of entries) {
        scrollIntoView.mockClear()
        await entry.trigger('click')

        expect(scrollIntoView).toHaveBeenCalledTimes(1)
        const target = scrollIntoView.mock.contexts[0] as HTMLElement
        expect(target.textContent).toContain(entry.text())
      }
    } finally {
      Element.prototype.scrollIntoView = original
    }
  })

  it('does not request the current user a second time', async () => {
    localStorage.setItem(TOKEN_KEY, 't')
    const get = vi.spyOn(api, 'get').mockResolvedValue({
      userId: '9',
      username: 'alice',
      role: 'STUDENT',
    })

    // The router guard resolves the session before the view mounts.
    const pinia = createPinia()
    const auth = useAuthStore(pinia)
    await auth.initialize()

    const wrapper = mount(AboutView, {
      global: { plugins: [pinia, ElementPlus], stubs: { RouterLink: RouterLinkStub } },
    })
    await flushPromises()

    expect(get).toHaveBeenCalledTimes(1)
    expect(auth.isAuthenticated).toBe(true)
    expect(wrapper.find('.app-layout').exists()).toBe(true)

    get.mockRestore()
  })
})
