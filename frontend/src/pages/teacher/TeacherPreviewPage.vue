<script setup lang="ts">
import { computed, nextTick, ref, watch, type Component } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  AlertCircle,
  ArrowLeft,
  BadgeCheck,
  Ban,
  BookOpen,
  ChevronRight,
  CircleCheck,
  CircleAlert,
  CircleX,
  Clock3,
  Copy,
  Eye,
  FileText,
  FileType,
  Files,
  History,
  Layers,
  LibraryBig,
  LoaderCircle,
  LockKeyhole,
  MapPin,
  Presentation,
  RefreshCw,
  RotateCcw,
  ScanText,
  Send,
  ShieldCheck,
  TextCursorInput,
  TriangleAlert,
  X,
} from 'lucide-vue-next'
import { materialApi, newIdempotencyKey } from '@/api'
import type { BlockingReason, ChunkPreview, Page, PreviewResponse, VersionDetail, Warning } from '@/types'
import {
  failureCodeLabel,
  fileTypeLabel,
  formatBytes,
  formatFullDateTime,
  versionStatusMeta,
} from '@/utils/format'
import { useCoursesStore } from '@/stores/courses'
import TeacherErrorState from '@/components/teacher/TeacherErrorState.vue'
import TeacherFileIcon from '@/components/teacher/TeacherFileIcon.vue'
import TeacherPager from '@/components/teacher/TeacherPager.vue'
import { confirmListMessage, confirmTeacherAction } from '@/composables/useTeacherConfirm'
import { copyWithToast } from '@/composables/useTeacherClipboard'
import { failureStageText, warningLabel, warningLocation } from '@/composables/useTeacherFormat'
import {
  isMaterialConflict,
  isTransientError,
  teacherErrorHeading,
  teacherErrorInfo,
  teacherErrorText,
  type TeacherErrorInfo,
} from '@/composables/useTeacherRequest'
import { useTeacherIdempotency } from '@/composables/useTeacherIdempotency'
import { useTeacherPolling } from '@/composables/useTeacherPolling'

const route = useRoute()
const router = useRouter()
const courses = useCoursesStore()

const versionId = computed(() => (typeof route.params.versionId === 'string' ? route.params.versionId : ''))
const pageSize = 20

const preview = ref<PreviewResponse | null>(null)
const etag = ref('')
const page = ref(1)
const loading = ref(true)
const refreshing = ref(false)
const fatalError = ref<TeacherErrorInfo | null>(null)
const refreshError = ref<TeacherErrorInfo | null>(null)
const publishError = ref<TeacherErrorInfo | null>(null)
const acknowledged = ref(false)
const publishing = ref(false)
const retrying = ref(false)
const retryError = ref<TeacherErrorInfo | null>(null)
const lastLoadedAt = ref('')
const chunkSectionRef = ref<HTMLElement | null>(null)
const warnCardRef = ref<HTMLElement | null>(null)
const ackInputRef = ref<HTMLInputElement | null>(null)
const topRef = ref<HTMLElement | null>(null)
const idem = useTeacherIdempotency()
let seq = 0

const EMPTY_CHUNKS: Page<ChunkPreview> = { items: [], page: 1, pageSize, total: 0, totalPages: 0 }

const version = computed<VersionDetail | null>(() => preview.value?.version ?? null)
const material = computed(() => preview.value?.material ?? null)
const chunks = computed<Page<ChunkPreview>>(() => preview.value?.chunks ?? EMPTY_CHUNKS)
const warnings = computed<Warning[]>(() => preview.value?.warnings ?? [])
const blocking = computed<BlockingReason[]>(() => preview.value?.blockingReasons ?? [])
const hasWarnings = computed(() => warnings.value.length > 0)
const isPendingPublish = computed(() => version.value?.status === 'PENDING_PUBLISH')
const isProcessing = computed(() => version.value?.status === 'PENDING' || version.value?.status === 'PROCESSING')
const replacingEffective = computed(
  () => !!preview.value?.effectiveVersionId && preview.value.effectiveVersionId !== preview.value.version.id,
)
const showPublish = computed(() => !!preview.value && (preview.value.canPublish || isPendingPublish.value))

const currentCourseId = computed(() => preview.value?.version.courseId || courses.current?.id || '')
const workspacePath = computed(() =>
  currentCourseId.value ? `/teacher/courses/${currentCourseId.value}/materials?tab=materials` : '/courses',
)
const tasksPath = computed(() => (currentCourseId.value ? `/teacher/courses/${currentCourseId.value}/tasks` : '/courses'))

const publishDisabled = computed(() => {
  const p = preview.value
  if (!p || publishing.value) return true
  if (!etag.value || !p.canPublish || p.version.status !== 'PENDING_PUBLISH') return true
  if (hasWarnings.value && !acknowledged.value) return true
  return false
})

const publishHint = computed(() => {
  const p = preview.value
  if (!p) return ''
  if (publishing.value) return '正在发布，请稍候…'
  if (!etag.value) return '未获取到预览校验标识，请刷新预览后重试'
  if (p.version.status !== 'PENDING_PUBLISH') return '仅“待发布”状态的版本可以确认发布'
  if (!p.canPublish) return blocking.value[0]?.message || '当前不满足发布条件，请查看说明'
  if (hasWarnings.value && !acknowledged.value) return '请先勾选确认解析警告'
  return ''
})

const sideLead = computed(() => {
  const p = preview.value
  if (!p) return ''
  const s = p.version.status
  if (s === 'PENDING_PUBLISH') {
    if (p.canPublish) return p.warnings.length ? '请先逐项核对警告并勾选确认，然后发布该版本。' : '解析已完成且无警告；确认片段无误后即可发布。'
    return '当前版本尚不满足发布条件，请查看阻塞原因。'
  }
  if (s === 'PENDING' || s === 'PROCESSING') return '版本正在处理；完成后可在此确认发布。'
  if (s === 'FAILED') return '版本处理失败，暂不可发布；可在左侧查看原因并重试。'
  if (s === 'PUBLISHED') {
    return p.effectiveVersionId === p.version.id ? '该版本已发布并生效，无需再次发布。' : '该版本已发布，但不是当前生效版本。'
  }
  if (s === 'SUPERSEDED') return '该版本已被更新的生效版本替代，不能再发布。'
  if (s === 'CANCELLED') return '该版本已取消，不能再发布。'
  return ''
})

const lastLoadedLabel = computed(() => {
  if (!lastLoadedAt.value) return '—'
  const d = new Date(lastLoadedAt.value)
  if (Number.isNaN(d.getTime())) return '—'
  return d.toLocaleTimeString('zh-CN', { hour12: false })
})

