import { describe, expect, it } from 'vitest'
import { utf8ByteLength } from '@/utils/utf8'

describe('utf8ByteLength', () => {
  it('counts ASCII characters as one byte each', () => {
    expect(utf8ByteLength('')).toBe(0)
    expect(utf8ByteLength('password')).toBe(8)
  })

  it('counts multi-byte characters by their UTF-8 size', () => {
    expect(utf8ByteLength('密码')).toBe(6)
    expect(utf8ByteLength('a密')).toBe(4)
    expect(utf8ByteLength('😀')).toBe(4)
  })
})
