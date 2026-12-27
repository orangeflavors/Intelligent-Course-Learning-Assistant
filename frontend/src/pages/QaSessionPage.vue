<script setup lang="ts">
/**
 * QA session page: replay history, stream an attempt with GET-first recovery,
 * show the five result types / failure / stopped / hidden states, open citations,
 * send follow-ups, stop and retry.
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch, type Component } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ArchiveX,
  ArrowLeft,
  ArrowUp,
  ArrowUpRight,
  BookOpen,
  Check,
  ChevronDown,
  ChevronRight,
  CircleAlert,
  CircleHelp,
  CircleStop,
  Clock3,
  Copy,
  FolderOpen,
  History,
  Info,
  Layers,
  Lightbulb,
  LoaderCircle,
  LockKeyhole,
  MapPin,
  MessageSquarePlus,
  MessagesSquare,
  Pencil,
  RefreshCw,
  RotateCw,
  Scale,
  Search,
  SearchX,
  ShieldAlert,
  ShieldCheck,
  Sparkles,
  Square,
  Trash2,
  TriangleAlert,
  X,
} from 'lucide-vue-next'
import { errorMessage, isApiError, newIdempotencyKey, qaApi } from '@/api'
import AnswerBody from '@/components/AnswerBody.vue'
import CitationDrawer from '@/components/CitationDrawer.vue'
import { useAuthStore } from '@/stores/auth'
import { useCoursesStore } from '@/stores/courses'
import type {
  AttemptAccepted,
  AttemptDetail,
  AttemptSummary,
  CourseSummary,
  HiddenReason,
  QaSession,
  QaTurnItem,
  ResultType,
  CitationSummary,
} from '@/types'
import {
  ACTIVE_STAGE_STEPS,
  attemptStageView,
  attemptSummaryLabel,
  attemptSummaryTone,
  autoTitleForQuestion,
  copyText,
  detailFromAccepted,
  failureHeadline,
  failureLabelOf,
  hasAiDeclaration,
  hiddenReasonTitle,
  isActiveStatus,
  isHiddenDetail,
  isHiddenSummary,
  isTerminalStatus,
  resultTypeHint,
  summaryFromAccepted,
  summaryFromDetail,
  type CitationExpiredPayload,
} from '@/composables/useQaPresentation'
import { useQaAttemptController, type QaAttemptRuntime } from '@/composables/useQaAttemptController'
import { confirmDeleteSession, useQaSessionRename } from '@/composables/useQaSessionDialogs'
import { formatDateTime, formatFullDateTime, resultTypeMeta, timeAgo } from '@/utils/format'
import { countCodePoints } from '@/utils/highlight'
import { suggestionsForCourse } from '@/utils/suggestions'

type PageState = 'booting' | 'ready' | 'disabled' | 'forbidden' | 'unavailable' | 'error'
type AnswerState = 'loading' | 'error' | 'access-revoked' | 'hidden' | 'failed' | 'active' | 'stopped' | 'completed'
type UnavailableKind = 'course' | 'session'

interface CitationContext {
  attemptId: string
  citationId: string
  refNo: number
}

interface ComposerError {
  message: string
  requestId: string
  code?: string
}

interface SendIntent {
  question: string
  key: string
}

const route = useRoute()
const router = useRouter()
const courses = useCoursesStore()
const auth = useAuthStore()

const courseId = computed(() => String(route.params.courseId || ''))
const sessionId = computed(() => String(route.params.sessionId || ''))
const qaHomePath = computed(() => `/courses/${courseId.value}/qa`)
const coursePath = computed(() => `/courses/${courseId.value}`)
const searchPath = computed(() => `/courses/${courseId.value}/search`)

const pageState = ref<PageState>('booting')
const unavailableKind = ref<UnavailableKind>('session')
const course = ref<CourseSummary | null>(null)
const session = ref<QaSession | null>(null)
const turns = ref<QaTurnItem[]>([])
const loadError = ref('')
const loadErrorRequestId = ref('')
const nextBeforeTurnNo = ref<number | null>(null)
const loadingEarlier = ref(false)
const earlierError = ref('')
const initialHydrating = ref(false)
const refreshingScope = ref(false)

/* Composer + thread chrome */
const composerText = ref('')
const composerEl = ref<HTMLTextAreaElement | null>(null)
const threadEl = ref<HTMLElement | null>(null)
const submitting = ref(false)
const submitNotice = ref('')
const pendingQuestion = ref<string | null>(null)
const composerError = ref<ComposerError | null>(null)
const composerNotice = ref('')
const stickToBottom = ref(true)
const deleting = ref(false)

/* Citation drawer */
const citationOpen = ref(false)
const citationId = ref<string | null>(null)
const citationRefNo = ref<number | null>(null)
const citationContext = ref<CitationContext | null>(null)

/* Attempt history disclosure */
const expandedAttempts = ref<Record<string, boolean>>({})

/* Screen reader announcements */
const announcement = ref<{ id: number; text: string } | null>(null)
let announceId = 0
const lastAnnounced = new Map<string, string>()

/* Mutable, non-reactive orchestration state */
let loadEpoch = 0
let calibrating = false
let calibrationTimer: number | null = null
let lastCalibrationAt = 0
let suspendFollow = false
let autoQAttemptedFor = ''
let lastSendIntent: SendIntent | null = null
let authRedirecting = false
let scrollRaf: number | null = null
const retryKeyByTurn = new Map<string, string>()
/** Attempts observed as active in this page; only their terminal transitions are announced. */
const activeSeen = new Set<string>()

const suggestions = computed(() => suggestionsForCourse(course.value?.name))
const questionLength = computed(() => countCodePoints(composerText.value))
const trimmedQuestion = computed(() => composerText.value.trim())

/* ------------------------------- Page state helpers ------------------------- */
function setAnnouncement(text: string): void {
  announceId += 1
  announcement.value = { id: announceId, text }
}

function announceTerminal(detail: AttemptDetail): void {
  // Hydrating old terminal answers must not fire a stream of screen-reader announcements.
  if (!activeSeen.has(detail.id)) return
  const signature = `${detail.id}|${detail.status}|${detail.stopReason || ''}|${detail.visibility}|${detail.hiddenReason || ''}|${detail.resultType || ''}`
  if (lastAnnounced.get(detail.id) === signature) return
  lastAnnounced.set(detail.id, signature)
  if (detail.stopReason === 'ACCESS_REVOKED') setAnnouncement('访问权限已变更，回答内容已清空。')
  else if (isHiddenDetail(detail)) setAnnouncement('该回答的依据资料已失效，内容已隐藏。')
  else if (detail.status === 'FAILED') setAnnouncement('未能生成回答，可查看原因并重试。')
  else if (detail.status === 'STOPPED') setAnnouncement('已停止生成。')
  else if (detail.status === 'COMPLETED') setAnnouncement('回答已完成，可查看引用或继续提问。')
}

function closeCitationDrawer(): void {
  citationOpen.value = false
  citationId.value = null
  citationRefNo.value = null
  citationContext.value = null
}

/** Clears every trace of previously rendered content before showing a blocked state. */
function blockPage(nextState: PageState, kind?: UnavailableKind): void {
  loadEpoch += 1
  stopCalibration()
  controller.cancelAll()
  closeCitationDrawer()
  renameOpen.value = false
  session.value = null
  turns.value = []
  nextBeforeTurnNo.value = null
  loadingEarlier.value = false
  earlierError.value = ''
  initialHydrating.value = false
  submitting.value = false
  pendingQuestion.value = null
  submitNotice.value = ''
  composerError.value = null
  composerNotice.value = ''
  expandedAttempts.value = {}
  lastAnnounced.clear()
  activeSeen.clear()
  if (kind) unavailableKind.value = kind
  pageState.value = nextState
}

function enterDisabled(): void {
  blockPage('disabled')
}

function enterForbidden(): void {
  blockPage('forbidden')
}

function enterUnavailable(kind: UnavailableKind = 'session'): void {
  blockPage('unavailable', kind)
}

function handleAuthLost(): void {
  if (authRedirecting) return
  authRedirecting = true
  loadEpoch += 1
  stopCalibration()
  controller.cancelAll()
  closeCitationDrawer()
  renameOpen.value = false
  session.value = null
  turns.value = []
  nextBeforeTurnNo.value = null
  loadError.value = '登录状态已失效，请重新登录。'
  loadErrorRequestId.value = ''
  pageState.value = 'error'
  auth.handleAuthLost('登录状态已失效，请重新登录。')
  void router.replace({ path: '/login', query: { redirect: route.fullPath } })
}

function handleLoadError(err: unknown, phase: 'course' | 'session'): void {
  if (isApiError(err)) {
    if (err.status === 401) {
      handleAuthLost()
      return
    }
    if (err.status === 403 && err.code === 'COURSE_DISABLED') {
      enterDisabled()
      return
    }
    if (err.status === 403) {
      enterForbidden()
      return
    }
    if (err.status === 404) {
      enterUnavailable(phase === 'course' ? 'course' : 'session')
      return
    }
    loadError.value = err.message || '会话加载失败，请稍后重试。'
    loadErrorRequestId.value = err.requestId || ''
  } else {
    loadError.value = errorMessage(err, '会话加载失败，请稍后重试。')
    loadErrorRequestId.value = ''
  }
  stopCalibration()
  pageState.value = 'error'
}

/* ----------------------- Attempt runtime state machine (7.4) ---------------- */
const controller = useQaAttemptController({
  onDetailChange: handleDetailChange,
  onTerminal: handleTerminal,
  onAccessRevoked: (attemptId) => {
    void handleAccessRevoked(attemptId)
  },
  onAuthLost: handleAuthLost,
  onCourseDisabled: enterDisabled,
  onForbidden: enterForbidden,
  onUnavailable: () => enterUnavailable('session'),
})

function rtOf(turn: QaTurnItem): QaAttemptRuntime | null {
  return controller.runtimeOf(turn.latestAttempt.id) ?? null
}

function detailOf(turn: QaTurnItem): AttemptDetail | null {
  return rtOf(turn)?.detail ?? null
}

function answerOf(turn: QaTurnItem) {
  return detailOf(turn)?.answer ?? null
}

function resultTypeOf(turn: QaTurnItem): ResultType | null {
  return detailOf(turn)?.resultType ?? null
}

function citationsOf(turn: QaTurnItem): CitationSummary[] {
  return answerOf(turn)?.citations ?? []
}

function citationRefNosOf(turn: QaTurnItem): number[] {
  return citationsOf(turn).map((item) => item.refNo)
}

function missingPointsOf(turn: QaTurnItem): string[] {
  return answerOf(turn)?.missingPoints ?? []
}

function clarificationOf(turn: QaTurnItem): string {
  return answerOf(turn)?.clarification || ''
}

function versionNoticeOf(turn: QaTurnItem): boolean {
  return answerOf(turn)?.versionNotice === 'QUESTION_TIME_VERSION'
}

function hasHistoricalCitation(turn: QaTurnItem): boolean {
  return citationsOf(turn).some((item) => item.versionRelation === 'HISTORICAL')
}

function stoppedDraftOf(turn: QaTurnItem): string {
  return detailOf(turn)?.draft?.markdown || ''
}

function hiddenReasonOf(turn: QaTurnItem): HiddenReason {
  const rt = rtOf(turn)
  if (rt?.detail?.hiddenReason) return rt.detail.hiddenReason
  if (rt?.detail?.stopReason === 'SOURCE_DELETED') return 'SOURCE_DELETED'
  if (rt?.detail?.stopReason === 'SOURCE_WITHDRAWN') return 'SOURCE_WITHDRAWN'
  if (turn.latestAttempt.hiddenReason) return turn.latestAttempt.hiddenReason
  if (turn.latestAttempt.stopReason === 'SOURCE_DELETED') return 'SOURCE_DELETED'
  return 'SOURCE_WITHDRAWN'
}

function answerState(turn: QaTurnItem): AnswerState {
  const rt = rtOf(turn)
  if (!rt) return 'loading'
  const detail = rt.detail
  if (!detail) return rt.loadError ? 'error' : 'loading'
  if (rt.accessRevoked || detail.stopReason === 'ACCESS_REVOKED') return 'access-revoked'
  if (isHiddenDetail(detail)) return 'hidden'
  if (detail.status === 'FAILED') return 'failed'
  if (detail.status === 'STOPPED') return 'stopped'
  if (detail.status === 'COMPLETED') return 'completed'
  if (isActiveStatus(detail.status)) return 'active'
  return 'loading'
}

const resultIconMap: Record<ResultType, Component> = {
  GROUNDED: ShieldCheck,
  PARTIALLY_GROUNDED: CircleAlert,
  INSUFFICIENT_EVIDENCE: SearchX,
  NEEDS_CLARIFICATION: CircleHelp,
  CONFLICTING_SOURCES: Scale,
}

function resultLabelOf(turn: QaTurnItem): string {
  const type = resultTypeOf(turn)
  return type ? resultTypeMeta[type].label : '已完成'
}

function resultToneOf(turn: QaTurnItem): string {
  const type = resultTypeOf(turn)
  return type ? resultTypeMeta[type].tone : 'neutral'
}

function resultIconOf(turn: QaTurnItem): Component {
  const type = resultTypeOf(turn)
  return type ? resultIconMap[type] : Sparkles
}

function resultHintOf(turn: QaTurnItem): string {
  return resultTypeHint(resultTypeOf(turn))
}

function stageViewOf(turn: QaTurnItem) {
  const detail = detailOf(turn)
  return attemptStageView(detail?.status, detail?.stage)
}

function showFixedDisclaimer(turn: QaTurnItem): boolean {
  const type = resultTypeOf(turn)
  if (type === 'INSUFFICIENT_EVIDENCE' || type === 'NEEDS_CLARIFICATION') return true
  return !hasAiDeclaration(answerOf(turn)?.markdown)
}

function canRetry(turn: QaTurnItem): boolean {
  const rt = rtOf(turn)
  const detail = rt?.detail
  if (!rt || !detail || rt.retrying || rt.retryBlocked) return false
  if (!scopeValid.value) return false
  if (hasActiveAttempt.value) return false
  if (detail.visibility === 'HIDDEN' || isHiddenDetail(detail)) return false
  if (detail.status !== 'FAILED' && detail.status !== 'STOPPED') return false
  return !!detail.retryable
}

/** Whether the retry action belongs on the card (it stays visible while the request is in flight). */
function showRetry(turn: QaTurnItem): boolean {
  const rt = rtOf(turn)
  const detail = rt?.detail
  if (!rt || !detail || rt.retryBlocked) return false
  if (!scopeValid.value) return false
  if (detail.visibility === 'HIDDEN' || isHiddenDetail(detail)) return false
  if (detail.status !== 'FAILED' && detail.status !== 'STOPPED') return false
  return !!detail.retryable
}

function attemptList(turn: QaTurnItem): AttemptSummary[] {
  return [...turn.attempts].sort((a, b) => b.attemptNo - a.attemptNo)
}

function attemptPanelId(turn: QaTurnItem): string {
  return `qa-attempts-${turn.id}`
}

function toggleAttempts(turnId: string): void {
  expandedAttempts.value = { ...expandedAttempts.value, [turnId]: !expandedAttempts.value[turnId] }
  if (stickToBottom.value) {
    void nextTick(() => scrollToBottom())
  }
}

/* --------------------------- Attempt list -> page state --------------------- */
function syncTurnFromDetail(detail: AttemptDetail): void {
  const turn = turns.value.find((item) => item.id === detail.turnId)
  if (!turn) return
  const summary = summaryFromDetail(detail)
  if (turn.latestAttempt.id === detail.id) {
    turn.latestAttempt = summary
  }
  const index = turn.attempts.findIndex((item) => item.id === detail.id)
  if (index >= 0) {
    turn.attempts.splice(index, 1, summary)
  } else {
    turn.attempts = [...turn.attempts, summary].sort((a, b) => a.attemptNo - b.attemptNo)
    turn.attemptsCount = Math.max(turn.attemptsCount, turn.attempts.length)
  }
  if (summary.updatedAt && (!turn.updatedAt || summary.updatedAt > turn.updatedAt)) {
    turn.updatedAt = summary.updatedAt
  }
}

function handleDetailChange(detail: AttemptDetail): void {
  if (isActiveStatus(detail.status) && !detail.stopReason) activeSeen.add(detail.id)
  syncTurnFromDetail(detail)
  const current = session.value
  if (current?.activeAttempt?.attemptId === detail.id && isActiveStatus(detail.status)) {
    current.activeAttempt = { ...current.activeAttempt, status: detail.status, stage: detail.stage }
  }
}

function handleTerminal(detail: AttemptDetail): void {
  syncTurnFromDetail(detail)
  const current = session.value
  if (current) {
    if (current.activeAttempt?.attemptId === detail.id) current.activeAttempt = null
    const turn = turns.value.find((item) => item.id === detail.turnId)
    if (turn) current.turnCount = Math.max(current.turnCount, turn.turnNo)
    const stamp = detail.completedAt || detail.updatedAt || ''
    if (stamp && (!current.updatedAt || stamp > current.updatedAt)) current.updatedAt = stamp
  }
  announceTerminal(detail)
}

async function handleAccessRevoked(attemptId: string): Promise<void> {
  const epoch = loadEpoch
  closeCitationDrawer()
  try {
    const fresh = await qaApi.getSession(sessionId.value)
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    session.value = { ...(session.value as QaSession), ...fresh }
    // Re-confirm the attempt only after authorization succeeded; 404/403 route through handleFatal.
    const rt = controller.runtimeOf(attemptId)
    if (rt?.recheckError) rt.recheckError = null
    await controller.recheckAttempt(attemptId)
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    ensureActiveStream()
  } catch (err) {
    if (epoch !== loadEpoch) return
    if (isApiError(err)) {
      if (err.status === 401) {
        handleAuthLost()
        return
      }
      if (err.status === 403) {
        if (err.code === 'COURSE_DISABLED') enterDisabled()
        else enterForbidden()
        return
      }
      if (err.status === 404) {
        enterUnavailable('session')
        return
      }
    }
    const rt = controller.runtimeOf(attemptId)
    if (rt) rt.recheckError = '暂时无法确认最新访问状态，请稍后重新核对。'
  }
}

