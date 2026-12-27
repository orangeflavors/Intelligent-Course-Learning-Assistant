<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowRight, BookOpen, Eye, EyeOff, GraduationCap, Lock, ShieldCheck, TriangleAlert, User, Users } from 'lucide-vue-next'
import AuthLayout from '@/components/AuthLayout.vue'
import { useAuthStore } from '@/stores/auth'
import { ApiError, errorMessage } from '@/api/http'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const username = ref('')
const password = ref('')
const showPassword = ref(false)
const busy = ref(false)
const quickBusy = ref<'student' | 'teacher' | 'admin' | null>(null)
const error = ref('')
const notice = ref('')
const cooldown = ref(0)
let countdown: number | undefined

const demoAccounts = [
  { key: 'student' as const, username: 'student', label: '学生', name: '林同学', desc: '检索 · 提问 · 核对原文', icon: GraduationCap, tone: 'student' },
  { key: 'teacher' as const, username: 'teacher', label: '教师', name: '陈知远', desc: '建课 · 资料发布 · 教学管理', icon: Users, tone: 'teacher' },
  { key: 'admin' as const, username: 'admin', label: '管理员', name: '平台管理员', desc: '账号 · 课程治理 · 审计', icon: ShieldCheck, tone: 'admin' },
]

const canSubmit = computed(() => !busy.value && !quickBusy.value && cooldown.value <= 0)

onMounted(() => {
  if (route.query.registered !== undefined) notice.value = '注册成功，请使用新账号登录。'
  else if (route.query.expired !== undefined) notice.value = '登录状态已失效，请重新登录。'
  else if (auth.sessionNotice) notice.value = auth.sessionNotice
  if (auth.sessionNotice) auth.sessionNotice = null
  if (route.query.registered !== undefined || route.query.expired !== undefined) {
    const rest = { ...route.query }
    delete rest.registered
    delete rest.expired
    router.replace({ path: route.path, query: rest }).catch(() => {})
  }
})

onBeforeUnmount(() => {
  if (countdown) window.clearInterval(countdown)
})

function startCooldown(seconds: number) {
  cooldown.value = Math.max(1, Math.ceil(seconds))
  if (countdown) window.clearInterval(countdown)
  countdown = window.setInterval(() => {
    cooldown.value -= 1
    if (cooldown.value <= 0) {
      cooldown.value = 0
      if (countdown) window.clearInterval(countdown)
      countdown = undefined
    }
  }, 1000)
}

function safeRedirect(): string | null {
  const value = route.query.redirect
  if (typeof value !== 'string') return null
  if (!value.startsWith('/') || value.startsWith('//')) return null
  if (value.startsWith('/login') || value.startsWith('/register')) return null
  return value
}

function afterLogin(mustChange: boolean) {
  if (mustChange) {
    router.replace({ path: '/account/password', query: { force: '1' } })
    return
  }
  if (auth.isAdmin) {
    router.replace('/admin/users')
    return
  }
  const redirect = safeRedirect()
  if (redirect && !redirect.startsWith('/admin')) router.replace(redirect)
  else router.replace('/courses')
}

async function performLogin(account: string, pwd: string, fromQuick = false) {
  if (busy.value || quickBusy.value || cooldown.value > 0) return
  error.value = ''
  notice.value = ''
  if (!fromQuick) {
    if (!account.trim()) { error.value = '请输入用户名。'; return }
    if (!pwd) { error.value = '请输入密码。'; return }
  }
  busy.value = true
  if (fromQuick) quickBusy.value = account as 'student' | 'teacher' | 'admin'
  try {
    const payload = await auth.login(account.trim(), pwd)
    afterLogin(payload.mustChangePassword || Boolean(payload.user.mustChangePassword))
  } catch (err) {
    const apiErr = err instanceof ApiError ? err : null
    if (apiErr?.status === 429) {
      const seconds = apiErr.retryAfter || 60
      startCooldown(seconds)
      error.value = `尝试次数过多，请在 ${cooldown.value} 秒后重试。`
    } else if (apiErr?.status === 401) {
      error.value = '用户名或密码错误，请检查后重试。'
    } else if (apiErr?.status === 422) {
      error.value = apiErr.fieldMessage('username') || apiErr.fieldMessage('password') || apiErr.message
    } else {
      error.value = errorMessage(err, '登录没有成功，请稍后重试。')
    }
  } finally {
    busy.value = false
    quickBusy.value = null
  }
}

