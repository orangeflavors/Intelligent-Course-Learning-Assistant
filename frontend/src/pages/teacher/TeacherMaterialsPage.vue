<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, reactive, ref, watch, type Component } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  AlertCircle,
  ArrowDownWideNarrow,
  ArrowLeft,
  ArrowRight,
  BadgeCheck,
  Ban,
  BookMarked,
  BookOpen,
  CircleAlert,
  CircleCheck,
  CircleSlash,
  CircleX,
  Clock3,
  Ellipsis,
  Eye,
  EyeOff,
  FileClock,
  FileText,
  Files,
  FolderOpen,
  History,
  LayoutDashboard,
  LibraryBig,
  ListChecks,
  LoaderCircle,
  PencilLine,
  RefreshCw,
  RotateCcw,
  ScrollText,
  Search,
  SearchX,
  Trash2,
  TriangleAlert,
  Upload,
  UsersRound,
  X,
  FileType,
} from 'lucide-vue-next'
import { kbApi, materialApi, newIdempotencyKey } from '@/api'
import type {
  KnowledgeBase,
  MaterialActionResponse,
  MaterialSummary,
  Page,
  UploadResult,
  VersionStatus,
} from '@/types'
import { fileTypeLabel, formatDateTime, materialStatusMeta, versionStatusMeta } from '@/utils/format'
import { useAuthStore } from '@/stores/auth'
import CourseIcon from '@/components/CourseIcon.vue'
import TeacherErrorState from '@/components/teacher/TeacherErrorState.vue'
import TeacherPager from '@/components/teacher/TeacherPager.vue'
import TeacherFileIcon from '@/components/teacher/TeacherFileIcon.vue'
import TeacherUploadDialog from '@/components/teacher/TeacherUploadDialog.vue'
import VersionHistoryDrawer from '@/components/teacher/VersionHistoryDrawer.vue'
import KnowledgeBaseTab from '@/components/teacher/KnowledgeBaseTab.vue'
import InviteCodeCard from '@/components/teacher/InviteCodeCard.vue'
import StudentRoster from '@/components/teacher/StudentRoster.vue'
import { courseAccessCopy, useTeacherCourse } from '@/composables/useTeacherCourse'
import {
  fieldErrorOf,
  isMaterialConflict,
  teacherErrorHeading,
  teacherErrorInfo,
  teacherErrorText,
  type TeacherErrorInfo,
} from '@/composables/useTeacherRequest'
import { confirmListMessage, confirmTeacherAction } from '@/composables/useTeacherConfirm'
import { useTeacherIdempotency } from '@/composables/useTeacherIdempotency'
import { useTeacherPolling } from '@/composables/useTeacherPolling'
import { codePointLength } from '@/composables/useTeacherFormat'

type TabKey = 'materials' | 'kb' | 'members'
type UploadMode = 'new' | 'revision'

interface LastUpload {
  mode: UploadMode
  reused: boolean
  materialId: string
  versionId: string
  title: string
  versionNo: number
  taskId: string
}

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const {
  courseId,
  course,
  loading: courseLoading,
  error: courseError,
  reload: reloadCourse,
  refreshSilently,
} = useTeacherCourse()

/* ---------------------------------- Tabs ---------------------------------- */

const TAB_KEYS: TabKey[] = ['materials', 'kb', 'members']
const TABS: Array<{ key: TabKey; label: string; icon: Component }> = [
  { key: 'materials', label: '资料目录', icon: Files },
  { key: 'kb', label: '知识库', icon: LibraryBig },
  { key: 'members', label: '成员与邀请', icon: UsersRound },
]

function parseTab(raw: unknown): TabKey {
  return raw === 'kb' || raw === 'members' || raw === 'materials' ? raw : 'materials'
}

const tab = ref<TabKey>(parseTab(route.query.tab))

watch(
  () => route.query.tab,
  (raw) => {
    const next = parseTab(raw)
    if (next !== tab.value) tab.value = next
  },
)

function selectTab(next: TabKey): void {
  if (next === tab.value) return
  tab.value = next
  router.replace({ query: { ...route.query, tab: next } }).catch(() => undefined)
}

/* ------------------------------- Course error ------------------------------ */

const courseErrView = computed(() => {
  const info =
    courseError.value ||
    teacherErrorInfo(new Error('课程不存在或不可访问。'), '课程不存在或不可访问。')
  return courseAccessCopy(info)
})

/* --------------------------------- Overview -------------------------------- */

const kbs = ref<KnowledgeBase[]>([])
const kbLoading = ref(false)
const kbError = ref<TeacherErrorInfo | null>(null)
const kbLoaded = ref(false)
let kbSeq = 0

const overview = ref<MaterialSummary[]>([])
const overviewTotal = ref(0)
const overviewLoaded = ref(false)
const overviewLoading = ref(false)
const overviewError = ref<TeacherErrorInfo | null>(null)
let overviewSeq = 0

const materials = ref<MaterialSummary[]>([])
const materialsPage = ref({ page: 1, pageSize: 10, total: 0, totalPages: 0 })
const materialsLoading = ref(false)
const materialsLoaded = ref(false)
const materialsError = ref<TeacherErrorInfo | null>(null)
let materialsSeq = 0

const filters = reactive({
  keyword: '',
  kbId: '',
  status: '',
  fileType: '',
  page: 1,
  pageSize: 10,
})
const keywordInput = ref('')
let keywordTimer: ReturnType<typeof setTimeout> | null = null

const OPEN_DRAFT_STATUSES: VersionStatus[] = ['PENDING', 'PROCESSING', 'PENDING_PUBLISH', 'FAILED']
const PROCESSING_STATUSES: VersionStatus[] = ['PENDING', 'PROCESSING']

function hasOpenDraft(m: MaterialSummary): boolean {
  return !!m.draftVersion && OPEN_DRAFT_STATUSES.includes(m.draftVersion.status)
}

const activeFilterCount = computed(
  () => [filters.keyword, filters.kbId, filters.status, filters.fileType].filter(Boolean).length,
)
const hasFilters = computed(() => activeFilterCount.value > 0)

const hasProcessingDraft = computed(() => {
  const source = overviewLoaded.value ? overview.value : materials.value
  return source.some((m) => !!m.draftVersion && PROCESSING_STATUSES.includes(m.draftVersion.status))
})

const stats = computed(() => {
  const total = overviewLoaded.value ? overviewTotal.value : course.value?.materialCount ?? null
  const published = overviewLoaded.value
    ? overview.value.filter((m) => m.status === 'PUBLISHED').length
    : course.value?.publishedMaterialCount ?? null
  const draft = overviewLoaded.value ? overview.value.filter(hasOpenDraft).length : null
  const kbCount = kbLoaded.value ? kbs.value.length : course.value?.knowledgeBaseCount ?? null
  return { kb: kbCount, total, published, draft }
})

const statCards = computed(() => [
  { key: 'kb', label: '知识库', value: stats.value.kb, hint: '分类管理与检索范围', icon: LibraryBig, tone: 'violet' },
  { key: 'total', label: '资料总数', value: stats.value.total, hint: '未删除的全部资料', icon: Files, tone: 'blue' },
  { key: 'published', label: '已发布资料', value: stats.value.published, hint: '学生可检索与问答', icon: BadgeCheck, tone: 'success' },
  {
    key: 'draft',
    label: '未完成草稿',
    value: stats.value.draft,
    hint: '待处理 · 处理中 · 待发布 · 失败',
    icon: FileClock,
    tone: stats.value.draft ? 'warning' : 'slate',
  },
])

function formatStat(value: number | null): string {
  return value == null ? '—' : value.toLocaleString('zh-CN')
}

function tabCount(key: TabKey): number | null {
  if (key === 'materials') {
    if (overviewLoaded.value) return overviewTotal.value
    return course.value?.materialCount ?? null
  }
  if (key === 'kb') {
    if (kbLoaded.value) return kbs.value.length
    return course.value?.knowledgeBaseCount ?? null
  }
  return course.value?.memberCount ?? null
}

async function loadKbs(options: { background?: boolean } = {}): Promise<void> {
  if (!courseId.value) return
  const mine = ++kbSeq
  if (!options.background) {
    kbLoading.value = true
    kbError.value = null
  }
  try {
    const list = await kbApi.list(courseId.value)
    if (mine !== kbSeq) return
    kbs.value = list
    kbError.value = null
    kbLoaded.value = true
  } catch (e) {
    if (mine !== kbSeq) return
    if (options.background && kbs.value.length) return
    kbError.value = teacherErrorInfo(e, '知识库列表加载失败，请稍后重试。')
  } finally {
    if (mine === kbSeq) kbLoading.value = false
  }
}

