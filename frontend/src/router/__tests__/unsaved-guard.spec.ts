import { beforeEach, describe, expect, it, vi } from 'vitest'
import { unsavedGuard } from '@/router'
import { workspace } from '@/state/workspace'

const confirmDiscardUnsaved = vi.hoisted(() => vi.fn())

vi.mock('@/utils/unsavedChanges', () => ({
  confirmDiscardUnsaved,
}))

vi.mock('@/stores/auth', () => ({
  useAuthStore: () => ({
    initialize: vi.fn(),
    isAuthenticated: false,
  }),
}))

const home = { name: 'home', fullPath: '/' } as never
const search = { name: 'search', fullPath: '/search' } as never

describe('unsavedGuard', () => {
  beforeEach(() => {
    workspace.dirty = false
    confirmDiscardUnsaved.mockReset()
  })

  it('does nothing when the editor is clean', async () => {
    await expect(unsavedGuard(search, home)).resolves.toBe(true)
    expect(confirmDiscardUnsaved).not.toHaveBeenCalled()
  })

  it('asks before leaving the notes page and allows navigation on confirm', async () => {
    workspace.dirty = true
    confirmDiscardUnsaved.mockResolvedValue(true)

    await expect(unsavedGuard(search, home)).resolves.toBe(true)
    expect(confirmDiscardUnsaved).toHaveBeenCalledWith('离开')
  })

  it('cancels navigation when the user keeps editing', async () => {
    workspace.dirty = true
    confirmDiscardUnsaved.mockResolvedValue(false)

    await expect(unsavedGuard(search, home)).resolves.toBe(false)
    expect(workspace.dirty).toBe(true)
  })

  it('does not prompt for same-page query changes', async () => {
    workspace.dirty = true
    await expect(unsavedGuard(home, home)).resolves.toBe(true)
    expect(confirmDiscardUnsaved).not.toHaveBeenCalled()
  })

  it('does not prompt when navigating between non-note pages', async () => {
    workspace.dirty = true
    await expect(
      unsavedGuard({ name: 'files', fullPath: '/files' } as never, search),
    ).resolves.toBe(true)
    expect(confirmDiscardUnsaved).not.toHaveBeenCalled()
  })
})
