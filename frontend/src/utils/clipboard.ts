/**
 * Copies plain text to the clipboard. Uses the async Clipboard API when it is
 * available and falls back to a hidden textarea + `execCommand('copy')` for
 * insecure contexts, older browsers, or a denied clipboard permission.
 * Resolves to false when both paths fail so the caller can show the text for
 * manual copying instead of pretending the copy worked.
 */
export async function copyTextToClipboard(text: string): Promise<boolean> {
  if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(text)
      return true
    } catch {
      // Permission denied or an insecure context: try the legacy path.
    }
  }
  return legacyCopyText(text)
}

function legacyCopyText(text: string): boolean {
  if (typeof document === 'undefined' || !document.body) return false
  const previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null
  const textarea = document.createElement('textarea')
  textarea.value = text
  textarea.setAttribute('readonly', '')
  textarea.setAttribute('aria-hidden', 'true')
  textarea.style.position = 'fixed'
  textarea.style.top = '0'
  textarea.style.left = '-9999px'
  textarea.style.opacity = '0'
  document.body.appendChild(textarea)
  const selection = document.getSelection()
  const previousRange = selection && selection.rangeCount > 0 ? selection.getRangeAt(0) : null
  try {
    textarea.focus()
    textarea.select()
    textarea.setSelectionRange(0, text.length)
    return typeof document.execCommand === 'function' && document.execCommand('copy')
  } catch {
    return false
  } finally {
    textarea.remove()
    if (selection) {
      selection.removeAllRanges()
      if (previousRange) selection.addRange(previousRange)
    }
    previousFocus?.focus()
  }
}