/* ---------------------------------- Loading --------------------------------- */
async function loadPage(): Promise<void> {
  const epoch = ++loadEpoch
  authRedirecting = false
  autoQAttemptedFor = ''
  lastSendIntent = null
  lastAnnounced.clear()
  activeSeen.clear()
  retryKeyByTurn.clear()
  stopCalibration()
  controller.cancelAll()
  closeCitationDrawer()
  renameOpen.value = false
  pageState.value = 'booting'
  course.value = null
  session.value = null
  turns.value = []
  nextBeforeTurnNo.value = null
  loadingEarlier.value = false
  earlierError.value = ''
  initialHydrating.value = false
  refreshingScope.value = false
  expandedAttempts.value = {}
  composerText.value = ''
  composerError.value = null
  composerNotice.value = ''
  submitNotice.value = ''
  pendingQuestion.value = null
  submitting.value = false
  deleting.value = false
  stickToBottom.value = true
  loadError.value = ''
  loadErrorRequestId.value = ''
  try {
    const loadedCourse = await courses.fetchCourse(courseId.value, true)
    if (epoch !== loadEpoch) return
    course.value = loadedCourse
    if (loadedCourse.status === 'DISABLED') {
      pageState.value = 'disabled'
      return
    }
  } catch (err) {
    if (epoch !== loadEpoch) return
    handleLoadError(err, 'course')
    return
  }
  try {
    const [loadedSession, turnPage] = await Promise.all([
      qaApi.getSession(sessionId.value),
      qaApi.listTurns(sessionId.value, { limit: 30 }),
    ])
    if (epoch !== loadEpoch) return
    session.value = loadedSession
    turns.value = [...(turnPage.items || [])].sort((a, b) => a.turnNo - b.turnNo)
    nextBeforeTurnNo.value = turnPage.nextBeforeTurnNo ?? null
    pageState.value = 'ready'
    startCalibration()
    void hydrateInitial(epoch)
  } catch (err) {
    if (epoch !== loadEpoch) return
    handleLoadError(err, 'session')
  }
}

async function runPool<T>(items: T[], limit: number, worker: (item: T) => Promise<void>): Promise<void> {
  let cursor = 0
  const runners = Array.from({ length: Math.min(limit, items.length) }, async () => {
    while (cursor < items.length) {
      const item = items[cursor]
      cursor += 1
      if (pageState.value !== 'ready') return
      await worker(item)
    }
  })
  await Promise.all(runners)
}

async function hydrateTurnIds(ids: string[], epoch: number): Promise<void> {
  const unique = [...new Set(ids.filter(Boolean))]
  if (!unique.length) return
  await runPool(unique, 4, async (id) => {
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    await controller.hydrateAttempt(id)
  })
}

async function hydrateInitial(epoch: number): Promise<void> {
  initialHydrating.value = true
  try {
    await hydrateTurnIds(
      turns.value.map((turn) => turn.latestAttempt.id),
      epoch,
    )
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    ensureActiveStream()
    // A retry of an older turn can be active outside the newest page: load pages until found.
    await ensureActiveTurnLoaded(epoch)
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    ensureActiveStream()
  } finally {
    if (epoch === loadEpoch) initialHydrating.value = false
  }
}

/* ------------------------------- Active attempt ----------------------------- */
function pickActiveAttemptId(): string | null {
  let best: { id: string; turnNo: number; attemptNo: number } | null = null
  for (const turn of turns.value) {
    const id = turn.latestAttempt.id
    const rt = controller.runtimeOf(id)
    const detail = rt?.detail
    if (rt?.accessRevoked) continue
    if (detail && isHiddenDetail(detail)) continue
    const status = detail?.status ?? turn.latestAttempt.status
    if (!isActiveStatus(status)) continue
    const attemptNo = detail?.attemptNo ?? turn.latestAttempt.attemptNo
    if (!best || turn.turnNo > best.turnNo || (turn.turnNo === best.turnNo && attemptNo > best.attemptNo)) {
      best = { id, turnNo: turn.turnNo, attemptNo }
    }
  }
  if (best) return best.id
  // The session may report an active attempt whose turn is older than the loaded window.
  if (session.value?.activeAttempt) return session.value.activeAttempt.attemptId
  return null
}

const activeAttemptId = computed<string | null>(() => pickActiveAttemptId())
const hasActiveAttempt = computed(() => !!activeAttemptId.value)

const activeFallback = computed<AttemptSummary | null>(() => {
  const id = activeAttemptId.value
  if (!id) return null
  const turn = turns.value.find((item) => item.latestAttempt.id === id)
  if (turn) return turn.latestAttempt
  const ref = session.value?.activeAttempt
  if (!ref) return null
  return {
    id: ref.attemptId,
    attemptNo: ref.attemptNo,
    status: ref.status,
    stage: ref.stage,
    resultType: null,
    stopReason: null,
    failureCode: null,
    retryable: false,
    visibility: 'VISIBLE',
    hiddenReason: null,
    acceptedAt: ref.acceptedAt,
    completedAt: null,
    updatedAt: ref.acceptedAt,
  }
})

const primaryActiveRuntime = computed<QaAttemptRuntime | null>(() => {
  const id = activeAttemptId.value
  return id ? controller.runtimeOf(id) ?? null : null
})

const activeStageInfo = computed(() => {
  const detail = primaryActiveRuntime.value?.detail
  return attemptStageView(detail?.status ?? activeFallback.value?.status, detail?.stage ?? activeFallback.value?.stage)
})

const stoppingActive = computed(() => !!primaryActiveRuntime.value?.stopping)

function ensureActiveStream(): void {
  if (pageState.value !== 'ready') return
  const id = pickActiveAttemptId()
  if (!id) return
  if (!controller.runtimeOf(id)) return
  controller.startStreamFor(id)
}

async function ensureActiveTurnLoaded(epoch: number, preferredTurnId?: string): Promise<void> {
  const activeTurnId = preferredTurnId || session.value?.activeAttempt?.turnId
  if (!activeTurnId) return
  if (turns.value.some((item) => item.id === activeTurnId)) return
  let before = nextBeforeTurnNo.value
  let guard = 0
  while (before != null && guard < 6 && !turns.value.some((item) => item.id === activeTurnId)) {
    guard += 1
    try {
      const page = await qaApi.listTurns(sessionId.value, { limit: 30, beforeTurnNo: before })
      if (epoch !== loadEpoch || pageState.value !== 'ready') return
      const known = new Set(turns.value.map((item) => item.id))
      const fresh = (page.items || []).filter((item) => !known.has(item.id))
      if (fresh.length) {
        turns.value = [...fresh, ...turns.value].sort((a, b) => a.turnNo - b.turnNo)
        await hydrateTurnIds(
          fresh.map((item) => item.latestAttempt.id),
          epoch,
        )
      }
      if (epoch !== loadEpoch || pageState.value !== 'ready') return
      nextBeforeTurnNo.value = page.nextBeforeTurnNo ?? null
      before = page.nextBeforeTurnNo ?? null
    } catch (err) {
      if (epoch !== loadEpoch) return
      if (isApiError(err)) {
        if (err.status === 404) enterUnavailable('session')
        else if (err.status === 403) {
          if (err.code === 'COURSE_DISABLED') enterDisabled()
          else enterForbidden()
        } else if (err.status === 401) handleAuthLost()
      }
      return
    }
  }
  ensureActiveStream()
}

/* ------------------------------- Thread loading ----------------------------- */
async function loadEarlier(): Promise<void> {
  if (loadingEarlier.value || nextBeforeTurnNo.value == null) return
  loadingEarlier.value = true
  earlierError.value = ''
  const epoch = loadEpoch
  const el = threadEl.value
  const previousTop = el?.scrollTop ?? 0
  const previousHeight = el?.scrollHeight ?? 0
  suspendFollow = true
  stickToBottom.value = false
  try {
    const page = await qaApi.listTurns(sessionId.value, { limit: 30, beforeTurnNo: nextBeforeTurnNo.value })
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    const known = new Set(turns.value.map((item) => item.id))
    const fresh = (page.items || [])
      .filter((item) => !known.has(item.id))
      .map((item) => ({
        ...item,
        latestAttempt: { ...item.latestAttempt },
        attempts: item.attempts.map((attempt) => ({ ...attempt })),
      }))
    if (fresh.length) {
      turns.value = [...fresh, ...turns.value].sort((a, b) => a.turnNo - b.turnNo)
      await hydrateTurnIds(
        fresh.map((item) => item.latestAttempt.id),
        epoch,
      )
    }
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    nextBeforeTurnNo.value = page.nextBeforeTurnNo ?? null
    ensureActiveStream()
    await nextTick()
    if (epoch !== loadEpoch) return
    if (el) {
      el.scrollTop = Math.max(0, el.scrollHeight - previousHeight + previousTop)
    }
  } catch (err) {
    if (epoch !== loadEpoch) return
    if (isApiError(err)) {
      if (err.status === 404) {
        enterUnavailable('session')
        return
      }
      if (err.status === 403) {
        if (err.code === 'COURSE_DISABLED') enterDisabled()
        else enterForbidden()
        return
      }
      if (err.status === 401) {
        handleAuthLost()
        return
      }
    }
    earlierError.value = errorMessage(err, '加载更早轮次失败，请稍后重试。')
  } finally {
    if (epoch === loadEpoch) {
      loadingEarlier.value = false
      await nextTick()
      if (epoch === loadEpoch) {
        suspendFollow = false
        stickToBottom.value = nearBottom()
      }
    }
  }
}

/* --------------------------------- Scrolling -------------------------------- */
function nearBottom(): boolean {
  const el = threadEl.value
  if (!el) return true
  return el.scrollHeight - el.scrollTop - el.clientHeight < 96
}

function onThreadScroll(): void {
  stickToBottom.value = nearBottom()
}

function scrollToBottom(): void {
  if (scrollRaf !== null) cancelAnimationFrame(scrollRaf)
  scrollRaf = requestAnimationFrame(() => {
    scrollRaf = null
    const el = threadEl.value
    if (!el) return
    el.scrollTop = el.scrollHeight
  })
}

const followTick = computed(() => {
  const activeId = activeAttemptId.value
  const rt = activeId ? controller.runtimeOf(activeId) : null
  const last = turns.value[turns.value.length - 1]
  let hydrated = 0
  for (const turn of turns.value) {
    const row = controller.runtimeOf(turn.latestAttempt.id)
    if (row?.detail) hydrated += 1
  }
  return [
    pageState.value,
    turns.value.length,
    last?.latestAttempt.id || '',
    hydrated,
    initialHydrating.value ? 1 : 0,
    submitting.value ? 1 : 0,
    pendingQuestion.value || '',
    activeId || '',
    rt?.detail?.status || '',
    rt?.detail?.stage || '',
    rt?.draft.length || 0,
    rt?.recovering ? 1 : 0,
    rt?.recoveryExhausted ? 1 : 0,
    rt?.provisionalSources.length || 0,
  ].join('|')
})

/* --------------------------------- Sending ---------------------------------- */
const scopeValid = computed(() => session.value?.scopeStatus === 'VALID')
const composerDisabled = computed(() => pageState.value !== 'ready' || submitting.value || deleting.value || !scopeValid.value)
const canSend = computed(
  () =>
    pageState.value === 'ready' &&
    !!session.value &&
    scopeValid.value &&
    !submitting.value &&
    !hasActiveAttempt.value &&
    !deleting.value &&
    questionLength.value >= 1 &&
    questionLength.value <= 1000 &&
    !!trimmedQuestion.value,
)

const composerPlaceholder = computed(() => {
  if (!scopeValid.value) return '当前会话范围不可用，无法继续提问；请新建会话。'
  if (submitting.value) return '正在提交问题…'
  if (hasActiveAttempt.value) return '回答生成中，可先在这里写下一条问题…'
  if (turns.value.length === 0) return '输入你的课程问题，AI 将基于课程已发布资料检索并回答…'
  return '继续追问，或换个角度提问…'
})

function autoResizeComposer(): void {
  const el = composerEl.value
  if (!el) return
  el.style.height = 'auto'
  const next = Math.min(Math.max(el.scrollHeight, 48), 168)
  el.style.height = `${next}px`
}

function onComposerInput(event: Event): void {
  const value = (event.target as HTMLTextAreaElement | null)?.value ?? composerText.value
  if (lastSendIntent && value.trim() !== lastSendIntent.question) lastSendIntent = null
  if (composerError.value) composerError.value = null
  if (composerNotice.value) composerNotice.value = ''
  void nextTick(autoResizeComposer)
}

function focusComposer(selectExisting = false): void {
  void nextTick(() => {
    const el = composerEl.value
    if (!el || el.disabled) return
    el.focus()
    if (selectExisting && el.value) el.select()
  })
}

function fillPrompt(question: string): void {
  composerText.value = question
  composerError.value = null
  composerNotice.value = ''
  focusComposer()
}

function submitFromComposer(): void {
  if (submitting.value) return
  if (!canSend.value) {
    if (questionLength.value > 1000) {
      composerError.value = { message: '问题不能超过 1000 字，请适当精简后再发送。', requestId: '' }
    }
    return
  }
  void submitQuestion(composerText.value)
}

function onComposerKeydown(event: KeyboardEvent): void {
  if (event.key !== 'Enter') return
  if (event.isComposing || (event as KeyboardEvent & { keyCode?: number }).keyCode === 229) return
  if (event.shiftKey) return
  event.preventDefault()
  submitFromComposer()
}

function wait(ms: number): Promise<void> {
  return new Promise((resolve) => window.setTimeout(resolve, ms))
}

function isTransientAskFailure(err: unknown): boolean {
  if (!isApiError(err)) return true
  return err.status === 0 || err.status >= 500 || err.code === 'IDEMPOTENCY_IN_PROGRESS'
}

function applyAcceptedQuestion(question: string, accepted: AttemptAccepted): void {
  const summary = summaryFromAccepted(accepted)
  const hadTurns = turns.value.length > 0
  const newTurn: QaTurnItem = {
    id: accepted.turnId,
    sessionId: accepted.sessionId,
    turnNo: accepted.turnNo,
    question,
    attemptsCount: 1,
    latestAttempt: summary,
    attempts: [summary],
    createdAt: accepted.acceptedAt,
    updatedAt: accepted.acceptedAt,
  }
  const existing = turns.value.find((item) => item.id === accepted.turnId)
  if (existing) {
    existing.latestAttempt = summary
    if (!existing.attempts.some((item) => item.id === accepted.attemptId)) {
      existing.attempts = [...existing.attempts, summary].sort((a, b) => a.attemptNo - b.attemptNo)
    }
    existing.attemptsCount = Math.max(existing.attemptsCount, existing.attempts.length)
  } else {
    turns.value = [...turns.value, newTurn].sort((a, b) => a.turnNo - b.turnNo)
  }
  const current = session.value
  if (current) {
    if (current.titleSource === 'AUTO' && !hadTurns) {
      current.title = autoTitleForQuestion(question)
    }
    current.turnCount = Math.max(current.turnCount, accepted.turnNo)
    current.updatedAt = accepted.acceptedAt
    current.activeAttempt = {
      attemptId: accepted.attemptId,
      turnId: accepted.turnId,
      attemptNo: accepted.attemptNo,
      status: accepted.status,
      stage: accepted.stage,
      acceptedAt: accepted.acceptedAt,
      streamUrl: accepted.streamUrl,
    }
  }
  stickToBottom.value = true
  controller.beginAccepted(accepted)
}

async function submitQuestion(raw: string): Promise<boolean> {
  const question = raw.trim()
  const epoch = loadEpoch
  if (!question || submitting.value || pageState.value !== 'ready' || !session.value) return false
  if (countCodePoints(question) > 1000) {
    composerError.value = { message: '问题不能超过 1000 字，请适当精简后再发送。', requestId: '' }
    return false
  }
  if (hasActiveAttempt.value) {
    composerNotice.value = '当前会话正在生成回答，请等待完成或先停止后再提问。'
    return false
  }
  if (!scopeValid.value) {
    composerError.value = { message: '当前会话范围不可用，无法继续提问。请新建会话重新选择范围。', requestId: '' }
    return false
  }

  let intent = lastSendIntent
  if (!intent || intent.question !== question) {
    intent = { question, key: newIdempotencyKey() }
    lastSendIntent = intent
  }
  const key = intent.key

  submitting.value = true
  submitNotice.value = ''
  composerError.value = null
  composerNotice.value = ''
  pendingQuestion.value = question
  composerText.value = ''
  stickToBottom.value = true
  void nextTick(autoResizeComposer)

  let accepted: AttemptAccepted | null = null
  for (let round = 1; round <= 2 && !accepted; round += 1) {
    try {
      accepted = await qaApi.ask(sessionId.value, question, key)
    } catch (err) {
      if (epoch !== loadEpoch || pageState.value !== 'ready') {
        submitting.value = false
        pendingQuestion.value = null
        submitNotice.value = ''
        return false
      }
      if (round === 1 && isTransientAskFailure(err)) {
        // One automatic replay with the same key: a lost 202 cannot create a duplicate turn.
        submitNotice.value = '网络或服务响应较慢，正在确认问题是否已提交…'
        const waitMs = isApiError(err) && err.code === 'IDEMPOTENCY_IN_PROGRESS' ? Math.min(3000, Math.max(500, (err.retryAfter ?? 1) * 1000)) : 450
        await wait(waitMs)
        if (epoch !== loadEpoch || pageState.value !== 'ready') {
          submitting.value = false
          pendingQuestion.value = null
          submitNotice.value = ''
          return false
        }
        continue
      }
      submitting.value = false
      pendingQuestion.value = null
      submitNotice.value = ''
      await handleSendFailure(err, question)
      return false
    }
  }
  if (epoch !== loadEpoch || pageState.value !== 'ready' || !accepted) {
    submitting.value = false
    pendingQuestion.value = null
    submitNotice.value = ''
    return false
  }
  submitting.value = false
  pendingQuestion.value = null
  submitNotice.value = ''
  lastSendIntent = null
  applyAcceptedQuestion(question, accepted)
  if ('q' in route.query) void stripQueryQ()
  return true
}