async function loadOverview(options: { background?: boolean } = {}): Promise<void> {
  if (!courseId.value) return
  const mine = ++overviewSeq
  if (!options.background) {
    overviewLoading.value = true
    overviewError.value = null
  }
  try {
    const res = await materialApi.list(courseId.value, { page: 1, pageSize: 100 })
    if (mine !== overviewSeq) return
    overview.value = res.items
    overviewTotal.value = res.total
    overviewLoaded.value = true
    overviewError.value = null
  } catch (e) {
    if (mine !== overviewSeq) return
    if (options.background && overviewLoaded.value) return
    overviewError.value = teacherErrorInfo(e, '资料统计加载失败，请稍后重试。')
  } finally {
    if (mine === overviewSeq) overviewLoading.value = false
  }
}

function materialParams(): Record<string, string | number> {
  const params: Record<string, string | number> = { page: filters.page, pageSize: filters.pageSize }
  if (filters.keyword) params.keyword = filters.keyword
  if (filters.kbId) params.kbId = filters.kbId
  if (filters.status) params.status = filters.status
  if (filters.fileType) params.fileType = filters.fileType
  return params
}

async function loadMaterials(options: { background?: boolean } = {}): Promise<void> {
  if (!courseId.value) return
  const mine = ++materialsSeq
  if (!options.background) {
    materialsLoading.value = true
    materialsError.value = null
  }
  try {
    const res = await materialApi.list(courseId.value, materialParams())
    if (mine !== materialsSeq) return
    if (filters.page > 1 && res.items.length === 0 && filters.page > res.totalPages) {
      filters.page = Math.max(1, res.totalPages)
      await loadMaterials(options)
      return
    }
    if (filters.page > 1 && res.items.length === 0 && res.totalPages === 0) {
      filters.page = 1
      await loadMaterials(options)
      return
    }
    materials.value = res.items
    filters.page = res.page || filters.page
    materialsPage.value = { page: res.page, pageSize: res.pageSize, total: res.total, totalPages: res.totalPages }
    materialsLoaded.value = true
    materialsError.value = null
  } catch (e) {
    if (mine !== materialsSeq) return
    if (options.background && materialsLoaded.value) return
    materialsError.value = teacherErrorInfo(e, '资料列表加载失败，请稍后重试。')
  } finally {
    if (mine === materialsSeq) materialsLoading.value = false
  }
}

function syncKeyword(): boolean {
  if (keywordTimer) {
    clearTimeout(keywordTimer)
    keywordTimer = null
  }
  const next = keywordInput.value.trim()
  const changed = next !== filters.keyword
  filters.keyword = next
  return changed
}

function applyFilters(): void {
  syncKeyword()
  filters.page = 1
  void loadMaterials()
}

function submitKeyword(): void {
  syncKeyword()
  filters.page = 1
  void loadMaterials()
}

function clearKeyword(): void {
  keywordInput.value = ''
  syncKeyword()
  filters.page = 1
  void loadMaterials()
}

function resetFilters(): void {
  if (keywordTimer) {
    clearTimeout(keywordTimer)
    keywordTimer = null
  }
  keywordInput.value = ''
  filters.keyword = ''
  filters.kbId = ''
  filters.status = ''
  filters.fileType = ''
  filters.page = 1
  void loadMaterials()
}

watch(keywordInput, (value) => {
  if (keywordTimer) clearTimeout(keywordTimer)
  keywordTimer = setTimeout(() => {
    keywordTimer = null
    const next = value.trim()
    if (next === filters.keyword && filters.page === 1) return
    filters.keyword = next
    filters.page = 1
    void loadMaterials()
  }, 360)
})

function onPageChange(nextPage: number, nextSize: number): void {
  if (materialsLoading) return
  filters.page = nextPage
  filters.pageSize = nextSize
  void loadMaterials()
}

async function refreshMaterials(): Promise<void> {
  if (materialsLoading) return
  await loadMaterials()
  restartPoll()
}

/* ----------------------------- Workspace loading --------------------------- */

const actionError = ref<TeacherErrorInfo | null>(null)
const lastUpload = ref<LastUpload | null>(null)

function resetForCourse(): void {
  if (keywordTimer) {
    clearTimeout(keywordTimer)
    keywordTimer = null
  }
  keywordInput.value = ''
  filters.keyword = ''
  filters.kbId = ''
  filters.status = ''
  filters.fileType = ''
  filters.page = 1
  materials.value = []
  materialsLoaded.value = false
  materialsError.value = null
  materialsPage.value = { page: 1, pageSize: filters.pageSize, total: 0, totalPages: 0 }
  overview.value = []
  overviewTotal.value = 0
  overviewLoaded.value = false
  overviewError.value = null
  kbs.value = []
  kbLoaded.value = false
  kbError.value = null
  actionError.value = null
  lastUpload.value = null
  uploadOpen.value = false
  renameOpen.value = false
  versionsOpen.value = false
  versionsMaterial.value = null
  actionKeys.clear()
  busyAction.value = ''
}

const readyCourseId = computed(() => course.value?.id || '')

watch(
  readyCourseId,
  (id) => {
    if (!id) return
    resetForCourse()
    void loadWorkspace()
  },
  { immediate: true },
)

async function loadWorkspace(): Promise<void> {
  await Promise.allSettled([loadKbs(), loadOverview(), loadMaterials()])
}

const refreshing = ref(false)

async function refreshPage(): Promise<void> {
  if (refreshing.value) return
  if (!course.value) {
    await reloadCourse()
    return
  }
  refreshing.value = true
  actionError.value = null
  try {
    await Promise.allSettled([refreshSilently(), loadKbs(), loadOverview(), loadMaterials()])
    restartPoll()
  } finally {
    refreshing.value = false
  }
}

const { autoStopped: pollStopped, polling: pollRunning, restart: restartPoll } = useTeacherPolling({
  active: () => !!course.value && hasProcessingDraft.value,
  task: async () => {
    await Promise.allSettled([loadOverview({ background: true }), loadMaterials({ background: true })])
  },
  intervalMs: 3000,
  maxTicks: 30,
})

async function refreshAfterMaterialChange(): Promise<void> {
  await Promise.allSettled([refreshSilently(), loadOverview(), loadKbs(), loadMaterials()])
  if (versionsOpen.value && versionsMaterial.value) {
    const fresh =
      materials.value.find((m) => m.id === versionsMaterial.value?.id) ||
      overview.value.find((m) => m.id === versionsMaterial.value?.id)
    if (fresh) versionsMaterial.value = fresh
  }
}

async function onKbChanged(): Promise<void> {
  await Promise.allSettled([loadKbs(), refreshSilently()])
  if (filters.kbId && !kbs.value.some((kb) => kb.id === filters.kbId)) {
    filters.kbId = ''
    filters.page = 1
  }
  await Promise.allSettled([loadOverview(), loadMaterials()])
}

/* --------------------------------- Helpers --------------------------------- */

const tasksPath = computed(() => `/teacher/courses/${courseId.value}/tasks`)
const auditPath = computed(() => `/teacher/courses/${courseId.value}/audit`)
const searchPath = computed(() => `/courses/${courseId.value}/search`)
const studentPath = computed(() => `/courses/${courseId.value}`)

function canPreview(m: MaterialSummary): boolean {
  return !!(m.draftVersion || m.effectiveVersion)
}

function goPreview(m: MaterialSummary): void {
  const versionId = m.draftVersion?.id || m.effectiveVersion?.id
  if (!versionId) {
    openVersions(m)
    return
  }
  router.push(`/teacher/versions/${versionId}/preview`).catch(() => undefined)
}

function draftHint(status: VersionStatus): string {
  switch (status) {
    case 'PENDING':
      return '已排队，等待解析'
    case 'PROCESSING':
      return '正在解析与建索引'
    case 'PENDING_PUBLISH':
      return '解析完成，待核对预览后发布'
    case 'FAILED':
      return '解析或入库失败，当前生效版本不受影响'
    case 'CANCELLED':
      return '已取消，不会进入检索'
    default:
      return ''
  }
}

const DRAFT_ICONS: Partial<Record<VersionStatus, Component>> = {
  PENDING: Clock3,
  PROCESSING: LoaderCircle,
  PENDING_PUBLISH: CircleAlert,
  FAILED: CircleX,
  CANCELLED: Ban,
}

