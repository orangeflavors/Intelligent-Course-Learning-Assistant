<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  AlertCircle,
  ArrowLeft,
  Ban,
  ChevronRight,
  CircleCheck,
  CircleX,
  Clock3,
  Eye,
  ListChecks,
  ListTree,
  LoaderCircle,
  RefreshCw,
  RotateCcw,
  ScrollText,
  SearchX,
  X,
} from 'lucide-vue-next'
import { materialApi, newIdempotencyKey } from '@/api'
import type { IngestTask, MaterialSummary, Page } from '@/types'
import {
  failureCodeLabel,
  formatDateTime,
  formatDuration,
  taskStageLabel,
  taskStatusMeta,
} from '@/utils/format'
import CourseIcon from '@/components/CourseIcon.vue'
import TeacherErrorState from '@/components/teacher/TeacherErrorState.vue'
import TeacherPager from '@/components/teacher/TeacherPager.vue'
import TaskDetailDrawer from '@/components/teacher/TaskDetailDrawer.vue'
import { courseAccessCopy, useTeacherCourse } from '@/composables/useTeacherCourse'
import { taskPipeline } from '@/composables/useTeacherFormat'
import {
  isMaterialConflict,
  teacherErrorHeading,
  teacherErrorInfo,
  teacherErrorText,
  type TeacherErrorInfo,
} from '@/composables/useTeacherRequest'
import { useTeacherPolling } from '@/composables/useTeacherPolling'

const PAGE_SIZE = 20

const route = useRoute()
const router = useRouter()
const {
  courseId,
  course,
  loading: courseLoading,
  error: courseError,
  reload: reloadCourse,
  refreshSilently,
} = useTeacherCourse()

const filters = reactive({ status: '', stage: '', materialId: '', page: 1 })
const tasks = ref<Page<IngestTask> | null>(null)
const loading = ref(false)
const refreshing = ref(false)
const error = ref<TeacherErrorInfo | null>(null)
const actionError = ref<TeacherErrorInfo | null>(null)
const materialOptions = ref<MaterialSummary[]>([])
const retryingId = ref('')
const retryKeys = new Map<string, string>()
const detailOpen = ref(false)
const detailTask = ref<IngestTask | null>(null)
let seq = 0
let materialsSeq = 0

const taskItems = computed(() => tasks.value?.items ?? [])
const total = computed(() => tasks.value?.total ?? 0)
const totalPages = computed(() => tasks.value?.totalPages ?? 0)
const hasFilters = computed(() => !!(filters.status || filters.stage || filters.materialId))
const hasActiveTasks = computed(() => taskItems.value.some((t) => t.status === 'QUEUED' || t.status === 'RUNNING'))
const activeCount = computed(() => taskItems.value.filter((t) => t.status === 'QUEUED' || t.status === 'RUNNING').length)

const courseErrView = computed(() =>
  courseAccessCopy(courseError.value || teacherErrorInfo(new Error('课程不存在或不可访问。'), '课程不存在或不可访问。')),
)
const materialsPath = computed(() => `/teacher/courses/${courseId.value}/materials?tab=materials`)
const auditPath = computed(() => `/teacher/courses/${courseId.value}/audit`)

const TASK_ICONS: Record<string, typeof Clock3> = {
  QUEUED: Clock3,
  RUNNING: LoaderCircle,
  SUCCEEDED: CircleCheck,
  FAILED: CircleX,
  CANCELLED: Ban,
}

function taskIcon(status: IngestTask['status']) {
  return TASK_ICONS[status] || Clock3
}