async function handleSendFailure(err: unknown, question: string): Promise<void> {
  // Restore the user's text so a failed send never loses the question.
  composerText.value = question
  void nextTick(autoResizeComposer)
  if (isApiError(err)) {
    if (err.status === 401) {
      lastSendIntent = null
      handleAuthLost()
      return
    }
    if (err.status === 403) {
      lastSendIntent = null
      if (err.code === 'COURSE_DISABLED') enterDisabled()
      else enterForbidden()
      return
    }
    if (err.status === 404) {
      lastSendIntent = null
      enterUnavailable('session')
      return
    }
    if (err.code === 'QA_BUSY') {
      lastSendIntent = null
      composerNotice.value = '当前会话已有回答在进行，已切换至该回答；你的问题已放回输入框，待当前回答结束后可再次发送。'
      ElMessage.warning('当前会话已有回答在进行，已切换至该回答。')
      await recoverFromBusy(err.details)
      return
    }
    if (err.code === 'QA_SCOPE_INVALID' || err.code === 'QA_SCOPE_EMPTY') {
      lastSendIntent = null
      composerError.value = {
        message:
          err.code === 'QA_SCOPE_INVALID'
            ? '会话范围已失效，无法继续提问。请新建会话重新选择范围。'
            : '范围内暂无已发布资料，暂时无法提问。请等待教师发布或新建会话。',
        requestId: err.requestId || '',
        code: err.code,
      }
      if (session.value) {
        session.value = { ...session.value, scopeStatus: err.code === 'QA_SCOPE_INVALID' ? 'INVALID' : 'EMPTY' }
      }
      await refreshSessionScope()
      return
    }
    if (err.code === 'IDEMPOTENCY_IN_PROGRESS') {
      // Keep the same intent/key: the next send replays it instead of creating a duplicate turn.
      composerError.value = {
        message: '上一次提问仍在处理中，请稍候再点一次发送（不会重复提问）。',
        requestId: err.requestId || '',
      }
      return
    }
    if (err.status === 429) {
      lastSendIntent = null
      composerError.value = {
        message: err.retryAfter
          ? `提问过于频繁，请在约 ${err.retryAfter} 秒后重试；你的问题已保留在输入框。`
          : '提问过于频繁，请稍后重试；你的问题已保留在输入框。',
        requestId: err.requestId || '',
      }
      return
    }
    if (err.status === 422) {
      lastSendIntent = null
      composerError.value = {
        message: err.fieldMessage('question') || err.message || '问题不符合要求，请检查后重试。',
        requestId: err.requestId || '',
      }
      return
    }
    if (err.code === 'IDEMPOTENCY_KEY_REUSED' || err.code === 'IDEMPOTENCY_KEY_INVALID' || err.code === 'IDEMPOTENCY_KEY_REQUIRED') {
      lastSendIntent = null
      composerError.value = { message: '请求标识失效，问题已保留在输入框，请再点一次发送。', requestId: err.requestId || '' }
      return
    }
    if (err.status === 0 || err.status >= 500) {
      // Keep the same key: the next manual retry replays the same intent instead of duplicating it.
      composerError.value = {
        message:
          err.status === 0
            ? '网络中断，问题可能尚未提交。已保留问题，请检查网络后再次发送（会自动避免重复提问）。'
            : '服务暂时不可用，问题可能尚未提交。已保留问题，请稍后再次发送（会自动避免重复提问）。',
        requestId: err.requestId || '',
      }
      return
    }
    lastSendIntent = null
    composerError.value = { message: err.message || '提问没有成功，请稍后重试。', requestId: err.requestId || '' }
    return
  }
  composerError.value = { message: '提问请求未确认，已保留问题，请稍后再次发送。', requestId: '' }
}

/* ---------------------------- QA_BUSY / reconciliation ---------------------- */
function summaryDiffers(summary: AttemptSummary, detail: AttemptDetail): boolean {
  return (
    summary.status !== detail.status ||
    summary.stage !== detail.stage ||
    summary.visibility !== detail.visibility ||
    (summary.resultType ?? null) !== (detail.resultType ?? null) ||
    (summary.stopReason ?? null) !== (detail.stopReason ?? null) ||
    (summary.failureCode ?? null) !== (detail.failure?.code ?? null) ||
    !!summary.retryable !== !!detail.retryable ||
    (summary.updatedAt || '') !== (detail.updatedAt || '') ||
    (summary.completedAt ?? null) !== (detail.completedAt ?? null)
  )
}

function mergeServerTurns(items: QaTurnItem[], opts: { allowAddOlder?: boolean } = {}): { added: QaTurnItem[]; latestChanged: string[] } {
  const added: QaTurnItem[] = []
  const latestChanged: string[] = []
  if (!items.length) return { added, latestChanged }
  const minTurnNo = turns.value.length ? Math.min(...turns.value.map((item) => item.turnNo)) : 0
  const existing = new Map(turns.value.map((item) => [item.id, item]))
  for (const item of items) {
    const current = existing.get(item.id)
    if (!current) {
      if (opts.allowAddOlder === false && minTurnNo > 0 && item.turnNo < minTurnNo) continue
      const copy: QaTurnItem = {
        ...item,
        latestAttempt: { ...item.latestAttempt },
        attempts: item.attempts.map((attempt) => ({ ...attempt })),
      }
      turns.value.push(copy)
      existing.set(copy.id, copy)
      added.push(copy)
      continue
    }
    if (current.latestAttempt.id !== item.latestAttempt.id) latestChanged.push(current.id)
    current.question = item.question
    current.attemptsCount = item.attemptsCount
    current.attempts = item.attempts.map((attempt) => ({ ...attempt }))
    current.latestAttempt = { ...item.latestAttempt }
    current.createdAt = item.createdAt
    current.updatedAt = item.updatedAt
  }
  if (added.length) turns.value = [...turns.value].sort((a, b) => a.turnNo - b.turnNo)
  return { added, latestChanged }
}

async function recoverFromBusy(details?: Record<string, unknown> | null): Promise<void> {
  const epoch = loadEpoch
  const activeId = details && typeof details.activeAttemptId === 'string' ? details.activeAttemptId : ''
  const activeTurnId = details && typeof details.activeTurnId === 'string' ? details.activeTurnId : ''
  try {
    const [freshSession, page] = await Promise.all([
      qaApi.getSession(sessionId.value),
      qaApi.listTurns(sessionId.value, { limit: 50 }),
    ])
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    session.value = { ...(session.value as QaSession), ...freshSession }
    const { added, latestChanged } = mergeServerTurns(page.items || [], { allowAddOlder: false })
    const hydrateIds = new Set<string>(added.map((item) => item.latestAttempt.id))
    for (const id of latestChanged) {
      const turn = turns.value.find((item) => item.id === id)
      if (turn) hydrateIds.add(turn.latestAttempt.id)
    }
    if (activeId && turns.value.some((item) => item.latestAttempt.id === activeId)) hydrateIds.add(activeId)
    await hydrateTurnIds([...hydrateIds], epoch)
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    await ensureActiveTurnLoaded(epoch, activeTurnId || freshSession.activeAttempt?.turnId || undefined)
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    if (activeId) {
      const bindable = turns.value.some((item) => item.latestAttempt.id === activeId)
      if (bindable && !controller.runtimeOf(activeId)?.detail) await controller.hydrateAttempt(activeId)
    }
    ensureActiveStream()
    if (epoch === loadEpoch && pageState.value === 'ready' && hasActiveAttempt.value === false) {
      composerNotice.value = '会话状态已刷新；未找到进行中的回答，请重新发送你的问题。'
    }
  } catch (err) {
    if (epoch !== loadEpoch) return
    if (isApiError(err)) {
      if (err.status === 401) {
        handleAuthLost()
        return
      }
      if (err.status === 403) {
        if (err.code === 'COURSE_DISABLED') enterDisabled()
        else enterForbidden()
        return
      }
      if (err.status === 404) {
        enterUnavailable('session')
        return
      }
    }
    composerNotice.value = '当前会话已有回答在进行，但暂时无法同步该回答；请稍后刷新页面。'
  }
}

async function refreshSessionScope(): Promise<void> {
  const epoch = loadEpoch
  try {
    const fresh = await qaApi.getSession(sessionId.value)
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    session.value = { ...(session.value as QaSession), ...fresh }
  } catch (err) {
    if (epoch !== loadEpoch) return
    if (isApiError(err)) {
      if (err.status === 401) handleAuthLost()
      else if (err.status === 403) {
        if (err.code === 'COURSE_DISABLED') enterDisabled()
        else enterForbidden()
      } else if (err.status === 404) enterUnavailable('session')
    }
  }
}

async function refreshScopeFromServer(): Promise<void> {
  if (refreshingScope.value) return
  refreshingScope.value = true
  const epoch = loadEpoch
  try {
    const fresh = await qaApi.getSession(sessionId.value)
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    session.value = { ...(session.value as QaSession), ...fresh }
    if (fresh.scopeStatus === 'VALID') {
      ElMessage.success('范围已恢复，可以继续提问。')
      await nextTick()
      autoResizeComposer()
    } else {
      ElMessage.info('范围状态已刷新，当前仍不可提问。')
    }
  } catch (err) {
    if (epoch !== loadEpoch) return
    if (isApiError(err)) {
      if (err.status === 401) handleAuthLost()
      else if (err.status === 403) {
        if (err.code === 'COURSE_DISABLED') enterDisabled()
        else enterForbidden()
      } else if (err.status === 404) enterUnavailable('session')
      else ElMessage.error(err.message || '刷新范围状态失败，请稍后重试。')
    } else {
      ElMessage.error('刷新范围状态失败，请稍后重试。')
    }
  } finally {
    if (epoch === loadEpoch) refreshingScope.value = false
  }
}

/* -------------------------------- Stop / retry ------------------------------- */
async function handleStop(): Promise<void> {
  const id = activeAttemptId.value
  if (!id || stoppingActive.value || deleting.value) return
  if (!controller.runtimeOf(id)) {
    // Active attempt may live on a turn outside the loaded page: try to bind it first.
    await ensureActiveTurnLoaded(loadEpoch, session.value?.activeAttempt?.turnId)
    ensureActiveStream()
    if (!controller.runtimeOf(id)) {
      ElMessage.info('正在同步当前回答，请稍候再试。')
      await recoverFromBusy()
      return
    }
  }
  await controller.stopAttempt(id)
}

async function handleRetry(turn: QaTurnItem): Promise<void> {
  const previous = turn.latestAttempt
  const rt = controller.runtimeOf(previous.id)
  if (!rt || rt.retrying || rt.retryBlocked || hasActiveAttempt.value || !scopeValid.value) return
  const detail = rt.detail
  if (!detail || !(detail.status === 'FAILED' || detail.status === 'STOPPED')) return
  if (detail.visibility === 'HIDDEN' || isHiddenDetail(detail) || !detail.retryable) return

  rt.retrying = true
  rt.retryError = null
  const keyFor = `${turn.id}:${previous.id}`
  let key = retryKeyByTurn.get(keyFor)
  if (!key) {
    key = newIdempotencyKey()
    retryKeyByTurn.set(keyFor, key)
  }
  const epoch = loadEpoch
  try {
    const accepted = await qaApi.retry(turn.id, previous.id, key)
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    retryKeyByTurn.delete(keyFor)
    rt.retrying = false
    applyRetryAccepted(turn, accepted)
  } catch (err) {
    rt.retrying = false
    if (epoch !== loadEpoch) return
    if (isApiError(err)) {
      if (err.status === 401) {
        handleAuthLost()
        return
      }
      if (err.status === 403) {
        if (err.code === 'COURSE_DISABLED') enterDisabled()
        else enterForbidden()
        return
      }
      if (err.status === 404) {
        enterUnavailable('session')
        return
      }
      if (err.status === 409) {
        retryKeyByTurn.delete(keyFor)
        if (err.code === 'RETRY_SNAPSHOT_INVALID') {
          rt.retryBlocked = true
          rt.retryError = { message: '原作答依据的资料或访问范围已变化，无法重试，请重新提问。', requestId: err.requestId || '' }
          ElMessage.warning('原作答依据的资料或范围已变化，无法重试，请重新提问。')
          await controller.recheckAttempt(previous.id)
          return
        }
        if (err.code === 'QA_NOT_RETRYABLE') {
          rt.retryError = { message: '当前回答状态已变化，本次回答不可重试，已刷新最新状态。', requestId: err.requestId || '' }
          ElMessage.warning('当前回答状态已变化，已刷新最新状态。')
          await controller.recheckAttempt(previous.id)
          await recoverFromBusy()
          return
        }
        if (err.code === 'ATTEMPT_STATE_CONFLICT') {
          rt.retryError = { message: '该轮次已有新的尝试，已刷新最新状态。', requestId: err.requestId || '' }
          ElMessage.warning('该轮次已有新的尝试，已刷新最新状态。')
          await recoverFromBusy(err.details)
          return
        }
        if (err.code === 'QA_BUSY') {
          rt.retryError = null
          ElMessage.warning('当前会话已有回答在进行，已切换至该回答。')
          await recoverFromBusy(err.details)
          return
        }
        if (err.code === 'IDEMPOTENCY_IN_PROGRESS') {
          retryKeyByTurn.set(keyFor, key)
          rt.retryError = { message: '上一次重试仍在处理中，请稍候再点一次（不会重复创建尝试）。', requestId: err.requestId || '' }
          return
        }
        if (err.code === 'IDEMPOTENCY_KEY_REUSED') {
          retryKeyByTurn.delete(keyFor)
          rt.retryError = { message: '请求冲突，已准备重新提交，请再试一次。', requestId: err.requestId || '' }
          return
        }
        if (err.code === 'QA_SCOPE_INVALID' || err.code === 'QA_SCOPE_EMPTY') {
          rt.retryError = { message: '当前会话范围不可用，无法重试；请新建会话后重新提问。', requestId: err.requestId || '' }
          await refreshSessionScope()
          return
        }
        rt.retryError = { message: err.message || '重试没有成功，请稍后重试。', requestId: err.requestId || '' }
        return
      }
      if (err.status === 429) {
        rt.retryError = {
          message: err.retryAfter ? `重试过于频繁，请在约 ${err.retryAfter} 秒后重试。` : '重试过于频繁，请稍后重试。',
          requestId: err.requestId || '',
        }
        return
      }
      if (err.status === 0 || err.status >= 500) {
        // Ambiguous: keep the same key so a manual retry replays safely.
        rt.retryError = {
          message: '重试请求未确认，已保留请求标识，请稍后再点一次重试（不会重复创建尝试）。',
          requestId: err.requestId || '',
        }
        return
      }
      retryKeyByTurn.delete(keyFor)
      rt.retryError = { message: err.message || '重试没有成功，请稍后重试。', requestId: err.requestId || '' }
      return
    }
    rt.retryError = { message: '重试没有成功，请稍后重试。', requestId: '' }
  }
}

function applyRetryAccepted(turn: QaTurnItem, accepted: AttemptAccepted): void {
  const summary = summaryFromAccepted(accepted)
  if (!turn.attempts.some((item) => item.id === accepted.attemptId)) {
    turn.attempts = [...turn.attempts, summary].sort((a, b) => a.attemptNo - b.attemptNo)
  }
  turn.attemptsCount = Math.max(turn.attemptsCount, turn.attempts.length)
  turn.latestAttempt = summary
  turn.updatedAt = accepted.acceptedAt
  const current = session.value
  if (current) {
    current.activeAttempt = {
      attemptId: accepted.attemptId,
      turnId: accepted.turnId,
      attemptNo: accepted.attemptNo,
      status: accepted.status,
      stage: accepted.stage,
      acceptedAt: accepted.acceptedAt,
      streamUrl: accepted.streamUrl,
    }
    current.turnCount = Math.max(current.turnCount, turn.turnNo)
    current.updatedAt = accepted.acceptedAt
  }
  const isLastTurn = turns.value[turns.value.length - 1]?.id === turn.id
  if (isLastTurn) stickToBottom.value = true
  controller.beginAccepted(accepted)
}

async function retryLoad(turn: QaTurnItem): Promise<void> {
  const rt = controller.runtimeOf(turn.latestAttempt.id)
  if (rt) {
    rt.loadError = null
    rt.loadErrorRequestId = ''
  }
  await controller.hydrateAttempt(turn.latestAttempt.id)
  ensureActiveStream()
}

async function reverifyAttempt(turn: QaTurnItem): Promise<void> {
  const rt = controller.runtimeOf(turn.latestAttempt.id)
  if (rt) rt.recheckError = null
  await controller.recheckAttempt(turn.latestAttempt.id)
  ensureActiveStream()
}

async function resumeRecovery(attemptId: string): Promise<void> {
  await controller.resumeAttempt(attemptId)
}

/* --------------------------------- Citations -------------------------------- */
function findAttemptByCitation(citationId: string): string {
  if (!citationId) return ''
  for (const turn of turns.value) {
    const detail = controller.runtimeOf(turn.latestAttempt.id)?.detail
    if (detail?.answer?.citations?.some((item) => item.citationId === citationId)) return turn.latestAttempt.id
  }
  return ''
}

function openCitation(turn: QaTurnItem, citation: CitationSummary): void {
  const detail = detailOf(turn)
  if (!detail || detail.status !== 'COMPLETED' || isHiddenDetail(detail) || answerState(turn) !== 'completed') return
  citationContext.value = { attemptId: turn.latestAttempt.id, citationId: citation.citationId, refNo: citation.refNo }
  citationRefNo.value = citation.refNo
  citationId.value = citation.citationId
  citationOpen.value = true
}

function openCitationByRef(turn: QaTurnItem, refNo: number): void {
  const detail = detailOf(turn)
  if (!detail || detail.status !== 'COMPLETED' || isHiddenDetail(detail) || answerState(turn) !== 'completed') return
  const found = detail.answer?.citations?.find((item) => item.refNo === refNo)
  if (!found) return
  openCitation(turn, found)
}

