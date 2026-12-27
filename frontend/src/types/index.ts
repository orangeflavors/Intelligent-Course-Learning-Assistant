/**
 * ICLA P0 API DTOs. Field names mirror docs/api/接口文档.md (camelCase).
 * A few response shapes intentionally carry an index signature so optional/extension
 * fields do not break the UI.
 */

export type PlatformRole = 'STUDENT' | 'TEACHER' | 'ADMIN'
export type AccountStatus = 'ACTIVE' | 'DISABLED'
export type CourseStatus = 'ACTIVE' | 'DISABLED'
export type MemberRole = 'STUDENT' | 'TEACHER'
export type MaterialStatus = 'UNPUBLISHED' | 'PUBLISHED' | 'WITHDRAWN' | 'DELETED'
export type VersionStatus =
  | 'PENDING'
  | 'PROCESSING'
  | 'FAILED'
  | 'PENDING_PUBLISH'
  | 'PUBLISHED'
  | 'SUPERSEDED'
  | 'CANCELLED'
export type FileType = 'PDF' | 'DOCX' | 'PPTX' | 'TXT' | 'MARKDOWN'
export type TaskStatus = 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED'
export type TaskStage = 'QUEUED' | 'PARSING' | 'EMBEDDING' | 'INDEXING' | 'DONE'
export type AttemptStatus = 'ACCEPTED' | 'RETRIEVING' | 'GENERATING' | 'COMPLETED' | 'STOPPED' | 'FAILED'
export type AttemptStage = 'QUEUED' | 'RETRIEVING' | 'GENERATING' | 'VERIFYING' | 'DONE'
export type ResultType =
  | 'GROUNDED'
  | 'PARTIALLY_GROUNDED'
  | 'INSUFFICIENT_EVIDENCE'
  | 'NEEDS_CLARIFICATION'
  | 'CONFLICTING_SOURCES'
export type Visibility = 'VISIBLE' | 'HIDDEN'
export type HiddenReason = 'SOURCE_WITHDRAWN' | 'SOURCE_DELETED'
export type StopReason = 'USER_STOPPED' | 'SOURCE_WITHDRAWN' | 'SOURCE_DELETED' | 'ACCESS_REVOKED'
export type VersionRelation = 'CURRENT' | 'HISTORICAL'

export interface Page<T> {
  items: T[]
  page: number
  pageSize: number
  total: number
  totalPages: number
}

export interface UserSummary {
  id: string
  username: string
  displayName: string
  platformRole: PlatformRole
  status: AccountStatus
  mustChangePassword: boolean
  createdAt: string
}

export interface LoginResponse {
  accessToken: string
  tokenType: string
  expiresIn: number
  user: UserSummary
  mustChangePassword: boolean
}

export interface RefreshResponse {
  accessToken: string
  tokenType: string
  expiresIn: number
}

export interface AdminUserSummary extends UserSummary {
  courseCount: number
  disabledAt?: string | null
  disabledBy?: string | null
  [key: string]: unknown
}

export interface CourseRelation {
  courseId: string
  courseName: string
  memberRole: MemberRole
  status: 'ACTIVE' | 'REMOVED'
  joinedAt: string
  removedAt?: string | null
}

export interface AdminUserDetail extends AdminUserSummary {
  courseRelations: CourseRelation[]
}

export interface TeacherRef {
  id: string
  displayName: string
}

export interface CourseSummary {
  id: string
  name: string
  description: string
  status: CourseStatus
  teacher: TeacherRef
  memberRole: MemberRole
  joinedAt?: string
  memberCount?: number
  knowledgeBaseCount?: number
  materialCount?: number
  publishedMaterialCount?: number
  createdAt: string
  updatedAt: string
  disabledAt?: string | null
  disabledReason?: string | null
  [key: string]: unknown
}

export interface AdminCourseSummary {
  id: string
  name: string
  description: string
  status: CourseStatus
  teacher: TeacherRef
  memberCount: number
  knowledgeBaseCount: number
  materialCount: number
  createdAt: string
  updatedAt: string
  disabledAt?: string | null
  disabledReason?: string | null
}

export interface AdminCourseDetail extends AdminCourseSummary {
  knowledgeBases: Array<{ id: string; name: string; materialCount: number }>
  taskSummary: { queued: number; running: number; failed: number }
}

export interface KnowledgeBase {
  id: string
  courseId: string
  name: string
  description: string
  materialCount: number
  publishedMaterialCount: number
  createdAt: string
  updatedAt: string
}

export interface InviteCodeInfo {
  active: boolean
  maskedCode?: string
  last4?: string
  createdAt?: string
  createdBy?: { id: string; displayName: string }
}

export interface InviteGenerated {
  courseId: string
  code?: string
  maskedCode: string
  last4: string
  reset: boolean
  createdAt: string
}

export interface MemberSummary {
  userId: string
  username: string
  displayName: string
  status: string
  joinedAt: string
}

export interface MembershipInfo {
  memberRole: MemberRole
  status: string
  joinedAt: string
}