function draftIcon(status: VersionStatus): Component {
  return DRAFT_ICONS[status] || Clock3
}

function isDraftSpinning(status: VersionStatus): boolean {
  return status === 'PENDING' || status === 'PROCESSING'
}

/* -------------------------------- Upload flow ------------------------------ */

const uploadOpen = ref(false)
const uploadMode = ref<UploadMode>('new')
const uploadMaterial = ref<MaterialSummary | null>(null)
const uploadInitialKbId = ref('')

function openNewMaterial(kbId = ''): void {
  uploadMode.value = 'new'
  uploadMaterial.value = null
  uploadInitialKbId.value = kbId || filters.kbId || ''
  uploadOpen.value = true
}

function openRevision(m: MaterialSummary): void {
  uploadMode.value = 'revision'
  uploadMaterial.value = m
  uploadInitialKbId.value = ''
  uploadOpen.value = true
}

function onUploadToKb(kbId: string): void {
  openNewMaterial(kbId)
}

async function goCreateKbFromUpload(): Promise<void> {
  uploadOpen.value = false
  selectTab('kb')
  await nextTick()
  kbTabRef.value?.openCreate()
}

function clearFiltersForNewUpload(): void {
  if (keywordTimer) {
    clearTimeout(keywordTimer)
    keywordTimer = null
  }
  keywordInput.value = ''
  filters.keyword = ''
  filters.kbId = ''
  filters.status = ''
  filters.fileType = ''
  filters.page = 1
}

const uploadNotice = computed(() => {
  const u = lastUpload.value
  if (!u) return null
  if (u.mode === 'new') {
    return {
      title: '资料已上传，正在解析与建索引',
      text: `《${u.title}》v${u.versionNo} 已进入处理队列。可在入库任务查看进度；解析完成后到资料卡的“查看版本”预览并确认发布，学生端才会看到。`,
    }
  }
  if (u.reused) {
    return {
      title: '已复用现有版本',
      text: `上传的内容与《${u.title}》已有版本一致，已复用 v${u.versionNo}，无需重复解析。可在“查看版本”中预览并确认发布。`,
    }
  }
  return {
    title: '修订版已上传，正在解析与建索引',
    text: `《${u.title}》v${u.versionNo} 正在解析入库，当前生效版本保持不变。可在入库任务查看进度；完成后到“查看版本”预览并发布。`,
  }
})

function onUploaded(payload: { result: UploadResult; mode: UploadMode }): void {
  const { result, mode } = payload
  actionError.value = null
  lastUpload.value = {
    mode,
    reused: !!result.reused,
    materialId: result.material.id,
    versionId: result.version.id,
    title: result.material.title,
    versionNo: result.version.versionNo,
    taskId: result.task?.id || '',
  }
  if (mode === 'new') {
    clearFiltersForNewUpload()
    selectTab('materials')
  } else {
    filters.page = 1
  }
  void refreshAfterMaterialChange()
}

/* ------------------------------- Version drawer ---------------------------- */

const versionsOpen = ref(false)
const versionsMaterial = ref<MaterialSummary | null>(null)

function openVersions(m: MaterialSummary): void {
  versionsMaterial.value = m
  versionsOpen.value = true
}

function onVersionsChanged(): void {
  void refreshAfterMaterialChange()
}

/* ---------------------------------- Rename --------------------------------- */

const renameOpen = ref(false)
const renameTarget = ref<MaterialSummary | null>(null)
const renameTitle = ref('')
const renameError = ref('')
const renameServerError = ref<TeacherErrorInfo | null>(null)
const renameBusy = ref(false)
const renameInputRef = ref<HTMLInputElement | null>(null)
const renameIdem = useTeacherIdempotency()
const renameLen = computed(() => codePointLength(renameTitle.value))

function openRename(m: MaterialSummary): void {
  renameTarget.value = m
  renameTitle.value = m.title
  renameError.value = ''
  renameServerError.value = null
  renameIdem.reset()
  renameOpen.value = true
}

function focusRename(): void {
  nextTick(() => {
    renameInputRef.value?.focus()
    renameInputRef.value?.select()
  })
}

function onRenameInput(): void {
  renameError.value = ''
  renameServerError.value = null
}

function resetRename(): void {
  renameTarget.value = null
  renameTitle.value = ''
  renameError.value = ''
  renameServerError.value = null
  renameIdem.reset()
}

function beforeRenameClose(done: () => void): void {
  if (renameBusy.value) {
    ElMessage.info('正在保存新标题，请稍候…')
    return
  }
  done()
}

async function submitRename(): Promise<void> {
  if (renameBusy.value || !renameTarget.value) return
  renameError.value = ''
  renameServerError.value = null
  const clean = renameTitle.value.trim()
  if (!clean) {
    renameError.value = '请输入资料标题。'
    return
  }
  if (codePointLength(clean) > 150) {
    renameError.value = '资料标题不能超过 150 个字符。'
    return
  }
  const target = renameTarget.value
  if (clean === target.title) {
    renameOpen.value = false
    return
  }
  renameBusy.value = true
  try {
    const key = renameIdem.forPayload(`${target.id}|${clean}`)
    const updated = await materialApi.rename(target.id, clean, key)
    renameIdem.reset()
    renameOpen.value = false
    ElMessage.success('资料已重命名')
    const nextTitle = updated?.title || clean
    const index = materials.value.findIndex((m) => m.id === target.id)
    if (index >= 0) materials.value[index] = { ...materials.value[index], title: nextTitle }
    const oi = overview.value.findIndex((m) => m.id === target.id)
    if (oi >= 0) overview.value[oi] = { ...overview.value[oi], title: nextTitle }
    if (versionsMaterial.value?.id === target.id) {
      versionsMaterial.value = { ...versionsMaterial.value, title: nextTitle }
    }
    void refreshAfterMaterialChange()
  } catch (e) {
    const info = teacherErrorInfo(e, '重命名没有成功，请稍后重试。')
    if (info.status > 0) renameIdem.reset()
    const field = fieldErrorOf(info, 'title')
    if (field) renameError.value = field
    else if (info.code === 'VALIDATION_FAILED' && info.fields.length) renameError.value = info.fields[0].message
    else renameServerError.value = info
    if (info.status === 404) void refreshAfterMaterialChange()
  } finally {
    renameBusy.value = false
  }
}

/* ------------------------ Withdraw / restore / delete ---------------------- */

const busyAction = ref('')
const actionKeys = new Map<string, string>()

function keyForAction(scope: string): string {
  let key = actionKeys.get(scope)
  if (!key) {
    key = newIdempotencyKey()
    actionKeys.set(scope, key)
  }
  return key
}

function clearActionKey(scope: string): void {
  actionKeys.delete(scope)
}

async function withdrawMaterial(m: MaterialSummary): Promise<void> {
  if (busyAction.value) return
  const ok = await confirmTeacherAction({
    title: `撤回《${m.title}》？`,
    message: confirmListMessage(
      '撤回后，学生端将立即发生以下变化：',
      [
        '该资料立即退出检索、问答与来源引用，学生不可见；',
        '进行中的回答会停止；历史回答与引用会暂时隐藏，恢复后按原版本重新可见；',
        '未发布的草稿会被取消；撤回期间不能上传修订版。',
      ],
      '已发布生效版本会保留，可随时在资料列表中恢复。',
    ),
    confirmText: '确认撤回',
    danger: true,
  })
  if (!ok) return
  actionError.value = null
  const scope = `withdraw:${m.id}`
  busyAction.value = scope
  try {
    const key = keyForAction(scope)
    await materialApi.withdraw(m.id, key)
    clearActionKey(scope)
    ElMessage.success('已撤回，学生端立即不可见')
    await refreshAfterMaterialChange()
  } catch (e) {
    const info = teacherErrorInfo(e, '撤回没有成功，请稍后重试。')
    if (info.status > 0) clearActionKey(scope)
    actionError.value = info
    if (isMaterialConflict(info) || info.status === 404) await refreshAfterMaterialChange()
    if (info.code === 'COURSE_DISABLED' || info.code === 'FORBIDDEN') void reloadCourse()
  } finally {
    busyAction.value = ''
  }
}

