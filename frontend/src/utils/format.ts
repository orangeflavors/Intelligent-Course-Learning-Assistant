import type { AttemptStage, AttemptStatus, FileType, MaterialStatus, PlatformRole, ResultType, TaskStage, TaskStatus, VersionStatus } from '@/types'

export function formatDateTime(iso?: string | null): string {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return '—'
  const now = new Date()
  const sameYear = d.getFullYear() === now.getFullYear()
  const date = `${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
  const time = `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
  return sameYear ? `${date} ${time}` : `${d.getFullYear()}-${date} ${time}`
}

export function formatDate(iso?: string | null): string {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return '—'
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}

export function formatFullDateTime(iso?: string | null): string {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return '—'
  return d.toLocaleString('zh-CN', { year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit' })
}

export function timeAgo(iso?: string | null): string {
  if (!iso) return ''
  const t = new Date(iso).getTime()
  if (Number.isNaN(t)) return ''
  const diff = Date.now() - t
  if (diff < 60_000) return '刚刚'
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)} 分钟前`
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)} 小时前`
  if (diff < 7 * 86_400_000) return `${Math.floor(diff / 86_400_000)} 天前`
  return formatDate(iso)
}

export function formatBytes(bytes?: number | null): string {
  if (bytes == null) return '—'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
}

