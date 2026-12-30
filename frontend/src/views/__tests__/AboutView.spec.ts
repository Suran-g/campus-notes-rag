import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import ElementPlus from 'element-plus'
import AboutView from '@/views/AboutView.vue'

function mountView() {
  return mount(AboutView, {
    global: {
      plugins: [ElementPlus],
      stubs: {
        AppLayout: { template: '<div><slot /></div>' },
      },
    },
  })
}

type View = ReturnType<typeof mountView>

function cardByHeading(wrapper: View, heading: string) {
  const card = wrapper
    .findAll('.el-card')
    .find((item) => item.find('h2').exists() && item.find('h2').text() === heading)
  if (!card) throw new Error(`card ${heading} not found`)
  return card
}

function dependencyRows(wrapper: View, heading: string): string[][] {
  return cardByHeading(wrapper, heading)
    .findAll('tbody tr')
    .map((row) => row.findAll('td').map((cell) => cell.text()))
}

describe('AboutView', () => {
  it('shows the page title, version and project summary', () => {
    const wrapper = mountView()

    expect(wrapper.find('h1').text()).toBe('关于校园笔记')
    expect(wrapper.text()).toContain('版本 v0.0.1')
    expect(cardByHeading(wrapper, '项目简介').text()).toContain(
      '基于 RAG 与双向链接笔记的校园个人知识管理系统',
    )
  })

  it('states the open-source license policy', () => {
    const policy = cardByHeading(mountView(), '开源使用原则').text()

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
})
