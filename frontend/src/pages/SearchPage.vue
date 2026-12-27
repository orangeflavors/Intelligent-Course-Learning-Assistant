<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ArrowLeft,
  ArrowRight,
  ArrowUpRight,
  BookOpen,
  ChevronLeft,
  ChevronRight,
  Clock3,
  FileSearch,
  FileText,
  FolderOpen,
  Info,
  MessagesSquare,
  Quote,
  RefreshCw,
  RotateCcw,
  Search,
  ShieldCheck,
  SlidersHorizontal,
  Sparkles,
  TriangleAlert,
  X,
} from 'lucide-vue-next'
import { ApiError, errorMessage, kbApi, materialApi, searchApi } from '@/api'
import { useCoursesStore } from '@/stores/courses'
import type { CourseSummary, FileType, KnowledgeBase, MaterialSummary, SearchResponse, SearchResultItem, SourceView } from '@/types'
import { fileTypeLabel, formatDateTime } from '@/utils/format'
import { buildHighlightSegments, countCodePoints, type HighlightSegment } from '@/utils/highlight'
import { suggestionsForCourse } from '@/utils/suggestions'
import CourseIcon from '@/components/CourseIcon.vue'

const route = useRoute()
const router = useRouter()
const courses = useCoursesStore()

const courseId = computed(() => String(route.params.courseId || ''))
const course = ref<CourseSummary | null>(null)
const courseLoading = ref(true)
const courseError = ref('')
const disabled = ref(false)
const forbidden = ref(false)

const kbs = ref<KnowledgeBase[]>([])
const materials = ref<MaterialSummary[]>([])
const fileTypes: FileType[] = ['PDF', 'DOCX', 'PPTX', 'TXT', 'MARKDOWN']

const query = ref('')
const committedQuery = ref('')
const selectedKbIds = ref<string[]>([])
const selectedMaterialIds = ref<string[]>([])
const selectedFileTypes = ref<FileType[]>([])
const page = ref(1)
const pageSize = 10
const response = ref<SearchResponse | null>(null)
const loading = ref(false)
const revalidating = ref(false)
const searched = ref(false)
const error = ref('')
const searchErrorCode = ref('')
const validationError = ref('')
const filterError = ref('')
const cooldown = ref(0)
let searchSeq = 0
let cooldownTimer: number | undefined

const sourceOpen = ref(false)
const sourceLoading = ref(false)
const sourceError = ref('')
const sourceErrorCode = ref('')
const sourceData = ref<SourceView | null>(null)
const sourceId = ref<string | null>(null)
let sourceSeq = 0
let savedScrollTop = 0
let previousFocus: HTMLElement | null = null

const suggestions = computed(() => suggestionsForCourse(course?.value?.name))
const materialOptions = computed(() => {
  if (!selectedKbIds.value.length) return materials.value
  return materials.value.filter((m) => selectedKbIds.value.includes(m.kbId))
})
const hasActiveFilters = computed(
  () => selectedKbIds.value.length > 0 || selectedMaterialIds.value.length > 0 || selectedFileTypes.value.length > 0,
)
const queryCount = computed(() => countCodePoints(query.value))
const canSearch = computed(() => !loading.value && !revalidating.value && cooldown.value <= 0)
const items = computed(() => response.value?.items || [])
const showInitial = computed(() => !searched.value && !loading.value && !error.value && !response.value)

onMounted(async () => {
  window.addEventListener('keydown', onWindowKeydown)
  await loadPage()
})
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onWindowKeydown)
  searchSeq += 1
  sourceSeq += 1
  if (cooldownTimer) window.clearInterval(cooldownTimer)
})

function onWindowKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape' && sourceOpen.value) {
    event.preventDefault()
    closeSource()
  }
}

async function loadPage() {
  courseLoading.value = true
  courseError.value = ''
  try {
    const c = await courses.fetchCourse(courseId.value, true)
    course.value = c
    if (c.status === 'DISABLED') {
      disabled.value = true
      return
    }
    const [kbList, materialPage] = await Promise.all([
      kbApi.list(courseId.value),
      materialApi.list(courseId.value, { status: 'PUBLISHED', page: 1, pageSize: 100 }),
    ])
    kbs.value = kbList
    materials.value = materialPage.items
    const src = typeof route.query.source === 'string' ? route.query.source : null
    if (src) {
      openSourceById(src, true)
    }
  } catch (err) {
    const apiErr = err instanceof ApiError ? err : null
    if (apiErr?.code === 'COURSE_DISABLED') disabled.value = true
    else if (apiErr?.status === 404 || apiErr?.status === 403) forbidden.value = true
    else courseError.value = errorMessage(err, '检索页面加载失败，请稍后重试。')
  } finally {
    courseLoading.value = false
  }
}

function startCooldown(seconds: number) {
  cooldown.value = Math.max(1, Math.ceil(seconds))
  if (cooldownTimer) window.clearInterval(cooldownTimer)
  cooldownTimer = window.setInterval(() => {
    cooldown.value -= 1
    if (cooldown.value <= 0) {
      cooldown.value = 0
      if (cooldownTimer) window.clearInterval(cooldownTimer)
      cooldownTimer = undefined
    }
  }, 1000)
}

function scrollEl(): HTMLElement | null {
  return document.querySelector('.app-scroll') as HTMLElement | null
}

function clearSearchMessages() {
  error.value = ''
  searchErrorCode.value = ''
  validationError.value = ''
  filterError.value = ''
}

function onQueryInput() {
  validationError.value = ''
}

function clearQuery() {
  query.value = ''
  validationError.value = ''
}

function normalizeForSearch(): string {
  return query.value.trim()
}

async function submitSearch() {
  clearSearchMessages()
  const q = normalizeForSearch()
  if (!q) {
    validationError.value = '请输入要检索的关键词或问题。'
    return
  }
  if (countCodePoints(q) > 300) {
    validationError.value = '检索内容不能超过 300 个字符。'
    return
  }
  committedQuery.value = q
  query.value = q
  await runSearch(1)
}

