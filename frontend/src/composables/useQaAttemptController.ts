/**
 * QA attempt state machine (design 7.4).
 *
 * Rules implemented here:
 *  - GET first, then SSE (afterSeq = last contiguous processed seq; 0 for a fresh view).
 *  - Only seq === lastSeq + 1 is appended; duplicates/old frames are ignored; gaps or
 *    unknown/mismatched frames stop appending and trigger a GET reconciliation.
 *  - Terminal events are authoritative, lock the attempt, abort the stream and clear timers.
 *  - stream.reset closes SSE and switches to 1.2s GET polling until terminal.
 *  - Network / 5xx recovery: GET reconcile, then reconnect with exponential backoff
 *    (0.5s → 8s, jittered) for a bounded number of attempts.
 *  - 401/403/404 are never retried; 410 is handled by the citation flow.
 *  - ACCESS_REVOKED (including the minimal terminal frame) clears all content immediately.
 */
import { reactive } from 'vue'
import { errorMessage, isApiError, qaApi, streamAttempt } from '@/api'
import type { AttemptAccepted, AttemptDetail, AttemptSummary, HiddenReason, SseEvent } from '@/types'
import { detailFromAccepted, isActiveStatus, isHiddenReasonStop, isTerminalStatus } from './useQaPresentation'

export interface QaProvisionalSource {
  refNo: number
  title: string
  versionNo: number
  locatorLabel: string
}

export interface QaAttemptRuntime {
  id: string
  detail: AttemptDetail | null
  loading: boolean
  loadError: string | null
  loadErrorRequestId: string
  /** Pending (unverified) text reconstructed from answer.delta events. */
  draft: string
  provisionalSources: QaProvisionalSource[]
  recovering: boolean
  recoveryText: string | null
  recoveryMode: 'sse' | 'poll' | null
  recoveryExhausted: boolean
  stopping: boolean
  stopError: { message: string; requestId: string } | null
  accessRevoked: boolean
  recheckError: string | null
  lastSeq: number
  /* Retry UI flags are owned by the page but kept on the runtime so the card can render them. */
  retrying: boolean
  retryError: { message: string; requestId: string } | null
  retryBlocked: boolean
}

export interface QaAttemptControllerOptions {
  onDetailChange?: (detail: AttemptDetail) => void
  onTerminal?: (detail: AttemptDetail) => void
  onAccessRevoked?: (attemptId: string) => void
  onAuthLost?: () => void
  onCourseDisabled?: () => void
  onForbidden?: () => void
  onUnavailable?: () => void
}

interface Conn {
  attemptId: string
  epoch: number
  stopped: boolean
  ac: AbortController | null
  timer: number | null
  wake: (() => void) | null
  mode: 'sse' | 'poll'
}

const MAX_STREAM_RECONNECTS = 8
const MAX_POLLS = 200
const POLL_INTERVAL = 1200
const RECOVERING_TEXT = '恢复中，正在按已保存状态同步…'
const POLL_TEXT = '按已保存状态恢复中…'
const KNOWN_EVENTS = new Set(['attempt.accepted', 'stage.changed', 'answer.delta', 'sources.provisional', 'attempt.completed', 'attempt.stopped', 'attempt.failed'])

function createRuntime(id: string): QaAttemptRuntime {
  return {
    id,
    detail: null,
    loading: false,
    loadError: null,
    loadErrorRequestId: '',
    draft: '',
    provisionalSources: [],
    recovering: false,
    recoveryText: null,
    recoveryMode: null,
    recoveryExhausted: false,
    stopping: false,
    stopError: null,
    accessRevoked: false,
    recheckError: null,
    lastSeq: 0,
    retrying: false,
    retryError: null,
    retryBlocked: false,
  }
}

function backoffDelay(attempt: number): number {
  const base = Math.min(8000, 500 * 2 ** Math.max(0, attempt - 1))
  return Math.max(300, Math.min(8000, Math.round(base * (0.75 + Math.random() * 0.5))))
}

function describeError(error: unknown, fallback: string): { message: string; requestId: string } {
  if (isApiError(error)) {
    const suffix = error.status === 429 && error.retryAfter ? `（约 ${error.retryAfter} 秒后可重试）` : ''
    return { message: `${error.message || fallback}${suffix}`, requestId: error.requestId || '' }
  }
  return { message: errorMessage(error, fallback), requestId: '' }
}