export interface MemberJoinResult {
  course: CourseSummary
  membership: MembershipInfo
  alreadyMember: boolean
}

export interface EffectiveVersionRef {
  id: string
  versionNo: number
  publishedAt: string
}

export interface DraftVersionRef {
  id: string
  versionNo: number
  status: VersionStatus
}

export interface MaterialSummary {
  id: string
  courseId: string
  kbId: string
  kbName: string
  title: string
  fileType: FileType
  status: MaterialStatus
  effectiveVersion?: EffectiveVersionRef | null
  draftVersion?: DraftVersionRef | null
  versionCount?: number
  createdAt: string
  updatedAt: string
  [key: string]: unknown
}

export interface Warning {
  code: string
  message: string
  locator?: Locator
  locatorLabel?: string
  affectedCount?: number
}

export interface Locator {
  type: FileType | string
  pageStart?: number
  pageEnd?: number
  paragraphStart?: number
  paragraphEnd?: number
  slideStart?: number
  slideEnd?: number
  lineStart?: number
  lineEnd?: number
  headingPath?: string[]
  [key: string]: unknown
}

export interface VersionDetail {
  id: string
  materialId: string
  courseId: string
  materialTitle?: string
  kbId?: string
  versionNo: number
  status: VersionStatus
  fileType: FileType
  originalFilename?: string
  sizeBytes: number
  pageCount?: number | null
  slideCount?: number | null
  extractedCharCount?: number
  chunkCount: number
  warningCount: number
  failureCode?: string | null
  failureStage?: string | null
  retryable?: boolean
  canPublish?: boolean
  isEffective?: boolean
  previewRevision?: number
  warnings?: Warning[]
  createdAt: string
  processingStartedAt?: string | null
  processedAt?: string | null
  publishedBy?: string | null
  publishedAt?: string | null
  supersededAt?: string | null
  cancelledAt?: string | null
  [key: string]: unknown
}

export interface IngestTask {
  id: string
  versionId: string
  materialId?: string
  materialTitle?: string
  versionNo?: number
  courseId: string
  attemptNo: number
  status: TaskStatus
  stage: TaskStage
  progress: number
  errorCode?: string | null
  errorMessage?: string | null
  retryable: boolean
  requestId: string
  createdAt: string
  startedAt?: string | null
  finishedAt?: string | null
  durationMs?: number | null
  [key: string]: unknown
}

export interface AdminIngestTask {
  id: string
  courseId: string
  versionId: string
  attemptNo: number
  status: TaskStatus
  stage: TaskStage
  progress: number
  errorCode?: string | null
  errorMessage?: string | null
  retryable: boolean
  requestId: string
  createdAt: string
  startedAt?: string | null
  finishedAt?: string | null
  durationMs?: number | null
}

export interface UploadResult {
  reused: boolean
  material: MaterialSummary
  version: VersionDetail
  task: IngestTask | null
}

export interface ChunkPreview {
  chunkId: string
  chunkNo: number
  text: string
  locator: Locator
  locatorLabel: string
  headingPath?: string[]
  charCount: number
}

export interface BlockingReason {
  code: string
  message: string
}

export interface PreviewResponse {
  version: VersionDetail
  material: { id: string; title: string; kbId: string; kbName: string; status: MaterialStatus }
  effectiveVersionId: string | null
  previewRevision: number
  warnings: Warning[]
  warningCount: number
  canPublish: boolean
  blockingReasons: BlockingReason[]
  chunks: Page<ChunkPreview>
}

export interface PublishResult {
  material: MaterialSummary
  version: VersionDetail
  previousEffectiveVersionId: string | null
}

export interface RetryAccepted {
  version: VersionDetail
  task: IngestTask
}

export interface MaterialActionResponse {
  material: MaterialSummary
  effectiveVersionId: string | null
  affectedVersions: Array<{ versionId: string; versionNo: number; fromStatus: string; toStatus: string }>
  withdrawnAt?: string | null
  restoredAt?: string | null
}

export interface AuditEvent {
  id: string
  occurredAt: string
  requestId: string
  actorUserId: string | null
  actorRole: string | null
  action: string
  objectType: string
  objectId: string | null
  courseId: string | null
  result: 'SUCCESS' | 'DENIED' | 'FAILED'
  errorCategory: string | null
  durationMs: number | null
  audience: 'COURSE' | 'PLATFORM'
  metadata: Record<string, unknown>
  createdAt: string
}

export interface HealthComponent {
  name: string
  status: 'UP' | 'DEGRADED' | 'DOWN'
  latencyMs?: number
  message?: string
}

export interface HealthResponse {
  status: 'UP' | 'DEGRADED' | 'DOWN'
  checkedAt: string
  components: HealthComponent[]
  queue: { ingestQueued: number; ingestRunning: number; qaActive: number; cleanupPending: number }
  limits: Record<string, unknown>
}

export interface Highlight {
  start: number
  end: number
}

