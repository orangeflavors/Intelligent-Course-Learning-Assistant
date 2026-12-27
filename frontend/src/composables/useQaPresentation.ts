/**
 * Pure presentation helpers for the QA home / session pages.
 * Kept free of component state so the same wording and state interpretation is
 * shared by the history list, the thread, and the attempt controller.
 */
import type {
  AttemptAccepted,
  AttemptDetail,
  AttemptStage,
  AttemptStatus,
  AttemptSummary,
  HiddenReason,
  QaSessionListItem,
  ResultType,
  StopReason,
} from '@/types'
import { attemptStatusMeta, failureCodeLabel, resultTypeMeta } from '@/utils/format'

export type Tone = 'success' | 'warning' | 'danger' | 'info' | 'violet' | 'neutral'

/** Payload emitted when G12 answers 410: the owning answer must be cleared immediately. */
export interface CitationExpiredPayload {
  code: string
  message: string
  requestId: string
  citationId: string | null
}

export const ACTIVE_STAGE_STEPS = ['已接收', '检索课程资料', '生成回答', '引用核验中'] as const

export function isActiveStatus(status?: AttemptStatus | string | null): boolean {
  return status === 'ACCEPTED' || status === 'RETRIEVING' || status === 'GENERATING'
}

export function isTerminalStatus(status?: AttemptStatus | string | null): boolean {
  return status === 'COMPLETED' || status === 'STOPPED' || status === 'FAILED'
}

export function isHiddenReasonStop(reason?: StopReason | string | null): boolean {
  return reason === 'SOURCE_WITHDRAWN' || reason === 'SOURCE_DELETED'
}

/** A hidden answer must never render its body, draft, failure or citations. */
export function isHiddenDetail(detail?: Pick<AttemptDetail, 'visibility' | 'stopReason'> | null): boolean {
  if (!detail) return false
  return detail.visibility === 'HIDDEN' || isHiddenReasonStop(detail.stopReason)
}

export function isHiddenSummary(summary?: Pick<AttemptSummary, 'visibility' | 'stopReason'> | null): boolean {
  if (!summary) return false
  return summary.visibility === 'HIDDEN' || isHiddenReasonStop(summary.stopReason)
}

export function isAccessRevoked(detail?: Pick<AttemptDetail, 'stopReason'> | null): boolean {
  return detail?.stopReason === 'ACCESS_REVOKED'
}

function asTone(tone: string | undefined): Tone {
  if (tone === 'success' || tone === 'warning' || tone === 'danger' || tone === 'info' || tone === 'violet' || tone === 'neutral') {
    return tone
  }
  return 'neutral'
}

/* ------------------------------- Stage display ------------------------------ */

export interface StageView {
  /** Exact stage wording required by the design: 已接收 / 检索课程资料 / 生成回答 / 引用核验中. */
  label: string
  /** Index in ACTIVE_STAGE_STEPS, or 4 once completed. */
  step: number
  hint: string
  thinking: string
}

export function attemptStageView(status?: AttemptStatus | string | null, stage?: AttemptStage | string | null): StageView {
  if (status === 'ACCEPTED' || (status !== 'RETRIEVING' && status !== 'GENERATING' && stage === 'QUEUED')) {
    return { label: '已接收', step: 0, hint: '问题已受理，正在等待开始处理。', thinking: '问题已受理，正在准备检索…' }
  }
  if (status === 'RETRIEVING' || stage === 'RETRIEVING') {
    return { label: '检索课程资料', step: 1, hint: '正在当前生效版本中检索并核对证据。', thinking: '正在检索课程资料…' }
  }
  if (stage === 'VERIFYING') {
    return { label: '引用核验中', step: 3, hint: '回答已生成，正在核验引用与结论是否一致。', thinking: '正在核验引用…' }
  }
  if (status === 'GENERATING' || stage === 'GENERATING') {
    return { label: '生成回答', step: 2, hint: '正在基于检索到的课程资料生成回答。', thinking: '正在生成回答…' }
  }
  if (status === 'COMPLETED') {
    return { label: '已完成', step: 4, hint: '', thinking: '' }
  }
  if (status === 'STOPPED') {
    return { label: '已停止', step: 0, hint: '', thinking: '' }
  }
  if (status === 'FAILED') {
    return { label: '生成失败', step: 0, hint: '', thinking: '' }
  }
  return { label: '处理中', step: 0, hint: '正在处理你的问题。', thinking: '正在处理…' }
}

/* -------------------------------- Result copy ------------------------------- */

export function resultTypeHint(type?: ResultType | null): string {
  return type ? resultTypeMeta[type]?.hint || '' : ''
}

export function failureHeadline(code?: string | null): string {
  if (code === 'CITATION_VALIDATION_FAILED') return '引用校验未通过'
  return '未能生成可核验的回答（服务异常）'
}

export function failureLabelOf(code?: string | null): string {
  if (!code) return '生成失败'
  return failureCodeLabel[code] || '生成未完成'
}

export function hiddenReasonTitle(reason?: HiddenReason | null): string {
  if (reason === 'SOURCE_DELETED') return '该回答的依据资料已删除，内容已隐藏'
  return '该回答的依据资料已撤回，内容已隐藏'
}

/** Whether the backend markdown already carries the visible AI-generated declaration. */
const AI_DECLARATION_RE = /AI\s*依据课程资料生成|请核对引用原文|不构成教师正式答复|AI\s*生成内容/
export function hasAiDeclaration(markdown?: string | null): boolean {
  return !!markdown && AI_DECLARATION_RE.test(markdown)
}

/* ------------------------------- Attempt objects ---------------------------- */

