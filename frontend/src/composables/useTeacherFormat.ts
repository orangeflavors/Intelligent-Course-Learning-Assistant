import type { AuditEvent, TaskStage, Warning } from '@/types'

export function codePointLength(value: string): number {
  return Array.from(value || '').length
}

export function shortId(value?: string | null, length = 10): string {
  if (!value) return '—'
  return value.length > length ? `${value.slice(0, length)}…` : value
}

/* ------------------------------- Upload warnings ------------------------------ */

export const warningCodeLabel: Record<string, string> = {
  IMAGE_TEXT_NOT_EXTRACTED: '图片中的文字未被提取',
  FORMULA_NOT_EXTRACTED: '公式内容未被提取',
  EMBEDDED_OBJECT_SKIPPED: '嵌入对象已跳过',
  HIDDEN_SLIDE_SKIPPED: '隐藏幻灯片已跳过',
  SPEAKER_NOTES_EXCLUDED: '演讲者备注未纳入',
  EMPTY_PAGE_OR_SLIDE: '空白页或幻灯片',
  PARTIAL_EXTRACTION: '部分内容未完整提取',
}

export function warningLabel(code: string): string {
  return warningCodeLabel[code] || '解析提示'
}

export function warningLocation(warning: Warning): string {
  if (warning.locatorLabel) return warning.locatorLabel
  const locator = warning.locator
  if (!locator) return ''
  if (locator.pageStart != null) {
    return locator.pageEnd != null && locator.pageEnd !== locator.pageStart
      ? `第 ${locator.pageStart}–${locator.pageEnd} 页`
      : `第 ${locator.pageStart} 页`
  }
  if (locator.slideStart != null) {
    return locator.slideEnd != null && locator.slideEnd !== locator.slideStart
      ? `第 ${locator.slideStart}–${locator.slideEnd} 张幻灯片`
      : `第 ${locator.slideStart} 张幻灯片`
  }
  if (locator.paragraphStart != null) {
    return locator.paragraphEnd != null && locator.paragraphEnd !== locator.paragraphStart
      ? `第 ${locator.paragraphStart}–${locator.paragraphEnd} 段`
      : `第 ${locator.paragraphStart} 段`
  }
  if (locator.lineStart != null) {
    return locator.lineEnd != null && locator.lineEnd !== locator.lineStart
      ? `第 ${locator.lineStart}–${locator.lineEnd} 行`
      : `第 ${locator.lineStart} 行`
  }
  return '文本定位'
}

/* --------------------------------- Task stages -------------------------------- */

const failureStageAlias: Record<string, string> = {
  PARSE: '解析与分段',
  PARSING: '解析与分段',
  EMBEDDING: '向量化',
  INDEXING: '建索引',
  QUEUED: '排队',
  DONE: '完成',
  UPLOAD: '接收文件',
  INSPECT: '文件预检',
  CLEANUP: '清理构建产物',
}

export function failureStageText(stage?: string | null): string {
  if (!stage) return '未知阶段'
  return failureStageAlias[stage] || stage
}

export const taskPipeline: Array<{ stage: TaskStage; label: string }> = [
  { stage: 'QUEUED', label: '排队' },
  { stage: 'PARSING', label: '解析' },
  { stage: 'EMBEDDING', label: '向量化' },
  { stage: 'INDEXING', label: '索引' },
  { stage: 'DONE', label: '完成' },
]

/* --------------------------------- Course audit ------------------------------- */

export const auditResultMeta: Record<AuditEvent['result'], { label: string; tone: string }> = {
  SUCCESS: { label: '成功', tone: 'success' },
  FAILED: { label: '失败', tone: 'danger' },
  DENIED: { label: '拒绝', tone: 'warning' },
}

export const actorRoleLabel: Record<string, string> = {
  TEACHER: '教师',
  STUDENT: '学生',
  ADMIN: '管理员',
  SYSTEM: '系统',
  ANONYMOUS: '匿名',
}

export function actorRoleText(role?: string | null): string {
  if (!role) return '系统 / 匿名'
  return actorRoleLabel[role] || role
}

export const auditObjectTypeLabel: Record<string, string> = {
  COURSE: '课程',
  COURSE_INVITE: '邀请码',
  COURSE_MEMBER: '课程成员',
  KNOWLEDGE_BASE: '知识库',
  MATERIAL: '资料',
  MATERIAL_VERSION: '资料版本',
  VERSION: '资料版本',
  INGEST_TASK: '入库任务',
  TASK: '入库任务',
}

export function auditObjectTypeText(objectType?: string | null): string {
  if (!objectType) return '—'
  return auditObjectTypeLabel[objectType] || objectType
}

/** Actions that can legitimately appear in a teacher-visible (COURSE audience) audit trail. */
export const courseAuditActionKeys: string[] = [
  'COURSE_CREATED',
  'COURSE_UPDATED',
  'COURSE_DISABLED',
  'COURSE_ENABLED',
  'INVITE_ROTATED',
  'INVITE_REDEEMED',
  'MEMBER_REMOVED',
  'KB_CREATED',
  'KB_UPDATED',
  'KB_DELETED',
  'MATERIAL_UPLOADED',
  'MATERIAL_VERSION_UPLOADED',
  'MATERIAL_RENAMED',
  'VERSION_PREVIEWED',
  'VERSION_PUBLISHED',
  'VERSION_RETRY_REQUESTED',
  'VERSION_DELETED',
  'MATERIAL_WITHDRAWN',
  'MATERIAL_RESTORED',
  'MATERIAL_DELETED',
  'TASK_SUCCEEDED',
  'TASK_FAILED',
]

export const auditObjectTypeOptions: Array<{ value: string; label: string }> = [
  { value: 'MATERIAL', label: '资料' },
  { value: 'MATERIAL_VERSION', label: '资料版本' },
  { value: 'INGEST_TASK', label: '入库任务' },
  { value: 'KNOWLEDGE_BASE', label: '知识库' },
  { value: 'COURSE_MEMBER', label: '课程成员' },
  { value: 'COURSE_INVITE', label: '邀请码' },
  { value: 'COURSE', label: '课程' },
]