const fatalView = computed<{ tone: 'disabled' | 'forbidden' | 'not-found' | 'network'; title: string; message: string }>(() => {
  const e = fatalError.value
  if (!e) return { tone: 'network', title: '预览加载失败', message: '暂时无法加载版本预览，请稍后重试。' }
  if (e.code === 'COURSE_DISABLED') {
    return { tone: 'disabled', title: '课程已停用', message: e.message || '课程停用期间无法预览与发布资料，请等待管理员恢复课程后再试。' }
  }
  if (e.status === 403 || e.code === 'FORBIDDEN') {
    return { tone: 'forbidden', title: '无权预览该版本', message: '仅本课程的授课教师可以查看版本预览并确认发布。' }
  }
  if (e.status === 404 || ['VERSION_NOT_FOUND', 'RESOURCE_NOT_FOUND', 'MATERIAL_NOT_FOUND'].includes(e.code)) {
    return {
      tone: 'not-found',
      title: '无法查看该版本',
      message:
        e.code === 'MATERIAL_NOT_FOUND'
          ? '所属资料已删除或不可访问。'
          : e.code === 'VERSION_NOT_FOUND'
            ? '该版本不存在或已被删除。'
            : '版本不存在、已被删除，或当前账号无权访问。',
    }
  }
  return { tone: 'network', title: '预览加载失败', message: e.message || '暂时无法加载版本预览，请稍后重试。' }
})

interface StatusNotice {
  tone: 'info' | 'success' | 'warning' | 'neutral'
  icon: Component
  title: string
  text: string
}

const statusNotice = computed<StatusNotice | null>(() => {
  const p = preview.value
  const v = p?.version
  if (!p || !v || v.status === 'PENDING_PUBLISH' || v.status === 'FAILED') return null
  if (v.status === 'PENDING') {
    return { tone: 'info', icon: Clock3, title: '版本已排队，等待处理', text: '解析与建索引尚未开始。处理完成后会进入待发布状态，本页会自动刷新。' }
  }
  if (v.status === 'PROCESSING') {
    return { tone: 'info', icon: LoaderCircle, title: '正在解析与建索引', text: '正在提取文本并构建检索索引，请稍候。本页每 2 秒自动刷新，完成后可核对片段并发布。' }
  }
  if (v.status === 'PUBLISHED') {
    const effective = p.effectiveVersionId === v.id
    return {
      tone: 'success',
      icon: CircleCheck,
      title: effective ? '当前生效版本已发布' : '该版本已发布（历史）',
      text: effective
        ? '新问题将使用该版本；上传并发布修订版后，本版本会转为“已替代”，旧回答仍保留原引用。'
        : '该版本已发布但已不是当前生效版本；新问题不会使用它，仅保留作历史引用核对。',
    }
  }
  if (v.status === 'SUPERSEDED') {
    return { tone: 'neutral', icon: History, title: '该版本已被替代', text: '已有更新的生效版本，新问题会使用当前生效版本；该版本仅保留用于历史回答的引用核对，不能再发布。' }
  }
  if (v.status === 'CANCELLED') {
    return { tone: 'warning', icon: Ban, title: '该版本已取消', text: '资料被撤回、删除或已有更新处理时，未发布版本会被取消。该版本不会进入检索；可返回资料工作台查看版本历史或上传新的修订版。' }
  }
  return null
})

const failedInfo = computed(() => {
  const v = version.value
  if (!v || v.status !== 'FAILED') return null
  return {
    code: v.failureCode || '',
    label: failureCodeLabel[v.failureCode || ''] || v.failureCode || '未知错误',
    stage: failureStageText(v.failureStage),
    retryable: v.retryable === true,
  }
})

const emptyChunksCopy = computed(() => {
  const s = version.value?.status
  if (s === 'PENDING' || s === 'PROCESSING') {
    return { title: '文本片段尚未生成', text: '正在解析文档，解析完成后片段会显示在这里；本页会自动刷新。' }
  }
  if (s === 'FAILED') return { title: '未能生成文本片段', text: '请查看上方的失败原因；可重试或返回工作台处理后重新上传。' }
  if (s === 'CANCELLED') return { title: '该版本已取消', text: '已取消的版本不会生成可展示的片段，也不会进入检索。' }
  return { title: '暂无可展示的文本片段', text: '该版本当前没有可展示的文本片段。' }
})

const publishErrorNote = computed(() => {
  const info = publishError.value
  if (!info) return ''
  if (info.code === 'STALE_PREVIEW') return '已重新获取最新预览与校验标识，勾选确认已清空。请重新核对片段与警告后再发布。'
  if (info.code === 'IDEMPOTENCY_IN_PROGRESS') return '上一次发布请求仍在处理中，请稍候几秒后再点“确认发布”；不会重复切换生效版本。'
  if (info.code === 'WARNINGS_NOT_ACKNOWLEDGED') return '勾选警告确认后，发布按钮才会启用。'
  if (isTransientError(info)) return '预览仍有效，确认勾选也会保留；可点击“确认发布”重试。本次提交沿用同一幂等键，若服务端已发布成功会直接返回结果。'
  if (['VERSION_STATE_CONFLICT', 'MATERIAL_STATE_CONFLICT', 'MATERIAL_WITHDRAWN'].includes(info.code)) {
    return '已重新读取最新版本状态；请根据上方状态说明决定是否继续。'
  }
  return ''
})

function previewSignature(p: PreviewResponse): string {
  const w = p.warnings.map((x) => `${x.code}:${x.locatorLabel || ''}:${x.affectedCount ?? ''}`).join('|')
  return `${p.version.id}|${p.version.status}|${p.previewRevision}|${p.material.status}|${p.canPublish}|${p.effectiveVersionId || '-'}|${w}`
}

function applyPreview(next: PreviewResponse, nextEtag: string): void {
  const previousSignature = preview.value ? previewSignature(preview.value) : ''
  const changed = !!previousSignature && (previousSignature !== previewSignature(next) || etag.value !== nextEtag)
  if (changed) {
    acknowledged.value = false
    if (publishError.value && ['WARNINGS_NOT_ACKNOWLEDGED', 'STALE_PREVIEW'].includes(publishError.value.code)) {
      publishError.value = null
    }
  }
  preview.value = next
  etag.value = nextEtag
  fatalError.value = null
  refreshError.value = null
  lastLoadedAt.value = new Date().toISOString()
}

async function loadPreview(options: { background?: boolean; page?: number } = {}): Promise<boolean> {
  const id = versionId.value
  if (!id) {
    fatalError.value = teacherErrorInfo(new Error('缺少版本标识，无法预览。'), '缺少版本标识，无法预览。')
    loading.value = false
    return false
  }
  const target = options.page ?? page.value
  const mine = ++seq
  if (!options.background) {
    if (!preview.value) loading.value = true
    else refreshing.value = true
    refreshError.value = null
  }
  try {
    const res = await materialApi.preview(id, target, pageSize)
    if (mine !== seq) return false
    if (res.preview.chunks.totalPages > 0 && target > res.preview.chunks.totalPages) {
      const corrected = await materialApi.preview(id, res.preview.chunks.totalPages, pageSize)
      if (mine !== seq) return false
      applyPreview(corrected.preview, corrected.etag)
      page.value = corrected.preview.chunks.page || corrected.preview.chunks.totalPages
      return true
    }
    applyPreview(res.preview, res.etag)
    page.value = res.preview.chunks.page || target
    return true
  } catch (e) {
    if (mine !== seq) return false
    const info = teacherErrorInfo(e, '预览加载失败，请稍后重试。')
    const fatal =
      info.status === 401 ||
      info.status === 403 ||
      info.status === 404 ||
      info.code === 'COURSE_DISABLED' ||
      info.code === 'VERSION_NOT_FOUND' ||
      info.code === 'MATERIAL_NOT_FOUND'
    if (fatal) {
      fatalError.value = info
      preview.value = null
      etag.value = ''
      acknowledged.value = false
      publishError.value = null
    } else {
      refreshError.value = info
      if (!preview.value) fatalError.value = info
    }
    return false
  } finally {
    if (mine === seq) {
      loading.value = false
      refreshing.value = false
    }
  }
}

