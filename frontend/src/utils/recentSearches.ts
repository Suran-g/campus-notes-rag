/**
 * Recent semantic-search history, scoped to the signed-in account.
 *
 * Search keywords can contain course names, note titles or private questions, so
 * they must not be shared between accounts on the same browser. Each account owns
 * its own `localStorage` key; `clearRecentSearches()` removes every such key and
 * is called from `auth.logout()`.
 *
 * Older versions wrote one unscoped `campus_notes_recent_searches` key. That
 * payload cannot be attributed to an account, so it is discarded instead of being
 * shown to the next user who signs in.
 */
export const RECENT_SEARCH_KEY_PREFIX = 'campus_notes_recent_searches'
export const LEGACY_RECENT_SEARCH_KEY = RECENT_SEARCH_KEY_PREFIX
export const RECENT_SEARCH_LIMIT = 8

const SCOPED_KEY_PREFIX = `${RECENT_SEARCH_KEY_PREFIX}:`

export function recentSearchKey(userId: string): string {
  return `${SCOPED_KEY_PREFIX}${userId}`
}

function sanitize(list: unknown): string[] {
  if (!Array.isArray(list)) return []
  return list
    .filter((item): item is string => typeof item === 'string' && item.trim().length > 0)
    .slice(0, RECENT_SEARCH_LIMIT)
}

/** Add a keyword to the front of the list, de-duplicated and capped. */
export function addRecentSearch(list: string[], keyword: string): string[] {
  return [keyword, ...list.filter((item) => item !== keyword)].slice(0, RECENT_SEARCH_LIMIT)
}

export function readRecentSearches(userId: string | null): string[] {
  if (!userId) return []
  try {
    // Drop the legacy unscoped payload instead of guessing which account it
    // belonged to; otherwise the previous user's keywords could resurface.
    localStorage.removeItem(LEGACY_RECENT_SEARCH_KEY)
    const raw = localStorage.getItem(recentSearchKey(userId))
    if (raw === null) return []
    return sanitize(JSON.parse(raw))
  } catch {
    // Storage unavailable or the payload is damaged: behave like an empty history.
    return []
  }
}

export function writeRecentSearches(userId: string | null, list: string[]): void {
  if (!userId) return
  try {
    localStorage.setItem(recentSearchKey(userId), JSON.stringify(sanitize(list)))
  } catch {
    // Failing to remember the history must never break searching.
  }
}

/** Remove every account's history plus the legacy unscoped key. */
export function clearRecentSearches(): void {
  try {
    const keys: string[] = []
    for (let index = 0; index < localStorage.length; index += 1) {
      const key = localStorage.key(index)
      if (key === LEGACY_RECENT_SEARCH_KEY || key?.startsWith(SCOPED_KEY_PREFIX)) {
        keys.push(key)
      }
    }
    for (const key of keys) localStorage.removeItem(key)
  } catch {
    // Storage unavailable: there is nothing to clear.
  }
}
