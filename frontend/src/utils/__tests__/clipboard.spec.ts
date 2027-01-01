import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { copyTextToClipboard } from '@/utils/clipboard'

function setClipboard(value: unknown) {
  Object.defineProperty(navigator, 'clipboard', { value, configurable: true })
}

function setExecCommand(value: unknown) {
  Object.defineProperty(document, 'execCommand', { value, configurable: true })
}

describe('copyTextToClipboard', () => {
  beforeEach(() => {
    // jsdom exposes neither the async clipboard nor execCommand by default.
    setClipboard(undefined)
    setExecCommand(undefined)
  })

  afterEach(() => {
    Reflect.deleteProperty(navigator, 'clipboard')
    Reflect.deleteProperty(document, 'execCommand')
    document.body.innerHTML = ''
  })

  it('uses the async clipboard API when it is available', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    setClipboard({ writeText })
    const execCommand = vi.fn(() => true)
    setExecCommand(execCommand)

    await expect(copyTextToClipboard('https://example.com/?note=1')).resolves.toBe(true)

    expect(writeText).toHaveBeenCalledWith('https://example.com/?note=1')
    expect(execCommand).not.toHaveBeenCalled()
  })

  it('falls back to execCommand when the clipboard API is missing', async () => {
    const execCommand = vi.fn(() => true)
    setExecCommand(execCommand)

    await expect(copyTextToClipboard('https://example.com/?note=1')).resolves.toBe(true)

    expect(execCommand).toHaveBeenCalledWith('copy')
    expect(document.querySelector('textarea')).toBeNull()
  })

  it('falls back to execCommand when writeText is rejected', async () => {
    const writeText = vi.fn().mockRejectedValue(new Error('NotAllowedError'))
    setClipboard({ writeText })
    const execCommand = vi.fn(() => true)
    setExecCommand(execCommand)

    await expect(copyTextToClipboard('链接')).resolves.toBe(true)

    expect(writeText).toHaveBeenCalledWith('链接')
    expect(execCommand).toHaveBeenCalledWith('copy')
  })

  it('reports failure when neither clipboard path works', async () => {
    const writeText = vi.fn().mockRejectedValue(new Error('denied'))
    setClipboard({ writeText })
    setExecCommand(vi.fn(() => false))

    await expect(copyTextToClipboard('链接')).resolves.toBe(false)
  })

  it('reports failure when the environment has no clipboard support at all', async () => {
    await expect(copyTextToClipboard('链接')).resolves.toBe(false)
  })

  it('leaves no hidden textarea or selection behind after the fallback', async () => {
    setExecCommand(vi.fn(() => true))
    const selection = document.getSelection()
    expect(selection).not.toBeNull()

    await copyTextToClipboard('链接')

    expect(document.querySelector('textarea')).toBeNull()
    expect(selection?.rangeCount ?? 0).toBe(0)
  })
})