async function loadTasks(options: { background?: boolean } = {}): Promise<void> {
  if (!courseId.value) return
  const mine = ++seq
  if (!options.background) {
    loading.value = true
    error.value = null
  }
  try {
    const params: Record<string, string | number> = { page: filters.page, pageSize: PAGE_SIZE }
    if (filters.status) params.status = filters.status
    if (filters.stage) params.stage = filters.stage
    if (filters.materialId) params.materialId = filters.materialId
    const res = await materialApi.tasks(courseId.value, params)
    if (mine !== seq) return
    if (filters.page > 1 && res.items.length === 0 && filters.page > res.totalPages) {
      filters.page = Math.max(1, res.totalPages)
      await loadTasks(options)
      return
    }
    if (filters.page > 1 && res.items.length === 0 && res.totalPages === 0) {
      filters.page = 1
      await loadTasks(options)
      return
    }
    tasks.value = res
    filters.page = res.page || filters.page
    error.value = null
  } catch (e) {
    if (mine !== seq) return
    const info = teacherErrorInfo(e, '入库任务加载失败，请稍后重试。')
    const accessLost = info.code === 'COURSE_DISABLED' || info.code === 'FORBIDDEN'
    if (options.background && tasks.value && !accessLost) return
    error.value = info
    if (accessLost) void reloadCourse()
  } finally {
    if (mine === seq) loading.value = false
  }
}

async function loadMaterialOptions(): Promise<void> {
  if (!courseId.value) return
  const mine = ++materialsSeq
  try {
    const res = await materialApi.list(courseId.value, { page: 1, pageSize: 100 })
    if (mine !== materialsSeq) return
    materialOptions.value = res.items
    if (filters.materialId && !res.items.some((m) => m.id === filters.materialId)) {
      // Keep the selected filter if the material is simply beyond the first 100 options.
    }
  } catch {
    if (mine !== materialsSeq) return
    materialOptions.value = []
  }
}

const { polling: pollRunning, autoStopped: pollStopped, restart: restartPoll } = useTeacherPolling({
  active: () => !!course.value && hasActiveTasks.value,
  task: async () => {
    await loadTasks({ background: true })
  },
  intervalMs: 3000,
  maxTicks: 40,
})

const readyCourseId = computed(() => course.value?.id || '')

watch(
  readyCourseId,
  (id) => {
    if (!id) return
    filters.status = ''
    filters.stage = ''
    filters.materialId = ''
    filters.page = 1
    tasks.value = null
    error.value = null
    actionError.value = null
    retryingId.value = ''
    retryKeys.clear()
    materialOptions.value = []
    if (detailOpen.value) {
      detailOpen.value = false
      detailTask.value = null
    }
    void loadTasks()
    void loadMaterialOptions()
  },
  { immediate: true },
)

function applyFilters(): void {
  actionError.value = null
  filters.page = 1
  void loadTasks()
}

function resetFilters(): void {
  filters.status = ''
  filters.stage = ''
  filters.materialId = ''
  filters.page = 1
  actionError.value = null
  void loadTasks()
}

function onPageChange(nextPage: number): void {
  if (loading.value || nextPage === filters.page) return
  filters.page = nextPage
  void loadTasks()
}

async function manualRefresh(): Promise<void> {
  if (loading.value || refreshing.value) return
  refreshing.value = true
  actionError.value = null
  try {
    await Promise.allSettled([loadTasks(), loadMaterialOptions(), refreshSilently()])
    restartPoll()
  } finally {
    refreshing.value = false
  }
}

async function retryTask(task: IngestTask): Promise<void> {
  if (retryingId.value) return
  actionError.value = null
  retryingId.value = task.id
  let key = retryKeys.get(task.id)
  if (!key) {
    key = newIdempotencyKey()
    retryKeys.set(task.id, key)
  }
  try {
    await materialApi.retry(task.versionId, key)
    retryKeys.delete(task.id)
    ElMessage.success('已重新入队，正在重新处理')
    await loadTasks()
    restartPoll()
  } catch (e) {
    const info = teacherErrorInfo(e, '重试没有成功，请稍后重试。')
    if (info.status > 0) retryKeys.delete(task.id)
    actionError.value = info
    if (isMaterialConflict(info) || info.status === 404) {
      await loadTasks()
      restartPoll()
    }
  } finally {
    retryingId.value = ''
  }
}

function openDetail(task: IngestTask): void {
  detailTask.value = task
  detailOpen.value = true
}

async function onDetailChanged(): Promise<void> {
  await loadTasks()
  restartPoll()
}

function goMaterials(): void {
  router.push(materialsPath.value).catch(() => undefined)
}
</script>

