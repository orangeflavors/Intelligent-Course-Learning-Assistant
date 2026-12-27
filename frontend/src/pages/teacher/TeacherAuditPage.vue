<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import {
  AlertCircle,
  ArrowLeft,
  Braces,
  Check,
  ChevronDown,
  ChevronUp,
  Clock3,
  Copy,
  RefreshCw,
  RotateCcw,
  Search,
  SearchX,
  ScrollText,
  ShieldCheck,
  X,
} from 'lucide-vue-next'
import { materialApi } from '@/api'
import type { AuditEvent } from '@/types'
import {
  auditActionLabel,
  formatDuration,
  formatFullDateTime,
} from '@/utils/format'
import CourseIcon from '@/components/CourseIcon.vue'
import TeacherErrorState from '@/components/teacher/TeacherErrorState.vue'
import TeacherPager from '@/components/teacher/TeacherPager.vue'
import { courseAccessCopy, useTeacherCourse } from '@/composables/useTeacherCourse'
import { copyWithToast } from '@/composables/useTeacherClipboard'
import {
  actorRoleText,
  auditObjectTypeOptions,
  auditObjectTypeText,
  auditResultMeta,
  courseAuditActionKeys,
  shortId,
} from '@/composables/useTeacherFormat'
import {
  teacherErrorHeading,
  teacherErrorInfo,
  teacherErrorText,
  type TeacherErrorInfo,
} from '@/composables/useTeacherRequest'

const PAGE_SIZE = 20
const MAX_RANGE_MS = 180 * 24 * 60 * 60 * 1000
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

interface AppliedFilters {
  action: string
  result: string
  actorUserId: string
  requestId: string
  objectType: string
  objectId: string
  occurredFrom: string
  occurredTo: string
}

const EMPTY_APPLIED: AppliedFilters = {
  action: '',
  result: '',
  actorUserId: '',
  requestId: '',
  objectType: '',
  objectId: '',
  occurredFrom: '',
  occurredTo: '',
}

const route = useRoute()
const {
  courseId,
  course,
  loading: courseLoading,
  error: courseError,
  reload: reloadCourse,
  refreshSilently,
} = useTeacherCourse()

const draft = reactive({
  actionPick: '',
  actionCustom: '',
  result: '',
  actorUserId: '',
  requestId: '',
  objectType: '',
  objectId: '',
  from: '',
  to: '',
})
const applied = ref<AppliedFilters>({ ...EMPTY_APPLIED })
const rangeError = ref('')
const actorError = ref('')

const page = ref(1)
const total = ref(0)
const totalPages = ref(0)
const events = ref<AuditEvent[]>([])
const hasLoaded = ref(false)
const loading = ref(false)
const error = ref<TeacherErrorInfo | null>(null)
const expandedId = ref<string | null>(null)
const copiedKey = ref('')
let copyTimer: ReturnType<typeof setTimeout> | null = null
let seq = 0

const actionOptions = courseAuditActionKeys.map((key) => ({ value: key, label: auditActionLabel[key] || key }))
const resultOptions = [
  { value: 'SUCCESS', label: auditResultMeta.SUCCESS.label },
  { value: 'FAILED', label: auditResultMeta.FAILED.label },
  { value: 'DENIED', label: auditResultMeta.DENIED.label },
]
const isCustomAction = computed(() => draft.actionPick === '__custom__')
const resolvedAction = computed(() => (isCustomAction.value ? draft.actionCustom.trim().toUpperCase() : draft.actionPick))

const courseErrView = computed(() =>
  courseAccessCopy(courseError.value || teacherErrorInfo(new Error('课程不存在或不可访问。'), '课程不存在或不可访问。')),
)
const materialsPath = computed(() => `/teacher/courses/${courseId.value}/materials?tab=materials`)
const tasksPath = computed(() => `/teacher/courses/${courseId.value}/tasks`)
const auditErrorTitle = computed(() => {
  const e = error.value
  if (!e) return '审计事件加载失败'
  if (e.code === 'AUDIT_QUERY_RANGE_INVALID') return '查询时间范围无效'
  return teacherErrorHeading(e, '审计事件加载失败')
})
const auditErrorText = computed(() => {
  const e = error.value
  if (!e) return ''
  const base = teacherErrorText(e)
  if (e.code === 'AUDIT_QUERY_RANGE_INVALID') {
    return `${base} 请调整开始 / 结束时间后重新查询；开始时间不能晚于结束时间，单次查询跨度最长 180 天。`
  }
  return base
})

const hasAppliedFilters = computed(() =>
  Object.values(applied.value).some((v) => !!v),
)
const hasDraftInput = computed(
  () =>
    !!draft.actionPick ||
    !!draft.actionCustom.trim() ||
    !!draft.result ||
    !!draft.actorUserId.trim() ||
    !!draft.requestId.trim() ||
    !!draft.objectType.trim() ||
    !!draft.objectId.trim() ||
    !!draft.from ||
    !!draft.to,
)

