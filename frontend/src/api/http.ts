import axios, { AxiosError, type AxiosRequestConfig, type InternalAxiosRequestConfig } from 'axios'
import { ref } from 'vue'
import type { ApiErrorPayload, RefreshResponse } from '@/types'

/** Access token lives only in memory (never localStorage/sessionStorage/URL). */
export const accessToken = ref<string | null>(null)

export function setAccessToken(token: string | null) {
  accessToken.value = token
}

export function getAccessToken(): string | null {
  return accessToken.value
}

type AuthLostHandler = (error: ApiError) => void
let authLostHandler: AuthLostHandler | null = null
export function onAuthLost(handler: AuthLostHandler) {
  authLostHandler = handler
}

export class ApiError extends Error {
  status: number
  code: string
  requestId: string
  details: Record<string, unknown> | null
  retryable: boolean
  retryAfter: number | null

  constructor(payload: Partial<ApiErrorPayload> & { message: string }, status = 0, retryAfter: number | null = null) {
    super(payload.message)
    this.name = 'ApiError'
    this.status = status
    this.code = payload.code || 'UNKNOWN_ERROR'
    this.requestId = payload.requestId || ''
    this.details = payload.details ?? null
    this.retryable = payload.retryable ?? false
    this.retryAfter = retryAfter
  }

  /** First field validation message for a given field, if present. */
  fieldMessage(field: string): string | null {
    const fields = this.details?.fields
    if (!Array.isArray(fields)) return null
    const found = fields.find((item) => item && typeof item === 'object' && (item as Record<string, unknown>).field === field)
    return found ? String((found as Record<string, unknown>).message || '') : null
  }
}

export function isApiError(error: unknown): error is ApiError {
  return error instanceof ApiError
}

export function errorMessage(error: unknown, fallback = '操作没有成功，请稍后重试。'): string {
  if (error instanceof ApiError) return error.message || fallback
  if (error instanceof Error && error.message) return error.message
  return fallback
}

function normalizeError(error: unknown): ApiError {
  if (error instanceof ApiError) return error
  if (axios.isCancel(error)) {
    return new ApiError({ code: 'CANCELED', message: '请求已取消。' }, 0)
  }
  const axiosError = error as AxiosError<Partial<ApiErrorPayload>>
  if (axiosError?.response) {
    const status = axiosError.response.status
    const data = axiosError.response.data
    const payload: Partial<ApiErrorPayload> =
      data && typeof data === 'object' && 'message' in data
        ? data
        : { code: 'HTTP_ERROR', message: status >= 500 ? '服务暂时不可用，请稍后重试。' : '请求没有成功，请稍后重试。' }
    let retryAfter: number | null = null
    const rawRetry = axiosError.response.headers?.['retry-after']
    if (rawRetry != null) {
      const n = Number(rawRetry)
      if (Number.isFinite(n)) retryAfter = n
    }
    return new ApiError({ ...payload, message: String(payload.message || '请求没有成功，请稍后重试。') }, status, retryAfter)
  }
  if (axiosError?.code === 'ECONNABORTED' || String(axiosError?.message || '').includes('timeout')) {
    return new ApiError({ code: 'TIMEOUT', message: '请求超时，请稍后重试。', retryable: true }, 0)
  }
  return new ApiError({ code: 'NETWORK_ERROR', message: '无法连接服务，请确认后端服务已启动。', retryable: true }, 0)
}

export const http = axios.create({
  baseURL: '/api/v1',
  timeout: 30000,
  withCredentials: true,
  headers: { Accept: 'application/json' },
})

http.interceptors.request.use((config: InternalAxiosRequestConfig) => {
  if (accessToken.value) {
    config.headers.set('Authorization', `Bearer ${accessToken.value}`)
  }
  const data = config.data
  const isForm = typeof FormData !== 'undefined' && data instanceof FormData
  if (data != null && !isForm && typeof data === 'object') {
    config.headers.set('Content-Type', 'application/json;charset=utf-8')
  }
  return config
})

let refreshPromise: Promise<string> | null = null

/**
 * Single-flight refresh. Concurrent 401s share one request; only one refresh is sent per tab.
 * The HttpOnly `icla_refresh` cookie is the only credential sent.
 */
export async function refreshAccessToken(): Promise<string> {
  if (refreshPromise) return refreshPromise
  refreshPromise = (async () => {
    const doRefresh = async () => {
      const res = await axios.post<RefreshResponse>('/api/v1/auth/refresh', null, {
        withCredentials: true,
        timeout: 15000,
        headers: { Accept: 'application/json' },
      })
      return res.data.accessToken
    }
    try {
      let token: string
      try {
        token = await doRefresh()
      } catch (first) {
        const err = normalizeError(first)
        if (err.status === 409 && err.code === 'REFRESH_RACE') {
          await new Promise((resolve) => setTimeout(resolve, 450))
          token = await doRefresh()
        } else {
          throw err
        }
      }
      setAccessToken(token)
      return token
    } catch (error) {
      const err = normalizeError(error)
      setAccessToken(null)
      throw err
    } finally {
      refreshPromise = null
    }
  })()
  return refreshPromise
}

interface RetriableConfig extends InternalAxiosRequestConfig {
  _retry?: boolean
}

http.interceptors.response.use(
  (response) => response,
  async (error: AxiosError) => {
    const config = error.config as RetriableConfig | undefined
    const apiErr = normalizeError(error)
    const url = String(config?.url || '')
    const isAuthUrl = url.startsWith('/auth/')
    if (apiErr.status === 401 && config && !config._retry && !isAuthUrl) {
      if (apiErr.code === 'TOKEN_EXPIRED') {
        config._retry = true
        try {
          const token = await refreshAccessToken()
          config.headers.set('Authorization', `Bearer ${token}`)
          return http(config as AxiosRequestConfig)
        } catch (refreshError) {
          const refreshErr = normalizeError(refreshError)
          setAccessToken(null)
          authLostHandler?.(refreshErr)
          throw refreshErr
        }
      }
      setAccessToken(null)
      authLostHandler?.(apiErr)
      throw apiErr
    }
    throw apiErr
  },
)

export function newIdempotencyKey(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return `web-${crypto.randomUUID()}`
  }
  return `web-${Date.now()}-${Math.random().toString(36).slice(2)}-${Math.random().toString(36).slice(2)}`
}

export function retryAfterSeconds(error: unknown): number | null {
  return error instanceof ApiError ? error.retryAfter : null
}

export { normalizeError }
