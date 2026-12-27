import type { AxiosProgressEvent, AxiosRequestConfig } from 'axios'
import { http, newIdempotencyKey } from './http'
import type {
  AdminCourseDetail,
  AdminCourseSummary,
  AdminIngestTask,
  AdminUserDetail,
  AdminUserSummary,
  AttemptAccepted,
  AttemptDetail,
  AuditEvent,
  CitationDetail,
  CourseSummary,
  HealthResponse,
  IngestTask,
  InviteCodeInfo,
  InviteGenerated,
  KnowledgeBase,
  LoginResponse,
  MaterialActionResponse,
  MaterialSummary,
  MemberJoinResult,
  MemberSummary,
  Page,
  PreviewResponse,
  PublishResult,
  QaSession,
  QaSessionList,
  QaSessionListItem,
  QaTurnItem,
  QaTurnList,
  RetryAccepted,
  SearchResponse,
  SourceView,
  UploadResult,
  UserSummary,
  VersionDetail,
} from '@/types'

export { ApiError, errorMessage, isApiError, newIdempotencyKey, retryAfterSeconds } from './http'
export { streamAttempt } from './sse'

type Query = Record<string, string | number | boolean | null | undefined>

function cleanQuery(params?: Query): Record<string, string | number | boolean> {
  const out: Record<string, string | number | boolean> = {}
  if (!params) return out
  for (const [k, v] of Object.entries(params)) {
    if (v !== undefined && v !== null && v !== '') out[k] = v
  }
  return out
}

function idem(key?: string): string {
  return key || newIdempotencyKey()
}

function withIdem(key?: string, extra?: AxiosRequestConfig): AxiosRequestConfig {
  return { ...(extra || {}), headers: { ...(extra?.headers || {}), 'Idempotency-Key': idem(key) } }
}

/* ---------------------------------- A. Auth --------------------------------- */

export const authApi = {
  register(body: { username: string; displayName: string; password: string }) {
    return http.post<{ user: UserSummary }>('/auth/register', body).then((r) => r.data)
  },
  login(username: string, password: string) {
    return http.post<LoginResponse>('/auth/login', { username, password }).then((r) => r.data)
  },
  logout() {
    return http.post<void>('/auth/logout').then(() => undefined)
  },
  me() {
    return http.get<UserSummary>('/auth/me').then((r) => r.data)
  },
  changePassword(currentPassword: string, newPassword: string) {
    return http.put<void>('/auth/password', { currentPassword, newPassword }).then(() => undefined)
  },
}

/* -------------------------------- B. Admin ---------------------------------- */

export const adminApi = {
  users(params?: Query) {
    return http.get<Page<AdminUserSummary>>('/admin/users', { params: cleanQuery(params) }).then((r) => r.data)
  },
  createUser(body: { username: string; displayName: string; role: 'TEACHER' | 'ADMIN' }, key?: string) {
    return http.post<{ user: AdminUserSummary; temporaryPassword?: string }>('/admin/users', body, withIdem(key)).then((r) => r.data)
  },
  user(userId: string) {
    return http.get<AdminUserDetail>(`/admin/users/${userId}`).then((r) => r.data)
  },
  updateUserStatus(userId: string, body: { status: 'ACTIVE' | 'DISABLED'; reason?: string }, key?: string) {
    return http.patch<AdminUserSummary>(`/admin/users/${userId}/status`, body, withIdem(key)).then((r) => r.data)
  },
  resetPassword(userId: string, key?: string) {
    return http.post<{ user: AdminUserSummary; temporaryPassword?: string }>(`/admin/users/${userId}/password-reset`, null, withIdem(key)).then((r) => r.data)
  },
  courses(params?: Query) {
    return http.get<Page<AdminCourseSummary>>('/admin/courses', { params: cleanQuery(params) }).then((r) => r.data)
  },
  course(courseId: string) {
    return http.get<AdminCourseDetail>(`/admin/courses/${courseId}`).then((r) => r.data)
  },
  updateCourseStatus(courseId: string, body: { status: 'ACTIVE' | 'DISABLED'; reason?: string }, key?: string) {
    return http.patch<AdminCourseSummary>(`/admin/courses/${courseId}/status`, body, withIdem(key)).then((r) => r.data)
  },
  audit(params?: Query) {
    return http.get<Page<AuditEvent>>('/admin/audit-events', { params: cleanQuery(params) }).then((r) => r.data)
  },
  tasks(params?: Query) {
    return http.get<Page<AdminIngestTask>>('/admin/tasks', { params: cleanQuery(params) }).then((r) => r.data)
  },
  task(taskId: string) {
    return http.get<AdminIngestTask>(`/tasks/${taskId}`).then((r) => r.data)
  },
  health() {
    return http.get<HealthResponse>('/admin/system/health').then((r) => r.data)
  },
}

/* -------------------------- C. Courses & members ----------------------------- */