const { autoStopped: pollStopped, polling: pollRunning, restart: restartPoll } = useTeacherPolling({
  active: () => !!preview.value && isProcessing.value && !publishing.value,
  task: async () => {
    await loadPreview({ background: true })
  },
  intervalMs: 2000,
  maxTicks: 30,
})

watch(
  versionId,
  (id) => {
    preview.value = null
    etag.value = ''
    page.value = 1
    loading.value = true
    refreshing.value = false
    fatalError.value = null
    refreshError.value = null
    publishError.value = null
    acknowledged.value = false
    retryError.value = null
    lastLoadedAt.value = ''
    idem.reset()
    if (id) void loadPreview()
    else loading.value = false
  },
  { immediate: true },
)

async function reloadInitial(): Promise<void> {
  fatalError.value = null
  preview.value = null
  loading.value = true
  await loadPreview()
}

async function manualRefresh(): Promise<void> {
  if (refreshing.value || loading.value || publishing.value) return
  await loadPreview()
  restartPoll()
}

async function changePage(next: number): Promise<void> {
  if (next === page.value || loading.value || refreshing.value || publishing.value) return
  const ok = await loadPreview({ page: next })
  if (ok) {
    await nextTick()
    chunkSectionRef.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }
}

function onAckChange(): void {
  if (acknowledged.value && publishError.value && ['WARNINGS_NOT_ACKNOWLEDGED', 'STALE_PREVIEW'].includes(publishError.value.code)) {
    publishError.value = null
  }
}

async function focusAck(): Promise<void> {
  await nextTick()
  warnCardRef.value?.scrollIntoView({ behavior: 'smooth', block: 'center' })
  ackInputRef.value?.focus({ preventScroll: true })
}

async function handlePublishError(info: TeacherErrorInfo): Promise<void> {
  if (info.code === 'STALE_PREVIEW') {
    acknowledged.value = false
    idem.reset()
    await loadPreview({ background: true })
    publishError.value = { ...info, message: '预览已过期，已为你刷新最新状态，请重新核对后发布。' }
    return
  }
  if (info.code === 'WARNINGS_NOT_ACKNOWLEDGED') {
    acknowledged.value = false
    publishError.value = { ...info, message: '请先勾选确认解析警告，再发布版本。' }
    await focusAck()
    return
  }
  if (['VERSION_STATE_CONFLICT', 'MATERIAL_STATE_CONFLICT', 'MATERIAL_WITHDRAWN'].includes(info.code)) {
    idem.reset()
    acknowledged.value = false
    await loadPreview({ background: true })
    publishError.value = info
    return
  }
  if (info.status === 403 || info.status === 404 || info.code === 'VERSION_NOT_FOUND' || info.code === 'MATERIAL_NOT_FOUND') {
    idem.reset()
    acknowledged.value = false
    await loadPreview({ background: true })
    if (!fatalError.value) publishError.value = info
    return
  }
  if (info.code === 'IDEMPOTENCY_KEY_REUSED') {
    idem.reset()
    publishError.value = info
    return
  }
  if (info.code === 'IDEMPOTENCY_IN_PROGRESS') {
    publishError.value = info
    return
  }
  if (info.status === 400 || info.code === 'VALIDATION_FAILED') {
    idem.reset()
    await loadPreview({ background: true })
    publishError.value = info
    return
  }
  // Network / timeout / 5xx: keep the ETag and the same idempotency key. Retrying is replay-safe.
  publishError.value = info
}

async function publishVersion(): Promise<void> {
  const p = preview.value
  if (!p || publishing.value) return
  if (p.version.status !== 'PENDING_PUBLISH') return
  if (!p.canPublish) {
    ElMessage.warning(blocking.value[0]?.message || '当前不满足发布条件，请刷新预览后重试。')
    return
  }
  if (!etag.value) {
    ElMessage.warning('未获取到预览校验标识，请刷新预览后再试。')
    return
  }
  if (p.warnings.length > 0 && !acknowledged.value) {
    publishError.value = {
      ...teacherErrorInfo(new Error('请先确认解析警告。'), '请先确认解析警告。'),
      code: 'WARNINGS_NOT_ACKNOWLEDGED',
      message: '请先勾选“我已核对解析结果与警告，确认剩余内容足以支持课程使用”，再发布版本。',
    }
    await focusAck()
    return
  }

  const versionNo = p.version.versionNo
  const replacing = replacingEffective.value
  const ok = await confirmTeacherAction({
    title: `确认发布 v${versionNo}？`,
    message: confirmListMessage(
      replacing ? `即将把《${p.material.title}》的生效版本切换为 v${versionNo}：` : `即将发布《${p.material.title}》v${versionNo}：`,
      replacing
        ? ['新问题与新回答将使用 v' + versionNo + '；', '当前生效版本将转为“已替代”，旧回答仍保留原版本引用，不会被改写；', '发布后可在资料工作台查看生效状态。']
        : ['发布后学生可检索该版本，并在问答中引用；', '这是该资料的首个生效版本；', '发布前请确认已核对全部文本片段与解析警告。'],
      '发布后如需调整内容，需要上传并发布新的修订版。',
    ),
    confirmText: '确认发布',
  })
  if (!ok) return

  publishing.value = true
  publishError.value = null
  const ack = p.warnings.length > 0 ? acknowledged.value : false
  const key = idem.forPayload(`${etag.value}|${ack}|${versionId.value}`)
  try {
    await materialApi.publish(versionId.value, etag.value, ack, key)
    idem.reset()
    ElMessage.success('发布成功，新问题将使用该版本')
    await router.push({ path: `/teacher/courses/${p.version.courseId}/materials`, query: { tab: 'materials' } })
  } catch (error) {
    // Never auto-retry a 409 with a new ETag: re-read the preview and let the teacher re-confirm.
    await handlePublishError(teacherErrorInfo(error, '发布没有成功，请稍后重试。'))
  } finally {
    publishing.value = false
  }
}

async function retryFailedVersion(): Promise<void> {
  const p = preview.value
  if (!p || retrying.value) return
  retrying.value = true
  retryError.value = null
  try {
    await materialApi.retry(p.version.id, newIdempotencyKey())
    ElMessage.success('已重新入队，正在重新解析与建索引')
    await router.push(`/teacher/courses/${p.version.courseId}/tasks`)
  } catch (e) {
    const info = teacherErrorInfo(e, '重试没有成功，请稍后重试。')
    retryError.value = info
    if (isMaterialConflict(info) || info.status === 404) await loadPreview({ background: true })
  } finally {
    retrying.value = false
  }
}