const appliedChips = computed(() => {
  const a = applied.value
  const chips: string[] = []
  if (a.action) chips.push(`动作：${auditActionLabel[a.action] || a.action}`)
  if (a.result) chips.push(`结果：${resultMeta(a.result).label}`)
  if (a.actorUserId) chips.push(`操作者：${shortId(a.actorUserId, 8)}`)
  if (a.requestId) chips.push(`请求号：${shortId(a.requestId, 12)}`)
  if (a.objectType) chips.push(`对象类型：${auditObjectTypeText(a.objectType)}`)
  if (a.objectId) chips.push(`对象 ID：${shortId(a.objectId, 8)}`)
  if (a.occurredFrom || a.occurredTo) chips.push('时间范围已筛选')
  return chips
})

function resultMeta(result: string): { label: string; tone: string } {
  return auditResultMeta[result as AuditEvent['result']] || { label: result || '—', tone: 'neutral' }
}

function actionLabel(action: string): string {
  return auditActionLabel[action] || action
}

function detailRowId(id: string): string {
  return `teacher-audit-detail-${id}`
}

function prettyMetadata(meta: Record<string, unknown> | null | undefined): string {
  try {
    return JSON.stringify(meta && typeof meta === 'object' ? meta : {}, null, 2)
  } catch {
    return '{}'
  }
}

function buildParams(target: number): Record<string, string | number> {
  const a = applied.value
  const params: Record<string, string | number> = { page: target, pageSize: PAGE_SIZE }
  if (a.occurredFrom) params.occurredFrom = a.occurredFrom
  if (a.occurredTo) params.occurredTo = a.occurredTo
  if (a.actorUserId) params.actorUserId = a.actorUserId
  if (a.objectType) params.objectType = a.objectType
  if (a.objectId) params.objectId = a.objectId
  if (a.action) params.action = a.action
  if (a.result) params.result = a.result
  if (a.requestId) params.requestId = a.requestId
  return params
}

async function loadEvents(target = page.value): Promise<void> {
  if (!courseId.value) return
  const mine = ++seq
  loading.value = true
  error.value = null
  try {
    const res = await materialApi.audit(courseId.value, buildParams(target))
    if (mine !== seq) return
    if (target > 1 && res.items.length === 0 && target > res.totalPages) {
      page.value = Math.max(1, res.totalPages)
      await loadEvents(page.value)
      return
    }
    events.value = res.items
    page.value = res.page || target
    total.value = res.total
    totalPages.value = res.totalPages
    hasLoaded.value = true
    expandedId.value = null
  } catch (e) {
    if (mine !== seq) return
    error.value = teacherErrorInfo(e, '审计事件加载失败，请稍后重试。')
    expandedId.value = null
  } finally {
    if (mine === seq) loading.value = false
  }
}

const readyCourseId = computed(() => course.value?.id || '')

watch(
  readyCourseId,
  (id) => {
    if (!id) return
    resetDraftState()
    applied.value = { ...EMPTY_APPLIED }
    page.value = 1
    total.value = 0
    totalPages.value = 0
    events.value = []
    hasLoaded.value = false
    error.value = null
    expandedId.value = null
    void loadEvents(1)
  },
  { immediate: true },
)

function resetDraftState(): void {
  draft.actionPick = ''
  draft.actionCustom = ''
  draft.result = ''
  draft.actorUserId = ''
  draft.requestId = ''
  draft.objectType = ''
  draft.objectId = ''
  draft.from = ''
  draft.to = ''
  rangeError.value = ''
  actorError.value = ''
}

function todayMinus(days: number): string {
  const d = new Date(Date.now() - days * 24 * 60 * 60 * 1000)
  return d.toISOString()
}

function validateDraft(): boolean {
  rangeError.value = ''
  actorError.value = ''
  let ok = true
  const now = Date.now()
  const fromMs = draft.from ? new Date(draft.from).getTime() : NaN
  const toMs = draft.to ? new Date(draft.to).getTime() : NaN
  if (draft.from && Number.isNaN(fromMs)) {
    rangeError.value = '开始时间格式无效，请重新选择。'
    ok = false
  }
  if (draft.to && Number.isNaN(toMs)) {
    rangeError.value = '结束时间格式无效，请重新选择。'
    ok = false
  }
  if (ok && draft.from && draft.to) {
    if (fromMs > toMs) {
      rangeError.value = '开始时间不能晚于结束时间，请调整时间范围。'
      ok = false
    } else if (toMs - fromMs > MAX_RANGE_MS) {
      rangeError.value = '查询时间跨度不能超过 180 天，请缩小时间范围。'
      ok = false
    }
  } else if (ok && draft.from && !draft.to) {
    if (fromMs > now) {
      rangeError.value = '未填写结束时间时默认查询至今，开始时间不能晚于当前时间。'
      ok = false
    } else if (now - fromMs > MAX_RANGE_MS) {
      rangeError.value = '未填写结束时间时默认查询至今，跨度超过 180 天；请填写结束时间或缩小开始时间。'
      ok = false
    }
  } else if (ok && !draft.from && draft.to) {
    // With only an end time the API defaults the start to 7 days earlier; always valid.
  }
  const actor = draft.actorUserId.trim()
  if (actor && !UUID_RE.test(actor)) {
    actorError.value = '操作者 ID 需为完整 UUID（36 位，含连字符），或留空。'
    ok = false
  }
  return ok
}

