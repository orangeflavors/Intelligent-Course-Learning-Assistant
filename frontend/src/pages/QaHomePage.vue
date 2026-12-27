<script setup lang="ts">
/**
 * QA home: pick a fixed knowledge-base scope, start a conversation, and manage
 * the current user's own history (cursor pagination, rename, delete).
 */
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ArrowLeft,
  ArrowUpRight,
  BookOpen,
  BookOpenCheck,
  Check,
  ChevronDown,
  ChevronRight,
  Copy,
  FileCheck2,
  FolderOpen,
  History,
  Info,
  LayoutDashboard,
  Layers,
  LibraryBig,
  Lightbulb,
  LoaderCircle,
  LockKeyhole,
  MessageSquarePlus,
  Pencil,
  RefreshCw,
  ShieldCheck,
  Sparkles,
  Trash2,
  TriangleAlert,
} from 'lucide-vue-next'
import { errorMessage, isApiError, kbApi, newIdempotencyKey, qaApi } from '@/api'
import CourseIcon from '@/components/CourseIcon.vue'
import { useAuthStore } from '@/stores/auth'
import { useCoursesStore } from '@/stores/courses'
import type { CourseSummary, KnowledgeBase, QaSession, QaSessionListItem } from '@/types'
import { copyText, sessionListStatus } from '@/composables/useQaPresentation'
import { confirmDeleteSession, useQaSessionRename } from '@/composables/useQaSessionDialogs'
import { formatFullDateTime, timeAgo } from '@/utils/format'
import { suggestionsForCourse } from '@/utils/suggestions'

type PageState = 'loading' | 'ready' | 'disabled' | 'forbidden' | 'notfound' | 'error'

const route = useRoute()
const router = useRouter()
const courses = useCoursesStore()
const auth = useAuthStore()

const courseId = computed(() => String(route.params.courseId || ''))
const course = ref<CourseSummary | null>(null)
const pageState = ref<PageState>('loading')
const loadError = ref('')
const loadErrorRequestId = ref('')

/* --------------------------------- Knowledge bases -------------------------- */
const kbs = ref<KnowledgeBase[]>([])
const kbLoading = ref(true)
const kbError = ref('')
const kbErrorRequestId = ref('')
const selectedIds = ref<string[]>([])
const createError = ref<{ message: string; requestId: string; code: string } | null>(null)
const creating = ref(false)
const creatingQuestion = ref<string | null>(null)
const newCardEl = ref<HTMLElement | null>(null)

let loadSeq = 0
let createKey = newIdempotencyKey()

const availableKbs = computed(() => kbs.value.filter((kb) => kb.publishedMaterialCount > 0))
const hasUsableKb = computed(() => availableKbs.value.length > 0)
const publishedTotal = computed(() => kbs.value.reduce((sum, kb) => sum + (Number(kb.publishedMaterialCount) || 0), 0))
const selectedKbs = computed(() => kbs.value.filter((kb) => selectedIds.value.includes(kb.id)))
const selectedPublishedCount = computed(() => selectedKbs.value.reduce((sum, kb) => sum + (Number(kb.publishedMaterialCount) || 0), 0))
const selectedEmptyCount = computed(() => selectedKbs.value.filter((kb) => kb.publishedMaterialCount === 0).length)
const scopeReady = computed(
  () => hasUsableKb.value && selectedIds.value.length >= 1 && selectedIds.value.length <= 20 && selectedPublishedCount.value > 0,
)
const canCreate = computed(() => pageState.value === 'ready' && !creating.value && !kbLoading.value && scopeReady.value)
const suggestions = computed(() => suggestionsForCourse(course.value?.name))

function isPublishedKb(kb: KnowledgeBase): boolean {
  return kb.publishedMaterialCount > 0
}

/* ----------------------------------- History -------------------------------- */
const SESSIONS_LIMIT = 10
const sessions = ref<QaSessionListItem[]>([])
const sessionsLoading = ref(false)
const sessionsLoaded = ref(false)
const sessionsError = ref('')
const sessionsErrorRequestId = ref('')
const nextCursor = ref<string | null>(null)
const loadingMore = ref(false)
const moreError = ref('')
const deletingId = ref<string | null>(null)
let sessionsSeq = 0

/* ---------------------------------- Lifecycle ------------------------------- */
watch(
  courseId,
  () => {
    void loadPage()
  },
  { immediate: true },
)

watch(selectedIds, () => {
  createKey = newIdempotencyKey()
  createError.value = null
})

onBeforeUnmount(() => {
  loadSeq += 1
  sessionsSeq += 1
})

/* ----------------------------------- Loading -------------------------------- */
async function loadPage(): Promise<void> {
  const seq = ++loadSeq
  pageState.value = 'loading'
  course.value = null
  kbs.value = []
  selectedIds.value = []
  sessions.value = []
  sessionsLoaded.value = false
  sessionsError.value = ''
  nextCursor.value = null
  moreError.value = ''
  createError.value = null
  loadError.value = ''
  loadErrorRequestId.value = ''
  kbError.value = ''
  creating.value = false
  creatingQuestion.value = null
  deletingId.value = null
  createKey = newIdempotencyKey()
  try {
    const loaded = await courses.fetchCourse(courseId.value, true)
    if (seq !== loadSeq) return
    course.value = loaded
    if (loaded.status === 'DISABLED') {
      pageState.value = 'disabled'
      return
    }
    pageState.value = 'ready'
    // Both sub-sections render independently; a failure in one must not blank the other.
    void loadKbs(seq)
    void loadSessions(true)
  } catch (err) {
    if (seq !== loadSeq) return
    handlePageError(err)
  }
}

function handlePageError(err: unknown): void {
  if (isApiError(err)) {
    if (err.status === 401) return
    if (err.status === 403 && err.code === 'COURSE_DISABLED') {
      pageState.value = 'disabled'
      return
    }
    if (err.status === 403) {
      pageState.value = 'forbidden'
      return
    }
    if (err.status === 404) {
      pageState.value = 'notfound'
      return
    }
    loadError.value = err.message || '页面加载失败，请稍后重试。'
    loadErrorRequestId.value = err.requestId || ''
  } else {
    loadError.value = errorMessage(err, '页面加载失败，请稍后重试。')
    loadErrorRequestId.value = ''
  }
  pageState.value = 'error'
}

async function loadKbs(seq = loadSeq, resetSelection = true): Promise<void> {
  kbLoading.value = true
  kbError.value = ''
  kbErrorRequestId.value = ''
  try {
    const list = await kbApi.list(courseId.value)
    if (seq !== loadSeq) return
    kbs.value = Array.isArray(list) ? list : []
    const defaults = kbs.value
      .filter((kb) => kb.publishedMaterialCount > 0)
      .slice(0, 20)
      .map((kb) => kb.id)
    if (resetSelection) {
      selectedIds.value = defaults
    } else {
      // Preserve a manual selection after a scope conflict; never silently widen the scope.
      const existing = new Set(kbs.value.map((kb) => kb.id))
      selectedIds.value = selectedIds.value.filter((id) => existing.has(id))
    }
  } catch (err) {
    if (seq !== loadSeq) return
    if (isApiError(err)) {
      if (err.status === 401) return
      if (err.status === 403 && err.code === 'COURSE_DISABLED') {
        pageState.value = 'disabled'
        return
      }
      if (err.status === 403) {
        pageState.value = 'forbidden'
        return
      }
      if (err.status === 404) {
        pageState.value = 'notfound'
        return
      }
      kbError.value = err.message || '知识库加载失败，请稍后重试。'
      kbErrorRequestId.value = err.requestId || ''
    } else {
      kbError.value = errorMessage(err, '知识库加载失败，请稍后重试。')
    }
  } finally {
    if (seq === loadSeq) kbLoading.value = false
  }
}

async function reloadKbs(preserveSelection = false): Promise<void> {
  await loadKbs(loadSeq, !preserveSelection)
}

/* ------------------------------- Scope selection ---------------------------- */
function toggleKb(kb: KnowledgeBase): void {
  if (creating.value || kbLoading.value || !hasUsableKb.value) return
  if (selectedIds.value.includes(kb.id)) {
    selectedIds.value = selectedIds.value.filter((id) => id !== kb.id)
    return
  }
  if (selectedIds.value.length >= 20) {
    ElMessage.warning('最多选择 20 个知识库。')
    return
  }
  selectedIds.value = [...selectedIds.value, kb.id]
}

