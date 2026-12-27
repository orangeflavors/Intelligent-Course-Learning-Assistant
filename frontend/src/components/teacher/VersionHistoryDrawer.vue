<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  AlertCircle,
  ArrowRight,
  BadgeCheck,
  CircleCheck,
  CircleX,
  Clock3,
  Eye,
  FileText,
  History,
  Info,
  Layers,
  RefreshCw,
  RotateCcw,
  Trash2,
  TriangleAlert,
  X,
} from 'lucide-vue-next'
import { materialApi, newIdempotencyKey } from '@/api'
import type { MaterialSummary, VersionDetail } from '@/types'
import {
  failureCodeLabel,
  fileTypeLabel,
  formatBytes,
  formatDateTime,
  formatFullDateTime,
  materialStatusMeta,
  versionStatusMeta,
} from '@/utils/format'
import TeacherDrawer from '@/components/teacher/TeacherDrawer.vue'
import TeacherErrorState from '@/components/teacher/TeacherErrorState.vue'
import { confirmListMessage, confirmTeacherAction } from '@/composables/useTeacherConfirm'
import { failureStageText } from '@/composables/useTeacherFormat'
import {
  isMaterialConflict,
  teacherErrorHeading,
  teacherErrorInfo,
  teacherErrorText,
  type TeacherErrorInfo,
} from '@/composables/useTeacherRequest'

const props = defineProps<{
  modelValue: boolean
  material: MaterialSummary | null
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  (e: 'changed'): void
}>()

const router = useRouter()

const versions = ref<VersionDetail[]>([])
const loading = ref(false)
const refreshing = ref(false)
const error = ref<TeacherErrorInfo | null>(null)
const actionError = ref<TeacherErrorInfo | null>(null)
const busyKey = ref('')
const retriedNo = ref<number | null>(null)
const retryKeys = new Map<string, string>()
let seq = 0

const materialId = computed(() => props.material?.id || '')
const tasksLink = computed(() => (props.material ? `/teacher/courses/${props.material.courseId}/tasks` : '/courses'))
const effectiveNo = computed(() => props.material?.effectiveVersion?.versionNo ?? null)
const versionCount = computed(() => versions.value.length || props.material?.versionCount || 0)

const DELETABLE = ['PENDING', 'PROCESSING', 'PENDING_PUBLISH', 'FAILED', 'CANCELLED']

function canRetry(version: VersionDetail): boolean {
  return version.status === 'FAILED' && version.retryable === true
}
function canDelete(version: VersionDetail): boolean {
  return DELETABLE.includes(version.status) && !version.isEffective
}

async function loadVersions(background = false): Promise<void> {
  const id = materialId.value
  if (!id) return
  const mine = ++seq
  if (background) refreshing.value = true
  else {
    loading.value = true
    error.value = null
  }
  try {
    const list = await materialApi.versions(id)
    if (mine !== seq) return
    versions.value = list
    error.value = null
  } catch (e) {
    if (mine !== seq) return
    const info = teacherErrorInfo(e, '版本历史加载失败，请稍后重试。')
    if (background && versions.value.length) {
      actionError.value = info
    } else {
      error.value = info
    }
  } finally {
    if (mine === seq) {
      loading.value = false
      refreshing.value = false
    }
  }
}

watch(
  () => [props.modelValue, materialId.value] as const,
  ([open, id]) => {
    if (!open || !id) return
    versions.value = []
    error.value = null
    actionError.value = null
    retriedNo.value = null
    busyKey.value = ''
    retryKeys.clear()
    void loadVersions()
  },
  { immediate: true },
)

watch(
  () => props.modelValue,
  (open) => {
    if (!open) {
      actionError.value = null
      retriedNo.value = null
    }
  },
)

function close(): void {
  emit('update:modelValue', false)
}

function onVisibleChange(value: boolean): void {
  emit('update:modelValue', value)
}

function goPreview(versionId: string): void {
  emit('update:modelValue', false)
  router.push(`/teacher/versions/${versionId}/preview`).catch(() => undefined)
}