function handleCitationExpired(payload: CitationExpiredPayload): void {
  // The drawer also emits close; capture the owning attempt before closing resets context.
  const context = citationContext.value
  citationOpen.value = false
  citationId.value = null
  citationRefNo.value = null
  const attemptId = context?.attemptId || findAttemptByCitation(payload.citationId || '')
  if (!attemptId) {
    citationContext.value = null
    return
  }
  controller.markSourceExpired(attemptId, payload.code)
  const message =
    payload.code === 'CITATION_SOURCE_DELETED'
      ? '引用的资料已删除，该回答已隐藏且不可恢复。'
      : '引用的资料已撤回，该回答已隐藏；资料恢复后可刷新查看。'
  ElMessage.warning(message)
  setAnnouncement(message)
  void (async () => {
    await controller.recheckAttempt(attemptId)
    if (citationContext.value?.attemptId === attemptId) citationContext.value = null
  })()
}

/* --------------------------------- Calibration ------------------------------ */
function startCalibration(): void {
  stopCalibration()
  calibrationTimer = window.setInterval(() => {
    if (document.visibilityState === 'visible') void calibrate()
  }, 30_000)
}

function stopCalibration(): void {
  if (calibrationTimer !== null) {
    window.clearInterval(calibrationTimer)
    calibrationTimer = null
  }
}

function onWindowFocus(): void {
  void calibrate()
}

function onVisibilityChange(): void {
  if (document.visibilityState === 'visible') void calibrate()
}

async function calibrate(): Promise<void> {
  if (
    pageState.value !== 'ready' ||
    calibrating ||
    submitting.value ||
    deleting.value ||
    initialHydrating.value ||
    loadingEarlier.value ||
    refreshingScope.value
  ) {
    return
  }
  if (document.visibilityState === 'hidden') return
  const now = Date.now()
  if (now - lastCalibrationAt < 3500) return
  lastCalibrationAt = now
  calibrating = true
  const epoch = loadEpoch
  try {
    const [freshSession, page] = await Promise.all([
      qaApi.getSession(sessionId.value),
      qaApi.listTurns(sessionId.value, { limit: 50 }),
    ])
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    session.value = { ...(session.value as QaSession), ...freshSession }
    await reconcileCalibrationTurns(page.items || [], epoch)
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    await ensureActiveTurnLoaded(epoch, freshSession.activeAttempt?.turnId)
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    ensureActiveStream()
  } catch (err) {
    if (epoch !== loadEpoch) return
    if (isApiError(err)) {
      if (err.status === 401) handleAuthLost()
      else if (err.status === 403) {
        if (err.code === 'COURSE_DISABLED') enterDisabled()
        else enterForbidden()
      } else if (err.status === 404) enterUnavailable('session')
    }
    // Transient background failure: keep the current view; the next focus/interval retries.
  } finally {
    calibrating = false
  }
}

async function reconcileCalibrationTurns(items: QaTurnItem[], epoch: number): Promise<void> {
  const { added, latestChanged } = mergeServerTurns(items, { allowAddOlder: false })
  const toHydrate = new Set<string>()
  for (const turn of added) toHydrate.add(turn.latestAttempt.id)
  for (const id of latestChanged) {
    const turn = turns.value.find((item) => item.id === id)
    if (turn) toHydrate.add(turn.latestAttempt.id)
  }
  for (const turn of turns.value) {
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    const summary = turn.latestAttempt
    if (toHydrate.has(summary.id)) continue
    if (summary.status === 'STOPPED' && summary.stopReason === 'ACCESS_REVOKED') {
      const rt = controller.runtimeOf(summary.id)
      if (!rt?.accessRevoked) await controller.recheckAttempt(summary.id)
      continue
    }
    if (isHiddenSummary(summary)) {
      const rt = controller.runtimeOf(summary.id)
      if (rt?.detail && isHiddenDetail(rt.detail) && rt.detail.hiddenReason === (summary.hiddenReason || 'SOURCE_WITHDRAWN')) continue
      if (rt?.detail) {
        controller.applyHiddenSummary(summary)
        await controller.recheckAttempt(summary.id)
      } else {
        toHydrate.add(summary.id)
      }
      continue
    }
    const rt = controller.runtimeOf(summary.id)
    if (!rt?.detail) {
      toHydrate.add(summary.id)
      continue
    }
    if (isActiveStatus(summary.status)) {
      if (rt.detail && (isTerminalStatus(rt.detail.status) || isHiddenDetail(rt.detail))) {
        await controller.recheckAttempt(summary.id)
      }
      continue
    }
    // Terminal + visible according to the server.
    if (rt.accessRevoked || isHiddenDetail(rt.detail)) {
      await controller.recheckAttempt(summary.id)
      continue
    }
    if (isActiveStatus(rt.detail.status)) {
      await controller.recheckAttempt(summary.id)
      continue
    }
    if (summaryDiffers(summary, rt.detail)) await controller.recheckAttempt(summary.id)
  }
  // Previously loaded rows outside the server's 50-row window: re-GET to detect HIDDEN.
  const covered = new Set(items.map((item) => item.id))
  for (const turn of turns.value) {
    if (epoch !== loadEpoch || pageState.value !== 'ready') return
    if (covered.has(turn.id) || toHydrate.has(turn.latestAttempt.id)) continue
    await controller.recheckAttempt(turn.latestAttempt.id)
  }
  if (toHydrate.size) await hydrateTurnIds([...toHydrate], epoch)
  ensureActiveStream()
}

/* ----------------------------------- Rename --------------------------------- */
const {
  open: renameOpen,
  title: renameTitle,
  error: renameError,
  errorRequestId: renameErrorRequestId,
  saving: renaming,
  inputEl: renameInputEl,
  codePointLength: renameLength,
  invalidReason: renameInvalidReason,
  canSave: canRename,
  openFor: openRenameFor,
  toggle: toggleRenameDialog,
  close: closeRenameDialog,
  submit: submitRename,
} = useQaSessionRename({
  onUpdated: (updated) => {
    if (session.value) {
      Object.assign(session.value, updated)
    }
  },
  onGone: () => enterUnavailable('session'),
  onDisabled: () => enterDisabled(),
})

function openRename(): void {
  if (!session.value || deleting.value) return
  openRenameFor({ id: session.value.id, title: session.value.title })
}

function onRenameEnter(event: KeyboardEvent): void {
  if (event.isComposing) return
  event.preventDefault()
  void submitRename()
}

/* ----------------------------------- Delete --------------------------------- */
async function handleDeleteSession(): Promise<void> {
  if (deleting.value || !session.value) return
  const targetId = session.value.id
  const confirmed = await confirmDeleteSession(session.value.title)
  if (!confirmed) return
  deleting.value = true
  const epoch = loadEpoch
  try {
    await qaApi.deleteSession(targetId, newIdempotencyKey())
    ElMessage.success('会话已删除。')
    // Stop reading the stream (never call G10 on delete); clear content before leaving.
    loadEpoch += 1
    stopCalibration()
    controller.cancelAll()
    closeCitationDrawer()
    renameOpen.value = false
    turns.value = []
    session.value = null
    await router.replace(qaHomePath.value)
  } catch (err) {
    if (epoch !== loadEpoch) return
    if (isApiError(err)) {
      if (err.status === 401) {
        handleAuthLost()
        return
      }
      if (err.status === 404) {
        ElMessage.info('会话不存在或已被删除。')
        loadEpoch += 1
        stopCalibration()
        controller.cancelAll()
        closeCitationDrawer()
        turns.value = []
        session.value = null
        await router.replace(qaHomePath.value)
        return
      }
      if (err.status === 403) {
        if (err.code === 'COURSE_DISABLED') enterDisabled()
        else enterForbidden()
        return
      }
      if (err.status === 429) {
        ElMessage.error(err.retryAfter ? `操作过于频繁，请在约 ${err.retryAfter} 秒后重试。` : '操作过于频繁，请稍后重试。')
        return
      }
      ElMessage.error(err.message || '删除会话没有成功，请稍后重试。')
      return
    }
    ElMessage.error('删除会话没有成功，请检查网络后重试。')
  } finally {
    deleting.value = false
  }
}

/* ----------------------------------- Helpers -------------------------------- */
function copyReq(requestId: string): void {
  if (!requestId) return
  void copyText(requestId).then((ok) => {
    if (ok) ElMessage.success('请求号已复制。')
    else ElMessage.error('复制失败，请手动选择请求号复制。')
  })
}

function scopeChipLabel(count: number): string {
  return count > 0 ? `另有 ${count} 个知识库已失效` : ''
}

const missingKbCount = computed(() => {
  const current = session.value
  if (!current) return 0
  return Math.max(0, current.knowledgeBaseIds.length - current.knowledgeBases.length)
})

/* ------------------------------------ Watch --------------------------------- */
watch(
  () => `${courseId.value}::${sessionId.value}`,
  () => {
    void loadPage()
  },
  { immediate: true },
)

watch(
  [() => route.query.q, pageState],
  ([raw, state]) => {
    if (state !== 'ready') return
    if (typeof raw === 'string' && raw.trim()) {
      void autoSendFromQuery(loadEpoch)
    }
  },
  { immediate: true, flush: 'post' },
)

watch(followTick, () => {
  if (pageState.value !== 'ready' || suspendFollow) return
  if (stickToBottom.value) scrollToBottom()
})

watch(
  composerText,
  () => {
    void nextTick(autoResizeComposer)
  },
  { flush: 'post' },
)

/* --------------------------- ?q= auto-send (from home) ---------------------- */
async function stripQueryQ(): Promise<void> {
  if (!('q' in route.query)) return
  const nextQuery: Record<string, string | string[]> = {}
  for (const [key, value] of Object.entries(route.query)) {
    if (key === 'q' || value === undefined) continue
    if (typeof value === 'string') nextQuery[key] = value
    else if (Array.isArray(value)) nextQuery[key] = value.filter((item): item is string => typeof item === 'string')
  }
  try {
    await router.replace({ path: route.path, query: nextQuery })
  } catch {
    /* If the URL cannot be cleaned, the duplicate guard below still prevents a second send. */
  }
}

async function autoSendFromQuery(epoch: number): Promise<void> {
  const raw = route.query.q
  const value = Array.isArray(raw) ? raw[0] : raw
  if (typeof value !== 'string') return
  const question = value.trim()
  if (!question) {
    await stripQueryQ()
    return
  }
  const guardKey = `${sessionId.value}:${question}`
  if (autoQAttemptedFor === guardKey) return
  if (epoch !== loadEpoch || pageState.value !== 'ready') return
  autoQAttemptedFor = guardKey
  // Already accepted (e.g. response lost, then refresh): never auto-send the same question twice.
  if (turns.value.some((turn) => turn.question.trim() === question)) {
    await stripQueryQ()
    return
  }
  if (countCodePoints(question) > 1000) {
    composerText.value = question
    composerError.value = { message: '预填的问题超过 1000 字，已放入输入框，请删减后再发送。', requestId: '' }
    await stripQueryQ()
    return
  }
  if (session.value && session.value.scopeStatus !== 'VALID') {
    composerText.value = question
    composerError.value = { message: '当前会话范围不可用，无法自动发送预填问题。请新建会话后再提问。', requestId: '' }
    return
  }
  await nextTick()
  if (epoch !== loadEpoch || pageState.value !== 'ready') return
  await submitQuestion(question)
}

/* ---------------------------------- Mounting -------------------------------- */
onMounted(() => {
  window.addEventListener('focus', onWindowFocus)
  document.addEventListener('visibilitychange', onVisibilityChange)
  if (pageState.value === 'ready') startCalibration()
})

onBeforeUnmount(() => {
  loadEpoch += 1
  stopCalibration()
  window.removeEventListener('focus', onWindowFocus)
  document.removeEventListener('visibilitychange', onVisibilityChange)
  if (scrollRaf !== null) {
    cancelAnimationFrame(scrollRaf)
    scrollRaf = null
  }
  controller.dispose()
})
</script>