function selectAllPublished(): void {
  if (creating.value) return
  const ids = availableKbs.value.map((kb) => kb.id)
  if (ids.length > 20) {
    selectedIds.value = ids.slice(0, 20)
    ElMessage.info('最多选择 20 个知识库，已选中前 20 个包含已发布资料的知识库。')
  } else {
    selectedIds.value = ids
  }
}

function clearSelected(): void {
  if (creating.value) return
  selectedIds.value = []
}

function allPublishedSelected(): boolean {
  return availableKbs.value.length > 0 && availableKbs.value.every((kb) => selectedIds.value.includes(kb.id))
}

function scrollToNew(): void {
  void nextTick(() => {
    newCardEl.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  })
}

/* ------------------------------- Create session ----------------------------- */
function isAmbiguousFailure(err: unknown): boolean {
  if (!isApiError(err)) return true
  return err.status === 0 || err.status >= 500 || err.code === 'IDEMPOTENCY_IN_PROGRESS'
}

function handleCreateError(err: unknown): void {
  if (isApiError(err)) {
    if (err.status === 401) return
    if (err.status === 403) {
      pageState.value = err.code === 'COURSE_DISABLED' ? 'disabled' : 'forbidden'
      return
    }
    if (err.status === 404) {
      pageState.value = 'notfound'
      return
    }
    let message = err.message || '创建会话没有成功，请稍后重试。'
    if (err.code === 'QA_SCOPE_INVALID') {
      message = '所选知识库已失效或不属于本课程，请刷新知识库列表后重新选择。'
    } else if (err.code === 'QA_SCOPE_EMPTY') {
      message = '所选范围暂无已发布资料，请调整知识库范围，或等待教师发布资料后再试。'
    } else if (err.code === 'IDEMPOTENCY_IN_PROGRESS') {
      message = '上一次创建请求仍在处理中，请稍候再点一次（不会重复创建会话）。'
    } else if (err.code === 'RATE_LIMITED') {
      message = err.retryAfter ? `操作过于频繁，请在约 ${err.retryAfter} 秒后重试。` : '操作过于频繁，请稍后重试。'
    } else if (err.code === 'VALIDATION_FAILED') {
      message = err.fieldMessage('knowledgeBaseIds') || '知识库范围不符合要求，请检查选择后重试。'
    } else if (err.code === 'IDEMPOTENCY_KEY_REUSED') {
      createKey = newIdempotencyKey()
      message = '请求冲突，已准备重新提交，请再试一次。'
    } else if (err.status === 0 || err.status >= 500) {
      message = '创建会话的请求未确认，请检查网络后重试（不会重复创建会话）。'
    }
    createError.value = { message, requestId: err.requestId || '', code: err.code }
    ElMessage.error(message)
    return
  }
  createError.value = { message: '创建会话没有成功，请检查网络后重试。', requestId: '', code: '' }
  ElMessage.error(createError.value.message)
}

async function createAndGo(question?: string): Promise<void> {
  if (creating.value || pageState.value !== 'ready') return
  if (!scopeReady.value) {
    if (!hasUsableKb.value) ElMessage.warning('当前课程还没有已发布资料，暂时无法提问。')
    else if (selectedIds.value.length === 0) ElMessage.warning('请先选择至少一个知识库。')
    else ElMessage.warning('所选范围暂无已发布资料，请选择包含已发布资料的知识库。')
    return
  }
  const cid = courseId.value
  const ids = [...selectedIds.value]
  const key = createKey
  const targetQuestion = question?.trim() || undefined
  creating.value = true
  creatingQuestion.value = targetQuestion || null
  createError.value = null
  try {
    let session: QaSession
    try {
      session = await qaApi.createSession(cid, ids, key)
    } catch (firstError) {
      if (!isAmbiguousFailure(firstError)) throw firstError
      // Same key: a timed-out first attempt is replayed instead of creating a second session.
      session = await qaApi.createSession(cid, ids, key)
    }
    await router.push({
      path: `/courses/${cid}/qa/${session.id}`,
      query: targetQuestion ? { q: targetQuestion } : undefined,
    })
    // If the navigation did not unmount this page, reset the guard afterwards.
    creating.value = false
    creatingQuestion.value = null
  } catch (err) {
    creating.value = false
    creatingQuestion.value = null
    handleCreateError(err)
  }
}

async function startWithSuggestion(question: string): Promise<void> {
  if (creating.value || !scopeReady.value) return
  await createAndGo(question)
}

/* ----------------------------------- History -------------------------------- */
async function loadSessions(reset = true): Promise<void> {
  if (!reset && (loadingMore.value || !nextCursor.value)) return
  const seq = ++sessionsSeq
  if (reset) {
    sessionsLoading.value = true
    sessionsError.value = ''
    sessionsErrorRequestId.value = ''
    moreError.value = ''
  } else {
    loadingMore.value = true
    moreError.value = ''
  }
  try {
    const page = reset
      ? await qaApi.listSessions(courseId.value, { limit: SESSIONS_LIMIT })
      : await qaApi.listSessions(courseId.value, { limit: SESSIONS_LIMIT, cursor: nextCursor.value || undefined })
    if (seq !== sessionsSeq) return
    if (reset) {
      sessions.value = page.items || []
      sessionsLoaded.value = true
    } else {
      const known = new Set(sessions.value.map((item) => item.id))
      sessions.value = [...sessions.value, ...(page.items || []).filter((item) => !known.has(item.id))]
    }
    nextCursor.value = page.nextCursor ?? null
  } catch (err) {
    if (seq !== sessionsSeq) return
    if (isApiError(err)) {
      if (err.status === 401) return
      if (err.status === 403 && err.code === 'COURSE_DISABLED') {
        pageState.value = 'disabled'
        return
      }
      if (err.status === 403) {
        pageState.value = 'forbidden'
        return
      }
      if (err.status === 404) {
        pageState.value = 'notfound'
        return
      }
    }
    if (reset) {
      sessionsError.value = errorMessage(err, '历史会话加载失败，请稍后重试。')
      sessionsErrorRequestId.value = isApiError(err) ? err.requestId || '' : ''
      sessionsLoaded.value = false
    } else {
      moreError.value = errorMessage(err, '加载更多失败，请稍后重试。')
    }
  } finally {
    if (seq === sessionsSeq) {
      if (reset) sessionsLoading.value = false
      else loadingMore.value = false
    }
  }
}

function loadMoreSessions(): void {
  if (sessionsLoading.value || loadingMore.value || !nextCursor.value) return
  void loadSessions(false)
}

/**
 * After a delete we refresh the first N rows without flashing a skeleton. The local
 * removal already happened, so a transient refresh failure leaves the list usable.
 */
async function refreshSessionsAfterDelete(): Promise<void> {
  const limit = Math.min(50, Math.max(SESSIONS_LIMIT, sessions.value.length))
  const seq = ++sessionsSeq
  try {
    const page = await qaApi.listSessions(courseId.value, { limit })
    if (seq !== sessionsSeq) return
    sessions.value = page.items || []
    nextCursor.value = page.nextCursor ?? null
    sessionsLoaded.value = true
    sessionsError.value = ''
  } catch (err) {
    if (seq !== sessionsSeq) return
    if (isApiError(err)) {
      if (err.status === 403 && err.code === 'COURSE_DISABLED') pageState.value = 'disabled'
      else if (err.status === 403) pageState.value = 'forbidden'
      else if (err.status === 404) pageState.value = 'notfound'
    }
    // Keep the locally updated list; the next manual refresh can reconcile.
  }
}

function sessionLink(item: QaSessionListItem): string {
  return `/courses/${courseId.value}/qa/${item.id}`
}