export function summaryFromDetail(detail: AttemptDetail): AttemptSummary {
  return {
    id: detail.id,
    attemptNo: detail.attemptNo,
    status: detail.status,
    stage: detail.stage,
    resultType: detail.resultType ?? null,
    stopReason: detail.stopReason ?? null,
    failureCode: detail.failure?.code ?? null,
    retryable: !!detail.retryable,
    visibility: detail.visibility,
    hiddenReason: detail.hiddenReason ?? null,
    acceptedAt: detail.acceptedAt,
    completedAt: detail.completedAt ?? null,
    updatedAt: detail.updatedAt,
  }
}

export function summaryFromAccepted(accepted: AttemptAccepted): AttemptSummary {
  return {
    id: accepted.attemptId,
    attemptNo: accepted.attemptNo,
    status: accepted.status,
    stage: accepted.stage,
    resultType: null,
    stopReason: null,
    failureCode: null,
    retryable: false,
    visibility: 'VISIBLE',
    hiddenReason: null,
    acceptedAt: accepted.acceptedAt,
    completedAt: null,
    updatedAt: accepted.acceptedAt,
  }
}

/** Local placeholder for the 202 accepted snapshot; GET / SSE terminal replaces it. */
export function detailFromAccepted(accepted: AttemptAccepted): AttemptDetail {
  return {
    id: accepted.attemptId,
    sessionId: accepted.sessionId,
    turnId: accepted.turnId,
    attemptNo: accepted.attemptNo,
    requestId: accepted.requestId,
    status: accepted.status,
    stage: accepted.stage,
    acceptedAt: accepted.acceptedAt,
    startedAt: null,
    firstTokenAt: null,
    completedAt: null,
    updatedAt: accepted.acceptedAt,
    visibility: 'VISIBLE',
    hiddenReason: null,
    resultType: null,
    failure: null,
    stopReason: null,
    retryable: false,
    retryOfAttemptId: accepted.retryOfAttemptId ?? null,
    answer: null,
    draft: null,
  }
}

/** Deterministic implementation of the server's AUTO title rule (24 code points + …). */
export function autoTitleForQuestion(question: string): string {
  const normalized = question.trim().replace(/\s+/g, ' ')
  const chars = Array.from(normalized)
  return chars.length > 24 ? `${chars.slice(0, 24).join('')}…` : normalized
}

/* --------------------------------- History ---------------------------------- */

export interface SessionStatusView {
  label: string
  tone: Tone
  pulsing: boolean
}

export function sessionListStatus(item: QaSessionListItem): SessionStatusView {
  if (item.activeAttempt) return { label: '回答进行中', tone: 'info', pulsing: true }
  const latest = item.lastTurn?.latestAttempt
  if (!latest) return { label: '新会话', tone: 'neutral', pulsing: false }
  if (isHiddenSummary(latest)) return { label: '内容已隐藏', tone: 'neutral', pulsing: false }
  if (latest.status === 'COMPLETED') {
    const meta = latest.resultType ? resultTypeMeta[latest.resultType] : null
    return { label: meta?.label || '已完成', tone: meta ? asTone(meta.tone) : 'success', pulsing: false }
  }
  if (latest.status === 'FAILED') return { label: '生成失败', tone: 'danger', pulsing: false }
  if (latest.status === 'STOPPED') return { label: '已停止', tone: 'warning', pulsing: false }
  if (isActiveStatus(latest.status)) return { label: '回答进行中', tone: 'info', pulsing: true }
  return { label: '已完成', tone: 'neutral', pulsing: false }
}

/** Compact label for an attempt inside "查看尝试记录". */
export function attemptSummaryLabel(summary: AttemptSummary): string {
  if (isHiddenSummary(summary)) return '已隐藏'
  if (summary.status === 'COMPLETED') {
    return summary.resultType ? resultTypeMeta[summary.resultType]?.label || '已完成' : '已完成'
  }
  if (summary.status === 'FAILED') return summary.failureCode ? failureLabelOf(summary.failureCode) : '生成失败'
  if (summary.status === 'STOPPED') {
    if (summary.stopReason === 'ACCESS_REVOKED') return '访问权限已变更'
    if (summary.stopReason === 'SOURCE_WITHDRAWN') return '依据资料已撤回'
    if (summary.stopReason === 'SOURCE_DELETED') return '依据资料已删除'
    return '已停止'
  }
  return attemptStatusMeta[summary.status]?.label || '处理中'
}

export function attemptSummaryTone(summary: AttemptSummary): Tone {
  if (isHiddenSummary(summary)) return 'neutral'
  if (summary.status === 'COMPLETED') {
    if (summary.resultType) return asTone(resultTypeMeta[summary.resultType]?.tone)
    return 'success'
  }
  if (summary.status === 'FAILED') return 'danger'
  if (summary.status === 'STOPPED') return 'warning'
  if (isActiveStatus(summary.status)) return 'info'
  return 'neutral'
}

/* ---------------------------------- Misc ------------------------------------ */

export async function copyText(text: string): Promise<boolean> {
  if (!text) return false
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
      return true
    }
  } catch {
    // Fall through to the legacy copy path (clipboard may be blocked on non-secure origins).
  }
  try {
    const area = document.createElement('textarea')
    area.value = text
    area.setAttribute('readonly', '')
    area.style.position = 'fixed'
    area.style.top = '-1000px'
    area.style.opacity = '0'
    document.body.appendChild(area)
    area.select()
    const ok = document.execCommand('copy')
    document.body.removeChild(area)
    return ok
  } catch {
    return false
  }
}