<template>
  <div class="qa-session-root">
    <!-- Boot skeleton -->
    <div v-if="pageState === 'booting'" class="page-shell qa-session-boot" aria-busy="true">
      <div class="boot-head">
        <div class="skeleton sk-line w22 small"></div>
        <div class="skeleton sk-line w48 title"></div>
        <div class="skeleton sk-line w62"></div>
      </div>
      <div class="boot-thread">
        <div class="boot-q"><div class="skeleton sk-line w60"></div></div>
        <div class="boot-a">
          <div class="skeleton boot-avatar"></div>
          <div class="boot-card">
            <div class="skeleton sk-line w24 small"></div>
            <div class="skeleton sk-line w82"></div>
            <div class="skeleton sk-line w74"></div>
            <div class="skeleton sk-line w55"></div>
          </div>
        </div>
        <div class="boot-q short"><div class="skeleton sk-line w42"></div></div>
        <div class="boot-a">
          <div class="skeleton boot-avatar"></div>
          <div class="boot-card">
            <div class="skeleton sk-line w24 small"></div>
            <div class="skeleton sk-line w68"></div>
            <div class="skeleton sk-line w52"></div>
          </div>
        </div>
      </div>
      <span class="sr-only">正在加载会话…</span>
    </div>

    <!-- Course disabled -->
    <div v-else-if="pageState === 'disabled'" class="page-shell narrow">
      <div class="card qa-state-card">
        <div class="state-icon warning"><TriangleAlert /></div>
        <span class="eyebrow">COURSE DISABLED</span>
        <h1>{{ course?.name || '当前课程' }} 已停用</h1>
        <p>课程停用期间无法查看会话正文、引用或继续提问。课程恢复后，有效成员可以重新访问；已经中止的回答不会自动继续生成。</p>
        <div class="state-actions">
          <button class="btn primary" type="button" @click="loadPage"><RefreshCw />重新加载</button>
          <RouterLink class="btn outline" :to="qaHomePath"><ArrowLeft />返回问答首页</RouterLink>
          <RouterLink class="btn ghost" to="/courses"><BookOpen />我的课程</RouterLink>
        </div>
        <p class="state-note">停用期间不会展示任何旧回答或引用；恢复后请重新核对当前生效版本。</p>
      </div>
    </div>

    <!-- No permission -->
    <div v-else-if="pageState === 'forbidden'" class="page-shell narrow">
      <div class="card qa-state-card">
        <div class="state-icon warning"><LockKeyhole /></div>
        <span class="eyebrow">FORBIDDEN</span>
        <h1>当前账号无权访问此会话</h1>
        <p>问答会话仅所有者本人可读写，教师与其他同学都无法查看你的会话；管理员也不能访问任何会话内容。</p>
        <div class="state-actions">
          <RouterLink class="btn primary" :to="qaHomePath"><ArrowLeft />返回问答首页</RouterLink>
          <RouterLink class="btn outline" :to="coursePath"><BookOpen />返回课程</RouterLink>
        </div>
      </div>
    </div>

    <!-- Unavailable: deleted / not owner / course missing -->
    <div v-else-if="pageState === 'unavailable'" class="page-shell narrow">
      <div class="card qa-state-card">
        <div class="state-icon danger"><ArchiveX /></div>
        <span class="eyebrow">SESSION UNAVAILABLE</span>
        <h1>{{ unavailableKind === 'course' ? '课程不存在或你无权访问' : '会话不可用' }}</h1>
        <p v-if="unavailableKind === 'course'">请确认你已通过有效邀请码加入这门课程，或返回“我的课程”重新选择。</p>
        <p v-else>该会话不存在、已被删除，或你已无权访问。为避免泄露内容，不区分具体原因；相关正文与引用已从本页清除。</p>
        <div class="state-actions">
          <RouterLink class="btn primary" :to="qaHomePath"><MessagesSquare />返回问答首页</RouterLink>
          <RouterLink class="btn outline" :to="coursePath"><BookOpen />返回课程</RouterLink>
          <RouterLink class="btn ghost" to="/courses"><ArrowLeft />我的课程</RouterLink>
        </div>
        <p class="state-note">旧链接与被删除会话中的引用会立即失效；删除的会话将在 24 小时内完成清理，且不可恢复。</p>
      </div>
    </div>

    <!-- Load failed (transient / auth-lost fallback) -->
    <div v-else-if="pageState === 'error'" class="page-shell narrow">
      <div class="card qa-state-card">
        <div class="state-icon danger"><TriangleAlert /></div>
        <span class="eyebrow">LOAD FAILED</span>
        <h1>会话页面加载失败</h1>
        <p>{{ loadError || '暂时无法加载会话，请稍后重试。' }}</p>
        <p v-if="loadErrorRequestId" class="state-request">
          <span>请求号</span>
          <code class="request-id">{{ loadErrorRequestId }}</code>
          <button class="copy-btn" type="button" aria-label="复制请求号" @click="copyReq(loadErrorRequestId)"><Copy />复制</button>
        </p>
        <div class="state-actions">
          <button class="btn primary" type="button" @click="loadPage"><RefreshCw />重新加载</button>
          <RouterLink class="btn outline" :to="qaHomePath"><ArrowLeft />返回问答首页</RouterLink>
          <RouterLink class="btn ghost" :to="coursePath"><BookOpen />返回课程</RouterLink>
        </div>
        <p class="state-note">加载失败不会把错误显示成“证据不足”；本页不会保留上一次的旧回答。</p>
      </div>
    </div>

    <!-- Ready session -->
    <template v-else-if="pageState === 'ready' && session">
      <div class="qa-session-page">
        <!-- Header -->
        <header class="session-head">
          <div class="session-head-main">
            <div class="session-crumbs">
              <RouterLink :to="qaHomePath" class="crumb-link"><ArrowLeft />智能问答</RouterLink>
              <ChevronRight class="crumb-sep" aria-hidden="true" />
              <span>会话</span>
              <span class="crumb-dot" aria-hidden="true"></span>
              <span>共 {{ session.turnCount }} 轮</span>
              <span class="crumb-dot" aria-hidden="true"></span>
              <time :datetime="session.updatedAt" :title="`最近更新：${formatFullDateTime(session.updatedAt)}`">更新于 {{ timeAgo(session.updatedAt) }}</time>
            </div>
            <div class="session-title-row">
              <h1 class="session-title" :title="session.title">{{ session.title }}</h1>
              <button class="icon-btn title-edit" type="button" aria-label="重命名会话" title="重命名会话" :disabled="deleting" @click="openRename">
                <Pencil />
              </button>
              <span class="badge tone-violet title-badge"><Sparkles />AI 学习助手</span>
            </div>
            <div class="scope-row">
              <span class="scope-caption"><Layers />问答范围</span>
              <span v-for="kb in session.knowledgeBases" :key="kb.id" class="scope-chip"><FolderOpen />{{ kb.name }}</span>
              <span v-if="session.knowledgeBases.length === 0" class="scope-chip is-missing"><TriangleAlert />范围内的知识库不可用</span>
              <span v-if="missingKbCount > 0" class="scope-chip is-missing"><TriangleAlert />{{ scopeChipLabel(missingKbCount) }}</span>
              <span class="scope-fixed"><LockKeyhole />范围创建后固定，新问题按当前生效版本重新检索</span>
            </div>
          </div>
          <div class="session-actions">
            <button class="btn ghost sm" type="button" :disabled="deleting" @click="openRename"><Pencil />重命名</button>
            <button class="btn ghost sm danger-text" type="button" :disabled="deleting" @click="handleDeleteSession">
              <LoaderCircle v-if="deleting" class="spin" /><Trash2 v-else />删除
            </button>
            <RouterLink class="btn outline sm" :to="qaHomePath"><MessagesSquare />问答首页</RouterLink>
            <RouterLink class="btn ghost sm" :to="coursePath"><BookOpen />课程</RouterLink>
          </div>
        </header>

        <!-- Scope invalid / empty -->
        <div v-if="session.scopeStatus !== 'VALID'" class="scope-alert" :class="session.scopeStatus === 'INVALID' ? 'danger' : 'warning'" role="alert">
          <TriangleAlert />
          <div class="scope-alert-body">
            <b>{{ session.scopeStatus === 'INVALID' ? '会话范围已失效，无法继续提问' : '范围内的知识库暂无已发布资料' }}</b>
            <p v-if="session.scopeStatus === 'INVALID'">固定范围中的部分知识库已删除或不再可访问。历史回答仍可回看，请新建会话重新选择范围。</p>
            <p v-else>固定知识库中当前没有已发布生效的资料。可以等待教师发布后点击“刷新状态”，或新建会话调整范围。</p>
          </div>
          <div class="scope-alert-actions">
            <RouterLink class="btn primary sm" :to="qaHomePath"><MessageSquarePlus />新建会话</RouterLink>
            <button class="btn outline sm" type="button" :disabled="refreshingScope" @click="refreshScopeFromServer">
              <LoaderCircle v-if="refreshingScope" class="spin" /><RefreshCw v-else />刷新状态
            </button>
          </div>
        </div>

        <!-- Thread -->
        <div ref="threadEl" class="thread-scroll" @scroll.passive="onThreadScroll">
          <div class="thread-inner">
            <div class="thread-top">
              <button v-if="nextBeforeTurnNo !== null" class="btn ghost sm load-earlier-btn" type="button" :disabled="loadingEarlier" @click="loadEarlier">
                <LoaderCircle v-if="loadingEarlier" class="spin" /><History v-else />{{ loadingEarlier ? '正在加载更早轮次…' : '加载更早轮次' }}
              </button>
              <span v-else-if="turns.length > 0 && !initialHydrating" class="thread-top-note"><Check />已加载全部轮次</span>
              <span v-if="initialHydrating && turns.length > 0" class="thread-sync" role="status"><LoaderCircle class="spin" />正在同步回答内容…</span>
            </div>

            <div v-if="earlierError" class="inline-alert error" role="alert">
              <TriangleAlert />
              <span>{{ earlierError }}</span>
              <button class="link-btn" type="button" @click="loadEarlier">重试</button>
            </div>

            <!-- Empty thread -->
            <div v-if="turns.length === 0 && !submitting" class="thread-empty">
              <div class="empty-art" aria-hidden="true"><img src="/assistant.svg" alt="" width="178" height="99" /></div>
              <span class="eyebrow"><Sparkles />READY WHEN YOU ARE</span>
              <h2>开始你的第一次提问</h2>
              <p>当前会话范围已固定。输入问题后，AI 会基于课程已发布资料检索、生成并核验引用；重要结论请点开引用核对原文。</p>
              <div v-if="suggestions.length && session.scopeStatus === 'VALID'" class="empty-prompts">
                <button v-for="item in suggestions.slice(0, 3)" :key="item.question" class="empty-prompt" type="button" @click="fillPrompt(item.question)">
                  <Lightbulb /><span>{{ item.question }}</span><ArrowUpRight />
                </button>
              </div>
              <p v-if="session.scopeStatus !== 'VALID'" class="empty-note"><Info />当前范围不可用，请先新建会话或刷新范围状态。</p>
            </div>

            <!-- Turns -->
            <article v-for="turn in turns" :key="turn.id" class="turn">
              <div class="turn-question">
                <div class="q-meta">
                  <span class="turn-tag">第 {{ turn.turnNo }} 轮</span>
                  <span v-if="turn.latestAttempt.attemptNo > 1" class="attempt-tag">第 {{ turn.latestAttempt.attemptNo }} 次尝试</span>
                  <time :datetime="turn.createdAt" :title="formatFullDateTime(turn.createdAt)">{{ formatDateTime(turn.createdAt) }}</time>
                </div>
                <div class="q-bubble">{{ turn.question }}</div>
              </div>

              <div class="answer-row">
                <div class="assistant-avatar" aria-hidden="true"><Sparkles /></div>
                <div class="answer-card" :class="answerState(turn)" :aria-busy="answerState(turn) === 'active' || answerState(turn) === 'loading'">
                  <!-- loading -->
                  <template v-if="answerState(turn) === 'loading'">
                    <div class="ans-loading" aria-busy="true">
                      <span class="ans-label"><Sparkles />知课 · AI 回答</span>
                      <div class="skeleton sk-line w28 small"></div>
                      <div class="skeleton sk-line w92"></div>
                      <div class="skeleton sk-line w84"></div>
                      <div class="skeleton sk-line w58"></div>
                      <span class="sr-only">正在加载回答内容…</span>
                    </div>
                  </template>

                  <!-- load error -->
                  <template v-else-if="answerState(turn) === 'error'">
                    <div class="ans-error" role="alert">
                      <div class="state-mini-icon danger"><TriangleAlert /></div>
                      <div class="ans-error-main">
                        <h3>回答内容加载失败</h3>
                        <p>{{ rtOf(turn)?.loadError || '暂时无法加载这条回答，请稍后重试。' }}</p>
                        <p v-if="rtOf(turn)?.loadErrorRequestId" class="req-line">
                          <span>请求号</span><code class="request-id">{{ rtOf(turn)?.loadErrorRequestId }}</code>
                          <button class="copy-btn" type="button" aria-label="复制请求号" @click="copyReq(rtOf(turn)?.loadErrorRequestId || '')"><Copy />复制</button>
                        </p>
                        <button class="btn primary sm" type="button" :disabled="rtOf(turn)?.loading" @click="retryLoad(turn)">
                          <LoaderCircle v-if="rtOf(turn)?.loading" class="spin" /><RefreshCw v-else />重新加载回答
                        </button>
                      </div>
                    </div>
                  </template>

                  <!-- access revoked -->
                  <template v-else-if="answerState(turn) === 'access-revoked'">
                    <div class="restricted-card">
                      <div class="restricted-head">
                        <span class="state-mini-icon warning"><ShieldAlert /></span>
                        <div class="restricted-head-copy">
                          <span class="ans-label"><Sparkles />知课 · AI 回答</span>
                          <h3>访问权限已变更</h3>
                        </div>
                        <span class="badge tone-warning">内容已清空</span>
                      </div>
                      <p>你在这门课程中的访问权限发生了变化，这条回答的正文、草稿、来源与引用均已清空。若权限恢复，可重新核对最新状态；失权期间不会继续生成，也不会展示旧内容。</p>
                      <div class="ans-actions">
                        <button v-if="showRetry(turn)" class="btn primary sm" type="button" :disabled="!canRetry(turn)" @click="handleRetry(turn)">
                          <LoaderCircle v-if="rtOf(turn)?.retrying" class="spin" /><RotateCw v-else />{{ rtOf(turn)?.retrying ? '正在重试…' : '重试' }}
                        </button>
                        <button class="btn outline sm" type="button" :disabled="rtOf(turn)?.retrying" @click="reverifyAttempt(turn)"><RefreshCw />重新核对</button>
                        <span class="action-hint">仅在服务端确认权限与快照有效时才会显示重试。</span>
                      </div>
                      <p v-if="rtOf(turn)?.recheckError" class="error-text" role="alert"><TriangleAlert />{{ rtOf(turn)?.recheckError }}</p>
                      <div v-if="rtOf(turn)?.retryError" class="retry-error" role="alert">
                        <TriangleAlert />
                        <div>
                          <span>{{ rtOf(turn)?.retryError?.message }}</span>
                          <button v-if="rtOf(turn)?.retryError?.requestId" class="copy-btn" type="button" @click="copyReq(rtOf(turn)?.retryError?.requestId || '')">请求号 {{ rtOf(turn)?.retryError?.requestId }}<Copy /></button>
                        </div>
                      </div>
                    </div>
                  </template>

                  <!-- hidden -->
                  <template v-else-if="answerState(turn) === 'hidden'">
                    <div class="restricted-card hidden-card">
                      <div class="restricted-head">
                        <span class="state-mini-icon neutral"><ArchiveX /></span>
                        <div class="restricted-head-copy">
                          <span class="ans-label"><Sparkles />知课 · AI 回答</span>
                          <h3>{{ hiddenReasonTitle(hiddenReasonOf(turn)) }}</h3>
                        </div>
                        <span class="badge tone-neutral">已隐藏</span>
                      </div>
                      <p v-if="hiddenReasonOf(turn) === 'SOURCE_DELETED'">相关依据资料已被永久删除，这条回答的正文、引用与来源入口均已隐藏，且不可恢复。</p>
                      <p v-else>相关依据资料当前已撤回，这条回答的正文、引用与来源入口均已隐藏。资料恢复发布后，可点击“刷新查看”重新核对。</p>
                      <div class="ans-actions">
                        <button v-if="hiddenReasonOf(turn) !== 'SOURCE_DELETED'" class="btn outline sm" type="button" :disabled="rtOf(turn)?.retrying" @click="reverifyAttempt(turn)">
                          <RefreshCw />刷新查看
                        </button>
                        <span class="action-hint">撤回恢复后可重新校验；已删除资料不可恢复。</span>
                      </div>
                      <p v-if="rtOf(turn)?.recheckError" class="error-text" role="alert"><TriangleAlert />{{ rtOf(turn)?.recheckError }}</p>
                      <p class="hidden-foot"><LockKeyhole />为保护资料，本卡不展示正文、引用编号、来源列表或引用入口。</p>
                    </div>
                  </template>

                  <!-- failed -->
                  <template v-else-if="answerState(turn) === 'failed'">
                    <div class="ans-head">
                      <div class="ans-id">
                        <span class="ans-dot"><Sparkles /></span>
                        <span class="ans-id-copy">
                          <b>知课 · AI 回答</b>
                          <small>第 {{ detailOf(turn)?.attemptNo }} 次尝试 · {{ formatDateTime(detailOf(turn)?.completedAt || detailOf(turn)?.acceptedAt) }}</small>
                        </span>
                      </div>
                      <span class="badge lg tone-danger"><CircleAlert />生成失败</span>
                    </div>
                    <div class="failure-block">
                      <div class="state-mini-icon danger"><TriangleAlert /></div>
                      <div class="failure-main">
                        <h3>{{ failureHeadline(detailOf(turn)?.failure?.code) }}</h3>
                        <p class="failure-reason">
                          <b>{{ failureLabelOf(detailOf(turn)?.failure?.code) }}</b>
                          <template v-if="detailOf(turn)?.failure?.message"> · {{ detailOf(turn)?.failure?.message }}</template>
                        </p>
                        <p class="failure-desc">本次回答没有完成，未生成可核验的正文或引用。这不代表“证据不足”，也不代表课程资料中没有相关内容。</p>
                        <div class="req-line">
                          <span>请求号</span>
                          <code class="request-id">{{ detailOf(turn)?.requestId }}</code>
                          <button class="copy-btn" type="button" aria-label="复制请求号" @click="copyReq(detailOf(turn)?.requestId || '')"><Copy />复制</button>
                        </div>
                        <div class="ans-actions">
                          <template v-if="showRetry(turn)">
                            <button class="btn primary sm" type="button" :disabled="!canRetry(turn)" @click="handleRetry(turn)">
                              <LoaderCircle v-if="rtOf(turn)?.retrying" class="spin" /><RotateCw v-else />{{ rtOf(turn)?.retrying ? '正在重试…' : '重试' }}
                            </button>
                            <span class="action-hint">重试沿用本轮提问时的资料快照，不新增轮次；结果仍需核验。</span>
                          </template>
                          <span v-else-if="rtOf(turn)?.retryBlocked" class="blocked-note"><Info />原作答依据的资料或范围已变化，无法重试；请重新提问。</span>
                          <span v-else class="blocked-note"><Info />本次尝试不可重试；可以换一种问法，或在下方重新提问。</span>
                        </div>
                        <div v-if="rtOf(turn)?.retryError" class="retry-error" role="alert">
                          <TriangleAlert />
                          <div>
                            <span>{{ rtOf(turn)?.retryError?.message }}</span>
                            <button v-if="rtOf(turn)?.retryError?.requestId" class="copy-btn" type="button" @click="copyReq(rtOf(turn)?.retryError?.requestId || '')">请求号 {{ rtOf(turn)?.retryError?.requestId }}<Copy /></button>
                          </div>
                        </div>
                      </div>
                    </div>
                  </template>

                  <!-- stopped (user) -->
                  <template v-else-if="answerState(turn) === 'stopped'">
                    <div class="ans-head">
                      <div class="ans-id">
                        <span class="ans-dot"><Sparkles /></span>
                        <span class="ans-id-copy">
                          <b>知课 · AI 回答</b>
                          <small>第 {{ detailOf(turn)?.attemptNo }} 次尝试 · {{ formatDateTime(detailOf(turn)?.completedAt || detailOf(turn)?.acceptedAt) }}</small>
                        </span>
                      </div>
                      <span class="badge lg tone-warning"><CircleStop />已停止生成</span>
                    </div>
                    <div class="stop-banner" role="note">
                      <CircleStop />
                      <div>
                        <b>已按你的要求停止生成</b>
                        <p>以下为停止前的草稿，<strong>尚未经过引用核验</strong>，引用编号不可点击，也不会进入后续回答的上下文。</p>
                      </div>
                    </div>
                    <template v-if="stoppedDraftOf(turn)">
                      <div class="draft-block">
                        <div class="draft-label"><span class="badge tone-warning">待核验草稿</span><span class="hint">仅为草稿，不代表完整、正确或已核验的结论。</span></div>
                        <AnswerBody :markdown="stoppedDraftOf(turn)" :interactive-citations="false" :citation-ref-nos="[]" />
                      </div>
                    </template>
                    <p v-else class="muted-line"><Info />已停止生成，停止前尚无可展示的草稿内容。</p>
                    <div class="ans-actions">
                      <template v-if="showRetry(turn)">
                        <button class="btn primary sm" type="button" :disabled="!canRetry(turn)" @click="handleRetry(turn)">
                          <LoaderCircle v-if="rtOf(turn)?.retrying" class="spin" /><RotateCw v-else />{{ rtOf(turn)?.retrying ? '正在重试…' : '重试' }}
                        </button>
                        <span class="action-hint">重试沿用本轮提问时的资料快照，不新增轮次；停止草稿不会进入重试上下文。</span>
                      </template>
                      <span v-else-if="rtOf(turn)?.retryBlocked" class="blocked-note"><Info />原作答依据的资料或范围已变化，无法重试；请重新提问。</span>
                      <span v-else class="blocked-note"><Info />草稿未核验，不可作为结论；如需继续，可换一种问法或重新提问。</span>
                    </div>
                    <div v-if="rtOf(turn)?.retryError" class="retry-error" role="alert">
                      <TriangleAlert />
                      <div>
                        <span>{{ rtOf(turn)?.retryError?.message }}</span>
                        <button v-if="rtOf(turn)?.retryError?.requestId" class="copy-btn" type="button" @click="copyReq(rtOf(turn)?.retryError?.requestId || '')">请求号 {{ rtOf(turn)?.retryError?.requestId }}<Copy /></button>
                      </div>
                    </div>
                  </template>

                  <!-- completed -->
                  <template v-else-if="answerState(turn) === 'completed'">
                    <div class="ans-head">
                      <div class="ans-id">
                        <span class="ans-dot"><Sparkles /></span>
                        <span class="ans-id-copy">
                          <b>知课 · AI 回答</b>
                          <small>第 {{ turn.turnNo }} 轮 · 尝试 #{{ detailOf(turn)?.attemptNo }} · {{ formatDateTime(detailOf(turn)?.completedAt || detailOf(turn)?.acceptedAt) }}</small>
                        </span>
                      </div>
                      <span class="badge lg result-badge" :class="`tone-${resultToneOf(turn)}`" :title="resultHintOf(turn)">
                        <component :is="resultIconOf(turn)" />{{ resultLabelOf(turn) }}
                      </span>
                    </div>

                    <div v-if="versionNoticeOf(turn)" class="notice-banner version" role="note">
                      <History />
                      <div>
                        <b>依据提问时版本</b>
                        <p>本回答依据提问时的资料版本生成，当前生效版本可能已更新；引用保留当时版本，可点开核对，回答并不因此作废。</p>
                      </div>
                    </div>

                    <div v-if="resultTypeOf(turn) === 'CONFLICTING_SOURCES'" class="notice-banner warning" role="note">
                      <Scale />
                      <div>
                        <b>资料之间存在不一致</b>
                        <p>回答已并列呈现不同来源的说法，不代替教师裁决。请以任课教师确认口径为准，并点开引用核对各自原文。</p>
                      </div>
                    </div>

                    <!-- insufficient evidence -->
                    <template v-if="resultTypeOf(turn) === 'INSUFFICIENT_EVIDENCE'">
                      <div class="outcome-empty insufficient">
                        <div class="outcome-icon"><SearchX /></div>
                        <div class="outcome-copy">
                          <h3>现有课程资料不足以回答这个问题</h3>
                          <p>系统已完成检索与核验，但当前生效资料中缺少支持确定结论的依据。这不属于服务故障，也不代表课程没有相关内容。</p>
                          <div v-if="missingPointsOf(turn).length" class="missing-panel">
                            <div class="missing-head"><CircleAlert />资料未覆盖的部分</div>
                            <ul>
                              <li v-for="(point, index) in missingPointsOf(turn)" :key="index">{{ point }}</li>
                            </ul>
                          </div>
                          <p v-else class="muted-line"><Info />现有资料未覆盖回答该问题所需的依据。</p>
                          <div class="outcome-actions">
                            <button class="btn soft sm" type="button" :disabled="deleting" @click="focusComposer(true)"><Pencil />换一种问法</button>
                            <RouterLink class="btn outline sm" :to="qaHomePath"><MessageSquarePlus />新建会话</RouterLink>
                            <RouterLink class="btn ghost sm" :to="searchPath"><Search />查看检索</RouterLink>
                          </div>
                        </div>
                      </div>
                    </template>

                    <!-- needs clarification -->
                    <template v-else-if="resultTypeOf(turn) === 'NEEDS_CLARIFICATION'">
                      <div class="outcome-empty clarify">
                        <div class="outcome-icon info"><CircleHelp /></div>
                        <div class="outcome-copy">
                          <h3>需要你补充信息后才能回答</h3>
                          <p>当前问题还不够明确，系统没有给出确定结论。请补充下面的条件或背景后，直接在下一条消息中继续提问。</p>
                          <div class="clarify-panel">
                            <div class="clarify-label"><CircleHelp />需要补充的信息</div>
                            <p class="clarify-text">{{ clarificationOf(turn) || '请补充更具体的问题条件、对象或背景。' }}</p>
                          </div>
                          <div class="outcome-actions">
                            <button class="btn soft sm" type="button" :disabled="deleting" @click="focusComposer(false)"><Pencil />补充下一条</button>
                            <RouterLink class="btn ghost sm" :to="qaHomePath"><MessageSquarePlus />新建会话</RouterLink>
                          </div>
                        </div>
                      </div>
                    </template>

                    <!-- grounded / partially grounded / conflicting -->
                    <template v-else>
                      <AnswerBody
                        v-if="answerOf(turn)?.markdown"
                        :markdown="answerOf(turn)?.markdown || ''"
                        :interactive-citations="true"
                        :citation-ref-nos="citationRefNosOf(turn)"
                        @cite="openCitationByRef(turn, $event)"
                      />
                      <p v-else class="muted-line"><Info />回答正文为空，暂无可展示的内容。</p>

                      <div v-if="(resultTypeOf(turn) === 'PARTIALLY_GROUNDED' || resultTypeOf(turn) === 'CONFLICTING_SOURCES') && missingPointsOf(turn).length" class="missing-panel">
                        <div class="missing-head"><CircleAlert />资料未覆盖的部分</div>
                        <ul>
                          <li v-for="(point, index) in missingPointsOf(turn)" :key="index">{{ point }}</li>
                        </ul>
                      </div>

                      <section v-if="citationsOf(turn).length" class="sources" aria-label="引用来源">
                        <div class="sources-head">
                          <span><BookOpen />引用来源</span>
                          <small>{{ citationsOf(turn).length }} 处 · 点击编号或来源可核对原文</small>
                        </div>
                        <ul class="source-list">
                          <li v-for="citation in citationsOf(turn)" :key="citation.citationId">
                            <button class="source-item" type="button" :aria-label="`查看引用 ${citation.refNo}：${citation.title}`" @click="openCitation(turn, citation)">
                              <span class="ref-no">[{{ citation.refNo }}]</span>
                              <span class="source-main">
                                <span class="source-title">{{ citation.title }}</span>
                                <span class="source-meta">
                                  <span class="badge" :class="citation.versionRelation === 'HISTORICAL' ? 'tone-warning' : 'tone-success'">
                                    <History v-if="citation.versionRelation === 'HISTORICAL'" /><ShieldCheck v-else />
                                    {{ citation.versionRelation === 'HISTORICAL' ? '历史版本' : '当前版本' }}
                                  </span>
                                  <span>v{{ citation.versionNo }}</span>
                                  <i aria-hidden="true">·</i>
                                  <span><MapPin />{{ citation.locatorLabel }}</span>
                                </span>
                              </span>
                              <ChevronRight class="source-chevron" aria-hidden="true" />
                            </button>
                          </li>
                        </ul>
                        <p v-if="hasHistoricalCitation(turn)" class="source-note"><History />历史版本引用保留提问时的原文与定位；当前生效版本号请点开引用查看。</p>
                      </section>
                      <p v-else class="no-source-note"><Info />本回答没有可展示的引用来源。</p>
                    </template>

                    <p v-if="showFixedDisclaimer(turn)" class="ai-disclaimer" role="note">
                      <Info />AI 依据课程资料生成，请核对引用原文；不构成教师正式答复或成绩认定。
                    </p>
                  </template>

                  <!-- active / streaming -->
                  <template v-else-if="answerState(turn) === 'active'">
                    <div class="ans-head">
                      <div class="ans-id">
                        <span class="ans-dot"><Sparkles /></span>
                        <span class="ans-id-copy">
                          <b>知课 · AI 回答</b>
                          <small>第 {{ turn.turnNo }} 轮 · 尝试 #{{ detailOf(turn)?.attemptNo ?? turn.latestAttempt.attemptNo }}</small>
                        </span>
                      </div>
                      <span v-if="rtOf(turn)?.recovering" class="badge lg tone-warning"><LoaderCircle class="spin" />恢复中</span>
                      <span v-else class="badge lg tone-info"><LoaderCircle class="spin" />{{ stageViewOf(turn).label }}</span>
                    </div>

                    <div class="stage-strip" role="status" aria-live="polite">
                      <ol class="stage-steps" aria-label="回答进度">
                        <li v-for="(step, index) in ACTIVE_STAGE_STEPS" :key="step" :class="{ done: stageViewOf(turn).step > index, current: stageViewOf(turn).step === index }">
                          <span class="stage-dot" aria-hidden="true"><Check v-if="stageViewOf(turn).step > index" /><i v-else></i></span>
                          <span>{{ step }}</span>
                        </li>
                      </ol>
                      <p class="stage-hint">{{ stageViewOf(turn).hint }}</p>
                    </div>

                    <div v-if="rtOf(turn)?.recovering" class="recover-note" role="status">
                      <LoaderCircle class="spin" />
                      <div>
                        <b>{{ rtOf(turn)?.recoveryText || '恢复中，正在按已保存状态同步…' }}</b>
                        <p>已保留当前草稿并标记为可能不完整；不会重发问题，也不会把恢复中当作失败。</p>
                      </div>
                    </div>
                    <div v-else-if="rtOf(turn)?.recoveryExhausted" class="recover-note danger" role="alert">
                      <TriangleAlert />
                      <div>
                        <b>事件流连接中断，已暂停自动恢复</b>
                        <p>{{ rtOf(turn)?.recoveryText || '当前草稿可能不完整，请重新同步服务端已保存状态。' }}</p>
                        <button class="btn outline sm" type="button" @click="resumeRecovery(turn.latestAttempt.id)"><RefreshCw />重新同步</button>
                      </div>
                    </div>

                    <template v-if="rtOf(turn)?.draft">
                      <div class="draft-label">
                        <span class="badge tone-warning">待核验草稿</span>
                        <span class="hint">生成中的内容尚未核验，引用编号不可点击；最终回答以完成为准。</span>
                      </div>
                      <AnswerBody :markdown="rtOf(turn)?.draft || ''" :interactive-citations="false" :citation-ref-nos="[]" />
                    </template>
                    <div v-else class="thinking">
                      <div class="thinking-dots" aria-hidden="true"><i></i><i></i><i></i></div>
                      <p>{{ stageViewOf(turn).thinking || '正在处理你的问题…' }}</p>
                      <div class="thinking-lines" aria-hidden="true">
                        <div class="skeleton sk-line w84"></div>
                        <div class="skeleton sk-line w70"></div>
                        <div class="skeleton sk-line w46"></div>
                      </div>
                    </div>

                    <div v-if="rtOf(turn)?.provisionalSources?.length" class="provisional-sources">
                      <div class="provisional-head"><Info />待核验来源<small>生成完成后会被正式引用替换，当前不可点击</small></div>
                      <ul>
                        <li v-for="source in rtOf(turn)?.provisionalSources || []" :key="source.refNo">
                          <span class="ref-no">[{{ source.refNo }}]</span>
                          <span class="prov-title">{{ source.title }}</span>
                          <span class="prov-meta">v{{ source.versionNo }} · {{ source.locatorLabel }}</span>
                        </li>
                      </ul>
                    </div>

                    <div class="ans-actions active-actions">
                      <button class="btn outline sm stop-card-btn" type="button" :disabled="rtOf(turn)?.stopping || deleting" @click="handleStop">
                        <LoaderCircle v-if="rtOf(turn)?.stopping" class="spin" /><Square v-else />{{ rtOf(turn)?.stopping ? '正在停止…' : '停止生成' }}
                      </button>
                      <span class="action-hint">停止后保留未核验草稿，可再用原问题重试；不会进入后续上下文。关闭页面只会取消订阅，不会停止生成。</span>
                    </div>
                    <div v-if="rtOf(turn)?.stopError" class="retry-error" role="alert">
                      <TriangleAlert />
                      <div>
                        <span>{{ rtOf(turn)?.stopError?.message }} 正在与服务端核对最新状态…</span>
                        <button v-if="rtOf(turn)?.stopError?.requestId" class="copy-btn" type="button" @click="copyReq(rtOf(turn)?.stopError?.requestId || '')">请求号 {{ rtOf(turn)?.stopError?.requestId }}<Copy /></button>
                      </div>
                    </div>
                  </template>

                  <!-- Attempt history disclosure -->
                  <div v-if="turn.attempts.length > 1" class="attempt-tools">
                    <button
                      class="attempt-toggle"
                      type="button"
                      :aria-expanded="!!expandedAttempts[turn.id]"
                      :aria-controls="attemptPanelId(turn)"
                      @click="toggleAttempts(turn.id)"
                    >
                      <History />查看尝试记录（{{ turn.attempts.length }}）
                      <ChevronDown class="attempt-caret" :class="{ rotated: expandedAttempts[turn.id] }" />
                    </button>
                  </div>
                  <div v-if="expandedAttempts[turn.id]" :id="attemptPanelId(turn)" class="attempt-panel">
                    <div class="attempt-panel-head">
                      <span>本轮尝试记录</span>
                      <small>每轮只展示最新尝试的正文；历史尝试仅保留摘要。</small>
                    </div>
                    <ul>
                      <li v-for="attempt in attemptList(turn)" :key="attempt.id" class="attempt-row" :class="{ current: attempt.id === turn.latestAttempt.id }">
                        <span class="attempt-no">#{{ attempt.attemptNo }}</span>
                        <span class="badge" :class="`tone-${attemptSummaryTone(attempt)}`">{{ attemptSummaryLabel(attempt) }}</span>
                        <span class="attempt-when">{{ formatDateTime(attempt.completedAt || attempt.acceptedAt) }}</span>
                        <span v-if="attempt.id === turn.latestAttempt.id" class="attempt-current">当前展示</span>
                        <span v-if="isHiddenSummary(attempt)" class="attempt-hidden">
                          {{ attempt.hiddenReason === 'SOURCE_DELETED' ? '依据已删除' : '依据已撤回' }}
                        </span>
                      </li>
                    </ul>
                    <p v-if="turn.latestAttempt.retryable && (turn.latestAttempt.status === 'FAILED' || turn.latestAttempt.status === 'STOPPED')" class="attempt-panel-note">
                      <Info />当前最新尝试可按服务端校验结果重试；历史尝试不可直接重试。
                    </p>
                  </div>
                </div>
              </div>
            </article>

            <!-- Pending submission (before 202) -->
            <div v-if="submitting && pendingQuestion" class="turn pending-turn">
              <div class="turn-question">
                <div class="q-meta"><span class="turn-tag">新问题</span><span>正在提交…</span></div>
                <div class="q-bubble">{{ pendingQuestion }}</div>
              </div>
              <div class="answer-row">
                <div class="assistant-avatar" aria-hidden="true"><Sparkles /></div>
                <div class="answer-card active pending-card" aria-busy="true">
                  <div class="ans-head">
                    <div class="ans-id">
                      <span class="ans-dot"><Sparkles /></span>
                      <span class="ans-id-copy"><b>知课 · AI 回答</b><small>正在受理你的问题</small></span>
                    </div>
                    <span class="badge lg tone-info"><LoaderCircle class="spin" />正在提交</span>
                  </div>
                  <div class="thinking">
                    <div class="thinking-dots" aria-hidden="true"><i></i><i></i><i></i></div>
                    <p>{{ submitNotice || '正在把你的问题提交给问答服务，受理后会立即显示检索与生成进度…' }}</p>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </div>

        <!-- Composer -->
        <div class="composer-dock">
          <div class="composer-inner">
            <div v-if="composerNotice" class="composer-notice" role="status">
              <Info /><span>{{ composerNotice }}</span>
              <button class="icon-btn tiny" type="button" aria-label="关闭提示" @click="composerNotice = ''"><X /></button>
            </div>
            <div v-if="composerError" class="form-error composer-error" role="alert">
              <TriangleAlert />
              <div class="composer-error-body">
                <span>{{ composerError.message }}</span>
                <span v-if="composerError.requestId" class="req-line">
                  <span>请求号</span><code class="request-id">{{ composerError.requestId }}</code>
                  <button class="copy-btn" type="button" aria-label="复制请求号" @click="copyReq(composerError.requestId)"><Copy />复制</button>
                </span>
              </div>
            </div>
            <form class="composer" :class="{ 'is-active': hasActiveAttempt, 'is-disabled': !scopeValid }" @submit.prevent="submitFromComposer">
              <label class="sr-only" for="qa-composer">输入你的课程问题</label>
              <textarea
                id="qa-composer"
                ref="composerEl"
                v-model="composerText"
                class="composer-input"
                rows="2"
                :placeholder="composerPlaceholder"
                :disabled="composerDisabled"
                :aria-invalid="questionLength > 1000"
                aria-describedby="qa-composer-help"
                @keydown="onComposerKeydown"
                @input="onComposerInput"
              ></textarea>
              <div class="composer-foot">
                <div id="qa-composer-help" class="composer-help">
                  <template v-if="questionLength > 1000"><TriangleAlert />问题不能超过 1000 字，请精简后再发送。</template>
                  <template v-else-if="!scopeValid"><TriangleAlert />当前会话范围不可用，无法发送；请新建会话或刷新状态。</template>
                  <template v-else-if="hasActiveAttempt"><LoaderCircle class="spin" />{{ activeStageInfo.label }} · 回答生成中，可先停止或等待完成</template>
                  <template v-else><span class="kbd">Enter</span> 发送 <span class="hint-sep">·</span> <span class="kbd">Shift</span> + <span class="kbd">Enter</span> 换行</template>
                </div>
                <div class="composer-actions">
                  <span class="char-count" :class="{ over: questionLength > 1000 }" aria-label="字数统计">{{ questionLength }} / 1000</span>
                  <button v-if="hasActiveAttempt" class="btn outline sm stop-btn" type="button" :disabled="stoppingActive || deleting" @click="handleStop">
                    <LoaderCircle v-if="stoppingActive" class="spin" /><Square v-else />{{ stoppingActive ? '正在停止…' : '停止生成' }}
                  </button>
                  <button class="btn primary send-btn" type="submit" :disabled="!canSend" :aria-label="submitting ? '正在提交问题' : '发送问题'">
                    <LoaderCircle v-if="submitting" class="spin" /><ArrowUp v-else />{{ submitting ? '提交中…' : '发送' }}
                  </button>
                </div>
              </div>
            </form>
            <p class="composer-footnote"><ShieldCheck />回答由 AI 依据课程已发布资料生成，请核对引用原文；不构成教师正式答复或成绩认定。</p>
          </div>
        </div>
      </div>

      <!-- G12 citation drawer -->
      <CitationDrawer
        :open="citationOpen"
        :citation-id="citationId"
        :ref-no="citationRefNo"
        @close="closeCitationDrawer"
        @expired="handleCitationExpired"
      />

      <!-- Rename dialog -->
      <el-dialog
        :model-value="renameOpen"
        title="重命名会话"
        width="440px"
        append-to-body
        :close-on-click-modal="!renaming"
        :close-on-press-escape="!renaming"
        :show-close="!renaming"
        @update:model-value="toggleRenameDialog"
      >
        <div class="rename-form">
          <label for="qa-session-rename-input">会话标题</label>
          <input
            id="qa-session-rename-input"
            ref="renameInputEl"
            v-model="renameTitle"
            class="input"
            type="text"
            autocomplete="off"
            placeholder="输入 1–60 个字符的会话标题"
            :disabled="renaming"
            :aria-invalid="!!renameInvalidReason"
            aria-describedby="qa-session-rename-help"
            @keydown.enter="onRenameEnter"
          />
          <div id="qa-session-rename-help" class="rename-help">
            <span v-if="renameInvalidReason" class="error-text">{{ renameInvalidReason }}</span>
            <span v-else class="hint">只修改会话标题，不会改变已提出的问题、回答或知识库范围。</span>
            <span class="rename-count" :class="{ over: renameLength > 60 }">{{ renameLength }} / 60</span>
          </div>
          <div v-if="renameError" class="form-error rename-error" role="alert">
            <TriangleAlert />
            <div>
              <span>{{ renameError }}</span>
              <button v-if="renameErrorRequestId" class="copy-btn req-copy" type="button" @click="copyReq(renameErrorRequestId)">
                请求号 {{ renameErrorRequestId }}<Copy />
              </button>
            </div>
          </div>
        </div>
        <template #footer>
          <div class="dialog-actions">
            <button class="btn ghost" type="button" :disabled="renaming" @click="closeRenameDialog">取消</button>
            <button class="btn primary" type="button" :disabled="!canRename" @click="submitRename">
              <LoaderCircle v-if="renaming" class="spin" />保存标题
            </button>
          </div>
        </template>
      </el-dialog>
    </template>

    <!-- Polite screen-reader announcements (stage changes use role=status inside the card). -->
    <div class="sr-only" aria-live="polite" aria-atomic="true">
      <span v-if="announcement" :key="announcement.id">{{ announcement.text }}</span>
    </div>
  </div>
