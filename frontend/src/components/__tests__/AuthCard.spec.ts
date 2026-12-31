import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import { h, type VNode } from 'vue'
import AuthCard from '@/components/AuthCard.vue'

// 未登录页面不能带外壳：顶栏、图标栏、状态栏与命令面板入口都不该出现在卡片里。
const SHELL_SELECTORS = ['.app-layout', '.app-header', '.app-rail', '.app-status', '.app-cmdk']

function mountCard(
  props: { title: string; subtitle?: string },
  slots: Record<string, () => VNode | VNode[]> = {},
) {
  return mount(AuthCard, { props, slots })
}

describe('AuthCard', () => {
  it('renders the brand mark, the title, the subtitle and the form slot', () => {
    const wrapper = mountCard(
      { title: '登录', subtitle: '回到你的笔记与知识图谱' },
      { default: () => h('form', { class: 'auth-form' }, [h('input', { name: 'username' })]) },
    )

    expect(wrapper.find('.auth-mark').exists()).toBe(true)
    expect(wrapper.find('.auth-title').text()).toBe('登录')
    expect(wrapper.find('.auth-subtitle').text()).toBe('回到你的笔记与知识图谱')
    expect(wrapper.find('form.auth-form input[name="username"]').exists()).toBe(true)
  })

  it('renders the footer slot links inside the card footer', () => {
    const wrapper = mountCard(
      { title: '登录' },
      {
        default: () => h('form'),
        footer: () => [
          h('span', '还没有账号？'),
          h('a', { href: '/register' }, '去注册'),
          h('span', { class: 'auth-sep' }, '·'),
          h('a', { href: '/about' }, '关于'),
        ],
      },
    )

    const footer = wrapper.find('.auth-footer')
    expect(footer.text()).toContain('还没有账号？')
    expect(footer.findAll('a').map((link) => link.text())).toEqual(['去注册', '关于'])
  })

  it('omits the subtitle and the footer when the page does not provide them', () => {
    const wrapper = mountCard({ title: '注册' }, { default: () => h('form') })

    expect(wrapper.find('.auth-title').text()).toBe('注册')
    expect(wrapper.find('.auth-subtitle').exists()).toBe(false)
    expect(wrapper.find('.auth-footer').exists()).toBe(false)
  })

  it('renders the card without any app shell', () => {
    const wrapper = mountCard(
      { title: '登录', subtitle: '回到你的笔记与知识图谱' },
      {
        default: () => h('form'),
        footer: () => h('a', { href: '/register' }, '去注册'),
      },
    )

    expect(wrapper.find('.auth-page').exists()).toBe(true)
    expect(wrapper.find('.auth-page > .auth-card').exists()).toBe(true)
    for (const selector of SHELL_SELECTORS) {
      expect(wrapper.find(selector).exists()).toBe(false)
    }
    expect(wrapper.find('nav').exists()).toBe(false)
  })
})
