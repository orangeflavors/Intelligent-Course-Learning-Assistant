import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { accessToken, getAccessToken, refreshAccessToken, setAccessToken, ApiError, errorMessage } from '@/api/http'
import { authApi } from '@/api'
import type { LoginResponse, UserSummary } from '@/types'

export const useAuthStore = defineStore('auth', () => {
  const user = ref<UserSummary | null>(null)
  const initialized = ref(false)
  const restoring = ref(false)
  const bootError = ref<string | null>(null)
  const sessionNotice = ref<string | null>(null)
  let restorePromise: Promise<void> | null = null

  const token = computed(() => accessToken.value)
  const isAuthenticated = computed(() => !!user.value && !!accessToken.value)
  const isAdmin = computed(() => user.value?.platformRole === 'ADMIN')
  const isTeacher = computed(() => user.value?.platformRole === 'TEACHER')
  const isStudent = computed(() => user.value?.platformRole === 'STUDENT')
  const mustChangePassword = computed(() => !!user.value?.mustChangePassword)
  const roleLabel = computed(() => ({ STUDENT: '学生', TEACHER: '教师', ADMIN: '管理员' })[user.value?.platformRole || 'STUDENT'] || '')
  const homePath = computed(() => (isAdmin.value ? '/admin/users' : '/courses'))

  function setSession(payload: LoginResponse) {
    setAccessToken(payload.accessToken)
    user.value = payload.user
    sessionNotice.value = null
  }

  function clearLocal() {
    setAccessToken(null)
    user.value = null
  }

  async function restore(): Promise<void> {
    if (initialized.value) return
    if (restorePromise) return restorePromise
    restorePromise = (async () => {
      restoring.value = true
      bootError.value = null
      try {
        if (!getAccessToken()) {
          const fresh = await refreshAccessToken()
          if (!fresh) throw new ApiError({ code: 'REFRESH_TOKEN_INVALID', message: '请登录。' }, 401)
        }
        const me = await authApi.me()
        user.value = me
        initialized.value = true
      } catch (error) {
        const err = error instanceof ApiError ? error : new ApiError({ code: 'UNKNOWN_ERROR', message: errorMessage(error) }, 0)
        if (err.status === 0 || err.status >= 500) {
          bootError.value = '暂时无法确认登录状态，请检查后端服务后重试。'
          clearLocal()
          initialized.value = true
        } else {
          clearLocal()
          initialized.value = true
        }
      } finally {
        restoring.value = false
        restorePromise = null
      }
    })()
    return restorePromise
  }

  async function retryRestore() {
    initialized.value = false
    bootError.value = null
    await restore()
  }

  async function login(username: string, password: string) {
    const payload = await authApi.login(username, password)
    setSession(payload)
    initialized.value = true
    bootError.value = null
    return payload
  }

  async function logout() {
    try {
      await authApi.logout()
    } catch {
      // Local state is cleared regardless; the server may already have revoked the session.
    } finally {
      clearLocal()
    }
  }

  async function changePassword(currentPassword: string, newPassword: string) {
    await authApi.changePassword(currentPassword, newPassword)
    clearLocal()
    sessionNotice.value = '密码已修改，请使用新密码重新登录。'
  }

  function handleAuthLost(reason?: string) {
    clearLocal()
    sessionNotice.value = reason || '登录状态已失效，请重新登录。'
  }

  return {
    user,
    initialized,
    restoring,
    bootError,
    sessionNotice,
    token,
    isAuthenticated,
    isAdmin,
    isTeacher,
    isStudent,
    mustChangePassword,
    roleLabel,
    homePath,
    setSession,
    clearLocal,
    restore,
    retryRestore,
    login,
    logout,
    changePassword,
    handleAuthLost,
  }
})
