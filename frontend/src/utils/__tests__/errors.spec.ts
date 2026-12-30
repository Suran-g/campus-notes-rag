import { describe, expect, it } from 'vitest'
import { toErrorMessage } from '@/utils/errors'

describe('toErrorMessage', () => {
  it('keeps the message of Error instances', () => {
    expect(toErrorMessage(new Error('保存失败'), '操作失败，请稍后重试')).toBe('保存失败')
    expect(toErrorMessage(new TypeError('bad type'), '操作失败，请稍后重试')).toBe('bad type')
  })

  it('falls back for values that are not Errors', () => {
    const fallback = '操作失败，请稍后重试'
    expect(toErrorMessage('boom', fallback)).toBe(fallback)
    expect(toErrorMessage(null, fallback)).toBe(fallback)
    expect(toErrorMessage(undefined, fallback)).toBe(fallback)
    expect(toErrorMessage({ message: 'boom' }, fallback)).toBe(fallback)
  })
})