function applyFilters(): void {
  if (loading.value) return
  if (!validateDraft()) return
  applied.value = {
    action: resolvedAction.value,
    result: draft.result,
    actorUserId: draft.actorUserId.trim(),
    requestId: draft.requestId.trim(),
    objectType: draft.objectType.trim().toUpperCase(),
    objectId: draft.objectId.trim(),
    occurredFrom: draft.from ? new Date(draft.from).toISOString() : '',
    occurredTo: draft.to ? new Date(draft.to).toISOString() : '',
  }
  error.value = null
  expandedId.value = null
  page.value = 1
  void loadEvents(1)
}

function resetFilters(): void {
  if (loading.value) return
  resetDraftState()
  applied.value = { ...EMPTY_APPLIED }
  error.value = null
  expandedId.value = null
  page.value = 1
  void loadEvents(1)
}

function onPageChange(nextPage: number): void {
  if (loading.value || nextPage === page.value) return
  page.value = nextPage
  void loadEvents(nextPage)
}

async function refreshManual(): Promise<void> {
  if (loading.value) return
  await Promise.allSettled([loadEvents(page.value), refreshSilently()])
}

function toggleExpanded(id: string): void {
  expandedId.value = expandedId.value === id ? null : id
}

function clearCopyTimer(): void {
  if (copyTimer) {
    clearTimeout(copyTimer)
    copyTimer = null
  }
}

async function copyValue(value: string, key: string, label: string): Promise<void> {
  const ok = await copyWithToast(value, label)
  if (!ok) return
  copiedKey.value = key
  clearCopyTimer()
  copyTimer = setTimeout(() => {
    if (copiedKey.value === key) copiedKey.value = ''
  }, 1600)
}

onBeforeUnmount(() => clearCopyTimer())
</script>