</template>

<style scoped lang="scss">
.qa-session-root {
  min-height: 100%;
}

/* ------------------------------- Boot skeleton ------------------------------ */
.qa-session-boot {
  padding-top: 26px;
}
.boot-head {
  display: flex;
  flex-direction: column;
  gap: 11px;
  padding-bottom: 18px;
  border-bottom: 1px solid var(--line-soft);
  .sk-line {
    height: 10px;
    &.title {
      height: 26px;
      width: 40%;
    }
  }
  .w22 { width: 22%; }
  .w48 { width: 48%; }
  .w62 { width: 62%; }
}
.boot-thread {
  display: flex;
  flex-direction: column;
  gap: 22px;
  margin-top: 25px;
}
.boot-q {
  display: flex;
  justify-content: flex-end;
  .skeleton {
    width: 46%;
    height: 40px;
    border-radius: 18px 18px 6px 18px;
  }
  &.short .skeleton {
    width: 32%;
  }
}
.boot-a {
  display: flex;
  gap: 11px;
  align-items: flex-start;
}
.boot-avatar {
  width: 32px;
  height: 32px;
  border-radius: 10px;
  flex-shrink: 0;
}
.boot-card {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 9px;
  padding: 16px;
  border-radius: 18px;
  border: 1px solid var(--line);
  background: #fff;
  .sk-line {
    height: 10px;
  }
  .w24 { width: 24%; }
  .w55 { width: 55%; }
  .w68 { width: 68%; }
  .w74 { width: 74%; }
  .w82 { width: 82%; }
}
.sk-line {
  height: 10px;
  &.small {
    height: 8px;
  }
  &.w84 { width: 84%; }
  &.w70 { width: 70%; }
  &.w46 { width: 46%; }
  &.w92 { width: 92%; }
  &.w58 { width: 58%; }
  &.w28 { width: 28%; }
}