async function retryVersion(version: VersionDetail): Promise<void> {
  if (busyKey.value) return
  actionError.value = null
  retriedNo.value = null
  busyKey.value = `retry:${version.id}`
  // Keep the key across a network retry so a retry that was actually accepted can replay.
  let key = retryKeys.get(version.id)
  if (!key) {
    key = newIdempotencyKey()
    retryKeys.set(version.id, key)
  }
  try {
    await materialApi.retry(version.id, key)
    retryKeys.delete(version.id)
    retriedNo.value = version.versionNo
    ElMessage.success('已重新入队，正在重新解析与建索引')
    emit('changed')
    await loadVersions(true)
  } catch (e) {
    const info = teacherErrorInfo(e, '重试没有成功，请稍后重试。')
    actionError.value = info
    if (info.status > 0) retryKeys.delete(version.id)
    if (isMaterialConflict(info) || info.status === 404) await loadVersions(true)
  } finally {
    busyKey.value = ''
  }
}

async function removeVersion(version: VersionDetail): Promise<void> {
  if (busyKey.value || !props.material) return
  const ok = await confirmTeacherAction({
    title: `删除未发布版本 v${version.versionNo}？`,
    message: confirmListMessage(
      `确认删除《${props.material.title}》的草稿版本 v${version.versionNo}？`,
      [
        '该版本及其片段、索引与未完成任务将被清理，操作不可恢复；',
        '不会影响当前生效版本与已发布的历史版本；',
        '已发布或已替代的版本不能单独删除，如确需清除请删除整份资料。',
      ],
      '若只是暂时不想发布，可以保留该版本，稍后再核对。',
    ),
    confirmText: '删除版本',
    danger: true,
  })
  if (!ok) return
  actionError.value = null
  busyKey.value = `delete:${version.id}`
  try {
    await materialApi.deleteVersion(version.id, newIdempotencyKey())
    ElMessage.success(`已删除 v${version.versionNo}`)
    emit('changed')
    await loadVersions(true)
  } catch (e) {
    const info = teacherErrorInfo(e, '删除版本没有成功，请稍后重试。')
    actionError.value = info
    if (isMaterialConflict(info) || info.status === 404) await loadVersions(true)
  } finally {
    busyKey.value = ''
  }
}

function versionSubline(version: VersionDetail): string {
  if (version.status === 'PUBLISHED') {
    return version.isEffective ? '当前生效版本，学生检索与问答使用此版本。' : '已发布版本。'
  }
  if (version.status === 'SUPERSEDED') {
    return version.supersededAt ? `于 ${formatFullDateTime(version.supersededAt)} 被新版本替代，仅用于历史引用核对。` : '已被新版本替代，仅用于历史引用核对。'
  }
  if (version.status === 'PENDING_PUBLISH') return '解析与建索引已完成，待核对预览并发布。'
  if (version.status === 'PROCESSING') return '正在解析与建索引，可在入库任务中查看进度。'
  if (version.status === 'PENDING') return '已排队等待处理；完成后会进入“待发布”。'
  if (version.status === 'CANCELLED') {
    return version.cancelledAt ? `于 ${formatFullDateTime(version.cancelledAt)} 取消；不会进入检索。` : '已取消，不会进入检索。'
  }
  return ''
}
</script>

