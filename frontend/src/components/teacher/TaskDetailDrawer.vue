<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  AlertCircle,
  Ban,
  Check,
  CircleCheck,
  CircleX,
  Clock3,
  Copy,
  Eye,
  FileText,
  Info,
  ListChecks,
  LoaderCircle,
  RefreshCw,
  RotateCcw,
  ShieldCheck,
  X,
} from 'lucide-vue-next'
import { materialApi, newIdempotencyKey } from '@/api'
import type { IngestTask, TaskStage } from '@/types'
import {
  failureCodeLabel,
  formatDuration,
  formatFullDateTime,
  taskStageLabel,
  taskStatusMeta,
} from '@/utils/format'
import TeacherDrawer from '@/components/teacher/TeacherDrawer.vue'
import TeacherErrorState from '@/components/teacher/TeacherErrorState.vue'
import { copyWithToast } from '@/composables/useTeacherClipboard'
import { shortId, taskPipeline } from '@/composables/useTeacherFormat'
import {
  isMaterialConflict,
  teacherErrorInfo,
  teacherErrorText,
  type TeacherErrorInfo,
} from '@/composables/useTeacherRequest'
import { useTeacherPolling } from '@/composables/useTeacherPolling'

const props = defineProps<{
  modelValue: boolean
  task: IngestTask | null
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  (e: 'changed'): void
}>()

const detail = ref<IngestTask | null>(null)
const loading = ref(false)
const error = ref<TeacherErrorInfo | null>(null)
const actionError = ref<TeacherErrorInfo | null>(null)
const retrying = ref(false)
const retryKey = ref<string | null>(null)
let seq = 0

const taskId = computed(() => props.task?.id || '')
const current = computed<IngestTask | null>(() => detail.value || props.task)
const isActive = computed(() => !!current.value && ['QUEUED', 'RUNNING'].includes(current.value.status))
const previewLink = computed(() => (current.value ? `/teacher/versions/${current.value.versionId}/preview` : ''))
const fatalDetailError = computed<TeacherErrorInfo | null>(() => {
  const e = error.value
  if (!e) return null
  if (e.status === 404 || e.status === 403 || e.code === 'COURSE_DISABLED' || e.code === 'FORBIDDEN') return e
  return null
})
const fatalTone = computed(() => {
  const e = fatalDetailError.value
  if (!e) return 'error'
  if (e.code === 'COURSE_DISABLED') return 'disabled'
  if (e.status === 403 || e.code === 'FORBIDDEN') return 'forbidden'
  if (e.status === 404) return 'not-found'
  return 'error'
})
const fatalTitle = computed(() => {
  const e = fatalDetailError.value
  if (!e) return '任务详情加载失败'
  if (e.code === 'COURSE_DISABLED') return '课程已停用'
  if (e.status === 403 || e.code === 'FORBIDDEN') return '无权查看该任务'
  if (e.code === 'TASK_NOT_FOUND' || e.status === 404) return '任务不存在或不可访问'
  return '任务详情加载失败'
})

const stageIndex = computed(() => {
  const a = current.value
  if (!a) return 0
  const index = taskPipeline.findIndex((item) => item.stage === a.stage)
  return index < 0 ? 0 : index
})
const statusIcon = computed(() => {
  const status = current.value?.status
  if (status === 'SUCCEEDED') return CircleCheck
  if (status === 'FAILED') return CircleX
  if (status === 'CANCELLED') return Ban
  if (status === 'RUNNING') return LoaderCircle
  return Clock3
})
const canRetry = computed(() => {
  const a = current.value
  if (!a || a.status !== 'FAILED') return false
  const extra = a as IngestTask & { canRetry?: boolean }
  return a.retryable === true && extra.canRetry !== false
})
const retryableHint = computed(() => {
  const a = current.value
  if (!a || a.status !== 'FAILED') return ''
  if (a.retryable !== true) {
    return '不可重试：该失败通常与文件内容有关。请返回资料工作台删除该失败版本，并上传修正后的文件。'
  }
  if ((a as IngestTask & { canRetry?: boolean }).canRetry === false) {
    return '当前暂不可重试：可能已有更新版本或仍有活动任务。请返回版本历史查看最新状态。'
  }
  return '失败原因可重试：仅当该版本仍是资料最新版本、资料未撤回且没有其他活动任务时，服务端才会接受重试。'
})