export interface SearchResultItem {
  chunkId: string
  materialId: string
  materialTitle: string
  versionId: string
  versionNo: number
  fileType: FileType
  kbId: string
  kbName: string
  locator: Locator
  locatorLabel: string
  snippet: string
  highlights: Highlight[]
  truncated: boolean
}

export interface SearchResponse {
  query: string
  page: number
  pageSize: number
  hasMore: boolean
  degraded: boolean
  degradedModes: string[]
  notice: string | null
  items: SearchResultItem[]
}

export interface ContextBlock {
  text: string
  locator: Locator
  locatorLabel: string
}

export interface SourceView {
  chunkId: string
  materialId: string
  materialTitle: string
  fileType: FileType
  kbId: string
  kbName: string
  version: { id: string; versionNo: number; publishedAt: string }
  locator: Locator
  locatorLabel: string
  content: string
  contentLength: number
  context: { before: ContextBlock[]; after: ContextBlock[] }
  notice?: string
}

export interface AttemptRef {
  attemptId: string
  turnId: string
  attemptNo: number
  status: AttemptStatus
  stage: AttemptStage
  acceptedAt: string
  streamUrl: string
}

export interface AttemptSummary {
  id: string
  attemptNo: number
  status: AttemptStatus
  stage: AttemptStage
  resultType?: ResultType | null
  stopReason?: StopReason | null
  failureCode?: string | null
  retryable: boolean
  visibility: Visibility
  hiddenReason?: HiddenReason | null
  acceptedAt: string
  completedAt?: string | null
  updatedAt: string
}

export interface AttemptFailure {
  code: string
  message: string
  retryable: boolean
}

export interface CitationSummary {
  citationId: string
  refNo: number
  title: string
  versionNo: number
  locatorLabel: string
  versionRelation: VersionRelation
}

export interface AttemptAnswer {
  markdown: string
  citations: CitationSummary[]
  missingPoints: string[]
  clarification: string | null
  versionNotice: 'QUESTION_TIME_VERSION' | null
}

export interface AttemptDraft {
  markdown: string
  notice: 'UNVERIFIED_DRAFT'
}

export interface AttemptDetail {
  id: string
  sessionId: string
  turnId: string
  attemptNo: number
  requestId: string
  status: AttemptStatus
  stage: AttemptStage
  acceptedAt: string
  startedAt?: string | null
  firstTokenAt?: string | null
  completedAt?: string | null
  updatedAt: string
  visibility: Visibility
  hiddenReason?: HiddenReason | null
  resultType?: ResultType | null
  failure?: AttemptFailure | null
  stopReason?: StopReason | null
  retryable: boolean
  retryOfAttemptId?: string | null
  answer?: AttemptAnswer | null
  draft?: AttemptDraft | null
}

export interface QaSession {
  id: string
  courseId: string
  title: string
  titleSource: 'AUTO' | 'USER'
  knowledgeBaseIds: string[]
  knowledgeBases: Array<{ id: string; name: string }>
  scopeStatus: 'VALID' | 'INVALID' | 'EMPTY'
  turnCount: number
  activeAttempt: AttemptRef | null
  createdAt: string
  updatedAt: string
  [key: string]: unknown
}

export interface QaTurnItem {
  id: string
  sessionId: string
  turnNo: number
  question: string
  attemptsCount: number
  latestAttempt: AttemptSummary
  attempts: AttemptSummary[]
  createdAt: string
  updatedAt: string
}

export interface QaSessionListItem extends QaSession {
  lastTurn:
    | {
        turnId: string
        turnNo: number
        question: string
        latestAttempt: AttemptSummary
      }
    | null
}

export interface QaSessionList {
  items: QaSessionListItem[]
  nextCursor: string | null
}

export interface QaTurnList {
  items: QaTurnItem[]
  nextBeforeTurnNo: number | null
}

export interface AttemptAccepted {
  sessionId: string
  turnId: string
  turnNo: number
  attemptId: string
  attemptNo: number
  requestId: string
  status: AttemptStatus
  stage: AttemptStage
  acceptedAt: string
  streamUrl: string
  retryOfAttemptId: string | null
}

export interface CitationDetail {
  citationId: string
  refNo: number
  attemptId: string
  availability: 'AVAILABLE'
  material: { id: string; title: string; fileType: FileType; kbId?: string; kbName?: string }
  version: {
    id: string
    versionNo: number
    relation: VersionRelation
    currentVersionNo?: number
    publishedAt?: string
  }
  locator: Locator
  locatorLabel: string
  quote: { text: string; truncated: boolean }
  context: { before: string | null; after: string | null }
  notice?: string
}

export interface SseEvent {
  seq?: number
  type: string
  attemptId?: string
  requestId?: string
  occurredAt?: string
  stage?: AttemptStage
  text?: string
  reason?: string
  sources?: Array<{ refNo: number; title: string; versionNo: number; locatorLabel: string }>
  attempt?: AttemptDetail
  [key: string]: unknown
}

/** Error payload returned by the API (also thrown as ApiError by the http layer). */
export interface ApiErrorPayload {
  requestId: string
  code: string
  message: string
  details?: Record<string, unknown> | null
  retryable: boolean
}
