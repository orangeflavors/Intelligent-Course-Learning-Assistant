<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import {
  Check,
  Clock3,
  Copy,
  Eye,
  RefreshCw,
  RotateCcw,
  ScrollText,
  Search,
  ShieldCheck,
  TriangleAlert,
} from 'lucide-vue-next'
import { ElMessage } from 'element-plus'
import { adminApi, errorMessage } from '@/api'
import type { AuditEvent } from '@/types'
import { auditActionLabel, formatFullDateTime, formatDateTime, roleLabel } from '@/utils/format'
import AdminPager from '@/components/admin/AdminPager.vue'
import AdminDrawer from '@/components/admin/AdminDrawer.vue'

const filters = reactive({
  dateRange: null as Date[] | null,
  audience: '',
  action: '',
  result: '',
  requestId: '',
  actorUserId: '',
})
const page = ref(1)
const pageSize = 20
const total = ref(0)
const totalPages = ref(0)
const items = ref<AuditEvent[]>([])
const loading = ref(false)
const error = ref('')
let listSeq = 0

const detailOpen = ref(false)
const detail = ref<AuditEvent | null>(null)
const copied = ref('')

const actionOptions = Object.entries(auditActionLabel).map(([value, label]) => ({ value, label }))
const hasFilters = computed(
  () => !!filters.dateRange || !!filters.audience || !!filters.action.trim() || !!filters.result || !!filters.requestId.trim() || !!filters.actorUserId.trim(),
)

onMounted(() => load())

async function load(target = page.value) {
  loading.value = true
  error.value = ''
  const seq = ++listSeq
  try {
    const from = filters.dateRange?.[0]
    const to = filters.dateRange?.[1]
    const res = await adminApi.audit({
      occurredFrom: from ? new Date(from).toISOString() : undefined,
      occurredTo: to ? new Date(to).toISOString() : undefined,
      audience: filters.audience || undefined,
      action: filters.action.trim() || undefined,
      result: filters.result || undefined,
      requestId: filters.requestId.trim() || undefined,
      actorUserId: filters.actorUserId.trim() || undefined,
      page: target,
      pageSize,
    })
    if (seq !== listSeq) return
    items.value = res.items
    page.value = res.page
    total.value = res.total
    totalPages.value = res.totalPages
  } catch (err) {
    if (seq !== listSeq) return
    error.value = errorMessage(err, '审计日志加载失败，请稍后重试。')
  } finally {
    if (seq === listSeq) loading.value = false
  }
}

function applyFilters() {
  page.value = 1
  load(1)
}
function resetFilters() {
  filters.dateRange = null
  filters.audience = ''
  filters.action = ''
  filters.result = ''
  filters.requestId = ''
  filters.actorUserId = ''
  page.value = 1
  load(1)
}
function changePage(target: number) {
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
    copied.value = key || text
    window.setTimeout(() => {
      if (copied.value === (key || text)) copied.value = ''
    }, 1600)
    ElMessage.success('已复制')
  } catch {
    ElMessage.warning('复制失败，请手动选择文本复制。')
  }
}

function openDetail(ev: AuditEvent) {
  detail.value = ev
  detailOpen.value = true
}
function closeDetail() {
  detailOpen.value = false
  detail.value = null
}

function resultTone(result: string) {
  if (result === 'SUCCESS') return 'success'
  if (result === 'DENIED') return 'warning'
  return 'danger'
}
function resultLabel(result: string) {
  return result === 'SUCCESS' ? '成功' : result === 'DENIED' ? '已拒绝' : '失败'
}
function audienceLabel(audience: string) {
  return audience === 'COURSE' ? '课程' : '平台'
}
function metadataJson(ev: AuditEvent | null) {
  if (!ev) return '{}'
  try {
    return JSON.stringify(ev.metadata || {}, null, 2)
  } catch {
    return '{}'
  }
}
function actorLabel(ev: AuditEvent) {
  if (!ev.actorUserId) return '匿名 / 系统'
  return `${ev.actorRole ? roleLabel[ev.actorRole as keyof typeof roleLabel] || ev.actorRole : '账号'} · ${ev.actorUserId.slice(0, 8)}…`
}
</script>