<template>
  <div class="page-shell teacher-tasks">
    <template v-if="courseLoading">
      <div class="page-skeleton" aria-label="正在加载入库任务">
        <div class="skeleton" style="height: 12px; width: 150px"></div>
        <div class="skeleton" style="height: 34px; width: 200px; margin-top: 15px"></div>
        <div class="skeleton" style="height: 14px; width: min(100%, 540px); margin-top: 12px"></div>
        <div class="skeleton" style="height: 64px; width: 100%; margin-top: 20px; border-radius: 17px"></div>
        <div class="skeleton" style="height: 66px; width: 100%; margin-top: 18px; border-radius: 16px"></div>
        <div class="skeleton" style="height: 112px; width: 100%; margin-top: 10px; border-radius: 17px"></div>
        <div class="skeleton" style="height: 112px; width: 100%; margin-top: 10px; border-radius: 17px"></div>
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
          <div class="eyebrow"><ListChecks />INGESTION TASKS</div>
          <h1 class="page-title">入库任务</h1>
          <p class="page-sub">
            跟踪资料解析、向量化与建索引进度。处理失败不影响当前生效版本，学生端仍使用已发布版本；可在此重试，或前往版本预览查看状态。
          </p>
          <div class="course-ribbon">
            <CourseIcon :name="course.name" size="md" />
            <div class="grow">
              <div class="course-name-row">
                <b :title="course.name">{{ course.name }}</b>
                <span class="badge" :class="course.status === 'ACTIVE' ? 'tone-success' : 'tone-neutral'">
                  <i class="dot"></i>{{ course.status === 'ACTIVE' ? '课程进行中' : '课程已停用' }}
                </span>
              </div>
              <span class="course-sub">入库任务与资料版本一一对应；每次重试都会新建任务并保留历史记录。</span>
            </div>
          </div>
        </div>
        <div class="page-actions">
          <RouterLink class="btn outline" :to="materialsPath"><ArrowLeft />返回教学管理</RouterLink>
          <RouterLink class="btn outline" :to="auditPath"><ScrollText />课程审计</RouterLink>
          <button type="button" class="btn ghost" :disabled="refreshing || loading" @click="manualRefresh">
            <RefreshCw :class="{ spin: refreshing || loading }" />{{ refreshing ? '刷新中…' : '刷新' }}
          </button>
        </div>
      </header>

      <!-- Pipeline legend + polling state -->
      <div class="pipeline-legend card">
        <div class="legend-copy">
          <span class="legend-title"><ListTree />入库流水线</span>
          <span class="legend-sub">排队 → 解析 → 向量化 → 索引 → 完成；任一步失败只影响该草稿版本。</span>
        </div>
        <div class="legend-steps" aria-hidden="true">
          <template v-for="(step, index) in taskPipeline" :key="step.stage">
            <span class="legend-step"><i>{{ index + 1 }}</i>{{ step.label }}</span>
            <ChevronRight v-if="index < taskPipeline.length - 1" />
          </template>
        </div>
        <span v-if="pollRunning" class="poll-chip"><LoaderCircle class="spin" />自动刷新中（每 3 秒）· {{ activeCount }} 个进行中</span>
        <span v-else-if="pollStopped && hasActiveTasks" class="poll-chip stopped">
          自动刷新已暂停
          <button type="button" class="link-btn" @click="manualRefresh"><RefreshCw />刷新并继续</button>
        </span>
      </div>

      <!-- Filters -->
      <div class="filter-card card">
        <div class="filter-grid">
          <div class="field">
            <label for="tasks-status">状态</label>
            <select id="tasks-status" v-model="filters.status" class="select-native" @change="applyFilters">
              <option value="">全部状态</option>
              <option v-for="(meta, key) in taskStatusMeta" :key="key" :value="key">{{ meta.label }}（{{ key }}）</option>
            </select>
          </div>
          <div class="field">
            <label for="tasks-stage">阶段</label>
            <select id="tasks-stage" v-model="filters.stage" class="select-native" @change="applyFilters">
              <option value="">全部阶段</option>
              <option v-for="(label, key) in taskStageLabel" :key="key" :value="key">{{ label }}（{{ key }}）</option>
            </select>
          </div>
          <div class="field">
            <label for="tasks-material">资料</label>
            <select id="tasks-material" v-model="filters.materialId" class="select-native" @change="applyFilters">
              <option value="">全部资料</option>
              <option v-for="m in materialOptions" :key="m.id" :value="m.id">{{ m.title }}</option>
            </select>
          </div>
          <div class="filter-actions">
            <button v-if="hasFilters" type="button" class="btn ghost" @click="resetFilters"><RotateCcw />重置筛选</button>
            <button type="button" class="btn outline" :disabled="loading" @click="applyFilters"><RefreshCw :class="{ spin: loading }" />应用</button>
          </div>
        </div>
        <p class="filter-hint">任务按创建时间倒序排列，每页 20 条。资料筛选项来自本课程未删除资料；若目标资料不在列表中，可从资料目录的“查看版本”进入预览。</p>
      </div>

      <div v-if="actionError" class="form-error action-error" role="alert">
        <AlertCircle />
        <div class="grow">
          <b>{{ teacherErrorHeading(actionError, '重试没有成功') }}</b>
          <p>{{ teacherErrorText(actionError) }}</p>
          <span v-if="actionError.requestId" class="req-line">
            <span class="faint">请求号</span><span class="mono request-id">{{ actionError.requestId }}</span>
          </span>
        </div>
        <button type="button" class="icon-btn" aria-label="关闭错误提示" @click="actionError = null"><X /></button>
      </div>

      <div class="list-summary">
        <span><b>{{ tasks ? total : '—' }}</b> 条任务<template v-if="hasFilters"> · 已应用筛选</template></span>
        <span class="list-sort"><Clock3 />按创建时间倒序</span>
        <span v-if="hasActiveTasks" class="summary-tip"><LoaderCircle class="spin" />有 {{ activeCount }} 个任务进行中</span>
      </div>

      <!-- Loading / error / empty / list -->
      <div v-if="loading && !tasks" class="task-list" aria-label="正在加载入库任务">
        <div v-for="i in 3" :key="i" class="task-card card task-skeleton">
          <div class="skeleton" style="width: 38px; height: 38px; border-radius: 12px; flex-shrink: 0"></div>
          <div class="grow">
            <div class="skeleton" style="height: 15px; width: 40%"></div>
            <div class="skeleton" style="height: 10px; width: 62%; margin-top: 9px"></div>
            <div class="skeleton" style="height: 6px; width: 80%; margin-top: 12px"></div>
          </div>
          <div class="skeleton" style="height: 30px; width: 140px; border-radius: 9px"></div>
        </div>
      </div>

      <TeacherErrorState
        v-else-if="error"
        compact
        title="入库任务加载失败"
        :message="teacherErrorText(error)"
        :code="error.code"
        :request-id="error.requestId"
        tone="error"
      >
        <button type="button" class="btn primary sm" @click="loadTasks()"><RefreshCw />重新加载</button>
        <button v-if="hasFilters" type="button" class="btn outline sm" @click="resetFilters">重置筛选</button>
      </TeacherErrorState>

      <div v-else-if="!taskItems.length" class="empty-state card task-empty">
        <div class="empty-icon"><SearchX v-if="hasFilters" /><ListChecks v-else /></div>
        <h3>{{ hasFilters ? '没有符合条件的任务' : '还没有入库任务' }}</h3>
        <p v-if="hasFilters">尝试切换状态或阶段，或清空资料筛选；任务列表按创建时间倒序排列，每页 20 条。</p>
        <p v-else>上传资料后，解析、向量化与建索引任务会自动出现在这里。处理失败不影响当前生效版本，可重试或回到资料工作台处理。</p>
        <div class="empty-actions">
          <button v-if="hasFilters" type="button" class="btn primary" @click="resetFilters"><X />清空筛选</button>
          <RouterLink v-else class="btn primary" :to="materialsPath"><ArrowLeft />去资料目录上传资料</RouterLink>
        </div>
      </div>

      <template v-else>
        <div class="task-list" :class="{ 'is-loading': loading }" :aria-busy="loading">
          <article v-for="task in taskItems" :key="task.id" class="task-card card">
            <button
              type="button"
              class="task-open"
              :aria-label="`查看任务详情：${task.materialTitle || '入库任务'}${task.versionNo != null ? ` v${task.versionNo}` : ''}`"
              @click="openDetail(task)"
            >
              <span class="task-ico" :class="`tone-${taskStatusMeta[task.status]?.tone || 'neutral'}`" aria-hidden="true">
                <component :is="taskIcon(task.status)" :class="{ spin: task.status === 'RUNNING' }" />
              </span>
              <span class="task-body">
                <span class="task-top">
                  <b class="task-title">{{ task.materialTitle || '未知资料' }}</b>
                  <span v-if="task.versionNo != null" class="version-chip">v{{ task.versionNo }}</span>
                  <span class="badge" :class="`tone-${taskStatusMeta[task.status]?.tone || 'neutral'}`">
                    <i class="dot"></i>{{ taskStatusMeta[task.status]?.label || task.status }}
                  </span>
                  <span v-if="task.status === 'FAILED' && task.errorCode" class="error-badge">
                    {{ failureCodeLabel[task.errorCode] || task.errorCode }}
                  </span>
                  <span v-if="task.status === 'SUCCEEDED'" class="badge tone-violet">待预览发布</span>
                </span>

                <span class="task-meta">
                  <span>任务 <span class="mono">{{ task.id.slice(0, 12) }}…</span></span>
                  <i aria-hidden="true"></i>
                  <span>第 {{ task.attemptNo }} 次尝试</span>
                  <i aria-hidden="true"></i>
                  <span v-if="task.startedAt">开始 {{ formatDateTime(task.startedAt) }}</span>
                  <span v-else>创建 {{ formatDateTime(task.createdAt) }}</span>
                  <template v-if="task.durationMs != null">
                    <i aria-hidden="true"></i>
                    <span>耗时 {{ formatDuration(task.durationMs) }}</span>
                  </template>
                  <template v-if="task.status === 'QUEUED'">
                    <i aria-hidden="true"></i>
                    <span>等待处理</span>
                  </template>
                </span>

                <span class="task-progress-row">
                  <span class="stage-chip"><span class="stage-dot" :class="`tone-${taskStatusMeta[task.status]?.tone || 'neutral'}`"></span>{{ taskStageLabel[task.stage] || task.stage }}</span>
                  <span class="progress-track" aria-hidden="true">
                    <span
                      class="progress-fill"
                      :class="`tone-${taskStatusMeta[task.status]?.tone || 'neutral'}`"
                      :style="{ width: `${Math.max(0, Math.min(100, task.progress))}%` }"
                    ></span>
                  </span>
                  <span class="progress-val">{{ task.progress }}%</span>
                </span>

                <span v-if="task.status === 'FAILED' && task.errorMessage" class="task-error-line">
                  <AlertCircle />{{ task.errorMessage }}
                </span>
              </span>
            </button>

            <div class="task-actions">
              <button
                v-if="task.status === 'FAILED' && task.retryable"
                type="button"
                class="btn soft sm"
                :disabled="!!retryingId"
                @click="retryTask(task)"
              >
                <LoaderCircle v-if="retryingId === task.id" class="spin" />
                <RotateCcw v-else />
                {{ retryingId === task.id ? '重试中…' : '重试' }}
              </button>
              <button type="button" class="btn outline sm" @click="openDetail(task)"><Eye />详情</button>
              <RouterLink class="btn ghost sm" :to="`/teacher/versions/${task.versionId}/preview`"><Eye />查看版本</RouterLink>
            </div>
          </article>
        </div>

        <TeacherPager
          :page="filters.page"
          :page-size="PAGE_SIZE"
          :total="total"
          :total-pages="totalPages"
          :disabled="loading"
          @change="onPageChange"
        />
      </template>

      <p class="pane-footnote">
        <AlertCircle />
        <span>“处理失败”只表示本次入库未完成：当前生效版本与历史发布内容不受影响。不可重试的失败需删除该版本并上传修正文件；可重试失败受最新版本与活动任务约束。</span>
      </p>

      <TaskDetailDrawer v-model="detailOpen" :task="detailTask" @changed="onDetailChanged" />
    </template>
  </div>
