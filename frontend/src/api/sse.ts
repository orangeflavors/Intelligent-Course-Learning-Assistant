import { ApiError, getAccessToken, refreshAccessToken } from './http'
import type { ApiErrorPayload, SseEvent } from '@/types'

export interface StreamHandlers {
  onEvent: (event: SseEvent, seq: number) => void
  onReset: (reason: string) => void
}

export interface StreamOptions {
  afterSeq?: number
  signal?: AbortSignal
}

/**
 * SSE over fetch + ReadableStream (not EventSource), so the Bearer token can be sent in the
 * Authorization header. The server replays persisted events and then pushes live updates.
 */
export async function streamAttempt(attemptId: string, handlers: StreamHandlers, options: StreamOptions = {}): Promise<void> {
  let retriedAuth = false
  while (true) {
    let token = getAccessToken()
    if (!token) throw new ApiError({ code: 'TOKEN_INVALID', message: '登录状态无效，请重新登录。' }, 401)
    const afterSeq = options.afterSeq ?? 0
    let response: Response
    try {
      response = await fetch(`/api/v1/qa/attempts/${encodeURIComponent(attemptId)}/stream?afterSeq=${afterSeq}`, {
        method: 'GET',
        headers: {
          Authorization: `Bearer ${token}`,
          Accept: 'text/event-stream',
        },
        credentials: 'omit',
        cache: 'no-store',
        redirect: 'error',
        signal: options.signal,
      })
    } catch (error) {
      if ((error as Error)?.name === 'AbortError') return
      throw new ApiError({ code: 'NETWORK_ERROR', message: '事件流连接中断，正在按已保存状态恢复。', retryable: true }, 0)
    }

    if (response.status === 401 && !retriedAuth) {
      retriedAuth = true
      try {
        await refreshAccessToken()
        continue
      } catch {
        // fall through to error parsing below
      }
    }
    if (!response.ok) {
      let payload: Partial<ApiErrorPayload> = { code: 'STREAM_ERROR', message: '无法订阅回答事件流。' }
      try {
        const data = await response.json()
        if (data && typeof data === 'object') payload = data as ApiErrorPayload
      } catch {
        /* ignore non-JSON error body */
      }
      throw new ApiError({ ...payload, message: String(payload.message || '无法订阅回答事件流。') }, response.status)
    }
    if (!response.body) throw new ApiError({ code: 'STREAM_ERROR', message: '浏览器不支持流式响应。' }, 0)

    const reader = response.body.getReader()
    const decoder = new TextDecoder('utf-8')
    let buffer = ''
    try {
      while (true) {
        const { value, done } = await reader.read()
        if (done) break
        buffer += decoder.decode(value, { stream: true })
        buffer = buffer.replace(/\r\n/g, '\n')
        let boundary = buffer.indexOf('\n\n')
        while (boundary >= 0) {
          const frame = buffer.slice(0, boundary)
          buffer = buffer.slice(boundary + 2)
          if (frame.trim()) handleFrame(frame, handlers)
          boundary = buffer.indexOf('\n\n')
        }
      }
      // A final frame without a trailing blank line
      if (buffer.trim()) handleFrame(buffer.trim(), handlers)
    } catch (error) {
      if ((error as Error)?.name === 'AbortError') return
      throw error
    } finally {
      try {
        reader.releaseLock()
      } catch {
        /* ignore */
      }
    }
    return
  }
}

function handleFrame(frame: string, handlers: StreamHandlers) {
  let eventName = 'message'
  let eventId = ''
  const dataLines: string[] = []
  for (const rawLine of frame.split('\n')) {
    if (!rawLine || rawLine.startsWith(':')) continue
    if (rawLine.startsWith('event:')) eventName = rawLine.slice(6).trim()
    else if (rawLine.startsWith('id:')) eventId = rawLine.slice(3).trim()
    else if (rawLine.startsWith('data:')) dataLines.push(rawLine.slice(5).trimStart())
  }
  if (!dataLines.length) return
  let payload: SseEvent
  try {
    payload = JSON.parse(dataLines.join('\n')) as SseEvent
  } catch {
    return
  }
  if (payload.type === 'stream.reset' || eventName === 'stream.reset') {
    handlers.onReset(String(payload.reason || 'ALREADY_TERMINAL'))
    return
  }
  const seq = Number.isFinite(Number(payload.seq)) ? Number(payload.seq) : Number(eventId)
  if (!Number.isFinite(seq) || seq <= 0) return
  handlers.onEvent(payload, seq)
}
