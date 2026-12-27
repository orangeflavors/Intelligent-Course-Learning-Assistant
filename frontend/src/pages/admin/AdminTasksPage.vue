<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  Check,
  Clock3,
  Copy,
  Eye,
  ListChecks,
  RefreshCw,
  RotateCcw,
  Search,
  ShieldCheck,
  TriangleAlert,
} from 'lucide-vue-next'
import { ElMessage } from 'element-plus'
import { adminApi, errorMessage } from '@/api'
import type { AdminCourseSummary, AdminIngestTask, TaskStage, TaskStatus } from '@/types'
import { failureCodeLabel, formatDateTime, formatDuration, taskStageLabel, taskStatusMeta } from '@/utils/format'
import AdminPager from '@/components/admin/AdminPager.vue'
import AdminDrawer from '@/components/admin/AdminDrawer.vue'

const route = useRoute()
const router = useRouter()

const filters = reactive({ status: '', stage: '', courseId: '', dateRange: null as Date[] | null })
const page = ref(1)
const pageSize = 20
const total = ref(0)
const totalPages = ref(0)
const items = ref<AdminIngestTask[]>([])
const loading = ref(false)
const error = ref('')
let listSeq = 0
let pollTimer: number | undefined
let pollCount = 0

const courses = ref<AdminCourseSummary[]>([])
const coursesLoading = ref(false)

const detailOpen = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const detail = ref<AdminIngestTask | null>(null)
const detailId = ref<string | null>(null)
const copiedId = ref('')

const hasActiveTask = computed(() => items.value.some((t) => t.status === 'QUEUED' || t.status === 'RUNNING'))
const courseName = (id: string) => courses.value.find((c) => c.id === id)?.name || `${id.slice(0, 8)}…`

onMounted(async () => {
  const q = route.query.courseId
  if (typeof q === 'string' && q) filters.courseId = q
  await Promise.all([loadCourses(), load(1)])
})
onBeforeUnmount(() => {
  if (pollTimer) window.clearTimeout(pollTimer)
  listSeq += 1
})

async function loadCourses() {
  coursesLoading.value = true
  try {
    const res = await adminApi.courses({ page: 1, pageSize: 100 })
    courses.value = res.items
  } catch {
    courses.value = []
  } finally {
    coursesLoading.value = false
  }
}

async function load(target = page.value) {
  if (pollTimer) {
    window.clearTimeout(pollTimer)
    pollTimer = undefined
  }
  loading.value = true
  error.value = ''
  const seq = ++listSeq
  try {
    const from = filters.dateRange?.[0]
    const to = filters.dateRange?.[1]
    const res = await adminApi.tasks({
      status: filters.status || undefined,
      stage: filters.stage || undefined,
      courseId: filters.courseId || undefined,
      createdFrom: from ? new Date(from).toISOString() : undefined,
      createdTo: to ? new Date(to).toISOString() : undefined,
      page: target,
      pageSize,
    })
    if (seq !== listSeq) return
    items.value = res.items
    page.value = res.page
    total.value = res.total
    totalPages.value = res.totalPages
    schedulePoll()
  } catch (err) {
    if (seq !== listSeq) return
    error.value = errorMessage(err, '任务列表加载失败，请稍后重试。')
  } finally {
    if (seq === listSeq) loading.value = false
  }
}

function schedulePoll() {
  if (!hasActiveTask.value || pollCount >= 45) return
  pollCount += 1
  pollTimer = window.setTimeout(() => {
    if (document.visibilityState === 'visible' && !loading.value) load(page.value)
    else schedulePoll()
  }, 4000)
}

function applyFilters() {
  pollCount = 0
  page.value = 1
  load(1)
}
function resetFilters() {
  filters.status = ''
  filters.stage = ''
  filters.courseId = ''
  filters.dateRange = null
  pollCount = 0
  page.value = 1
  load(1)
  if (route.query.courseId) router.replace({ path: route.path, query: {} })
}
function changePage(target: number) {
  pollCount = 0
  load(target)
}