async function restoreMaterial(m: MaterialSummary): Promise<void> {
  if (busyAction.value) return
  const ok = await confirmTeacherAction({
    title: `恢复《${m.title}》？`,
    message: confirmListMessage(
      '恢复后：',
      [
        '原生效版本将重新向学生开放检索与问答；',
        '已取消的草稿与已中止的回答不会恢复；',
        '若索引需要重建，恢复后的短时间内可能仍不可检索，可在入库任务查看进度。',
      ],
      '确认恢复该资料？',
    ),
    confirmText: '确认恢复',
  })
  if (!ok) return
  actionError.value = null
  const scope = `restore:${m.id}`
  busyAction.value = scope
  try {
    const key = keyForAction(scope)
    const result = (await materialApi.restore(m.id, key)) as MaterialActionResponse & { indexState?: string }
    clearActionKey(scope)
    if (result?.indexState && result.indexState !== 'READY') {
      ElMessage.warning('资料已恢复，索引正在重建；重建完成前暂不可检索，可在入库任务查看进度。')
    } else {
      ElMessage.success('已恢复，学生端可见原生效版本')
    }
    await refreshAfterMaterialChange()
  } catch (e) {
    const info = teacherErrorInfo(e, '恢复没有成功，请稍后重试。')
    if (info.status > 0) clearActionKey(scope)
    actionError.value = info
    if (isMaterialConflict(info) || info.status === 404) await refreshAfterMaterialChange()
    if (info.code === 'COURSE_DISABLED' || info.code === 'FORBIDDEN') void reloadCourse()
  } finally {
    busyAction.value = ''
  }
}

async function deleteMaterialForever(m: MaterialSummary): Promise<void> {
  if (busyAction.value) return
  const ok = await confirmTeacherAction({
    title: `永久删除《${m.title}》？`,
    message: confirmListMessage(
      '此操作不可恢复，请确认你了解以下后果：',
      [
        '资料及其全部版本将立即从所有入口消失，无法再次访问或恢复；',
        '关联的旧回答与引用会被隐藏并脱敏，不能还原；',
        '原始文件、文本片段与索引将在 24 小时内清理完毕。',
      ],
      '如只是暂时不想让学生看到，请改用“撤回资料”，之后仍可恢复。',
    ),
    confirmText: '永久删除资料',
    danger: true,
  })
  if (!ok) return
  actionError.value = null
  const scope = `delete:${m.id}`
  busyAction.value = scope
  try {
    const key = keyForAction(scope)
    await materialApi.deleteMaterial(m.id, key)
    clearActionKey(scope)
    if (versionsMaterial.value?.id === m.id) versionsOpen.value = false
    if (lastUpload.value?.materialId === m.id) lastUpload.value = null
    ElMessage.success('资料已删除，关联回答与引用将隐藏并脱敏')
    await refreshAfterMaterialChange()
  } catch (e) {
    const info = teacherErrorInfo(e, '删除资料没有成功，请稍后重试。')
    if (info.status > 0) clearActionKey(scope)
    actionError.value = info
    if (isMaterialConflict(info) || info.status === 404) await refreshAfterMaterialChange()
    if (info.code === 'COURSE_DISABLED' || info.code === 'FORBIDDEN') void reloadCourse()
  } finally {
    busyAction.value = ''
  }
}

function onMaterialCommand(command: unknown, m: MaterialSummary): void {
  if (typeof command !== 'string') return
  if (command === 'rename') openRename(m)
  else if (command === 'withdraw') void withdrawMaterial(m)
  else if (command === 'restore') void restoreMaterial(m)
  else if (command === 'delete') void deleteMaterialForever(m)
}

/* --------------------------------- Refs ----------------------------------- */

const kbTabRef = ref<InstanceType<typeof KnowledgeBaseTab> | null>(null)

onBeforeUnmount(() => {
  if (keywordTimer) clearTimeout(keywordTimer)
  actionKeys.clear()
})
</script>

