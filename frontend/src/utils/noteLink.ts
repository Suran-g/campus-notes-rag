/**
 * Builds the shareable note deep link (`/?note=<noteId>`) from the current
 * page URL. The path is kept so a deployment under a sub-path still works;
 * other query parameters and the hash are dropped so the result is stable.
 */
export function buildNoteLink(href: string, noteId: string): string {
  const url = new URL(href)
  url.search = ''
  url.searchParams.set('note', noteId)
  url.hash = ''
  return url.toString()
}