export const courseApi = {
  list(params?: Query) {
    return http.get<Page<CourseSummary>>('/courses', { params: cleanQuery({ page: 1, pageSize: 20, ...(params || {}) }) }).then((r) => r.data)
  },
  create(body: { name: string; description?: string }, key?: string) {
    return http.post<CourseSummary>('/courses', body, withIdem(key)).then((r) => r.data)
  },
  get(courseId: string) {
    return http.get<CourseSummary>(`/courses/${courseId}`).then((r) => r.data)
  },
  update(courseId: string, body: { name?: string; description?: string }, key?: string) {
    return http.patch<CourseSummary>(`/courses/${courseId}`, body, withIdem(key)).then((r) => r.data)
  },
  getInvite(courseId: string) {
    return http.get<InviteCodeInfo>(`/courses/${courseId}/invite-code`).then((r) => r.data)
  },
  generateInvite(courseId: string, key?: string) {
    return http.post<InviteGenerated>(`/courses/${courseId}/invite-code`, null, withIdem(key)).then((r) => r.data)
  },
  redeem(code: string, key?: string) {
    return http.post<MemberJoinResult>('/course-invitations/redeem', { code }, withIdem(key)).then((r) => r.data)
  },
  members(courseId: string, params?: Query) {
    return http.get<Page<MemberSummary>>(`/courses/${courseId}/members`, { params: cleanQuery({ page: 1, pageSize: 20, ...(params || {}) }) }).then((r) => r.data)
  },
  removeMember(courseId: string, userId: string, key?: string) {
    return http
      .delete<void>(`/courses/${courseId}/members/${userId}`, withIdem(key, { headers: { 'X-Confirm-Resource': userId } }))
      .then(() => undefined)
  },
}

/* ------------------------------ D. Knowledge base ---------------------------- */

export const kbApi = {
  list(courseId: string) {
    return http.get<{ items: KnowledgeBase[] }>(`/courses/${courseId}/knowledge-bases`).then((r) => r.data.items)
  },
  create(courseId: string, body: { name: string; description?: string }, key?: string) {
    return http.post<KnowledgeBase>(`/courses/${courseId}/knowledge-bases`, body, withIdem(key)).then((r) => r.data)
  },
  update(kbId: string, body: { name?: string; description?: string }, key?: string) {
    return http.patch<KnowledgeBase>(`/knowledge-bases/${kbId}`, body, withIdem(key)).then((r) => r.data)
  },
  remove(kbId: string, key?: string) {
    return http
      .delete<void>(`/knowledge-bases/${kbId}`, withIdem(key, { headers: { 'X-Confirm-Resource': kbId } }))
      .then(() => undefined)
  },
}

/* ----------------------- E. Materials, versions, tasks ----------------------- */

export interface PreviewWithEtag {
  preview: PreviewResponse
  etag: string
}

export const materialApi = {
  list(courseId: string, params?: Query) {
    return http.get<Page<MaterialSummary>>(`/courses/${courseId}/materials`, { params: cleanQuery({ page: 1, pageSize: 20, ...(params || {}) }) }).then((r) => r.data)
  },
  get(materialId: string) {
    return http.get<MaterialSummary>(`/materials/${materialId}`).then((r) => r.data)
  },
  upload(
    courseId: string,
    payload: { file: File; kbId: string; title: string; allowDuplicateTitle?: boolean },
    key?: string,
    onProgress?: (percent: number) => void,
  ) {
    const form = new FormData()
    form.append('file', payload.file)
    form.append('kbId', payload.kbId)
    form.append('title', payload.title)
    form.append('allowDuplicateTitle', String(Boolean(payload.allowDuplicateTitle)))
    return http
      .post<UploadResult>(`/courses/${courseId}/materials`, form, {
        ...withIdem(key),
        timeout: 180000,
        onUploadProgress: (event: AxiosProgressEvent) => {
          if (onProgress && event.total) onProgress(Math.round((event.loaded / event.total) * 100))
        },
      })
      .then((r) => r.data)
  },
  uploadVersion(materialId: string, file: File, key?: string, onProgress?: (percent: number) => void) {
    const form = new FormData()
    form.append('file', file)
    return http
      .post<UploadResult>(`/materials/${materialId}/versions`, form, {
        ...withIdem(key),
        timeout: 180000,
        onUploadProgress: (event: AxiosProgressEvent) => {
          if (onProgress && event.total) onProgress(Math.round((event.loaded / event.total) * 100))
        },
      })
      .then((r) => r.data)
  },
  rename(materialId: string, title: string, key?: string) {
    return http.patch<MaterialSummary>(`/materials/${materialId}`, { title }, withIdem(key)).then((r) => r.data)
  },
  versions(materialId: string) {
    return http.get<{ items: VersionDetail[] }>(`/materials/${materialId}/versions`).then((r) => r.data.items)
  },
  version(versionId: string) {
    return http.get<VersionDetail>(`/versions/${versionId}`).then((r) => r.data)
  },
  async preview(versionId: string, page = 1, pageSize = 20): Promise<PreviewWithEtag> {
    const res = await http.get<PreviewResponse>(`/versions/${versionId}/preview`, { params: { page, pageSize } })
    const raw = res.headers?.['etag'] ?? res.headers?.['ETag']
    return { preview: res.data, etag: Array.isArray(raw) ? String(raw[0]) : String(raw || '') }
  },
  publish(versionId: string, etag: string, acknowledgeWarnings: boolean, key?: string) {
    return http
      .post<PublishResult>(
        `/versions/${versionId}/publish`,
        { acknowledgeWarnings },
        withIdem(key, { headers: { 'If-Match': etag } }),
      )
      .then((r) => r.data)
  },
  retry(versionId: string, key?: string) {
    return http.post<RetryAccepted>(`/versions/${versionId}/retry`, null, withIdem(key)).then((r) => r.data)
  },
  deleteVersion(versionId: string, key?: string) {
    return http
      .delete<void>(`/versions/${versionId}`, withIdem(key, { headers: { 'X-Confirm-Resource': versionId } }))
      .then(() => undefined)
  },
  withdraw(materialId: string, key?: string) {
    return http.post<MaterialActionResponse>(`/materials/${materialId}/withdraw`, null, withIdem(key)).then((r) => r.data)
  },
  restore(materialId: string, key?: string) {
    return http.post<MaterialActionResponse>(`/materials/${materialId}/restore`, null, withIdem(key)).then((r) => r.data)
  },
  deleteMaterial(materialId: string, key?: string) {
    return http
      .delete<void>(`/materials/${materialId}`, withIdem(key, { headers: { 'X-Confirm-Resource': materialId } }))
      .then(() => undefined)
  },
  tasks(courseId: string, params?: Query) {
    return http.get<Page<IngestTask>>(`/courses/${courseId}/tasks`, { params: cleanQuery({ page: 1, pageSize: 20, ...(params || {}) }) }).then((r) => r.data)
  },
  task(taskId: string) {
    return http.get<IngestTask>(`/tasks/${taskId}`).then((r) => r.data)
  },
  audit(courseId: string, params?: Query) {
    return http.get<Page<AuditEvent>>(`/courses/${courseId}/audit-events`, { params: cleanQuery(params) }).then((r) => r.data)
  },
}

