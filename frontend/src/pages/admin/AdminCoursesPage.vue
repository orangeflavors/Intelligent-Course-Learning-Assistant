<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  ArrowUpRight,
  BookOpen,
  CalendarDays,
  Eye,
  FolderOpen,
  Layers,
  ListChecks,
  RefreshCw,
  RotateCcw,
  Search,
  ShieldCheck,
  ShieldOff,
  TriangleAlert,
  Users,
} from 'lucide-vue-next'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminApi, ApiError, errorMessage } from '@/api'
import type { AdminCourseDetail, AdminCourseSummary } from '@/types'
import { formatDate, formatDateTime, taskStageLabel, taskStatusMeta } from '@/utils/format'
import AdminPager from '@/components/admin/AdminPager.vue'
import AdminDrawer from '@/components/admin/AdminDrawer.vue'
import CourseIcon from '@/components/CourseIcon.vue'

const router = useRouter()

const filters = reactive({ status: '', keyword: '' })
const page = ref(1)
const pageSize = 20
const total = ref(0)
const totalPages = ref(0)
const items = ref<AdminCourseSummary[]>([])
const loading = ref(false)
const error = ref('')
let listSeq = 0

const detailOpen = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const detail = ref<AdminCourseDetail | null>(null)
const detailId = ref<string | null>(null)

onMounted(() => load())

async function load(target = page.value) {
  loading.value = true
  error.value = ''
  const seq = ++listSeq
  try {
    const res = await adminApi.courses({ status: filters.status || undefined, keyword: filters.keyword.trim() || undefined, page: target, pageSize })
    if (seq !== listSeq) return
    items.value = res.items
    page.value = res.page
    total.value = res.total
    totalPages.value = res.totalPages
  } catch (err) {
    if (seq !== listSeq) return
    error.value = errorMessage(err, '课程列表加载失败，请稍后重试。')
  } finally {
    if (seq === listSeq) loading.value = false
  }
}

function applyFilters() {
  page.value = 1
  load(1)
}
function resetFilters() {
  filters.status = ''
  filters.keyword = ''
  page.value = 1
  load(1)
}
function changePage(target: number) {
  load(target)
}

async function openDetail(course: AdminCourseSummary) {
  detailOpen.value = true
  detailId.value = course.id
  await loadDetail(course.id)
}
async function loadDetail(courseId: string) {
  detailLoading.value = true
  detailError.value = ''
  detail.value = null
  try {
    const res = await adminApi.course(courseId)
    if (detailId.value === courseId) detail.value = res
  } catch (err) {
    if (detailId.value === courseId) detailError.value = errorMessage(err, '课程元数据加载失败，请稍后重试。')
  } finally {
    if (detailId.value === courseId) detailLoading.value = false
  }
}
function closeDetail() {
  detailOpen.value = false
  detailId.value = null
  detail.value = null
  detailError.value = ''
}

async function toggleStatus(course: AdminCourseSummary) {
  const disabling = course.status === 'ACTIVE'
  let reason = ''
  if (disabling) {
    try {
      const result = await ElMessageBox.prompt(
        `停用「${course.name}」后，课程成员将立即无法访问资料、检索、问答与教学管理；进行中的回答会停止，原活动尝试不会恢复。停用不会删除数据或撤销邀请码。`,
        '停用课程',
        {
          confirmButtonText: '确认停用',
          cancelButtonText: '取消',
          inputPlaceholder: '停用原因（选填，最多 200 字）',
          inputValidator: (value) => {
            if (!value) return true
            return Array.from(value).length <= 200 || '停用原因不能超过 200 个字符。'
          },
        },
      )
      reason = (result.value || '').trim()
    } catch {
      return
    }
  } else {
    try {
      await ElMessageBox.confirm(`恢复「${course.name}」后，原有效成员将恢复课程访问；停用期间中止的活动回答不会自动继续。`, '恢复课程', {
        type: 'info',
        confirmButtonText: '恢复课程',
        cancelButtonText: '取消',
      })
    } catch {
      return
    }
  }
  try {
    await adminApi.updateCourseStatus(course.id, { status: disabling ? 'DISABLED' : 'ACTIVE', ...(reason ? { reason } : {}) })
    ElMessage.success(disabling ? '课程已停用，成员访问已即时受限。' : '课程已恢复，原有效成员可重新访问。')
    await load()
    if (detailOpen.value && detailId.value === course.id) await loadDetail(course.id)
  } catch (err) {
    ElMessage.error(errorMessage(err, '更新课程状态失败，请稍后重试。'))
    if (err instanceof ApiError && err.status === 409) await load()
  }
}