async function copyText(text: string, key?: string) {
  try {
    if (navigator.clipboard?.writeText) await navigator.clipboard.writeText(text)
    else {
      const ta = document.createElement('textarea')
      ta.value = text
      ta.style.position = 'fixed'
      ta.style.opacity = '0'
      document.body.appendChild(ta)
      ta.select()
      document.execCommand('copy')
      document.body.removeChild(ta)
    }
    copiedId.value = key || text
    window.setTimeout(() => {
      if (copiedId.value === (key || text)) copiedId.value = ''
    }, 1600)
    ElMessage.success('已复制')
  } catch {
    ElMessage.warning('复制失败，请手动选择文本复制。')
  }
}

async function openDetail(task: AdminIngestTask) {
  detailOpen.value = true
  detailId.value = task.id
  detail.value = null
  detailError.value = ''
  detailLoading.value = true
  try {
    const res = await adminApi.task(task.id)
    if (detailId.value === task.id) detail.value = res
  } catch (err) {
    if (detailId.value === task.id) detailError.value = errorMessage(err, '任务详情加载失败，请稍后重试。')
  } finally {
    if (detailId.value === task.id) detailLoading.value = false
  }
}
function closeDetail() {
  detailOpen.value = false
  detailId.value = null
  detail.value = null
  detailError.value = ''
}

async function retryDetail() {
  const id = detailId.value
  if (!id) return
  detailLoading.value = true
  detailError.value = ''
  try {
    const res = await adminApi.task(id)
    if (detailId.value === id) detail.value = res
  } catch (err) {
    if (detailId.value === id) detailError.value = errorMessage(err, '任务详情加载失败，请稍后重试。')
  } finally {
    if (detailId.value === id) detailLoading.value = false
  }
}
</script>

