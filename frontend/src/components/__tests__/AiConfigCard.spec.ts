import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus, { ElMessageBox } from 'element-plus'
import AiConfigCard from '@/components/AiConfigCard.vue'
import type { AiSettings } from '@/api/ai'

const { getAiSettings, updateAiSettings, clearAiSettings, testAiSettings } = vi.hoisted(() => ({
  getAiSettings: vi.fn(),
  updateAiSettings: vi.fn(),
  clearAiSettings: vi.fn(),
  testAiSettings: vi.fn(),
}))

vi.mock('@/api/ai', () => ({
  getAiSettings,
  updateAiSettings,
  clearAiSettings,
  testAiSettings,
  askAi: vi.fn(),
}))

const runtimeSettings: AiSettings = {
  provider: 'deepseek',
  baseUrl: 'https://api.deepseek.com',
  model: 'deepseek-chat',
  configured: true,
  apiKeyMasked: '••••••••',
  apiKeySource: 'runtime',
  runtimeOverride: true,
  canEdit: true,
  updatedAt: '2026-12-22T10:00:00',
}

const environmentSettings: AiSettings = {
  ...runtimeSettings,
  configured: false,
  apiKeyMasked: '',
  apiKeySource: 'none',
  runtimeOverride: false,
  canEdit: false,
}

const maskedBaseUrlSettings: AiSettings = {
  ...environmentSettings,
  baseUrl: '',
  configured: true,
  apiKeyMasked: '••••••••',
  apiKeySource: 'environment',
}

function mountCard() {
  return mount(AiConfigCard, { global: { plugins: [ElementPlus] } })
}

function findButton(wrapper: ReturnType<typeof mountCard>, label: string) {
  const button = wrapper.findAll('button').find((item) => item.text().includes(label))
  if (!button) throw new Error(`button ${label} not found`)
  return button
}

describe('AiConfigCard', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    getAiSettings.mockResolvedValue(runtimeSettings)
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
  })

  it('shows a read-only summary for non-admin users', async () => {
    getAiSettings.mockResolvedValue(environmentSettings)
    const wrapper = mountCard()
    await flushPromises()

    expect(wrapper.find('[data-testid="ai-api-key"]').exists()).toBe(false)
    expect(wrapper.text()).toContain('https://api.deepseek.com')
    expect(wrapper.text()).toContain('AI 配置由管理员统一管理')
    expect(wrapper.text()).toContain('AI 服务尚未配置')
  })

  it('hides the service address for non-admins when the backend masks it', async () => {
    getAiSettings.mockResolvedValue(maskedBaseUrlSettings)
    const wrapper = mountCard()
    await flushPromises()

    expect(wrapper.text()).toContain('已配置（地址仅管理员可见）')
    expect(wrapper.text()).not.toContain('api.deepseek.com')
  })

  it('saves the edited config and never keeps the key in the form or rendered html', async () => {
    updateAiSettings.mockResolvedValue({
      ...runtimeSettings,
      baseUrl: 'https://draft.example.com/v1',
      model: 'draft-model',
      apiKeySource: 'runtime',
    })
    const wrapper = mountCard()
    await flushPromises()

    await wrapper.find('[data-testid="ai-base-url"]').setValue('https://draft.example.com/v1')
    await wrapper.find('[data-testid="ai-model"]').setValue('draft-model')
    await wrapper.find('[data-testid="ai-api-key"]').setValue('sk-new-secret-value')
    await findButton(wrapper, '保存配置').trigger('click')
    await flushPromises()

    expect(updateAiSettings).toHaveBeenCalledWith({
      provider: 'deepseek',
      baseUrl: 'https://draft.example.com/v1',
      model: 'draft-model',
      apiKey: 'sk-new-secret-value',
    })
    const keyInput = wrapper.find('[data-testid="ai-api-key"]').element as HTMLInputElement
    expect(keyInput.value).toBe('')
    expect(wrapper.html()).not.toContain('sk-new-secret-value')
  })

  it('tests the draft settings using the saved key when no new key is typed', async () => {
    testAiSettings.mockResolvedValue({ ok: true })
    const wrapper = mountCard()
    await flushPromises()

    await wrapper.find('[data-testid="ai-model"]').setValue('deepseek-reasoner')
    await findButton(wrapper, '测试连接').trigger('click')
    await flushPromises()

    expect(testAiSettings).toHaveBeenCalledWith({
      provider: 'deepseek',
      baseUrl: 'https://api.deepseek.com',
      model: 'deepseek-reasoner',
    })
    expect(wrapper.find('.test-result.is-success').text()).toContain('连接成功')
  })

  it('shows the backend error when the connection test fails', async () => {
    testAiSettings.mockRejectedValue(new Error('连接测试失败：AI 服务认证失败，请检查 API Key'))
    const wrapper = mountCard()
    await flushPromises()

    await findButton(wrapper, '测试连接').trigger('click')
    await flushPromises()

    expect(wrapper.find('.test-result.is-error').text()).toContain('AI 服务认证失败')
  })

  it('clears the runtime override after confirmation', async () => {
    clearAiSettings.mockResolvedValue(environmentSettings)
    const wrapper = mountCard()
    await flushPromises()

    await findButton(wrapper, '恢复环境变量配置').trigger('click')
    await flushPromises()

    expect(ElMessageBox.confirm).toHaveBeenCalled()
    expect(clearAiSettings).toHaveBeenCalledTimes(1)
    expect(wrapper.text()).toContain('使用环境变量')
  })

  it('does not call the backend when testing without any configured key', async () => {
    getAiSettings.mockResolvedValue({ ...runtimeSettings, configured: false })
    const adminWrapper = mountCard()
    await flushPromises()
    await findButton(adminWrapper, '测试连接').trigger('click')
    await flushPromises()

    expect(testAiSettings).not.toHaveBeenCalled()
    expect(adminWrapper.find('.test-result.is-error').text()).toContain('请先填写 API Key')
  })
})
