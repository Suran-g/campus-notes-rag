import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus, { ElMessageBox, ElSelect } from 'element-plus'
import ChatView from '@/views/ChatView.vue'
import type { AiChatSource } from '@/api/ai'

const { askAi, push } = vi.hoisted(() => ({
  askAi: vi.fn(),
  push: vi.fn(),
}))

vi.mock('@/api/ai', () => ({ askAi }))
vi.mock('@/utils/markdownConfig', () => ({}))
vi.mock('vue-router', () => ({ useRouter: () => ({ push }) }))

vi.mock('md-editor-v3', async () => {
  const { defineComponent, h } = await import('vue')
  return {
    MdPreview: defineComponent({
      name: 'MdPreview',
      props: {
        modelValue: { type: String, default: '' },
      },
      setup(props) {
        return () => h('div', { class: 'md-preview-stub' }, props.modelValue)
      },
    }),
  }
})

const QUESTION = '导数的定义是什么？'
const ANSWER = '导数是函数变化率的极限。'
const sources: AiChatSource[] = [{ noteId: 'n1', title: '导数', heading: '定义', score: 0.87 }]

function mountView() {
  return mount(ChatView, {
    global: {
      plugins: [ElementPlus],
      stubs: {
        AppLayout: { template: '<div><slot /></div>' },
        // Source chips are el-tag components whose click is a component event, so
        // keep the real transition to render them exactly as the browser does.
        transition: false,
      },
    },
  })
}

function findButton(wrapper: ReturnType<typeof mountView>, label: string) {
  const button = wrapper.findAll('button').find((item) => item.text().includes(label))
  if (!button) throw new Error(`button ${label} not found`)
  return button
}

function hasButton(wrapper: ReturnType<typeof mountView>, label: string): boolean {
  return wrapper.findAll('button').some((item) => item.text().includes(label))
}

async function ask(wrapper: ReturnType<typeof mountView>, question: string) {
  await wrapper.find('textarea').setValue(question)
  await findButton(wrapper, '发送').trigger('click')
  await flushPromises()
}

describe('ChatView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    askAi.mockResolvedValue({ answer: ANSWER, sources })
  })

  it('shows the empty state and keeps sending disabled until a question is typed', async () => {
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.text()).toContain('基于你的笔记提问')
    expect(findButton(wrapper, '发送').attributes('disabled')).toBeDefined()

    await wrapper.find('textarea').setValue('   ')
    expect(findButton(wrapper, '发送').attributes('disabled')).toBeDefined()

    await wrapper.find('textarea').setValue(QUESTION)
    expect(findButton(wrapper, '发送').attributes('disabled')).toBeUndefined()
    expect(askAi).not.toHaveBeenCalled()
  })

  it('sends the question with the selected retrieval size and renders the answer with its sources', async () => {
    const wrapper = mountView()
    await flushPromises()

    await wrapper.findComponent(ElSelect).vm.$emit('update:modelValue', 10)
    await ask(wrapper, `  ${QUESTION}  `)

    expect(askAi).toHaveBeenCalledWith(QUESTION, 10)
    expect(wrapper.text()).toContain(QUESTION)
    expect(wrapper.text()).toContain(ANSWER)
    expect(wrapper.text()).toContain('[1] 导数 · 定义')
    expect((wrapper.find('textarea').element as HTMLTextAreaElement).value).toBe('')
    expect(wrapper.text()).not.toContain('基于你的笔记提问')
  })

  it('reports a failed answer and replaces it when the user retries', async () => {
    askAi.mockRejectedValueOnce(new Error('AI 服务繁忙'))
    const wrapper = mountView()
    await flushPromises()

    await ask(wrapper, QUESTION)

    expect(wrapper.text()).toContain('AI 服务繁忙')
    expect(hasButton(wrapper, '重试')).toBe(true)

    askAi.mockResolvedValue({ answer: '重试后的回答', sources: [] })
    await findButton(wrapper, '重试').trigger('click')
    await flushPromises()

    expect(askAi).toHaveBeenCalledTimes(2)
    expect(askAi).toHaveBeenLastCalledWith(QUESTION, 5)
    expect(wrapper.text()).toContain('重试后的回答')
    expect(wrapper.text()).not.toContain('AI 服务繁忙')
    expect(hasButton(wrapper, '重试')).toBe(false)
  })

  it('opens the cited note from a source chip', async () => {
    const wrapper = mountView()
    await flushPromises()

    await ask(wrapper, QUESTION)

    const chip = wrapper.findAll('[role="button"]').find((item) => item.text().includes('[1] 导数'))
    if (!chip) throw new Error('source chip not found')

    await chip.trigger('click')
    expect(push).toHaveBeenCalledWith({ name: 'home', query: { note: 'n1' } })

    await chip.trigger('keydown.enter')
    expect(push).toHaveBeenCalledTimes(2)
  })

  it('sends on Enter but not while composing or with Shift held', async () => {
    const wrapper = mountView()
    await flushPromises()
    const textarea = wrapper.find('textarea')
    await textarea.setValue(QUESTION)

    await textarea.trigger('keydown.enter', { isComposing: true })
    await flushPromises()
    expect(askAi).not.toHaveBeenCalled()

    await textarea.trigger('keydown.enter', { shiftKey: true })
    await flushPromises()
    expect(askAi).not.toHaveBeenCalled()

    await textarea.trigger('keydown.enter')
    await flushPromises()
    expect(askAi).toHaveBeenCalledTimes(1)
    expect(askAi).toHaveBeenCalledWith(QUESTION, 5)
  })

  it('clears the conversation only after the user confirms', async () => {
    const confirm = vi.spyOn(ElMessageBox, 'confirm')
    const wrapper = mountView()
    await flushPromises()

    await ask(wrapper, QUESTION)
    expect(wrapper.text()).toContain(ANSWER)

    confirm.mockRejectedValueOnce(new Error('cancel'))
    await findButton(wrapper, '清空对话').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalledWith(
      '清空后无法恢复，确定清空当前对话？',
      '清空对话',
      expect.objectContaining({ type: 'warning' }),
    )
    expect(wrapper.text()).toContain(ANSWER)

    confirm.mockResolvedValue('confirm' as never)
    await findButton(wrapper, '清空对话').trigger('click')
    await flushPromises()

    expect(wrapper.text()).not.toContain(ANSWER)
    expect(wrapper.text()).not.toContain(QUESTION)
    expect(wrapper.text()).toContain('基于你的笔记提问')
  })
})