<template>
  <div class="page-shell teacher-audit">
    <template v-if="courseLoading">
      <div class="page-skeleton" aria-label="正在加载课程审计">
        <div class="skeleton" style="height: 12px; width: 140px"></div>
        <div class="skeleton" style="height: 34px; width: 200px; margin-top: 15px"></div>
        <div class="skeleton" style="height: 14px; width: min(100%, 560px); margin-top: 12px"></div>
        <div class="skeleton" style="height: 64px; width: 100%; margin-top: 20px; border-radius: 17px"></div>
        <div class="skeleton" style="height: 208px; width: 100%; margin-top: 18px; border-radius: 18px"></div>
        <div class="skeleton" style="height: 360px; width: 100%; margin-top: 14px; border-radius: 18px"></div>
      </div>
    </template>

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
          <div class="eyebrow"><ScrollText />COURSE AUDIT</div>
          <h1 class="page-title">课程审计</h1>
          <p class="page-sub">
            仅显示本课程受众事件元数据，不包含正文、问题与回答。可按动作、结果、操作者、请求号与时间范围筛选；审计只追加、不可修改或删除。
          </p>
          <div class="course-ribbon">
            <CourseIcon :name="course.name" size="md" />
            <div class="grow">
              <div class="course-name-row">
                <b :title="course.name">{{ course.name }}</b>
                <span class="badge" :class="course.status === 'ACTIVE' ? 'tone-success' : 'tone-neutral'">
                  <i class="dot"></i>{{ course.status === 'ACTIVE' ? '课程进行中' : '课程已停用' }}
                </span>
                <span class="badge tone-violet"><ShieldCheck />仅课程受众元数据</span>
              </div>
              <span class="course-sub">默认查询近 7 天；单次时间跨度最长 180 天。时间输入按本地时区换算为 UTC 提交。</span>
            </div>
          </div>
        </div>
        <div class="page-actions">
          <RouterLink class="btn outline" :to="materialsPath"><ArrowLeft />返回教学管理</RouterLink>
          <RouterLink class="btn outline" :to="tasksPath"><ScrollText />入库任务</RouterLink>
          <button type="button" class="btn ghost" :disabled="loading" @click="refreshManual">
            <RefreshCw :class="{ spin: loading }" />{{ loading ? '刷新中…' : '刷新' }}
          </button>
        </div>
      </header>

      <!-- Filter card -->
      <section class="filter-card card" aria-label="审计筛选">
        <div class="filter-head">
          <div class="filter-title"><Search />筛选条件</div>
          <span class="filter-tip">时间留空默认近 7 天 · 最长 180 天 · 时区按本地时间换算</span>
        </div>
        <div class="filter-grid">
          <div class="field">
            <label for="audit-action">动作 <span class="optional">可从常用动作选择，或自定义</span></label>
            <select id="audit-action" v-model="draft.actionPick" class="select-native">
              <option value="">全部动作</option>
              <option v-for="option in actionOptions" :key="option.value" :value="option.value">{{ option.label }}（{{ option.value }}）</option>
              <option value="__custom__">自定义动作码…</option>
            </select>
            <input
              v-if="isCustomAction"
              v-model="draft.actionCustom"
              class="input input-sm audit-custom-input"
              type="text"
              maxlength="64"
              placeholder="输入动作码，如 VERSION_PUBLISHED"
              aria-label="自定义动作码"
              @keyup.enter="applyFilters"
            />
          </div>
          <div class="field">
            <label for="audit-result">结果</label>
            <select id="audit-result" v-model="draft.result" class="select-native">
              <option value="">全部结果</option>
              <option v-for="option in resultOptions" :key="option.value" :value="option.value">{{ option.label }}（{{ option.value }}）</option>
            </select>
          </div>
          <div class="field">
            <label for="audit-actor">操作者 ID <span class="optional">选填 UUID</span></label>
            <input
              id="audit-actor"
              v-model="draft.actorUserId"
              class="input"
              :class="{ 'is-invalid': !!actorError }"
              type="text"
              maxlength="36"
              placeholder="操作者用户 ID（36 位 UUID）"
              autocomplete="off"
              spellcheck="false"
              :aria-invalid="!!actorError"
              aria-describedby="audit-actor-error"
              @input="actorError = ''"
              @keyup.enter="applyFilters"
            />
            <p v-if="actorError" id="audit-actor-error" class="error-text" role="alert">{{ actorError }}</p>
          </div>
          <div class="field">
            <label for="audit-request">请求号 <span class="optional">选填</span></label>
            <input
              id="audit-request"
              v-model="draft.requestId"
              class="input"
              type="text"
              maxlength="64"
              placeholder="完整请求号，例如 0194f0c2-…"
              autocomplete="off"
              spellcheck="false"
              @keyup.enter="applyFilters"
            />
          </div>
          <div class="field">
            <label for="audit-from">开始时间 <span class="optional">本地时间</span></label>
            <input
              id="audit-from"
              v-model="draft.from"
              class="input audit-date"
              type="datetime-local"
              step="1"
              aria-describedby="audit-range-error"
              @input="rangeError = ''"
            />
          </div>
          <div class="field">
            <label for="audit-to">结束时间 <span class="optional">本地时间</span></label>
            <input
              id="audit-to"
              v-model="draft.to"
              class="input audit-date"
              type="datetime-local"
              step="1"
              aria-describedby="audit-range-error"
              @input="rangeError = ''"
            />
          </div>
          <div class="field">
            <label for="audit-object-type">对象类型 <span class="optional">选填</span></label>
            <input
              id="audit-object-type"
              v-model="draft.objectType"
              class="input"
              type="text"
              maxlength="40"
              list="teacher-audit-object-types"
              placeholder="如 MATERIAL，可留空"
              autocomplete="off"
              spellcheck="false"
              @keyup.enter="applyFilters"
            />
            <datalist id="teacher-audit-object-types">
              <option v-for="item in auditObjectTypeOptions" :key="item.value" :value="item.value">{{ item.label }}</option>
            </datalist>
          </div>
          <div class="field">
            <label for="audit-object-id">对象 ID <span class="optional">选填</span></label>
            <input
              id="audit-object-id"
              v-model="draft.objectId"
              class="input"
              type="text"
              maxlength="36"
              placeholder="资料 / 版本 / 知识库等对象 ID"
              autocomplete="off"
              spellcheck="false"
              @keyup.enter="applyFilters"
            />
          </div>
        </div>
        <div v-if="rangeError" id="audit-range-error" class="form-error range-error" role="alert">
          <AlertCircle />
          <span>{{ rangeError }}</span>
        </div>
        <div class="filter-foot">
          <span class="filter-note"><ShieldCheck />审计只记录课程管理操作元数据；不包含资料正文、问题、回答或引用片段。</span>
          <div class="filter-actions">
            <button type="button" class="btn ghost" :disabled="loading" @click="resetFilters"><RotateCcw />重置筛选</button>
            <button type="button" class="btn primary" :disabled="loading" @click="applyFilters">
              <Search />{{ loading ? '查询中…' : '查询' }}
            </button>
          </div>
        </div>
      </section>

      <div v-if="appliedChips.length" class="applied-row">
        <span class="applied-label">已应用筛选</span>
        <span v-for="chip in appliedChips" :key="chip" class="applied-chip">{{ chip }}</span>
        <button type="button" class="link-btn applied-clear" :disabled="loading" @click="resetFilters"><X />清除</button>
      </div>

      <div class="list-summary">
        <span><b>{{ hasLoaded ? total : '—' }}</b> 条事件</span>
        <span class="list-sort"><Clock3 />按发生时间倒序（最新在前）</span>
        <span class="list-sort"><ShieldCheck />仅本课程 · COURSE 受众</span>
        <span v-if="loading && hasLoaded" class="summary-loading"><span class="spinner"></span>正在刷新…</span>
      </div>

      <!-- Loading / error / empty / table -->
      <div v-if="loading && !hasLoaded" class="table-wrap audit-skeleton" aria-label="正在加载审计事件">
        <div v-for="i in 6" :key="i" class="skeleton-row">
          <div class="skeleton" style="height: 13px; width: 128px"></div>
          <div class="skeleton" style="height: 24px; width: 44%;"></div>
          <div class="skeleton" style="height: 13px; width: 100px"></div>
          <div class="skeleton" style="height: 24px; width: 62px"></div>
          <div class="skeleton" style="height: 13px; width: 96px"></div>
        </div>
      </div>

      <TeacherErrorState
        v-else-if="error"
        compact
        :title="auditErrorTitle"
        :message="auditErrorText"
        :code="error.code"
        :request-id="error.requestId"
        tone="error"
      >
        <button
          v-if="error.code !== 'AUDIT_QUERY_RANGE_INVALID'"
          type="button"
          class="btn primary sm"
          @click="loadEvents(page)"
        >
          <RefreshCw />重新加载
        </button>
        <button type="button" class="btn outline sm" @click="resetFilters"><RotateCcw />重置筛选</button>
      </TeacherErrorState>

      <div v-else-if="!events.length" class="empty-state card audit-empty">
        <div class="empty-icon"><SearchX v-if="hasAppliedFilters" /><ScrollText v-else /></div>
        <h3>{{ hasAppliedFilters ? '没有符合筛选条件的审计事件' : '暂无课程审计事件' }}</h3>
        <p v-if="hasAppliedFilters">
          可放宽时间范围、清除关键词或更换动作 / 结果 / 操作者后重试。时间留空时默认查询近 7 天。
        </p>
        <p v-else>当课程发生资料上传、版本发布、撤回、成员移除、知识库调整等管理操作后，相关元数据事件会出现在这里。</p>
        <div class="empty-actions">
          <button v-if="hasAppliedFilters || hasDraftInput" type="button" class="btn primary" @click="resetFilters"><RotateCcw />重置筛选</button>
          <button v-else type="button" class="btn outline" @click="loadEvents()"><RefreshCw />刷新</button>
        </div>
      </div>

      <template v-else>
        <div class="table-wrap audit-table-wrap">
          <div class="table-scroll">
            <table class="data-table audit-table">
              <thead>
                <tr>
                  <th>发生时间</th>
                  <th>动作</th>
                  <th>对象</th>
                  <th>操作者</th>
                  <th>结果</th>
                  <th>请求号</th>
                  <th class="right">耗时</th>
                  <th class="right">详情</th>
                </tr>
              </thead>
              <tbody :class="{ 'is-loading': loading }">
                <template v-for="ev in events" :key="ev.id">
                  <tr
                    class="audit-row"
                    :class="{ expanded: expandedId === ev.id }"
                    @click="toggleExpanded(ev.id)"
                  >
                    <td>
                      <span class="audit-time">{{ formatFullDateTime(ev.occurredAt) }}</span>
                    </td>
                    <td>
                      <div class="action-cell">
                        <span class="action-dot" :class="`tone-${resultMeta(ev.result).tone}`" aria-hidden="true"></span>
                        <div class="action-copy">
                          <span class="cell-main">{{ actionLabel(ev.action) }}</span>
                          <span class="cell-sub mono">{{ ev.action }}</span>
                        </div>
                      </div>
                    </td>
                    <td>
                      <span class="cell-main small">{{ auditObjectTypeText(ev.objectType) }}</span>
                      <div class="cell-sub">
                        <span v-if="ev.objectId" class="mono" :title="ev.objectId">{{ shortId(ev.objectId, 8) }}</span>
                        <span v-else>—</span>
                      </div>
                    </td>
                    <td>
                      <span class="cell-main small">{{ actorRoleText(ev.actorRole) }}</span>
                      <div class="cell-sub mono" :title="ev.actorUserId || undefined">{{ ev.actorUserId ? shortId(ev.actorUserId, 8) : '—' }}</div>
                    </td>
                    <td>
                      <span class="badge" :class="`tone-${resultMeta(ev.result).tone}`">
                        <i class="dot"></i>{{ resultMeta(ev.result).label }}
                      </span>
                    </td>
                    <td>
                      <div class="request-cell">
                        <span class="mono request-short" :title="ev.requestId">{{ shortId(ev.requestId, 10) }}</span>
                        <button
                          type="button"
                          class="copy-mini"
                          :aria-label="`复制请求号 ${ev.requestId}`"
                          title="复制请求号"
                          @click.stop="copyValue(ev.requestId, `req-${ev.id}`, '请求号已复制')"
                        >
                          <Check v-if="copiedKey === `req-${ev.id}`" /><Copy v-else />
                        </button>
                      </div>
                    </td>
                    <td class="right">
                      <span class="duration-val">{{ formatDuration(ev.durationMs) }}</span>
                    </td>
                    <td class="right">
                      <button
                        type="button"
                        class="expand-btn"
                        :aria-expanded="expandedId === ev.id"
                        :aria-controls="detailRowId(ev.id)"
                        :aria-label="expandedId === ev.id ? '收起事件详情' : '展开事件详情'"
                        :title="expandedId === ev.id ? '收起详情' : '展开详情'"
                        @click.stop="toggleExpanded(ev.id)"
                      >
                        <ChevronUp v-if="expandedId === ev.id" /><ChevronDown v-else />
                      </button>
                    </td>
                  </tr>

                  <tr v-if="expandedId === ev.id" :id="detailRowId(ev.id)" class="audit-detail-row">
                    <td colspan="8">
                      <div class="audit-detail">
                        <div class="detail-head">
                          <div class="detail-title">
                            <span class="detail-icon"><ScrollText /></span>
                            <div>
                              <b>{{ actionLabel(ev.action) }}</b>
                              <span>{{ ev.action }} · {{ formatFullDateTime(ev.occurredAt) }} · {{ resultMeta(ev.result).label }}</span>
                            </div>
                          </div>
                          <span class="readonly-tag"><ShieldCheck />只读元数据</span>
                        </div>

                        <dl class="kv-grid">
                          <div>
                            <dt>事件 ID</dt>
                            <dd class="mono">{{ ev.id }}</dd>
                          </div>
                          <div>
                            <dt>发生时间（UTC）</dt>
                            <dd class="mono">{{ ev.occurredAt }}</dd>
                          </div>
                          <div>
                            <dt>请求号</dt>
                            <dd class="mono">
                              {{ ev.requestId }}
                              <button
                                type="button"
                                class="copy-mini inline"
                                aria-label="复制完整请求号"
                                title="复制请求号"
                                @click="copyValue(ev.requestId, `detail-req-${ev.id}`, '请求号已复制')"
                              >
                                <Check v-if="copiedKey === `detail-req-${ev.id}`" /><Copy v-else />
                              </button>
                            </dd>
                          </div>
                          <div>
                            <dt>操作者角色</dt>
                            <dd>{{ actorRoleText(ev.actorRole) }} <span class="muted">（{{ ev.actorRole || '—' }}）</span></dd>
                          </div>
                          <div>
                            <dt>操作者用户 ID</dt>
                            <dd class="mono">{{ ev.actorUserId || '—' }}</dd>
                          </div>
                          <div>
                            <dt>动作</dt>
                            <dd>{{ actionLabel(ev.action) }} <span class="muted">（{{ ev.action }}）</span></dd>
                          </div>
                          <div>
                            <dt>对象类型</dt>
                            <dd>{{ auditObjectTypeText(ev.objectType) }} <span class="muted">（{{ ev.objectType }}）</span></dd>
                          </div>
                          <div>
                            <dt>对象 ID</dt>
                            <dd class="mono">{{ ev.objectId || '—' }}</dd>
                          </div>
                          <div>
                            <dt>课程 ID</dt>
                            <dd class="mono">{{ ev.courseId || '—' }}</dd>
                          </div>
                          <div>
                            <dt>结果</dt>
                            <dd>
                              <span class="badge" :class="`tone-${resultMeta(ev.result).tone}`"><i class="dot"></i>{{ resultMeta(ev.result).label }}</span>
                              <span class="muted">（{{ ev.result }}）</span>
                            </dd>
                          </div>
                          <div>
                            <dt>错误类别</dt>
                            <dd class="mono">{{ ev.errorCategory || '—' }}</dd>
                          </div>
                          <div>
                            <dt>耗时</dt>
                            <dd>{{ formatDuration(ev.durationMs) }}</dd>
                          </div>
                          <div>
                            <dt>受众</dt>
                            <dd>{{ ev.audience === 'COURSE' ? '课程' : '平台' }}（{{ ev.audience }}）</dd>
                          </div>
                          <div>
                            <dt>写入时间</dt>
                            <dd>{{ formatFullDateTime(ev.createdAt) }} <span class="muted mono">· {{ ev.createdAt }}</span></dd>
                          </div>
                        </dl>

                        <div class="meta-block">
                          <div class="meta-head">
                            <h4><Braces />metadata（只读）</h4>
                            <button
                              type="button"
                              class="btn ghost sm"
                              @click="copyValue(prettyMetadata(ev.metadata), `meta-${ev.id}`, 'metadata 已复制')"
                            >
                              <Check v-if="copiedKey === `meta-${ev.id}`" /><Copy v-else />复制 JSON
                            </button>
                          </div>
                          <pre class="json-pre" tabindex="0" aria-label="事件 metadata JSON">{{ prettyMetadata(ev.metadata) }}</pre>
                          <p class="meta-note">
                            <ShieldCheck />
                            <span>metadata 仅包含白名单状态元数据（如状态前后值、版本号、warningCount、失败码等），不包含资料正文、问题、回答、引用、密码、令牌、临时密码或邀请码明文。</span>
                          </p>
                        </div>
                      </div>
                    </td>
                  </tr>
                </template>
              </tbody>
            </table>
          </div>
        </div>

        <TeacherPager
          :page="page"
          :page-size="PAGE_SIZE"
          :total="total"
          :total-pages="totalPages"
          :disabled="loading"
          @change="onPageChange"
        />
      </template>

      <p class="pane-footnote">
        <ShieldCheck />
        <span>本页仅可查询本课程 COURSE 受众的审计事件，不包含问答、会话、检索与平台账号事件；管理员拥有独立平台审计入口。审计事件只追加，不可修改或删除。</span>
      </p>
    </template>
  </div>