<template>
  <div class="page-shell teacher-materials">
    <!-- Initial course loading -->
    <template v-if="courseLoading">
      <div class="page-skeleton" aria-label="正在加载课程工作台">
        <div class="skeleton" style="height: 12px; width: 150px"></div>
        <div class="skeleton" style="height: 34px; width: 240px; margin-top: 15px"></div>
        <div class="skeleton" style="height: 14px; width: min(100%, 460px); margin-top: 12px"></div>
        <div class="skeleton" style="height: 64px; width: 100%; margin-top: 20px; border-radius: 17px"></div>
        <div class="stat-grid" style="margin-top: 18px">
          <div v-for="i in 4" :key="i" class="card" style="padding: 18px 20px">
            <div class="skeleton" style="height: 11px; width: 46%"></div>
            <div class="skeleton" style="height: 28px; width: 30%; margin-top: 14px"></div>
            <div class="skeleton" style="height: 10px; width: 58%; margin-top: 12px"></div>
          </div>
        </div>
        <div class="skeleton" style="height: 44px; width: 100%; margin-top: 26px; border-radius: 12px"></div>
        <div class="skeleton" style="height: 104px; width: 100%; margin-top: 16px; border-radius: 18px"></div>
        <div class="skeleton" style="height: 104px; width: 100%; margin-top: 10px; border-radius: 18px"></div>
      </div>
    </template>

    <!-- Course / permission error -->
    <div v-else-if="courseError || !course" class="course-error-wrap">
      <TeacherErrorState
        :title="courseErrView.title"
        :message="courseErrView.message"
        :code="courseError?.code || ''"
        :request-id="courseError?.requestId || ''"
        :tone="courseErrView.tone"
      >
        <RouterLink class="btn primary" to="/courses"><ArrowLeft />返回我的课程</RouterLink>
        <button
          v-if="courseErrView.tone === 'network' || courseErrView.tone === 'disabled'"
          type="button"
          class="btn outline"
          @click="reloadCourse()"
        >
          <RefreshCw />重新加载
        </button>
      </TeacherErrorState>
    </div>

    <template v-else>
      <header class="page-head">
        <div class="page-head-main">
          <div class="eyebrow"><LayoutDashboard />TEACHER WORKSPACE</div>
          <h1 class="page-title">教学管理</h1>
          <p class="page-sub">
            维护课程知识库与资料版本，核对解析结果后发布生效；成员与邀请码也在这里管理。未发布的资料和失败草稿不会影响当前生效版本。
          </p>
          <div class="course-ribbon">
            <CourseIcon :name="course.name" size="md" />
            <div class="course-ribbon-main">
              <div class="course-name-row">
                <b :title="course.name">{{ course.name }}</b>
                <span class="badge" :class="course.status === 'ACTIVE' ? 'tone-success' : 'tone-neutral'">
                  <i class="dot"></i>{{ course.status === 'ACTIVE' ? '课程进行中' : '课程已停用' }}
                </span>
              </div>
              <div class="course-ribbon-meta">
                <span>授课教师 · {{ course.teacher?.displayName || auth.user?.displayName || '—' }}</span>
                <i aria-hidden="true"></i>
                <span v-if="course.description" class="course-desc" :title="course.description">{{ course.description }}</span>
                <span v-else>暂无课程说明</span>
              </div>
            </div>
            <RouterLink class="btn outline sm student-view-link" :to="studentPath"><Eye />学生视图</RouterLink>
          </div>
        </div>
        <div class="page-actions">
          <RouterLink class="btn outline" :to="searchPath"><Search />知识检索</RouterLink>
          <RouterLink class="btn outline" :to="tasksPath"><ListChecks />入库任务</RouterLink>
          <RouterLink class="btn outline" :to="auditPath"><ScrollText />课程审计</RouterLink>
          <button type="button" class="btn ghost" :disabled="refreshing" @click="refreshPage">
            <RefreshCw :class="{ spin: refreshing }" />{{ refreshing ? '刷新中…' : '刷新' }}
          </button>
        </div>
      </header>

      <!-- Stats -->
      <section class="stat-grid" aria-label="课程概览">
        <article
          v-for="card in statCards"
          :key="card.key"
          class="stat-card card"
          :class="[`tone-${card.tone}`, { attention: card.key === 'draft' && (stats.draft || 0) > 0 }]"
        >
          <div class="stat-top">
            <span class="stat-label">{{ card.label }}</span>
            <span class="stat-icon" aria-hidden="true"><component :is="card.icon" /></span>
          </div>
          <div class="stat-value">
            {{ formatStat(card.value) }}
            <small v-if="card.value !== null">{{ card.key === 'kb' ? '个' : '份' }}</small>
          </div>
          <div class="stat-hint">{{ card.hint }}</div>
        </article>
      </section>

      <div v-if="overviewError" class="alert warning stats-alert" role="status">
        <TriangleAlert />
        <div class="alert-body">
          <div class="alert-title">统计与草稿状态暂未同步</div>
          <p>{{ teacherErrorText(overviewError) }} 知识库与资料列表仍可继续使用。</p>
          <span v-if="overviewError.requestId" class="req-line">
            <span class="faint">请求号</span><span class="mono request-id">{{ overviewError.requestId }}</span>
          </span>
        </div>
        <button type="button" class="btn outline sm" :disabled="overviewLoading" @click="loadOverview()">
          <RefreshCw :class="{ spin: overviewLoading }" />重试
        </button>
      </div>

      <!-- Tabs -->
      <div class="tab-bar workspace-tabs" role="tablist" aria-label="教学管理分区">
        <button
          v-for="item in TABS"
          :key="item.key"
          type="button"
          role="tab"
          :aria-selected="tab === item.key"
          :class="{ active: tab === item.key }"
          :tabindex="tab === item.key ? 0 : -1"
          @click="selectTab(item.key)"
        >
          <component :is="item.icon" />
          {{ item.label }}
          <span v-if="tabCount(item.key) !== null" class="tab-count">{{ tabCount(item.key) }}</span>
        </button>
      </div>

      <!-- Knowledge base tab -->
      <div v-show="tab === 'kb'" role="tabpanel" aria-label="知识库">
        <KnowledgeBaseTab
          ref="kbTabRef"
          :course-id="courseId"
          :kbs="kbs"
          :loading="kbLoading"
          :error="kbError"
          @retry="loadKbs()"
          @changed="onKbChanged"
          @upload-to-kb="onUploadToKb"
        />
      </div>

      <!-- Materials tab -->
      <div v-show="tab === 'materials'" role="tabpanel" aria-label="资料目录" class="materials-pane">
        <!-- Upload success notice -->
        <div v-if="uploadNotice && lastUpload" class="alert success upload-notice" role="status">
          <CircleCheck />
          <div class="alert-body">
            <div class="alert-title">{{ uploadNotice.title }}</div>
            <p>{{ uploadNotice.text }}</p>
          </div>
          <div class="notice-actions">
            <RouterLink class="btn outline sm" :to="tasksPath"><ListChecks />查看任务</RouterLink>
            <RouterLink class="btn outline sm" :to="`/teacher/versions/${lastUpload.versionId}/preview`">
              <Eye />预览版本
            </RouterLink>
            <button type="button" class="icon-btn" aria-label="关闭上传提示" @click="lastUpload = null"><X /></button>
          </div>
        </div>

        <!-- Action error -->
        <div v-if="actionError" class="form-error action-error" role="alert">
          <AlertCircle />
          <div class="grow">
            <b>{{ teacherErrorHeading(actionError, '操作没有成功') }}</b>
            <p>{{ teacherErrorText(actionError) }}</p>
            <span v-if="actionError.requestId" class="req-line">
              <span class="faint">请求号</span><span class="mono request-id">{{ actionError.requestId }}</span>
            </span>
          </div>
          <button type="button" class="icon-btn" aria-label="关闭错误提示" @click="actionError = null"><X /></button>
        </div>

        <div class="search-summary">
          <div class="search-summary-main">
            <h2 class="tab-heading">资料目录</h2>
            <p class="tab-desc">学生只可见已发布生效版本；草稿、待发布与失败版本仅教师可见。按更新时间倒序排列。</p>
          </div>
          <button type="button" class="btn primary" @click="openNewMaterial()"><Upload />新建资料</button>
        </div>

        <!-- Filter toolbar -->
        <div class="mat-toolbar card">
          <div class="toolbar-main">
            <div class="input-wrap mat-search">
              <Search />
              <input
                v-model="keywordInput"
                class="input input-sm"
                type="search"
                placeholder="搜索资料标题…"
                aria-label="搜索资料标题"
                maxlength="100"
                @keyup.enter="submitKeyword"
              />
              <span class="input-suffix">
                <button v-if="keywordInput" type="button" class="search-clear" aria-label="清空关键词" @click="clearKeyword"><X /></button>
              </span>
            </div>
            <select
              v-model="filters.kbId"
              class="select-native input-sm filter-select"
              aria-label="按知识库筛选"
              :disabled="kbLoading || !kbs.length"
              @change="applyFilters"
            >
              <option value="">全部知识库</option>
              <option v-for="kb in kbs" :key="kb.id" :value="kb.id">{{ kb.name }}</option>
            </select>
            <select
              v-model="filters.status"
              class="select-native input-sm filter-select"
              aria-label="按状态筛选"
              @change="applyFilters"
            >
              <option value="">全部状态</option>
              <option value="UNPUBLISHED">未发布</option>
              <option value="PUBLISHED">已发布</option>
              <option value="WITHDRAWN">已撤回</option>
            </select>
            <select
              v-model="filters.fileType"
              class="select-native input-sm filter-select"
              aria-label="按文件类型筛选"
              @change="applyFilters"
            >
              <option value="">全部类型</option>
              <option v-for="(label, value) in fileTypeLabel" :key="value" :value="value">{{ label }}</option>
            </select>
            <button v-if="activeFilterCount" type="button" class="btn ghost sm clear-filters" @click="resetFilters">
              <X />清除筛选
            </button>
          </div>
          <div class="toolbar-side">
            <button
              type="button"
              class="btn ghost sm icon-only"
              :disabled="materialsLoading"
              aria-label="刷新资料列表"
              title="刷新资料列表"
              @click="refreshMaterials"
            >
              <RefreshCw :class="{ spin: materialsLoading }" />
            </button>
          </div>
        </div>

        <div class="list-summary">
          <span>
            <b>{{ materialsLoaded ? materialsPage.total : '—' }}</b> 份资料
            <template v-if="hasFilters"> · 已应用 {{ activeFilterCount }} 项筛选</template>
          </span>
          <span class="list-sort"><ArrowDownWideNarrow />按更新时间倒序</span>
          <span v-if="pollRunning" class="poll-chip"><LoaderCircle class="spin" />正在自动刷新处理中资料…</span>
          <span v-else-if="pollStopped && hasProcessingDraft" class="poll-chip stopped">
            自动刷新已暂停
            <button type="button" class="link-btn" @click="refreshPage"><RefreshCw />刷新并继续</button>
          </span>
        </div>

        <!-- Materials list states -->
        <div v-if="materialsLoading && !materialsLoaded" class="material-list" aria-label="正在加载资料">
          <article v-for="i in 3" :key="i" class="material-card card">
            <div class="skeleton" style="width: 46px; height: 46px; border-radius: 13px; flex-shrink: 0"></div>
            <div class="grow">
              <div class="skeleton" style="height: 17px; width: 42%"></div>
              <div class="skeleton" style="height: 11px; width: 60%; margin-top: 10px"></div>
              <div class="skeleton" style="height: 24px; width: 30%; margin-top: 12px; border-radius: 8px"></div>
            </div>
            <div class="skeleton" style="height: 31px; width: 220px; border-radius: 9px"></div>
          </article>
        </div>

        <TeacherErrorState
          v-else-if="materialsError"
          compact
          title="资料列表加载失败"
          :message="teacherErrorText(materialsError)"
          :code="materialsError.code"
          :request-id="materialsError.requestId"
          tone="error"
        >
          <button type="button" class="btn primary sm" @click="loadMaterials()"><RefreshCw />重新加载</button>
          <button v-if="hasFilters" type="button" class="btn outline sm" @click="resetFilters">重置筛选</button>
        </TeacherErrorState>

        <div v-else-if="!materials.length" class="empty-state card material-empty">
          <div class="empty-icon"><SearchX v-if="hasFilters" /><FolderOpen v-else /></div>
          <h3>{{ hasFilters ? '没有符合条件的资料' : '还没有课程资料' }}</h3>
          <p v-if="hasFilters">尝试更换关键词、放宽知识库或状态筛选，也可以清除全部筛选查看所有资料。</p>
          <p v-else-if="kbLoaded && !kbs.length">资料必须归属一个知识库。请先创建知识库，再上传第一份课程资料；学生只能看到已发布资料。</p>
          <p v-else>上传第一份课程资料，稍等解析与建索引完成，再到“查看版本”核对预览并确认发布。未发布的资料学生不可见。</p>
          <div class="empty-actions">
            <template v-if="hasFilters">
              <button type="button" class="btn primary" @click="resetFilters"><X />清除筛选</button>
            </template>
            <template v-else-if="kbLoaded && !kbs.length">
              <button type="button" class="btn primary" @click="goCreateKbFromUpload"><Plus />先创建知识库</button>
            </template>
            <template v-else>
              <button type="button" class="btn primary" @click="openNewMaterial()"><Upload />上传第一份资料</button>
            </template>
          </div>
        </div>

        <template v-else>
          <div class="material-list" :class="{ 'is-loading': materialsLoading }" :aria-busy="materialsLoading">
            <article
              v-for="m in materials"
              :key="m.id"
              class="material-card card"
              :class="{ 'is-withdrawn': m.status === 'WITHDRAWN', 'is-busy': !!busyAction }"
            >
              <TeacherFileIcon :type="m.fileType" size="md" />
              <div class="material-main">
                <div class="material-top">
                  <h3 class="material-title" :title="m.title">{{ m.title }}</h3>
                  <span class="badge" :class="`tone-${materialStatusMeta[m.status]?.tone || 'neutral'}`">
                    <i class="dot"></i>{{ materialStatusMeta[m.status]?.label || m.status }}
                  </span>
                  <span v-if="m.effectiveVersion" class="badge tone-violet">
                    <BadgeCheck />{{ m.status === 'WITHDRAWN' ? '保留生效版本' : '生效版本' }} v{{ m.effectiveVersion.versionNo }}
                  </span>
                  <span v-else class="badge tone-neutral"><CircleSlash />暂无生效版本</span>
                </div>

                <div class="material-meta">
                  <span><LibraryBig />{{ m.kbName }}</span>
                  <span><FileType />{{ fileTypeLabel[m.fileType] || m.fileType }}</span>
                  <span v-if="m.versionCount != null"><History />{{ m.versionCount }} 个版本</span>
                  <span><Clock3 />更新于 {{ formatDateTime(m.updatedAt) }}</span>
                </div>

                <div v-if="m.draftVersion" class="material-draft">
                  <span class="draft-chip" :class="`tone-${versionStatusMeta[m.draftVersion.status]?.tone || 'neutral'}`">
                    <component :is="draftIcon(m.draftVersion.status)" :class="{ spin: isDraftSpinning(m.draftVersion.status) }" />
                    草稿 v{{ m.draftVersion.versionNo }} · {{ versionStatusMeta[m.draftVersion.status]?.label || m.draftVersion.status }}
                  </span>
                  <span class="draft-desc">{{ draftHint(m.draftVersion.status) }}</span>
                  <button
                    v-if="m.draftVersion.status === 'PENDING_PUBLISH'"
                    type="button"
                    class="link-btn draft-link"
                    @click="goPreview(m)"
                  >
                    去核对并发布 <ArrowRight />
                  </button>
                  <button
                    v-else-if="m.draftVersion.status === 'FAILED'"
                    type="button"
                    class="link-btn draft-link"
                    @click="openVersions(m)"
                  >
                    查看原因与重试 <ArrowRight />
                  </button>
                  <button
                    v-else-if="isDraftSpinning(m.draftVersion.status)"
                    type="button"
                    class="link-btn draft-link"
                    @click="goPreview(m)"
                  >
                    查看处理状态 <ArrowRight />
                  </button>
                </div>
                <div v-else-if="m.effectiveVersion" class="material-draft">
                  <span class="draft-desc">
                    <CircleCheck />
                    {{ m.status === 'WITHDRAWN' ? '资料已撤回，恢复后原生效版本将重新可见。' : `当前生效版本 v${m.effectiveVersion.versionNo}，学生检索与问答使用此版本。` }}
                  </span>
                </div>
                <div v-else class="material-draft">
                  <span class="draft-desc">
                    <BookMarked />
                    尚未发布任何版本；上传修订版并确认发布后学生可见。
                  </span>
                </div>
              </div>

              <div class="material-actions">
                <button
                  type="button"
                  class="btn outline sm"
                  :disabled="!canPreview(m) || !!busyAction"
                  :title="canPreview(m) ? '预览待发布或生效版本' : '还没有可预览的版本'"
                  @click="goPreview(m)"
                >
                  <Eye />预览
                </button>
                <button type="button" class="btn outline sm" :disabled="!!busyAction" @click="openVersions(m)">
                  <History />查看版本
                </button>
                <button
                  v-if="m.status !== 'WITHDRAWN'"
                  type="button"
                  class="btn soft sm"
                  :disabled="!!busyAction"
                  @click="openRevision(m)"
                >
                  <Upload />上传修订版
                </button>
                <button
                  v-else
                  type="button"
                  class="btn soft sm"
                  :disabled="!!busyAction"
                  @click="restoreMaterial(m)"
                >
                  <RotateCcw />恢复资料
                </button>
                <el-dropdown
                  trigger="click"
                  placement="bottom-end"
                  popper-class="teacher-material-menu"
                  :disabled="!!busyAction"
                  @command="(command: unknown) => onMaterialCommand(command, m)"
                >
                  <button
                    type="button"
                    class="btn ghost sm icon-only more-btn"
                    :disabled="!!busyAction"
                    :aria-label="`更多操作：${m.title}`"
                    title="更多操作"
                  >
                    <Ellipsis />
                  </button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item command="rename" class="menu-item">
                        <PencilLine />重命名
                      </el-dropdown-item>
                      <el-dropdown-item v-if="m.status === 'PUBLISHED'" command="withdraw" class="menu-item">
                        <EyeOff />撤回资料
                      </el-dropdown-item>
                      <el-dropdown-item v-if="m.status === 'WITHDRAWN'" command="restore" class="menu-item">
                        <RotateCcw />恢复资料
                      </el-dropdown-item>
                      <el-dropdown-item divided command="delete" class="menu-item danger">
                        <Trash2 />删除整份资料
                      </el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
              </div>
            </article>
          </div>

          <TeacherPager
            :page="filters.page"
            :page-size="filters.pageSize"
            :page-size-options="[10, 20]"
            :total="materialsPage.total"
            :total-pages="materialsPage.totalPages"
            unit="份"
            :disabled="materialsLoading"
            @change="onPageChange"
          />
        </template>

        <p class="pane-footnote">
          <AlertCircle />
          <span>上传操作只做扩展名与大小预检；实际格式、加密、页数与可提取文本以服务端解析结果为准。解析警告需在预览页逐项核对后确认发布。</span>
        </p>
      </div>

      <!-- Members & invite tab -->
      <div v-if="tab === 'members'" role="tabpanel" aria-label="成员与邀请" class="members-pane">
        <InviteCodeCard :course-id="courseId" :course-name="course.name" />
        <StudentRoster :course-id="courseId" />
        <section class="quick-links card">
          <div class="quick-head">
            <h3>继续管理课程</h3>
            <p>查看入库进度、核对课程审计，或回到学习端预览学生视角。</p>
          </div>
          <div class="quick-grid">
            <RouterLink :to="tasksPath" class="quick-link">
              <span class="q-icon"><ListChecks /></span>
              <div class="grow">
                <b>入库任务</b>
                <span>查看解析、向量化与建索引进度，处理失败重试</span>
              </div>
              <ArrowRight />
            </RouterLink>
            <RouterLink :to="auditPath" class="quick-link">
              <span class="q-icon"><ScrollText /></span>
              <div class="grow">
                <b>课程审计</b>
                <span>按动作、操作者与请求号查询课程元数据事件</span>
              </div>
              <ArrowRight />
            </RouterLink>
            <RouterLink :to="studentPath" class="quick-link">
              <span class="q-icon"><BookOpen /></span>
              <div class="grow">
                <b>学生视图</b>
                <span>查看学生可见的课程资料与学习入口</span>
              </div>
              <ArrowRight />
            </RouterLink>
          </div>
        </section>
      </div>

      <!-- Upload dialog -->
      <TeacherUploadDialog
        v-model="uploadOpen"
        :mode="uploadMode"
        :course-id="courseId"
        :material="uploadMaterial"
        :kbs="kbs"
        :kbs-loading="kbLoading"
        :kbs-error="kbError"
        :initial-kb-id="uploadInitialKbId"
        @uploaded="onUploaded"
        @go-kb="goCreateKbFromUpload"
        @retry-kbs="loadKbs()"
      />

      <!-- Version history drawer -->
      <VersionHistoryDrawer v-model="versionsOpen" :material="versionsMaterial" @changed="onVersionsChanged" />

      <!-- Rename dialog -->
      <el-dialog
        v-model="renameOpen"
        title="重命名资料"
        width="500px"
        append-to-body
        :close-on-click-modal="false"
        :close-on-press-escape="!renameBusy"
        :show-close="!renameBusy"
        :before-close="beforeRenameClose"
        @opened="focusRename"
        @closed="resetRename"
      >
        <div class="rename-dialog">
          <div class="field">
            <label for="teacher-rename-title">
              <span>资料标题 <span class="req-mark">*</span></span>
              <span class="counter" :class="{ over: renameLen > 150 }">{{ renameLen }}/150</span>
            </label>
            <input
              id="teacher-rename-title"
              ref="renameInputRef"
              v-model="renameTitle"
              class="input"
              :class="{ 'is-invalid': !!renameError }"
              type="text"
              maxlength="150"
              autocomplete="off"
              :disabled="renameBusy"
              :aria-invalid="!!renameError"
              aria-describedby="teacher-rename-hint teacher-rename-error"
              @input="onRenameInput"
              @keyup.enter="submitRename"
            />
            <p id="teacher-rename-hint" class="hint">仅修改资料显示标题；版本内容、片段与已有引用快照不会改变。</p>
            <p v-if="renameError" id="teacher-rename-error" class="error-text" role="alert">{{ renameError }}</p>
          </div>
          <div v-if="renameServerError" class="form-error rename-error" role="alert">
            <AlertCircle />
            <div class="grow">
              <b>{{ teacherErrorHeading(renameServerError, '重命名没有成功') }}</b>
              <p>{{ teacherErrorText(renameServerError) }}</p>
              <span v-if="renameServerError.requestId" class="req-line">
                <span class="faint">请求号</span><span class="mono request-id">{{ renameServerError.requestId }}</span>
              </span>
            </div>
          </div>
          <p class="dialog-note">
            <PencilLine />
            <span>标题最多 150 个字符；如仅想改变排序或显示，可保留原标题。修改后学生端与工作台都会显示新标题。</span>
          </p>
        </div>
        <template #footer>
          <div class="dialog-footer">
            <span class="foot-hint">{{ renameTarget ? `原资料：${renameTarget.title}` : '' }}</span>
            <div class="foot-actions">
              <button type="button" class="btn ghost" :disabled="renameBusy" @click="renameOpen = false">取消</button>
              <button type="button" class="btn primary" :disabled="renameBusy" @click="submitRename">
                <LoaderCircle v-if="renameBusy" class="spin" /><PencilLine v-else />{{ renameBusy ? '正在保存…' : '保存新标题' }}
              </button>
            </div>
          </div>
        </template>
      </el-dialog>
    </template>
  </div>