/** Never keep content fields on a hidden / access-revoked terminal object. */
function cleanTerminal(detail: AttemptDetail): AttemptDetail {
  const accessRevoked = detail.stopReason === 'ACCESS_REVOKED'
  const hidden = detail.visibility === 'HIDDEN' || isHiddenReasonStop(detail.stopReason)
  if (accessRevoked) {
    return {
      ...detail,
      status: 'STOPPED',
      stopReason: 'ACCESS_REVOKED',
      visibility: detail.visibility === 'HIDDEN' ? 'HIDDEN' : 'VISIBLE',
      hiddenReason: null,
      resultType: null,
      failure: null,
      answer: null,
      draft: null,
      retryable: !!detail.retryable,
    }
  }
  if (hidden) {
    return {
      ...detail,
      visibility: 'HIDDEN',
      hiddenReason: detail.hiddenReason || (detail.stopReason === 'SOURCE_DELETED' ? 'SOURCE_DELETED' : 'SOURCE_WITHDRAWN'),
      resultType: null,
      failure: null,
      answer: null,
      draft: null,
      stopReason: isHiddenReasonStop(detail.stopReason) ? detail.stopReason : null,
      retryable: !!detail.retryable,
    }
  }
  if (detail.status === 'FAILED') return { ...detail, answer: null, draft: null }
  if (detail.status === 'STOPPED') return { ...detail, answer: null, failure: null, resultType: null }
  if (detail.status === 'COMPLETED') return { ...detail, draft: null }
  return detail
}

function minimalAccessRevoked(base: AttemptDetail, raw: Record<string, unknown>): AttemptDetail {
  const now = new Date().toISOString()
  const str = (value: unknown, fallback: string): string => (typeof value === 'string' && value ? value : fallback)
  const num = (value: unknown, fallback: number): number => (typeof value === 'number' && Number.isFinite(value) ? value : fallback)
  return {
    id: base.id,
    sessionId: str(raw.sessionId, base.sessionId),
    turnId: str(raw.turnId, base.turnId),
    attemptNo: num(raw.attemptNo, base.attemptNo),
    requestId: str(raw.requestId, base.requestId),
    status: 'STOPPED',
    stage: base.stage || 'GENERATING',
    acceptedAt: base.acceptedAt,
    startedAt: base.startedAt ?? null,
    firstTokenAt: base.firstTokenAt ?? null,
    completedAt: str(raw.completedAt, now),
    updatedAt: str(raw.updatedAt, now),
    visibility: 'VISIBLE',
    hiddenReason: null,
    resultType: null,
    failure: null,
    stopReason: 'ACCESS_REVOKED',
    retryable: false,
    retryOfAttemptId: base.retryOfAttemptId ?? null,
    answer: null,
    draft: null,
  }
}

