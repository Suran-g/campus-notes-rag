import { mount, flushPromises } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'
import LoginView from '@/views/LoginView.vue'

const { login, getCaptcha } = vi.hoisted(() => ({
  login: vi.fn(),
  getCaptcha: vi.fn(),
}))

vi.mock('@/stores/auth', () => ({
  useAuthStore: () => ({ login }),
}))
vi.mock('@/api/captcha', () => ({
  getCaptcha,
}))
vi.mock('vue-router', () => ({
  useRouter: () => ({ push: vi.fn() }),
  useRoute: () => ({ query: {} }),
}))

describe('LoginView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    getCaptcha.mockResolvedValue({
      captchaId: 'captcha-1',
      image: 'data:image/png;base64,QUJD',
    })
  })

  it('fetches a captcha image on mount', async () => {
    const wrapper = mount(LoginView, {
      global: { plugins: [ElementPlus], stubs: { RouterLink: true } },
    })
    await flushPromises()

    expect(getCaptcha).toHaveBeenCalledTimes(1)
    expect(wrapper.find('img.captcha-image').exists()).toBe(true)
  })

  it('submits username, password and captcha', async () => {
    login.mockResolvedValue(undefined)
    const wrapper = mount(LoginView, {
      global: { plugins: [ElementPlus], stubs: { RouterLink: true } },
    })
    await flushPromises()

    const inputs = wrapper.findAll('input')
    await inputs[0]!.setValue('alice')
    await inputs[1]!.setValue('12345678')
    await inputs[2]!.setValue('9K7A')
    await wrapper.find('form').trigger('submit')
    await flushPromises()

    expect(login).toHaveBeenCalledWith('alice', '12345678', 'captcha-1', '9K7A')
  })

  it('refreshes the captcha after a failed login', async () => {
    // 验证码是一次性的：登录失败后当前 captchaId 已作废，组件必须换新图
    login.mockRejectedValue(new Error('账号或密码错误'))
    const wrapper = mount(LoginView, {
      global: { plugins: [ElementPlus], stubs: { RouterLink: true } },
    })
    await flushPromises()

    const inputs = wrapper.findAll('input')
    await inputs[0]!.setValue('alice')
    await inputs[1]!.setValue('12345678')
    await inputs[2]!.setValue('9K7A')
    await wrapper.find('form').trigger('submit')
    await flushPromises()

    // 挂载时获取一次 + 登录失败后刷新一次
    expect(getCaptcha).toHaveBeenCalledTimes(2)
  })

  it('exposes a keyboard-operable captcha refresh button with an accessible name', async () => {
    getCaptcha
      .mockResolvedValueOnce({ captchaId: 'captcha-1', image: 'data:image/png;base64,QUJD' })
      .mockResolvedValueOnce({ captchaId: 'captcha-2', image: 'data:image/png;base64,REVG' })
    const wrapper = mount(LoginView, {
      global: { plugins: [ElementPlus], stubs: { RouterLink: true } },
    })
    await flushPromises()

    const button = wrapper.find('button.captcha-refresh')
    expect(button.exists()).toBe(true)
    expect(button.attributes('type')).toBe('button')
    expect(button.attributes('aria-label')).toBe('刷新验证码')
    expect(button.find('img.captcha-image').attributes('alt')).toContain('刷新')

    await button.trigger('keydown', { key: 'Enter' })
    await flushPromises()

    expect(getCaptcha).toHaveBeenCalledTimes(2)
    expect(wrapper.find('[role="status"]').text()).toBe('验证码已刷新')
  })
})
