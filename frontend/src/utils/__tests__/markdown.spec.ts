import { describe, expect, it } from 'vitest'
import { sanitizeAiHtml, sanitizeHtml } from '@/utils/markdown'

describe('sanitizeHtml', () => {
  it('strips scripts and event handlers while keeping safe markup', () => {
    const result = sanitizeHtml('<script>alert(1)</script><p onclick="x">ok</p>')

    expect(result).not.toContain('<script')
    expect(result).not.toContain('alert(1)')
    expect(result).not.toContain('onclick')
    expect(result).toContain('<p>ok</p>')
  })

  it('keeps markdown-rendered markup but removes inline event handlers', () => {
    const result = sanitizeHtml(
      '<h1>标题</h1><a href="https://example.com">链接</a><img src="x" onerror="alert(1)">',
    )

    expect(result).toContain('<h1>标题</h1>')
    expect(result).toContain('href="https://example.com"')
    expect(result).not.toContain('onerror')
  })

  it('removes javascript: links', () => {
    const result = sanitizeHtml('<a href="javascript:alert(1)">点击</a>')

    expect(result).not.toContain('javascript:')
  })

  it('keeps safe inline HTML while stripping dangerous markup', () => {
    const result = sanitizeHtml(
      '<p><mark>重点</mark></p><details><summary>更多</summary>内容</details><script>alert(1)</script>',
    )

    expect(result).toContain('<mark>重点</mark>')
    expect(result).toContain('<details>')
    expect(result).toContain('<summary>更多</summary>')
    expect(result).not.toContain('<script')
  })

  it('drops the style attribute from links', () => {
    const result = sanitizeHtml('<a href="#" style="position:fixed">x</a>')

    expect(result).toBe('<a href="#">x</a>')
  })

  it('removes form controls, media and embeds', () => {
    const result = sanitizeHtml(
      '<form action="https://evil"><input name="a"><button>go</button></form>' +
        '<video src="https://evil/v.mp4"></video><audio src="a.mp3"></audio>' +
        '<object data="x"></object><embed src="x">',
    )

    expect(result).not.toContain('<form')
    expect(result).not.toContain('<input')
    expect(result).not.toContain('<button')
    expect(result).not.toContain('<video')
    expect(result).not.toContain('<audio')
    expect(result).not.toContain('<object')
    expect(result).not.toContain('<embed')
  })

  it('removes javascript: and data:text/html links', () => {
    const result = sanitizeHtml(
      '<a href="javascript:alert(1)">a</a><a href="data:text/html,<script>alert(1)</script>">b</a>',
    )

    expect(result).not.toContain('javascript:')
    expect(result).not.toContain('data:text/html')
  })

  it('keeps benign inline HTML and relative links', () => {
    const result = sanitizeHtml(
      '<details><summary>k</summary>v</details><a href="notes/1#sec">rel</a><a href="/notes/1">abs</a>',
    )

    expect(result).toContain('<details><summary>k</summary>v</details>')
    expect(result).toContain('href="notes/1#sec"')
    expect(result).toContain('href="/notes/1"')
  })
})

describe('sanitizeAiHtml', () => {
  it('strips style, iframe and img while keeping normal markdown markup', () => {
    const result = sanitizeAiHtml(
      '<style>body{display:none}</style>' +
        '<iframe src="https://example.com"></iframe>' +
        '<img src="https://example.com/tracker.png">' +
        '<p style="color:red">正文</p>' +
        '<strong>重点</strong>' +
        '<a href="https://example.com">链接</a>',
    )

    expect(result).not.toContain('<style')
    expect(result).not.toContain('display:none')
    expect(result).not.toContain('<iframe')
    expect(result).not.toContain('<img')
    expect(result).not.toContain('style=')
    expect(result).toContain('<strong>重点</strong>')
    expect(result).toContain('<a href="https://example.com">链接</a>')
  })

  it('still keeps the default script and event-handler protections', () => {
    const result = sanitizeAiHtml('<script>alert(1)</script><p onclick="x">ok</p>')

    expect(result).not.toContain('<script')
    expect(result).not.toContain('onclick')
    expect(result).toContain('<p>ok</p>')
  })

  it('removes form controls, media and embeds like the note sanitizer', () => {
    const result = sanitizeAiHtml(
      '<form action="https://evil"><input name="a"><button>go</button></form>' +
        '<video src="https://evil/v.mp4"></video><audio src="a.mp3"></audio>' +
        '<object data="x"></object><embed src="x">',
    )

    expect(result).not.toContain('<form')
    expect(result).not.toContain('<input')
    expect(result).not.toContain('<button')
    expect(result).not.toContain('<video')
    expect(result).not.toContain('<audio')
    expect(result).not.toContain('<object')
    expect(result).not.toContain('<embed')
  })

  it('drops the style attribute and unsafe protocols', () => {
    const result = sanitizeAiHtml(
      '<a href="#" style="position:fixed">x</a>' +
        '<a href="javascript:alert(1)">a</a><a href="data:text/html,x">b</a>',
    )

    expect(result).toContain('<a href="#">x</a>')
    expect(result).not.toContain('javascript:')
    expect(result).not.toContain('data:text/html')
  })

  it('keeps benign inline HTML and relative links', () => {
    const result = sanitizeAiHtml('<details><summary>k</summary>v</details><a href="notes/1">rel</a>')

    expect(result).toContain('<details><summary>k</summary>v</details>')
    expect(result).toContain('href="notes/1"')
  })
})