async function handleDelete(item: QaSessionListItem): Promise<void> {
  if (deletingId.value) return
  const confirmed = await confirmDeleteSession(item.title)
  if (!confirmed) return
  deletingId.value = item.id
  try {
    await qaApi.deleteSession(item.id, newIdempotencyKey())
    ElMessage.success('会话已删除。')
    sessions.value = sessions.value.filter((row) => row.id !== item.id)
    void refreshSessionsAfterDelete()
  } catch (err) {
    if (isApiError(err)) {
      if (err.status === 401) return
      if (err.status === 404) {
        // Already gone (or just completed in another tab): treat as deleted and refresh.
        ElMessage.info('会话不存在或已被删除。')
        sessions.value = sessions.value.filter((row) => row.id !== item.id)
        void refreshSessionsAfterDelete()
        return
      }
      if (err.status === 403) {
        pageState.value = err.code === 'COURSE_DISABLED' ? 'disabled' : 'forbidden'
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
    deletingId.value = null
  }
}

/* ------------------------------------ Rename -------------------------------- */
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
    const item = sessions.value.find((row) => row.id === updated.id)
    if (item) {
      Object.assign(item, updated, { lastTurn: item.lastTurn })
      sessions.value = [...sessions.value].sort(
        (a, b) => (b.updatedAt || '').localeCompare(a.updatedAt || '') || b.id.localeCompare(a.id),
      )
    }
    void refreshSessionsAfterDelete()
  },
  onGone: () => {
    void refreshSessionsAfterDelete()
  },
  onDisabled: () => {
    pageState.value = 'disabled'
  },
})

function onRenameEnter(event: KeyboardEvent): void {
  if (event.isComposing) return
  event.preventDefault()
  void submitRename()
}

/* ------------------------------------ Helpers -------------------------------- */
function copyReq(requestId: string): void {
  if (!requestId) return
  void copyText(requestId).then((ok) => {
    if (ok) ElMessage.success('请求号已复制。')
    else ElMessage.error('复制失败，请手动选择请求号复制。')
  })
}
</script>

