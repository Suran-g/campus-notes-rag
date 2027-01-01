import DOMPurify from 'dompurify'

/**
 * 仅允许的链接协议：http(s)、站内绝对路径、页内锚点与相对路径（不含 ftp、mailto 等）。
 * 默认正则还放行 ftp、tel、callto 等，这里收紧。
 */
const ALLOWED_URI_REGEXP = /^(?:https?:|[^a-z]|[a-z+.-]+(?:[^a-z+.\-:]|$))/i

/** 笔记与 AI 回答都禁止的标签：表单控件与可嵌入外部内容的媒体/框架。 */
const FORBID_TAGS = [
  'form',
  'input',
  'button',
  'textarea',
  'select',
  'iframe',
  'video',
  'audio',
  'object',
  'embed',
]

/**
 * Sanitizes HTML produced by the Markdown preview. DOMPurify removes scripts,
 * event handlers and other unsafe markup before it reaches the DOM. Notes may
 * legitimately use inline HTML (`<br>`, `<sub>`, `<details>`), so `html: true`
 * stays on in markdownConfig and this policy is what keeps it safe.
 */
export function sanitizeHtml(html: string): string {
  return DOMPurify.sanitize(html, {
    FORBID_TAGS,
    FORBID_ATTR: ['style'],
    ALLOWED_URI_REGEXP,
  })
}

/**
 * Stricter policy for AI-generated answers: normal Markdown output (headings,
 * emphasis, lists, links, code) is kept, but embedded styles, frames and
 * images are dropped so model output cannot restyle or exfiltrate through the
 * page. Compared with the note sanitizer it additionally forbids `style`
 * elements and `img`; form controls, media and embeds are forbidden in both.
 */
export function sanitizeAiHtml(html: string): string {
  return DOMPurify.sanitize(html, {
    FORBID_TAGS: [...FORBID_TAGS, 'style', 'img'],
    FORBID_ATTR: ['style'],
    ALLOWED_URI_REGEXP,
  })
}