<template>
  <TeacherDrawer
    :model-value="modelValue"
    title="版本历史"
    :subtitle="material ? `${material.title} · ${material.kbName}` : ''"
    @update:model-value="onVisibleChange"
  >
    <template #eyebrow>
      <span class="drawer-eyebrow"><History />VERSION HISTORY</span>
    </template>

    <div v-if="material" class="ver-overview">
      <div class="ver-summary">
        <div class="summary-cell">
          <span>当前生效版本</span>
          <b>{{ effectiveNo ? `v${effectiveNo}` : '暂无' }}</b>
        </div>
        <div class="summary-cell">
          <span>资料状态</span>
          <span class="badge" :class="`tone-${materialStatusMeta[material.status]?.tone || 'neutral'}`">
            <i class="dot"></i>{{ materialStatusMeta[material.status]?.label || material.status }}
          </span>
        </div>
        <div class="summary-cell">
          <span>版本数量</span>
          <b>{{ versionCount }}</b>
        </div>
      </div>
      <p class="ver-note">
        <Info />
        <span>发布新版本后，原生效版本会变为“已替代”，历史引用仍指向原版本。已发布 / 已替代版本不可删除；如确需清理，请删除整份资料。</span>
      </p>
    </div>

    <div v-if="retriedNo" class="alert success ver-notice" role="status">
      <CircleCheck />
      <div class="alert-body">
        <div class="alert-title">v{{ retriedNo }} 已重新入队</div>
        <p>正在重新解析与建索引，进度可在入库任务中查看；完成后回到这里预览并确认发布。</p>
      </div>
      <RouterLink class="btn outline sm" :to="tasksLink" @click="close">前往入库任务 <ArrowRight /></RouterLink>
      <button type="button" class="icon-btn" aria-label="关闭提示" @click="retriedNo = null"><X /></button>
    </div>

    <div v-if="actionError" class="form-error ver-action-error" role="alert">
      <AlertCircle />
      <div class="grow">
        <b>{{ teacherErrorHeading(actionError, '操作没有成功') }}</b>
        <p>{{ teacherErrorText(actionError) }}</p>
        <span v-if="actionError.requestId" class="req-line">
          <span class="faint">请求号</span>
          <span class="mono request-id">{{ actionError.requestId }}</span>
        </span>
      </div>
      <button type="button" class="icon-btn" aria-label="关闭错误提示" @click="actionError = null"><X /></button>
    </div>

    <div v-if="loading && !versions.length" class="ver-skeletons" aria-label="正在加载版本历史">
      <div v-for="i in 3" :key="i" class="ver-skeleton">
        <div class="skeleton" style="height: 20px; width: 34%; border-radius: 7px"></div>
        <div class="skeleton" style="height: 13px; width: 62%; margin-top: 12px"></div>
        <div class="skeleton" style="height: 30px; width: 46%; margin-top: 16px"></div>
      </div>
    </div>

    <TeacherErrorState
      v-else-if="error"
      compact
      title="版本历史加载失败"
      :message="teacherErrorText(error)"
      :code="error.code"
      :request-id="error.requestId"
      tone="error"
    >
      <button type="button" class="btn primary sm" @click="loadVersions()"><RefreshCw />重新加载</button>
    </TeacherErrorState>

    <div v-else-if="!versions.length" class="empty-state ver-empty">
      <div class="empty-icon"><History /></div>
      <h3>还没有版本记录</h3>
      <p>该资料目前没有未删除的版本。上传修订版后，版本会出现在这里，并可在此预览、重试或清理草稿。</p>
    </div>

    <div v-else class="ver-list">
      <article
        v-for="v in versions"
        :key="v.id"
        class="ver-card"
        :class="{ 'is-effective': v.isEffective, 'is-failed': v.status === 'FAILED', 'is-busy': !!busyKey }"
      >
        <header class="ver-head">
          <div class="ver-no" :class="{ effective: v.isEffective }">
            <span>v{{ v.versionNo }}</span>
            <small>版本</small>
          </div>
          <div class="ver-badges">
            <span class="badge" :class="`tone-${versionStatusMeta[v.status]?.tone || 'neutral'}`">
              <i class="dot"></i>{{ versionStatusMeta[v.status]?.label || v.status }}
            </span>
            <span v-if="v.isEffective" class="badge tone-violet"><BadgeCheck />当前生效</span>
            <span v-if="v.warningCount > 0" class="badge tone-warning"><TriangleAlert />{{ v.warningCount }} 项解析警告</span>
          </div>
          <span class="ver-time"><Clock3 />{{ formatDateTime(v.createdAt) }}</span>
        </header>

        <div class="ver-meta">
          <span class="ver-file"><FileText />{{ v.originalFilename || '未记录文件名' }}</span>
          <i aria-hidden="true"></i>
          <span>{{ fileTypeLabel[v.fileType] || v.fileType }}</span>
          <i aria-hidden="true"></i>
          <span>{{ formatBytes(v.sizeBytes) }}</span>
          <template v-if="v.chunkCount > 0">
            <i aria-hidden="true"></i>
            <span><Layers />{{ v.chunkCount }} 个片段</span>
          </template>
        </div>

        <p v-if="versionSubline(v)" class="ver-sub">{{ versionSubline(v) }}</p>

        <div v-if="v.status === 'FAILED'" class="ver-failure">
          <div class="fail-head">
            <CircleX />
            <b>{{ failureCodeLabel[v.failureCode || ''] || v.failureCode || '处理失败' }}</b>
            <span v-if="v.failureCode" class="mono fail-code">{{ v.failureCode }}</span>
          </div>
          <p class="fail-meta">
            失败阶段：{{ failureStageText(v.failureStage) }}
            <i aria-hidden="true"></i>
            <span :class="v.retryable ? 'can-retry' : 'no-retry'">{{ v.retryable ? '可重试' : '不可重试' }}</span>
          </p>
          <p class="fail-hint">
            {{
              v.retryable
                ? '仅当此版本仍是资料最新版本、资料未撤回且没有其他活动任务时，服务端才会接受重试。'
                : '此类失败通常与文件内容有关，重试不会成功；请删除该版本后上传修正后的文件。'
            }}
          </p>
        </div>

        <footer class="ver-actions">
          <button type="button" class="btn outline sm" @click="goPreview(v.id)"><Eye />预览</button>
          <button
            v-if="canRetry(v)"
            type="button"
            class="btn soft sm"
            :disabled="!!busyKey"
            @click="retryVersion(v)"
          >
            <RotateCcw :class="{ spin: busyKey === `retry:${v.id}` }" />
            {{ busyKey === `retry:${v.id}` ? '重试中…' : '重试' }}
          </button>
          <button
            v-if="canDelete(v)"
            type="button"
            class="btn ghost sm danger-text"
            :disabled="!!busyKey"
            @click="removeVersion(v)"
          >
            <Trash2 />删除未发布版本
          </button>
          <span class="grow"></span>
          <span v-if="v.publishedAt" class="ver-published">发布于 {{ formatFullDateTime(v.publishedAt) }}</span>
        </footer>
      </article>
    </div>

    <template #footer>
      <button
        type="button"
        class="btn ghost sm"
        :disabled="loading || refreshing || !!busyKey"
        @click="loadVersions(true)"
      >
        <RefreshCw :class="{ spin: refreshing }" />刷新列表
      </button>
      <button type="button" class="btn outline" @click="close">关闭</button>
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