</template>

<style scoped lang="scss">
.teacher-materials {
  padding-bottom: 60px;
}

.course-error-wrap {
  width: min(100%, 780px);
  margin: 56px auto 0;
}

.page-skeleton {
  padding-top: 4px;
}

/* Header */
.course-ribbon {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 16px;
  padding: 11px 13px;
  border-radius: 17px;
  border: 1px solid var(--line);
  background:
    linear-gradient(140deg, rgba(247, 246, 255, 0.9) 0%, rgba(255, 255, 255, 0.96) 65%);
  box-shadow: var(--shadow-xs);
  max-width: 760px;
}
.course-ribbon-main {
  flex: 1;
  min-width: 0;
}
.course-name-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  b {
    font-size: 15.5px;
    font-weight: 690;
    color: var(--ink-strong);
    letter-spacing: -0.01em;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    max-width: 100%;
  }
}
.course-ribbon-meta {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 3px;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.6;
  overflow: hidden;
  white-space: nowrap;
  > i { width: 3px; height: 3px; border-radius: 50%; background: var(--line-strong); flex-shrink: 0; }
  > span { overflow: hidden; text-overflow: ellipsis; }
  .course-desc { min-width: 0; }
}
.student-view-link { flex-shrink: 0; }

/* Stats */
.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 13px;
  margin-top: 18px;
}
.stat-card {
  --tone: var(--accent);
  --tone-bg: var(--accent-soft);
  position: relative;
  padding: 16px 18px 15px;
  border-radius: 18px;
  overflow: hidden;
  transition: border-color 0.2s var(--ease), box-shadow 0.2s var(--ease), transform 0.2s var(--ease);
  &:hover { border-color: var(--accent-line); box-shadow: var(--shadow-sm); transform: translateY(-1px); }
  &.tone-blue { --tone: var(--tone-blue); --tone-bg: var(--tone-blue-bg); }
  &.tone-success { --tone: var(--success); --tone-bg: var(--success-soft); }
  &.tone-warning { --tone: var(--warning); --tone-bg: var(--warning-soft); }
  &.tone-slate { --tone: var(--neutral); --tone-bg: var(--neutral-soft); }
  &.attention {
    border-color: var(--warning-line);
    background: linear-gradient(145deg, #fffbf5 0%, #ffffff 70%);
  }
}
.stat-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.stat-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--muted);
  letter-spacing: 0.01em;
}
.stat-icon {
  width: 34px;
  height: 34px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  background: var(--tone-bg);
  color: var(--tone);
  svg { width: 17px; height: 17px; }
}
.stat-value {
  display: flex;
  align-items: baseline;
  gap: 4px;
  margin-top: 2px;
  font-size: 30px;
  font-weight: 740;
  letter-spacing: -0.03em;
  color: var(--ink-strong);
  line-height: 1.25;
  font-variant-numeric: tabular-nums;
  small { font-size: 11.5px; font-weight: 550; color: var(--faint); letter-spacing: 0; }
}
.stat-hint {
  margin-top: 3px;
  font-size: 10.5px;
  color: var(--faint);
  line-height: 1.55;
}
.stats-alert {
  margin-top: 12px;
  align-items: flex-start;
  padding: 11px 13px;
  font-size: 12.5px;
  > svg { flex-shrink: 0; }
  .alert-title { font-size: 12.5px; }
  p { font-size: 12px; line-height: 1.65; margin-top: 1px; }
  .req-line { display: inline-flex; align-items: center; gap: 4px; font-size: 10.5px; margin-top: 4px; }
  .btn { flex-shrink: 0; }
}

