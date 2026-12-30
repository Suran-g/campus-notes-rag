import { describe, expect, it } from 'vitest'
import { formatScore } from '@/utils/score'

describe('formatScore', () => {
  it('formats finite scores with three decimals', () => {
    expect(formatScore(0.87)).toBe('0.870')
    expect(formatScore(0.5)).toBe('0.500')
    expect(formatScore(1)).toBe('1.000')
    expect(formatScore(0)).toBe('0.000')
  })

  it('shows a dash for non-finite scores', () => {
    expect(formatScore(Number.NaN)).toBe('-')
    expect(formatScore(Number.POSITIVE_INFINITY)).toBe('-')
    expect(formatScore(Number.NEGATIVE_INFINITY)).toBe('-')
  })
})
