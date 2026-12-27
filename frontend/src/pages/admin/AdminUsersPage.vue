<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  Check,
  Copy,
  Eye,
  KeyRound,
  RefreshCw,
  RotateCcw,
  Search,
  ShieldCheck,
  ShieldOff,
  TriangleAlert,
  UserPlus,
  Users,
} from 'lucide-vue-next'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminApi, ApiError, errorMessage } from '@/api'
import { useAuthStore } from '@/stores/auth'
import type { AdminUserDetail, AdminUserSummary } from '@/types'
import { formatDate, formatDateTime, roleLabel } from '@/utils/format'
import AdminPager from '@/components/admin/AdminPager.vue'
import AdminDrawer from '@/components/admin/AdminDrawer.vue'

const router = useRouter()
const auth = useAuthStore()

const filters = reactive({ role: '', status: '', keyword: '' })
const page = ref(1)
const pageSize = 20
const total = ref(0)
const totalPages = ref(0)
const items = ref<AdminUserSummary[]>([])
const loading = ref(false)
const error = ref('')
let listSeq = 0

const detailOpen = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const detail = ref<AdminUserDetail | null>(null)
const detailUserId = ref<string | null>(null)

const createOpen = ref(false)
const creating = ref(false)
const createError = ref('')
const createForm = reactive({ username: '', displayName: '', role: 'TEACHER' as 'TEACHER' | 'ADMIN' })
const createTouched = reactive({ username: false, displayName: false })

const secret = reactive({
  open: false,
  title: '',
  value: '',
  user: null as AdminUserSummary | null,
  note: '',
  relogin: false,
  copied: false,
})

const usernameError = computed(() => {
  if (!createTouched.username) return ''
  const v = createForm.username.trim()
  if (!v) return '请输入用户名。'
  if (!/^[A-Za-z0-9_.-]+$/.test(v)) return '用户名只能包含字母、数字、下划线、点或连字符。'
  if (v.length < 4 || v.length > 32) return '用户名长度须为 4–32 位。'
  return ''
})
const displayNameError = computed(() => {
  if (!createTouched.displayName) return ''
  const v = createForm.displayName.trim()
  if (!v) return '请输入显示名称。'
  if (Array.from(v).length > 30) return '显示名称不能超过 30 个字符。'
  return ''
})
const canCreate = computed(
  () => !creating.value && !!createForm.username.trim() && !!createForm.displayName.trim() && !usernameError.value && !displayNameError.value,
)
const isSelf = (u: AdminUserSummary) => u.id === auth.user?.id

onMounted(() => load())

async function load(target = page.value) {
  loading.value = true
  error.value = ''
  const seq = ++listSeq
  try {
    const res = await adminApi.users({ role: filters.role || undefined, status: filters.status || undefined, keyword: filters.keyword.trim() || undefined, page: target, pageSize })
    if (seq !== listSeq) return
    items.value = res.items
    page.value = res.page
    total.value = res.total
    totalPages.value = res.totalPages
  } catch (err) {
    if (seq !== listSeq) return
    error.value = errorMessage(err, '账号列表加载失败，请稍后重试。')
  } finally {
    if (seq === listSeq) loading.value = false
  }
}

function applyFilters() {
  page.value = 1
  load(1)
}
function resetFilters() {
  filters.role = ''
  filters.status = ''
  filters.keyword = ''
  page.value = 1
  load(1)
}
function changePage(target: number) {
  load(target)
}

function openCreate() {
  createForm.username = ''
  createForm.displayName = ''
  createForm.role = 'TEACHER'
  createTouched.username = false
  createTouched.displayName = false
  createError.value = ''
  createOpen.value = true
}

