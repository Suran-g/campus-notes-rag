/**
 * Reduced-motion helpers.
 *
 * Transitions and CSS animations are switched off by the
 * `prefers-reduced-motion: reduce` block in `styles/app.css`. Motion that is
 * driven by JavaScript — the ECharts force layout and smooth anchor scrolling —
 * cannot be reached from CSS, so those call sites ask the same media query
 * through this module.
 */

export const REDUCED_MOTION_QUERY = '(prefers-reduced-motion: reduce)'

function reducedMotionQuery(): MediaQueryList | null {
  // jsdom has no matchMedia; without it, treat motion as allowed.
  if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return null
  return window.matchMedia(REDUCED_MOTION_QUERY)
}

/** Whether the user currently asks the system to reduce motion. */
export function prefersReducedMotion(): boolean {
  return reducedMotionQuery()?.matches ?? false
}

/**
 * Calls `handler` whenever the system's reduced-motion preference changes and
 * returns a function that removes the listener. Safe when `matchMedia` (or its
 * `change` event API) is unavailable.
 */
export function onReducedMotionChange(handler: (reduced: boolean) => void): () => void {
  const query = reducedMotionQuery()
  if (!query) return () => {}
  const listener = (event: MediaQueryListEvent) => handler(event.matches)
  query.addEventListener('change', listener)
  return () => query.removeEventListener('change', listener)
}

/** `scrollIntoView` behavior for in-page jumps: no smooth scroll when motion is reduced. */
export function preferredScrollBehavior(): ScrollBehavior {
  return prefersReducedMotion() ? 'auto' : 'smooth'
}