<template>
  <div class="page-shell admin-page admin-audit-page">
    <div class="page-head">
      <div class="page-head-main">
        <span class="eyebrow"><ScrollText />PLATFORM AUDIT</span>
        <h1 class="page-title">审计日志</h1>
        <p class="page-sub">只读查询平台与课程审计事件。审计仅记录元数据与结果，不包含密码、令牌、问题、回答、资料正文或引用片段；默认查询近 7 天，单次范围最长 180 天。</p>
        <div class="admin-hero-line">
          <span><strong>{{ total }}</strong> 条事件</span><i></i>
          <span class="badge tone-violet"><ShieldCheck />只追加 · 只读</span>
          <span>可筛选受众、动作、结果与请求号</span>
        </div>
      </div>
      <div class="page-actions">
        <button class="btn ghost" type="button" :disabled="loading" @click="load()"><RefreshCw :class="{ spin: loading }" />刷新</button>
      </div>
    </div>

    <div class="filter-card">
      <el-date-picker
        v-model="filters.dateRange"
        class="filter-date"
        type="datetimerange"
        range-separator="至"
        start-placeholder="发生时间起（默认近 7 天）"
        end-placeholder="发生时间止"
        @change="applyFilters"
      />
      <el-select v-model="filters.audience" clearable placeholder="全部受众" class="filter-select" @change="applyFilters">
        <el-option label="课程（COURSE）" value="COURSE" />
        <el-option label="平台（PLATFORM）" value="PLATFORM" />
      </el-select>
      <input v-model="filters.action" class="input filter-input" type="text" list="audit-actions" placeholder="动作，如 VERSION_PUBLISHED" maxlength="64" @keyup.enter="applyFilters" />
      <datalist id="audit-actions">
        <option v-for="a in actionOptions" :key="a.value" :value="a.value">{{ a.label }}</option>
      </datalist>
      <el-select v-model="filters.result" clearable placeholder="全部结果" class="filter-select" @change="applyFilters">
        <el-option label="成功" value="SUCCESS" />
        <el-option label="已拒绝" value="DENIED" />
        <el-option label="失败" value="FAILED" />
      </el-select>
      <input v-model="filters.requestId" class="input filter-input" type="text" placeholder="请求号" maxlength="64" @keyup.enter="applyFilters" />
      <input v-model="filters.actorUserId" class="input filter-input" type="text" placeholder="操作者用户 ID（UUID）" maxlength="36" @keyup.enter="applyFilters" />
      <div class="filter-actions">
        <button class="btn ghost sm" type="button" @click="resetFilters"><RotateCcw />重置</button>
        <button class="btn primary sm" type="button" :disabled="loading" @click="applyFilters"><Search />查询</button>
      </div>
    </div>

    <div v-if="error" class="card load-error-card">
      <div class="empty-icon"><TriangleAlert /></div>
      <h3>审计日志加载失败</h3>
      <p>{{ error }}</p>
      <div class="row-wrap" style="justify-content: center; margin-top: 5px">
        <button class="btn primary" type="button" @click="load()"><RefreshCw />重新加载</button>
        <button v-if="hasFilters" class="btn outline" type="button" @click="resetFilters">重置筛选</button>
      </div>
    </div>

    <div v-else class="table-card">
      <div class="table-scroll">
        <table class="data-table audit-table">
          <thead>
            <tr>
              <th>发生时间</th>
              <th>动作</th>
              <th>对象</th>
              <th>操作者</th>
              <th>受众</th>
              <th>结果</th>
              <th>请求号</th>
              <th class="right">操作</th>
            </tr>
          </thead>
          <tbody v-if="loading && !items.length">
            <tr v-for="i in 6" :key="i">
              <td><div class="skeleton" style="height: 18px; width: 128px"></div></td>
              <td><div class="skeleton" style="height: 22px; width: 140px"></div></td>
              <td><div class="skeleton" style="height: 18px; width: 108px"></div></td>
              <td><div class="skeleton" style="height: 18px; width: 96px"></div></td>
              <td><div class="skeleton" style="height: 20px; width: 42px"></div></td>
              <td><div class="skeleton" style="height: 20px; width: 50px"></div></td>
              <td><div class="skeleton" style="height: 18px; width: 96px"></div></td>
              <td><div class="skeleton" style="height: 24px; width: 58px; margin-left: auto"></div></td>
            </tr>
          </tbody>
          <tbody v-else-if="items.length">
            <tr v-for="ev in items" :key="ev.id">
              <td>
                <span class="audit-time">{{ formatDateTime(ev.occurredAt) }}</span>
                <div class="cell-sub">{{ ev.occurredAt }}</div>
              </td>
              <td>
                <div class="audit-action">
                  <span class="action-dot" :class="resultTone(ev.result)"></span>
                  <div>
                    <span class="cell-main">{{ auditActionLabel[ev.action] || ev.action }}</span>
                    <div class="cell-sub mono" style="font-size: 9.5px">{{ ev.action }}</div>
                  </div>
                </div>
              </td>
              <td>
                <span class="cell-main" style="font-size: 11.5px; font-weight: 550">{{ ev.objectType }}</span>
                <div class="cell-sub mono" style="font-size: 9.5px">{{ ev.objectId ? `${ev.objectId.slice(0, 8)}…` : '—' }}</div>
              </td>
              <td>
                <span class="cell-main" style="font-size: 11.5px; font-weight: 550">{{ ev.actorRole ? roleLabel[ev.actorRole as keyof typeof roleLabel] || ev.actorRole : '匿名 / 系统' }}</span>
                <div class="cell-sub mono" style="font-size: 9.5px">{{ ev.actorUserId ? `${ev.actorUserId.slice(0, 8)}…` : '—' }}</div>
              </td>
              <td><span class="badge" :class="ev.audience === 'COURSE' ? 'tone-info' : 'tone-violet'">{{ audienceLabel(ev.audience) }}</span></td>
              <td><span class="badge" :class="`tone-${resultTone(ev.result)}`"><i class="dot"></i>{{ resultLabel(ev.result) }}</span></td>
              <td>
                <div class="request-cell">
                  <span class="id-chip" :title="ev.requestId">{{ ev.requestId.slice(0, 12) }}…</span>
                  <button class="copy-mini" type="button" title="复制请求号" @click="copyText(ev.requestId, `req-${ev.id}`)"><Check v-if="copied === `req-${ev.id}`" /><Copy v-else /></button>
                </div>
              </td>
              <td>
                <div class="row-actions"><button class="btn text" type="button" @click="openDetail(ev)"><Eye />详情</button></div>
              </td>
            </tr>
          </tbody>
          <tbody v-else>
            <tr><td colspan="8"><div class="table-empty">没有符合筛选条件的审计事件。可放宽时间范围或清除筛选后重试。</div></td></tr>
          </tbody>
        </table>
      </div>
      <div v-if="items.length" class="table-foot">
        <AdminPager :page="page" :total="total" :total-pages="totalPages" :page-size="pageSize" :disabled="loading" @change="changePage" />
      </div>
    </div>

    <div class="page-foot-note">
      <ShieldCheck />
      <span>审计事件按发生时间倒序排列，仅管理员可查全部受众；教师只能查看本课程的 COURSE 受众事件。审计不可修改或删除；metadata 仅保存白名单状态元数据。</span>
    </div>

    <AdminDrawer :open="detailOpen" title="审计事件详情" subtitle="只读元数据 · 不含正文、问题、回答或凭证" @close="closeDetail">
      <template v-if="detail">
        <div class="audit-detail-head" :class="`tone-${resultTone(detail.result)}`">
          <span class="audit-head-ico"><ScrollText /></span>
          <div class="grow">
            <div class="row-wrap">
              <h3>{{ auditActionLabel[detail.action] || detail.action }}</h3>
              <span class="badge" :class="`tone-${resultTone(detail.result)}`"><i class="dot"></i>{{ resultLabel(detail.result) }}</span>
              <span class="badge" :class="detail.audience === 'COURSE' ? 'tone-info' : 'tone-violet'">{{ audienceLabel(detail.audience) }}</span>
            </div>
            <p>{{ detail.action }} · {{ formatFullDateTime(detail.occurredAt) }}</p>
          </div>
        </div>

        <div class="detail-section">
          <h3><ScrollText />事件字段</h3>
          <div class="kv-grid">
            <div><dt>事件 ID</dt><dd class="mono">{{ detail.id }}</dd></div>
            <div><dt>发生时间（UTC）</dt><dd class="mono">{{ detail.occurredAt }}</dd></div>
            <div><dt>请求号</dt><dd class="mono">{{ detail.requestId }} <button class="copy-mini" type="button" title="复制请求号" @click="copyText(detail.requestId, 'detail-req')"><Check v-if="copied === 'detail-req'" /><Copy v-else /></button></dd></div>
            <div><dt>操作者用户 ID</dt><dd class="mono">{{ detail.actorUserId || '—' }}</dd></div>
            <div><dt>操作者角色</dt><dd>{{ detail.actorRole ? roleLabel[detail.actorRole as keyof typeof roleLabel] || detail.actorRole : '—' }}</dd></div>
            <div><dt>动作</dt><dd>{{ auditActionLabel[detail.action] || detail.action }} <span class="muted">（{{ detail.action }}）</span></dd></div>
            <div><dt>对象类型</dt><dd>{{ detail.objectType }}</dd></div>
            <div><dt>对象 ID</dt><dd class="mono">{{ detail.objectId || '—' }}</dd></div>
            <div><dt>所属课程 ID</dt><dd class="mono">{{ detail.courseId || '—' }}</dd></div>
            <div><dt>结果</dt><dd>{{ resultLabel(detail.result) }}（{{ detail.result }}）</dd></div>
            <div><dt>错误类别</dt><dd class="mono">{{ detail.errorCategory || '—' }}</dd></div>
            <div><dt>耗时</dt><dd>{{ detail.durationMs != null ? `${detail.durationMs} ms` : '—' }}</dd></div>
            <div><dt>受众</dt><dd>{{ audienceLabel(detail.audience) }}（{{ detail.audience }}）</dd></div>
            <div><dt>写入时间</dt><dd>{{ formatDateTime(detail.createdAt) }}</dd></div>
          </div>
        </div>

        <div class="detail-section">
          <h3><ScrollText />metadata（白名单元数据）</h3>
          <pre class="metadata-pre">{{ metadataJson(detail) }}</pre>
          <div class="detail-callout" style="margin-top: 10px"><ShieldCheck /><span>metadata 仅包含状态前后值、版本号、警告数量、失败码等白名单元数据；不记录问题、回答、资料正文、密码、令牌、临时密码或邀请码明文。</span></div>
        </div>

        <div class="detail-section">
          <h3><ShieldCheck />只读与留存</h3>
          <div class="detail-callout"><ShieldCheck /><span>审计事件只追加、不可修改或删除，建议保留 180 天。管理员可查全部受众；教师仅可查本课程 COURSE 受众事件。审计查询本身不授予读取课程正文或师生会话的权限。</span></div>
        </div>
      </template>
      <template #footer>
        <button class="btn outline" type="button" @click="closeDetail">关闭</button>
        <button v-if="detail" class="btn primary" type="button" @click="copyText(detail.requestId, 'footer-req')"><Check v-if="copied === 'footer-req'" /><Copy v-else />复制请求号</button>
      </template>
    </AdminDrawer>
  </div>
