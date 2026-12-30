import { DOMWrapper, mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import AboutView from '@/views/AboutView.vue'

function mountView() {
  return mount(AboutView, {
    global: {
      stubs: {
        AppLayout: { template: '<div><slot /></div>' },
      },
    },
  })
}

type View = ReturnType<typeof mountView>

/*
 * Every block of the page is a heading plus its own content, so the specs look a
 * block up by the heading text a reader sees and read the rendered content back
 * from it. Nothing here asserts a class name or a style.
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

describe('AboutView', () => {
  it('shows the page title, version and project summary', () => {
    const wrapper = mountView()

    expect(wrapper.find('h1').text()).toBe('关于校园笔记')
    expect(wrapper.text()).toContain('版本 v0.0.1')
    expect(blockByHeading(wrapper, '项目简介').text()).toContain(
      '基于 RAG 与双向链接笔记的校园个人知识管理系统',
    )
  })

  it('states the open-source license policy', () => {
    const policy = blockByHeading(mountView(), '开源使用原则').text()

    expect(policy).toContain('MIT / Apache-2.0 / BSD')
    expect(policy).toContain('不新增 copyleft 依赖')
    expect(policy).toContain('THIRD_PARTY_NOTICES.md')
  })

  it('lists the frontend runtime dependencies', () => {
    const wrapper = mountView()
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

  it('lists the backend dependencies', () => {
    const rows = dependencyRows(mountView(), '后端依赖')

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

  it('lists the development and test dependencies', () => {
    const rows = dependencyRows(mountView(), '开发与测试依赖')

    expect(rows).toContainEqual(['Vitest', '4.1.12', 'MIT', 'https://github.com/vitest-dev/vitest'])
    expect(rows).toContainEqual([
      'Vue Test Utils',
      '2.6.0',
      'MIT',
      'https://github.com/vuejs/test-utils',
    ])
  })

  it('links every dependency to its project page in a new tab', () => {
    const wrapper = mountView()
    const links = wrapper.findAll('table a')

    expect(links.length).toBeGreaterThan(0)
    for (const link of links) {
      expect(link.attributes('href')).toMatch(/^https:\/\//)
      expect(link.attributes('target')).toBe('_blank')
      expect(link.attributes('rel')).toBe('noopener noreferrer')
    }
  })

  it('offers a table of contents that scrolls to every block of the page', async () => {
    const wrapper = mountView()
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
})
