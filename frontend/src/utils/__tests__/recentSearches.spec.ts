import { beforeEach, describe, expect, it } from 'vitest'
import {
  LEGACY_RECENT_SEARCH_KEY,
  RECENT_SEARCH_LIMIT,
  addRecentSearch,
  clearRecentSearches,
  readRecentSearches,
  recentSearchKey,
  writeRecentSearches,
} from '@/utils/recentSearches'

describe('recent search history', () => {
  beforeEach(() => {
    localStorage.clear()
  })

  it('keeps each account history in its own key', () => {
    writeRecentSearches('user-a', ['极限', '积分'])
    writeRecentSearches('user-b', ['线性代数'])

    expect(readRecentSearches('user-a')).toEqual(['极限', '积分'])
    expect(readRecentSearches('user-b')).toEqual(['线性代数'])
    expect(localStorage.getItem(recentSearchKey('user-a'))).toBe(JSON.stringify(['极限', '积分']))
    expect(localStorage.getItem(recentSearchKey('user-b'))).toBe(JSON.stringify(['线性代数']))
  })

  it('returns an empty list for accounts without history or without a user', () => {
    expect(readRecentSearches('user-c')).toEqual([])
    expect(readRecentSearches(null)).toEqual([])

    writeRecentSearches('user-a', ['极限'])
    expect(readRecentSearches(null)).toEqual([])
  })

  it('discards the legacy unscoped key instead of attributing it to the next user', () => {
    localStorage.setItem(LEGACY_RECENT_SEARCH_KEY, JSON.stringify(['上一账号的私密问题']))

    expect(readRecentSearches('user-a')).toEqual([])
    expect(localStorage.getItem(LEGACY_RECENT_SEARCH_KEY)).toBeNull()
    expect(readRecentSearches('user-b')).toEqual([])
  })

  it('ignores malformed or non-string payloads', () => {
    localStorage.setItem(recentSearchKey('user-a'), 'not-json')
    expect(readRecentSearches('user-a')).toEqual([])

    localStorage.setItem(recentSearchKey('user-a'), JSON.stringify([1, '  ', '极限', null]))
    expect(readRecentSearches('user-a')).toEqual(['极限'])
  })

  it('caps the list at the configured limit', () => {
    writeRecentSearches(
      'user-a',
      Array.from({ length: RECENT_SEARCH_LIMIT + 3 }, (_, index) => `q${index}`),
    )
    expect(readRecentSearches('user-a')).toHaveLength(RECENT_SEARCH_LIMIT)
  })

  it('prepends new keywords and de-duplicates existing ones', () => {
    expect(addRecentSearch(['极限', '积分'], '极限')).toEqual(['极限', '积分'])
    expect(addRecentSearch(['极限', '积分'], '线代')).toEqual(['线代', '极限', '积分'])

    let list: string[] = []
    for (let index = 0; index <= RECENT_SEARCH_LIMIT; index += 1) {
      list = addRecentSearch(list, `q${index}`)
    }
    expect(list).toHaveLength(RECENT_SEARCH_LIMIT)
    expect(list[0]).toBe(`q${RECENT_SEARCH_LIMIT}`)
  })

  it('clears every account history and the legacy key but keeps unrelated storage', () => {
    writeRecentSearches('user-a', ['极限'])
    writeRecentSearches('user-b', ['积分'])
    localStorage.setItem(LEGACY_RECENT_SEARCH_KEY, JSON.stringify(['legacy']))
    localStorage.setItem('campus_notes_theme', 'dark')
    localStorage.setItem('campus_notes_recent_searches_backup', 'keep')

    clearRecentSearches()

    expect(localStorage.getItem(recentSearchKey('user-a'))).toBeNull()
    expect(localStorage.getItem(recentSearchKey('user-b'))).toBeNull()
    expect(localStorage.getItem(LEGACY_RECENT_SEARCH_KEY)).toBeNull()
    expect(localStorage.getItem('campus_notes_theme')).toBe('dark')
    expect(localStorage.getItem('campus_notes_recent_searches_backup')).toBe('keep')
  })
})