<template>
  <div class="qa-home-root">
    <!-- Loading skeleton -->
    <div v-if="pageState === 'loading'" class="page-shell qa-home" aria-busy="true">
      <div class="qa-hero hero-skeleton">
        <div class="hero-skeleton-text">
          <div class="skeleton sk-line w25"></div>
          <div class="skeleton sk-line w48 big"></div>
          <div class="skeleton sk-line w70"></div>
          <div class="skeleton sk-line w35 small"></div>
        </div>
        <div class="skeleton hero-skeleton-art"></div>
      </div>
      <div class="qa-home-grid">
        <div class="stack">
          <div class="card card-pad"><div class="skeleton sk-line w30"></div><div class="skeleton sk-line w55 big"></div><div class="skeleton sk-block"></div></div>
          <div class="card card-pad"><div class="skeleton sk-line w25"></div><div class="skeleton sk-block short"></div></div>
        </div>
        <div class="card card-pad">
          <div class="skeleton sk-line w30"></div>
          <div v-for="i in 4" :key="i" class="skeleton-row"><div class="skeleton sk-line w70"></div><div class="skeleton sk-line w40 small"></div></div>
        </div>
      </div>
      <span class="sr-only">正在加载问答页面…</span>
    </div>

    <!-- Course disabled -->
    <div v-else-if="pageState === 'disabled'" class="page-shell narrow">
      <div class="card qa-state-card">
        <div class="state-icon warning"><TriangleAlert /></div>
        <span class="eyebrow">COURSE DISABLED</span>
        <h1>{{ course?.name || '当前课程' }} 已停用</h1>
        <p>课程停用期间无法新建问答或查看历史会话。课程恢复后，有效成员可以重新访问；已经中止的回答不会自动继续生成。</p>
        <div class="state-actions">
          <button class="btn primary" type="button" @click="loadPage"><RefreshCw />重新加载</button>
          <RouterLink class="btn outline" to="/courses"><ArrowLeft />返回我的课程</RouterLink>
        </div>
        <p class="state-note">你也可以联系任课教师确认课程恢复时间。</p>
      </div>
    </div>

    <!-- Not found / no access -->
    <div v-else-if="pageState === 'notfound'" class="page-shell narrow">
      <div class="card qa-state-card">
        <div class="state-icon danger"><LockKeyhole /></div>
        <span class="eyebrow">RESOURCE NOT FOUND</span>
        <h1>课程不存在或你无权访问</h1>
        <p>请确认你已通过有效邀请码加入这门课程，或返回“我的课程”重新选择。</p>
        <div class="state-actions">
          <RouterLink class="btn primary" to="/courses"><ArrowLeft />返回我的课程</RouterLink>
        </div>
        <p class="state-note">为保护课程内容，不区分“不存在”与“无权限”。</p>
      </div>
    </div>

    <!-- Forbidden -->
    <div v-else-if="pageState === 'forbidden'" class="page-shell narrow">
      <div class="card qa-state-card">
        <div class="state-icon warning"><ShieldCheck /></div>
        <span class="eyebrow">FORBIDDEN</span>
        <h1>当前账号无权访问此页面</h1>
        <p>问答空间仅面向课程成员开放。管理员不能在管理端之外查看课程问答或会话内容。</p>
        <div class="state-actions">
          <RouterLink class="btn primary" to="/courses"><ArrowLeft />返回我的课程</RouterLink>
        </div>
      </div>
    </div>

    <!-- Load failure -->
    <div v-else-if="pageState === 'error'" class="page-shell narrow">
      <div class="card qa-state-card">
        <div class="state-icon danger"><TriangleAlert /></div>
        <span class="eyebrow">LOAD FAILED</span>
        <h1>问答页面加载失败</h1>
        <p>{{ loadError || '暂时无法加载页面，请稍后重试。' }}</p>
        <p v-if="loadErrorRequestId" class="state-request">
          <span>请求号</span>
          <code class="request-id">{{ loadErrorRequestId }}</code>
          <button class="copy-btn" type="button" aria-label="复制请求号" @click="copyReq(loadErrorRequestId)"><Copy />复制</button>
        </p>
        <div class="state-actions">
          <button class="btn primary" type="button" @click="loadPage"><RefreshCw />重新加载</button>
          <RouterLink class="btn outline" to="/courses"><ArrowLeft />返回我的课程</RouterLink>
        </div>
      </div>
    </div>

    <!-- Ready -->
    <div v-else-if="pageState === 'ready' && course" class="page-shell qa-home">
      <section class="qa-hero" aria-labelledby="qa-hero-title">
        <div class="hero-orbit" aria-hidden="true"></div>
        <div class="hero-main">
          <span class="eyebrow"><Sparkles />AI 学习助手 · 基于课程已发布资料</span>
          <h1 id="qa-hero-title">今天想学点什么？</h1>
          <p class="hero-sub">每轮都基于当前生效版本重新检索，重要结论请点开引用核对原文。</p>
          <div class="hero-meta">
            <span class="hero-course">
              <CourseIcon :name="course.name" size="sm" />
              <span class="hero-course-copy">
                <small>当前课程</small>
                <b>{{ course.name }}</b>
              </span>
            </span>
            <span v-if="!kbLoading && !kbError" class="hero-fact"><BookOpen />{{ publishedTotal }} 份已发布资料</span>
            <span v-if="!kbLoading && !kbError" class="hero-fact"><Layers />{{ availableKbs.length }} 个可选知识库</span>
          </div>
        </div>
        <div class="hero-art" aria-hidden="true">
          <span class="hero-art-glow"></span>
          <img src="/assistant.svg" alt="" width="240" height="134" />
        </div>
      </section>

      <div class="qa-home-grid">
        <div class="qa-home-main">
          <!-- New session -->
          <section ref="newCardEl" class="card new-card" aria-labelledby="new-session-title">
            <header class="new-head">
              <div class="new-head-main">
                <span class="eyebrow"><MessageSquarePlus />NEW CONVERSATION</span>
                <h2 id="new-session-title">开始一次新的问答</h2>
                <p>先选择这次会话要使用的知识库范围；每个问题都会在该范围内按当前生效版本重新检索。</p>
              </div>
              <span class="scope-locked"><LockKeyhole />范围创建后固定，更改需新建会话</span>
            </header>

            <!-- KB loading -->
            <div v-if="kbLoading" class="kb-loading" aria-busy="true">
              <div class="kb-loading-head"><div class="skeleton sk-line w30"></div><div class="skeleton sk-line w18 small"></div></div>
              <div class="kb-skeleton-grid">
                <div v-for="i in 3" :key="i" class="skeleton kb-skeleton-item"></div>
              </div>
              <span class="sr-only">正在加载知识库…</span>
            </div>

            <!-- KB load error -->
            <div v-else-if="kbError" class="inline-state" role="alert">
              <div class="state-icon danger"><TriangleAlert /></div>
              <h3>知识库加载失败</h3>
              <p>{{ kbError }}</p>
              <p v-if="kbErrorRequestId" class="state-request">
                <span>请求号</span>
                <code class="request-id">{{ kbErrorRequestId }}</code>
                <button class="copy-btn" type="button" aria-label="复制请求号" @click="copyReq(kbErrorRequestId)"><Copy />复制</button>
              </p>
              <button class="btn primary sm" type="button" @click="reloadKbs(false)"><RefreshCw />重新加载知识库</button>
            </div>

            <!-- No knowledge bases at all -->
            <div v-else-if="kbs.length === 0" class="guide-block">
              <div class="guide-icon"><LibraryBig /></div>
              <div class="guide-copy">
                <h3>当前课程还没有知识库</h3>
                <template v-if="auth.isTeacher">
                  <p>先到教学管理创建知识库，上传学习资料并完成发布，再回来开始问答。</p>
                  <div class="guide-actions">
                    <RouterLink class="btn primary sm" :to="`/teacher/courses/${courseId}/materials`"><LayoutDashboard />前往教学管理</RouterLink>
                    <RouterLink class="btn outline sm" :to="`/courses/${courseId}`"><BookOpen />查看课程资料</RouterLink>
                  </div>
                </template>
                <template v-else>
                  <p>教师尚未创建知识库与学习资料。请等待教师发布后再来提问，或先浏览课程资料。</p>
                  <div class="guide-actions">
                    <RouterLink class="btn outline sm" :to="`/courses/${courseId}`"><BookOpen />查看课程资料</RouterLink>
                  </div>
                </template>
              </div>
            </div>

            <!-- KBs exist but no published materials -->
            <div v-else-if="!hasUsableKb" class="guide-block">
              <div class="guide-icon warning"><BookOpenCheck /></div>
              <div class="guide-copy">
                <h3>还没有已发布资料，暂时无法提问</h3>
                <template v-if="auth.isTeacher">
                  <p>本课程的知识库中暂无已发布生效的资料。请上传资料并完成发布；问答只会依据已发布内容作答。</p>
                  <div class="guide-actions">
                    <RouterLink class="btn primary sm" :to="`/teacher/courses/${courseId}/materials`"><LayoutDashboard />前往上传与发布</RouterLink>
                    <RouterLink class="btn outline sm" :to="`/courses/${courseId}`"><BookOpen />查看课程资料</RouterLink>
                  </div>
                </template>
                <template v-else>
                  <p>教师尚未发布可用的课程资料，请稍后再来；发布后即可基于当前生效版本提问。</p>
                  <div class="guide-actions">
                    <RouterLink class="btn outline sm" :to="`/courses/${courseId}`"><BookOpen />查看课程资料</RouterLink>
                  </div>
                </template>
              </div>
            </div>

            <!-- Scope picker -->
            <template v-else>
              <div class="kb-picker">
                <div class="kb-picker-head">
                  <div class="kb-picker-label">
                    <span>知识库范围</span>
                    <small>可多选 · 1–20 个 · 已默认选中包含已发布资料的知识库</small>
                  </div>
                  <div class="kb-picker-tools">
                    <button class="link-btn sm-link" type="button" :disabled="creating || allPublishedSelected()" @click="selectAllPublished">
                      <Check />全选有资料
                    </button>
                    <span class="tool-sep"></span>
                    <button class="link-btn sm-link" type="button" :disabled="creating || selectedIds.length === 0" @click="clearSelected">清空</button>
                  </div>
                </div>

                <ul class="kb-list" role="group" aria-label="选择新会话的知识库范围">
                  <li v-for="kb in kbs" :key="kb.id">
                    <button
                      class="kb-option"
                      type="button"
                      role="checkbox"
                      :aria-checked="selectedIds.includes(kb.id)"
                      :class="{ selected: selectedIds.includes(kb.id), 'is-empty': !isPublishedKb(kb) }"
                      :disabled="creating"
                      :aria-label="`${kb.name}，已发布 ${kb.publishedMaterialCount} 份资料，共 ${kb.materialCount} 份`"
                      @click="toggleKb(kb)"
                    >
                      <span class="kb-check" aria-hidden="true"><Check v-if="selectedIds.includes(kb.id)" /></span>
                      <span class="kb-main">
                        <span class="kb-name-row">
                          <span class="kb-name">{{ kb.name }}</span>
                          <span v-if="!isPublishedKb(kb)" class="badge tone-neutral kb-empty-badge">暂无已发布资料</span>
                        </span>
                        <span v-if="kb.description" class="kb-desc">{{ kb.description }}</span>
                        <span class="kb-count">
                          <FileCheck2 />已发布 {{ kb.publishedMaterialCount }} 份
                          <span class="count-dot">·</span>
                          共 {{ kb.materialCount }} 份
                        </span>
                      </span>
                    </button>
                  </li>
                </ul>

                <p v-if="selectedIds.length === 0" class="selection-hint warning" role="status">
                  <TriangleAlert />请至少选择一个知识库；只有包含已发布资料的知识库才能提问。
                </p>
                <p v-else-if="selectedPublishedCount === 0" class="selection-hint warning" role="status">
                  <TriangleAlert />所选知识库暂无已发布资料，请调整范围，或等待教师发布后再试。
                </p>
                <p v-else-if="selectedEmptyCount > 0" class="selection-hint" role="status">
                  <Info />其中 {{ selectedEmptyCount }} 个知识库暂无已发布资料；它们不会命中未发布内容，你可以保留或取消选择。
                </p>
              </div>

              <div v-if="createError" class="form-error create-error" role="alert">
                <TriangleAlert />
                <div class="create-error-body">
                  <span>{{ createError.message }}</span>
                  <div class="create-error-meta">
                    <template v-if="createError.requestId">
                      <span>请求号</span>
                      <code class="request-id">{{ createError.requestId }}</code>
                      <button class="copy-btn" type="button" aria-label="复制请求号" @click="copyReq(createError.requestId)"><Copy />复制</button>
                    </template>
                    <button
                      v-if="createError.code === 'QA_SCOPE_INVALID' || createError.code === 'QA_SCOPE_EMPTY'"
                      class="link-btn"
                      type="button"
                      :disabled="creating"
                      @click="reloadKbs(true)"
                    >
                      <RefreshCw />刷新知识库列表
                    </button>
                  </div>
                </div>
              </div>

              <div class="new-foot">
                <div class="new-summary" aria-live="polite">
                  <span class="summary-pill" :class="{ warning: selectedPublishedCount === 0 }">{{ selectedIds.length }} 个知识库</span>
                  <span class="summary-text">
                    已发布资料 <b>{{ selectedPublishedCount }}</b> 份
                    <span v-if="selectedEmptyCount > 0" class="summary-sub">· 其中 {{ selectedEmptyCount }} 个知识库暂无已发布资料</span>
                  </span>
                </div>
                <button class="btn primary lg create-btn" type="button" :disabled="!canCreate" @click="createAndGo()">
                  <LoaderCircle v-if="creating && !creatingQuestion" class="spin" />
                  <MessageSquarePlus v-else />
                  {{ creating && !creatingQuestion ? '正在创建会话…' : '开始新会话' }}
                  <ArrowUpRight v-if="!(creating && !creatingQuestion)" />
                </button>
              </div>
              <p class="new-note"><Info />创建后知识库范围不可更改；新问题将基于当时生效版本重新检索，不会自动沿用旧版或扩大范围。</p>
            </template>
          </section>

          <!-- Suggestions -->
          <section v-if="hasUsableKb && !kbError" class="card suggest-card" aria-labelledby="suggest-title">
            <header class="suggest-head">
              <div>
                <h2 id="suggest-title" class="suggest-title"><Lightbulb />试试这样问</h2>
                <p class="section-sub">点击示例问题，将按当前选择的范围新建会话并直接发出第一个问题。</p>
              </div>
              <span v-if="!scopeReady" class="suggest-scope-hint"><Info />请先选择有效范围</span>
            </header>
            <div class="suggest-grid">
              <button
                v-for="(item, idx) in suggestions"
                :key="item.question"
                class="suggest-item"
                type="button"
                :disabled="creating || !scopeReady"
                :aria-label="`以示例问题开始新会话：${item.question}`"
                @click="startWithSuggestion(item.question)"
              >
                <span class="suggest-no" aria-hidden="true">{{ String(idx + 1).padStart(2, '0') }}</span>
                <span class="suggest-main">
                  <small>{{ item.label }}</small>
                  <span>{{ item.question }}</span>
                </span>
                <LoaderCircle v-if="creating && creatingQuestion === item.question" class="spin suggest-arrow" />
                <ArrowUpRight v-else class="suggest-arrow" aria-hidden="true" />
              </button>
            </div>
            <p class="suggest-foot"><Sparkles />示例问题仅用于起步；进入会话后可以继续追问，或换个角度重新提问。</p>
          </section>
        </div>

        <!-- History -->
        <aside class="qa-home-side">
          <section class="card history-card" aria-labelledby="history-title">
            <header class="history-head">
              <div class="history-head-main">
                <span class="eyebrow"><History />HISTORY</span>
                <h2 id="history-title">历史会话</h2>
                <p>按最近更新时间排序，仅显示你本人创建的会话。</p>
              </div>
              <button
                class="icon-btn history-refresh"
                type="button"
                aria-label="刷新历史会话"
                title="刷新历史会话"
                :disabled="sessionsLoading || loadingMore"
                @click="loadSessions(true)"
              >
                <RefreshCw :class="{ spin: sessionsLoading }" />
              </button>
            </header>

            <!-- History loading -->
            <div v-if="sessionsLoading && !sessions.length" class="history-loading" aria-busy="true">
              <div v-for="i in 4" :key="i" class="history-skeleton-row">
                <div class="skeleton sk-line w68"></div>
                <div class="skeleton sk-line w38 small"></div>
                <div class="skeleton sk-line w82 small"></div>
              </div>
              <span class="sr-only">正在加载历史会话…</span>
            </div>

            <!-- History error -->
            <div v-else-if="sessionsError" class="history-error" role="alert">
              <div class="state-icon danger"><TriangleAlert /></div>
              <h3>历史会话加载失败</h3>
              <p>{{ sessionsError }}</p>
              <p v-if="sessionsErrorRequestId" class="state-request">
                <span>请求号</span>
                <code class="request-id">{{ sessionsErrorRequestId }}</code>
                <button class="copy-btn" type="button" aria-label="复制请求号" @click="copyReq(sessionsErrorRequestId)"><Copy />复制</button>
              </p>
              <button class="btn primary sm" type="button" @click="loadSessions(true)"><RefreshCw />重试</button>
            </div>

            <!-- Empty history -->
            <div v-else-if="sessions.length === 0" class="history-empty">
              <div class="empty-icon"><MessageSquarePlus /></div>
              <h3>开始你的第一次问答</h3>
              <p>选择一个知识库范围，向 AI 提问课程内容。每次追问都会基于当前生效版本重新检索，并可点开引用核对原文。</p>
              <button v-if="hasUsableKb" class="btn soft sm" type="button" @click="scrollToNew"><ArrowUpRight />去选择范围</button>
              <p class="empty-note">历史会话只保存在你的账号下，教师与其他同学无法查看。</p>
            </div>

            <template v-else>
              <ul class="session-list">
                <li v-for="item in sessions" :key="item.id" class="session-row" :class="{ 'is-deleting': deletingId === item.id }">
                  <RouterLink class="session-main" :to="sessionLink(item)" :aria-label="`打开会话：${item.title}`">
                    <span class="session-top">
                      <span class="session-name">{{ item.title }}</span>
                      <ChevronRight class="row-arrow" aria-hidden="true" />
                    </span>
                    <span class="session-meta">
                      <span class="session-status" :class="sessionListStatus(item).tone">
                        <i class="status-dot" :class="{ pulsing: sessionListStatus(item).pulsing }"></i>{{ sessionListStatus(item).label }}
                      </span>
                      <span class="meta-sep">·</span>
                      <span>{{ item.turnCount }} 轮</span>
                      <span class="meta-sep">·</span>
                      <time :datetime="item.updatedAt" :title="`最近更新：${formatFullDateTime(item.updatedAt)}`">
                        更新于 {{ timeAgo(item.updatedAt) }}
                      </time>
                    </span>
                    <span v-if="item.lastTurn" class="session-question">
                      <span class="q-mark" aria-hidden="true">问</span>
                      <span class="q-text">{{ item.lastTurn.question }}</span>
                    </span>
                    <span v-else class="session-question empty-q">
                      <span class="q-mark" aria-hidden="true">新</span>
                      <span class="q-text">还没有提问，进入会话开始第一次问答。</span>
                    </span>
                  </RouterLink>
                  <span class="session-actions">
                    <button
                      class="row-btn"
                      type="button"
                      :aria-label="`重命名会话：${item.title}`"
                      :title="`重命名会话：${item.title}`"
                      :disabled="deletingId !== null || renaming"
                      @click="openRenameFor(item)"
                    >
                      <Pencil />
                    </button>
                    <button
                      class="row-btn danger"
                      type="button"
                      :aria-label="`删除会话：${item.title}`"
                      :title="`删除会话：${item.title}`"
                      :disabled="deletingId !== null"
                      @click="handleDelete(item)"
                    >
                      <LoaderCircle v-if="deletingId === item.id" class="spin" />
                      <Trash2 v-else />
                    </button>
                  </span>
                </li>
              </ul>

              <div v-if="nextCursor" class="history-more">
                <button class="btn outline block sm" type="button" :disabled="loadingMore || sessionsLoading" @click="loadMoreSessions">
                  <LoaderCircle v-if="loadingMore" class="spin" />
                  <ChevronDown v-else />
                  {{ loadingMore ? '正在加载更多…' : '加载更多' }}
                </button>
                <p v-if="moreError" class="error-text more-error" role="alert">{{ moreError }}</p>
              </div>
              <p v-else class="history-all"><Check />已显示全部会话</p>
              <p class="history-privacy"><ShieldCheck />仅你本人可见 · 教师与其他同学无法查看你的会话</p>
            </template>
          </section>
        </aside>
      </div>
    </div>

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
        <label for="qa-home-rename-input">会话标题</label>
        <input
          id="qa-home-rename-input"
          ref="renameInputEl"
          v-model="renameTitle"
          class="input"
          type="text"
          autocomplete="off"
          placeholder="输入 1–60 个字符的会话标题"
          :disabled="renaming"
          :aria-invalid="!!renameInvalidReason"
          aria-describedby="qa-home-rename-help"
          @keydown.enter="onRenameEnter"
        />
        <div id="qa-home-rename-help" class="rename-help">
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
  </div>