function viewTasks(courseId: string) {
  detailOpen.value = false
  router.push({ path: '/admin/tasks', query: { courseId } })
}
</script>

<template>
  <div class="page-shell admin-page courses-admin-page">
    <div class="page-head">
      <div class="page-head-main">
        <span class="eyebrow"><Layers />COURSE GOVERNANCE</span>
        <h1 class="page-title">课程治理</h1>
        <p class="page-sub">查看课程元数据与运行摘要，停用或恢复违规课程。管理员不创建课程、不指派教师，也不能读取知识库正文、资料标题、检索结果或问答内容。</p>
        <div class="admin-hero-line">
          <span><strong>{{ total }}</strong> 门课程</span><i></i>
          <span class="badge tone-violet"><ShieldCheck />仅元数据</span>
          <span>停用立即生效，可随时恢复</span>
        </div>
      </div>
      <div class="page-actions">
        <button class="btn ghost" type="button" :disabled="loading" @click="load()"><RefreshCw :class="{ spin: loading }" />刷新</button>
      </div>
    </div>

    <div class="filter-card">
      <div class="filter-search">
        <Search />
        <input v-model="filters.keyword" class="input" type="search" placeholder="搜索课程名称…" maxlength="100" @keyup.enter="applyFilters" />
      </div>
      <el-select v-model="filters.status" clearable placeholder="全部状态" class="filter-select" @change="applyFilters">
        <el-option label="正常开放" value="ACTIVE" />
        <el-option label="已停用" value="DISABLED" />
      </el-select>
      <div class="filter-actions">
        <button class="btn ghost sm" type="button" @click="resetFilters"><RotateCcw />重置</button>
        <button class="btn primary sm" type="button" :disabled="loading" @click="applyFilters"><Search />查询</button>
      </div>
    </div>

    <div v-if="error" class="card load-error-card">
      <div class="empty-icon"><TriangleAlert /></div>
      <h3>课程列表加载失败</h3>
      <p>{{ error }}</p>
      <button class="btn primary" type="button" @click="load()"><RefreshCw />重新加载</button>
    </div>

    <div v-else class="table-card">
      <div class="table-scroll">
        <table class="data-table">
          <thead>
            <tr>
              <th>课程</th>
              <th>授课教师</th>
              <th>学生数</th>
              <th>内容概况</th>
              <th>状态</th>
              <th>最近更新</th>
              <th class="right">操作</th>
            </tr>
          </thead>
          <tbody v-if="loading && !items.length">
            <tr v-for="i in 5" :key="i">
              <td><div class="skeleton" style="height: 34px; width: 220px"></div></td>
              <td><div class="skeleton" style="height: 18px; width: 70px"></div></td>
              <td><div class="skeleton" style="height: 18px; width: 34px"></div></td>
              <td><div class="skeleton" style="height: 18px; width: 120px"></div></td>
              <td><div class="skeleton" style="height: 20px; width: 58px"></div></td>
              <td><div class="skeleton" style="height: 18px; width: 95px"></div></td>
              <td><div class="skeleton" style="height: 24px; width: 130px; margin-left: auto"></div></td>
            </tr>
          </tbody>
          <tbody v-else-if="items.length">
            <tr v-for="c in items" :key="c.id">
              <td>
                <div class="cell-identity">
                  <CourseIcon :name="c.name" size="sm" />
                  <div class="identity-text">
                    <span class="cell-main">{{ c.name }}</span>
                    <span class="cell-sub">{{ c.description || '暂无课程说明' }}</span>
                  </div>
                </div>
              </td>
              <td>
                <span class="cell-main" style="font-size: 12px">{{ c.teacher?.displayName || '—' }}</span>
                <div class="cell-sub">{{ c.id.slice(0, 8) }}…</div>
              </td>
              <td><span class="cell-main" style="font-size: 13px">{{ c.memberCount }}</span></td>
              <td>
                <div class="content-counts"><span><FolderOpen />{{ c.knowledgeBaseCount }} 知识库</span><span><BookOpen />{{ c.materialCount }} 资料</span></div>
              </td>
              <td>
                <span class="badge" :class="c.status === 'ACTIVE' ? 'tone-success' : 'tone-warning'"><i class="dot"></i>{{ c.status === 'ACTIVE' ? '正常开放' : '已停用' }}</span>
              </td>
              <td><span class="muted" style="font-size: 12px">{{ formatDate(c.updatedAt) }}</span></td>
              <td>
                <div class="row-actions">
                  <button class="btn text" type="button" @click="openDetail(c)"><Eye />详情</button>
                  <button v-if="c.status === 'ACTIVE'" class="btn text danger" type="button" @click="toggleStatus(c)"><ShieldOff />停用</button>
                  <button v-else class="btn text" type="button" @click="toggleStatus(c)"><ShieldCheck />恢复</button>
                </div>
              </td>
            </tr>
          </tbody>
          <tbody v-else>
            <tr><td colspan="7"><div class="table-empty">没有符合筛选条件的课程。</div></td></tr>
          </tbody>
        </table>
      </div>
      <div v-if="items.length" class="table-foot">
        <AdminPager :page="page" :total="total" :total-pages="totalPages" :page-size="pageSize" :disabled="loading" @change="changePage" />
      </div>
    </div>

    <div class="page-foot-note">
      <ShieldCheck />
      <span>停用课程不会删除资料、任务或邀请码；恢复后原成员可继续访问。管理端只展示知识库名称与计数，不提供资料标题、片段或原文入口。</span>
    </div>

    <AdminDrawer :open="detailOpen" title="课程元数据" subtitle="只读治理信息 · 不含资料标题、片段、检索结果或问答内容" wide @close="closeDetail">
      <div v-if="detailLoading" class="detail-loading">
        <div class="skeleton" style="height: 84px; border-radius: 15px"></div>
        <div class="skeleton" style="height: 150px; border-radius: 15px"></div>
        <div class="skeleton" style="height: 140px; border-radius: 15px"></div>
      </div>
      <div v-else-if="detailError" class="empty-state">
        <div class="empty-icon"><TriangleAlert /></div>
        <h3>课程元数据加载失败</h3>
        <p>{{ detailError }}</p>
        <button v-if="detailId" class="btn outline" type="button" @click="loadDetail(detailId)"><RefreshCw />重试</button>
      </div>
      <template v-else-if="detail">
        <div class="course-detail-head">
          <CourseIcon :name="detail.name" size="lg" />
          <div class="grow">
            <h3>{{ detail.name }}</h3>
            <p>{{ detail.description || '暂无课程说明' }}</p>
            <div class="row-wrap" style="margin-top: 8px">
              <span class="badge" :class="detail.status === 'ACTIVE' ? 'tone-success' : 'tone-warning'"><i class="dot"></i>{{ detail.status === 'ACTIVE' ? '正常开放' : '已停用' }}</span>
              <span class="badge tone-violet">授课教师：{{ detail.teacher?.displayName }}</span>
            </div>
          </div>
        </div>

        <div class="detail-section">
          <h3><Layers />治理元数据</h3>
          <div class="kv-grid">
            <div><dt>课程 ID</dt><dd class="mono">{{ detail.id }}</dd></div>
            <div><dt>创建时间</dt><dd>{{ formatDateTime(detail.createdAt) }}</dd></div>
            <div><dt>最近更新</dt><dd>{{ formatDateTime(detail.updatedAt) }}</dd></div>
            <div><dt>学生成员数</dt><dd>{{ detail.memberCount }}</dd></div>
            <div><dt>知识库数</dt><dd>{{ detail.knowledgeBaseCount }}</dd></div>
            <div><dt>未删除资料数</dt><dd>{{ detail.materialCount }}</dd></div>
            <div v-if="detail.disabledAt"><dt>停用时间</dt><dd>{{ formatDateTime(detail.disabledAt) }}</dd></div>
            <div v-if="detail.disabledReason"><dt>停用原因</dt><dd>{{ detail.disabledReason }}</dd></div>
          </div>
        </div>

        <div class="detail-section">
          <h3><FolderOpen />知识库（仅名称与计数）</h3>
          <div v-if="detail.knowledgeBases?.length" class="kb-meta-list">
            <div v-for="kb in detail.knowledgeBases" :key="kb.id" class="rel-card">
              <span class="rel-ico"><FolderOpen /></span>
              <div class="rel-main"><b>{{ kb.name }}</b><small>未删除资料 {{ kb.materialCount }} 份</small></div>
              <span class="badge tone-neutral">{{ kb.materialCount }} 份</span>
            </div>
          </div>
          <div v-else class="detail-callout"><FolderOpen /><span>本课程尚未创建知识库，或知识库已全部删除。</span></div>
        </div>

        <div class="detail-section">
          <h3><ListChecks />入库任务摘要</h3>
          <div class="task-summary-grid">
            <div class="task-sum-card"><span class="q-ico" style="background: var(--neutral-soft); color: var(--neutral)"><ListChecks /></span><div><b>{{ detail.taskSummary?.queued ?? 0 }}</b><small>排队中</small></div></div>
            <div class="task-sum-card"><span class="q-ico" style="background: var(--info-soft); color: var(--info)"><RefreshCw /></span><div><b>{{ detail.taskSummary?.running ?? 0 }}</b><small>处理中</small></div></div>
            <div class="task-sum-card"><span class="q-ico" style="background: var(--danger-soft); color: var(--danger)"><TriangleAlert /></span><div><b>{{ detail.taskSummary?.failed ?? 0 }}</b><small>失败</small></div></div>
          </div>
          <div class="detail-callout" style="margin-top: 10px"><ShieldCheck /><span>任务详情仅展示处理阶段、进度、失败码与请求号，不包含资料标题或原文。可前往平台任务页查看。</span></div>
        </div>

        <div class="detail-section">
          <h3><ShieldCheck />治理边界</h3>
          <div class="detail-callout"><ShieldCheck /><span>管理员不能创建课程、指派教师、添加成员或读取正文。停用课程只改可见性并停止活动回答，不删除数据；恢复后资料按当前状态开放。</span></div>
        </div>
      </template>
      <template #footer>
        <button class="btn outline" type="button" @click="closeDetail">关闭</button>
        <template v-if="detail">
          <button class="btn outline" type="button" @click="viewTasks(detail.id)"><ListChecks />查看相关任务</button>
          <button v-if="detail.status === 'ACTIVE'" class="btn danger-soft" type="button" @click="toggleStatus(detail)"><ShieldOff />停用课程</button>
          <button v-else class="btn primary" type="button" @click="toggleStatus(detail)"><ShieldCheck />恢复课程</button>
        </template>
      </template>
    </AdminDrawer>
  </div>
