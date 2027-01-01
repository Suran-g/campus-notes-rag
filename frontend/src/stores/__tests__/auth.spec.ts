import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { api } from '@/api/http'
import { TOKEN_KEY } from '@/api/token'
import { useAuthStore } from '@/stores/auth'
import { useNotesStore } from '@/stores/notes'

vi.mock('@/api/http', () => ({
  api: { get: vi.fn(), post: vi.fn() },
}))

describe('auth store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    localStorage.clear()
    vi.clearAllMocks()
  })

  it('initializes without token', async () => {
    const auth = useAuthStore()
    await auth.initialize()
    expect(auth.initialized).toBe(true)
    expect(auth.isAuthenticated).toBe(false)
  })

  it('restores a valid token via /me', async () => {
    localStorage.setItem(TOKEN_KEY, 't')
    vi.mocked(api.get).mockResolvedValue({ userId: '9', username: 'alice', role: 'STUDENT' } as never)

    const auth = useAuthStore()
    await auth.initialize()

    expect(auth.user?.username).toBe('alice')
    expect(auth.isAuthenticated).toBe(true)
  })

  it('clears an invalid token', async () => {
    localStorage.setItem(TOKEN_KEY, 'bad')
    vi.mocked(api.get).mockRejectedValue(new Error('401') as never)

    const auth = useAuthStore()
    await auth.initialize()

    expect(auth.token).toBeNull()
    expect(localStorage.getItem(TOKEN_KEY)).toBeNull()
  })

  it('logs in and fetches the current user', async () => {
    vi.mocked(api.post).mockResolvedValue({
      accessToken: 'new-token',
      expiresIn: 86400,
      user: { userId: '9', role: 'STUDENT' },
    } as never)
    vi.mocked(api.get).mockResolvedValue({ userId: '9', username: 'alice', role: 'STUDENT' } as never)

    const auth = useAuthStore()
    await auth.login('alice', '12345678', 'captcha-1', '9K7A')

    expect(api.post).toHaveBeenCalledWith('/auth/login', {
      username: 'alice',
      password: '12345678',
      captchaId: 'captcha-1',
      captchaCode: '9K7A',
    })
    expect(auth.token).toBe('new-token')
    expect(localStorage.getItem(TOKEN_KEY)).toBe('new-token')
    expect(auth.user?.username).toBe('alice')
  })

  it('logout clears state', async () => {
    localStorage.setItem(TOKEN_KEY, 't')
    const auth = useAuthStore()
    auth.logout()
    expect(auth.token).toBeNull()
    expect(localStorage.getItem(TOKEN_KEY)).toBeNull()
  })

  it('logout clears account-scoped recent searches but keeps unrelated preferences', () => {
    localStorage.setItem('campus_notes_recent_searches:9', JSON.stringify(['极限']))
    localStorage.setItem('campus_notes_recent_searches:10', JSON.stringify(['积分']))
    localStorage.setItem('campus_notes_recent_searches', JSON.stringify(['legacy']))
    localStorage.setItem('campus_notes_theme', 'dark')

    useAuthStore().logout()

    expect(localStorage.getItem('campus_notes_recent_searches:9')).toBeNull()
    expect(localStorage.getItem('campus_notes_recent_searches:10')).toBeNull()
    expect(localStorage.getItem('campus_notes_recent_searches')).toBeNull()
    expect(localStorage.getItem('campus_notes_theme')).toBe('dark')
  })

  it('logout clears the open note and the rest of the notes store', () => {
    const notes = useNotesStore()
    notes.selectedNote = {
      noteId: 'n1',
      title: 'private',
      contentMd: '# secret',
      folderId: null,
      version: 1,
      indexStatus: 'PENDING',
      tags: [],
      outgoingLinks: [],
      backlinks: [],
    }
    notes.notes = [{ noteId: 'n1', title: 'private', folderId: null, updatedAt: '', version: 1 }]
    notes.keyword = 'secret'

    useAuthStore().logout()

    expect(notes.selectedNote).toBeNull()
    expect(notes.notes).toEqual([])
    expect(notes.keyword).toBe('')
  })
})