</template>

<style scoped lang="scss">
.qa-home-root {
  min-height: 100%;
}

.qa-home {
  padding-top: 28px;
}

/* ------------------------------------ Hero ---------------------------------- */
.hero-skeleton {
  min-height: 176px;
  align-items: center;
}

.hero-skeleton-text {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;

  .sk-line {
    height: 11px;
    &.big {
      height: 32px;
    }
  }
}

.hero-skeleton-art {
  width: 200px;
  height: 124px;
  border-radius: 18px;
  flex-shrink: 0;
}

.skeleton-row {
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 13px 0;
  border-bottom: 1px solid var(--line-soft);

  &:last-child {
    border-bottom: 0;
  }
}

.qa-hero {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
  padding: 30px 34px;
  margin-bottom: 22px;
  border-radius: 26px;
  border: 1px solid #e9e5fb;
  background:
    radial-gradient(ellipse 46% 120% at 92% 12%, rgba(225, 218, 255, 0.78) 0%, rgba(246, 243, 255, 0) 72%),
    linear-gradient(135deg, #f5f2ff 0%, #fbfaff 52%, #ffffff 100%);
  box-shadow: 0 10px 34px rgba(48, 40, 110, 0.055);
  overflow: hidden;
}

.hero-orbit {
  position: absolute;
  right: 210px;
  top: -122px;
  width: 300px;
  height: 300px;
  border-radius: 50%;
  border: 1px dashed rgba(148, 137, 236, 0.28);
  pointer-events: none;
}

.hero-main {
  position: relative;
  z-index: 1;
  min-width: 0;
}

.qa-hero .eyebrow {
  margin-bottom: 9px;
  letter-spacing: 0.055em;
  text-transform: none;
  font-size: 12px;
  font-weight: 640;
  color: #5a50bf;
}

.qa-hero h1 {
  font-size: 34px;
  line-height: 1.25;
  font-weight: 730;
  letter-spacing: -0.03em;
  color: var(--ink-strong);
}

.hero-sub {
  margin-top: 9px;
  color: var(--muted);
  font-size: 13.5px;
  line-height: 1.75;
  max-width: 540px;
}

.hero-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 9px;
  margin-top: 18px;
}