async function submitCreate() {
  createTouched.username = true
  createTouched.displayName = true
  createError.value = ''
  if (!canCreate.value) return
  creating.value = true
  try {
    const res = await adminApi.createUser({ username: createForm.username.trim(), displayName: createForm.displayName.trim(), role: createForm.role })
    createOpen.value = false
    await load(1)
    openSecret('账号创建成功', res.user, res.temporaryPassword, '请通过安全渠道将临时密码交给对方。对方首次登录后必须修改密码。')
    if (!res.temporaryPassword) {
      ElMessage.warning('账号已存在（幂等重放），未返回新的临时密码。如需重置，请使用“重置密码”。')
    }
  } catch (err) {
    const apiErr = err instanceof ApiError ? err : null
    if (apiErr?.code === 'USERNAME_UNAVAILABLE') {
      createError.value = '该用户名不可用，请更换一个用户名后重试。'
    } else {
      createError.value = errorMessage(err, '创建账号失败，请稍后重试。')
    }
  } finally {
    creating.value = false
  }
}

function openSecret(title: string, user: AdminUserSummary, value: string | undefined, note: string, relogin = false) {
  secret.title = title
  secret.user = user
  secret.value = value || ''
  secret.note = note
  secret.relogin = relogin
  secret.copied = false
  secret.open = true
}

async function copySecret() {
  const text = secret.value
  if (!text) return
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
    secret.copied = true
    window.setTimeout(() => (secret.copied = false), 1800)
  } catch {
    ElMessage.warning('复制失败，请手动选中并复制临时密码。')
  }
}

function onSecretClosed() {
  const relogin = secret.relogin
  secret.value = ''
  secret.relogin = false
  if (relogin) {
    auth.clearLocal()
    auth.sessionNotice = '你的密码已被重置，请使用新的临时密码重新登录并立即修改密码。'
    router.replace('/login')
  }
}