.ver-overview {
  margin-bottom: 14px;
}
.ver-summary {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}
.summary-cell {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  padding: 9px 11px;
  border-radius: 11px;
  background: var(--surface-2);
  border: 1px solid var(--line-soft);
  > span:first-child {
    font-size: 10.5px;
    color: var(--muted);
  }
  b {
    font-size: 16px;
    font-weight: 720;
    color: var(--ink-strong);
    line-height: 1.3;
    font-variant-numeric: tabular-nums;
  }
}
.ver-note {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin-top: 10px;
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--muted);
  svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 2px; color: var(--accent); }
}
.ver-notice {
  margin-bottom: 12px;
  padding: 11px 12px;
  align-items: center;
  > svg { flex-shrink: 0; }
  .alert-title { font-size: 12.5px; }
  p { font-size: 12px; line-height: 1.6; margin-top: 1px; }
  .btn { flex-shrink: 0; }
}
.ver-action-error {
  margin-bottom: 12px;
  align-items: flex-start;
  > svg { flex-shrink: 0; margin-top: 2px; }
  b { display: block; font-size: 12.5px; }
  p { font-size: 12px; line-height: 1.65; margin-top: 1px; }
  .req-line { display: inline-flex; align-items: center; gap: 4px; font-size: 10.5px; margin-top: 5px; }
}
.ver-skeletons {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.ver-skeleton {
  padding: 16px;
  border: 1px solid var(--line);
  border-radius: 16px;
  background: var(--surface);
}
.ver-empty {
  padding: 34px 20px;
  border: 1px dashed var(--line-strong);
  border-radius: 16px;
}
.ver-list {
  display: flex;
  flex-direction: column;
  gap: 11px;
}
.ver-card {
  position: relative;
  padding: 15px 15px 12px;
  border-radius: 16px;
  border: 1px solid var(--line);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
  transition: border-color 0.18s var(--ease), box-shadow 0.18s var(--ease);
  &.is-effective {
    border-color: #d6d0fb;
    background: linear-gradient(145deg, #fbfaff 0%, #ffffff 62%);
    box-shadow: 0 6px 20px rgba(80, 66, 175, 0.07);
  }
  &.is-failed {
    border-color: #f3d6da;
  }
}
.ver-head {
  display: flex;
  align-items: center;
  gap: 9px;
  flex-wrap: wrap;
}
.ver-no {
  display: inline-flex;
  align-items: baseline;
  gap: 4px;
  padding: 3px 9px;
  border-radius: 9px;
  background: var(--surface-2);
  border: 1px solid var(--line);
  span {
    font-size: 15px;
    font-weight: 750;
    color: var(--ink-strong);
    letter-spacing: -0.01em;
    font-variant-numeric: tabular-nums;
  }
  small { font-size: 9.5px; color: var(--faint); }
  &.effective {
    background: var(--accent);
    border-color: var(--accent);
    span { color: #fff; }
    small { color: rgba(255, 255, 255, 0.72); }
  }
}
.ver-badges {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 4px;
}
.ver-time {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  color: var(--faint);
  white-space: nowrap;
  svg { width: 12px; height: 12px; }
}
.ver-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 7px;
  margin-top: 8px;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.6;
  > i { width: 3px; height: 3px; border-radius: 50%; background: var(--line-strong); }
  > span { display: inline-flex; align-items: center; gap: 4px; min-width: 0; }
  svg { width: 12px; height: 12px; color: var(--faint); flex-shrink: 0; }
  .ver-file {
    color: var(--ink);
    max-width: 100%;
    overflow-wrap: anywhere;
  }
}
.ver-sub {
  margin-top: 6px;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.65;
}
.ver-failure {
  margin-top: 9px;
  padding: 9px 10px;
  border-radius: 10px;
  background: var(--danger-soft);
  border: 1px solid var(--danger-line);
  color: #a53e50;
  .fail-head {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 5px;
    font-size: 12px;
    svg { width: 14px; height: 14px; flex-shrink: 0; }
    b { font-weight: 680; }
  }
  .fail-code {
    font-size: 9.5px;
    color: #b16672;
    background: rgba(255, 255, 255, 0.6);
    border-radius: 5px;
    padding: 1px 5px;
  }
  .fail-meta {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 4px 6px;
    margin-top: 4px;
    font-size: 11px;
    > i { width: 3px; height: 3px; border-radius: 50%; background: #e4a8b0; }
    .can-retry { color: var(--success); font-weight: 650; }
    .no-retry { color: var(--danger); font-weight: 650; }
  }
  .fail-hint {
    margin-top: 4px;
    font-size: 11px;
    line-height: 1.65;
    color: #9e5a65;
  }
}
.ver-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 11px;
  padding-top: 10px;
  border-top: 1px solid var(--line-soft);
  .danger-text { color: var(--danger); &:hover:not(:disabled) { background: var(--danger-soft); } }
}
.ver-published {
  font-size: 10.5px;
  color: var(--faint);
  white-space: nowrap;
}

@media (max-width: 520px) {
  .ver-summary { grid-template-columns: 1fr 1fr; }
  .ver-time { width: 100%; margin-left: 0; }
}
</style>