async function copyValue(value: string, label: string): Promise<void> {
  await copyWithToast(value, `${label}已复制`)
}
</script>

<template>
  <div ref="topRef" class="page-shell teacher-preview">
    <template v-if="loading && !preview">
      <div class="page-skeleton" aria-label="正在加载版本预览">
        <div class="skeleton" style="height: 13px; width: 130px"></div>
        <div class="skeleton" style="height: 34px; width: 250px; margin-top: 14px"></div>
        <div class="skeleton" style="height: 14px; width: min(100%, 520px); margin-top: 12px"></div>
        <div class="skeleton" style="height: 112px; width: 100%; margin-top: 22px; border-radius: 20px"></div>
        <div class="preview-layout" style="margin-top: 18px">
          <div>
            <div class="skeleton" style="height: 44px; width: 100%; border-radius: 12px"></div>
            <div class="skeleton" style="height: 142px; width: 100%; margin-top: 12px; border-radius: 16px"></div>
            <div class="skeleton" style="height: 142px; width: 100%; margin-top: 10px; border-radius: 16px"></div>
          </div>
          <div class="skeleton" style="height: 330px; width: 100%; border-radius: 20px"></div>
        </div>
      </div>
    </template>

    <div v-else-if="fatalError && !preview" class="fatal-wrap">
      <TeacherErrorState
        :title="fatalView.title"
        :message="fatalView.message"
        :code="fatalError.code"
        :request-id="fatalError.requestId"
        :tone="fatalView.tone"
      >
        <button v-if="fatalView.tone === 'network'" type="button" class="btn primary" @click="reloadInitial">
          <RefreshCw />重新加载
        </button>
        <RouterLink
          v-if="currentCourseId"
          class="btn"
          :class="fatalView.tone === 'network' ? 'outline' : 'primary'"
          :to="workspacePath"
        >
          <ArrowLeft />返回资料工作台
        </RouterLink>
        <RouterLink class="btn outline" to="/courses"><BookOpen />返回我的课程</RouterLink>
      </TeacherErrorState>
    </div>

    <template v-else-if="preview && version && material">
      <header class="page-head">
        <div class="page-head-main">
          <div class="eyebrow"><Eye />VERSION PREVIEW</div>
          <h1 class="page-title">预览与发布</h1>
          <p class="page-sub">
            核对提取文本、定位与解析警告。确认发布后，新问题将使用该版本；旧回答仍保留原版本引用，不会被改写。
          </p>
        </div>
        <div class="page-actions">
          <button
            type="button"
            class="btn outline"
            :disabled="refreshing || loading || publishing"
            @click="manualRefresh"
          >
            <RefreshCw :class="{ spin: refreshing }" />{{ refreshing ? '刷新中…' : '刷新预览' }}
          </button>
          <RouterLink class="btn outline" :to="workspacePath"><ArrowLeft />返回资料工作台</RouterLink>
          <button
            v-if="showPublish"
            type="button"
            class="btn primary"
            :disabled="publishDisabled"
            :title="publishHint || '确认发布该版本'"
            @click="publishVersion"
          >
            <LoaderCircle v-if="publishing" class="spin" />
            <Send v-else />
            {{ publishing ? '正在发布…' : '确认发布' }}
          </button>
        </div>
      </header>

      <!-- Material / version hero -->
      <section class="preview-hero card">
        <div class="hero-main">
          <TeacherFileIcon :type="version.fileType" size="lg" />
          <div class="hero-copy">
            <div class="hero-badges">
              <span class="badge tone-violet lg">v{{ version.versionNo }}</span>
              <span class="badge lg" :class="`tone-${versionStatusMeta[version.status]?.tone || 'neutral'}`">
                <i class="dot"></i>{{ versionStatusMeta[version.status]?.label || version.status }}
              </span>
              <span v-if="version.isEffective" class="badge tone-violet lg"><BadgeCheck />当前生效</span>
              <span v-if="material.status === 'WITHDRAWN'" class="badge tone-warning lg">资料已撤回</span>
              <span v-if="warnings.length" class="badge tone-warning lg"><TriangleAlert />{{ warnings.length }} 项解析警告</span>
            </div>
            <h2 class="hero-title" :title="material.title">{{ material.title }}</h2>
            <div class="hero-meta">
              <span><LibraryBig />{{ material.kbName }}</span>
              <span><FileText />{{ version.originalFilename || '未记录文件名' }}</span>
              <span><FileType />{{ fileTypeLabel[version.fileType] || version.fileType }}</span>
              <span><Layers />{{ formatBytes(version.sizeBytes) }}</span>
              <span v-if="version.pageCount"><Files />{{ version.pageCount }} 页</span>
              <span v-else-if="version.slideCount"><Presentation />{{ version.slideCount }} 张幻灯片</span>
              <span><TextCursorInput />提取 {{ version.extractedCharCount?.toLocaleString?.('zh-CN') ?? '—' }} 字</span>
              <span><Layers />{{ version.chunkCount }} 个片段</span>
            </div>
            <div class="hero-meta secondary">
              <span><Clock3 />上传于 {{ formatFullDateTime(version.createdAt) }}</span>
              <span v-if="version.publishedAt"><BadgeCheck />发布于 {{ formatFullDateTime(version.publishedAt) }}</span>
              <span v-if="version.isEffective || preview.effectiveVersionId === version.id"><BadgeCheck />当前生效版本</span>
              <span v-else-if="preview.effectiveVersionId"><History />已有其他生效版本</span>
              <span v-else><CircleAlert />尚无生效版本</span>
            </div>
          </div>
        </div>
      </section>

      <div v-if="material.status === 'WITHDRAWN'" class="alert warning withdrawn-alert" role="status">
        <TriangleAlert />
        <div class="alert-body">
          <div class="alert-title">该资料已撤回，学生端不可见</div>
          <p>撤回状态下不能发布版本。请返回资料工作台恢复资料，原生效版本重新可见后再核对是否需要发布新版本。</p>
        </div>
        <RouterLink class="btn outline sm" :to="workspacePath"><ArrowLeft />返回资料工作台</RouterLink>
      </div>

      <div class="preview-layout">
        <!-- Main column -->
        <div class="preview-main">
          <div v-if="statusNotice" class="status-banner" :class="`tone-${statusNotice.tone}`" role="status">
            <span class="status-icon" aria-hidden="true">
              <component :is="statusNotice.icon" :class="{ spin: version.status === 'PROCESSING' }" />
            </span>
            <div class="grow">
              <b>{{ statusNotice.title }}</b>
              <p>{{ statusNotice.text }}</p>
              <p v-if="isProcessing" class="poll-line">
                <template v-if="pollRunning"><LoaderCircle class="spin" />正在自动刷新进度（每 2 秒）…</template>
                <template v-else-if="pollStopped">自动刷新已暂停（已达上限），点击“刷新预览”继续查看。</template>
                <template v-else>页面可见时会自动刷新进度。</template>
              </p>
            </div>
          </div>

          <div v-if="failedInfo" class="failure-card">
            <div class="failure-head">
              <span class="failure-ico" aria-hidden="true"><CircleX /></span>
              <div class="grow">
                <h3>版本处理失败</h3>
                <p class="failure-code">
                  <b>{{ failedInfo.label }}</b>
                  <span v-if="failedInfo.code" class="mono">{{ failedInfo.code }}</span>
                </p>
              </div>
              <span class="badge" :class="failedInfo.retryable ? 'tone-warning' : 'tone-danger'">
                {{ failedInfo.retryable ? '可重试' : '不可重试' }}
              </span>
            </div>
            <div class="failure-meta">
              <span><b>失败阶段</b>{{ failedInfo.stage }}</span>
              <span><b>处理结果</b>未生成可发布版本，当前生效版本不受影响</span>
            </div>
            <p class="failure-hint">
              {{
                failedInfo.retryable
                  ? '该失败通常由临时的处理或索引问题导致，可重试当前版本。仅当此版本仍是资料最新版本且没有其他活动任务时，服务端才会接受重试。'
                  : '该失败与文件内容有关，重试不会成功。请返回资料工作台删除该失败版本，并上传修正后的文件。'
              }}
            </p>
            <div class="failure-actions">
              <button v-if="failedInfo.retryable" type="button" class="btn primary" :disabled="retrying" @click="retryFailedVersion">
                <LoaderCircle v-if="retrying" class="spin" /><RotateCcw v-else />{{ retrying ? '正在重新入队…' : '重试当前版本' }}
              </button>
              <RouterLink v-if="!failedInfo.retryable" class="btn primary" :to="workspacePath">
                <ArrowLeft />返回资料工作台
              </RouterLink>
              <button type="button" class="btn outline" :disabled="refreshing" @click="manualRefresh">
                <RefreshCw :class="{ spin: refreshing }" />刷新状态
              </button>
            </div>
            <div v-if="retryError" class="form-error retry-error" role="alert">
              <AlertCircle />
              <div class="grow">
                <b>{{ teacherErrorHeading(retryError, '重试没有成功') }}</b>
                <p>{{ teacherErrorText(retryError) }}</p>
                <span v-if="retryError.requestId" class="req-line">
                  <span class="faint">请求号</span><span class="mono request-id">{{ retryError.requestId }}</span>
                </span>
              </div>
            </div>
          </div>

          <section ref="chunkSectionRef" class="chunks-section">
            <div class="chunks-head">
              <div class="grow">
                <h2>
                  提取文本片段
                  <span v-if="chunks.total > 0" class="count-pill">{{ chunks.total }}</span>
                </h2>
                <p class="chunks-sub">
                  <span class="view-chip"><ScanText />文本定位视图</span>
                  仅展示可提取的文本与定位，保留原始换行，不解释 Markdown/HTML；不提供原文件下载或原版面渲染。
                </p>
              </div>
              <span v-if="refreshing" class="chunks-sync"><LoaderCircle class="spin" />正在更新片段…</span>
            </div>

            <div v-if="chunks.items.length" class="chunk-list">
              <article v-for="chunk in chunks.items" :key="chunk.chunkId" class="chunk-card card">
                <header class="chunk-head">
                  <span class="chunk-no">#{{ chunk.chunkNo }}</span>
                  <span class="locator-chip"><MapPin />{{ chunk.locatorLabel || '文本定位' }}</span>
                  <span class="tag"><TextCursorInput />{{ chunk.charCount }} 字</span>
                  <span class="grow"></span>
                  <button
                    type="button"
                    class="copy-chunk"
                    title="复制片段 ID"
                    aria-label="复制片段 ID"
                    @click="copyValue(chunk.chunkId, '片段 ID')"
                  >
                    <Copy />
                  </button>
                </header>
                <div v-if="chunk.headingPath?.length" class="heading-path">
                  <template v-for="(part, i) in chunk.headingPath" :key="`${part}-${i}`">
                    <ChevronRight v-if="i > 0" aria-hidden="true" />
                    <span>{{ part }}</span>
                  </template>
                </div>
                <pre class="chunk-text">{{ chunk.text }}</pre>
              </article>
            </div>

            <div v-else class="empty-state card chunk-empty">
              <div class="empty-icon"><ScanText v-if="isPendingPublish || version.status === 'PUBLISHED' || version.status === 'SUPERSEDED'" /><LoaderCircle v-else-if="isProcessing" class="spin" /><CircleAlert v-else /></div>
              <h3>{{ emptyChunksCopy.title }}</h3>
              <p>{{ emptyChunksCopy.text }}</p>
            </div>

            <TeacherPager
              v-if="chunks.total > 0"
              :page="chunks.page"
              :page-size="chunks.pageSize"
              :total="chunks.total"
              :total-pages="chunks.totalPages"
              :disabled="refreshing || publishing || loading"
              unit="个片段"
              @change="changePage"
            />
          </section>
        </div>

        <!-- Sticky publish-check sidebar -->
        <aside class="publish-side" aria-label="发布确认">
          <section class="publish-card card">
            <div class="side-head">
              <div>
                <span class="side-eyebrow">PUBLISH CHECK</span>
                <h3>发布确认</h3>
              </div>
              <span class="badge" :class="`tone-${versionStatusMeta[version.status]?.tone || 'neutral'}`">
                <i class="dot"></i>{{ versionStatusMeta[version.status]?.label || version.status }}
              </span>
            </div>
            <p class="side-lead">{{ sideLead }}</p>

            <div class="effective-box">
              <div>
                <span>当前生效版本</span>
                <b v-if="preview.effectiveVersionId === version.id">v{{ version.versionNo }}（本版本）</b>
                <b v-else-if="preview.effectiveVersionId">已有其他生效版本</b>
                <b v-else>暂无</b>
              </div>
              <div v-if="replacingEffective">
                <span>发布影响</span>
                <b>将替换当前生效版本</b>
              </div>
              <div v-else-if="!preview.effectiveVersionId && isPendingPublish">
                <span>发布影响</span>
                <b>将成为首个生效版本</b>
              </div>
              <div v-else-if="preview.effectiveVersionId === version.id">
                <span>发布影响</span>
                <b>已生效，无需再次发布</b>
              </div>
            </div>

            <!-- Warnings -->
            <div v-if="hasWarnings" ref="warnCardRef" class="warn-box">
              <div class="warn-head">
                <TriangleAlert />
                <b>解析警告 · {{ warnings.length }} 项</b>
              </div>
              <p class="warn-intro">以下内容可能未被完整提取。请对照左侧片段核对，确认剩余内容足以支持课程使用。</p>
              <ul class="warn-list">
                <li v-for="(w, i) in warnings" :key="`${w.code}-${i}`">
                  <div class="warn-line">
                    <span class="warn-idx">{{ i + 1 }}</span>
                    <div class="warn-title">
                      <b>{{ warningLabel(w.code) }}</b>
                      <span class="mono warn-code">{{ w.code }}</span>
                    </div>
                  </div>
                  <p v-if="w.message" class="warn-msg">{{ w.message }}</p>
                  <div v-if="warningLocation(w) || w.affectedCount != null" class="warn-meta">
                    <span v-if="warningLocation(w)"><MapPin />{{ warningLocation(w) }}</span>
                    <span v-if="w.affectedCount != null">影响 {{ w.affectedCount }} 处</span>
                  </div>
                </li>
              </ul>
              <label
                v-if="version.status === 'PENDING_PUBLISH'"
                class="ack-line"
                :class="{ disabled: !preview.canPublish || publishing }"
              >
                <input
                  ref="ackInputRef"
                  v-model="acknowledged"
                  type="checkbox"
                  :disabled="!preview.canPublish || publishing"
                  @change="onAckChange"
                />
                <span>我已核对解析结果与警告，确认剩余内容足以支持课程使用</span>
              </label>
              <p v-else class="warn-foot">该版本当前不是“待发布”状态，警告仅供核对，无需勾选确认。</p>
            </div>

            <div v-else-if="isPendingPublish && preview.canPublish" class="ready-box">
              <CircleCheck />
              <div>
                <b>未发现需要确认的解析警告</b>
                <p>请仍核对左侧文本与定位；确认无误后即可发布。</p>
              </div>
            </div>

            <!-- Blocking reasons -->
            <div v-if="blocking.length" class="block-box">
              <div class="block-head"><CircleX /><b>当前不能发布</b></div>
              <ul class="block-list">
                <li v-for="(reason, i) in blocking" :key="`${reason.code}-${i}`">
                  <p>{{ reason.message }}</p>
                  <span v-if="reason.code" class="mono block-code">{{ reason.code }}</span>
                </li>
              </ul>
              <p class="block-hint">请根据提示处理后再刷新预览。</p>
            </div>
            <p v-else-if="isPendingPublish && !preview.canPublish" class="block-hint plain">
              当前未满足发布条件；请刷新预览或检查版本状态后再试。
            </p>

            <!-- Publish error -->
            <div v-if="publishError" class="publish-error" role="alert">
              <AlertCircle />
              <div class="grow">
                <b>{{ teacherErrorHeading(publishError, '发布没有成功') }}</b>
                <p>{{ teacherErrorText(publishError) }}</p>
                <p v-if="publishErrorNote" class="publish-error-note">{{ publishErrorNote }}</p>
                <span v-if="publishError.requestId" class="req-line">
                  <span class="faint">请求号</span><span class="mono request-id">{{ publishError.requestId }}</span>
                </span>
              </div>
              <button type="button" class="icon-btn" aria-label="关闭发布错误提示" @click="publishError = null"><X /></button>
            </div>

            <!-- Refresh error (non-fatal) -->
            <div v-if="refreshError" class="refresh-error" role="alert">
              <AlertCircle />
              <div class="grow">
                <b>刷新预览没有成功，当前显示的是上次结果</b>
                <p>{{ teacherErrorText(refreshError) }}</p>
                <span v-if="refreshError.requestId" class="req-line">
                  <span class="faint">请求号</span><span class="mono request-id">{{ refreshError.requestId }}</span>
                </span>
              </div>
              <button type="button" class="btn outline sm" :disabled="refreshing" @click="manualRefresh"><RefreshCw />重试</button>
            </div>

            <!-- Publish action -->
            <div v-if="showPublish" class="side-action">
              <button
                type="button"
                class="btn primary lg block"
                :disabled="publishDisabled"
                :title="publishHint || '确认发布该版本'"
                @click="publishVersion"
              >
                <LoaderCircle v-if="publishing" class="spin" /><Send v-else />
                {{ publishing ? '正在发布…' : '确认发布' }}
              </button>
              <p v-if="publishHint" class="disable-hint"><LockKeyhole />{{ publishHint }}</p>
              <p v-else class="disable-hint ok"><ShieldCheck />发布时使用当前预览的校验标识；状态变化后需重新核对。</p>
            </div>
            <RouterLink v-else class="btn outline block" :to="workspacePath"><ArrowLeft />返回资料工作台</RouterLink>

            <p class="sync-line">
              <Clock3 />状态同步于 {{ lastLoadedLabel }}
              <span v-if="pollRunning"> · 自动刷新中</span>
              <span v-else-if="pollStopped && isProcessing"> · 自动刷新已暂停</span>
            </p>
          </section>
          <p class="side-note">
            <ShieldCheck />
            <span>预览本身不会发布内容：必须由你确认警告、核对片段并点击发布。发布操作是原子切换，失败时旧版继续生效。</span>
          </p>
        </aside>
      </div>
    </template>
  </div>