</template>

<style scoped lang="scss">
.page-foot-note { display: flex; align-items: flex-start; gap: 6px; color: var(--faint); font-size: 10.5px; line-height: 1.7; margin-top: 14px; padding: 0 3px; svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 2px; color: var(--accent); } }
.load-error-card { display: flex; flex-direction: column; align-items: center; gap: 8px; padding: 42px 24px; text-align: center; color: var(--muted); .empty-icon { width: 52px; height: 52px; border-radius: 15px; background: var(--danger-soft); color: var(--danger); display: grid; place-items: center; svg { width: 24px; height: 24px; } } h3 { color: var(--ink-strong); font-size: 15px; } p { font-size: 12.5px; max-width: 430px; } }
.audit-table { min-width: 980px !important; }
.audit-time { font-size: 11.5px; color: var(--ink); font-weight: 540; white-space: nowrap; }
.audit-action { display: flex; align-items: flex-start; gap: 7px; > div { min-width: 0; } }
.action-dot { width: 6px; height: 6px; border-radius: 50%; margin-top: 6px; flex-shrink: 0; background: var(--success); &.warning { background: var(--warning); } &.danger { background: var(--danger); } }
.request-cell { display: inline-flex; align-items: center; gap: 2px; }
.audit-detail-head { display: flex; gap: 11px; align-items: flex-start; padding: 14px; border-radius: 15px; border: 1px solid #eae7fb; background: var(--gradient-soft); margin-bottom: 18px; .audit-head-ico { width: 37px; height: 37px; border-radius: 11px; background: #fff; border: 1px solid var(--line); color: var(--accent); display: grid; place-items: center; flex-shrink: 0; svg { width: 18px; height: 18px; } } h3 { font-size: 16px; font-weight: 680; color: var(--ink-strong); } p { font-size: 11px; color: var(--muted); margin-top: 3px; font-family: var(--font-mono); overflow-wrap: anywhere; } }
.filter-input { width: 170px !important; }
</style>