function submit() {
  return performLogin(username.value, password.value, false)
}

function quickLogin(account: 'student' | 'teacher' | 'admin') {
  if (!canSubmit.value) return
  username.value = account
  password.value = 'Study123!'
  return performLogin(account, 'Study123!', true)
}
</script>

<template>
  <AuthLayout mode="login">
    <div class="login-head">
      <span class="eyebrow">WELCOME BACK</span>
      <h2>登录学习空间</h2>
      <p>继续你的课程学习，让每个问题都有据可查。</p>
    </div>

    <div v-if="notice" class="login-notice" role="status">
      <span class="notice-dot"></span>{{ notice }}
    </div>

    <form class="login-form" novalidate @submit.prevent="submit">
      <div class="field">
        <label for="login-username">用户名</label>
        <div class="input-wrap">
          <User />
          <input
            id="login-username"
            v-model="username"
            class="input"
            name="username"
            type="text"
            autocomplete="username"
            autocapitalize="off"
            spellcheck="false"
            maxlength="32"
            placeholder="请输入你的用户名"
            :disabled="busy || quickBusy !== null"
          />
        </div>
      </div>

      <div class="field">
        <div class="label-row">
          <label for="login-password">密码</label>
          <span class="label-hint">由管理员或注册时设置</span>
        </div>
        <div class="input-wrap">
          <Lock />
          <input
            id="login-password"
            v-model="password"
            class="input"
            name="password"
            :type="showPassword ? 'text' : 'password'"
            autocomplete="current-password"
            maxlength="64"
            placeholder="请输入登录密码"
            :disabled="busy || quickBusy !== null"
          />
          <button
            class="input-eye"
            type="button"
            :aria-label="showPassword ? '隐藏密码' : '显示密码'"
            :title="showPassword ? '隐藏密码' : '显示密码'"
            @click="showPassword = !showPassword"
          >
            <Eye v-if="!showPassword" /><EyeOff v-else />
          </button>
        </div>
      </div>

      <div v-if="error" class="form-error" role="alert">
        <TriangleAlert />
        <span>{{ error }}</span>
      </div>

      <button class="btn primary lg block login-submit" type="submit" :disabled="!canSubmit">
        <span v-if="busy && !quickBusy" class="spinner"></span>
        <template v-else>登录 <ArrowRight /></template>
      </button>

      <div class="login-switch">
        还没有账号？<RouterLink :to="{ path: '/register', query: route.query.redirect ? { redirect: route.query.redirect } : {} }">注册学生账号</RouterLink>
        <span>·</span>
        <span class="muted">教师与管理员账号由管理员开通</span>
      </div>
    </form>

    <div class="demo-divider"><span>演示账号 · 一键体验</span></div>

    <div class="demo-grid">
      <button
        v-for="account in demoAccounts"
        :key="account.key"
        type="button"
        class="demo-account"
        :class="{ loading: quickBusy === account.key }"
        :disabled="busy || quickBusy !== null || cooldown > 0"
        @click="quickLogin(account.key)"
      >
        <span class="avatar" :class="account.tone">{{ account.label.slice(0, 1) }}</span>
        <span class="demo-text">
          <b>{{ account.label }}</b>
          <small>{{ account.name }} · {{ quickBusy === account.key ? '正在登录…' : account.desc }}</small>
        </span>
        <span v-if="quickBusy === account.key" class="spinner"></span>
        <ArrowRight v-else class="demo-arrow" />
      </button>
    </div>
    <p class="demo-hint">演示环境已预置课程与学习资料；登录后可随时在左下角退出并切换身份。</p>

    <div class="login-foot">
      <BookOpen />
      <span>基于课程资料的 RAG 问答，所有回答均可回到原文核对。</span>
    </div>
  </AuthLayout>