async function runSearch(targetPage: number, options: { revalidate?: boolean; keepScroll?: boolean } = {}) {
  if (loading.value || revalidating.value) return
  if (cooldown.value > 0) return
  if (!committedQuery.value) return
  clearSearchMessages()
  const reqSeq = ++searchSeq
  if (options.revalidate) revalidating.value = true
  else loading.value = true
  searched.value = true
  try {
    const res = await searchApi.search(courseId.value, {
      query: committedQuery.value,
      kbIds: selectedKbIds.value.length ? selectedKbIds.value : undefined,
      materialIds: selectedMaterialIds.value.length ? selectedMaterialIds.value : undefined,
      fileTypes: selectedFileTypes.value.length ? selectedFileTypes.value : undefined,
      page: targetPage,
      pageSize,
    })
    if (reqSeq !== searchSeq) return
    response.value = res
    page.value = targetPage
    if (options.keepScroll) {
      await nextTick()
      const el = scrollEl()
      if (el) el.scrollTop = savedScrollTop
    }
  } catch (err) {
    if (reqSeq !== searchSeq) return
    response.value = null
    const apiErr = err instanceof ApiError ? err : null
    searchErrorCode.value = apiErr?.code || 'UNKNOWN_ERROR'
    if (apiErr?.code === 'COURSE_DISABLED') {
      disabled.value = true
    } else if (apiErr?.status === 404 || apiErr?.status === 403) {
      error.value = '课程不存在，或你没有访问这门课程的权限。'
    } else if (apiErr?.code === 'SEARCH_FILTER_INVALID') {
      filterError.value = '筛选条件已失效，请重置筛选后重新检索。'
      error.value = ''
    } else if (apiErr?.status === 429) {
      const sec = apiErr.retryAfter || 60
      startCooldown(sec)
      error.value = `检索过于频繁，请在 ${cooldown.value} 秒后重试。`
    } else if (apiErr?.status === 503 || apiErr?.code === 'SEARCH_SERVICE_UNAVAILABLE') {
      error.value = '检索服务暂时不可用，请稍后重试。'
    } else if (apiErr?.status === 422) {
      validationError.value = apiErr.fieldMessage('query') || apiErr.message
    } else {
      error.value = errorMessage(err, '检索没有成功，请稍后重试。')
    }
  } finally {
    if (reqSeq === searchSeq) {
      loading.value = false
      revalidating.value = false
    }
  }
}

async function retrySearch() {
  if (!committedQuery.value) return
  if (searchErrorCode.value === 'SEARCH_FILTER_INVALID') {
    resetFilters(true)
    return
  }
  await runSearch(page.value || 1)
}

function onKbChange() {
  pruneMaterials()
  if (committedQuery.value && searched.value) runSearch(1)
}
function onTypeChange(type: FileType) {
  const i = selectedFileTypes.value.indexOf(type)
  if (i >= 0) selectedFileTypes.value.splice(i, 1)
  else selectedFileTypes.value.push(type)
  if (committedQuery.value && searched.value) runSearch(1)
}
function onMaterialChange() {
  if (committedQuery.value && searched.value) runSearch(1)
}
function pruneMaterials() {
  if (!selectedKbIds.value.length) return
  const allowed = new Set(materialOptions.value.map((m) => m.id))
  selectedMaterialIds.value = selectedMaterialIds.value.filter((id) => allowed.has(id))
}
function resetFilters(autoRun = false) {
  selectedKbIds.value = []
  selectedMaterialIds.value = []
  selectedFileTypes.value = []
  filterError.value = ''
  if (autoRun || (committedQuery.value && searched.value)) runSearch(1)
}
function pickSuggestion(text: string) {
  query.value = text
  committedQuery.value = text
  validationError.value = ''
  runSearch(1)
}
function goPage(target: number) {
  if (loading.value || revalidating.value) return
  if (target < 1) return
  if (target > page.value && !response.value?.hasMore) return
  runSearch(target)
}
function retryPage() {
  if (committedQuery.value) runSearch(1)
}
function goQa() {
  router.push(`/courses/${courseId.value}/qa`)
}

function fileTone(type: string) {
  if (type === 'PDF') return 'rose'
  if (type === 'DOCX') return 'blue'
  if (type === 'PPTX') return 'orange'
  if (type === 'MARKDOWN') return 'violet'
  return 'teal'
}
function segments(item: SearchResultItem): HighlightSegment[] {
  return buildHighlightSegments(item.snippet, item.highlights)
}
function versionLabel(item: SearchResultItem) {
  return `生效版本 v${item.versionNo}`
}

/* --------------------------- source drawer (F2) --------------------------- */

async function openSource(item: SearchResultItem) {
  previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null
  await openSourceById(item.chunkId, false)
}

async function openSourceById(chunkId: string, fromRoute: boolean) {
  if (!chunkId) return
  sourceOpen.value = true
  sourceId.value = chunkId
  sourceData.value = null
  sourceError.value = ''
  sourceErrorCode.value = ''
  sourceLoading.value = true
  const req = ++sourceSeq
  if (!fromRoute) {
    savedScrollTop = scrollEl()?.scrollTop || 0
    router.replace({ path: route.path, query: { ...route.query, source: chunkId } }).catch(() => {})
  }
  try {
    const data = await searchApi.source(courseId.value, chunkId)
    if (req !== sourceSeq) return
    sourceData.value = data
  } catch (err) {
    if (req !== sourceSeq) return
    const apiErr = err instanceof ApiError ? err : null
    sourceErrorCode.value = apiErr?.code || 'UNKNOWN_ERROR'
    if (apiErr?.code === 'COURSE_DISABLED') {
      sourceError.value = '当前课程已停用，暂不可查看来源。'
    } else if (apiErr?.status === 404 || apiErr?.status === 403) {
      sourceError.value = '该来源不可用或已失效（可能已换版、撤回或删除）。'
    } else if (apiErr?.status === 429) {
      sourceError.value = `请求过于频繁，请稍后重试。${apiErr.retryAfter ? `（${apiErr.retryAfter} 秒）` : ''}`
    } else {
      sourceError.value = errorMessage(err, '来源原文加载失败，请稍后重试。')
    }
  } finally {
    if (req === sourceSeq) sourceLoading.value = false
  }
}