.hero-course {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 6px 11px 6px 7px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.82);
  border: 1px solid #e7e3f9;
  box-shadow: var(--shadow-xs);
  min-width: 0;
  max-width: 300px;

  .hero-course-copy {
    min-width: 0;
    display: flex;
    flex-direction: column;
    line-height: 1.35;
  }
  small {
    font-size: 9.5px;
    color: var(--faint);
    letter-spacing: 0.04em;
  }
  b {
    font-size: 12.5px;
    color: var(--ink-strong);
    font-weight: 640;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}

.hero-fact {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 10px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.66);
  border: 1px solid #ece9fb;
  color: #666a86;
  font-size: 11.5px;
  font-weight: 550;

  svg {
    width: 13px;
    height: 13px;
    color: #8b82e8;
  }
}

.hero-art {
  position: relative;
  flex: 0 0 230px;
  display: flex;
  align-items: center;
  justify-content: center;
  align-self: stretch;
  min-height: 150px;

  img {
    position: relative;
    z-index: 1;
    width: 228px;
    height: auto;
    filter: drop-shadow(0 16px 22px rgba(79, 63, 196, 0.14));
  }
}

.hero-art-glow {
  position: absolute;
  width: 190px;
  height: 190px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(196, 186, 255, 0.55) 0%, rgba(236, 232, 255, 0.25) 55%, rgba(255, 255, 255, 0) 74%);
  filter: blur(2px);
}

/* ----------------------------------- Grid ----------------------------------- */
.qa-home-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.1fr) minmax(330px, 0.9fr);
  gap: 22px;
  align-items: start;
}

.qa-home-main {
  display: flex;
  flex-direction: column;
  gap: 20px;
  min-width: 0;
}

.qa-home-side {
  min-width: 0;
}

.card.new-card {
  padding: 24px 24px 20px;
  border-radius: 22px;
  box-shadow: var(--shadow-sm);
}

.new-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
  margin-bottom: 17px;
}

.new-head-main {
  min-width: 0;

  .eyebrow {
    margin-bottom: 5px;
    font-size: 10px;
    letter-spacing: 0.1em;
  }
  h2 {
    font-size: 19px;
    font-weight: 700;
    letter-spacing: -0.018em;
    color: var(--ink-strong);
  }
  p {
    margin-top: 5px;
    color: var(--muted);
    font-size: 12.5px;
    line-height: 1.72;
    max-width: 420px;
  }
}

.scope-locked {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  flex-shrink: 0;
  margin-top: 2px;
  padding: 5px 9px;
  border-radius: 8px;
  background: var(--accent-soft);
  border: 1px solid #e4e0ff;
  color: #5a50be;
  font-size: 10.5px;
  font-weight: 580;
  line-height: 1.45;

  svg {
    width: 12px;
    height: 12px;
    flex-shrink: 0;
  }
}

/* KB skeleton / error / guidance */
.kb-loading-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}
.kb-skeleton-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 9px;
}
.kb-skeleton-item {
  height: 78px;
  border-radius: 14px;
}
.sk-line {
  height: 10px;
  &.big {
    height: 20px;
  }
  &.small {
    height: 8px;
  }
}
.w18 { width: 18%; }
.w25 { width: 25%; }
.w30 { width: 30%; }
.w35 { width: 35%; }
.w38 { width: 38%; }
.w40 { width: 40%; }
.w48 { width: 48%; }
.w55 { width: 55%; }
.w68 { width: 68%; }
.w70 { width: 70%; }
.w82 { width: 82%; }
.sk-block {
  height: 110px;
  border-radius: 14px;
  margin-top: 12px;
  &.short {
    height: 64px;
  }
}

.inline-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 7px;
  padding: 26px 16px 18px;

  .state-icon {
    width: 46px;
    height: 46px;
    border-radius: 14px;
    display: grid;
    place-items: center;
    svg {
      width: 21px;
      height: 21px;
    }
    &.danger {
      background: var(--danger-soft);
      color: var(--danger);
    }
    &.warning {
      background: var(--warning-soft);
      color: var(--warning);
    }
  }
  h3 {
    font-size: 14.5px;
    font-weight: 670;
    color: var(--ink-strong);
  }
  p {
    font-size: 12.5px;
    line-height: 1.7;
    color: var(--muted);
    max-width: 380px;
  }
  .btn {
    margin-top: 4px;
  }
}

.state-request {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  justify-content: center;
  gap: 5px;
  font-size: 10.5px;
  color: var(--faint);
}

.guide-block {
  display: flex;
  align-items: flex-start;
  gap: 13px;
  padding: 16px;
  border-radius: 16px;
  background: var(--gradient-soft);
  border: 1px solid #ebe7fb;
}

.guide-icon {
  width: 42px;
  height: 42px;
  border-radius: 13px;
  background: #fff;
  border: 1px solid #e8e3fb;
  color: var(--accent);
  display: grid;
  place-items: center;
  flex-shrink: 0;

  svg {
    width: 20px;
    height: 20px;
  }
  &.warning {
    color: var(--warning);
    background: var(--warning-soft);
    border-color: var(--warning-line);
  }
}

.guide-copy {
  min-width: 0;

  h3 {
    font-size: 14.5px;
    font-weight: 670;
    color: var(--ink-strong);
  }
  p {
    margin-top: 4px;
    color: var(--muted);
    font-size: 12.5px;
    line-height: 1.75;
    max-width: 470px;
  }
}

.guide-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 11px;
}

/* KB picker */
.kb-picker-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 9px;
}

.kb-picker-label {
  display: flex;
  flex-direction: column;
  gap: 2px;

  > span {
    font-size: 12.5px;
    font-weight: 660;
    color: var(--ink-strong);
  }
  small {
    font-size: 10.5px;
    color: var(--faint);
    line-height: 1.5;
  }
}

.kb-picker-tools {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  flex-shrink: 0;
}

.sm-link {
  font-size: 11.5px;
  min-height: 26px;
  padding: 3px 6px;
  border-radius: 7px;
  gap: 3px;

  svg {
    width: 12px;
    height: 12px;
  }
  &:disabled {
    opacity: 0.42;
    text-decoration: none;
  }
}

.tool-sep {
  width: 1px;
  height: 11px;
  background: var(--line-strong);
  margin: 0 2px;
}

.kb-list {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  max-height: 288px;
  overflow-y: auto;
  padding: 2px;
  margin: -2px;
}

.kb-option {
  display: flex;
  align-items: flex-start;
  gap: 9px;
  width: 100%;
  height: 100%;
  text-align: left;
  padding: 10px 11px;
  border-radius: 13px;
  border: 1px solid var(--line);
  background: #fdfdff;
  transition: border-color 0.16s var(--ease), background 0.16s var(--ease), box-shadow 0.16s var(--ease);

  &:hover:not(:disabled) {
    border-color: var(--accent-line);
    background: #fbfaff;
  }
  &:disabled {
    cursor: not-allowed;
    opacity: 0.72;
  }
  &.selected {
    border-color: #bdb4f8;
    background: linear-gradient(140deg, #f4f1ff, #fbfaff);
    box-shadow: 0 3px 10px rgba(101, 86, 234, 0.08);
  }
  &.is-empty {
    background: #fbfbfd;
    .kb-name {
      color: #565c74;
    }
  }
}

.kb-check {
  flex-shrink: 0;
  width: 17px;
  height: 17px;
  margin-top: 1px;
  border-radius: 5px;
  border: 1.5px solid #cdd0de;
  background: #fff;
  display: grid;
  place-items: center;
  color: #fff;
  transition: all 0.16s var(--ease);

  svg {
    width: 11px;
    height: 11px;
    stroke-width: 2.6;
  }
}

.kb-option.selected .kb-check {
  background: var(--accent);
  border-color: var(--accent);
  box-shadow: 0 2px 6px rgba(101, 86, 234, 0.26);
}

.kb-main {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  flex: 1;
}

.kb-name-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  min-width: 0;
}

.kb-name {
  font-size: 12.5px;
  font-weight: 620;
  color: var(--ink-strong);
  line-height: 1.45;
  overflow-wrap: anywhere;
}

.kb-empty-badge {
  font-size: 9px;
  min-height: 18px;
  padding: 1px 6px;
  font-weight: 560;
}