</template>

<style scoped lang="scss">
.login-head {
  margin-bottom: 24px;
  .eyebrow { font-size: 10.5px; letter-spacing: 0.13em; margin-bottom: 12px; }
  h2 { font-size: 29px; font-weight: 720; letter-spacing: -0.025em; }
  p { color: var(--muted); font-size: 13.5px; margin-top: 7px; }
}
.login-notice {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 13px;
  margin-bottom: 16px;
  border-radius: 11px;
  background: var(--success-soft);
  border: 1px solid var(--success-line);
  color: #097c62;
  font-size: 12.5px;
  line-height: 1.6;
  .notice-dot { width: 6px; height: 6px; border-radius: 50%; background: var(--success); flex-shrink: 0; }
}
.login-form {
  display: flex;
  flex-direction: column;
  gap: 15px;
  .field { gap: 7px; }
  .label-row { display: flex; align-items: center; justify-content: space-between; gap: 8px; label { font-size: 13px; font-weight: 600; color: var(--ink-strong); } }
  .label-hint { font-size: 11px; color: var(--faint); }
  .input { height: 46px; font-size: 14px; border-radius: 12px; padding-left: 39px; background: #fdfdfe; }
  .input-wrap > svg { left: 13px; width: 17px; height: 17px; color: #9aa0b5; }
  .input-eye {
    position: absolute;
    right: 6px;
    width: 34px;
    height: 34px;
    display: grid;
    place-items: center;
    color: var(--faint);
    border-radius: 9px;
    svg { width: 17px; height: 17px; }
    &:hover { color: var(--ink); background: var(--surface-2); }
  }
  .input-wrap > input { padding-right: 43px; }
}
.login-submit {
  height: 47px;
  margin-top: 3px;
  font-size: 14.5px;
  svg { width: 17px; height: 17px; }
}
.login-switch {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 5px;
  font-size: 12.5px;
  color: var(--muted);
  margin-top: 1px;
  a { font-weight: 600; }
  .muted { color: var(--faint); font-size: 11.5px; }
}
.demo-divider {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 24px 0 13px;
  color: var(--faint);
  font-size: 11px;
  &::before, &::after { content: ''; height: 1px; flex: 1; background: var(--line); }
  span { white-space: nowrap; letter-spacing: 0.04em; }
}
.demo-grid {
  display: flex;
  flex-direction: column;
  gap: 7px;
}
.demo-account {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 9px 11px;
  border-radius: 12px;
  border: 1px solid var(--line);
  background: #fff;
  text-align: left;
  transition: border-color 0.17s var(--ease), box-shadow 0.17s var(--ease), transform 0.17s var(--ease);
  .avatar { width: 33px; height: 33px; border-radius: 10px; font-size: 12px; box-shadow: none; }
  .demo-text { flex: 1; min-width: 0; }
  b { display: block; font-size: 12.5px; font-weight: 650; color: var(--ink-strong); line-height: 1.4; }
  small { display: block; font-size: 11px; color: var(--muted); margin-top: 1px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  .demo-arrow { width: 15px; height: 15px; color: var(--faint); transition: transform 0.18s var(--ease), color 0.18s; }
  &:hover:not(:disabled) {
    border-color: var(--accent-line);
    box-shadow: 0 6px 16px rgba(62, 51, 140, 0.07);
    transform: translateY(-1px);
    .demo-arrow { color: var(--accent); transform: translateX(2px); }
  }
  &:disabled { opacity: 0.6; cursor: not-allowed; }
  &.loading { border-color: var(--accent-line); }
}
.demo-hint { color: var(--faint); font-size: 10.5px; line-height: 1.6; margin-top: 10px; text-align: center; }
.login-foot {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  margin-top: 23px;
  color: var(--faint);
  font-size: 11px;
  svg { width: 13px; height: 13px; color: var(--accent); opacity: 0.85; }
}
</style>
