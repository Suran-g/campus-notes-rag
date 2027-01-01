import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  onReducedMotionChange,
  preferredScrollBehavior,
  prefersReducedMotion,
} from '@/utils/motion'

type ChangeListener = (event: MediaQueryListEvent) => void

function stubMatchMedia(matches: boolean) {
  const listeners = new Set<ChangeListener>()
  const query = {
    matches,
    media: '(prefers-reduced-motion: reduce)',
    addEventListener: vi.fn((type: string, listener: ChangeListener) => {
      if (type === 'change') listeners.add(listener)
    }),
    removeEventListener: vi.fn((type: string, listener: ChangeListener) => {
      if (type === 'change') listeners.delete(listener)
    }),
  }
  vi.stubGlobal('matchMedia', vi.fn(() => query))
  return { query, listeners }
}

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('prefersReducedMotion', () => {
  it('treats a missing matchMedia as "motion allowed"', () => {
    vi.stubGlobal('matchMedia', undefined)

    expect(prefersReducedMotion()).toBe(false)
    expect(preferredScrollBehavior()).toBe('smooth')
  })

  it('reports the reduce preference and turns off smooth scrolling', () => {
    stubMatchMedia(true)

    expect(prefersReducedMotion()).toBe(true)
    expect(preferredScrollBehavior()).toBe('auto')
  })

  it('keeps smooth scrolling when the user allows motion', () => {
    stubMatchMedia(false)

    expect(prefersReducedMotion()).toBe(false)
    expect(preferredScrollBehavior()).toBe('smooth')
  })
})

describe('onReducedMotionChange', () => {
  it('reports preference changes and removes the listener on cleanup', () => {
    const { query, listeners } = stubMatchMedia(false)
    const handler = vi.fn()

    const stop = onReducedMotionChange(handler)

    expect(query.addEventListener).toHaveBeenCalledWith('change', expect.any(Function))
    const [listener] = [...listeners] as [ChangeListener]
    listener({ matches: true } as MediaQueryListEvent)
    expect(handler).toHaveBeenCalledWith(true)

    stop()
    expect(query.removeEventListener).toHaveBeenCalledWith('change', listener)
    expect(listeners.size).toBe(0)
  })

  it('is a no-op when matchMedia is unavailable', () => {
    vi.stubGlobal('matchMedia', undefined)
    const handler = vi.fn()

    const stop = onReducedMotionChange(handler)

    expect(() => stop()).not.toThrow()
    expect(handler).not.toHaveBeenCalled()
  })
})