.kb-desc {
  font-size: 10.5px;
  color: var(--muted);
  line-height: 1.55;
  display: -webkit-box;
  -webkit-line-clamp: 1;
  -webkit-box-orient: vertical;
  overflow: hidden;
  overflow-wrap: anywhere;
}

.kb-count {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 3px;
  margin-top: 2px;
  font-size: 10px;
  color: var(--faint);
  line-height: 1.5;

  svg {
    width: 11px;
    height: 11px;
    color: #8b82e8;
    flex-shrink: 0;
  }
}

.count-dot {
  margin: 0 1px;
  color: #c4c7d5;
}

.selection-hint {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin-top: 9px;
  padding: 8px 10px;
  border-radius: 9px;
  background: var(--surface-2);
  border: 1px solid var(--line-soft);
  color: var(--muted);
  font-size: 11px;
  line-height: 1.6;

  svg {
    width: 13px;
    height: 13px;
    flex-shrink: 0;
    margin-top: 2px;
  }
  &.warning {
    background: var(--warning-soft);
    border-color: var(--warning-line);
    color: #8f5c0d;
  }
}

.create-error {
  margin-top: 11px;
  align-items: flex-start;

  > svg {
    width: 15px;
    height: 15px;
    flex-shrink: 0;
    margin-top: 2px;
  }
}

.create-error-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.create-error-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  font-size: 10.5px;
  color: #b26060;

  .link-btn {
    font-size: 11px;
    color: #b73e51;
    gap: 3px;
    svg {
      width: 11px;
      height: 11px;
    }
    &:hover {
      background: rgba(255, 255, 255, 0.6);
    }
  }
}

.new-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 11px;
  margin-top: 15px;
  padding-top: 14px;
  border-top: 1px solid var(--line-soft);
}

.new-summary {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  min-width: 0;
  font-size: 11.5px;
  color: var(--muted);
  line-height: 1.5;
}

.summary-pill {
  display: inline-flex;
  align-items: center;
  padding: 3px 8px;
  border-radius: 7px;
  background: var(--accent-soft);
  color: var(--accent-strong);
  font-weight: 650;
  font-size: 11px;

  &.warning {
    background: var(--warning-soft);
    color: #94600e;
  }
}

.summary-text {
  b {
    color: var(--ink-strong);
    font-weight: 660;
  }
}

.summary-sub {
  color: var(--faint);
}

.create-btn {
  padding-left: 18px;
  padding-right: 16px;
  min-height: 43px;
  font-size: 14px;
  border-radius: 12px;
}

.new-note {
  display: flex;
  align-items: flex-start;
  gap: 5px;
  margin-top: 11px;
  color: var(--faint);
  font-size: 10.5px;
  line-height: 1.65;

  svg {
    width: 12px;
    height: 12px;
    flex-shrink: 0;
    margin-top: 2px;
  }
}

/* -------------------------------- Suggestions ------------------------------- */
.suggest-card {
  padding: 20px 24px 16px;
  border-radius: 22px;
  box-shadow: var(--shadow-xs);
}

.suggest-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 11px;
}

.suggest-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 15px;
  font-weight: 680;
  color: var(--ink-strong);

  svg {
    width: 16px;
    height: 16px;
    color: #d99a2b;
  }
}

.section-sub {
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.65;
  margin-top: 3px;
}

.suggest-scope-hint {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
  margin-top: 1px;
  font-size: 10.5px;
  color: var(--warning);
  background: var(--warning-soft);
  border: 1px solid var(--warning-line);
  border-radius: 7px;
  padding: 3px 7px;

  svg {
    width: 11px;
    height: 11px;
  }
}

.suggest-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.suggest-item {
  display: flex;
  align-items: center;
  gap: 9px;
  min-height: 62px;
  padding: 9px 10px;
  text-align: left;
  border-radius: 13px;
  border: 1px solid var(--line);
  background: #fdfdff;
  transition: border-color 0.16s var(--ease), background 0.16s var(--ease), transform 0.16s var(--ease), box-shadow 0.16s var(--ease);

  &:hover:not(:disabled) {
    border-color: var(--accent-line);
    background: linear-gradient(140deg, #f7f5ff, #ffffff);
    box-shadow: var(--shadow-sm);
    transform: translateY(-1px);
  }
  &:disabled {
    cursor: not-allowed;
    opacity: 0.58;
  }
}

.suggest-no {
  flex-shrink: 0;
  width: 28px;
  height: 28px;
  border-radius: 9px;
  background: var(--accent-soft);
  color: var(--accent-strong);
  display: grid;
  place-items: center;
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.02em;
}

.suggest-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 1px;

  small {
    font-size: 9.5px;
    font-weight: 600;
    color: #8a84c9;
    letter-spacing: 0.02em;
  }
  > span {
    font-size: 12px;
    line-height: 1.55;
    color: var(--ink);
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
    overflow-wrap: anywhere;
  }
}

.suggest-arrow {
  flex-shrink: 0;
  width: 14px;
  height: 14px;
  color: #b6b3d6;
  transition: color 0.16s var(--ease), transform 0.16s var(--ease);

  .suggest-item:hover:not(:disabled) & {
    color: var(--accent);
    transform: translate(1px, -1px);
  }
}

.suggest-foot {
  display: flex;
  align-items: center;
  gap: 5px;
  margin-top: 11px;
  font-size: 10.5px;
  color: var(--faint);
  line-height: 1.6;

  svg {
    width: 12px;
    height: 12px;
    flex-shrink: 0;
  }
}

/* ---------------------------------- History --------------------------------- */
.history-card {
  padding: 21px 14px 14px;
  border-radius: 22px;
  box-shadow: var(--shadow-sm);
}

.history-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  padding: 0 8px 13px;

  .eyebrow {
    font-size: 10px;
    letter-spacing: 0.1em;
    margin-bottom: 4px;
  }
  h2 {
    font-size: 18px;
    font-weight: 700;
    letter-spacing: -0.015em;
    color: var(--ink-strong);
  }
  p {
    margin-top: 3px;
    font-size: 11px;
    color: var(--faint);
    line-height: 1.6;
  }
}

.history-refresh {
  margin-top: -3px;
  flex-shrink: 0;
}

.history-loading {
  padding: 4px 9px 8px;
}

.history-skeleton-row {
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 12px 0;
  border-bottom: 1px solid var(--line-soft);

  &:last-child {
    border-bottom: 0;
  }
}

.history-error {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 7px;
  padding: 24px 14px 18px;

  .state-icon {
    width: 46px;
    height: 46px;
    border-radius: 14px;
    display: grid;
    place-items: center;
    background: var(--danger-soft);
    color: var(--danger);
    svg {
      width: 21px;
      height: 21px;
    }
  }
  h3 {
    font-size: 14.5px;
    font-weight: 670;
    color: var(--ink-strong);
  }
  p {
    font-size: 12px;
    line-height: 1.7;
    color: var(--muted);
    max-width: 300px;
  }
  .btn {
    margin-top: 4px;
  }
}

.history-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 6px;
  padding: 34px 16px 28px;

  .empty-icon {
    width: 52px;
    height: 52px;
    border-radius: 16px;
    background: var(--gradient-soft);
    border: 1px solid #ebe8fb;
    color: var(--accent);
    display: grid;
    place-items: center;
    margin-bottom: 4px;

    svg {
      width: 23px;
      height: 23px;
    }
  }
  h3 {
    font-size: 15px;
    font-weight: 670;
    color: var(--ink-strong);
  }
  p {
    font-size: 12px;
    line-height: 1.75;
    color: var(--muted);
    max-width: 310px;
  }
  .btn {
    margin-top: 7px;
  }
  .empty-note {
    margin-top: 7px;
    font-size: 10px;
    color: var(--faint);
  }
}

.session-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
  margin: 0 -2px;
}

.session-row {
  display: flex;
  align-items: flex-start;
  gap: 2px;
  padding: 11px 5px 11px 11px;
  border-radius: 14px;
  border: 1px solid transparent;
  transition: background 0.16s var(--ease), border-color 0.16s var(--ease);

  &:hover,
  &:focus-within {
    background: #fbfaff;
    border-color: #eeebfb;
  }
  &.is-deleting {
    opacity: 0.65;
  }
}

.session-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
  color: inherit;
  border-radius: 9px;

  &:hover {
    color: inherit;
  }
  &:focus-visible {
    outline: 2px solid rgba(101, 86, 234, 0.4);
    outline-offset: 4px;
  }
}