/* ------------------------------ State views -------------------------------- */
.qa-state-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 8px;
  padding: 46px 30px;
  margin-top: 28px;
  color: var(--muted);

  .state-icon {
    width: 56px;
    height: 56px;
    border-radius: 17px;
    display: grid;
    place-items: center;
    margin-bottom: 5px;
    svg { width: 26px; height: 26px; }
    &.warning { background: var(--warning-soft); color: var(--warning); }
    &.danger { background: var(--danger-soft); color: var(--danger); }
  }
  .eyebrow { margin-bottom: 0; }
  h1 {
    color: var(--ink-strong);
    font-size: 23px;
    font-weight: 710;
    letter-spacing: -0.02em;
    margin-top: 2px;
    overflow-wrap: anywhere;
  }
  p { max-width: 510px; font-size: 13px; line-height: 1.8; }
  .state-actions { display: flex; flex-wrap: wrap; justify-content: center; gap: 8px; margin-top: 9px; }
  .state-note { margin-top: 7px; font-size: 10.5px; color: var(--faint); }
  .state-request { display: inline-flex; align-items: center; flex-wrap: wrap; justify-content: center; gap: 5px; font-size: 10.5px; color: var(--faint); margin-top: 2px; }
}

.copy-btn {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 6px;
  border-radius: 6px;
  color: var(--accent);
  font-size: 10.5px;
  font-weight: 560;
  line-height: 1.5;
  svg { width: 11px; height: 11px; }
  &:hover { background: var(--accent-soft); }
}
.req-copy { color: #b73e51; &:hover { background: rgba(255, 255, 255, 0.65); } }

/* ------------------------------- Session page ------------------------------- */
.qa-session-page {
  height: calc(100vh - var(--header-h));
  height: calc(100dvh - var(--header-h));
  max-width: 1180px;
  margin: 0 auto;
  padding: 0 28px;
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.session-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-shrink: 0;
  padding: 15px 0 12px;
  border-bottom: 1px solid var(--line-soft);
}

.session-head-main {
  min-width: 0;
  flex: 1;
}

.session-crumbs {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  font-size: 10.5px;
  color: var(--faint);
  line-height: 1.6;
  margin-bottom: 5px;

  .crumb-link {
    display: inline-flex;
    align-items: center;
    gap: 2px;
    color: var(--muted);
    font-weight: 560;
    font-size: 11px;
    border-radius: 5px;
    svg { width: 12px; height: 12px; }
    &:hover { color: var(--accent); }
  }
  .crumb-sep { width: 11px; height: 11px; color: #c9cbd8; }
  .crumb-dot { width: 3px; height: 3px; border-radius: 50%; background: #cfd1de; margin: 0 2px; }
}

.session-title-row {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.session-title {
  font-size: 21px;
  font-weight: 710;
  letter-spacing: -0.02em;
  color: var(--ink-strong);
  line-height: 1.4;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  min-width: 0;
}

.title-edit {
  width: 28px;
  height: 28px;
  flex-shrink: 0;
  color: #9a9fb4;
  svg { width: 14px; height: 14px; }
}

.title-badge {
  flex-shrink: 0;
  font-size: 10px;
  min-height: 21px;
  padding: 2px 7px;
  svg { width: 11px; height: 11px; }
}

.scope-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 7px;
  font-size: 11px;
  line-height: 1.6;
}

.scope-caption {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 10.5px;
  font-weight: 600;
  color: var(--muted);
  margin-right: 1px;
  svg { width: 12px; height: 12px; color: #9a97c7; }
}

.scope-chip {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 7px;
  border-radius: 6px;
  background: var(--accent-soft);
  border: 1px solid #e6e2ff;
  color: #5750ae;
  font-size: 10.5px;
  font-weight: 560;
  line-height: 1.5;
  max-width: 210px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  svg { width: 11px; height: 11px; flex-shrink: 0; opacity: 0.8; }
  &.is-missing {
    background: var(--warning-soft);
    border-color: var(--warning-line);
    color: #94600e;
  }
}

.scope-fixed {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  color: var(--faint);
  font-size: 10px;
  margin-left: 2px;
  svg { width: 11px; height: 11px; flex-shrink: 0; }
}

.session-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 2px;
  flex-shrink: 0;
  margin-top: -4px;

  .btn.sm {
    min-height: 30px;
    padding: 4px 9px;
    font-size: 12px;
  }
  .danger-text {
    color: #b54a5b;
    &:hover:not(:disabled) {
      color: var(--danger);
      background: var(--danger-soft);
    }
  }
}

.scope-alert {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  flex-shrink: 0;
  margin-top: 10px;
  padding: 10px 12px;
  border-radius: 12px;
  border: 1px solid var(--warning-line);
  background: var(--warning-soft);
  color: #8f5c0d;

  > svg { width: 16px; height: 16px; flex-shrink: 0; margin-top: 2px; }
  &.danger {
    border-color: var(--danger-line);
    background: var(--danger-soft);
    color: #a63a4c;
  }
  .scope-alert-body { flex: 1; min-width: 0; }
  b { display: block; font-size: 12.5px; font-weight: 650; margin-bottom: 1px; }
  p { font-size: 11.5px; line-height: 1.65; }
}
.scope-alert-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  flex-shrink: 0;
  align-self: center;
}

/* --------------------------------- Thread ----------------------------------- */
.thread-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  overflow-x: hidden;
  overscroll-behavior: contain;
  padding: 6px 4px 22px;
  scrollbar-gutter: stable;
}

.thread-inner {
  max-width: 880px;
  margin: 0 auto;
  width: 100%;
  padding: 0 4px;
}

.thread-top {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  min-height: 34px;
  padding: 3px 0 6px;
}

.load-earlier-btn {
  font-size: 11.5px;
  min-height: 29px;
  padding: 4px 10px;
  border-radius: 999px;
  background: var(--surface-2);
  border: 1px solid var(--line-soft);
  svg { width: 13px; height: 13px; }
}

.thread-top-note {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 10px;
  color: var(--faint);
  svg { width: 11px; height: 11px; color: #a4c8bf; }
}

.thread-sync {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 10.5px;
  color: var(--muted);
  svg { width: 12px; height: 12px; }
}

.inline-alert {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 9px 11px;
  border-radius: 10px;
  font-size: 11.5px;
  line-height: 1.65;
  margin-bottom: 9px;
  > svg { width: 14px; height: 14px; flex-shrink: 0; margin-top: 2px; }
  &.error {
    background: var(--danger-soft);
    border: 1px solid var(--danger-line);
    color: #b53d50;
  }
  .link-btn { flex-shrink: 0; font-size: 11.5px; color: inherit; text-decoration: underline; }
}

/* Empty thread */
.thread-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 6px;
  padding: 34px 16px 22px;

  .empty-art {
    width: 168px;
    height: 120px;
    display: grid;
    place-items: center;
    margin-bottom: 3px;
    background: radial-gradient(ellipse at 50% 55%, rgba(214, 207, 255, 0.55), rgba(255, 255, 255, 0) 70%);
    img { width: 168px; height: auto; filter: drop-shadow(0 12px 18px rgba(79, 63, 196, 0.12)); }
  }
  .eyebrow { font-size: 9.5px; margin-bottom: 0; letter-spacing: 0.1em; }
  h2 { font-size: 20px; font-weight: 700; color: var(--ink-strong); letter-spacing: -0.02em; }
  p { font-size: 12.5px; line-height: 1.75; color: var(--muted); max-width: 430px; }
  .empty-prompts { display: flex; flex-direction: column; gap: 7px; width: min(100%, 460px); margin-top: 12px; }
  .empty-prompt {
    display: flex;
    align-items: center;
    gap: 7px;
    padding: 8px 11px;
    border-radius: 11px;
    border: 1px solid var(--line);
    background: #fff;
    color: var(--ink);
    font-size: 12px;
    text-align: left;
    transition: border-color 0.16s var(--ease), background 0.16s var(--ease), box-shadow 0.16s var(--ease);
    svg { width: 13px; height: 13px; color: #c39436; flex-shrink: 0; }
    svg:last-child { color: #bcb8d8; margin-left: auto; }
    span { flex: 1; min-width: 0; line-height: 1.55; overflow-wrap: anywhere; }
    &:hover { border-color: var(--accent-line); background: #fbfaff; box-shadow: var(--shadow-sm); }
  }
  .empty-note { font-size: 10.5px; color: var(--faint); display: inline-flex; align-items: center; gap: 4px; margin-top: 8px; svg { width: 12px; height: 12px; } }
}

/* Turns */
.turn {
  padding: 9px 0 20px;
}
.turn + .turn {
  padding-top: 14px;
}

.turn-question {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 4px;
  margin-bottom: 12px;
}

.q-meta {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 10px;
  color: var(--faint);
  line-height: 1.5;
  padding-right: 3px;

  .turn-tag {
    color: #7a7f96;
    font-weight: 600;
  }
  .attempt-tag {
    padding: 0 6px;
    border-radius: 5px;
    background: var(--accent-soft);
    color: #5a50be;
    font-weight: 580;
  }
}

.q-bubble {
  max-width: min(76%, 620px);
  padding: 10px 14px;
  background: linear-gradient(140deg, #f2f0ff, #eeebff);
  border: 1px solid #e1dcff;
  border-radius: 17px 17px 5px 17px;
  color: #2c2d4a;
  font-size: 13.5px;
  line-height: 1.75;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  box-shadow: 0 3px 10px rgba(68, 54, 169, 0.05);
}

.answer-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
}

.assistant-avatar {
  width: 31px;
  height: 31px;
  border-radius: 10px;
  background: var(--gradient);
  color: #fff;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  margin-top: 6px;
  box-shadow: 0 5px 12px rgba(101, 86, 234, 0.24);
  svg { width: 15px; height: 15px; }
}

.answer-card {
  flex: 1;
  min-width: 0;
  border-radius: 18px;
  border: 1px solid var(--line);
  background: #fff;
  box-shadow: 0 4px 16px rgba(38, 34, 88, 0.045);
  padding: 15px 17px 14px;

  &.active {
    border-color: #d9d3fa;
    box-shadow: 0 6px 22px rgba(82, 66, 190, 0.08);
  }
  &.failed {
    border-color: #f2d3d8;
  }
  &.stopped {
    border-color: #f0e1c4;
  }
  &.hidden,
  &.access-revoked {
    background: #fbfbfd;
    border-style: dashed;
    box-shadow: none;
  }
  &.error {
    border-color: #f4d7db;
  }
}

.ans-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 10px;
}

.ans-id {
  display: flex;
  align-items: center;
  gap: 7px;
  min-width: 0;
}

.ans-dot {
  width: 24px;
  height: 24px;
  border-radius: 8px;
  background: var(--accent-soft);
  color: var(--accent-strong);
  display: grid;
  place-items: center;
  flex-shrink: 0;
  svg { width: 12px; height: 12px; }
}

.ans-id-copy {
  display: flex;
  flex-direction: column;
  min-width: 0;
  line-height: 1.4;
  b { font-size: 11.5px; font-weight: 650; color: var(--ink-strong); }
  small { font-size: 9.5px; color: var(--faint); margin-top: 1px; }
}

.ans-label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 10px;
  font-weight: 640;
  color: var(--accent-strong);
  letter-spacing: 0.02em;
  svg { width: 11px; height: 11px; }
}

.result-badge {
  flex-shrink: 0;
  svg { width: 13px; height: 13px; }
}

/* Loading / error */
.ans-loading {
  display: flex;
  flex-direction: column;
  gap: 9px;
  .ans-label { margin-bottom: 2px; }
}

.ans-error {
  display: flex;
  gap: 10px;
  align-items: flex-start;
}
.ans-error-main {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 5px;
  h3 { font-size: 14px; font-weight: 670; color: var(--ink-strong); }
  p { font-size: 12px; line-height: 1.7; color: var(--muted); }
  .btn { margin-top: 3px; }
}

.state-mini-icon {
  width: 34px;
  height: 34px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  svg { width: 16px; height: 16px; }
  &.danger { background: var(--danger-soft); color: var(--danger); }
  &.warning { background: var(--warning-soft); color: var(--warning); }
  &.neutral { background: var(--surface-3); color: var(--muted); }
}

.req-line {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  font-size: 10px;
  color: var(--faint);
  line-height: 1.6;
}

/* Restricted cards (hidden / access revoked) */
.restricted-card {
  display: flex;
  flex-direction: column;
  gap: 8px;

  p {
    font-size: 12.5px;
    line-height: 1.8;
    color: var(--muted);
    max-width: 630px;
  }
  .hidden-foot {
    display: flex;
    align-items: flex-start;
    gap: 4px;
    font-size: 10px;
    color: var(--faint);
    margin-top: 1px;
    svg { width: 11px; height: 11px; flex-shrink: 0; margin-top: 2px; }
  }
  .ans-actions { margin-top: 2px; }
}

.restricted-head {
  display: flex;
  align-items: flex-start;
  gap: 9px;

  > .badge { margin-left: auto; flex-shrink: 0; font-size: 9.5px; min-height: 21px; padding: 2px 7px; }
}
.restricted-head-copy {
  flex: 1;
  min-width: 0;
  h3 { font-size: 14.5px; font-weight: 680; color: var(--ink-strong); line-height: 1.5; margin-top: 1px; overflow-wrap: anywhere; }
}

/* Failure */
.failure-block {
  display: flex;
  gap: 11px;
  align-items: flex-start;
  padding: 11px 12px;
  border-radius: 12px;
  background: #fffafa;
  border: 1px solid #f6dfe2;
}
.failure-main {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 5px;
  h3 { font-size: 14.5px; font-weight: 680; color: var(--ink-strong); line-height: 1.5; }
}
.failure-reason {
  font-size: 12px;
  line-height: 1.65;
  color: #5d637b;
  b { font-weight: 640; color: #3f445e; }
}
.failure-desc {
  font-size: 11.5px;
  line-height: 1.72;
  color: var(--muted);
}

.ans-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  margin-top: 6px;
}
.active-actions {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px solid var(--line-soft);
}

.action-hint {
  font-size: 10.5px;
  line-height: 1.65;
  color: var(--faint);
  max-width: 520px;
}
.blocked-note {
  display: inline-flex;
  align-items: flex-start;
  gap: 4px;
  font-size: 10.5px;
  line-height: 1.65;
  color: var(--muted);
  svg { width: 12px; height: 12px; flex-shrink: 0; margin-top: 2px; }
}

.retry-error {
  display: flex;
  gap: 7px;
  align-items: flex-start;
  margin-top: 7px;
  padding: 8px 10px;
  border-radius: 9px;
  background: var(--danger-soft);
  border: 1px solid var(--danger-line);
  color: #ad3b4d;
  font-size: 11px;
  line-height: 1.65;
  > svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 2px; }
  > div { min-width: 0; display: flex; flex-direction: column; gap: 4px; align-items: flex-start; }
  .copy-btn { color: #ad3b4d; padding-left: 0; font-size: 10px; }
}

/* Stopped */
.stop-banner {
  display: flex;
  gap: 9px;
  align-items: flex-start;
  padding: 9px 11px;
  border-radius: 11px;
  background: var(--warning-soft);
  border: 1px solid var(--warning-line);
  color: #8f5c0d;
  margin-bottom: 10px;
  > svg { width: 15px; height: 15px; flex-shrink: 0; margin-top: 2px; }
  b { display: block; font-size: 12px; font-weight: 650; }
  p { font-size: 11px; line-height: 1.65; margin-top: 1px; strong { font-weight: 680; } }
}

.draft-block {
  padding: 10px 12px;
  border-radius: 12px;
  border: 1px dashed #dedbe9;
  background: #fcfcfe;
}
.draft-label {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 7px;
  .badge { font-size: 9.5px; min-height: 20px; padding: 2px 7px; }
  .hint { font-size: 10px; color: var(--faint); line-height: 1.5; }
}

.muted-line {
  display: flex;
  align-items: flex-start;
  gap: 5px;
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--muted);
  svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 2px; }
}