async function closeSource(revalidate = true) {
  if (!sourceOpen.value) return
  const shouldRevalidate = revalidate && !!committedQuery.value && searched.value
  sourceOpen.value = false
  sourceSeq += 1
  const scroll = savedScrollTop
  sourceId.value = null
  sourceData.value = null
  sourceError.value = ''
  sourceErrorCode.value = ''
  sourceLoading.value = false
  if (route.query.source) {
    const rest = { ...route.query }
    delete rest.source
    router.replace({ path: route.path, query: rest }).catch(() => {})
  }
  if (shouldRevalidate) {
    savedScrollTop = scroll
    await runSearch(page.value || 1, { revalidate: true, keepScroll: true })
  } else {
    await nextTick()
    const el = scrollEl()
    if (el) el.scrollTop = scroll
  }
  if (previousFocus && document.contains(previousFocus)) previousFocus.focus({ preventScroll: true })
}

function retrySource() {
  if (sourceId.value) openSourceById(sourceId.value, true)
}

function sourceBackToResults() {
  closeSource(true)
}

watch(
  () => route.query.source,
  (next) => {
    // Browser back/forward while the drawer is open.
    if (!next && sourceOpen.value) {
      sourceOpen.value = false
      sourceSeq += 1
      sourceData.value = null
      sourceError.value = ''
      sourceLoading.value = false
    }
  },
)
</script>