<template>
  <div class="page-shell admin-page admin-tasks-page">
    <div class="page-head">
      <div class="page-head-main">
        <span class="eyebrow"><ListChecks />PLATFORM TASKS</span>
        <h1 class="page-title">平台任务</h1>
        <p class="page-sub">查看资料入库任务的阶段、进度与失败元数据，用于排查处理问题。管理端不展示资料标题、文件名、片段正文，也不提供资料下载。</p>
        <div class="admin-hero-line">
          <span><strong>{{ total }}</strong> 个任务</span><i></i>
          <span class="badge tone-violet"><ShieldCheck />无资料关联</span>
          <span v-if="hasActiveTask" class="badge tone-info"><span class="spinner" style="width: 10px; height: 10px"></span>有任务正在处理，自动刷新</span>
        </div>
      </div>
      <div class="page-actions">
        <button class="btn ghost" type="button" :disabled="loading" @click="load()"><RefreshCw :class="{ spin: loading }" />刷新</button>
      </div>
    </div>

    <div class="filter-card">
      <el-select v-model="filters.status" clearable placeholder="全部状态" class="filter-select" @change="applyFilters">
        <el-option label="排队中" value="QUEUED" />
        <el-option label="处理中" value="RUNNING" />
        <el-option label="已完成" value="SUCCEEDED" />
        <el-option label="失败" value="FAILED" />
        <el-option label="已取消" value="CANCELLED" />
      </el-select>
      <el-select v-model="filters.stage" clearable placeholder="全部阶段" class="filter-select" @change="applyFilters">
        <el-option label="排队" value="QUEUED" />
        <el-option label="解析与分段" value="PARSING" />
        <el-option label="向量化" value="EMBEDDING" />
        <el-option label="建索引" value="INDEXING" />
        <el-option label="完成" value="DONE" />
      </el-select>
      <el-select v-model="filters.courseId" clearable filterable placeholder="全部课程" class="filter-select wide" :loading="coursesLoading" @change="applyFilters">
        <el-option v-for="c in courses" :key="c.id" :label="c.name" :value="c.id" />
      </el-select>
      <el-date-picker
        v-model="filters.dateRange"
        class="filter-date"
        type="datetimerange"
        range-separator="至"
        start-placeholder="创建时间起"
        end-placeholder="创建时间止"
        :clearable="true"
        @change="applyFilters"
      />
      <div class="filter-actions">
        <button class="btn ghost sm" type="button" @click="resetFilters"><RotateCcw />重置</button>
        <button class="btn primary sm" type="button" :disabled="loading" @click="applyFilters"><Search />查询</button>
      </div>
    </div>

    <div v-if="error" class="card load-error-card">
      <div class="empty-icon"><TriangleAlert /></div>
      <h3>任务列表加载失败</h3>
      <p>{{ error }}</p>
      <button class="btn primary" type="button" @click="load()"><RefreshCw />重新加载</button>
    </div>

    <div v-else class="table-card">
      <div class="table-scroll">
        <table class="data-table">
          <thead>
            <tr>
              <th>任务</th>
              <th>课程</th>
              <th>版本</th>
              <th>尝试</th>
              <th>状态</th>
              <th>阶段 / 进度</th>
              <th>耗时</th>
              <th>创建时间</th>
              <th class="right">操作</th>
            </tr>
          </thead>
          <tbody v-if="loading && !items.length">
            <tr v-for="i in 5" :key="i">
              <td><div class="skeleton" style="height: 18px; width: 100px"></div></td>
              <td><div class="skeleton" style="height: 18px; width: 110px"></div></td>
              <td><div class="skeleton" style="height: 18px; width: 78px"></div></td>
              <td><div class="skeleton" style="height: 18px; width: 28px"></div></td>
              <td><div class="skeleton" style="height: 20px; width: 62px"></div></td>
              <td><div class="skeleton" style="height: 20px; width: 120px"></div></td>
              <td><div class="skeleton" style="height: 18px; width: 55px"></div></td>
              <td><div class="skeleton" style="height: 18px; width: 96px"></div></td>
              <td><div class="skeleton" style="height: 24px; width: 62px; margin-left: auto"></div></td>
            </tr>
          </tbody>
          <tbody v-else-if="items.length">
            <tr v-for="t in items" :key="t.id">
              <td>
                <div class="task-id-cell">
                  <span class="id-chip" :title="t.id">{{ t.id.slice(0, 8) }}…{{ t.id.slice(-4) }}</span>
                  <button class="copy-mini" type="button" title="复制任务号" @click="copyText(t.id, `task-${t.id}`)"><Check v-if="copiedId === `task-${t.id}`" /><Copy v-else /></button>
                </div>
              </td>
              <td><span class="cell-main" style="font-size: 12px; font-weight: 560">{{ courseName(t.courseId) }}</span></td>
              <td><span class="id-chip">{{ t.versionId.slice(0, 8) }}…</span></td>
              <td><span class="attempt-pill">#{{ t.attemptNo }}</span></td>
              <td><span class="badge" :class="`tone-${taskStatusMeta[t.status]?.tone || 'neutral'}`"><i class="dot"></i>{{ taskStatusMeta[t.status]?.label || t.status }}</span></td>
              <td>
                <div class="stage-cell">
                  <span class="stage-text">{{ taskStageLabel[t.stage] || t.stage }}</span>
                  <div class="progress-track"><i :class="`tone-${taskStatusMeta[t.status]?.tone || 'info'}`" :style="{ width: `${Math.max(0, Math.min(100, t.progress || 0))}%` }"></i></div>
                  <span class="stage-pct">{{ t.progress ?? 0 }}%</span>
                </div>
              </td>
              <td><span class="muted" style="font-size: 12px">{{ formatDuration(t.durationMs) }}</span></td>
              <td><span class="muted" style="font-size: 11.5px; white-space: nowrap">{{ formatDateTime(t.createdAt) }}</span></td>
              <td>
                <div class="row-actions">
                  <button class="btn text" type="button" @click="openDetail(t)"><Eye />详情</button>
                </div>
              </td>
            </tr>
          </tbody>
          <tbody v-else>
            <tr><td colspan="9"><div class="table-empty">没有符合筛选条件的任务。调整筛选条件或稍后再试。</div></td></tr>
          </tbody>
        </table>
      </div>
      <div v-if="items.length" class="table-foot">
        <AdminPager :page="page" :total="total" :total-pages="totalPages" :page-size="pageSize" :disabled="loading" @change="changePage" />
      </div>
    </div>

    <div class="page-foot-note">
      <ShieldCheck />
      <span>管理员任务视图仅含课程、版本、状态、阶段、进度、失败码与请求号；不展示 materialId、资料标题、版本号、原文件名或正文。教师请在“教学管理 → 入库任务”中处理本课任务。</span>
    </div>

    <AdminDrawer :open="detailOpen" title="任务详情" subtitle="平台任务元数据 · 不包含资料标题、文件名或正文" @close="closeDetail">
      <div v-if="detailLoading" class="detail-loading">
        <div class="skeleton" style="height: 100px; border-radius: 15px"></div>
        <div class="skeleton" style="height: 160px; border-radius: 15px"></div>
      </div>
      <div v-else-if="detailError" class="empty-state">
        <div class="empty-icon"><TriangleAlert /></div>
        <h3>任务详情加载失败</h3>
        <p>{{ detailError }}</p>
        <button v-if="detailId" class="btn outline" type="button" @click="retryDetail"><RefreshCw />重试</button>
      </div>
      <template v-else-if="detail">
        <div class="task-detail-head" :class="`tone-${taskStatusMeta[detail.status]?.tone || 'neutral'}`">
          <div class="task-head-icon"><ListChecks /></div>
          <div class="grow">
            <div class="row-wrap">
              <h3>任务 #{{ detail.id.slice(-8) }}</h3>
              <span class="badge" :class="`tone-${taskStatusMeta[detail.status]?.tone || 'neutral'}`"><i class="dot"></i>{{ taskStatusMeta[detail.status]?.label || detail.status }}</span>
              <span v-if="detail.status === 'RUNNING'" class="badge tone-info"><span class="spinner" style="width: 9px; height: 9px"></span>处理中</span>
            </div>
            <p>阶段：{{ taskStageLabel[detail.stage] || detail.stage }} · 进度 {{ detail.progress }}% · 第 {{ detail.attemptNo }} 次尝试</p>
            <div class="progress-track big"><i :class="`tone-${taskStatusMeta[detail.status]?.tone || 'info'}`" :style="{ width: `${Math.max(0, Math.min(100, detail.progress || 0))}%` }"></i></div>
          </div>
        </div>

        <div class="detail-section">
          <h3><ListChecks />任务元数据</h3>
          <div class="kv-grid">
            <div><dt>任务 ID</dt><dd class="mono">{{ detail.id }}</dd></div>
            <div><dt>任务 ID 复制</dt><dd><button class="btn text sm" type="button" style="padding-left: 0" @click="copyText(detail.id, 'detail-task')"><Check v-if="copiedId === 'detail-task'" /><Copy v-else />复制完整任务号</button></dd></div>
            <div><dt>课程 ID</dt><dd class="mono">{{ detail.courseId }} <span class="muted">· {{ courseName(detail.courseId) }}</span></dd></div>
            <div><dt>版本 ID</dt><dd class="mono">{{ detail.versionId }}</dd></div>
            <div><dt>尝试序号</dt><dd>第 {{ detail.attemptNo }} 次</dd></div>
            <div><dt>状态</dt><dd>{{ taskStatusMeta[detail.status]?.label || detail.status }}</dd></div>
            <div><dt>阶段</dt><dd>{{ taskStageLabel[detail.stage] || detail.stage }}（{{ detail.stage }}）</dd></div>
            <div><dt>进度</dt><dd>{{ detail.progress }}%</dd></div>
            <div><dt>可重试</dt><dd>{{ detail.retryable ? '是（教师可在教学管理重试）' : '否' }}</dd></div>
            <div><dt>请求号</dt><dd class="mono">{{ detail.requestId }}</dd></div>
            <div><dt>创建时间</dt><dd>{{ formatDateTime(detail.createdAt) }}</dd></div>
            <div><dt>开始时间</dt><dd>{{ formatDateTime(detail.startedAt) }}</dd></div>
            <div><dt>结束时间</dt><dd>{{ formatDateTime(detail.finishedAt) }}</dd></div>
            <div><dt>耗时</dt><dd>{{ formatDuration(detail.durationMs) }}</dd></div>
          </div>
        </div>

        <div v-if="detail.errorCode || detail.errorMessage" class="detail-section">
          <h3><TriangleAlert />失败信息（安全摘要）</h3>
          <div class="error-code-box">
            <div class="error-code-head"><span class="badge tone-danger">{{ detail.errorCode || 'TASK_FAILED' }}</span><b>{{ failureCodeLabel[detail.errorCode || ''] || detail.errorCode || '任务处理失败' }}</b></div>
            <p>{{ detail.errorMessage || '处理未能完成。请由授课教师在课程教学管理中查看失败阶段并决定是否重试。' }}</p>
          </div>
          <div class="detail-callout" style="margin-top: 10px"><ShieldCheck /><span>失败信息只包含安全短文本，不返回堆栈、内部路径、上游原始错误、文件内容或原始文件名。</span></div>
        </div>

        <div class="detail-section">
          <h3><ShieldCheck />排查提示</h3>
          <div class="detail-callout"><ShieldCheck /><span>请将任务号、请求号与失败码提供给授课教师，由教师在“教学管理 → 入库任务”中查看资料关联并执行重试。管理员不能读取资料标题或正文，也不能代替教师发布内容。</span></div>
        </div>
      </template>
      <template #footer>
        <button class="btn outline" type="button" @click="closeDetail">关闭</button>
        <button v-if="detail" class="btn primary" type="button" @click="copyText(detail.id, 'footer-task')"><Check v-if="copiedId === 'footer-task'" /><Copy v-else />复制任务号</button>
      </template>
    </AdminDrawer>
  </div>