function stepState(index: number): 'done' | 'active' | 'failed' | 'cancelled' | 'todo' {
  const a = current.value
  if (!a) return 'todo'
  if (a.status === 'SUCCEEDED') return 'done'
  const cur = stageIndex.value
  if (index < cur) return 'done'
  if (index > cur) return 'todo'
  if (a.status === 'FAILED') return 'failed'
  if (a.status === 'CANCELLED') return 'cancelled'
  return 'active'
}

async function loadDetail(background = false): Promise<void> {
  const id = taskId.value
  if (!id) return
  const mine = ++seq
  if (!background) {
    loading.value = true
    error.value = null
  }
  try {
    const res = await materialApi.task(id)
    if (mine !== seq) return
    detail.value = res
    error.value = null
  } catch (e) {
    if (mine !== seq) return
    error.value = teacherErrorInfo(e, '任务详情加载失败，请稍后重试。')
  } finally {
    if (mine === seq) loading.value = false
  }
}

const { polling, autoStopped, restart } = useTeacherPolling({
  active: () => props.modelValue && isActive.value,
  task: async () => {
    await loadDetail(true)
  },
  intervalMs: 3000,
  maxTicks: 30,
})

watch(
  () => [props.modelValue, taskId.value] as const,
  ([open, id]) => {
    if (!open || !id) return
    detail.value = null
    loading.value = false
    error.value = null
    actionError.value = null
    retrying.value = false
    retryKey.value = null
    void loadDetail()
  },
  { immediate: true },
)

function close(): void {
  emit('update:modelValue', false)
}

function onVisibleChange(value: boolean): void {
  emit('update:modelValue', value)
}

async function manualRefresh(): Promise<void> {
  if (loading.value || polling.value) return
  await loadDetail()
  restart()
}

async function retryCurrent(): Promise<void> {
  const a = current.value
  if (!a || retrying.value || !canRetry.value) return
  actionError.value = null
  retrying.value = true
  let key = retryKey.value
  if (!key) {
    key = newIdempotencyKey()
    retryKey.value = key
  }
  try {
    await materialApi.retry(a.versionId, key)
    retryKey.value = null
    ElMessage.success('已重新入队，正在重新处理')
    emit('changed')
    await loadDetail(true)
    restart()
  } catch (e) {
    const info = teacherErrorInfo(e, '重试没有成功，请稍后重试。')
    actionError.value = info
    if (info.status > 0) retryKey.value = null
    if (isMaterialConflict(info) || info.status === 404) await loadDetail(true)
  } finally {
    retrying.value = false
  }
}

async function copyValue(value: string, label: string): Promise<void> {
  await copyWithToast(value, `${label}已复制`)
}
</script>