</template>

<style scoped lang="scss">
.teacher-preview {
  padding-bottom: 60px;
}
.fatal-wrap {
  width: min(100%, 780px);
  margin: 56px auto 0;
}
.page-skeleton {
  padding-top: 4px;
}
.preview-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 342px;
  align-items: start;
  gap: 18px;
}

/* Hero */
.preview-hero {
  position: relative;
  padding: 18px 20px;
  border-radius: 20px;
  overflow: hidden;
  background:
    radial-gradient(ellipse 55% 130% at 100% 0%, rgba(239, 237, 255, 0.9), transparent 70%),
    var(--surface);
}
.hero-main {
  display: flex;
  align-items: flex-start;
  gap: 14px;
}
.hero-copy {
  flex: 1;
  min-width: 0;
}
.hero-badges {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  margin-bottom: 6px;
}
.hero-title {
  font-size: 23px;
  font-weight: 720;
  letter-spacing: -0.025em;
  color: var(--ink-strong);
  line-height: 1.35;
  overflow-wrap: anywhere;
}
.hero-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 13px;
  margin-top: 8px;
  color: var(--muted);
  font-size: 12px;
  line-height: 1.6;
  > span {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    min-width: 0;
    overflow-wrap: anywhere;
  }
  svg { width: 13px; height: 13px; color: var(--faint); flex-shrink: 0; }
  &.secondary { margin-top: 5px; font-size: 11px; color: var(--faint); }
}
.withdrawn-alert {
  margin-top: 12px;
  align-items: flex-start;
  > svg { flex-shrink: 0; }
  .alert-title { font-size: 13px; }
  p { font-size: 12.5px; line-height: 1.7; margin-top: 1px; }
  .btn { flex-shrink: 0; }
}

