import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'

// `?raw` is emptied by Vitest's CSS handling, so the stylesheet is read from
// disk; Vitest's root is the `frontend/` directory (see vitest.config.ts).
const appCss = readFileSync(resolve(process.cwd(), 'src/styles/app.css'), 'utf8')

const MOBILE_MEDIA = '@media (max-width: 640px)'

/** Every in-shell page head that sits under the floating search/nav buttons. */
const FLOATING_HEADS = ['settings-head', 'chat-head', 'search-head', 'files-head', 'graph-head']

/**
 * Extract the bodies of the `@media (max-width: 640px)` blocks of a stylesheet.
 * The shared sheet has several of them, so the clearance rule has to be found
 * inside a phone-only block rather than anywhere in the file.
 */
function mobileBlocks(css: string): string[] {
  const blocks: string[] = []
  let searchFrom = 0

  while (searchFrom < css.length) {
    const mediaAt = css.indexOf(MOBILE_MEDIA, searchFrom)
    if (mediaAt === -1) break
    const open = css.indexOf('{', mediaAt)
    if (open === -1) break

    let depth = 0
    for (let cursor = open; cursor < css.length; cursor += 1) {
      if (css[cursor] === '{') depth += 1
      if (css[cursor] === '}') {
        depth -= 1
        if (depth === 0) {
          blocks.push(css.slice(open + 1, cursor))
          searchFrom = cursor + 1
          break
        }
      }
    }
    if (searchFrom <= mediaAt) break
  }

  return blocks
}

describe('floating mobile action clearance', () => {
  it('reserves the 56px top strip for every in-shell page head on phones', () => {
    const clearance = mobileBlocks(appCss).find((block) =>
      block.includes('.app-body .settings-head'),
    )

    expect(clearance).toBeTruthy()
    for (const head of FLOATING_HEADS) {
      expect(clearance).toContain(`.app-body .${head}`)
    }
    expect(clearance).toMatch(/padding-top:\s*56px\s*!important/)
  })

  it('keeps the clearance scoped to the app shell, never the anonymous about page', () => {
    const clearance = mobileBlocks(appCss).find((block) =>
      block.includes('.app-body .settings-head'),
    )

    // `.about-head` is only rendered outside `.app-body` on the standalone
    // about page; scoping every selector to the shell keeps it untouched.
    expect(clearance).not.toContain('.about-head')
    for (const head of FLOATING_HEADS) {
      expect(clearance).not.toMatch(new RegExp(`(^|[,\\s])${head}`))
    }
  })
})
