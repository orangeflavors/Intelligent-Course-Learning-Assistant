import { isApiError } from '@/api'

/** A stable, UI-friendly view of an API/network failure. Never contains raw response bodies. */
export interface TeacherFieldError {
  field: string
  code: string
  message: string
}

export interface TeacherErrorInfo {
  status: number
  code: string
  message: string
  requestId: string
  retryable: boolean
  retryAfter: number | null
  fields: TeacherFieldError[]
  details: Record<string, unknown> | null
}

const FALLBACK_MESSAGE = '操作没有成功，请稍后重试。'

const ERROR_TITLES: Record<string, string> = {
  FILE_TOO_LARGE: '文件超过大小上限',
  FILE_TYPE_UNSUPPORTED: '不支持的文件类型',
  FILE_FORMAT_MISMATCH: '文件格式不匹配',
  FILE_ENCRYPTED: '文件已加密',
  FILE_EMPTY: '文件内容为空',
  FILE_CORRUPTED: '文件已损坏',
  FILE_PAGE_LIMIT_EXCEEDED: '页数或幻灯片数超过上限',
  FILE_CONTENT_TOO_LARGE: '可提取文本超过上限',
  FILE_DECODE_FAILED: '文本解码失败',
  MATERIAL_TITLE_EXISTS: '资料标题已存在',
  DUPLICATE_CONTENT: '检测到重复内容',
  DRAFT_VERSION_EXISTS: '已有未完成的草稿版本',
  MATERIAL_WITHDRAWN: '资料已撤回',
  MATERIAL_NOT_WITHDRAWABLE: '当前状态不可撤回',
  MATERIAL_NOT_RESTORABLE: '当前状态不可恢复',
  MATERIAL_STATE_CONFLICT: '资料状态已变化',
  MATERIAL_NOT_FOUND: '资料不存在或不可访问',
  VERSION_STATE_CONFLICT: '版本状态已变化',
  VERSION_NOT_DELETABLE: '当前版本不可删除',
  VERSION_NOT_RETRYABLE: '当前版本不可重试',
  VERSION_NOT_FOUND: '版本不存在或不可访问',
  TASK_NOT_RETRYABLE: '当前任务不可重试',
  TASK_NOT_FOUND: '任务不存在或不可访问',
  STALE_PREVIEW: '预览已过期',
  WARNINGS_NOT_ACKNOWLEDGED: '尚未确认解析警告',
  KB_NOT_EMPTY: '知识库中仍有资料',
  KB_NAME_CONFLICT: '知识库名称冲突',
  KB_NOT_FOUND: '知识库不存在或不可访问',
  INVITE_CONFLICT: '邀请码生成冲突',
  CANNOT_REMOVE_COURSE_TEACHER: '不能移除授课教师',
  COURSE_MEMBER_NOT_FOUND: '学生不在当前课程中',
  AUDIT_QUERY_RANGE_INVALID: '审计查询时间范围无效',
  RATE_LIMITED: '操作过于频繁',
  IDEMPOTENCY_IN_PROGRESS: '请求正在处理中',
  IDEMPOTENCY_KEY_REUSED: '提交标识已失效',
  CONFIRMATION_REQUIRED: '缺少删除确认信息',
  COURSE_DISABLED: '课程已停用',
  FORBIDDEN: '当前账号无权执行该操作',
  RESOURCE_NOT_FOUND: '内容不存在或不可访问',
  SERVICE_UNAVAILABLE: '服务暂时不可用',
  INTERNAL_ERROR: '服务内部错误',
  NETWORK_ERROR: '无法连接服务',
  TIMEOUT: '请求超时',
  VALIDATION_FAILED: '填写内容未通过校验',
}

function parseFields(details: Record<string, unknown> | null): TeacherFieldError[] {
  if (!details) return []
  const raw = details.fields
  if (!Array.isArray(raw)) return []
  const out: TeacherFieldError[] = []
  for (const item of raw) {
    if (!item || typeof item !== 'object') continue
    const rec = item as Record<string, unknown>
    const field = typeof rec.field === 'string' ? rec.field : ''
    if (!field) continue
    out.push({
      field,
      code: typeof rec.code === 'string' ? rec.code : '',
      message: typeof rec.message === 'string' && rec.message ? rec.message : '该字段填写有误，请检查后重试。',
    })
  }
  return out
}