/* Main column */
.preview-main {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
}
.status-banner {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 13px 14px;
  border-radius: 15px;
  border: 1px solid var(--info-line);
  background: var(--info-soft);
  color: #2f5fbe;
  font-size: 12.5px;
  line-height: 1.65;
  .status-icon {
    width: 34px;
    height: 34px;
    border-radius: 10px;
    display: grid;
    place-items: center;
    flex-shrink: 0;
    background: rgba(255, 255, 255, 0.7);
    border: 1px solid rgba(255, 255, 255, 0.8);
    svg { width: 18px; height: 18px; }
  }
  b { display: block; font-size: 13px; font-weight: 680; }
  p { margin-top: 2px; }
  &.tone-success { background: var(--success-soft); border-color: var(--success-line); color: #0a7d62; }
  &.tone-warning { background: var(--warning-soft); border-color: var(--warning-line); color: #94600e; }
  &.tone-neutral { background: var(--surface-2); border-color: var(--line); color: var(--muted); }
}
.poll-line {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  margin-top: 5px !important;
  font-size: 11px;
  color: var(--muted);
  svg { width: 12px; height: 12px; }
}

.failure-card {
  padding: 14px 15px;
  border-radius: 16px;
  border: 1px solid var(--danger-line);
  background: linear-gradient(140deg, #fffafa 0%, #fff5f6 100%);
}
.failure-head {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  h3 { font-size: 15.5px; font-weight: 690; color: #8f3445; }
}
.failure-ico {
  width: 38px;
  height: 38px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  background: #fff;
  border: 1px solid var(--danger-line);
  color: var(--danger);
  svg { width: 20px; height: 20px; }
}
.failure-code {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 3px;
  font-size: 12px;
  color: #963e50;
  b { font-weight: 650; }
  .mono {
    font-size: 9.5px;
    padding: 1px 5px;
    border-radius: 5px;
    background: rgba(255, 255, 255, 0.7);
    color: #ab5b69;
  }
}
.failure-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 16px;
  margin-top: 10px;
  padding: 8px 10px;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.62);
  border: 1px solid rgba(246, 200, 207, 0.7);
  color: #8d4b58;
  font-size: 11.5px;
  span { display: inline-flex; align-items: center; gap: 5px; }
  b { font-weight: 600; color: #7c3b49; }
}
.failure-hint {
  margin-top: 8px;
  font-size: 12px;
  line-height: 1.7;
  color: #985160;
}
.failure-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  margin-top: 11px;
}
.retry-error {
  margin-top: 10px;
  align-items: flex-start;
  > svg { flex-shrink: 0; margin-top: 2px; }
  b { display: block; font-size: 12.5px; }
  p { font-size: 12px; line-height: 1.65; margin-top: 1px; }
  .req-line { display: inline-flex; align-items: center; gap: 4px; font-size: 10.5px; margin-top: 4px; }
}

/* Chunks */
.chunks-section {
  scroll-margin-top: 16px;
}
.chunks-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 10px;
  padding: 0 2px;
  h2 {
    display: flex;
    align-items: center;
    gap: 7px;
    font-size: 18px;
    font-weight: 700;
    letter-spacing: -0.015em;
    color: var(--ink-strong);
  }
}
.count-pill {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 24px;
  height: 21px;
  padding: 0 7px;
  border-radius: 999px;
  background: var(--accent-soft);
  border: 1px solid var(--accent-line);
  color: var(--accent-strong);
  font-size: 11px;
  font-weight: 680;
  font-variant-numeric: tabular-nums;
}
.chunks-sub {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px 7px;
  margin-top: 5px;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.7;
}
.view-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 7px;
  border-radius: 7px;
  background: var(--accent-soft);
  color: var(--accent-strong);
  font-size: 10.5px;
  font-weight: 650;
  white-space: nowrap;
  svg { width: 12px; height: 12px; }
}
.chunks-sync {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 11px;
  color: var(--accent-strong);
  svg { width: 12px; height: 12px; }
}
.chunk-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.chunk-card {
  padding: 14px 16px 16px;
  border-radius: 17px;
  transition: border-color 0.18s var(--ease), box-shadow 0.18s var(--ease);
  &:hover { border-color: var(--accent-line); box-shadow: var(--shadow-sm); }
}
.chunk-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px 7px;
}
.chunk-no {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 34px;
  height: 24px;
  padding: 0 8px;
  border-radius: 8px;
  background: var(--accent);
  color: #fff;
  font-family: var(--font-mono);
  font-size: 11.5px;
  font-weight: 650;
  letter-spacing: 0.01em;
}
.locator-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 8px;
  border-radius: 7px;
  background: var(--surface-2);
  border: 1px solid var(--line);
  color: var(--ink);
  font-size: 11px;
  font-weight: 550;
  line-height: 1.45;
  overflow-wrap: anywhere;
  svg { width: 12px; height: 12px; color: var(--accent); flex-shrink: 0; }
}
.chunk-head .tag { background: transparent; border: 1px solid var(--line-soft); padding: 3px 7px; svg { width: 11px; height: 11px; } }
.copy-chunk {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  border-radius: 7px;
  color: var(--faint);
  transition: background 0.15s var(--ease), color 0.15s var(--ease);
  svg { width: 13px; height: 13px; }
  &:hover { background: var(--accent-soft); color: var(--accent); }
}
.heading-path {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 2px;
  margin-top: 8px;
  color: var(--muted);
  font-size: 11px;
  line-height: 1.55;
  svg { width: 11px; height: 11px; color: var(--faint); flex-shrink: 0; }
}
.chunk-text {
  margin: 10px 0 0;
  padding: 11px 12px;
  border-radius: 11px;
  background: #fbfbfe;
  border: 1px solid var(--line-soft);
  color: var(--ink);
  font-family: var(--font-sans);
  font-size: 13.5px;
  line-height: 1.95;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  word-break: break-word;
  max-height: none;
}
.chunk-empty {
  padding: 38px 24px;
  .empty-icon .spin { animation: spin 0.8s linear infinite; }
}

