<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import {
  Activity,
  Boxes,
  CircleAlert,
  CircleCheck,
  CircleX,
  Clock3,
  Cpu,
  Database,
  FileText,
  HeartPulse,
  ListChecks,
  MessageSquareText,
  MessagesSquare,
  RefreshCw,
  Server,
  Settings2,
  ShieldCheck,
  Trash2,
  TriangleAlert,
} from 'lucide-vue-next'
import { adminApi, errorMessage } from '@/api'
import type { HealthComponent, HealthResponse } from '@/types'
import { formatDateTime } from '@/utils/format'

const health = ref<HealthResponse | null>(null)
const loading = ref(false)
const error = ref('')
const autoRefresh = ref(true)
const lastLoadedAt = ref<number | null>(null)
let timer: number | undefined
let seq = 0

const componentOrder = ['database', 'redis', 'vectorIndex', 'embedding', 'chat', 'verifier', 'parser', 'taskWorker']
const componentMeta: Record<string, { label: string; description: string; icon: typeof Database }> = {
  database: { label: '业务数据库', description: 'MySQL / H2 业务事实源', icon: Database },
  redis: { label: '缓存与限流', description: '限流与幂等快路径', icon: Server },
  vectorIndex: { label: '向量索引', description: '语义向量召回', icon: Boxes },
  embedding: { label: '向量化服务', description: '查询与片段编码', icon: Cpu },
  chat: { label: '生成模型', description: '证据分析与回答生成', icon: MessageSquareText },
  verifier: { label: '引用核验器', description: '结构校验与语义核验', icon: ShieldCheck },
  parser: { label: '文档解析器', description: 'PDF / DOCX / PPTX / TXT / MD', icon: FileText },
  taskWorker: { label: '任务执行器', description: '入库与问答异步执行', icon: Settings2 },
}

const overall = computed(() => {
  const status = health.value?.status || 'DOWN'
  if (status === 'UP') return { label: '运行正常', tone: 'up', icon: CircleCheck, text: '所有核心组件均在正常工作。' }
  if (status === 'DEGRADED') return { label: '部分降级', tone: 'degraded', icon: CircleAlert, text: '部分组件降级或使用回退实现，请关注下方组件状态。' }
  return { label: '不可用', tone: 'down', icon: CircleX, text: '核心组件不可用，管理端仍可查看摘要，请尽快排查。' }
})

const componentCards = computed(() => {
  const list = health.value?.components || []
  const byName = new Map(list.map((c) => [c.name, c]))
  const ordered = componentOrder.map((name) => byName.get(name)).filter((c): c is HealthComponent => !!c)
  const extras = list.filter((c) => !componentOrder.includes(c.name))
  return [...ordered, ...extras]
})

const queueCards = computed(() => {
  const q = health.value?.queue
  return [
    { key: 'ingestQueued', label: '待处理入库任务', value: q?.ingestQueued ?? 0, tone: 'neutral', icon: ListChecks },
    { key: 'ingestRunning', label: '处理中入库任务', value: q?.ingestRunning ?? 0, tone: 'info', icon: Activity },
    { key: 'qaActive', label: '活动问答尝试', value: q?.qaActive ?? 0, tone: 'violet', icon: MessagesSquare },
    { key: 'cleanupPending', label: '待清理作业', value: q?.cleanupPending ?? 0, tone: 'warning', icon: Trash2 },
  ]
})

const limitLabels: Record<string, string> = {
  searchPerMinute: '检索请求 / 分钟 / 用户',
  qaPerMinute: '提问与重试 / 分钟 / 用户',
  uploadPerHour: '资料上传 / 小时 / 用户',
  inviteGeneratePerHour: '邀请码生成 / 小时 / 课程',
  inviteRedeemPerHour: '邀请码兑换 / 小时 / 用户',
  loginFailuresPer15Minutes: '登录失败 / 15 分钟 / 账号+IP',
  loginFailuresPerIpPer15Minutes: '登录失败 / 15 分钟 / IP',
  registerPerHour: '学生注册 / 小时 / IP',
  writePerMinute: '其他写操作 / 分钟 / 用户',
}

