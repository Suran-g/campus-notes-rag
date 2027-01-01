import { describe, expect, it } from 'vitest'
import { buildNoteLink } from '@/utils/noteLink'

describe('buildNoteLink', () => {
  it('builds the note deep link from the current page URL', () => {
    expect(buildNoteLink('http://localhost:5173/?note=n1', 'n2')).toBe(
      'http://localhost:5173/?note=n2',
    )
  })

  it('keeps the path and drops other query parameters and the hash', () => {
    expect(buildNoteLink('http://localhost:5173/?keyword=极限&note=n1#top', 'n2')).toBe(
      'http://localhost:5173/?note=n2',
    )
    expect(buildNoteLink('https://notes.example.edu/app/?note=n1', 'n2')).toBe(
      'https://notes.example.edu/app/?note=n2',
    )
  })

  it('is stable when the current URL already points at the same note', () => {
    const href = 'http://localhost:5173/?note=n1'
    expect(buildNoteLink(href, 'n1')).toBe(href)
  })
})