/* Sidebar */
.publish-side {
  position: sticky;
  top: 16px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
  max-height: calc(100dvh - var(--header-h) - 32px);
  overflow-y: auto;
  padding: 1px 2px 2px;
  scrollbar-width: thin;
}
.publish-card {
  padding: 16px 16px 13px;
  border-radius: 19px;
  border-color: #e7e4f7;
  box-shadow: 0 10px 32px rgba(42, 36, 95, 0.06);
}
.side-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
  h3 { font-size: 16.5px; font-weight: 700; color: var(--ink-strong); letter-spacing: -0.012em; margin-top: 1px; }
}
.side-eyebrow {
  display: block;
  font-size: 9.5px;
  font-weight: 700;
  letter-spacing: 0.12em;
  color: var(--accent);
}
.side-lead {
  margin-top: 7px;
  color: var(--muted);
  font-size: 12px;
  line-height: 1.7;
}
.effective-box {
  display: flex;
  flex-direction: column;
  gap: 5px;
  margin-top: 11px;
  padding: 9px 10px;
  border-radius: 11px;
  background: var(--surface-2);
  border: 1px solid var(--line-soft);
  > div { display: flex; align-items: baseline; justify-content: space-between; gap: 8px; }
  span { font-size: 10.5px; color: var(--muted); flex-shrink: 0; }
  b { font-size: 11.5px; color: var(--ink); font-weight: 650; text-align: right; }
}
.warn-box {
  margin-top: 11px;
  padding: 11px 11px 12px;
  border-radius: 13px;
  background: linear-gradient(145deg, #fff9ee 0%, #fffdf9 100%);
  border: 1px solid var(--warning-line);
  scroll-margin: 90px;
}
.warn-head {
  display: flex;
  align-items: center;
  gap: 6px;
  color: #8f5c10;
  font-size: 12.5px;
  svg { width: 15px; height: 15px; flex-shrink: 0; }
  b { font-weight: 680; }
}
.warn-intro {
  margin-top: 5px;
  color: #956b28;
  font-size: 11px;
  line-height: 1.65;
}
.warn-list {
  display: flex;
  flex-direction: column;
  gap: 7px;
  margin-top: 8px;
  max-height: 236px;
  overflow-y: auto;
  padding-right: 2px;
  li {
    padding: 7px 8px;
    border-radius: 9px;
    background: rgba(255, 255, 255, 0.66);
    border: 1px solid rgba(244, 223, 184, 0.8);
  }
}
.warn-line {
  display: flex;
  align-items: flex-start;
  gap: 6px;
}
.warn-idx {
  width: 17px;
  height: 17px;
  border-radius: 6px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  background: var(--warning-soft);
  color: var(--warning);
  font-size: 9.5px;
  font-weight: 700;
  margin-top: 1px;
}
.warn-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 6px;
  min-width: 0;
  b { font-size: 11.5px; font-weight: 650; color: #7f4f0c; line-height: 1.5; }
}
.warn-code {
  font-size: 8.5px;
  color: #a37b41;
  background: rgba(255, 255, 255, 0.7);
  border-radius: 4px;
  padding: 0 4px;
  letter-spacing: 0.01em;
}
.warn-msg {
  margin-top: 3px;
  padding-left: 23px;
  color: #8e692f;
  font-size: 11px;
  line-height: 1.65;
  overflow-wrap: anywhere;
}
.warn-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 3px 8px;
  margin-top: 3px;
  padding-left: 23px;
  color: #9c7a45;
  font-size: 10px;
  span { display: inline-flex; align-items: center; gap: 3px; }
  svg { width: 10.5px; height: 10.5px; }
}
.ack-line {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin-top: 10px;
  padding: 9px 10px;
  border-radius: 10px;
  background: #fff;
  border: 1px solid var(--warning-line);
  cursor: pointer;
  font-size: 11.5px;
  line-height: 1.65;
  color: #6f4a12;
  font-weight: 550;
  input {
    width: 16px;
    height: 16px;
    margin-top: 1px;
    accent-color: #b97512;
    flex-shrink: 0;
    cursor: pointer;
  }
  &.disabled { opacity: 0.58; cursor: not-allowed; input { cursor: not-allowed; } }
}
.warn-foot {
  margin-top: 9px;
  color: #9c7a45;
  font-size: 10.5px;
  line-height: 1.6;
}
.ready-box {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin-top: 11px;
  padding: 10px 11px;
  border-radius: 12px;
  background: var(--success-soft);
  border: 1px solid var(--success-line);
  color: #0a7d62;
  > svg { width: 18px; height: 18px; flex-shrink: 0; margin-top: 1px; }
  b { display: block; font-size: 12px; font-weight: 680; }
  p { margin-top: 1px; font-size: 11px; line-height: 1.6; color: #2e8873; }
}
.block-box {
  margin-top: 11px;
  padding: 10px 11px;
  border-radius: 12px;
  background: var(--danger-soft);
  border: 1px solid var(--danger-line);
  color: #993b4c;
  .block-head { display: flex; align-items: center; gap: 6px; svg { width: 15px; height: 15px; } b { font-size: 12px; font-weight: 680; } }
}
.block-list {
  display: flex;
  flex-direction: column;
  gap: 5px;
  margin-top: 6px;
  li {
    padding: 6px 8px;
    border-radius: 8px;
    background: rgba(255, 255, 255, 0.64);
    p { font-size: 11.5px; line-height: 1.6; overflow-wrap: anywhere; }
  }
}
.block-code { display: inline-block; margin-top: 2px; font-size: 8.5px; color: #ad6471; }
.block-hint {
  margin-top: 6px;
  font-size: 10.5px;
  color: #a05a66;
  line-height: 1.55;
  &.plain {
    padding: 9px 10px;
    margin-top: 11px;
    border-radius: 10px;
    background: var(--warning-soft);
    border: 1px solid var(--warning-line);
    color: #94600e;
  }
}
.publish-error,
.refresh-error {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin-top: 11px;
  padding: 10px 11px;
  border-radius: 12px;
  border: 1px solid var(--danger-line);
  background: var(--danger-soft);
  color: #9c3b4c;
  font-size: 11.5px;
  line-height: 1.65;
  > svg { width: 15px; height: 15px; flex-shrink: 0; margin-top: 2px; }
  b { display: block; font-size: 12px; font-weight: 680; }
  p { margin-top: 1px; overflow-wrap: anywhere; }
  .req-line { display: inline-flex; align-items: center; flex-wrap: wrap; gap: 4px; font-size: 10px; margin-top: 5px; }
  .request-id { background: rgba(255, 255, 255, 0.68); border-color: var(--danger-line); }
  .btn, .icon-btn { flex-shrink: 0; }
}
.refresh-error {
  border-color: var(--warning-line);
  background: var(--warning-soft);
  color: #8f5c10;
  .request-id { background: rgba(255, 255, 255, 0.68); border-color: var(--warning-line); }
}
.publish-error-note { color: #a05a66 !important; font-size: 10.5px !important; }
.side-action { margin-top: 12px; }
.side-action .btn.lg { min-height: 43px; font-size: 14px; }
.disable-hint {
  display: flex;
  align-items: flex-start;
  gap: 5px;
  margin-top: 6px;
  color: var(--muted);
  font-size: 10.5px;
  line-height: 1.6;
  svg { width: 12px; height: 12px; flex-shrink: 0; margin-top: 2px; }
  &.ok { color: var(--success); svg { color: var(--success); } }
}
.sync-line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 3px;
  margin-top: 10px;
  padding-top: 8px;
  border-top: 1px solid var(--line-soft);
  color: var(--faint);
  font-size: 10px;
  line-height: 1.55;
  svg { width: 11px; height: 11px; }
}
.side-note {
  display: flex;
  align-items: flex-start;
  gap: 5px;
  padding: 0 4px;
  color: var(--faint);
  font-size: 10.5px;
  line-height: 1.65;
  svg { width: 12px; height: 12px; flex-shrink: 0; margin-top: 2px; color: var(--accent); }
}
.req-line { display: inline-flex; align-items: center; gap: 4px; }

@media (max-width: 1060px) {
  .preview-layout {
    grid-template-columns: minmax(0, 1fr);
  }
  .publish-side {
    position: static;
    order: -1;
    max-height: none;
    overflow: visible;
  }
  .publish-card {
    display: flex;
    flex-direction: column;
  }
}
@media (max-width: 700px) {
  .hero-main { flex-direction: column; }
  .hero-title { font-size: 20px; }
  .material-actions { width: 100%; }
  .failure-head { flex-wrap: wrap; }
}
</style>