export function useQaAttemptController(options: QaAttemptControllerOptions) {
  const runtimes = reactive<Record<string, QaAttemptRuntime>>({})
  const connections = new Map<string, Conn>()
  let epoch = 0
  let disposed = false

  const alive = (conn: Conn): boolean => !disposed && !conn.stopped && conn.epoch === epoch
  const current = (snapshot: number): boolean => !disposed && snapshot === epoch

  function ensureRuntime(id: string): QaAttemptRuntime {
    if (!runtimes[id]) runtimes[id] = createRuntime(id)
    return runtimes[id]
  }

  function runtimeOf(id: string | null | undefined): QaAttemptRuntime | undefined {
    return id ? runtimes[id] : undefined
  }

  function sleep(conn: Conn, ms: number): Promise<void> {
    return new Promise((resolve) => {
      if (!alive(conn)) {
        resolve()
        return
      }
      let settled = false
      const done = () => {
        if (settled) return
        settled = true
        if (conn.timer !== null) {
          window.clearTimeout(conn.timer)
          conn.timer = null
        }
        conn.wake = null
        resolve()
      }
      conn.wake = done
      conn.timer = window.setTimeout(done, Math.max(0, ms))
    })
  }

  function stopConn(conn: Conn): void {
    conn.stopped = true
    try {
      conn.ac?.abort()
    } catch {
      /* ignore */
    }
    conn.ac = null
    conn.wake?.()
  }

  function abortCurrent(conn: Conn): void {
    try {
      conn.ac?.abort()
    } catch {
      /* ignore */
    }
  }

  function stopAllConnections(): void {
    for (const conn of [...connections.values()]) stopConn(conn)
    connections.clear()
  }

  function handleFatal(error: unknown): boolean {
    if (!isApiError(error)) return false
    if (error.status !== 401 && error.status !== 403 && error.status !== 404) return false
    stopAllConnections()
    if (error.status === 401) options.onAuthLost?.()
    else if (error.status === 403) {
      if (error.code === 'COURSE_DISABLED') options.onCourseDisabled?.()
      else options.onForbidden?.()
    } else options.onUnavailable?.()
    return true
  }

  function notifyDetail(detail: AttemptDetail): void {
    options.onDetailChange?.(detail)
  }

  function clearRecovering(rt: QaAttemptRuntime): void {
    if (rt.recovering || rt.recoveryText) {
      rt.recovering = false
      rt.recoveryText = null
    }
  }

  /* ------------------------------- Commit helpers ------------------------------ */

  function commitTerminal(detailInput: AttemptDetail): AttemptDetail {
    const detail = cleanTerminal(detailInput)
    const rt = ensureRuntime(detail.id)
    const wasAccessRevoked = rt.accessRevoked || rt.detail?.stopReason === 'ACCESS_REVOKED'
    rt.detail = detail
    rt.loading = false
    rt.loadError = null
    rt.loadErrorRequestId = ''
    rt.draft = ''
    rt.provisionalSources = []
    rt.recovering = false
    rt.recoveryText = null
    rt.recoveryExhausted = false
    rt.recoveryMode = null
    rt.stopping = false
    rt.stopError = null
    rt.recheckError = null
    rt.accessRevoked = detail.stopReason === 'ACCESS_REVOKED'
    const conn = connections.get(detail.id)
    if (conn) {
      stopConn(conn)
      connections.delete(detail.id)
    }
    options.onDetailChange?.(detail)
    options.onTerminal?.(detail)
    if (rt.accessRevoked && !wasAccessRevoked) options.onAccessRevoked?.(detail.id)
    return detail
  }

  function applyActiveDetail(detail: AttemptDetail): void {
    const rt = ensureRuntime(detail.id)
    rt.detail = detail
    rt.loading = false
    rt.loadError = null
    rt.loadErrorRequestId = ''
    rt.recheckError = null
    rt.accessRevoked = false
    options.onDetailChange?.(detail)
  }

  /* ---------------------------------- Streams --------------------------------- */

  function markHealthy(rt: QaAttemptRuntime): void {
    clearRecovering(rt)
  }

  function consumeEvent(event: SseEvent, seq: number, conn: Conn, onGap: () => void): 'ok' | 'gap' {
    const attemptId = conn.attemptId
    const rt = runtimes[attemptId]
    if (!rt || !rt.detail) return 'gap'
    if (event.attemptId && event.attemptId !== attemptId) return 'gap'
    if (!KNOWN_EVENTS.has(event.type)) return 'gap'
    const expected = rt.lastSeq + 1
    if (seq < expected) return 'ok' /* duplicate / stale: ignore without appending */
    if (seq > expected) return 'gap'

    const type = event.type

    if (type === 'attempt.accepted') {
      if (seq !== 1) return 'gap'
      if (typeof event.turnId !== 'string' || typeof event.sessionId !== 'string') return 'gap'
      rt.lastSeq = seq
      rt.detail = {
        ...rt.detail,
        turnId: event.turnId,
        sessionId: event.sessionId,
        requestId: typeof event.requestId === 'string' ? event.requestId : rt.detail.requestId,
      }
      markHealthy(rt)
      notifyDetail(rt.detail)
      return 'ok'
    }

    if (type === 'stage.changed') {
      const stage = event.stage
      if (stage !== 'RETRIEVING' && stage !== 'GENERATING' && stage !== 'VERIFYING') return 'gap'
      rt.lastSeq = seq
      rt.detail = {
        ...rt.detail,
        status: stage === 'RETRIEVING' ? 'RETRIEVING' : 'GENERATING',
        stage,
      }
      markHealthy(rt)
      notifyDetail(rt.detail)
      return 'ok'
    }

    if (type === 'answer.delta') {
      if (typeof event.text !== 'string') return 'gap'
      rt.lastSeq = seq
      rt.draft += event.text
      markHealthy(rt)
      return 'ok'
    }

    if (type === 'sources.provisional') {
      if (!Array.isArray(event.sources)) return 'gap'
      const parsed: QaProvisionalSource[] = []
      for (const raw of event.sources) {
        if (!raw || typeof raw !== 'object') return 'gap'
        const item = raw as Record<string, unknown>
        if (typeof item.refNo !== 'number' || !Number.isInteger(item.refNo) || item.refNo <= 0) return 'gap'
        if (typeof item.title !== 'string' || typeof item.locatorLabel !== 'string') return 'gap'
        if (typeof item.versionNo !== 'number') return 'gap'
        parsed.push({ refNo: item.refNo, title: item.title, versionNo: item.versionNo, locatorLabel: item.locatorLabel })
      }
      rt.lastSeq = seq
      for (const source of parsed) {
        if (!rt.provisionalSources.some((existing) => existing.refNo === source.refNo)) {
          rt.provisionalSources.push(source)
        }
      }
      markHealthy(rt)
      return 'ok'
    }

    /* Terminal events: completed / stopped / failed */
    if (type === 'attempt.completed' || type === 'attempt.stopped' || type === 'attempt.failed') {
      const raw = event.attempt as unknown
      if (!raw || typeof raw !== 'object') return 'gap'
      const candidate = raw as Partial<AttemptDetail> & Record<string, unknown>
      if (candidate.id && candidate.id !== attemptId) return 'gap'
      const expectedStatus = type === 'attempt.completed' ? 'COMPLETED' : type === 'attempt.stopped' ? 'STOPPED' : 'FAILED'

      // ACCESS_REVOKED may arrive as a minimal, content-free object.
      if (candidate.stopReason === 'ACCESS_REVOKED' && !candidate.visibility) {
        if (candidate.status && candidate.status !== 'STOPPED') return 'gap'
        rt.lastSeq = seq
        commitTerminal(minimalAccessRevoked(rt.detail, candidate as Record<string, unknown>))
        return 'ok'
      }

      if (!candidate.id || candidate.id !== attemptId) return 'gap'
      if (!candidate.status || candidate.status !== expectedStatus) return 'gap'
      if (!candidate.visibility || !candidate.acceptedAt || !candidate.stage) return 'gap'
      rt.lastSeq = seq
      commitTerminal(candidate as AttemptDetail)
      return 'ok'
    }

    return 'gap'
  }

  async function reconcile(conn: Conn): Promise<'active' | 'terminal' | 'fatal' | 'transient'> {
    try {
      const detail = await qaApi.getAttempt(conn.attemptId)
      if (!alive(conn)) return 'fatal'
      if (isTerminalStatus(detail.status)) {
        commitTerminal(detail)
        return 'terminal'
      }
      applyActiveDetail(detail)
      return 'active'
    } catch (error) {
      if (!alive(conn)) return 'fatal'
      if (handleFatal(error)) return 'fatal'
      return 'transient'
    }
  }

  async function runPoll(conn: Conn): Promise<void> {
    const attemptId = conn.attemptId
    let polls = 0
    let failures = 0
    try {
      while (alive(conn)) {
        const rt = runtimes[attemptId]
        if (!rt || !rt.detail || !isActiveStatus(rt.detail.status)) return
        rt.recoveryMode = 'poll'
        rt.recovering = true
        rt.recoveryText = POLL_TEXT
        if (polls > 0 || failures > 0) {
          await sleep(conn, failures > 0 ? Math.min(3000, POLL_INTERVAL + failures * 400) : POLL_INTERVAL)
          if (!alive(conn)) return
        }
        if (polls >= MAX_POLLS) {
          const cur = runtimes[attemptId]
          if (cur) {
            cur.recovering = false
            cur.recoveryExhausted = true
            cur.recoveryMode = 'poll'
            cur.recoveryText = '按已保存状态恢复超时，请稍后重新同步。'
          }
          return
        }
        polls += 1
        try {
          const detail = await qaApi.getAttempt(attemptId)
          if (!alive(conn)) return
          failures = 0
          if (isTerminalStatus(detail.status)) {
            commitTerminal(detail)
            return
          }
          applyActiveDetail(detail)
          const cur = runtimes[attemptId]
          if (cur) {
            cur.recovering = true
            cur.recoveryText = POLL_TEXT
            cur.recoveryMode = 'poll'
          }
        } catch (error) {
          if (!alive(conn)) return
          if (handleFatal(error)) return
          failures += 1
          const cur = runtimes[attemptId]
          if (cur) {
            cur.recovering = true
            cur.recoveryText = POLL_TEXT
            cur.recoveryMode = 'poll'
          }
          if (isApiError(error) && error.status === 429) {
            const wait = Math.min(30_000, Math.max(POLL_INTERVAL, (error.retryAfter ?? 2) * 1000))
            await sleep(conn, wait)
          }
        }
      }
    } finally {
      conn.ac = null
      if (connections.get(attemptId) === conn) connections.delete(attemptId)
    }
  }

  function failRecovery(rt: QaAttemptRuntime, message: string): void {
    rt.recovering = false
    rt.recoveryExhausted = true
    rt.recoveryMode = rt.recoveryMode ?? 'sse'
    rt.recoveryText = message
  }

  async function runSse(conn: Conn, startAfterSeq: number): Promise<void> {
    const attemptId = conn.attemptId
    let afterSeq = startAfterSeq
    let retries = 0
    try {
      while (alive(conn)) {
        const rt = runtimes[attemptId]
        if (!rt || !rt.detail || !isActiveStatus(rt.detail.status)) return
        rt.recoveryMode = 'sse'
        if (retries > 0) {
          rt.recovering = true
          rt.recoveryText = RECOVERING_TEXT
        }
        const ac = new AbortController()
        conn.ac = ac
        let gotValid = false
        let reset = false
        let gap = false
        let streamError: unknown = null
        const onGap = () => {
          gap = true
          abortCurrent(conn)
        }
        try {
          await streamAttempt(
            attemptId,
            {
              onEvent: (event, seq) => {
                if (!alive(conn) || ac.signal.aborted) return
                const result = consumeEvent(event, seq, conn, onGap)
                if (result === 'ok') gotValid = true
                else if (result === 'gap') onGap()
              },
              onReset: () => {
                if (!alive(conn)) return
                reset = true
                abortCurrent(conn)
              },
            },
            { afterSeq, signal: ac.signal },
          )
        } catch (error) {
          streamError = error
        }
        conn.ac = null
        if (!alive(conn)) return
        const cur = runtimes[attemptId]
        if (!cur) return

        if (reset) {
          await runPoll(conn)
          return
        }

        if (streamError && isApiError(streamError)) {
          if (streamError.status === 401 || streamError.status === 403 || streamError.status === 404) {
            handleFatal(streamError)
            return
          }
        }

        // Any valid event proves the stream is healthy: reset the backoff counter.
        if (gotValid) retries = 0
        cur.recovering = true
        cur.recoveryText = RECOVERING_TEXT

        // Always reconcile via GET before deciding to reconnect.
        const outcome = await reconcile(conn)
        if (!alive(conn)) return
        if (outcome === 'terminal' || outcome === 'fatal') return

        retries += 1
        if (retries > MAX_STREAM_RECONNECTS) {
          failRecovery(cur, '网络或服务连接仍不稳定，已暂停自动恢复。')
          return
        }
        let delay = backoffDelay(retries)
        if (streamError && isApiError(streamError) && streamError.status === 429) {
          const retryAfter = streamError.retryAfter ?? 1
          delay = Math.max(500, Math.min(30_000, Math.round(retryAfter * 1000 + Math.random() * 250)))
        }
        await sleep(conn, delay)
        if (!alive(conn)) return
        afterSeq = runtimes[attemptId]?.lastSeq ?? afterSeq
      }
    } finally {
      conn.ac = null
      if (connections.get(attemptId) === conn) connections.delete(attemptId)
    }
  }

  function launch(attemptId: string, mode: 'sse' | 'poll', afterSeq: number): void {
    if (disposed) return
    const old = connections.get(attemptId)
    if (old) stopConn(old)
    const conn: Conn = { attemptId, epoch, stopped: false, ac: null, timer: null, wake: null, mode }
    connections.set(attemptId, conn)
    if (mode === 'sse') void runSse(conn, afterSeq)
    else void runPoll(conn)
  }

  function startStreamFor(attemptId: string): void {
    if (disposed) return
    const rt = runtimes[attemptId]
    if (!rt || !rt.detail || !isActiveStatus(rt.detail.status)) return
    // After the bounded auto-recovery budget is spent, only an explicit "重新同步" may resume.
    if (rt.recoveryExhausted) return
    const existing = connections.get(attemptId)
    if (existing && !existing.stopped) return
    launch(attemptId, 'sse', rt.lastSeq)
  }

  /* ------------------------------- Public actions ------------------------------ */

  async function hydrateAttempt(attemptId: string): Promise<void> {
    if (disposed) return
    const snapshot = epoch
    const rt = ensureRuntime(attemptId)
    rt.loading = true
    rt.loadError = null
    rt.loadErrorRequestId = ''
    try {
      const detail = await qaApi.getAttempt(attemptId)
      if (!current(snapshot)) return
      if (isTerminalStatus(detail.status)) {
        commitTerminal(detail)
        return
      }
      applyActiveDetail(detail)
    } catch (error) {
      if (!current(snapshot)) return
      const cur = runtimes[attemptId]
      if (cur) cur.loading = false
      if (handleFatal(error)) return
      const cur2 = runtimes[attemptId]
      if (cur2) {
        cur2.loadError = errorMessage(error, '加载回答内容失败，请稍后重试。')
        cur2.loadErrorRequestId = isApiError(error) ? error.requestId : ''
      }
    }
  }

  async function recheckAttempt(attemptId: string): Promise<void> {
    if (disposed) return
    const snapshot = epoch
    const rt = ensureRuntime(attemptId)
    rt.recheckError = null
    try {
      const detail = await qaApi.getAttempt(attemptId)
      if (!current(snapshot)) return
      if (isTerminalStatus(detail.status)) {
        commitTerminal(detail)
        return
      }
      applyActiveDetail(detail)
      const cur = runtimes[attemptId]
      if (!cur || connections.get(attemptId)) return
      if (cur.recoveryMode === 'poll') launch(attemptId, 'poll', cur.lastSeq)
      else startStreamFor(attemptId)
    } catch (error) {
      if (!current(snapshot)) return
      if (handleFatal(error)) return
      const cur = runtimes[attemptId]
      if (cur) cur.recheckError = describeError(error, '重新核对失败，请稍后重试。').message
    }
  }

  function beginAccepted(accepted: AttemptAccepted): void {
    if (disposed) return
    const rt = ensureRuntime(accepted.attemptId)
    rt.detail = detailFromAccepted(accepted)
    rt.loading = false
    rt.loadError = null
    rt.loadErrorRequestId = ''
    rt.draft = ''
    rt.provisionalSources = []
    rt.recovering = false
    rt.recoveryText = null
    rt.recoveryMode = null
    rt.recoveryExhausted = false
    rt.stopping = false
    rt.stopError = null
    rt.accessRevoked = false
    rt.recheckError = null
    rt.lastSeq = 0
    rt.retrying = false
    rt.retryError = null
    rt.retryBlocked = false
    const existing = connections.get(accepted.attemptId)
    if (existing) {
      stopConn(existing)
      connections.delete(accepted.attemptId)
    }
    notifyDetail(rt.detail)
    startStreamFor(accepted.attemptId)
  }

  async function stopAttempt(attemptId: string): Promise<void> {
    const rt = runtimes[attemptId]
    if (!rt || rt.stopping || disposed) return
    const snapshot = epoch
    rt.stopping = true
    rt.stopError = null
    try {
      const detail = await qaApi.stop(attemptId)
      if (!current(snapshot)) return
      const cur = runtimes[attemptId]
      if (!cur) return
      cur.stopping = false
      if (isTerminalStatus(detail.status)) {
        commitTerminal(detail)
        return
      }
      // Defensive: an unexpected active response must not fake STOPPED. Keep waiting.
      applyActiveDetail(detail)
      if (!connections.get(attemptId)) startStreamFor(attemptId)
      await recheckAttempt(attemptId)
    } catch (error) {
      if (!current(snapshot)) return
      const cur = runtimes[attemptId]
      if (!cur) return
      cur.stopping = false
      // A terminal event may have won the race; never overwrite it with a stop-request error.
      if (cur.detail && isTerminalStatus(cur.detail.status)) return
      if (handleFatal(error)) return
      cur.stopError = describeError(error, '停止请求未确认，正在与服务端核对。')
      await recheckAttempt(attemptId)
    }
  }

  async function resumeAttempt(attemptId: string): Promise<void> {
    if (disposed || connections.get(attemptId)) return
    const rt = runtimes[attemptId]
    if (!rt || !rt.detail || isTerminalStatus(rt.detail.status)) return
    const snapshot = epoch
    rt.recoveryExhausted = false
    rt.recovering = true
    rt.recoveryText = RECOVERING_TEXT
    rt.recheckError = null
    try {
      const detail = await qaApi.getAttempt(attemptId)
      if (!current(snapshot)) return
      if (isTerminalStatus(detail.status)) {
        commitTerminal(detail)
        return
      }
      applyActiveDetail(detail)
      const cur = runtimes[attemptId]
      if (!cur) return
      cur.recovering = true
      cur.recoveryText = cur.recoveryMode === 'poll' ? POLL_TEXT : RECOVERING_TEXT
      launch(attemptId, cur.recoveryMode === 'poll' ? 'poll' : 'sse', cur.lastSeq)
    } catch (error) {
      if (!current(snapshot)) return
      if (handleFatal(error)) return
      const cur = runtimes[attemptId]
      if (cur) {
        cur.recovering = false
        cur.recoveryExhausted = true
        cur.recoveryMode = cur.recoveryMode ?? 'sse'
        cur.recoveryText = '仍无法连接服务，请稍后再试。'
      }
    }
  }

  /** G12 returned 410: drop the body immediately, then let the page re-GET the attempt. */
  function markSourceExpired(attemptId: string, code: string): void {
    const rt = runtimes[attemptId]
    if (!rt?.detail) return
    const hiddenReason: HiddenReason = code === 'CITATION_SOURCE_DELETED' ? 'SOURCE_DELETED' : 'SOURCE_WITHDRAWN'
    const hidden: AttemptDetail = {
      ...rt.detail,
      visibility: 'HIDDEN',
      hiddenReason,
      resultType: null,
      failure: null,
      stopReason: null,
      answer: null,
      draft: null,
      retryable: false,
    }
    commitTerminal(hidden)
  }

  /** Calibration saw a HIDDEN summary: clear the visible body before the confirming GET. */
  function applyHiddenSummary(summary: AttemptSummary): void {
    const rt = runtimes[summary.id]
    if (!rt?.detail) return
    const prev = rt.detail
    const reason: HiddenReason =
      isHiddenReasonStop(summary.stopReason) || summary.hiddenReason
        ? summary.hiddenReason || (summary.stopReason === 'SOURCE_DELETED' ? 'SOURCE_DELETED' : 'SOURCE_WITHDRAWN')
        : 'SOURCE_WITHDRAWN'
    commitTerminal({
      ...prev,
      id: summary.id,
      status: summary.status,
      stage: summary.stage,
      visibility: 'HIDDEN',
      hiddenReason: reason,
      resultType: null,
      failure: null,
      stopReason: null,
      answer: null,
      draft: null,
      retryable: !!summary.retryable,
      acceptedAt: summary.acceptedAt,
      completedAt: summary.completedAt ?? prev.completedAt,
      updatedAt: summary.updatedAt,
    })
  }

  function isStreaming(attemptId: string): boolean {
    const conn = connections.get(attemptId)
    return !!conn && !conn.stopped
  }

  function cancelAll(): void {
    epoch += 1
    stopAllConnections()
    for (const key of Object.keys(runtimes)) delete runtimes[key]
  }

  function dispose(): void {
    if (disposed) return
    disposed = true
    epoch += 1
    stopAllConnections()
    for (const key of Object.keys(runtimes)) delete runtimes[key]
  }

  return {
    runtimes,
    runtimeOf,
    hydrateAttempt,
    recheckAttempt,
    startStreamFor,
    beginAccepted,
    stopAttempt,
    resumeAttempt,
    markSourceExpired,
    applyHiddenSummary,
    isStreaming,
    cancelAll,
    dispose,
  }
}

export type QaAttemptController = ReturnType<typeof useQaAttemptController>