const limitEntries = computed(() => {
  const limits = health.value?.limits || {}
  return Object.entries(limits).map(([key, value]) => ({
    key,
    label: limitLabels[key] || key.replace(/([A-Z])/g, ' $1').replace(/^./, (c) => c.toUpperCase()),
    value: typeof value === 'object' ? JSON.stringify(value) : String(value),
  }))
})

const checkedLabel = computed(() => (health.value?.checkedAt ? formatDateTime(health.value.checkedAt) : '—'))
const lastLoadedLabel = computed(() => (lastLoadedAt.value ? new Date(lastLoadedAt.value).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit', second: '2-digit' }) : '—'))

onMounted(() => {
  load()
  document.addEventListener('visibilitychange', onVisibility)
})
onBeforeUnmount(() => {
  if (timer) window.clearTimeout(timer)
  document.removeEventListener('visibilitychange', onVisibility)
  seq += 1
})

function onVisibility() {
  if (document.visibilityState === 'visible' && autoRefresh.value) load(true)
}

async function load(silent = false) {
  if (timer) {
    window.clearTimeout(timer)
    timer = undefined
  }
  if (!silent) loading.value = true
  error.value = ''
  const my = ++seq
  try {
    const data = await adminApi.health()
    if (my !== seq) return
    health.value = data
    lastLoadedAt.value = Date.now()
  } catch (err) {
    if (my !== seq) return
    error.value = errorMessage(err, '健康摘要加载失败，请稍后重试。')
  } finally {
    if (my === seq) loading.value = false
    schedule()
  }
}

function schedule() {
  if (timer) window.clearTimeout(timer)
  if (!autoRefresh.value) return
  timer = window.setTimeout(() => {
    if (document.visibilityState === 'visible') load(true)
    else schedule()
  }, 20000)
}

function toggleAuto() {
  if (autoRefresh.value) schedule()
  else if (timer) {
    window.clearTimeout(timer)
    timer = undefined
  }
}

function compTone(status: string) {
  return status === 'UP' ? 'success' : status === 'DEGRADED' ? 'warning' : 'danger'
}
function compLabel(status: string) {
  return status === 'UP' ? '正常' : status === 'DEGRADED' ? '降级' : '不可用'
}
function compIcon(name: string) {
  return componentMeta[name]?.icon || Settings2
}
function compLabelName(name: string) {
  return componentMeta[name]?.label || name
}
function compDesc(name: string) {
  return componentMeta[name]?.description || ''
}
</script>

<template>
  <div class="page-shell admin-page system-page">
    <div class="page-head">
      <div class="page-head-main">
        <span class="eyebrow"><Activity />SYSTEM HEALTH</span>
        <h1 class="page-title">运行状态</h1>
        <p class="page-sub">查看数据库、检索、模型适配层与后台任务队列的健康摘要。此页面只读、仅展示安全状态与延迟，不暴露内部地址、密钥、异常堆栈或资料内容。</p>
      </div>
      <div class="page-actions">
        <label class="auto-switch"><el-switch v-model="autoRefresh" @change="toggleAuto" /><span>每 20 秒自动刷新</span></label>
        <button class="btn ghost" type="button" :disabled="loading" @click="load()"><RefreshCw :class="{ spin: loading }" />刷新</button>
      </div>
    </div>

    <div v-if="error && !health" class="card load-error-card">
      <div class="empty-icon"><TriangleAlert /></div>
      <h3>健康摘要加载失败</h3>
      <p>{{ error }}</p>
      <button class="btn primary" type="button" @click="load()"><RefreshCw />重新加载</button>
    </div>

    <template v-else-if="health">
      <section class="health-hero">
        <div class="health-hero-left">
          <span class="health-orb" :class="overall.tone"><component :is="overall.icon" /></span>
          <div>
            <h2>
              {{ overall.label }}
              <span class="badge lg" :class="overall.tone === 'up' ? 'tone-success' : overall.tone === 'degraded' ? 'tone-warning' : 'tone-danger'"><i class="dot"></i>{{ health.status }}</span>
            </h2>
            <p>{{ overall.text }}</p>
            <div class="health-checked"><Clock3 />服务端检查时间：{{ health.checkedAt }}（{{ checkedLabel }}）<span v-if="lastLoadedAt">· 最近拉取 {{ lastLoadedLabel }}</span></div>
          </div>
        </div>
        <div class="health-hero-actions">
          <span class="badge tone-violet"><ShieldCheck />只读安全摘要</span>
          <button class="btn outline sm" type="button" :disabled="loading" @click="load()"><RefreshCw :class="{ spin: loading }" />立即刷新</button>
        </div>
      </section>

      <div v-if="error" class="alert warning" style="margin-bottom: 14px"><TriangleAlert /><div class="alert-body">刷新时遇到问题：{{ error }}。当前展示的是上一次成功获取的状态。</div></div>

      <div class="section-head">
        <div><h2><HeartPulse />组件状态</h2><p class="section-sub">组件异常时仍返回 200 摘要供管理员排查；依赖降级不会阻断管理端访问。</p></div>
        <span class="muted" style="font-size: 11px">共 {{ componentCards.length }} 个组件</span>
      </div>
      <div class="health-grid">
        <div v-for="c in componentCards" :key="c.name" class="health-comp">
          <div class="comp-head">
            <span class="comp-ico"><component :is="compIcon(c.name)" /></span>
            <b>{{ compLabelName(c.name) }}</b>
            <span class="badge" :class="`tone-${compTone(c.status)}`"><i class="dot"></i>{{ compLabel(c.status) }}</span>
          </div>
          <div class="comp-name">{{ c.name }}</div>
          <p>{{ c.message || compDesc(c.name) || '—' }}</p>
          <span v-if="c.latencyMs != null" class="comp-latency"><Clock3 />{{ c.latencyMs }} ms</span>
          <span v-else class="comp-latency"><Clock3 />未提供延迟</span>
        </div>
      </div>

      <div class="section-head">
        <div><h2><ListChecks />任务队列</h2><p class="section-sub">队列计数来自业务表，用于判断入库与问答执行是否积压；不包含任何问题或资料内容。</p></div>
      </div>
      <div class="queue-grid">
        <div v-for="q in queueCards" :key="q.key" class="queue-card">
          <span class="q-ico" :class="`tone-${q.tone}`"><component :is="q.icon" /></span>
          <div><b>{{ q.value }}</b><small>{{ q.label }}</small></div>
        </div>
      </div>

      <div class="health-cols">
        <section class="card card-pad">
          <div class="section-head" style="margin-bottom: 10px">
            <div><h3><ShieldCheck />安全阈值摘要</h3><p class="section-sub">限流与保护阈值只读展示，不在界面暴露密钥或内部地址。</p></div>
          </div>
          <div v-if="limitEntries.length" class="limit-list">
            <div v-for="item in limitEntries" :key="item.key" class="limit-row"><span>{{ item.label }}</span><b>{{ item.value }}</b></div>
          </div>
          <div v-else class="detail-callout"><ShieldCheck /><span>本次健康摘要未提供额外阈值字段。安全阈值仍由服务端强制执行。</span></div>
        </section>

        <section class="card card-pad">
          <div class="section-head" style="margin-bottom: 10px">
            <div><h3><Settings2 />本地运行说明</h3><p class="section-sub">当前为单节点本地可运行模式；生产部署按设计切换 MySQL 与外部 AI 适配层。</p></div>
          </div>
          <div class="local-notes">
            <div><span class="n-ico"><Database /></span><div><b>业务事实源</b><p>本地默认使用 H2 文件库；通过 <code>mysql</code> profile 可切换 MySQL 8，数据库为权限与发布的唯一权威。</p></div></div>
            <div><span class="n-ico"><Server /></span><div><b>Redis 回退</b><p>未配置 Redis 时，限流与请求协调使用进程内回退实现，语义与阈值保持一致；Redis 不是业务状态副本。</p></div></div>
            <div><span class="n-ico"><Cpu /></span><div><b>本地检索与生成</b><p>默认使用确定性哈希向量 + BM25 关键词 + RRF 融合，以及本地抽取式学习引擎；不依赖外部模型即可完成有据问答与引用核验。</p></div></div>
            <div><span class="n-ico"><ShieldCheck /></span><div><b>无正文泄漏</b><p>健康摘要不返回内部地址、密钥、异常栈、资料标题、片段或问答内容；组件名称仅限约定白名单。</p></div></div>
          </div>
        </section>
      </div>

      <div class="page-foot-note">
        <ShieldCheck />
        <span>健康检查只读，无副作用。若数据库不可用，将优先返回 503 并在可用时显示降级摘要；请结合请求号与平台审计定位问题。</span>
      </div>
    </template>

    <div v-else-if="loading" class="system-loading">
      <div class="skeleton" style="height: 112px; border-radius: 21px"></div>
      <div class="health-grid"><div v-for="i in 8" :key="i" class="skeleton" style="height: 110px; border-radius: 15px"></div></div>
      <div class="skeleton" style="height: 200px; border-radius: 18px"></div>
    </div>
  </div>
</template>

<style scoped lang="scss">
.auto-switch { display: inline-flex; align-items: center; gap: 6px; font-size: 11px; color: var(--muted); cursor: pointer; user-select: none; :deep(.el-switch) { --el-switch-on-color: var(--accent); height: 20px; } }
.load-error-card { display: flex; flex-direction: column; align-items: center; gap: 8px; padding: 42px 24px; text-align: center; color: var(--muted); .empty-icon { width: 52px; height: 52px; border-radius: 15px; background: var(--danger-soft); color: var(--danger); display: grid; place-items: center; svg { width: 24px; height: 24px; } } h3 { color: var(--ink-strong); font-size: 15px; } p { font-size: 12.5px; } .btn { margin-top: 7px; } }
.page-foot-note { display: flex; align-items: flex-start; gap: 6px; color: var(--faint); font-size: 10.5px; line-height: 1.7; margin-top: 16px; padding: 0 3px; svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 2px; color: var(--accent); } }
.queue-card .q-ico { &.tone-neutral { background: var(--neutral-soft); color: var(--neutral); } &.tone-info { background: var(--info-soft); color: var(--info); } &.tone-violet { background: var(--accent-soft); color: var(--accent); } &.tone-warning { background: var(--warning-soft); color: var(--warning); } }
.local-notes {
  display: flex;
  flex-direction: column;
  gap: 9px;
  > div { display: flex; gap: 9px; align-items: flex-start; }
  .n-ico {
    width: 29px;
    height: 29px;
    border-radius: 9px;
    background: var(--surface-2);
    border: 1px solid var(--line-soft);
    color: var(--muted);
    display: grid;
    place-items: center;
    flex-shrink: 0;
    svg { width: 14px; height: 14px; }
  }
  b { display: block; font-size: 11.5px; font-weight: 620; color: var(--ink-strong); margin-bottom: 1px; }
  p { font-size: 10.5px; color: var(--muted); line-height: 1.7; }
  code { font-size: 9.5px; padding: 1px 4px; }
}
.system-loading { display: flex; flex-direction: column; gap: 14px; }
.health-hero .badge.lg { min-height: 25px; padding: 3px 9px; font-size: 11px; }
</style>