/* Tabs */
.workspace-tabs {
  margin-top: 24px;
  margin-bottom: 18px;
  gap: 2px;
  button {
    position: relative;
    padding: 11px 14px;
    font-size: 13.5px;
  }
}
.tab-count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 20px;
  height: 19px;
  padding: 0 6px;
  margin-left: 2px;
  border-radius: 999px;
  background: var(--surface-2);
  border: 1px solid var(--line);
  color: var(--muted);
  font-size: 10.5px;
  font-weight: 650;
  font-variant-numeric: tabular-nums;
  line-height: 1;
}
.workspace-tabs button.active .tab-count {
  background: var(--accent-soft);
  border-color: var(--accent-line);
  color: var(--accent-strong);
}

/* Shared tab headings */
.tab-heading {
  font-size: 18px;
  font-weight: 700;
  letter-spacing: -0.015em;
  color: var(--ink-strong);
}
.tab-desc {
  margin-top: 4px;
  max-width: 700px;
  color: var(--muted);
  font-size: 12.5px;
  line-height: 1.7;
}

/* Materials pane */
.materials-pane {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.upload-notice {
  align-items: center;
  padding: 11px 13px;
  gap: 10px;
  > svg { flex-shrink: 0; }
  .alert-title { font-size: 12.5px; }
  p { font-size: 12px; line-height: 1.6; margin-top: 1px; }
  .notice-actions {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
    flex-shrink: 0;
  }
}
.action-error {
  align-items: flex-start;
  > svg { flex-shrink: 0; margin-top: 2px; }
  b { display: block; font-size: 12.5px; }
  p { font-size: 12px; line-height: 1.65; margin-top: 1px; }
  .req-line { display: inline-flex; align-items: center; gap: 4px; font-size: 10.5px; margin-top: 5px; }
}
.search-summary {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
  margin-top: 3px;
}
.mat-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 9px 10px;
  border-radius: 15px;
  flex-wrap: wrap;
}
.toolbar-main {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
  flex: 1;
  min-width: 0;
}
.mat-search {
  flex: 1;
  min-width: 210px;
  max-width: 300px;
  > input {
    padding-right: 32px;
    background: var(--surface-2);
    border-color: var(--line);
    &::-webkit-search-cancel-button { display: none; }
  }
}
.search-clear {
  width: 24px;
  height: 24px;
  border-radius: 7px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: var(--muted);
  svg { width: 13px; height: 13px; }
  &:hover { background: var(--surface-3); color: var(--ink-strong); }
}
.filter-select {
  width: auto;
  min-width: 124px;
  max-width: 190px;
  min-height: 34px;
  padding: 6px 30px 6px 10px;
  font-size: 12.5px;
  background-color: var(--surface);
  border-color: var(--line);
}
.clear-filters { color: var(--accent); }
.toolbar-side { display: inline-flex; align-items: center; gap: 4px; flex-shrink: 0; }
.list-summary {
  display: flex;
  align-items: center;
  gap: 8px 14px;
  flex-wrap: wrap;
  padding: 0 3px;
  color: var(--muted);
  font-size: 12px;
  b { color: var(--ink-strong); font-weight: 680; font-variant-numeric: tabular-nums; }
}
.list-sort {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--faint);
  font-size: 11px;
  svg { width: 12px; height: 12px; }
}
.poll-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  margin-left: auto;
  color: var(--accent-strong);
  font-size: 11px;
  background: var(--accent-soft);
  border: 1px solid var(--accent-line);
  border-radius: 999px;
  padding: 2px 9px;
  svg { width: 12px; height: 12px; }
  &.stopped { color: var(--warning); background: var(--warning-soft); border-color: var(--warning-line); }
  .link-btn { font-size: 11px; }
}
.material-list {
  display: flex;
  flex-direction: column;
  gap: 9px;
  transition: opacity 0.18s var(--ease);
  &.is-loading { opacity: 0.62; }
}
.material-card {
  display: flex;
  align-items: center;
  gap: 13px;
  padding: 14px 15px;
  border-radius: 17px;
  transition: border-color 0.2s var(--ease), box-shadow 0.2s var(--ease), transform 0.2s var(--ease);
  &:hover {
    border-color: var(--accent-line);
    box-shadow: var(--shadow-sm);
  }
  &.is-withdrawn {
    background: linear-gradient(140deg, #fffdfa 0%, #ffffff 70%);
    border-color: #f1e7d7;
  }
  &.is-busy { opacity: 0.72; }
}
.material-main {
  flex: 1;
  min-width: 0;
}
.material-top {
  display: flex;
  align-items: center;
  gap: 5px 6px;
  flex-wrap: wrap;
}
.material-title {
  font-size: 15px;
  font-weight: 680;
  color: var(--ink-strong);
  letter-spacing: -0.012em;
  line-height: 1.45;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 100%;
  margin-right: 2px;
}
.material-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 12px;
  margin-top: 5px;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.55;
  > span {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    min-width: 0;
  }
  svg { width: 12px; height: 12px; color: var(--faint); flex-shrink: 0; }
}
.material-draft {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px 8px;
  margin-top: 8px;
}
.draft-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 8px;
  border-radius: 8px;
  font-size: 11px;
  font-weight: 650;
  line-height: 1.45;
  border: 1px solid var(--neutral-line);
  background: var(--neutral-soft);
  color: var(--neutral);
  svg { width: 12px; height: 12px; }
  &.tone-info { color: var(--info); background: var(--info-soft); border-color: var(--info-line); }
  &.tone-warning { color: var(--warning); background: var(--warning-soft); border-color: var(--warning-line); }
  &.tone-danger { color: var(--danger); background: var(--danger-soft); border-color: var(--danger-line); }
  &.tone-success { color: var(--success); background: var(--success-soft); border-color: var(--success-line); }
}
.draft-desc {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.55;
  svg { width: 13px; height: 13px; flex-shrink: 0; color: var(--faint); }
}
.draft-link { font-size: 11.5px; gap: 2px; svg { width: 12px; height: 12px; } }
.material-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-shrink: 0;
  gap: 5px;
  flex-wrap: wrap;
  max-width: 360px;
  .more-btn { min-width: 30px; min-height: 30px; padding: 6px; }
}
.material-empty {
  padding: 42px 24px;
}
.pane-footnote {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin-top: 2px;
  padding: 0 3px;
  color: var(--faint);
  font-size: 11px;
  line-height: 1.7;
  svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 2px; color: var(--accent); }
}