</template>

<style scoped lang="scss">
.teacher-audit {
  padding-bottom: 60px;
}
.course-error-wrap {
  width: min(100%, 780px);
  margin: 56px auto 0;
}
.page-skeleton { padding-top: 4px; }
.course-ribbon {
  display: flex;
  align-items: center;
  gap: 11px;
  margin-top: 16px;
  padding: 10px 13px;
  border-radius: 16px;
  border: 1px solid var(--line);
  background: linear-gradient(140deg, rgba(247, 246, 255, 0.9) 0%, rgba(255, 255, 255, 0.96) 65%);
  max-width: 760px;
}
.course-name-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  b { font-size: 15px; font-weight: 680; color: var(--ink-strong); }
}
.course-sub { display: block; margin-top: 2px; color: var(--muted); font-size: 11.5px; line-height: 1.6; }

/* Filter */
.filter-card {
  margin-top: 18px;
  padding: 14px 15px 12px;
  border-radius: 18px;
}
.filter-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 11px;
}
.filter-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13.5px;
  font-weight: 680;
  color: var(--ink-strong);
  svg { width: 15px; height: 15px; color: var(--accent); }
}
.filter-tip { font-size: 10.5px; color: var(--faint); line-height: 1.55; }
.filter-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px 12px;
  .field { gap: 4px; }
  .field > label { font-size: 11.5px; font-weight: 600; color: var(--ink); }
  .optional { font-size: 10px; font-weight: 450; color: var(--faint); margin-left: 3px; }
  .input,
  .select-native {
    min-height: 36px;
    font-size: 12.5px;
    padding: 6px 10px;
    border-radius: 10px;
  }
  .select-native { padding-right: 30px; }
}
.audit-custom-input { margin-top: 5px; }
.audit-date {
  font-variant-numeric: tabular-nums;
  font-family: var(--font-sans);
  &::-webkit-calendar-picker-indicator { opacity: 0.55; cursor: pointer; }
}
.input.is-invalid {
  border-color: var(--danger);
  box-shadow: 0 0 0 3px rgba(214, 76, 96, 0.09);
}
.range-error {
  margin-top: 9px;
  align-items: flex-start;
  > svg { flex-shrink: 0; margin-top: 2px; }
  span { font-size: 12px; line-height: 1.65; }
  svg { width: 15px; height: 15px; }
}
.filter-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  margin-top: 11px;
  padding-top: 10px;
  border-top: 1px solid var(--line-soft);
}
.filter-note {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  flex: 1;
  min-width: 240px;
  color: var(--muted);
  font-size: 11px;
  line-height: 1.6;
  svg { width: 13px; height: 13px; flex-shrink: 0; color: var(--accent); }
}
.filter-actions {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  flex-shrink: 0;
  .btn { min-height: 36px; font-size: 12.5px; }
}
.applied-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 11px;
  padding: 0 3px;
}
.applied-label { font-size: 11px; color: var(--muted); font-weight: 600; margin-right: 2px; }
.applied-chip {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--accent-soft);
  border: 1px solid var(--accent-line);
  color: var(--accent-strong);
  font-size: 10.5px;
  font-weight: 550;
  line-height: 1.55;
}
.applied-clear { font-size: 11px; margin-left: 2px; svg { width: 11px; height: 11px; } }
.list-summary {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px 14px;
  margin: 14px 2px 8px;
  color: var(--muted);
  font-size: 12px;
  b { color: var(--ink-strong); font-weight: 680; font-variant-numeric: tabular-nums; }
}
.list-sort {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--faint);
  font-size: 10.5px;
  svg { width: 12px; height: 12px; }
}
.summary-loading {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  margin-left: auto;
  color: var(--accent-strong);
  font-size: 11px;
  .spinner { width: 12px; height: 12px; border-width: 1.5px; }
}