.session-top {
  display: flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
}

.session-name {
  font-size: 13.5px;
  font-weight: 660;
  color: var(--ink-strong);
  line-height: 1.5;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  min-width: 0;
}

.row-arrow {
  width: 14px;
  height: 14px;
  flex-shrink: 0;
  color: #c5c2db;
  transition: transform 0.16s var(--ease), color 0.16s var(--ease);

  .session-row:hover & {
    color: var(--accent);
    transform: translateX(2px);
  }
}

.session-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  font-size: 10.5px;
  color: var(--faint);
  line-height: 1.6;

  time {
    white-space: nowrap;
  }
}

.meta-sep {
  color: #d0d2de;
}

.session-status {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 10px;
  font-weight: 600;
  line-height: 1.6;
  background: var(--neutral-soft);
  color: var(--neutral);

  .status-dot {
    width: 5px;
    height: 5px;
    border-radius: 50%;
    background: currentColor;
    flex-shrink: 0;

    &.pulsing {
      animation: status-pulse 1.5s ease-in-out infinite;
    }
  }
  &.success {
    background: var(--success-soft);
    color: #0c8b6d;
  }
  &.warning {
    background: var(--warning-soft);
    color: #a56812;
  }
  &.danger {
    background: var(--danger-soft);
    color: #c13f53;
  }
  &.info {
    background: var(--info-soft);
    color: #3468cf;
  }
  &.violet {
    background: var(--accent-soft);
    color: var(--accent-strong);
  }
}

@keyframes status-pulse {
  0%,
  100% {
    box-shadow: 0 0 0 0 rgba(59, 116, 232, 0.36);
  }
  55% {
    box-shadow: 0 0 0 3px rgba(59, 116, 232, 0);
  }
}

.session-question {
  display: flex;
  align-items: flex-start;
  gap: 5px;
  margin-top: 1px;
  min-width: 0;
  font-size: 11.5px;
  line-height: 1.65;
  color: var(--muted);

  .q-mark {
    flex-shrink: 0;
    display: inline-grid;
    place-items: center;
    width: 16px;
    height: 16px;
    border-radius: 5px;
    background: var(--surface-2);
    border: 1px solid var(--line);
    color: var(--faint);
    font-size: 8.5px;
    font-weight: 650;
    margin-top: 1px;
  }
  .q-text {
    min-width: 0;
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
    overflow-wrap: anywhere;
  }
  &.empty-q {
    color: var(--faint);
    font-style: normal;
  }
}

.session-actions {
  display: flex;
  align-items: center;
  gap: 0;
  flex-shrink: 0;
  margin-top: -3px;
}

.row-btn {
  width: 28px;
  height: 28px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 8px;
  color: #a2a6ba;
  transition: background 0.15s var(--ease), color 0.15s var(--ease);

  svg {
    width: 14px;
    height: 14px;
  }
  &:hover:not(:disabled) {
    background: var(--accent-soft);
    color: var(--accent-strong);
  }
  &.danger:hover:not(:disabled) {
    background: var(--danger-soft);
    color: var(--danger);
  }
  &:disabled {
    opacity: 0.45;
  }
}

.history-more {
  padding: 11px 7px 2px;
}

.more-error {
  margin-top: 6px;
  text-align: center;
}

.history-all {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  padding: 11px 8px 2px;
  font-size: 10.5px;
  color: var(--faint);

  svg {
    width: 12px;
    height: 12px;
    color: #9dcabf;
  }
}

.history-privacy {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  margin-top: 9px;
  padding-top: 9px;
  border-top: 1px solid var(--line-soft);
  font-size: 10px;
  color: var(--faint);
  text-align: center;

  svg {
    width: 11px;
    height: 11px;
    color: #9ccec2;
  }
}

/* ------------------------------- State cards -------------------------------- */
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

    svg {
      width: 26px;
      height: 26px;
    }
    &.warning {
      background: var(--warning-soft);
      color: var(--warning);
    }
    &.danger {
      background: var(--danger-soft);
      color: var(--danger);
    }
  }
  .eyebrow {
    margin-bottom: 0;
  }
  h1 {
    color: var(--ink-strong);
    font-size: 23px;
    font-weight: 710;
    letter-spacing: -0.02em;
    margin-top: 2px;
  }
  p {
    max-width: 490px;
    font-size: 13px;
    line-height: 1.8;
  }
  .state-actions {
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    gap: 8px;
    margin-top: 9px;
  }
  .state-note {
    margin-top: 7px;
    font-size: 10.5px;
    color: var(--faint);
  }
  .state-request {
    margin-top: 3px;
    color: var(--faint);
  }
}

/* --------------------------------- Copy button ------------------------------ */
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

  svg {
    width: 11px;
    height: 11px;
  }
  &:hover {
    background: var(--accent-soft);
  }
}

.req-copy {
  color: #b73e51;
  font-size: 10.5px;

  &:hover {
    background: rgba(255, 255, 255, 0.65);
  }
}

/* ---------------------------------- Rename ---------------------------------- */
.rename-form {
  display: flex;
  flex-direction: column;
  gap: 7px;

  > label {
    font-size: 12.5px;
    font-weight: 620;
    color: var(--ink-strong);
  }
  .input {
    min-height: 42px;
    font-size: 14px;
  }
}

.rename-help {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  min-height: 20px;
  font-size: 11px;
  line-height: 1.6;

  .hint {
    font-size: 11px;
  }
}

.rename-count {
  flex-shrink: 0;
  font-size: 10.5px;
  color: var(--faint);
  font-variant-numeric: tabular-nums;

  &.over {
    color: var(--danger);
    font-weight: 600;
  }
}

.rename-error {
  margin-top: 4px;

  .copy-btn {
    margin-top: 4px;
    padding-left: 0;
  }
}

.dialog-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

/* --------------------------------- Feedback --------------------------------- */
.spin {
  animation: qa-spin 0.8s linear infinite;
}

@keyframes qa-spin {
  to {
    transform: rotate(360deg);
  }
}

:global(.el-message-box .qa-confirm-danger) {
  --el-button-bg-color: var(--danger);
  --el-button-border-color: var(--danger);
  --el-button-hover-bg-color: #c73f54;
  --el-button-hover-border-color: #c73f54;
  --el-button-active-bg-color: #b7374b;
  --el-button-active-border-color: #b7374b;
  color: #fff;
}

/* ---------------------------------- Responsive ------------------------------- */
@media (max-width: 1120px) {
  .qa-home-grid {
    grid-template-columns: minmax(0, 1fr);
  }
  .hero-art {
    flex-basis: 200px;
    img {
      width: 196px;
    }
  }
}

@media (max-width: 900px) {
  .qa-home {
    padding-top: 20px;
  }
  .qa-hero {
    padding: 24px 22px;
    align-items: flex-start;
  }
  .qa-hero h1 {
    font-size: 29px;
  }
  .hero-art {
    flex-basis: 150px;
    min-height: 120px;
    img {
      width: 150px;
    }
  }
  .hero-orbit {
    display: none;
  }
  .new-head {
    flex-direction: column;
    gap: 8px;
  }
  .scope-locked {
    margin-top: 0;
  }
}

@media (max-width: 700px) {
  .hero-art {
    display: none;
  }
  .qa-hero {
    padding: 22px 18px;
  }
  .qa-hero h1 {
    font-size: 25px;
  }
  .kb-list,
  .kb-skeleton-grid,
  .suggest-grid {
    grid-template-columns: minmax(0, 1fr);
  }
  .kb-list {
    max-height: 260px;
  }
  .new-card,
  .suggest-card {
    padding-left: 16px;
    padding-right: 16px;
  }
  .new-foot {
    align-items: stretch;
    flex-direction: column;
  }
  .create-btn {
    width: 100%;
  }
  .kb-picker-head {
    align-items: flex-start;
    flex-direction: column;
    gap: 4px;
  }
  .history-card {
    padding-left: 8px;
    padding-right: 8px;
  }
  .history-head {
    padding-left: 8px;
    padding-right: 8px;
  }
  .session-row {
    padding-left: 8px;
  }
  .qa-state-card {
    padding: 34px 18px;
  }
  .qa-state-card h1 {
    font-size: 20px;
  }
  .hero-skeleton {
    flex-wrap: wrap;
  }
}
</style>