<template>
  <div class="page-shell search-page">
    <!-- page-level loading / unavailable -->
    <template v-if="courseLoading">
      <div class="search-head">
        <div class="skeleton sk-line w20"></div>
        <div class="skeleton sk-title w55"></div>
        <div class="skeleton sk-line w38"></div>
      </div>
      <div class="search-bar-skeleton skeleton"></div>
      <div class="stack mt-4">
        <div v-for="i in 2" :key="i" class="card card-pad skeleton-result"><div class="skeleton sk-line w30"></div><div class="skeleton sk-line w65 big"></div><div class="skeleton sk-line w90"></div><div class="skeleton sk-line w70"></div></div>
      </div>
    </template>

    <template v-else-if="forbidden">
      <div class="card search-state-card">
        <div class="state-icon warning"><TriangleAlert /></div>
        <span class="eyebrow">RESOURCE NOT FOUND</span>
        <h1>课程不存在或你无权访问</h1>
        <p>请确认你已通过有效邀请码加入这门课程，或返回“我的课程”重新选择。</p>
        <RouterLink class="btn primary" to="/courses"><ArrowLeft />返回我的课程</RouterLink>
      </div>
    </template>

    <template v-else-if="disabled">
      <div class="card search-state-card">
        <div class="state-icon warning"><TriangleAlert /></div>
        <span class="eyebrow">COURSE DISABLED</span>
        <h1>{{ course?.name || '课程' }} 当前已停用</h1>
        <p>课程停用期间无法检索或查看来源原文。课程恢复后，有效成员可重新访问；历史回答不会自动继续生成。</p>
        <RouterLink class="btn primary" to="/courses"><ArrowLeft />返回我的课程</RouterLink>
      </div>
    </template>

    <template v-else-if="courseError">
      <div class="card search-state-card">
        <div class="state-icon danger"><TriangleAlert /></div>
        <h1>检索页面加载失败</h1>
        <p>{{ courseError }}</p>
        <button class="btn primary" type="button" @click="loadPage"><RefreshCw />重新加载</button>
      </div>
    </template>

    <template v-else-if="course">
      <header class="search-head">
        <div class="search-head-main">
          <span class="eyebrow"><FileSearch />KNOWLEDGE SEARCH</span>
          <h1>在课程资料中，找到原文依据</h1>
          <p>输入关键词或自然语言问题，从当前已发布的生效版本中定位原文片段；结果按相关性排序，不代表可信度。</p>
        </div>
        <div class="course-context">
          <div class="context-course">
            <CourseIcon :name="course.name" size="sm" />
            <div><small>当前检索课程</small><b>{{ course.name }}</b></div>
          </div>
          <div class="context-meta"><BookOpen />{{ materials.length }} 份已发布资料 · {{ kbs.length }} 个知识库</div>
        </div>
      </header>

      <section class="search-panel">
        <form class="search-main-form" role="search" @submit.prevent="submitSearch">
          <div class="search-input-wrap" :class="{ invalid: !!validationError }">
            <Search />
            <input
              v-model="query"
              type="search"
              name="query"
              autocomplete="off"
              maxlength="300"
              aria-label="检索关键词或问题"
              placeholder="输入关键词或问题，例如：TCP 为什么需要三次握手？"
              :disabled="loading || revalidating"
              @input="onQueryInput"
            />
            <button v-if="query" class="clear-btn" type="button" aria-label="清空检索内容" @click="clearQuery"><X /></button>
            <button class="btn primary search-submit" type="submit" :disabled="!canSearch || !query.trim()">
              <span v-if="loading || revalidating" class="spinner"></span>
              <template v-else><Search />检索</template>
            </button>
          </div>
          <div class="search-input-foot">
            <span v-if="validationError" class="error-text">{{ validationError }}</span>
            <span v-else class="hint">1–300 个字符。只检索本课程当前已发布生效版本；不调用大语言模型。</span>
            <span class="query-count" :class="{ over: queryCount > 300 }">{{ queryCount }}/300</span>
          </div>
        </form>

        <div class="filter-bar">
          <div class="filter-heading"><SlidersHorizontal /><span>筛选范围</span></div>
          <div class="filter-controls">
            <el-select
              v-model="selectedKbIds"
              multiple
              collapse-tags
              collapse-tags-tooltip
              clearable
              placeholder="全部知识库"
              class="filter-select kb"
              size="default"
              :disabled="loading || revalidating"
              @change="onKbChange"
            >
              <el-option v-for="kb in kbs" :key="kb.id" :label="kb.name" :value="kb.id" />
            </el-select>
            <el-select
              v-model="selectedMaterialIds"
              multiple
              collapse-tags
              collapse-tags-tooltip
              clearable
              filterable
              placeholder="全部资料"
              class="filter-select material"
              size="default"
              :disabled="loading || revalidating"
              @change="onMaterialChange"
            >
              <el-option v-for="m in materialOptions" :key="m.id" :label="m.title" :value="m.id" />
            </el-select>
            <div class="type-chips">
              <button
                v-for="t in fileTypes"
                :key="t"
                type="button"
                class="chip"
                :class="{ active: selectedFileTypes.includes(t) }"
                :disabled="loading || revalidating"
                @click="onTypeChange(t)"
              >
                {{ fileTypeLabel[t] }}
              </button>
            </div>
            <button v-if="hasActiveFilters" class="btn text sm reset-btn" type="button" :disabled="loading || revalidating" @click="resetFilters()"><RotateCcw />重置筛选</button>
          </div>
        </div>
        <div v-if="filterError" class="form-error filter-error" role="alert">
          <TriangleAlert /><span>{{ filterError }}</span>
          <button class="btn sm outline" type="button" @click="resetFilters(true)">重置筛选并检索</button>
        </div>
      </section>

      <!-- Initial / suggestions -->
      <section v-if="showInitial" class="search-initial">
        <div class="initial-divider"><Sparkles /><span>试试这样检索</span><i></i></div>
        <div class="suggestion-grid">
          <button v-for="s in suggestions" :key="s.question" type="button" class="suggestion-card" @click="pickSuggestion(s.question)">
            <span class="suggestion-ico"><Search /></span>
            <span class="suggestion-text"><small>{{ s.label }}</small><b>{{ s.question }}</b></span>
            <ArrowUpRight />
          </button>
        </div>
        <div class="initial-notes">
          <div><span class="note-ico"><Quote /></span><div><b>原文定位，而不是整段问答</b><p>每条结果附带资料名、生效版本、页码/段落/行号与命中片段；点击“查看原文”可阅读完整片段和相邻上下文。</p></div></div>
          <div><span class="note-ico"><SlidersHorizontal /></span><div><b>可控范围</b><p>按知识库、具体资料与文件类型筛选；范围仅限本课程当前已发布生效版本。换版或撤回后，旧来源会失效。</p></div></div>
        </div>
      </section>

      <!-- Results -->
      <template v-else-if="searched">
        <div v-if="loading || revalidating" class="results-loading">
          <div class="results-loading-head"><span class="spinner"></span>{{ revalidating ? '正在重新校验当前结果与来源状态…' : '正在检索当前课程资料…' }}</div>
          <div class="stack">
            <div v-for="i in 3" :key="i" class="card card-pad skeleton-result">
              <div class="skeleton sk-line w25"></div>
              <div class="skeleton sk-line w60 big"></div>
              <div class="skeleton sk-line w92"></div>
              <div class="skeleton sk-line w78"></div>
            </div>
          </div>
        </div>

        <div v-else-if="error" class="card search-state-card inline-state">
          <div class="state-icon danger"><TriangleAlert /></div>
          <h2>{{ searchErrorCode === 'SEARCH_SERVICE_UNAVAILABLE' ? '检索服务暂时不可用' : '检索没有成功' }}</h2>
          <p>{{ error }}</p>
          <div class="state-actions">
            <button class="btn primary" type="button" :disabled="cooldown > 0" @click="retrySearch"><RefreshCw />{{ cooldown > 0 ? `请等待 ${cooldown} 秒` : '重试检索' }}</button>
            <button class="btn ghost" type="button" @click="searched = false; response = null; clearSearchMessages()">返回检索首页</button>
          </div>
          <p class="state-note">检索故障不会被展示为“没有结果”；请稍后重试。</p>
        </div>

        <template v-else-if="response">
          <div class="results-head">
            <div class="results-title">
              <span class="results-query">“{{ committedQuery }}”</span>
              <span class="results-meta">
                <template v-if="items.length">第 {{ page }} 页 · 本页 {{ items.length }} 条<template v-if="response.hasMore"> · 还有更多结果</template></template>
                <template v-else>第 {{ page }} 页</template>
              </span>
            </div>
            <div class="results-actions">
              <button class="btn ghost sm" type="button" :disabled="loading || revalidating" @click="runSearch(page)"><RefreshCw />刷新</button>
              <button class="btn soft sm" type="button" @click="goQa"><MessagesSquare />去提问</button>
            </div>
          </div>

          <div v-if="response.degraded" class="alert warning degraded-alert" role="status">
            <TriangleAlert />
            <div class="alert-body">
              <div class="alert-title">检索结果可能不完整</div>
              <span>{{ response.degradedModes.includes('VECTOR_UNAVAILABLE') ? '仅使用关键词检索，结果可能不完整。' : response.degradedModes.includes('KEYWORD_UNAVAILABLE') ? '仅使用语义向量检索，结果可能不完整。' : '部分检索能力暂时不可用，结果可能不完整。' }}</span>
            </div>
          </div>

          <div v-if="response.notice && response.notice.trim() && items.length" class="alert neutral notice-alert" role="status">
            <Info /><div class="alert-body">{{ response.notice }}</div>
          </div>

          <div v-if="!items.length" class="card empty-state search-empty">
            <div class="empty-icon"><FileSearch /></div>
            <h3>{{ page > 1 ? '这一页没有更多结果了' : '没有找到匹配的课程资料' }}</h3>
            <p>{{ response.notice || '可以尝试更换关键词、放宽知识库或资料筛选，并确认相关资料已经发布。' }}</p>
            <div class="empty-actions">
              <button v-if="page > 1" class="btn primary" type="button" @click="goPage(page - 1)"><ChevronLeft />返回上一页</button>
              <button v-else class="btn outline" type="button" @click="searched = false; response = null; clearSearchMessages()"><RotateCcw />调整检索条件</button>
              <button v-if="hasActiveFilters" class="btn outline" type="button" @click="resetFilters(true)">清除筛选</button>
            </div>
            <p class="empty-note">没有匹配不代表课程未涉及该知识点；可换个说法，或直接向课程资料提问。</p>
          </div>

          <div v-else class="result-list" :aria-busy="loading || revalidating">
            <article v-for="item in items" :key="item.chunkId" class="result-card">
              <div class="result-top">
                <span class="file-badge" :class="`tone-${fileTone(item.fileType)}`"><FileText />{{ fileTypeLabel[item.fileType] || item.fileType }}</span>
                <span class="result-kb"><FolderOpen />{{ item.kbName }}</span>
                <span class="result-sep"></span>
                <span class="result-version"><BookOpen />{{ versionLabel(item) }}</span>
                <span class="result-locator"><Clock3 />{{ item.locatorLabel }}</span>
                <span class="result-spacer"></span>
                <span class="badge tone-violet">片段命中</span>
              </div>
              <h2 class="result-title">{{ item.materialTitle }}</h2>
              <p class="result-snippet">
                <template v-for="(seg, idx) in segments(item)" :key="idx">
                  <mark v-if="seg.hit" class="hit">{{ seg.text }}</mark>
                  <template v-else>{{ seg.text }}</template>
                </template>
              </p>
              <div class="result-foot">
                <span class="snippet-note"><Info />{{ item.truncated ? '片段已截取，打开原文查看完整内容' : '完整片段' }} · 文本定位视图，以解析文本为准</span>
                <div class="result-actions">
                  <button class="btn outline sm" type="button" @click="openSource(item)"><Quote />查看原文<ArrowRight /></button>
                </div>
              </div>
            </article>
          </div>

          <div v-if="items.length" class="search-pager">
            <button class="btn outline sm" type="button" :disabled="page <= 1 || loading || revalidating" @click="goPage(page - 1)"><ChevronLeft />上一页</button>
            <div class="pager-mid">
              <span class="pager-page">第 {{ page }} 页</span>
              <span class="pager-hint">每页 {{ pageSize }} 条 · 最多展示前 100 条</span>
            </div>
            <button class="btn primary sm" type="button" :disabled="!response.hasMore || loading || revalidating" @click="goPage(page + 1)">下一页<ChevronRight /></button>
          </div>

          <div class="search-bottom-note">
            <Info />
            <span>检索结果只表示匹配程度，不是可信度评分。打开原文核对后，可前往“智能问答”围绕课程资料继续提问。</span>
          </div>
        </template>
      </template>
    </template>

    <!-- Source drawer (F2) -->
    <Teleport to="body">
      <Transition name="fade">
        <div v-if="sourceOpen" class="drawer-mask" @click="closeSource()"></div>
      </Transition>
      <Transition name="fade">
        <aside v-if="sourceOpen" class="drawer-panel source-drawer" role="dialog" aria-modal="true" aria-label="来源原文">
          <div class="drawer-head source-head">
            <div class="source-head-main">
              <span class="drawer-eyebrow"><Quote />SOURCE VIEW · 文本定位视图</span>
              <h2>{{ sourceData?.materialTitle || '来源原文' }}</h2>
              <div v-if="sourceData" class="source-head-meta">
                <span class="file-badge" :class="`tone-${fileTone(sourceData.fileType)}`"><FileText />{{ fileTypeLabel[sourceData.fileType] }}</span>
                <span class="badge tone-violet">生效版本 v{{ sourceData.version.versionNo }}</span>
                <span class="source-locator"><Clock3 />{{ sourceData.locatorLabel }}</span>
                <span v-if="sourceData.kbName" class="source-kb"><FolderOpen />{{ sourceData.kbName }}</span>
              </div>
            </div>
            <button class="icon-btn drawer-close" type="button" aria-label="关闭来源原文" @click="closeSource()"><X /></button>
          </div>
          <div class="drawer-body source-body">
            <div v-if="sourceLoading" class="source-loading">
              <div class="skeleton sk-line w30"></div>
              <div class="skeleton sk-line w80 big"></div>
              <div class="skeleton sk-block"></div>
              <div class="skeleton sk-block short"></div>
              <div class="skeleton sk-block"></div>
            </div>

            <div v-else-if="sourceError" class="source-error">
              <div class="state-icon warning"><TriangleAlert /></div>
              <h3>{{ sourceErrorCode === 'COURSE_DISABLED' ? '课程已停用' : sourceErrorCode === 'RESOURCE_NOT_FOUND' ? '该来源已不可用' : '来源原文加载失败' }}</h3>
              <p>{{ sourceError }}</p>
              <div class="state-actions">
                <button v-if="sourceErrorCode !== 'COURSE_DISABLED'" class="btn primary" type="button" @click="retrySource"><RefreshCw />重试</button>
                <button class="btn outline" type="button" @click="sourceBackToResults"><ArrowLeft />返回检索结果</button>
              </div>
              <p v-if="sourceErrorCode === 'RESOURCE_NOT_FOUND'" class="state-note">返回后将按原检索条件重新校验结果；已失效的来源不会再展示。</p>
            </div>

            <template v-else-if="sourceData">
              <div class="source-notice">
                <Info />
                <span>{{ sourceData.notice || '当前为文本定位视图；以解析后的原文为准，不提供原始文件下载或原版面渲染。' }}</span>
              </div>

              <div v-if="sourceData.context.before?.length" class="context-block before">
                <div class="context-label"><span>上文</span><i></i><small>用于理解上下文，不构成引用来源</small></div>
                <div v-for="(block, i) in sourceData.context.before" :key="`before-${i}`" class="context-card">
                  <div class="context-loc"><Clock3 />{{ block.locatorLabel }}</div>
                  <p>{{ block.text }}</p>
                </div>
              </div>

              <div class="source-quote-card">
                <div class="quote-head">
                  <div class="quote-mark"><Quote /></div>
                  <div>
                    <b>命中片段</b>
                    <small>{{ sourceData.locatorLabel }} · {{ sourceData.contentLength }} 字符</small>
                  </div>
                  <span class="badge tone-violet">本次检索来源</span>
                </div>
                <div class="source-content">{{ sourceData.content }}</div>
                <div class="quote-foot">
                  <span><BookOpen />{{ sourceData.materialTitle }} · v{{ sourceData.version.versionNo }}</span>
                  <span v-if="sourceData.version.publishedAt"><Clock3 />{{ formatDateTime(sourceData.version.publishedAt) }} 发布</span>
                </div>
              </div>

              <div v-if="sourceData.context.after?.length" class="context-block after">
                <div class="context-label"><span>下文</span><i></i><small>用于理解上下文，不构成引用来源</small></div>
                <div v-for="(block, i) in sourceData.context.after" :key="`after-${i}`" class="context-card">
                  <div class="context-loc"><Clock3 />{{ block.locatorLabel }}</div>
                  <p>{{ block.text }}</p>
                </div>
              </div>

              <div class="source-tips">
                <div><span class="tip-ico"><FileSearch /></span><p><b>这是文本定位视图</b>系统仅展示解析后的文本与位置信息，不提供原文件、下载地址或原版面渲染。若原资料含图片、公式或排版信息，本视图不会呈现。</p></div>
                <div><span class="tip-ico"><Clock3 /></span><p><b>版本会变化</b>当前返回的是本课程当前生效版本。教师换版或撤回后，旧来源将自动失效；历史回答会保留其提问时版本并标注“历史版本”。</p></div>
              </div>
            </template>
          </div>
          <div class="drawer-foot source-foot">
            <span class="source-foot-note"><ShieldCheck />已按当前课程权限与生效版本校验</span>
            <button class="btn primary" type="button" @click="closeSource()"><ArrowLeft />返回检索结果</button>
          </div>
        </aside>
      </Transition>
    </Teleport>
  </div>
