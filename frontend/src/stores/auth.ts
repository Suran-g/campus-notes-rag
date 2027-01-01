import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { api } from '@/api/http'
import { TOKEN_KEY } from '@/api/token'
import { resetSessionState } from '@/stores/session'
import { clearRecentSearches } from '@/utils/recentSearches'

export interface CurrentUser {
  userId: string
  username: string
  role: string
}

interface LoginResponse {
  accessToken: string
  expiresIn: number
  user: { userId: string; role: string }
}

export const useAuthStore = defineStore('auth', () => {
  const token = ref<string | null>(localStorage.getItem(TOKEN_KEY))
  const user = ref<CurrentUser | null>(null)
  const initialized = ref(false)
  const isAuthenticated = computed(() => Boolean(token.value && user.value))
  let initializePromise: Promise<void> | null = null

  function setToken(value: string | null) {
    token.value = value
    if (value) localStorage.setItem(TOKEN_KEY, value)
    else localStorage.removeItem(TOKEN_KEY)
  }

  async function fetchMe() {
    if (!token.value) {
      user.value = null
      return
    }
    user.value = await api.get<CurrentUser>('/auth/me')
  }

  async function initialize() {
    if (initialized.value) return
    if (!initializePromise) {
      initializePromise = (async () => {
        try {
          if (token.value) await fetchMe()
        } catch {
          setToken(null)
          user.value = null
        } finally {
          initialized.value = true
        }
      })()
    }
    return initializePromise
  }

  async function login(username: string, password: string, captchaId: string, captchaCode: string) {
    const result = await api.post<LoginResponse>('/auth/login', {
      username,
      password,
      captchaId,
      captchaCode,
    })
    setToken(result.accessToken)
    await fetchMe()
  }

  async function register(username: string, password: string, captchaId: string, captchaCode: string) {
    await api.post<CurrentUser>('/auth/register', {
      username,
      password,
      captchaId,
      captchaCode,
    })
  }

  function logout() {
    setToken(null)
    user.value = null
    initialized.value = true
    // Recent search keywords are private and live outside Pinia; remove every
    // account's history so a shared browser cannot leak them after logout.
    clearRecentSearches()
    // Drop every user-scoped store (notes, ...) so the next account never
    // sees content the previous one had open.
    resetSessionState()
  }

  return { token, user, initialized, isAuthenticated, initialize, login, register, fetchMe, logout }
})