</template>

<style scoped lang="scss">
.page-foot-note { display: flex; align-items: flex-start; gap: 6px; color: var(--faint); font-size: 10.5px; line-height: 1.7; margin-top: 14px; padding: 0 3px; svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 2px; color: var(--accent); } }
.load-error-card { display: flex; flex-direction: column; align-items: center; gap: 8px; padding: 42px 24px; text-align: center; color: var(--muted); .empty-icon { width: 52px; height: 52px; border-radius: 15px; background: var(--danger-soft); color: var(--danger); display: grid; place-items: center; svg { width: 24px; height: 24px; } } h3 { color: var(--ink-strong); font-size: 15px; } p { font-size: 12.5px; } .btn { margin-top: 7px; } }
.task-id-cell { display: inline-flex; align-items: center; gap: 3px; }
.attempt-pill { display: inline-flex; align-items: center; justify-content: center; min-width: 27px; height: 23px; padding: 0 6px; border-radius: 7px; background: var(--surface-2); border: 1px solid var(--line-soft); color: var(--muted); font-family: var(--font-mono); font-size: 10.5px; }
.stage-cell { display: flex; align-items: center; gap: 6px; min-width: 132px; .stage-text { font-size: 11px; color: var(--ink); font-weight: 520; white-space: nowrap; } .stage-pct { font-size: 10px; color: var(--muted); font-variant-numeric: tabular-nums; width: 30px; text-align: right; flex-shrink: 0; } }
.progress-track { flex: 1; height: 5px; border-radius: 5px; background: var(--surface-3); overflow: hidden; i { display: block; height: 100%; border-radius: 5px; background: var(--accent); min-width: 2px; transition: width 0.3s var(--ease); &.tone-success { background: var(--success); } &.tone-danger { background: var(--danger); } &.tone-info { background: var(--info); } &.tone-warning { background: var(--warning); } } &.big { height: 6px; margin-top: 9px; max-width: 400px; } }
.task-detail-head { display: flex; gap: 11px; align-items: flex-start; padding: 14px; border-radius: 15px; background: var(--gradient-soft); border: 1px solid #eae7fb; margin-bottom: 18px; .task-head-icon { width: 38px; height: 38px; border-radius: 11px; background: #fff; border: 1px solid var(--line); color: var(--accent); display: grid; place-items: center; flex-shrink: 0; svg { width: 19px; height: 19px; } } h3 { font-size: 16px; font-weight: 680; color: var(--ink-strong); } p { font-size: 11.5px; color: var(--muted); margin-top: 3px; } }
.detail-loading { display: flex; flex-direction: column; gap: 10px; }
.error-code-box { border: 1px solid var(--danger-line); background: #fffafa; border-radius: 13px; padding: 12px 13px; .error-code-head { display: flex; align-items: center; gap: 7px; flex-wrap: wrap; margin-bottom: 5px; b { font-size: 12.5px; color: #b53e51; font-weight: 650; } } p { font-size: 12px; color: #7e4a54; line-height: 1.7; } }
</style>