</template>

<style scoped lang="scss">
.teacher-tasks {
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
  max-width: 720px;
}
.course-name-row {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
  b { font-size: 15px; font-weight: 680; color: var(--ink-strong); }
}
.course-sub { display: block; margin-top: 2px; color: var(--muted); font-size: 11.5px; line-height: 1.6; }

.pipeline-legend {
  display: flex;
  align-items: center;
  gap: 9px 14px;
  flex-wrap: wrap;
  padding: 10px 13px;
  margin-top: 18px;
  border-radius: 14px;
  background: linear-gradient(140deg, #fbfaff 0%, #ffffff 75%);
}
.legend-copy { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.legend-title {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  font-weight: 680;
  color: var(--ink-strong);
  svg { width: 15px; height: 15px; color: var(--accent); }
}
.legend-sub { font-size: 11px; color: var(--muted); line-height: 1.5; }
.legend-steps {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  flex-wrap: wrap;
  > svg { width: 11px; height: 11px; color: var(--faint); }
}
.legend-step {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 10.5px;
  color: var(--muted);
  i {
    width: 16px;
    height: 16px;
    border-radius: 50%;
    display: grid;
    place-items: center;
    background: var(--accent-soft);
    color: var(--accent-strong);
    font-style: normal;
    font-size: 9px;
    font-weight: 700;
  }
}
.poll-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  margin-left: auto;
  padding: 3px 9px;
  border-radius: 999px;
  background: var(--accent-soft);
  border: 1px solid var(--accent-line);
  color: var(--accent-strong);
  font-size: 10.5px;
  line-height: 1.5;
  svg { width: 12px; height: 12px; }
  &.stopped { background: var(--warning-soft); border-color: var(--warning-line); color: var(--warning); }
  .link-btn { font-size: 10.5px; }
}

.filter-card {
  margin-top: 11px;
  padding: 13px 14px 10px;
  border-radius: 16px;
}
.filter-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr)) auto;
  gap: 10px;
  align-items: end;
  .field > label { font-size: 11px; color: var(--muted); font-weight: 600; }
  .select-native { min-height: 36px; font-size: 12.5px; padding: 6px 30px 6px 10px; }
}
.filter-actions {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  justify-content: flex-end;
  flex-wrap: wrap;
  .btn { min-height: 36px; font-size: 12.5px; }
}
.filter-hint {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px solid var(--line-soft);
  color: var(--faint);
  font-size: 10.5px;
  line-height: 1.65;
}
.action-error {
  margin-top: 11px;
  align-items: flex-start;
  > svg { flex-shrink: 0; margin-top: 2px; }
  b { display: block; font-size: 12.5px; }
  p { font-size: 12px; line-height: 1.65; margin-top: 1px; }
  .req-line { display: inline-flex; align-items: center; gap: 4px; font-size: 10.5px; margin-top: 4px; }
}
.list-summary {
  display: flex;
  align-items: center;
  gap: 6px 14px;
  flex-wrap: wrap;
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
  font-size: 11px;
  svg { width: 12px; height: 12px; }
}
.summary-tip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-left: auto;
  color: var(--accent-strong);
  font-size: 11px;
  svg { width: 12px; height: 12px; }
}
.task-list {
  display: flex;
  flex-direction: column;
  gap: 9px;
  transition: opacity 0.18s var(--ease);
  &.is-loading { opacity: 0.62; }
}
.task-card {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 12px 13px 12px 12px;
  border-radius: 17px;
  transition: border-color 0.18s var(--ease), box-shadow 0.18s var(--ease);
  &:hover { border-color: var(--accent-line); box-shadow: var(--shadow-sm); }
}
.task-open {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: flex-start;
  gap: 11px;
  text-align: left;
  padding: 3px 4px;
  border-radius: 11px;
  color: var(--ink);
  cursor: pointer;
  &:focus-visible { outline: 3px solid rgba(101, 86, 234, 0.32); outline-offset: 2px; }
}
.task-ico {
  width: 38px;
  height: 38px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  background: var(--neutral-soft);
  color: var(--neutral);
  border: 1px solid var(--neutral-line);
  svg { width: 19px; height: 19px; }
  &.tone-info { background: var(--info-soft); color: var(--info); border-color: var(--info-line); }
  &.tone-success { background: var(--success-soft); color: var(--success); border-color: var(--success-line); }
  &.tone-danger { background: var(--danger-soft); color: var(--danger); border-color: var(--danger-line); }
}
.task-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.task-top {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 6px;
}
.task-title {
  font-size: 14.5px;
  font-weight: 680;
  color: var(--ink-strong);
  line-height: 1.45;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 100%;
}
.version-chip {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 1px 7px;
  border-radius: 7px;
  background: var(--accent-soft);
  border: 1px solid var(--accent-line);
  color: var(--accent-strong);
  font-family: var(--font-mono);
  font-size: 10.5px;
  font-weight: 650;
}
.error-badge {
  display: inline-flex;
  align-items: center;
  padding: 2px 7px;
  border-radius: 7px;
  background: rgba(214, 76, 96, 0.09);
  color: var(--danger);
  font-size: 10.5px;
  font-weight: 650;
  white-space: nowrap;
}
.task-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 3px 7px;
  color: var(--muted);
  font-size: 11px;
  line-height: 1.55;
  > i { width: 3px; height: 3px; border-radius: 50%; background: var(--line-strong); }
  .mono { font-size: 10.5px; color: var(--ink); }
}
.task-progress-row {
  display: flex;
  align-items: center;
  gap: 7px;
  margin-top: 1px;
}
.stage-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
  font-size: 10.5px;
  font-weight: 600;
  color: var(--ink);
  white-space: nowrap;
}
.stage-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--neutral);
  &.tone-info { background: var(--info); }
  &.tone-success { background: var(--success); }
  &.tone-danger { background: var(--danger); }
}
.progress-track {
  flex: 1;
  max-width: 270px;
  height: 5px;
  border-radius: 999px;
  background: var(--surface-3);
  overflow: hidden;
}
.progress-fill {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: var(--accent);
  transition: width 0.3s var(--ease);
  &.tone-info { background: var(--info); }
  &.tone-success { background: var(--success); }
  &.tone-danger { background: var(--danger); }
  &.tone-neutral { background: #b7bdce; }
}
.progress-val {
  font-size: 10.5px;
  font-weight: 650;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
  min-width: 31px;
}
.task-error-line {
  display: flex;
  align-items: flex-start;
  gap: 4px;
  margin-top: 2px;
  color: #a33f50;
  font-size: 11px;
  line-height: 1.6;
  overflow-wrap: anywhere;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  svg { width: 12px; height: 12px; flex-shrink: 0; margin-top: 2px; }
}
.task-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 4px;
  flex-shrink: 0;
  max-width: 240px;
  .btn { min-height: 30px; font-size: 12px; padding: 4px 8px; }
}
.task-skeleton { padding: 16px 14px; }
.task-empty { padding: 42px 24px; }
.pane-footnote {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin-top: 10px;
  padding: 0 3px;
  color: var(--faint);
  font-size: 11px;
  line-height: 1.7;
  svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 2px; color: var(--accent); }
}
.req-line { display: inline-flex; align-items: center; gap: 4px; }

@media (max-width: 1050px) {
  .filter-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .filter-actions { grid-column: 1 / -1; justify-content: flex-start; }
  .task-actions { max-width: 200px; }
}
@media (max-width: 800px) {
  .task-card { flex-wrap: wrap; }
  .task-open { flex-basis: 100%; }
  .task-actions { max-width: none; width: 100%; justify-content: flex-end; padding-right: 4px; }
  .poll-chip { margin-left: 0; }
  .summary-tip { margin-left: 0; }
}
@media (max-width: 560px) {
  .filter-grid { grid-template-columns: 1fr; }
  .task-title { white-space: normal; }
}
</style>