/* Table */
.audit-skeleton { padding: 8px 16px; }
.skeleton-row {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 13px 0;
  border-bottom: 1px solid var(--line-soft);
  &:last-child { border-bottom: 0; }
}
.audit-table-wrap { overflow: hidden; }
.table-scroll { overflow-x: auto; }
.audit-table {
  min-width: 1030px !important;
  font-size: 12px;
  th {
    padding: 10px 12px;
    font-size: 10.5px;
    letter-spacing: 0.05em;
  }
  td { padding: 11px 12px; }
  tbody.is-loading { opacity: 0.58; }
  .right { text-align: right; }
}
.audit-row {
  cursor: pointer;
  transition: background 0.15s var(--ease);
  &:hover { background: #fbfbff; }
  &.expanded { background: #faf9ff; td { border-bottom-color: transparent; } }
}
.audit-time {
  font-size: 11.5px;
  color: var(--ink);
  font-weight: 550;
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}
.action-cell {
  display: flex;
  align-items: flex-start;
  gap: 7px;
}
.action-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex-shrink: 0;
  margin-top: 6px;
  background: var(--success);
  &.tone-danger { background: var(--danger); }
  &.tone-warning { background: var(--warning); }
  &.tone-neutral { background: var(--neutral); }
}
.action-copy { min-width: 0; display: flex; flex-direction: column; gap: 1px; }
.audit-table .cell-main {
  color: var(--ink-strong);
  font-weight: 630;
  font-size: 12.5px;
  line-height: 1.45;
}
.audit-table .cell-main.small { font-size: 12px; font-weight: 600; }
.audit-table .cell-sub {
  color: var(--muted);
  font-size: 10px;
  line-height: 1.5;
  margin-top: 1px;
  .mono { font-size: 9.5px; color: var(--faint); }
}
.audit-table .cell-sub.mono { font-size: 9.5px; }
.request-cell {
  display: inline-flex;
  align-items: center;
  gap: 1px;
}
.request-short {
  font-size: 10px;
  color: var(--muted);
  letter-spacing: 0.01em;
}
.copy-mini {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border-radius: 7px;
  color: var(--muted);
  flex-shrink: 0;
  transition: background 0.15s var(--ease), color 0.15s var(--ease);
  svg { width: 12px; height: 12px; }
  &:hover { background: var(--accent-soft); color: var(--accent); }
  &.inline { vertical-align: middle; margin-left: 2px; }
}
.duration-val {
  font-size: 11px;
  color: var(--muted);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.expand-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: 8px;
  color: var(--muted);
  background: var(--surface-2);
  border: 1px solid var(--line);
  transition: background 0.15s var(--ease), color 0.15s var(--ease), border-color 0.15s var(--ease);
  svg { width: 14px; height: 14px; }
  &:hover { background: var(--accent-soft); border-color: var(--accent-line); color: var(--accent-strong); }
}
.audit-detail-row {
  td {
    padding: 0 12px 12px !important;
    background: #faf9ff;
    border-bottom: 1px solid var(--line) !important;
  }
  &:hover { background: transparent; }
}
.audit-detail {
  padding: 13px 14px 12px;
  border-radius: 13px;
  border: 1px solid #e8e5f8;
  background: var(--surface);
  box-shadow: var(--shadow-xs);
}
.detail-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}
.detail-title {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  b { display: block; font-size: 13px; font-weight: 680; color: var(--ink-strong); }
  > div > span { display: block; margin-top: 1px; font-size: 10px; color: var(--muted); font-family: var(--font-mono); }
}
.detail-icon {
  width: 32px;
  height: 32px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  background: var(--accent-soft);
  color: var(--accent);
  svg { width: 16px; height: 16px; }
}
.readonly-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 8px;
  border-radius: 7px;
  background: var(--success-soft);
  border: 1px solid var(--success-line);
  color: var(--success);
  font-size: 10px;
  font-weight: 600;
  white-space: nowrap;
  svg { width: 11px; height: 11px; }
}
.kv-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px 14px;
  margin: 0;
  padding: 10px 11px;
  border-radius: 10px;
  background: var(--surface-2);
  border: 1px solid var(--line-soft);
  > div { min-width: 0; }
  dt { font-size: 9.5px; color: var(--faint); letter-spacing: 0.03em; margin-bottom: 2px; }
  dd {
    margin: 0;
    color: var(--ink);
    font-size: 11px;
    line-height: 1.6;
    overflow-wrap: anywhere;
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 4px;
    .mono { font-size: 10px; color: var(--ink); }
    .muted { color: var(--muted); font-size: 10px; }
  }
}
.meta-block {
  margin-top: 10px;
  padding: 10px 11px;
  border-radius: 10px;
  border: 1px solid var(--line);
  background: #fcfcff;
}
.meta-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
  h4 {
    display: flex;
    align-items: center;
    gap: 5px;
    font-size: 11.5px;
    font-weight: 660;
    color: var(--ink-strong);
    svg { width: 13px; height: 13px; color: var(--accent); }
  }
  .btn { min-height: 27px; font-size: 10.5px; padding: 3px 7px; }
}
.json-pre {
  margin: 0;
  padding: 10px 11px;
  border-radius: 9px;
  background: #f6f6fb;
  border: 1px solid var(--line-soft);
  color: #3d4160;
  font-size: 11px;
  line-height: 1.7;
  max-height: 260px;
  overflow: auto;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  user-select: text;
  &:focus-visible { outline: 3px solid rgba(101, 86, 234, 0.3); outline-offset: 2px; }
}
.meta-note {
  display: flex;
  align-items: flex-start;
  gap: 5px;
  margin-top: 7px;
  color: var(--faint);
  font-size: 10px;
  line-height: 1.65;
  svg { width: 11.5px; height: 11.5px; flex-shrink: 0; margin-top: 2px; color: var(--accent); }
}
.audit-empty { padding: 42px 24px; }
.pane-footnote {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin-top: 11px;
  padding: 0 3px;
  color: var(--faint);
  font-size: 11px;
  line-height: 1.7;
  svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 2px; color: var(--accent); }
}

@media (max-width: 1080px) {
  .filter-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .kv-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 620px) {
  .filter-grid { grid-template-columns: 1fr; }
  .kv-grid { grid-template-columns: 1fr; }
  .filter-foot { align-items: flex-start; flex-direction: column; }
  .filter-actions { width: 100%; justify-content: flex-end; }
}
</style>
