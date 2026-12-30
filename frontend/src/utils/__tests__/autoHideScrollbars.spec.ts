import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { installAutoHideScrollbars } from '@/utils/autoHideScrollbars'

function scrollContainer(): HTMLElement {
  const element = document.createElement('div')
  document.body.append(element)
  return element
}

/** `scroll` does not bubble, so this only reaches the listener via capture. */
function scroll(target: EventTarget) {
  target.dispatchEvent(new Event('scroll'))
}

function isScrolling(element: Element): boolean {
  return element.classList.contains('is-scrolling')
}

describe('installAutoHideScrollbars', () => {
  let uninstall: () => void

  beforeEach(() => {
    vi.useFakeTimers()
    document.body.replaceChildren()
    document.documentElement.className = ''
    uninstall = installAutoHideScrollbars()
  })

  afterEach(() => {
    uninstall()
    vi.useRealTimers()
  })

  it('reveals the scrollbar while an element scrolls and hides it afterwards', () => {
    const element = scrollContainer()

    scroll(element)
    expect(isScrolling(element)).toBe(true)

    vi.advanceTimersByTime(799)
    expect(isScrolling(element)).toBe(true)

    vi.advanceTimersByTime(1)
    expect(isScrolling(element)).toBe(false)
  })

  it('keeps the scrollbar visible until scrolling stops', () => {
    const element = scrollContainer()

    scroll(element)
    vi.advanceTimersByTime(600)
    scroll(element)
    vi.advanceTimersByTime(600)
    expect(isScrolling(element)).toBe(true)

    vi.advanceTimersByTime(800)
    expect(isScrolling(element)).toBe(false)
  })

  it('tracks each scrolling element separately', () => {
    const first = scrollContainer()
    const second = scrollContainer()

    scroll(first)
    vi.advanceTimersByTime(400)
    scroll(second)

    vi.advanceTimersByTime(400)
    expect(isScrolling(first)).toBe(false)
    expect(isScrolling(second)).toBe(true)

    vi.advanceTimersByTime(400)
    expect(isScrolling(second)).toBe(false)
  })

  it('reveals the page scrollbar when the document itself scrolls', () => {
    scroll(document)
    expect(isScrolling(document.documentElement)).toBe(true)

    vi.advanceTimersByTime(800)
    expect(isScrolling(document.documentElement)).toBe(false)
  })

  it('ignores targets that are not elements', () => {
    const text = document.createTextNode('note')
    document.body.append(text)

    expect(() => scroll(text)).not.toThrow()
    expect(isScrolling(document.body)).toBe(false)
    expect(isScrolling(document.documentElement)).toBe(false)
  })

  it('registers a passive capture-phase listener on the document', () => {
    const addEventListener = vi.spyOn(document, 'addEventListener')
    const stop = installAutoHideScrollbars()

    expect(addEventListener).toHaveBeenCalledWith('scroll', expect.any(Function), {
      capture: true,
      passive: true,
    })

    stop()
    addEventListener.mockRestore()
  })

  it('stops reacting once uninstalled', () => {
    const element = scrollContainer()
    uninstall()

    scroll(element)
    expect(isScrolling(element)).toBe(false)
  })
})
