/**
 * Global auto-hiding scrollbars.
 *
 * `styles/app.css` paints every scrollbar transparent while keeping its gutter,
 * so idle scrollbars are invisible without changing the content width. This
 * module reveals the thumb of the element that is scrolling by toggling
 * `is-scrolling` on it, and hides it again once scrolling has stopped.
 */

/** Reveals the scrollbar thumb; kept in sync with `styles/app.css`. */
const SCROLLING_CLASS = 'is-scrolling'

/** How long after the last scroll event the scrollbar is hidden again. */
const HIDE_DELAY_MS = 800

/**
 * Pending hide timers, one per scrolling element, so that a continuous scroll
 * keeps restarting its own timer only. A `WeakMap` keeps detached elements
 * collectable and avoids leaking timers on long-lived pages.
 */
const timers = new WeakMap<Element, ReturnType<typeof setTimeout>>()

/**
 * Scrolling the page itself reports `document` as the event target, while the
 * viewport scrollbar is painted by the root element, so it is mapped here.
 * Anything else that is not an element (a text node, for instance) is ignored.
 */
function scrollingElement(target: EventTarget | null): Element | null {
  if (target instanceof Document) return target.documentElement
  return target instanceof Element ? target : null
}

function handleScroll(event: Event) {
  const element = scrollingElement(event.target)
  if (!element) return

  element.classList.add(SCROLLING_CLASS)

  const pending = timers.get(element)
  if (pending !== undefined) clearTimeout(pending)

  timers.set(
    element,
    setTimeout(() => {
      timers.delete(element)
      element.classList.remove(SCROLLING_CLASS)
    }, HIDE_DELAY_MS),
  )
}

/**
 * Registers the scroll listener and returns a function that removes it again.
 *
 * `scroll` does not bubble, so the listener has to sit on the document in the
 * capture phase to reach every descendant scroll container. It is passive: it
 * only toggles a class and never blocks scrolling.
 */
export function installAutoHideScrollbars(doc: Document = document): () => void {
  doc.addEventListener('scroll', handleScroll, { capture: true, passive: true })
  return () => doc.removeEventListener('scroll', handleScroll, { capture: true })
}