/** Normalise anything thrown by the request layer into a safe display model. */
export function teacherErrorInfo(error: unknown, fallback = FALLBACK_MESSAGE): TeacherErrorInfo {
  if (isApiError(error)) {
    return {
      status: error.status || 0,
      code: error.code || 'UNKNOWN_ERROR',
      message: error.message || fallback,
      requestId: error.requestId || '',
      retryable: Boolean(error.retryable),
      retryAfter: error.retryAfter ?? null,
      fields: parseFields(error.details),
      details: error.details ?? null,
    }
  }
  if (error instanceof Error && error.message) {
    return {
      status: 0,
      code: 'UNKNOWN_ERROR',
      message: error.message,
      requestId: '',
      retryable: false,
      retryAfter: null,
      fields: [],
      details: null,
    }
  }
  return {
    status: 0,
    code: 'UNKNOWN_ERROR',
    message: fallback,
    requestId: '',
    retryable: false,
    retryAfter: null,
    fields: [],
    details: null,
  }
}

export function teacherErrorHeading(info: TeacherErrorInfo | null | undefined, fallback = '操作没有成功'): string {
  if (!info) return fallback
  return ERROR_TITLES[info.code] || fallback
}

/** Readable server message, with a small safe augmentation for rate limits. */
export function teacherErrorText(info: TeacherErrorInfo | null | undefined): string {
  if (!info) return ''
  const base = info.message || FALLBACK_MESSAGE
  if (info.code === 'RATE_LIMITED' && info.retryAfter && info.retryAfter > 0 && !base.includes('秒')) {
    return `${base} 请在约 ${info.retryAfter} 秒后重试。`
  }
  return base
}

/** One-line toast text: safe message plus the request id when the server supplied one. */
export function teacherToastText(error: unknown, fallback = FALLBACK_MESSAGE): string {
  const info = teacherErrorInfo(error, fallback)
  const base = teacherErrorText(info)
  return info.requestId ? `${base}（请求号 ${info.requestId}）` : base
}

export function fieldErrorOf(info: TeacherErrorInfo | null | undefined, field: string): string | null {
  if (!info) return null
  const found = info.fields.find((item) => item.field === field)
  return found ? found.message : null
}

export function hasFieldErrors(info: TeacherErrorInfo | null | undefined): boolean {
  return Boolean(info && info.fields.length > 0)
}

export function detailValue(info: TeacherErrorInfo | null | undefined, key: string): unknown {
  if (!info?.details) return undefined
  return info.details[key]
}

export function detailText(info: TeacherErrorInfo | null | undefined, key: string): string {
  const value = detailValue(info, key)
  if (typeof value === 'string') return value
  if (typeof value === 'number' || typeof value === 'boolean') return String(value)
  return ''
}

/** Network / timeout / temporary server failures — the same form payload may be safely retried. */
export function isTransientError(info: TeacherErrorInfo | null | undefined): boolean {
  if (!info) return false
  if (info.status === 0) return true
  return ['SERVICE_UNAVAILABLE', 'INTERNAL_ERROR', 'TIMEOUT', 'NETWORK_ERROR'].includes(info.code) || info.status >= 500
}

/** State conflicts that mean the page should re-read authoritative data. */
export const MATERIAL_CONFLICT_CODES = [
  'MATERIAL_NOT_WITHDRAWABLE',
  'MATERIAL_NOT_RESTORABLE',
  'MATERIAL_STATE_CONFLICT',
  'MATERIAL_WITHDRAWN',
  'MATERIAL_NOT_FOUND',
  'VERSION_STATE_CONFLICT',
  'VERSION_NOT_DELETABLE',
  'VERSION_NOT_RETRYABLE',
  'TASK_NOT_RETRYABLE',
  'STALE_PREVIEW',
  'VERSION_NOT_FOUND',
]

export function isMaterialConflict(info: TeacherErrorInfo | null | undefined): boolean {
  return Boolean(info && MATERIAL_CONFLICT_CODES.includes(info.code))
}

export function isCourseAccessError(info: TeacherErrorInfo | null | undefined): boolean {
  if (!info) return false
  return info.code === 'COURSE_DISABLED' || info.code === 'FORBIDDEN' || info.code === 'COURSE_NOT_FOUND'
}