/* Members pane */
.members-pane {
  display: flex;
  flex-direction: column;
  gap: 18px;
}
.quick-links {
  padding: 17px 19px 18px;
}
.quick-head {
  margin-bottom: 10px;
  h3 { font-size: 15px; font-weight: 680; color: var(--ink-strong); }
  p { margin-top: 3px; color: var(--muted); font-size: 12px; line-height: 1.65; }
}
.quick-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 9px;
}
.quick-link {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 11px 12px;
  border-radius: 13px;
  border: 1px solid var(--line);
  background: var(--surface-2);
  color: var(--ink);
  transition: border-color 0.18s var(--ease), background 0.18s var(--ease), transform 0.18s var(--ease);
  > svg { width: 14px; height: 14px; color: var(--faint); flex-shrink: 0; }
  &:hover {
    border-color: var(--accent-line);
    background: #fcfbff;
    color: var(--ink);
    transform: translateY(-1px);
  }
  b { display: block; font-size: 12.5px; font-weight: 650; color: var(--ink-strong); }
  span { display: block; margin-top: 1px; font-size: 10.5px; color: var(--muted); line-height: 1.55; }
  .q-icon {
    width: 32px;
    height: 32px;
    border-radius: 10px;
    display: grid;
    place-items: center;
    flex-shrink: 0;
    background: var(--surface);
    border: 1px solid var(--line);
    color: var(--accent);
    svg { width: 15px; height: 15px; }
  }
}

/* Rename dialog */
.rename-dialog {
  display: flex;
  flex-direction: column;
  gap: 13px;
}
.rename-error {
  align-items: flex-start;
  > svg { flex-shrink: 0; margin-top: 2px; }
  b { display: block; font-size: 12.5px; }
  p { font-size: 12px; line-height: 1.65; margin-top: 1px; }
  .req-line { display: inline-flex; align-items: center; gap: 4px; font-size: 10.5px; margin-top: 5px; }
}
.dialog-note {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  padding: 9px 11px;
  border-radius: 10px;
  border: 1px solid var(--line-soft);
  background: var(--surface-2);
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.7;
  svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 3px; color: var(--accent); }
}
.req-mark { color: var(--danger); font-weight: 600; }
.counter {
  font-size: 11px;
  font-weight: 500;
  color: var(--faint);
  font-variant-numeric: tabular-nums;
  &.over { color: var(--danger); }
}
.input.is-invalid {
  border-color: var(--danger);
  box-shadow: 0 0 0 3px rgba(214, 76, 96, 0.09);
}
.dialog-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  width: 100%;
}
.foot-hint {
  flex: 1;
  min-width: 120px;
  text-align: left;
  font-size: 11.5px;
  color: var(--faint);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.foot-actions { display: inline-flex; align-items: center; gap: 8px; flex-shrink: 0; }
.req-line { display: inline-flex; align-items: center; gap: 4px; }

/* Dropdown menu content (teleported, still scoped to this component) */
.menu-item {
  display: inline-flex !important;
  align-items: center;
  gap: 7px;
  svg { width: 14px; height: 14px; }
  &.danger { color: var(--danger); }
}
:global(.teacher-material-menu) {
  border-radius: 13px !important;
  padding: 5px !important;
}
:global(.teacher-material-menu .el-dropdown-menu__item) {
  border-radius: 8px;
  font-size: 12.5px;
  padding: 7px 10px;
}
:global(.teacher-material-menu .el-dropdown-menu__item.danger) {
  color: var(--danger);
}
:global(.teacher-material-menu .el-dropdown-menu__item.danger:hover) {
  background: var(--danger-soft);
  color: var(--danger);
}

@media (max-width: 1180px) {
  .stat-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .material-card { flex-wrap: wrap; }
  .material-main { flex-basis: calc(100% - 60px); }
  .material-actions {
    max-width: none;
    width: 100%;
    justify-content: flex-start;
    padding-left: 59px;
  }
  .quick-grid { grid-template-columns: 1fr; }
}
@media (max-width: 900px) {
  .page-head { gap: 14px; }
  .mat-search { max-width: none; flex-basis: 100%; }
  .filter-select { flex: 1; max-width: none; min-width: 110px; }
  .upload-notice { flex-wrap: wrap; align-items: flex-start; }
  .notice-actions { width: 100%; padding-left: 27px; }
}
@media (max-width: 640px) {
  .stat-grid { grid-template-columns: 1fr 1fr; gap: 9px; }
  .stat-card { padding: 13px 13px 12px; }
  .stat-value { font-size: 25px; }
  .course-ribbon { flex-wrap: wrap; }
  .student-view-link { margin-left: 54px; }
  .material-actions { padding-left: 0; }
  .material-main { flex-basis: 100%; }
  .poll-chip { margin-left: 0; }
  .workspace-tabs { margin-top: 18px; }
}
</style>
