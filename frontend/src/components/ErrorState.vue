<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { ArrowRight, LogOut, ShieldAlert } from 'lucide-vue-next'
import { useAuthStore } from '@/stores/auth'
import { roleLabel } from '@/utils/format'

const props = withDefaults(
  defineProps<{
    code: '403' | '404'
    title?: string
    description?: string
    eyebrow?: string
  }>(),
  { title: '', description: '', eyebrow: '' },
)
const router = useRouter()
const auth = useAuthStore()

const resolvedTitle = computed(() => {
  if (props.title) return props.title
  return props.code === '403' ? '你没有访问这个页面的权限' : '页面不存在或不可访问'
})
const resolvedDesc = computed(() => {
  if (props.description) return props.description
  return props.code === '403'
    ? '你的账号当前无法进入该区域。请确认身份与访问范围；绕过前端菜单的请求同样会被服务端拒绝。'
    : '链接可能已失效，或你没有访问该内容的权限。为避免泄露资源是否存在，系统统一显示此页面。'
})
const homePath = computed(() => (auth.isAuthenticated ? auth.homePath : '/login'))
const homeLabel = computed(() => {
  if (!auth.isAuthenticated) return '前往登录'
  if (auth.isAdmin) return '返回管理控制台'
  return '返回我的课程'
})

async function goHome() {
  if (auth.isAuthenticated) router.replace(auth.homePath)
  else router.replace('/login')
}

async function switchAccount() {
  await auth.logout()
  router.replace('/login')
}
</script>

<template>
  <div class="error-page">
    <div class="err-orb one"></div>
    <div class="err-orb two"></div>
    <header class="err-top">
      <RouterLink to="/" class="err-brand">
        <img src="/logo.svg" alt="" />
        <span>知课</span>
        <em>ICLA</em>
      </RouterLink>
      <span v-if="auth.isAuthenticated" class="err-role">{{ auth.user?.displayName }} · {{ roleLabel[auth.user?.platformRole || 'STUDENT'] }}</span>
      <span v-else class="err-role">未登录</span>
    </header>

    <main class="err-main">
      <div class="err-card">
        <div class="err-code" aria-hidden="true">{{ code }}</div>
        <div class="err-badge"><ShieldAlert />{{ code === '403' ? 'ACCESS RESTRICTED' : 'PAGE NOT FOUND' }}</div>
        <h1>{{ resolvedTitle }}</h1>
        <p>{{ resolvedDesc }}</p>

        <div v-if="code === '403'" class="err-notes">
          <div><b>学生</b><span>只能访问已加入课程中的已发布资料、检索与自己的会话。</span></div>
          <div><b>教师</b><span>只能管理本人创建的课程；不能读取学生的私人会话。</span></div>
          <div><b>管理员</b><span>仅可访问管理端元数据，不读取课程正文与师生问答。</span></div>
        </div>

        <div class="err-actions">
          <button class="btn primary lg" type="button" @click="goHome">{{ homeLabel }}<ArrowRight /></button>
          <button v-if="auth.isAuthenticated" class="btn outline lg" type="button" @click="switchAccount"><LogOut />切换账号</button>
          <RouterLink v-else class="btn outline lg" to="/register">注册学生账号</RouterLink>
        </div>
        <p class="err-foot">如果你认为这是误判，请返回上一页重新进入，或联系任课教师 / 平台管理员确认课程成员与账号状态。</p>
      </div>
    </main>

    <footer class="err-bottom">
      <span>知课 ICLA · 面向课程学习的智能回答与知识检索系统</span>
      <span>安全拒绝不会泄露受限资源的标题、正文或是否存在。</span>
    </footer>
  </div>
</template>