export function formatDuration(ms?: number | null): string {
  if (ms == null) return '—'
  if (ms < 1000) return `${ms} ms`
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)} s`
  return `${Math.floor(ms / 60_000)} 分 ${Math.round((ms % 60_000) / 1000)} 秒`
}

export const roleLabel: Record<PlatformRole, string> = { STUDENT: '学生', TEACHER: '教师', ADMIN: '管理员' }
export const memberRoleLabel: Record<string, string> = { STUDENT: '学生', TEACHER: '授课教师' }

export const materialStatusMeta: Record<MaterialStatus, { label: string; tone: string }> = {
  UNPUBLISHED: { label: '未发布', tone: 'neutral' },
  PUBLISHED: { label: '已发布', tone: 'success' },
  WITHDRAWN: { label: '已撤回', tone: 'warning' },
  DELETED: { label: '已删除', tone: 'danger' },
}

export const versionStatusMeta: Record<VersionStatus, { label: string; tone: string }> = {
  PENDING: { label: '待处理', tone: 'neutral' },
  PROCESSING: { label: '处理中', tone: 'info' },
  FAILED: { label: '处理失败', tone: 'danger' },
  PENDING_PUBLISH: { label: '待发布', tone: 'warning' },
  PUBLISHED: { label: '已发布', tone: 'success' },
  SUPERSEDED: { label: '已替代', tone: 'neutral' },
  CANCELLED: { label: '已取消', tone: 'neutral' },
}

export const taskStatusMeta: Record<TaskStatus, { label: string; tone: string }> = {
  QUEUED: { label: '排队中', tone: 'neutral' },
  RUNNING: { label: '处理中', tone: 'info' },
  SUCCEEDED: { label: '已完成', tone: 'success' },
  FAILED: { label: '失败', tone: 'danger' },
  CANCELLED: { label: '已取消', tone: 'neutral' },
}

export const taskStageLabel: Record<TaskStage, string> = {
  QUEUED: '排队',
  PARSING: '解析与分段',
  EMBEDDING: '向量化',
  INDEXING: '建索引',
  DONE: '完成',
}

export const attemptStatusMeta: Record<AttemptStatus, { label: string; tone: string }> = {
  ACCEPTED: { label: '已接收', tone: 'info' },
  RETRIEVING: { label: '检索中', tone: 'info' },
  GENERATING: { label: '生成中', tone: 'info' },
  COMPLETED: { label: '已完成', tone: 'success' },
  STOPPED: { label: '已停止', tone: 'warning' },
  FAILED: { label: '失败', tone: 'danger' },
}

export const attemptStageLabel: Record<AttemptStage, string> = {
  QUEUED: '等待处理',
  RETRIEVING: '检索课程资料',
  GENERATING: '生成回答',
  VERIFYING: '核验引用',
  DONE: '完成',
}

export const resultTypeMeta: Record<ResultType, { label: string; tone: string; hint: string }> = {
  GROUNDED: { label: '有据回答', tone: 'success', hint: '回答中的要点均有课程资料支持。' },
  PARTIALLY_GROUNDED: { label: '部分有据', tone: 'warning', hint: '仅回答资料能够支持的部分，其余列为缺口。' },
  INSUFFICIENT_EVIDENCE: { label: '证据不足', tone: 'neutral', hint: '当前课程资料不足以回答这个问题。' },
  NEEDS_CLARIFICATION: { label: '需要补充条件', tone: 'info', hint: '请补充必要信息后再提问。' },
  CONFLICTING_SOURCES: { label: '来源存在冲突', tone: 'warning', hint: '不同资料记载不一致，请以教师确认的版本为准。' },
}

export const stopReasonLabel: Record<string, string> = {
  USER_STOPPED: '已停止生成',
  SOURCE_WITHDRAWN: '依据资料已撤回',
  SOURCE_DELETED: '依据资料已删除',
  ACCESS_REVOKED: '课程访问权限已变更',
}

export const failureCodeLabel: Record<string, string> = {
  TIMEOUT: '生成超时',
  RETRIEVAL_SERVICE_UNAVAILABLE: '检索服务暂时不可用',
  MODEL_SERVICE_UNAVAILABLE: '生成服务暂时不可用',
  VERIFICATION_SERVICE_UNAVAILABLE: '引用核验服务暂时不可用',
  CITATION_VALIDATION_FAILED: '引用校验未通过',
  INDEX_INCONSISTENT: '检索索引不一致',
  INTERNAL_ERROR: '服务内部错误',
  NO_EXTRACTABLE_TEXT: '未能提取有效文本',
  FILE_DECODE_FAILED: '文件解码失败',
  DOCUMENT_PARSE_FAILED: '文档解析失败',
  FILE_ENCRYPTED: '文件已加密',
  FILE_EMPTY: '文件为空',
  FILE_CORRUPTED: '文件损坏',
  FILE_FORMAT_MISMATCH: '文件实际格式与扩展名不符',
  FILE_PAGE_LIMIT_EXCEEDED: '页数或幻灯片数超过上限',
  FILE_CONTENT_TOO_LARGE: '文本内容超过上限',
  FILE_TOO_LARGE: '文件超过大小上限',
  FILE_TYPE_UNSUPPORTED: '不支持的文件类型',
}

export const fileTypeLabel: Record<FileType, string> = {
  PDF: 'PDF',
  DOCX: 'Word',
  PPTX: 'PPT',
  TXT: 'TXT',
  MARKDOWN: 'Markdown',
}

export const auditActionLabel: Record<string, string> = {
  AUTH_REGISTERED: '注册账号',
  AUTH_LOGIN_SUCCEEDED: '登录成功',
  AUTH_LOGIN_FAILED: '登录失败',
  AUTH_LOGOUT: '退出登录',
  AUTH_PASSWORD_CHANGED: '修改密码',
  AUTH_PASSWORD_RESET: '重置密码',
  AUTH_SESSION_REVOKED: '撤销登录会话',
  USER_CREATED: '创建账号',
  USER_DISABLED: '停用账号',
  USER_ENABLED: '恢复账号',
  COURSE_CREATED: '创建课程',
  COURSE_UPDATED: '修改课程',
  COURSE_DISABLED: '停用课程',
  COURSE_ENABLED: '恢复课程',
  INVITE_ROTATED: '重置邀请码',
  INVITE_REDEEMED: '邀请码加入课程',
  MEMBER_REMOVED: '移除课程成员',
  KB_CREATED: '创建知识库',
  KB_UPDATED: '修改知识库',
  KB_DELETED: '删除知识库',
  MATERIAL_UPLOADED: '上传资料',
  MATERIAL_VERSION_UPLOADED: '上传修订版',
  MATERIAL_RENAMED: '重命名资料',
  VERSION_PREVIEWED: '预览版本',
  VERSION_PUBLISHED: '发布版本',
  VERSION_RETRY_REQUESTED: '重试入库任务',
  VERSION_DELETED: '删除版本',
  MATERIAL_WITHDRAWN: '撤回资料',
  MATERIAL_RESTORED: '恢复资料',
  MATERIAL_DELETED: '删除资料',
  TASK_SUCCEEDED: '入库任务成功',
  TASK_FAILED: '入库任务失败',
  AUTHZ_DENIED: '越权访问被拒绝',
  QA_SESSION_DELETED: '删除问答会话',
}

export function fileExtOf(name: string): string {
  const idx = name.lastIndexOf('.')
  return idx >= 0 ? name.slice(idx + 1).toLowerCase() : ''
}

export function initials(name?: string | null): string {
  const n = (name || '').trim()
  if (!n) return '?'
  return n.slice(0, 1)
}

export function greetingByHour(): string {
  const h = new Date().getHours()
  if (h < 6) return '夜深了'
  if (h < 11) return '早上好'
  if (h < 14) return '中午好'
  if (h < 18) return '下午好'
  return '晚上好'
}