/* Notices */
.notice-banner {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 9px 11px;
  border-radius: 11px;
  background: var(--accent-soft);
  border: 1px solid #e4e0ff;
  color: #5149a8;
  margin-bottom: 10px;
  > svg { width: 15px; height: 15px; flex-shrink: 0; margin-top: 2px; }
  b { display: block; font-size: 11.5px; font-weight: 650; }
  p { font-size: 11px; line-height: 1.65; margin-top: 1px; }
  &.warning {
    background: var(--warning-soft);
    border-color: var(--warning-line);
    color: #8f5c0d;
  }
}

/* Active stream stage strip */
.stage-strip {
  margin-bottom: 10px;
  padding: 9px 11px;
  border-radius: 12px;
  background: #faf9ff;
  border: 1px solid #eeebfb;
}
.stage-steps {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 10px;
  li {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    font-size: 10px;
    color: #a4a8bb;
    line-height: 1.5;
    white-space: nowrap;
    &.done { color: #7a7f96; }
    &.current { color: var(--accent-strong); font-weight: 650; }
  }
  .stage-dot {
    width: 14px;
    height: 14px;
    border-radius: 50%;
    border: 1.5px solid #d7d8e6;
    display: inline-grid;
    place-items: center;
    flex-shrink: 0;
    svg { width: 9px; height: 9px; stroke-width: 2.8; color: #7a71d8; }
    i { width: 4px; height: 4px; border-radius: 50%; background: #c9cadd; }
    li.current & { border-color: var(--accent-line); background: var(--accent-soft); i { background: var(--accent); } }
    li.done & { border-color: #c5c0f5; background: var(--accent-soft); }
  }
}
.stage-hint {
  margin-top: 4px;
  font-size: 10.5px;
  color: var(--muted);
  line-height: 1.6;
}

.recover-note {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 9px 11px;
  border-radius: 11px;
  background: var(--accent-soft);
  border: 1px solid #e4e0ff;
  color: #5149a8;
  font-size: 11px;
  line-height: 1.65;
  margin-bottom: 10px;
  > svg { width: 15px; height: 15px; flex-shrink: 0; margin-top: 2px; }
  b { display: block; font-size: 11.5px; font-weight: 650; }
  p { margin-top: 1px; font-size: 10.5px; }
  .btn { margin-top: 6px; }
  &.danger {
    background: var(--warning-soft);
    border-color: var(--warning-line);
    color: #8f5c0d;
  }
}

.thinking {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 4px 0 2px;
  p { font-size: 12px; color: var(--muted); line-height: 1.7; }
}
.thinking-dots {
  display: inline-flex;
  gap: 4px;
  i {
    width: 5px;
    height: 5px;
    border-radius: 50%;
    background: #a79ff4;
    animation: qa-thinking 1.15s ease-in-out infinite;
    &:nth-child(2) { animation-delay: 0.15s; opacity: 0.75; }
    &:nth-child(3) { animation-delay: 0.3s; opacity: 0.5; }
  }
}
@keyframes qa-thinking {
  0%, 80%, 100% { transform: translateY(0); opacity: 0.5; }
  40% { transform: translateY(-3px); opacity: 1; }
}
.thinking-lines {
  display: flex;
  flex-direction: column;
  gap: 7px;
  margin-top: 4px;
}

.provisional-sources {
  margin-top: 10px;
  padding: 9px 11px;
  border-radius: 11px;
  background: var(--surface-2);
  border: 1px solid var(--line-soft);
  .provisional-head {
    display: flex;
    align-items: center;
    gap: 4px;
    font-size: 10px;
    font-weight: 620;
    color: var(--muted);
    margin-bottom: 5px;
    svg { width: 12px; height: 12px; }
    small { font-weight: 450; color: var(--faint); margin-left: 3px; }
  }
  ul { display: flex; flex-direction: column; gap: 3px; }
  li {
    display: flex;
    align-items: baseline;
    flex-wrap: wrap;
    gap: 4px;
    font-size: 10.5px;
    line-height: 1.55;
    color: var(--muted);
  }
  .ref-no { color: #8b82e8; font-weight: 650; font-size: 10px; }
  .prov-title { color: #565c74; font-weight: 560; overflow-wrap: anywhere; }
  .prov-meta { color: var(--faint); font-size: 9.5px; }
}

/* Completed outcome */
.answer-markdown + .missing-panel,
.answer-markdown + .sources {
  margin-top: 13px;
}

.missing-panel {
  border-radius: 12px;
  border: 1px solid var(--warning-line);
  background: var(--warning-soft);
  padding: 10px 12px;
  margin-top: 12px;
  color: #7f5310;
  .missing-head {
    display: flex;
    align-items: center;
    gap: 5px;
    font-size: 11.5px;
    font-weight: 650;
    color: #8f5c0d;
    margin-bottom: 4px;
    svg { width: 13px; height: 13px; }
  }
  ul { display: flex; flex-direction: column; gap: 3px; padding-left: 17px; list-style: disc; }
  li { font-size: 11.5px; line-height: 1.7; padding-left: 1px; &::marker { color: #c49445; } }
}

.sources {
  border-top: 1px solid var(--line-soft);
  padding-top: 11px;
  margin-top: 13px;
}
.sources-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 6px;
  > span {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    font-size: 11px;
    font-weight: 650;
    color: var(--ink-strong);
    svg { width: 13px; height: 13px; color: #8b82e8; }
  }
  small { font-size: 9.5px; color: var(--faint); }
}

.source-list {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.source-item {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  text-align: left;
  padding: 7px 9px;
  border-radius: 10px;
  border: 1px solid var(--line-soft);
  background: #fdfdff;
  transition: border-color 0.15s var(--ease), background 0.15s var(--ease), box-shadow 0.15s var(--ease);
  &:hover {
    border-color: var(--accent-line);
    background: #fbfaff;
    box-shadow: var(--shadow-xs);
  }
  .ref-no {
    flex-shrink: 0;
    display: inline-grid;
    place-items: center;
    min-width: 24px;
    height: 22px;
    padding: 0 5px;
    border-radius: 6px;
    background: var(--accent-soft);
    color: var(--accent-strong);
    font-size: 10px;
    font-weight: 700;
  }
  .source-main { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 1px; }
  .source-title { font-size: 12px; font-weight: 600; color: var(--ink-strong); line-height: 1.5; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  .source-meta {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 4px;
    font-size: 10px;
    color: var(--muted);
    line-height: 1.6;
    .badge { font-size: 9px; min-height: 18px; padding: 1px 6px; gap: 3px; svg { width: 9px; height: 9px; } }
    > span:last-child { display: inline-flex; align-items: center; gap: 2px; }
    svg { width: 10px; height: 10px; color: var(--faint); }
  }
  .source-chevron { width: 13px; height: 13px; color: #c1bfd8; flex-shrink: 0; }
  &:hover .source-chevron { color: var(--accent); }
}

.source-note {
  display: flex;
  align-items: flex-start;
  gap: 4px;
  margin-top: 7px;
  font-size: 10px;
  line-height: 1.65;
  color: #8f5c0d;
  svg { width: 11px; height: 11px; flex-shrink: 0; margin-top: 2px; }
}
.no-source-note {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-top: 10px;
  font-size: 10.5px;
  color: var(--faint);
  svg { width: 12px; height: 12px; }
}
.ai-disclaimer {
  display: flex;
  align-items: flex-start;
  gap: 5px;
  margin-top: 11px;
  padding-top: 8px;
  border-top: 1px dashed var(--line-soft);
  font-size: 10px;
  line-height: 1.65;
  color: var(--faint);
  svg { width: 11px; height: 11px; flex-shrink: 0; margin-top: 2px; }
}

/* Insufficient / clarification */
.outcome-empty {
  display: flex;
  gap: 11px;
  align-items: flex-start;
  padding: 4px 0 2px;
}
.outcome-icon {
  width: 38px;
  height: 38px;
  border-radius: 11px;
  background: var(--surface-2);
  border: 1px solid var(--line);
  color: var(--muted);
  display: grid;
  place-items: center;
  flex-shrink: 0;
  svg { width: 18px; height: 18px; }
  &.info { background: var(--info-soft); border-color: var(--info-line); color: var(--info); }
}
.outcome-copy {
  flex: 1;
  min-width: 0;
  h3 { font-size: 14.5px; font-weight: 680; color: var(--ink-strong); line-height: 1.5; }
  > p { font-size: 12px; line-height: 1.75; color: var(--muted); margin-top: 4px; }
}
.outcome-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
}
.clarify-panel {
  margin-top: 9px;
  padding: 10px 12px;
  border-radius: 12px;
  border: 1px solid var(--info-line);
  background: var(--info-soft);
  .clarify-label {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    font-size: 10px;
    font-weight: 650;
    color: #2f5fbe;
    margin-bottom: 3px;
    svg { width: 12px; height: 12px; }
  }
  .clarify-text {
    font-size: 13px;
    line-height: 1.8;
    color: #2b3c60;
    font-weight: 560;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
  }
}

/* Attempt history */
.attempt-tools {
  margin-top: 10px;
  padding-top: 8px;
  border-top: 1px dashed var(--line-soft);
}
.attempt-toggle {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 10.5px;
  font-weight: 560;
  color: var(--muted);
  padding: 3px 6px;
  border-radius: 7px;
  svg { width: 12px; height: 12px; }
  &:hover { background: var(--surface-2); color: var(--ink-strong); }
  .attempt-caret { transition: transform 0.16s var(--ease); &.rotated { transform: rotate(180deg); } }
}
.attempt-panel {
  margin-top: 6px;
  padding: 9px 10px;
  border-radius: 10px;
  background: var(--surface-2);
  border: 1px solid var(--line-soft);
}
.attempt-panel-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 4px;
  margin-bottom: 5px;
  span { font-size: 10.5px; font-weight: 640; color: var(--muted); }
  small { font-size: 9.5px; color: var(--faint); }
}
.attempt-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  padding: 4px 0;
  font-size: 10.5px;
  color: var(--muted);
  border-top: 1px solid var(--line-soft);
  &:first-of-type { border-top: 0; }
  &.current .attempt-no { color: var(--accent-strong); }
  .badge { font-size: 9px; min-height: 18px; padding: 1px 6px; }
  .attempt-no { font-weight: 680; font-family: var(--font-mono); font-size: 10px; color: var(--muted); }
  .attempt-when { color: var(--faint); font-size: 9.5px; }
  .attempt-current { font-size: 9px; font-weight: 620; color: var(--accent-strong); background: var(--accent-soft); border-radius: 4px; padding: 1px 5px; }
  .attempt-hidden { font-size: 9.5px; color: var(--faint); }
}
.attempt-panel-note {
  display: flex;
  align-items: flex-start;
  gap: 4px;
  margin-top: 4px;
  padding-top: 5px;
  border-top: 1px dashed var(--line);
  font-size: 9.5px;
  line-height: 1.6;
  color: var(--faint);
  svg { width: 11px; height: 11px; flex-shrink: 0; margin-top: 2px; }
}

/* -------------------------------- Composer --------------------------------- */
.composer-dock {
  flex-shrink: 0;
  padding: 8px 0 10px;
  background: linear-gradient(180deg, rgba(251, 251, 254, 0) 0%, var(--bg) 22%, var(--bg) 100%);
}
.composer-inner {
  max-width: 880px;
  margin: 0 auto;
  width: 100%;
  padding: 0 4px;
}

.composer {
  border-radius: 18px;
  border: 1px solid #dad6ee;
  background: #fff;
  box-shadow: 0 8px 26px rgba(47, 39, 103, 0.085);
  padding: 10px 12px 8px 14px;
  transition: border-color 0.16s var(--ease), box-shadow 0.16s var(--ease);
  &:focus-within {
    border-color: #b9b0f5;
    box-shadow: 0 8px 28px rgba(70, 55, 180, 0.13), 0 0 0 3px rgba(101, 86, 234, 0.08);
  }
  &.is-active {
    border-color: #cfc8f7;
  }
  &.is-disabled {
    background: #fafafd;
    border-color: var(--line);
    box-shadow: none;
  }
}

.composer-input {
  display: block;
  width: 100%;
  min-height: 48px;
  max-height: 168px;
  resize: none;
  border: 0;
  outline: none;
  background: transparent;
  color: var(--ink-strong);
  font-size: 13.5px;
  line-height: 1.75;
  padding: 2px 0;
  overflow-y: auto;
  &::placeholder { color: #a2a7ba; }
  &:disabled { color: var(--muted); cursor: not-allowed; }
}

.composer-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 6px 10px;
  margin-top: 3px;
}

.composer-help {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  font-size: 10px;
  color: var(--faint);
  line-height: 1.6;
  min-width: 0;
  svg { width: 12px; height: 12px; flex-shrink: 0; }
  .kbd { font-size: 9px; padding: 0 4px; border-radius: 4px; }
  .hint-sep { color: #cfd1dd; }
}

.composer-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-left: auto;
}

.char-count {
  font-size: 10px;
  color: var(--faint);
  font-variant-numeric: tabular-nums;
  margin-right: 2px;
  white-space: nowrap;
  &.over { color: var(--danger); font-weight: 650; }
}

.send-btn {
  min-height: 34px;
  padding: 6px 13px;
  font-size: 12.5px;
  border-radius: 10px;
  gap: 5px;
  svg { width: 14px; height: 14px; }
}
.stop-btn {
  min-height: 34px;
  padding: 6px 11px;
  font-size: 12px;
  border-radius: 10px;
  color: #8f5c0d;
  border-color: var(--warning-line);
  background: var(--warning-soft);
  &:hover:not(:disabled) { background: #fcefd8; color: #7c4c08; border-color: #e5c98f; }
  svg { width: 12px; height: 12px; }
}

.composer-notice {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin-bottom: 6px;
  padding: 7px 9px;
  border-radius: 9px;
  background: var(--info-soft);
  border: 1px solid var(--info-line);
  color: #2f5fbe;
  font-size: 10.5px;
  line-height: 1.65;
  > svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 2px; }
  > span { flex: 1; min-width: 0; }
}
.icon-btn.tiny {
  width: 22px;
  height: 22px;
  border-radius: 6px;
  flex-shrink: 0;
  svg { width: 12px; height: 12px; }
}

.composer-error {
  margin-bottom: 6px;
  padding: 8px 10px;
  align-items: flex-start;
  > svg { width: 14px; height: 14px; flex-shrink: 0; margin-top: 2px; }
}
.composer-error-body {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 3px;
  .copy-btn { color: #b73e51; padding-left: 0; }
}

.composer-footnote {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  margin-top: 6px;
  font-size: 9.5px;
  line-height: 1.6;
  color: var(--faint);
  text-align: center;
  svg { width: 11px; height: 11px; flex-shrink: 0; color: #a4c8bf; }
}

/* ---------------------------- Pending turn / misc --------------------------- */
.pending-turn .q-bubble {
  background: #f4f2ff;
  border-style: dashed;
}
.pending-card {
  background: #fdfdff;
}
.answer-card.active .ans-head .badge {
  white-space: nowrap;
}

/* Rename dialog */
.rename-form {
  display: flex;
  flex-direction: column;
  gap: 7px;
  > label { font-size: 12.5px; font-weight: 620; color: var(--ink-strong); }
  .input { min-height: 42px; font-size: 14px; }
}
.rename-help {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  min-height: 20px;
  font-size: 11px;
  line-height: 1.6;
  .hint { font-size: 11px; }
}
.rename-count {
  flex-shrink: 0;
  font-size: 10.5px;
  color: var(--faint);
  font-variant-numeric: tabular-nums;
  &.over { color: var(--danger); font-weight: 600; }
}
.rename-error {
  margin-top: 4px;
  .copy-btn { margin-top: 4px; padding-left: 0; }
}
.dialog-actions { display: flex; justify-content: flex-end; gap: 8px; }

/* Animation */
.spin { animation: qa-spin 0.8s linear infinite; }
@keyframes qa-spin { to { transform: rotate(360deg); } }

:global(.el-message-box .qa-confirm-danger) {
  --el-button-bg-color: var(--danger);
  --el-button-border-color: var(--danger);
  --el-button-hover-bg-color: #c73f54;
  --el-button-hover-border-color: #c73f54;
  --el-button-active-bg-color: #b7374b;
  --el-button-active-border-color: #b7374b;
  color: #fff;
}

/* -------------------------------- Responsive -------------------------------- */
@media (max-width: 980px) {
  .qa-session-page {
    height: calc(100vh - 60px);
    height: calc(100dvh - 60px);
    padding: 0 18px;
  }
}

@media (max-width: 900px) {
  .session-head {
    flex-wrap: wrap;
    gap: 8px;
  }
  .session-actions {
    justify-content: flex-start;
    width: 100%;
    margin-top: 0;
  }
  .scope-fixed {
    flex-basis: 100%;
    margin-left: 0;
  }
  .scope-alert {
    flex-wrap: wrap;
  }
  .scope-alert-actions {
    width: 100%;
    padding-left: 26px;
  }
}

@media (max-width: 700px) {
  .qa-session-page {
    padding: 0 11px;
  }
  .thread-scroll {
    padding-left: 0;
    padding-right: 0;
  }
  .thread-inner,
  .composer-inner {
    padding: 0 1px;
  }
  .session-title {
    font-size: 18px;
  }
  .assistant-avatar {
    width: 26px;
    height: 26px;
    border-radius: 8px;
    margin-top: 5px;
    svg { width: 13px; height: 13px; }
  }
  .answer-row {
    gap: 6px;
  }
  .answer-card {
    padding: 12px 12px 11px;
    border-radius: 15px;
  }
  .q-bubble {
    max-width: 88%;
    font-size: 13px;
  }
  .ans-head {
    flex-wrap: wrap;
  }
  .source-item {
    align-items: flex-start;
  }
  .source-title {
    white-space: normal;
  }
  .composer {
    padding: 8px 9px 7px 11px;
    border-radius: 15px;
  }
  .composer-help {
    .kbd, .hint-sep {
      display: none;
    }
  }
  .composer-actions {
    margin-left: auto;
  }
  .composer-footnote {
    font-size: 9px;
  }
  .active-actions .action-hint {
    flex-basis: 100%;
  }
  .attempt-panel-head {
    flex-direction: column;
  }
  .qa-state-card {
    padding: 34px 18px;
    h1 { font-size: 20px; }
  }
  .scope-alert-actions {
    padding-left: 0;
  }
}
</style>