<style scoped lang="scss">
.error-page {
  position: relative;
  min-height: 100vh;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background:
    radial-gradient(ellipse 54% 48% at 50% 4%, #efedff 0%, #f8f7ff 48%, rgba(255, 255, 255, 0) 78%),
    #fbfbfe;
  padding: 0 32px;
}
.err-orb { position: absolute; border-radius: 50%; filter: blur(2px); pointer-events: none; &.one { width: 420px; height: 420px; left: -170px; top: 8%; background: radial-gradient(circle, rgba(156, 142, 255, 0.17), transparent 68%); } &.two { width: 360px; height: 360px; right: -140px; bottom: 6%; background: radial-gradient(circle, rgba(111, 180, 255, 0.12), transparent 68%); } }
.err-top { position: relative; z-index: 1; display: flex; align-items: center; justify-content: space-between; gap: 12px; height: 78px; width: min(100%, 1140px); margin: 0 auto; flex-shrink: 0; }
.err-brand { display: inline-flex; align-items: center; gap: 8px; color: var(--ink-strong); font-size: 20px; font-weight: 750; img { width: 32px; height: 32px; border-radius: 10px; } em { font-style: normal; font-size: 9.5px; color: var(--accent); background: var(--accent-soft); border: 1px solid var(--accent-line); border-radius: 5px; padding: 2px 5px; letter-spacing: 0.08em; font-weight: 700; } &:hover { color: var(--ink-strong); } }
.err-role { font-size: 11.5px; color: var(--muted); background: rgba(255, 255, 255, 0.7); border: 1px solid var(--line); border-radius: 999px; padding: 5px 11px; backdrop-filter: blur(8px); }
.err-main { position: relative; z-index: 1; flex: 1; display: grid; place-items: center; padding: 18px 0 34px; }
.err-card {
  width: min(100%, 660px);
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 32px 36px 30px;
  background: rgba(255, 255, 255, 0.82);
  border: 1px solid rgba(232, 229, 248, 0.95);
  border-radius: 27px;
  box-shadow: 0 30px 80px rgba(45, 38, 100, 0.10);
  backdrop-filter: blur(16px);
  position: relative;
  overflow: hidden;
  &::before { content: ''; position: absolute; inset: 0 0 auto; height: 3px; background: linear-gradient(90deg, transparent, #9d90ff, transparent); opacity: 0.7; }
}
.err-code { font-size: clamp(86px, 12vw, 128px); font-weight: 800; line-height: 1; letter-spacing: -0.06em; color: transparent; background: linear-gradient(150deg, #d9d2ff 0%, #a99cfb 48%, #7767ef 100%); -webkit-background-clip: text; background-clip: text; margin-bottom: 2px; user-select: none; }
.err-badge { display: inline-flex; align-items: center; gap: 5px; font-size: 9.5px; font-weight: 680; letter-spacing: 0.12em; color: var(--accent); background: var(--accent-soft); border: 1px solid #e2ddff; border-radius: 999px; padding: 4px 9px; margin-bottom: 12px; svg { width: 12px; height: 12px; } }
.err-card h1 { font-size: 25px; font-weight: 720; letter-spacing: -0.025em; color: var(--ink-strong); }
.err-card > p { margin-top: 9px; color: var(--muted); font-size: 13px; line-height: 1.85; max-width: 470px; }
.err-notes { display: flex; flex-direction: column; gap: 5px; width: 100%; max-width: 480px; margin-top: 16px; padding: 11px 13px; border-radius: 12px; background: var(--surface-2); border: 1px solid var(--line-soft); text-align: left; > div { display: flex; gap: 8px; font-size: 10.5px; line-height: 1.65; align-items: baseline; } b { flex: 0 0 38px; font-size: 10.5px; font-weight: 650; color: var(--ink); } span { color: var(--muted); } }
.err-actions { display: flex; flex-wrap: wrap; justify-content: center; gap: 8px; margin-top: 22px; }
.err-foot { font-size: 10.5px !important; color: var(--faint) !important; margin-top: 16px !important; line-height: 1.7 !important; }
.err-bottom { position: relative; z-index: 1; display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 6px 14px; width: min(100%, 1140px); margin: 0 auto; padding: 14px 0 18px; color: var(--faint); font-size: 10px; border-top: 1px solid rgba(228, 228, 241, 0.8); }
@media (max-width: 640px) {
  .error-page { padding: 0 16px; }
  .err-top { height: 64px; }
  .err-card { padding: 26px 18px 24px; border-radius: 22px; }
  .err-card h1 { font-size: 21px; }
  .err-actions .btn { width: 100%; }
  .err-bottom { justify-content: center; text-align: center; }
}
</style>