<template>
  <TeacherDrawer
    :model-value="modelValue"
    title="入库任务详情"
    :subtitle="current ? `任务 ${shortId(current.id, 22)}` : ''"
    @update:model-value="onVisibleChange"
  >
    <template #eyebrow>
      <span class="drawer-eyebrow"><ListChecks />INGEST TASK</span>
    </template>

    <TeacherErrorState
      v-if="fatalDetailError"
      compact
      :title="fatalTitle"
      :message="teacherErrorText(fatalDetailError)"
      :code="fatalDetailError.code"
      :request-id="fatalDetailError.requestId"
      :tone="fatalTone"
    >
      <button type="button" class="btn primary sm" @click="close">关闭</button>
      <button type="button" class="btn outline sm" @click="loadDetail()"><RefreshCw />重新加载</button>
    </TeacherErrorState>

    <div v-else-if="current" class="task-detail">
      <div class="td-hero">
        <div class="td-hero-top">
          <span class="td-status-icon" :class="`tone-${taskStatusMeta[current.status]?.tone || 'neutral'}`">
            <component :is="statusIcon" :class="{ spin: current.status === 'RUNNING' }" />
          </span>
          <div class="grow">
            <div class="td-title-row">
              <h3>{{ current.materialTitle || '未知资料' }}</h3>
              <span v-if="current.versionNo != null" class="badge tone-violet">v{{ current.versionNo }}</span>
              <span class="badge" :class="`tone-${taskStatusMeta[current.status]?.tone || 'neutral'}`">
                <i class="dot"></i>{{ taskStatusMeta[current.status]?.label || current.status }}
              </span>
            </div>
            <p class="td-sub">
              第 {{ current.attemptNo }} 次尝试 · {{ taskStageLabel[current.stage] || current.stage }} · 进度 {{ current.progress }}%
            </p>
          </div>
        </div>

        <div class="td-progress">
          <div class="progress-track" role="progressbar" :aria-valuenow="current.progress" aria-valuemin="0" aria-valuemax="100" aria-label="入库进度">
            <div
              class="progress-fill"
              :class="`tone-${taskStatusMeta[current.status]?.tone || 'neutral'}`"
              :style="{ width: `${Math.max(0, Math.min(100, current.progress))}%` }"
            ></div>
          </div>
          <span class="progress-num">{{ current.progress }}%</span>
        </div>

        <div class="stage-pipeline" aria-label="入库阶段">
          <template v-for="(step, index) in taskPipeline" :key="step.stage">
            <div class="stage-step" :class="stepState(index)">
              <span class="step-dot">
                <Check v-if="stepState(index) === 'done'" />
                <X v-else-if="stepState(index) === 'failed'" />
                <Ban v-else-if="stepState(index) === 'cancelled'" />
                <span v-else>{{ index + 1 }}</span>
              </span>
              <span class="step-label">{{ step.label }}</span>
            </div>
            <span
              v-if="index < taskPipeline.length - 1"
              class="stage-line"
              :class="{ done: stepState(index) === 'done' }"
              aria-hidden="true"
            ></span>
          </template>
        </div>
      </div>

      <div v-if="actionError" class="form-error td-inline-error" role="alert">
        <AlertCircle />
        <div class="grow">
          <b>重试没有成功</b>
          <p>{{ teacherErrorText(actionError) }}</p>
          <span v-if="actionError.requestId" class="req-line">
            <span class="faint">请求号</span><span class="mono request-id">{{ actionError.requestId }}</span>
          </span>
        </div>
        <button type="button" class="icon-btn" aria-label="关闭错误提示" @click="actionError = null"><X /></button>
      </div>

      <div v-if="error && !fatalDetailError" class="form-error td-inline-error" role="alert">
        <AlertCircle />
        <div class="grow">
          <b>任务详情刷新失败，当前显示的是最近一次结果</b>
          <p>{{ teacherErrorText(error) }}</p>
          <span v-if="error.requestId" class="req-line">
            <span class="faint">请求号</span><span class="mono request-id">{{ error.requestId }}</span>
          </span>
        </div>
        <button type="button" class="btn outline sm" :disabled="loading" @click="manualRefresh"><RefreshCw />重试</button>
      </div>

      <div v-if="current.status === 'FAILED'" class="td-failure">
        <div class="fail-head">
          <span class="fail-ico"><CircleX /></span>
          <div class="grow">
            <h4>处理失败</h4>
            <p class="fail-code-line">
              <b>{{ failureCodeLabel[current.errorCode || ''] || current.errorCode || '未知错误' }}</b>
              <span v-if="current.errorCode" class="mono fail-code">{{ current.errorCode }}</span>
            </p>
          </div>
          <span class="badge" :class="current.retryable ? 'tone-warning' : 'tone-danger'">
            {{ canRetry ? '可重试' : current.retryable ? '暂不可重试' : '不可重试' }}
          </span>
        </div>
        <p v-if="current.errorMessage" class="fail-message">{{ current.errorMessage }}</p>
        <p class="fail-hint">{{ retryableHint }}</p>
        <div v-if="canRetry" class="fail-actions">
          <button type="button" class="btn primary sm" :disabled="retrying" @click="retryCurrent">
            <LoaderCircle v-if="retrying" class="spin" />
            <RotateCcw v-else />
            {{ retrying ? '正在重新入队…' : '重试当前版本' }}
          </button>
          <span class="fail-note">重试将创建新的任务并保留本次失败记录，不会影响当前生效版本。</span>
        </div>
      </div>

      <div v-else-if="current.status === 'SUCCEEDED'" class="alert success td-state-hint" role="status">
        <CircleCheck />
        <div class="alert-body">
          <div class="alert-title">解析与建索引已完成</div>
          <p>版本已进入“待发布”状态。请前往版本预览核对文本与解析警告，确认发布后学生才能检索。</p>
        </div>
        <RouterLink class="btn outline sm" :to="previewLink" @click="close"><Eye />前往预览</RouterLink>
      </div>

      <div v-else-if="current.status === 'CANCELLED'" class="alert neutral td-state-hint" role="status">
        <Ban />
        <div class="alert-body">
          <div class="alert-title">任务已取消</div>
          <p>资料被撤回、删除或版本被清理时，进行中的入库任务会被取消。该版本不会进入检索；请返回资料工作台查看最新状态。</p>
        </div>
      </div>

      <div v-else class="td-running-note">
        <span class="pulse-dot" aria-hidden="true"></span>
        <span v-if="autoStopped">自动刷新已暂停（已达上限），点击“刷新详情”继续查看进度。</span>
        <span v-else-if="polling">正在自动刷新进度（每 3 秒）…</span>
        <span v-else>任务处理中，可等待片刻后刷新查看进度；页面可见时会自动刷新。</span>
      </div>

      <section class="td-section">
        <h4><FileText />任务信息</h4>
        <dl class="td-grid">
          <div class="span-2">
            <dt>任务号</dt>
            <dd class="mono">
              {{ current.id }}
              <button type="button" class="copy-btn" aria-label="复制任务号" title="复制任务号" @click="copyValue(current.id, '任务号')"><Copy /></button>
            </dd>
          </div>
          <div class="span-2">
            <dt>请求号</dt>
            <dd class="mono">
              {{ current.requestId }}
              <button type="button" class="copy-btn" aria-label="复制请求号" title="复制请求号" @click="copyValue(current.requestId, '请求号')"><Copy /></button>
            </dd>
          </div>
          <div>
            <dt>资料</dt>
            <dd>{{ current.materialTitle || '—' }}<span v-if="current.versionNo != null" class="muted"> · v{{ current.versionNo }}</span></dd>
          </div>
          <div>
            <dt>版本 ID</dt>
            <dd class="mono td-id">{{ current.versionId }}</dd>
          </div>
          <div>
            <dt>创建时间</dt>
            <dd>{{ formatFullDateTime(current.createdAt) }}</dd>
          </div>
          <div>
            <dt>开始时间</dt>
            <dd>{{ formatFullDateTime(current.startedAt) }}</dd>
          </div>
          <div>
            <dt>结束时间</dt>
            <dd>{{ formatFullDateTime(current.finishedAt) }}</dd>
          </div>
          <div>
            <dt>耗时</dt>
            <dd>{{ formatDuration(current.durationMs) }}</dd>
          </div>
          <div>
            <dt>尝试次数</dt>
            <dd>第 {{ current.attemptNo }} 次</dd>
          </div>
          <div>
            <dt>当前阶段</dt>
            <dd>{{ taskStageLabel[current.stage] || current.stage }}</dd>
          </div>
        </dl>
      </section>

      <p class="td-footnote">
        <ShieldCheck />
        <span>任务详情仅展示处理元数据与错误信息，不包含资料正文。处理失败不影响当前生效版本，学生端仍使用已发布版本。</span>
      </p>
    </div>

    <TeacherErrorState
      v-else-if="error"
      compact
      title="任务详情加载失败"
      :message="teacherErrorText(error)"
      :code="error.code"
      :request-id="error.requestId"
      tone="error"
    >
      <button type="button" class="btn primary sm" @click="loadDetail()"><RefreshCw />重新加载</button>
    </TeacherErrorState>

    <div v-else class="td-loading" aria-label="正在加载任务详情">
      <div class="skeleton" style="height: 96px; border-radius: 16px"></div>
      <div class="skeleton" style="height: 150px; border-radius: 16px"></div>
      <div class="skeleton" style="height: 200px; border-radius: 16px"></div>
    </div>

    <template #footer>
      <button
        v-if="current && !fatalDetailError"
        type="button"
        class="btn ghost sm"
        :disabled="loading || polling"
        @click="manualRefresh"
      >
        <RefreshCw :class="{ spin: loading || polling }" />{{ polling ? '自动刷新中…' : '刷新详情' }}
      </button>
      <button type="button" class="btn outline" @click="close">关闭</button>
      <RouterLink v-if="current && !fatalDetailError" class="btn primary" :to="previewLink" @click="close">
        <Eye />查看版本预览
      </RouterLink>
    </template>
  </TeacherDrawer>
