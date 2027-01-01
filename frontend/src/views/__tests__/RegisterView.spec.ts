import { mount, flushPromises } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'
import RegisterView from '@/views/RegisterView.vue'

const { register, push, getCaptcha } = vi.hoisted(() => ({
  register: vi.fn(),
  push: vi.fn(),
  getCaptcha: vi.fn(),
}))

vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ register }) }))
vi.mock('@/api/captcha', () => ({ getCaptcha }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push }) }))

describe('RegisterView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    getCaptcha.mockResolvedValue({
      captchaId: 'captcha-1',
      image: 'data:image/png;base64,QUJD',
    })
  })

  it('does not register when passwords differ', async () => {
    const wrapper = mount(RegisterView, {
      global: { plugins: [ElementPlus], stubs: { RouterLink: true } },
    })
    await flushPromises()
    const inputs = wrapper.findAll('input')
    await inputs[0]!.setValue('alice')
    await inputs[1]!.setValue('12345678')
    await inputs[2]!.setValue('87654321')
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    expect(register).not.toHaveBeenCalled()
  })

  it('registers and navigates to login', async () => {
    register.mockResolvedValue(undefined)
    const wrapper = mount(RegisterView, {
      global: { plugins: [ElementPlus], stubs: { RouterLink: true } },
    })
    await flushPromises()
    const inputs = wrapper.findAll('input')
    await inputs[0]!.setValue('alice')
    await inputs[1]!.setValue('12345678')
    await inputs[2]!.setValue('12345678')
    await inputs[3]!.setValue('9K7A')
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    expect(register).toHaveBeenCalledWith('alice', '12345678', 'captcha-1', '9K7A')
    expect(push).toHaveBeenCalledWith({ name: 'login' })
  })

  it('refreshes the captcha after a failed registration', async () => {
    // 验证码是一次性的：注册失败（如用户名已存在）后当前 captchaId 已作废，组件必须换新图
    register.mockRejectedValue(new Error('用户名已存在'))
    const wrapper = mount(RegisterView, {
      global: { plugins: [ElementPlus], stubs: { RouterLink: true } },
    })
    await flushPromises()
    const inputs = wrapper.findAll('input')
    await inputs[0]!.setValue('alice')
    await inputs[1]!.setValue('12345678')
    await inputs[2]!.setValue('12345678')
    await inputs[3]!.setValue('9K7A')
    await wrapper.find('form').trigger('submit')
    await flushPromises()

    // 挂载时获取一次 + 注册失败后刷新一次
    expect(getCaptcha).toHaveBeenCalledTimes(2)
  })

  it('does not register reserved usernames', async () => {
    const wrapper = mount(RegisterView, {
      global: { plugins: [ElementPlus], stubs: { RouterLink: true } },
    })
    await flushPromises()
    const inputs = wrapper.findAll('input')
    await inputs[0]!.setValue('admin')
    await inputs[1]!.setValue('12345678')
    await inputs[2]!.setValue('12345678')
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    expect(register).not.toHaveBeenCalled()
  })

  it('does not register invalid username characters', async () => {
    const wrapper = mount(RegisterView, {
      global: { plugins: [ElementPlus], stubs: { RouterLink: true } },
    })
    await flushPromises()
    const inputs = wrapper.findAll('input')
    await inputs[0]!.setValue('bad space')
    await inputs[1]!.setValue('12345678')
    await inputs[2]!.setValue('12345678')
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    expect(register).not.toHaveBeenCalled()
  })

  it('exposes a keyboard-operable captcha refresh button with an accessible name', async () => {
    getCaptcha
      .mockResolvedValueOnce({ captchaId: 'captcha-1', image: 'data:image/png;base64,QUJD' })
      .mockResolvedValueOnce({ captchaId: 'captcha-2', image: 'data:image/png;base64,REVG' })
    const wrapper = mount(RegisterView, {
      global: { plugins: [ElementPlus], stubs: { RouterLink: true } },
    })
    await flushPromises()

    const button = wrapper.find('button.captcha-refresh')
    expect(button.exists()).toBe(true)
    expect(button.attributes('type')).toBe('button')
    expect(button.attributes('aria-label')).toBe('刷新验证码')
    expect(button.find('img.captcha-image').attributes('alt')).toContain('刷新')

    await button.trigger('keydown', { key: ' ' })
    await flushPromises()

    expect(getCaptcha).toHaveBeenCalledTimes(2)
    expect(wrapper.find('[role="status"]').text()).toBe('验证码已刷新')
  })
})