</template>

<style scoped lang="scss">
.search-page { padding-top: 28px; max-width: 1100px; }
.sk-line { height: 11px; border-radius: 6px; } .w20 { width: 20%; } .w25 { width: 25%; } .w30 { width: 30%; } .w38 { width: 38%; } .w55 { width: 55%; } .w60 { width: 60%; } .w65 { width: 65%; } .w70 { width: 70%; } .w78 { width: 78%; } .w80 { width: 80%; } .w90 { width: 90%; } .w92 { width: 92%; } .big { height: 21px; }
.search-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 24px; margin-bottom: 20px; }
.search-head-main { min-width: 0; .eyebrow { margin-bottom: 8px; svg { width: 13px; height: 13px; } } h1 { font-size: clamp(26px, 2.6vw, 34px); font-weight: 730; letter-spacing: -0.028em; line-height: 1.3; color: var(--ink-strong); } p { color: var(--muted); font-size: 13px; line-height: 1.8; margin-top: 8px; max-width: 600px; } }
.course-context { flex-shrink: 0; display: flex; flex-direction: column; gap: 7px; align-items: flex-end; }
.context-course { display: flex; align-items: center; gap: 8px; background: #fff; border: 1px solid var(--line); border-radius: 13px; padding: 7px 11px 7px 8px; box-shadow: var(--shadow-xs); small { display: block; font-size: 9.5px; color: var(--faint); line-height: 1.4; } b { display: block; max-width: 200px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 12px; font-weight: 650; color: var(--ink-strong); line-height: 1.45; } }
.context-meta { display: inline-flex; align-items: center; gap: 4px; font-size: 10.5px; color: var(--faint); svg { width: 12px; height: 12px; } }

.search-panel {
  background: #fff;
  border: 1px solid var(--line);
  border-radius: 20px;
  padding: 16px 17px 13px;
  box-shadow: 0 14px 38px rgba(44, 38, 103, 0.07);
  margin-bottom: 20px;
}
.search-input-wrap {
  position: relative;
  display: flex;
  align-items: center;
  border: 1.5px solid #dcd8f7;
  border-radius: 15px;
  background: #fdfcff;
  padding: 4px 5px 4px 14px;
  min-height: 54px;
  transition: border-color 0.17s var(--ease), box-shadow 0.17s var(--ease);
  &:focus-within { border-color: #a79dfa; box-shadow: 0 0 0 3px rgba(101, 86, 234, 0.09); }
  &.invalid { border-color: var(--danger); }
  > svg { width: 19px; height: 19px; color: #9d97cd; flex-shrink: 0; }
  > input { flex: 1; min-width: 0; border: 0; outline: 0; background: transparent; font-size: 14.5px; padding: 8px 10px; color: var(--ink-strong); height: 42px; &::placeholder { color: #a5a8be; } }
  .clear-btn { width: 30px; height: 30px; border-radius: 50%; display: grid; place-items: center; color: var(--faint); flex-shrink: 0; svg { width: 15px; height: 15px; } &:hover { background: var(--surface-3); color: var(--ink); } }
  .search-submit { min-height: 42px; padding: 8px 19px; border-radius: 11px; font-size: 13.5px; margin-left: 5px; }
}
.search-input-foot { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin: 7px 3px 0; .hint { font-size: 10.5px; } .error-text { font-size: 11.5px; } .query-count { font-size: 10px; color: var(--faint); font-variant-numeric: tabular-nums; flex-shrink: 0; &.over { color: var(--danger); } } }
.filter-bar { display: flex; align-items: flex-start; gap: 10px; margin-top: 12px; padding-top: 11px; border-top: 1px solid var(--line-soft); }
.filter-heading { display: inline-flex; align-items: center; gap: 5px; font-size: 11px; font-weight: 600; color: var(--muted); padding-top: 7px; flex-shrink: 0; svg { width: 13px; height: 13px; color: var(--accent); } }
.filter-controls { display: flex; align-items: center; flex-wrap: wrap; gap: 7px; flex: 1; min-width: 0; }
.filter-select { width: 168px; :deep(.el-select__wrapper) { min-height: 34px; border-radius: 10px; box-shadow: 0 0 0 1px var(--line) inset; background: #fff; font-size: 12px; padding: 3px 9px; } &.material { width: 214px; } }
.type-chips { display: flex; align-items: center; flex-wrap: wrap; gap: 4px; .chip { padding: 5px 9px; font-size: 11.5px; min-height: 29px; } }
.reset-btn { margin-left: 1px; svg { width: 12px; height: 12px; } }
.filter-error { margin-top: 9px; align-items: center; .btn { margin-left: auto; } }

.search-initial { margin-top: 24px; }
.initial-divider { display: flex; align-items: center; gap: 7px; color: var(--muted); font-size: 12px; font-weight: 600; margin-bottom: 12px; svg { width: 15px; height: 15px; color: var(--accent); } i { flex: 1; height: 1px; background: var(--line); margin-left: 5px; } }
.suggestion-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 9px; }
.suggestion-card {
  display: flex;
  align-items: center;
  gap: 10px;
  text-align: left;
  padding: 12px 13px;
  border-radius: 14px;
  background: #fff;
  border: 1px solid var(--line);
  box-shadow: var(--shadow-xs);
  transition: all 0.18s var(--ease);
  .suggestion-ico { width: 33px; height: 33px; border-radius: 10px; background: var(--accent-soft); color: var(--accent); display: grid; place-items: center; flex-shrink: 0; svg { width: 16px; height: 16px; } }
  .suggestion-text { flex: 1; min-width: 0; small { display: block; font-size: 10px; color: var(--accent); font-weight: 600; margin-bottom: 1px; } b { display: block; font-size: 12.5px; font-weight: 600; color: var(--ink-strong); line-height: 1.5; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; } }
  > svg { width: 15px; height: 15px; color: var(--faint); flex-shrink: 0; }
  &:hover { border-color: var(--accent-line); box-shadow: var(--shadow-md); transform: translateY(-2px); > svg { color: var(--accent); } }
}
.initial-notes { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px 22px; margin-top: 20px; padding: 16px 17px; border-radius: 15px; background: var(--surface-2); border: 1px solid var(--line-soft); > div { display: flex; gap: 9px; align-items: flex-start; } .note-ico { width: 29px; height: 29px; border-radius: 9px; background: #fff; border: 1px solid var(--line); display: grid; place-items: center; flex-shrink: 0; color: var(--accent); svg { width: 14px; height: 14px; } } b { display: block; font-size: 11.5px; font-weight: 650; color: var(--ink-strong); margin-bottom: 2px; } p { font-size: 11px; line-height: 1.7; color: var(--muted); } }

.results-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 11px; flex-wrap: wrap; }
.results-title { display: flex; align-items: baseline; flex-wrap: wrap; gap: 8px; .results-query { font-size: 15px; font-weight: 660; color: var(--ink-strong); letter-spacing: -0.01em; } .results-meta { font-size: 11.5px; color: var(--muted); } }
.results-actions { display: flex; gap: 5px; }
.degraded-alert, .notice-alert { margin-bottom: 11px; padding: 10px 13px; font-size: 12px; }
.result-list { display: flex; flex-direction: column; gap: 11px; }
.result-card {
  background: #fff;
  border: 1px solid var(--line);
  border-radius: 17px;
  padding: 16px 18px 13px;
  box-shadow: var(--shadow-xs);
  transition: border-color 0.18s var(--ease), box-shadow 0.18s var(--ease);
  &:hover { border-color: #dcd7f8; box-shadow: 0 10px 28px rgba(44, 38, 100, 0.07); }
}
.result-top { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 8px; margin-bottom: 7px; font-size: 11px; color: var(--muted); }
.file-badge {
  display: inline-flex; align-items: center; gap: 4px; font-size: 10px; font-weight: 680; letter-spacing: 0.02em;
  padding: 3px 7px; border-radius: 6px; svg { width: 11px; height: 11px; }
  &.tone-rose { color: #c94a63; background: #fff0f3; }
  &.tone-blue { color: #3b6fd4; background: #eef3ff; }
  &.tone-orange { color: #bf7420; background: #fff4e8; }
  &.tone-violet { color: var(--accent-strong); background: var(--accent-soft); }
  &.tone-teal { color: #0b8e80; background: #e9f9f6; }
}
.result-kb, .result-version, .result-locator { display: inline-flex; align-items: center; gap: 3px; svg { width: 12px; height: 12px; color: #a4a8bc; } }
.result-kb { color: var(--muted); font-weight: 520; }
.result-version { color: var(--accent-strong); font-weight: 560; }
.result-locator { color: var(--muted); }
.result-sep { width: 1px; height: 9px; background: var(--line-strong); }
.result-spacer { flex: 1; }
.result-top .badge { font-size: 10px; min-height: 20px; padding: 2px 7px; }
.result-title { font-size: 16px; font-weight: 680; color: var(--ink-strong); letter-spacing: -0.012em; margin-bottom: 6px; line-height: 1.5; overflow-wrap: anywhere; }
.result-snippet {
  color: #4d536a;
  font-size: 13.5px;
  line-height: 1.95;
  overflow-wrap: anywhere;
  white-space: pre-wrap;
  .hit { background: linear-gradient(180deg, transparent 42%, #ffe7a8 42%, #ffedbd 92%, transparent 92%); color: var(--ink-strong); padding: 0 1px; border-radius: 2px; font-weight: 560; }
}
.result-foot { display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap; margin-top: 11px; padding-top: 10px; border-top: 1px solid var(--line-soft); }
.snippet-note { display: inline-flex; align-items: center; gap: 4px; color: var(--faint); font-size: 10.5px; svg { width: 12px; height: 12px; flex-shrink: 0; } }
.result-actions { display: flex; gap: 6px; }
.search-pager { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-top: 16px; }
.pager-mid { display: flex; align-items: center; gap: 9px; flex-direction: column; gap: 1px; .pager-page { font-size: 12px; font-weight: 620; color: var(--ink-strong); } .pager-hint { font-size: 10px; color: var(--faint); } }
.search-bottom-note { display: flex; align-items: flex-start; gap: 6px; color: var(--faint); font-size: 11px; line-height: 1.7; margin-top: 18px; svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 2px; } }

.results-loading-head { display: flex; align-items: center; gap: 7px; color: var(--muted); font-size: 12px; margin-bottom: 11px; }
.skeleton-result { display: flex; flex-direction: column; gap: 10px; min-height: 132px; }
.search-state-card { display: flex; flex-direction: column; align-items: center; text-align: center; gap: 8px; padding: 42px 28px; color: var(--muted); h1, h2 { color: var(--ink-strong); font-size: 22px; font-weight: 710; margin-top: 3px; } p { font-size: 13px; line-height: 1.8; max-width: 480px; } .state-actions { display: flex; flex-wrap: wrap; justify-content: center; gap: 8px; margin-top: 8px; } .state-note { font-size: 11px; color: var(--faint); } .eyebrow { margin-bottom: 0; } .btn { margin-top: 8px; } .state-actions .btn { margin-top: 0; } &.inline-state { padding: 34px 24px; margin-top: 10px; } }
.state-icon { width: 55px; height: 55px; border-radius: 16px; display: grid; place-items: center; margin-bottom: 5px; svg { width: 25px; height: 25px; } &.warning { background: var(--warning-soft); color: var(--warning); } &.danger { background: var(--danger-soft); color: var(--danger); } }
.search-empty { padding: 38px 22px; .empty-note { font-size: 11px; color: var(--faint); margin-top: 5px; } }
.search-bar-skeleton { height: 54px; border-radius: 15px; }
.skeleton-result .sk-line { height: 11px; }

/* Drawer */
.source-drawer { width: min(650px, 96vw); }
.source-head { padding-bottom: 14px; }
.source-head-main { flex: 1; min-width: 0; }
.drawer-eyebrow { display: inline-flex; align-items: center; gap: 5px; font-size: 9.5px; font-weight: 680; letter-spacing: 0.09em; color: var(--accent); margin-bottom: 5px; svg { width: 11px; height: 11px; } }
.source-head h2 { font-size: 19px; font-weight: 700; color: var(--ink-strong); line-height: 1.45; overflow-wrap: anywhere; padding-right: 8px; }
.source-head-meta { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; margin-top: 8px; font-size: 11px; color: var(--muted); .badge { font-size: 10px; min-height: 21px; padding: 2px 8px; } }
.source-locator, .source-kb { display: inline-flex; align-items: center; gap: 3px; svg { width: 12px; height: 12px; color: #a4a8bc; } }
.source-body { background: #fcfcfe; padding-top: 17px; }
.source-loading { display: flex; flex-direction: column; gap: 12px; .sk-block { height: 130px; border-radius: 14px; } .sk-block.short { height: 70px; } }
.source-error { display: flex; flex-direction: column; align-items: center; gap: 8px; text-align: center; padding: 40px 16px; h3 { font-size: 17px; font-weight: 680; color: var(--ink-strong); } p { font-size: 12.5px; line-height: 1.8; color: var(--muted); max-width: 390px; } .state-actions { display: flex; gap: 8px; flex-wrap: wrap; justify-content: center; margin-top: 6px; } .state-note { font-size: 11px; color: var(--faint); } }
.source-notice { display: flex; align-items: flex-start; gap: 7px; padding: 9px 11px; border-radius: 10px; background: var(--accent-soft); border: 1px solid #e5e0ff; color: #5149a8; font-size: 11.5px; line-height: 1.65; margin-bottom: 13px; svg { width: 14px; height: 14px; flex-shrink: 0; margin-top: 2px; } }
.context-block { margin: 13px 0; }
.context-label { display: flex; align-items: center; gap: 7px; margin-bottom: 6px; span { font-size: 10.5px; font-weight: 650; color: var(--muted); letter-spacing: 0.04em; } i { flex: 1; height: 1px; background: var(--line); } small { font-size: 9.5px; color: var(--faint); } }
.context-card { padding: 11px 13px; border-radius: 12px; border: 1px dashed #dcdae9; background: rgba(255, 255, 255, 0.68); .context-loc { display: flex; align-items: center; gap: 4px; font-size: 10px; color: var(--faint); margin-bottom: 4px; svg { width: 11px; height: 11px; } } p { font-size: 12.5px; line-height: 1.9; color: #6b7188; white-space: pre-wrap; overflow-wrap: anywhere; } }
.source-quote-card { background: #fff; border: 1px solid #e5e1f8; border-radius: 16px; padding: 15px 16px 13px; box-shadow: 0 8px 22px rgba(45, 38, 100, 0.06); position: relative; overflow: hidden; &::before { content: ''; position: absolute; left: 0; top: 0; bottom: 0; width: 3px; background: linear-gradient(180deg, #8c7bfa, #6556ea); } }
.quote-head { display: flex; align-items: center; gap: 9px; margin-bottom: 10px; .quote-mark { width: 29px; height: 29px; border-radius: 9px; background: var(--accent-soft); color: var(--accent); display: grid; place-items: center; flex-shrink: 0; svg { width: 14px; height: 14px; } } b { display: block; font-size: 11.5px; font-weight: 650; color: var(--ink-strong); line-height: 1.4; } small { display: block; font-size: 10px; color: var(--muted); margin-top: 1px; } .badge { margin-left: auto; font-size: 9.5px; min-height: 20px; padding: 2px 7px; } }
.source-content { font-family: var(--font-serif); font-size: 15px; line-height: 2.05; color: #2e3248; white-space: pre-wrap; overflow-wrap: anywhere; letter-spacing: 0.01em; padding: 2px 1px 6px; }
.quote-foot { display: flex; align-items: center; flex-wrap: wrap; justify-content: space-between; gap: 6px; padding-top: 9px; border-top: 1px solid var(--line-soft); color: var(--faint); font-size: 10px; span { display: inline-flex; align-items: center; gap: 3px; } svg { width: 11px; height: 11px; } }
.source-tips { margin-top: 17px; display: flex; flex-direction: column; gap: 9px; > div { display: flex; gap: 8px; align-items: flex-start; } .tip-ico { width: 26px; height: 26px; border-radius: 8px; background: #fff; border: 1px solid var(--line); color: var(--muted); display: grid; place-items: center; flex-shrink: 0; svg { width: 13px; height: 13px; } } p { font-size: 10.5px; line-height: 1.75; color: var(--faint); } b { display: block; color: var(--muted); font-weight: 600; font-size: 11px; margin-bottom: 1px; } }
.source-foot { justify-content: space-between; align-items: center; .source-foot-note { display: inline-flex; align-items: center; gap: 4px; font-size: 10px; color: var(--faint); svg { width: 12px; height: 12px; color: var(--success); } } }
.drawer-close { margin-top: -2px; }

@media (max-width: 900px) {
  .search-head { flex-direction: column; align-items: flex-start; }
  .course-context { align-items: flex-start; }
  .filter-bar { flex-direction: column; }
  .initial-notes { grid-template-columns: 1fr; }
  .filter-select { width: 100%; &.kb, &.material { width: 100%; } }
}
@media (max-width: 640px) {
  .suggestion-grid { grid-template-columns: 1fr; }
  .search-input-wrap { padding-left: 10px; > svg { display: none; } > input { font-size: 13.5px; padding-left: 4px; } .search-submit { padding: 8px 12px; } }
  .result-card { padding: 13px 13px 11px; }
  .result-spacer { display: none; }
  .filter-controls { align-items: stretch; }
  .search-pager .btn { padding-inline: 10px; }
}
</style>