async function resetPassword(user: AdminUserSummary) {
  try {
    await ElMessageBox.confirm(
      `确定要重置「${user.displayName}（${user.username}）」的密码吗？重置后旧密码与全部登录会话立即失效，对方须使用新临时密码重新登录。`,
      '重置用户密码',
      { type: 'warning', confirmButtonText: '重置密码', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  try {
    const res = await adminApi.resetPassword(user.id)
    const self = user.id === auth.user?.id
    await load()
    openSecret('临时密码已重置', res.user, res.temporaryPassword, '临时密码只显示这一次；对方首次登录后必须修改密码。', self)
    if (!res.temporaryPassword) {
      ElMessage.warning('未返回新的临时密码（幂等重放）；如需获取新密码，请重新发起重置。')
    }
  } catch (err) {
    ElMessage.error(errorMessage(err, '重置密码失败，请稍后重试。'))
  }
}

async function toggleStatus(user: AdminUserSummary) {
  const disabling = user.status === 'ACTIVE'
  let reason = ''
  if (disabling) {
    try {
      const result = await ElMessageBox.prompt(
        `停用后「${user.displayName}（${user.username}）」的登录会话立即失效，且无法再登录。教师被停用后，其课程学生仍可继续访问已发布内容。`,
        '停用账号',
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
      await ElMessageBox.confirm(`恢复「${user.displayName}（${user.username}）」的账号使用权限？恢复后对方需要重新登录，旧会话与旧令牌不会恢复。`, '恢复账号', {
        type: 'info',
        confirmButtonText: '恢复账号',
        cancelButtonText: '取消',
      })
    } catch {
      return
    }
  }
  try {
    await adminApi.updateUserStatus(user.id, { status: disabling ? 'DISABLED' : 'ACTIVE', ...(reason ? { reason } : {}) })
    ElMessage.success(disabling ? '账号已停用，原有登录会话已失效。' : '账号已恢复，请通知对方重新登录。')
    await load()
    if (detailOpen.value && detailUserId.value === user.id) loadDetail(user.id)
  } catch (err) {
    const apiErr = err instanceof ApiError ? err : null
    if (apiErr?.code === 'SELF_DISABLE_FORBIDDEN') ElMessage.error('不能停用当前登录的管理员账号。')
    else if (apiErr?.code === 'LAST_ADMIN_REQUIRED') ElMessage.error('至少需要保留一个正常状态的管理员账号。')
    else ElMessage.error(errorMessage(err, '更新账号状态失败，请稍后重试。'))
    if (apiErr?.status === 409) await load()
  }
}

async function openDetail(user: AdminUserSummary) {
  detailOpen.value = true
  detailUserId.value = user.id
  await loadDetail(user.id)
}

async function loadDetail(userId: string) {
  detailLoading.value = true
  detailError.value = ''
  detail.value = null
  try {
    const res = await adminApi.user(userId)
    if (detailUserId.value === userId) detail.value = res
  } catch (err) {
    if (detailUserId.value === userId) detailError.value = errorMessage(err, '账号详情加载失败，请稍后重试。')
  } finally {
    if (detailUserId.value === userId) detailLoading.value = false
  }
}

function closeDetail() {
  detailOpen.value = false
  detailUserId.value = null
  detail.value = null
  detailError.value = ''
}
</script>

<template>
  <div class="page-shell admin-page users-page">
    <div class="page-head">
      <div class="page-head-main">
        <span class="eyebrow"><Users />PLATFORM ACCOUNTS</span>
        <h1 class="page-title">账号管理</h1>
        <p class="page-sub">创建教师与管理员账号、停用或恢复账号、重置临时密码。管理员只能看到账号与课程关系元数据，不会读取任何课程正文或私人会话。</p>
        <div class="admin-hero-line">
          <span><strong>{{ total }}</strong> 个账号</span><i></i>
          <span class="badge tone-violet"><ShieldCheck />仅元数据</span>
          <span>学生账号由注册页自助创建</span>
        </div>
      </div>
      <div class="page-actions">
        <button class="btn ghost" type="button" :disabled="loading" @click="load()"><RefreshCw :class="{ spin: loading }" />刷新</button>
        <button class="btn primary" type="button" @click="openCreate"><UserPlus />创建账号</button>
      </div>
    </div>

    <div class="filter-card">
      <div class="filter-search">
        <Search />
        <input v-model="filters.keyword" class="input" type="search" placeholder="搜索用户名或显示名…" maxlength="100" @keyup.enter="applyFilters" />
      </div>
      <el-select v-model="filters.role" clearable placeholder="全部角色" class="filter-select" @change="applyFilters">
        <el-option label="学生" value="STUDENT" />
        <el-option label="教师" value="TEACHER" />
        <el-option label="管理员" value="ADMIN" />
      </el-select>
      <el-select v-model="filters.status" clearable placeholder="全部状态" class="filter-select" @change="applyFilters">
        <el-option label="正常" value="ACTIVE" />
        <el-option label="已停用" value="DISABLED" />
      </el-select>
      <div class="filter-actions">
        <button class="btn ghost sm" type="button" @click="resetFilters"><RotateCcw />重置</button>
        <button class="btn primary sm" type="button" :disabled="loading" @click="applyFilters"><Search />查询</button>
      </div>
    </div>

    <div v-if="error" class="card load-error-card">
      <div class="empty-icon"><TriangleAlert /></div>
      <h3>账号列表加载失败</h3>
      <p>{{ error }}</p>
      <button class="btn primary" type="button" @click="load()"><RefreshCw />重新加载</button>
    </div>

    <div v-else class="table-card">
      <div class="table-scroll">
        <table class="data-table">
          <thead>
            <tr>
              <th>账号</th>
              <th>平台角色</th>
              <th>状态</th>
              <th>课程关联</th>
              <th>创建时间</th>
              <th class="right">操作</th>
            </tr>
          </thead>
          <tbody v-if="loading && !items.length">
            <tr v-for="i in 5" :key="i">
              <td><div class="skeleton" style="height: 32px; width: 190px"></div></td>
              <td><div class="skeleton" style="height: 20px; width: 58px"></div></td>
              <td><div class="skeleton" style="height: 20px; width: 58px"></div></td>
              <td><div class="skeleton" style="height: 18px; width: 80px"></div></td>
              <td><div class="skeleton" style="height: 18px; width: 110px"></div></td>
              <td><div class="skeleton" style="height: 24px; width: 150px; margin-left: auto"></div></td>
            </tr>
          </tbody>
          <tbody v-else-if="items.length">
            <tr v-for="u in items" :key="u.id">
              <td>
                <div class="cell-identity">
                  <span class="avatar" :class="u.platformRole === 'ADMIN' ? 'admin' : u.platformRole === 'TEACHER' ? 'teacher' : 'student'">{{ u.displayName.slice(0, 1) }}</span>
                  <div class="identity-text">
                    <span class="cell-main">{{ u.displayName }} <span v-if="isSelf(u)" class="tag">当前账号</span></span>
                    <span class="cell-sub">@{{ u.username }} · {{ u.id.slice(0, 8) }}…</span>
                  </div>
                </div>
              </td>
              <td><span class="badge" :class="u.platformRole === 'ADMIN' ? 'tone-violet' : u.platformRole === 'TEACHER' ? 'tone-info' : 'tone-neutral'">{{ roleLabel[u.platformRole] }}</span></td>
              <td>
                <span class="badge" :class="u.status === 'ACTIVE' ? 'tone-success' : 'tone-danger'"><i class="dot"></i>{{ u.status === 'ACTIVE' ? '正常' : '已停用' }}</span>
                <div v-if="u.mustChangePassword" class="cell-sub" style="margin-top: 3px">首次登录须改密</div>
              </td>
              <td>
                <span v-if="u.courseCount" class="cell-main" style="font-size: 12px">{{ u.courseCount }} <span class="muted" style="font-weight: 400">{{ u.platformRole === 'TEACHER' ? '门课程' : '门课程成员' }}</span></span>
                <span v-else class="muted">—</span>
              </td>
              <td><span class="muted" style="font-size: 12px">{{ formatDate(u.createdAt) }}</span></td>
              <td>
                <div class="row-actions">
                  <button class="btn text" type="button" @click="openDetail(u)"><Eye />详情</button>
                  <button v-if="u.status === 'ACTIVE'" class="btn text danger" type="button" :disabled="isSelf(u)" :title="isSelf(u) ? '不能停用当前登录账号' : ''" @click="toggleStatus(u)"><ShieldOff />停用</button>
                  <button v-else class="btn text" type="button" @click="toggleStatus(u)"><ShieldCheck />恢复</button>
                  <button class="btn text" type="button" @click="resetPassword(u)"><KeyRound />重置密码</button>
                </div>
              </td>
            </tr>
          </tbody>
          <tbody v-else>
            <tr><td colspan="6"><div class="table-empty">没有符合筛选条件的账号。</div></td></tr>
          </tbody>
        </table>
      </div>
      <div v-if="items.length" class="table-foot">
        <AdminPager :page="page" :total="total" :total-pages="totalPages" :page-size="pageSize" :disabled="loading" @change="changePage" />
      </div>
    </div>

    <div class="page-foot-note">
      <ShieldCheck />
      <span>管理员不能创建课程、指派教师或读取课程正文；违规内容处置通过课程元数据状态完成。停用账号或重置密码会立即撤销该账号的全部登录会话。</span>
    </div>

    <!-- Create account dialog -->
    <el-dialog v-model="createOpen" title="创建教师或管理员账号" width="490px" @closed="createError = ''">
      <form class="create-form" novalidate @submit.prevent="submitCreate">
        <div class="role-picker">
          <button type="button" class="role-card" :class="{ active: createForm.role === 'TEACHER' }" @click="createForm.role = 'TEACHER'">
            <span class="role-ico teacher"><Users /></span>
            <div><b>教师</b><small>可创建并管理本人课程</small></div>
            <span class="radio-dot"><Check v-if="createForm.role === 'TEACHER'" /></span>
          </button>
          <button type="button" class="role-card" :class="{ active: createForm.role === 'ADMIN' }" @click="createForm.role = 'ADMIN'">
            <span class="role-ico admin"><ShieldCheck /></span>
            <div><b>管理员</b><small>账号、课程治理与审计</small></div>
            <span class="radio-dot"><Check v-if="createForm.role === 'ADMIN'" /></span>
          </button>
        </div>
        <div class="field">
          <label for="new-username">用户名 <span class="req">*</span></label>
          <input id="new-username" v-model="createForm.username" class="input" type="text" maxlength="32" autocomplete="off" autocapitalize="off" spellcheck="false" placeholder="4–32 位字母、数字、_ . -" :class="{ invalid: !!usernameError }" @blur="createTouched.username = true" />
          <span v-if="usernameError" class="error-text">{{ usernameError }}</span>
          <span v-else class="hint">用户名大小写不敏感；创建后不可修改。</span>
        </div>
        <div class="field">
          <label for="new-display">显示名称 <span class="req">*</span></label>
          <input id="new-display" v-model="createForm.displayName" class="input" type="text" maxlength="30" autocomplete="off" placeholder="例如：陈老师" :class="{ invalid: !!displayNameError }" @blur="createTouched.displayName = true" />
          <span v-if="displayNameError" class="error-text">{{ displayNameError }}</span>
        </div>
        <div class="hint-panel">
          <KeyRound />
          <span>系统将生成 16 位一次性临时密码，仅本次响应显示，不写入日志或幂等快照。对方首次登录后必须修改密码。</span>
        </div>
        <div v-if="createError" class="form-error" role="alert"><TriangleAlert /><span>{{ createError }}</span></div>
      </form>
      <template #footer>
        <div class="dialog-actions">
          <button class="btn ghost" type="button" :disabled="creating" @click="createOpen = false">取消</button>
          <button class="btn primary" type="button" :disabled="!canCreate" @click="submitCreate">
            <span v-if="creating" class="spinner"></span><template v-else><UserPlus />创建账号</template>
          </button>
        </div>
      </template>
    </el-dialog>

    <!-- One-time secret dialog -->
    <el-dialog v-model="secret.open" :title="secret.title" width="510px" :close-on-click-modal="false" @closed="onSecretClosed">
      <div class="secret-modal">
        <div class="secret-warning">
          <TriangleAlert />
          <div><b>仅显示这一次</b>关闭本窗口后将无法再次查看{{ secret.value ? '临时密码' : '' }}。请立即复制并通过安全渠道转交；若丢失，请重新重置。</div>
        </div>
        <div v-if="secret.value" class="secret-box">
          <span class="secret-value">{{ secret.value }}</span>
          <button class="btn soft sm" type="button" @click="copySecret"><Check v-if="secret.copied" /><Copy v-else />{{ secret.copied ? '已复制' : '复制' }}</button>
        </div>
        <div v-if="secret.user" class="secret-meta">
          <span>账号：<b>{{ secret.user.displayName }}</b>（{{ secret.user.username }}）</span>
          <span>角色：{{ roleLabel[secret.user.platformRole] }}</span>
          <span>状态：{{ secret.user.status === 'ACTIVE' ? '正常' : '已停用' }}</span>
        </div>
        <p class="hint">{{ secret.note }}</p>
        <div v-if="secret.relogin" class="form-error"><TriangleAlert /><span>你重置的是当前登录账号的密码。关闭此窗口后当前会话即失效，需要使用新临时密码重新登录。</span></div>
      </div>
      <template #footer>
        <div class="secret-actions">
          <button class="btn primary" type="button" @click="secret.open = false">{{ secret.relogin ? '我已保存，重新登录' : '我已保存并关闭' }}</button>
        </div>
      </template>
    </el-dialog>

    <!-- Detail drawer -->
    <AdminDrawer :open="detailOpen" title="账号详情" subtitle="账号与课程关系元数据 · 不含密码、令牌、会话或课程正文" @close="closeDetail">
      <div v-if="detailLoading" class="detail-loading">
        <div class="skeleton" style="height: 56px; border-radius: 14px"></div>
        <div class="skeleton" style="height: 150px; border-radius: 14px"></div>
        <div class="skeleton" style="height: 180px; border-radius: 14px"></div>
      </div>
      <div v-else-if="detailError" class="empty-state">
        <div class="empty-icon"><TriangleAlert /></div>
        <h3>详情加载失败</h3>
        <p>{{ detailError }}</p>
        <button v-if="detailUserId" class="btn outline" type="button" @click="loadDetail(detailUserId)"><RefreshCw />重试</button>
      </div>
      <template v-else-if="detail">
        <div class="detail-identity">
          <span class="avatar lg" :class="detail.platformRole === 'ADMIN' ? 'admin' : detail.platformRole === 'TEACHER' ? 'teacher' : 'student'">{{ detail.displayName.slice(0, 1) }}</span>
          <div>
            <h3>{{ detail.displayName }} <span v-if="isSelf(detail)" class="tag">当前账号</span></h3>
            <p>@{{ detail.username }} · {{ roleLabel[detail.platformRole] }}</p>
            <div class="row-wrap" style="margin-top: 7px">
              <span class="badge" :class="detail.status === 'ACTIVE' ? 'tone-success' : 'tone-danger'"><i class="dot"></i>{{ detail.status === 'ACTIVE' ? '正常' : '已停用' }}</span>
              <span v-if="detail.mustChangePassword" class="badge tone-warning">首次登录须改密</span>
            </div>
          </div>
        </div>

        <div class="detail-section">
          <h3><Users />账号信息</h3>
          <div class="kv-grid">
            <div><dt>账号 ID</dt><dd class="mono">{{ detail.id }}</dd></div>
            <div><dt>平台角色</dt><dd>{{ roleLabel[detail.platformRole] }}</dd></div>
            <div><dt>创建时间</dt><dd>{{ formatDateTime(detail.createdAt) }}</dd></div>
            <div><dt>课程关联数</dt><dd>{{ detail.courseCount }}</dd></div>
            <div v-if="detail.disabledAt"><dt>停用时间</dt><dd>{{ formatDateTime(detail.disabledAt) }}</dd></div>
            <div v-if="detail.disabledBy"><dt>停用操作者</dt><dd class="mono">{{ detail.disabledBy }}</dd></div>
          </div>
        </div>

        <div class="detail-section">
          <h3><ShieldCheck />课程关系（只读元数据）</h3>
          <div v-if="detail.courseRelations.length" class="rel-list">
            <div v-for="rel in detail.courseRelations" :key="rel.courseId" class="rel-card">
              <span class="rel-ico"><Users /></span>
              <div class="rel-main">
                <b>{{ rel.courseName }}</b>
                <small>{{ rel.memberRole === 'TEACHER' ? '授课教师（创建者）' : '学生成员' }} · {{ rel.status === 'ACTIVE' ? '有效' : '已移除' }} · 加入于 {{ formatDate(rel.joinedAt) }}<template v-if="rel.removedAt"> · 移除于 {{ formatDate(rel.removedAt) }}</template></small>
              </div>
              <span class="badge" :class="rel.status === 'ACTIVE' ? 'tone-success' : 'tone-neutral'">{{ rel.status === 'ACTIVE' ? '有效' : '已移除' }}</span>
            </div>
          </div>
          <div v-else class="detail-callout"><ShieldCheck /><span>该账号暂无课程关系。管理员不代建课程、不指派教师；教师课程由教师本人创建。</span></div>
        </div>

        <div class="detail-section">
          <h3><TriangleAlert />数据边界</h3>
          <div class="detail-callout"><ShieldCheck /><span>此视图不包含密码摘要、登录会话、令牌、课程资料、问答内容或学生私人会话。管理员的操作均会写入平台审计。</span></div>
        </div>
      </template>
      <template #footer>
        <button class="btn outline" type="button" @click="closeDetail">关闭</button>
        <template v-if="detail">
          <button class="btn outline" type="button" @click="resetPassword(detail)"><KeyRound />重置密码</button>
          <button v-if="detail.status === 'ACTIVE'" class="btn danger-soft" type="button" :disabled="isSelf(detail)" @click="toggleStatus(detail)"><ShieldOff />停用账号</button>
          <button v-else class="btn primary" type="button" @click="toggleStatus(detail)"><ShieldCheck />恢复账号</button>
        </template>
      </template>
    </AdminDrawer>
  </div>
</template>

<style scoped lang="scss">
.page-foot-note {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  color: var(--faint);
  font-size: 10.5px;
  line-height: 1.7;
  margin-top: 14px;
  padding: 0 3px;
  svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 2px; color: var(--accent); }
}
.load-error-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 42px 24px;
  text-align: center;
  color: var(--muted);
  .empty-icon { width: 52px; height: 52px; border-radius: 15px; background: var(--danger-soft); color: var(--danger); display: grid; place-items: center; svg { width: 24px; height: 24px; } }
  h3 { color: var(--ink-strong); font-size: 15px; }
  p { font-size: 12.5px; }
  .btn { margin-top: 7px; }
}
.create-form { display: flex; flex-direction: column; gap: 14px; }
.role-picker { display: grid; grid-template-columns: repeat(2, 1fr); gap: 9px; }
.role-card {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 11px 11px;
  border-radius: 13px;
  border: 1.5px solid var(--line);
  background: #fff;
  text-align: left;
  transition: all 0.16s var(--ease);
  .role-ico { width: 32px; height: 32px; border-radius: 9px; display: grid; place-items: center; flex-shrink: 0; svg { width: 16px; height: 16px; } &.teacher { background: var(--tone-teal-bg); color: var(--tone-teal); } &.admin { background: var(--accent-soft); color: var(--accent); } }
  > div { flex: 1; min-width: 0; b { display: block; font-size: 12.5px; font-weight: 650; color: var(--ink-strong); line-height: 1.4; } small { display: block; font-size: 10px; color: var(--muted); margin-top: 1px; } }
  .radio-dot { width: 17px; height: 17px; border-radius: 50%; border: 1.5px solid var(--line-strong); display: grid; place-items: center; color: #fff; flex-shrink: 0; svg { width: 11px; height: 11px; } }
  &.active { border-color: var(--accent); background: #fbfaff; box-shadow: 0 0 0 3px rgba(101, 86, 234, 0.08); .radio-dot { background: var(--accent); border-color: var(--accent); } }
  &:hover:not(.active) { border-color: var(--accent-line); }
}
.create-form .field > label { font-size: 13px; font-weight: 600; color: var(--ink-strong); .req { color: var(--danger); } }
.create-form .input.invalid { border-color: var(--danger); }
.dialog-actions { display: flex; justify-content: flex-end; gap: 8px; }
.detail-identity {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 14px;
  border-radius: 15px;
  background: var(--gradient-soft);
  border: 1px solid #eae7fb;
  margin-bottom: 18px;
  h3 { font-size: 17px; font-weight: 680; color: var(--ink-strong); display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
  p { font-size: 12px; color: var(--muted); margin-top: 2px; }
  .tag { font-size: 9.5px; color: var(--accent-strong); background: var(--accent-soft); font-weight: 600; }
}
.detail-loading { display: flex; flex-direction: column; gap: 10px; }
</style>