/* --------------------------------- F. Search --------------------------------- */

export const searchApi = {
  search(courseId: string, body: { query: string; kbIds?: string[]; materialIds?: string[]; fileTypes?: string[]; page?: number; pageSize?: number }) {
    return http.post<SearchResponse>(`/courses/${courseId}/search`, body, { timeout: 20000 }).then((r) => r.data)
  },
  source(courseId: string, chunkId: string) {
    return http.get<SourceView>(`/courses/${courseId}/search/sources/${chunkId}`).then((r) => r.data)
  },
}

/* ---------------------------------- G. QA ----------------------------------- */

export const qaApi = {
  createSession(courseId: string, knowledgeBaseIds: string[], key?: string) {
    return http.post<QaSession>(`/courses/${courseId}/qa/sessions`, { knowledgeBaseIds }, withIdem(key)).then((r) => r.data)
  },
  listSessions(courseId: string, params?: { limit?: number; cursor?: string }) {
    return http.get<QaSessionList>(`/courses/${courseId}/qa/sessions`, { params: cleanQuery(params) }).then((r) => r.data)
  },
  getSession(sessionId: string) {
    return http.get<QaSession>(`/qa/sessions/${sessionId}`).then((r) => r.data)
  },
  listTurns(sessionId: string, params?: { limit?: number; beforeTurnNo?: number }) {
    return http.get<QaTurnList>(`/qa/sessions/${sessionId}/turns`, { params: cleanQuery(params) }).then((r) => r.data)
  },
  renameSession(sessionId: string, title: string, key?: string) {
    return http.patch<QaSession>(`/qa/sessions/${sessionId}`, { title }, withIdem(key)).then((r) => r.data)
  },
  deleteSession(sessionId: string, key?: string) {
    return http
      .delete<void>(`/qa/sessions/${sessionId}`, withIdem(key, { headers: { 'X-Confirm-Resource': sessionId } }))
      .then(() => undefined)
  },
  ask(sessionId: string, question: string, key?: string) {
    return http.post<AttemptAccepted>(`/qa/sessions/${sessionId}/turns`, { question }, withIdem(key)).then((r) => r.data)
  },
  getAttempt(attemptId: string) {
    return http.get<AttemptDetail>(`/qa/attempts/${attemptId}`).then((r) => r.data)
  },
  stop(attemptId: string) {
    return http.post<AttemptDetail>(`/qa/attempts/${attemptId}/stop`).then((r) => r.data)
  },
  retry(turnId: string, previousAttemptId: string, key?: string) {
    return http.post<AttemptAccepted>(`/qa/turns/${turnId}/retry`, { previousAttemptId }, withIdem(key)).then((r) => r.data)
  },
  getCitation(citationId: string) {
    return http.get<CitationDetail>(`/citations/${citationId}`).then((r) => r.data)
  },
}

export type { QaSessionListItem, QaTurnItem }