</template>

<style scoped lang="scss">
.drawer-eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.1em;
  color: var(--accent);
  margin-bottom: 5px;
  svg { width: 13px; height: 13px; }
}
.task-detail {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.td-hero {
  padding: 15px 15px 14px;
  border-radius: 16px;
  border: 1px solid #e8e5f8;
  background:
    radial-gradient(ellipse 68% 120% at 100% 0%, rgba(239, 237, 255, 0.85), transparent 70%),
    #fdfdff;
}
.td-hero-top {
  display: flex;
  align-items: flex-start;
  gap: 11px;
}
.td-status-icon {
  width: 42px;
  height: 42px;
  border-radius: 13px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  background: var(--neutral-soft);
  color: var(--neutral);
  border: 1px solid var(--neutral-line);
  svg { width: 21px; height: 21px; }
  &.tone-info { background: var(--info-soft); color: var(--info); border-color: var(--info-line); }
  &.tone-success { background: var(--success-soft); color: var(--success); border-color: var(--success-line); }
  &.tone-danger { background: var(--danger-soft); color: var(--danger); border-color: var(--danger-line); }
  &.tone-warning { background: var(--warning-soft); color: var(--warning); border-color: var(--warning-line); }
}
.td-title-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  h3 {
    font-size: 16px;
    font-weight: 690;
    color: var(--ink-strong);
    line-height: 1.4;
    overflow-wrap: anywhere;
  }
}
.td-sub {
  margin-top: 3px;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.6;
}
.td-progress {
  display: flex;
  align-items: center;
  gap: 9px;
  margin-top: 13px;
  .progress-track {
    flex: 1;
    height: 7px;
    border-radius: 999px;
    background: #eceaf8;
    overflow: hidden;
  }
  .progress-fill {
    height: 100%;
    border-radius: 999px;
    background: var(--accent);
    transition: width 0.3s var(--ease);
    &.tone-success { background: var(--success); }
    &.tone-danger { background: var(--danger); }
    &.tone-neutral { background: #b8bdd0; }
  }
  .progress-num {
    font-size: 11.5px;
    font-weight: 650;
    color: var(--ink);
    font-variant-numeric: tabular-nums;
    min-width: 34px;
    text-align: right;
  }
}
.stage-pipeline {
  display: flex;
  align-items: center;
  gap: 3px;
  margin-top: 13px;
  overflow-x: auto;
  padding-bottom: 1px;
}
.stage-step {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  flex-shrink: 0;
  color: var(--faint);
  font-size: 10.5px;
  .step-dot {
    width: 20px;
    height: 20px;
    border-radius: 50%;
    display: grid;
    place-items: center;
    border: 1px solid var(--line-strong);
    background: var(--surface);
    color: var(--faint);
    font-size: 9.5px;
    font-weight: 650;
    svg { width: 11px; height: 11px; }
  }
  &.done {
    color: var(--success);
    .step-dot { background: var(--success-soft); border-color: var(--success-line); color: var(--success); }
  }
  &.active {
    color: var(--accent-strong);
    font-weight: 650;
    .step-dot { background: var(--accent-soft); border-color: var(--accent); color: var(--accent); }
  }
  &.failed {
    color: var(--danger);
    font-weight: 650;
    .step-dot { background: var(--danger-soft); border-color: var(--danger); color: var(--danger); }
  }
  &.cancelled {
    color: var(--muted);
    .step-dot { background: var(--neutral-soft); border-color: var(--neutral-line); color: var(--muted); }
  }
}
.stage-line {
  height: 1.5px;
  min-width: 10px;
  flex: 1;
  background: var(--line);
  &.done { background: var(--success-line); }
}
.td-inline-error {
  align-items: flex-start;
  > svg { flex-shrink: 0; margin-top: 2px; }
  b { display: block; font-size: 12.5px; }
  p { font-size: 12px; line-height: 1.65; margin-top: 1px; }
  .req-line { display: inline-flex; align-items: center; gap: 4px; font-size: 10.5px; margin-top: 5px; }
  .btn, .icon-btn { flex-shrink: 0; }
}
.td-failure {
  padding: 13px 14px;
  border-radius: 15px;
  background: var(--danger-soft);
  border: 1px solid var(--danger-line);
  color: #9e3c4e;
  .fail-head { display: flex; align-items: flex-start; gap: 9px; }
  .fail-ico {
    width: 32px;
    height: 32px;
    border-radius: 10px;
    background: #fff;
    border: 1px solid var(--danger-line);
    display: grid;
    place-items: center;
    flex-shrink: 0;
    color: var(--danger);
    svg { width: 17px; height: 17px; }
  }
  h4 { font-size: 13.5px; font-weight: 680; color: #903445; }
  .fail-code-line {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 5px;
    margin-top: 2px;
    font-size: 12px;
    b { font-weight: 650; }
  }
  .fail-code {
    font-size: 9.5px;
    background: rgba(255, 255, 255, 0.65);
    border-radius: 5px;
    padding: 1px 5px;
    color: #aa5a68;
  }
  .fail-message {
    margin-top: 9px;
    padding: 8px 10px;
    border-radius: 9px;
    background: rgba(255, 255, 255, 0.64);
    border: 1px solid rgba(246, 200, 207, 0.8);
    font-size: 12px;
    line-height: 1.65;
    color: #823c4b;
    overflow-wrap: anywhere;
    white-space: pre-wrap;
  }
  .fail-hint {
    margin-top: 8px;
    font-size: 11.5px;
    line-height: 1.7;
    color: #985160;
  }
  .fail-actions {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
    margin-top: 10px;
  }
  .fail-note { font-size: 10.5px; color: #a26872; line-height: 1.55; flex: 1; min-width: 150px; }
}
.td-state-hint {
  padding: 11px 12px;
  align-items: flex-start;
  .alert-title { font-size: 12.5px; }
  p { font-size: 12px; line-height: 1.65; margin-top: 1px; }
  .btn { flex-shrink: 0; }
}
.td-running-note {
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 9px 11px;
  border-radius: 11px;
  background: var(--surface-2);
  border: 1px solid var(--line-soft);
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.6;
}
.pulse-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--accent);
  flex-shrink: 0;
  box-shadow: 0 0 0 3px rgba(101, 86, 234, 0.14);
}
.td-section {
  padding: 14px 15px;
  border: 1px solid var(--line);
  border-radius: 15px;
  background: var(--surface);
  h4 {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 12.5px;
    font-weight: 680;
    color: var(--ink-strong);
    margin-bottom: 10px;
    svg { width: 14px; height: 14px; color: var(--accent); }
  }
}
.td-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 14px;
  margin: 0;
  > div { min-width: 0; }
  .span-2 { grid-column: 1 / -1; }
  dt {
    font-size: 10.5px;
    color: var(--faint);
    margin-bottom: 2px;
    letter-spacing: 0.02em;
  }
  dd {
    margin: 0;
    color: var(--ink);
    font-size: 12px;
    line-height: 1.6;
    overflow-wrap: anywhere;
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 4px;
  }
  .mono { font-size: 11px; color: var(--ink); }
  .td-id { font-size: 10px; color: var(--muted); }
}
.copy-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border-radius: 6px;
  color: var(--muted);
  flex-shrink: 0;
  svg { width: 12px; height: 12px; }
  &:hover { background: var(--accent-soft); color: var(--accent); }
}
.td-footnote {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  color: var(--faint);
  font-size: 11px;
  line-height: 1.7;
  padding: 0 2px;
  svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 2px; color: var(--accent); }
}
.td-loading {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
@media (max-width: 520px) {
  .td-grid { grid-template-columns: 1fr; }
  .td-grid .span-2 { grid-column: auto; }
}
</style>
