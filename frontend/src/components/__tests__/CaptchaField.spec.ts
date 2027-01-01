import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'
import CaptchaField from '@/components/CaptchaField.vue'

const { getCaptcha } = vi.hoisted(() => ({ getCaptcha: vi.fn() }))

vi.mock('@/api/captcha', () => ({ getCaptcha }))

const FIRST = { captchaId: 'captcha-1', image: 'data:image/png;base64,QUJD' }
const SECOND = { captchaId: 'captcha-2', image: 'data:image/png;base64,REVG' }

function mountField() {
  return mount(CaptchaField, {
    props: { modelValue: '9K7A', captchaId: 'captcha-0' },
    global: { plugins: [ElementPlus] },
  })
}

function lastEmitted(wrapper: ReturnType<typeof mountField>, event: string): unknown {
  const events = wrapper.emitted(event)
  return events?.[events.length - 1]?.[0]
}

describe('CaptchaField', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    getCaptcha.mockResolvedValue(FIRST)
  })

  it('exposes a native, tabbable refresh button with an accessible name and descriptive alt', async () => {
    const wrapper = mountField()
    await flushPromises()

    const button = wrapper.find('button.captcha-refresh')
    expect(button.exists()).toBe(true)
    expect(button.element.tagName).toBe('BUTTON')
    expect(button.attributes('type')).toBe('button')
    expect(button.attributes('aria-label')).toBe('刷新验证码')
    // 原生 button 默认可 Tab 聚焦；不能像旧图片那样 tabindex=-1 或需要手写 keydown 才可达。
    expect(button.attributes('tabindex')).toBeUndefined()
    expect(button.attributes('disabled')).toBeUndefined()

    const image = button.find('img.captcha-image')
    expect(image.exists()).toBe(true)
    expect(image.attributes('alt')).toContain('验证码图片')
    expect(image.attributes('alt')).toContain('刷新')

    const status = wrapper.find('[role="status"]')
    expect(status.exists()).toBe(true)
    expect(status.attributes('aria-live')).toBe('polite')
    // 首次挂载只是加载，不算刷新，不打断读屏。
    expect(status.text()).toBe('')
  })

  it('loads a new image on click, clears the input and announces the refresh', async () => {
    getCaptcha.mockResolvedValueOnce(FIRST).mockResolvedValueOnce(SECOND)
    const wrapper = mountField()
    await flushPromises()

    expect(getCaptcha).toHaveBeenCalledTimes(1)
    expect(wrapper.find('img.captcha-image').attributes('src')).toBe(FIRST.image)

    await wrapper.find('button.captcha-refresh').trigger('click')
    await flushPromises()

    expect(getCaptcha).toHaveBeenCalledTimes(2)
    expect(wrapper.find('img.captcha-image').attributes('src')).toBe(SECOND.image)
    expect(lastEmitted(wrapper, 'update:captchaId')).toBe('captcha-2')
    expect(lastEmitted(wrapper, 'update:modelValue')).toBe('')
    expect(wrapper.find('[role="status"]').text()).toBe('验证码已刷新')
  })

  it('refreshes from the keyboard with Enter and Space', async () => {
    getCaptcha.mockResolvedValue(FIRST)
    const wrapper = mountField()
    await flushPromises()

    const button = wrapper.find('button.captcha-refresh')

    await button.trigger('keydown', { key: 'Enter' })
    await flushPromises()
    expect(getCaptcha).toHaveBeenCalledTimes(2)
    expect(lastEmitted(wrapper, 'update:captchaId')).toBe('captcha-1')
    expect(lastEmitted(wrapper, 'update:modelValue')).toBe('')
    expect(wrapper.find('[role="status"]').text()).toBe('验证码已刷新')

    await button.trigger('keydown', { key: ' ' })
    await flushPromises()
    expect(getCaptcha).toHaveBeenCalledTimes(3)

    // 长按产生的重复 keydown 不应反复换图。
    await button.trigger('keydown', { key: 'Enter', repeat: true })
    await flushPromises()
    expect(getCaptcha).toHaveBeenCalledTimes(3)
  })

  it('keeps the current image and announces a retry when refreshing fails', async () => {
    getCaptcha.mockResolvedValueOnce(FIRST).mockRejectedValueOnce(new Error('network'))
    const wrapper = mountField()
    await flushPromises()

    await wrapper.find('button.captcha-refresh').trigger('click')
    await flushPromises()

    expect(getCaptcha).toHaveBeenCalledTimes(2)
    expect(wrapper.find('img.captcha-image').attributes('src')).toBe(FIRST.image)
    expect(wrapper.find('button.captcha-refresh').attributes('disabled')).toBeUndefined()
    expect(wrapper.find('[role="status"]').text()).toBe('验证码刷新失败，请重试')
  })

  it('announces an initial load failure and lets the button retry successfully', async () => {
    getCaptcha.mockRejectedValueOnce(new Error('network')).mockResolvedValueOnce(FIRST)
    const wrapper = mountField()
    await flushPromises()

    expect(wrapper.find('img.captcha-image').exists()).toBe(false)
    expect(wrapper.find('.captcha-placeholder').text()).toBe('加载失败，点击重试')
    expect(wrapper.find('[role="status"]').text()).toBe('验证码加载失败，请重试')

    await wrapper.find('button.captcha-refresh').trigger('click')
    await flushPromises()

    expect(getCaptcha).toHaveBeenCalledTimes(2)
    expect(wrapper.find('img.captcha-image').attributes('src')).toBe(FIRST.image)
    expect(wrapper.find('[role="status"]').text()).toBe('验证码已刷新')
  })
})