</template>

<style scoped lang="scss">
.content-counts { display: flex; flex-wrap: wrap; gap: 3px 9px; color: var(--muted); font-size: 10.5px; span { display: inline-flex; align-items: center; gap: 3px; white-space: nowrap; } svg { width: 11px; height: 11px; color: #a6a9bd; } }
.page-foot-note { display: flex; align-items: flex-start; gap: 6px; color: var(--faint); font-size: 10.5px; line-height: 1.7; margin-top: 14px; padding: 0 3px; svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 2px; color: var(--accent); } }
.load-error-card { display: flex; flex-direction: column; align-items: center; gap: 8px; padding: 42px 24px; text-align: center; color: var(--muted); .empty-icon { width: 52px; height: 52px; border-radius: 15px; background: var(--danger-soft); color: var(--danger); display: grid; place-items: center; svg { width: 24px; height: 24px; } } h3 { color: var(--ink-strong); font-size: 15px; } p { font-size: 12.5px; } .btn { margin-top: 7px; } }
.course-detail-head { display: flex; gap: 12px; align-items: flex-start; padding: 14px; border-radius: 15px; background: var(--gradient-soft); border: 1px solid #eae7fb; margin-bottom: 18px; h3 { font-size: 17px; font-weight: 680; color: var(--ink-strong); } p { font-size: 11.5px; color: var(--muted); line-height: 1.7; margin-top: 3px; } }
.detail-loading { display: flex; flex-direction: column; gap: 10px; }
.kb-meta-list { display: flex; flex-direction: column; gap: 6px; }
.task-summary-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 8px; }
.task-sum-card { display: flex; align-items: center; gap: 8px; padding: 10px 11px; border: 1px solid var(--line); border-radius: 12px; background: #fff; .q-ico { width: 29px; height: 29px; border-radius: 8px; display: grid; place-items: center; flex-shrink: 0; svg { width: 14px; height: 14px; } } b { display: block; font-size: 17px; font-weight: 700; color: var(--ink-strong); line-height: 1.2; } small { display: block; font-size: 9.5px; color: var(--muted); margin-top: 1px; } }
</style>
