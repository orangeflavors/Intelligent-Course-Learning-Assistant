<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, ArrowRight, Check, Eye, EyeOff, Lock, Sparkles, TriangleAlert, User, UserRound } from 'lucide-vue-next'
import AuthLayout from '@/components/AuthLayout.vue'
import { authApi, ApiError, errorMessage } from '@/api'
import { countCodePoints } from '@/utils/highlight'

const route = useRoute()
const router = useRouter()

const form = reactive({ username: '', displayName: '', password: '', confirm: '' })
const showPassword = ref(false)
const busy = ref(false)
const error = ref('')
const cooldown = ref(0)
const touched = reactive({ username: false, displayName: false, password: false, confirm: false })
let countdown: number | undefined

const usernameOk = computed(() => /^[A-Za-z0-9_.-]{4,32}$/.test(form.username.trim()))
const displayNameOk = computed(() => countCodePoints(form.displayName.trim()) >= 1 && countCodePoints(form.displayName.trim()) <= 30)
const passwordRules = computed(() => {
  const p = form.password
  const len = countCodePoints(p)
  return {
    length: len >= 8 && len <= 64,
    mixed: /[A-Za-z]/.test(p) && /\d/.test(p),
    noControl: !/[\u0000-\u001f\u007f]/.test(p),
  }
})
const passwordOk = computed(() => passwordRules.value.length && passwordRules.value.mixed && passwordRules.value.noControl)
const confirmOk = computed(() => form.confirm.length > 0 && form.confirm === form.password)

const usernameError = computed(() => {
  if (!touched.username) return ''
  const v = form.username.trim()
  if (!v) return '请输入用户名。'
  if (!/^[A-Za-z0-9_.-]+$/.test(v)) return '用户名只能包含字母、数字、下划线、点或连字符。'
  if (v.length < 4 || v.length > 32) return '用户名长度须为 4–32 位。'
  return ''
})
const displayNameError = computed(() => {
  if (!touched.displayName) return ''
  const v = form.displayName.trim()
  if (!v) return '请输入显示名称。'
  if (countCodePoints(v) > 30) return '显示名称不能超过 30 个字符。'
  return ''
})
const passwordError = computed(() => {
  if (!touched.password || !form.password) return ''
  if (!passwordOk.value) return '密码须为 8–64 个字符，并同时包含字母和数字。'
  return ''
})
const confirmError = computed(() => {
  if (!touched.confirm || !form.confirm) return ''
  if (form.confirm !== form.password) return '两次输入的密码不一致。'
  return ''
})

const canSubmit = computed(
  () => !busy.value && cooldown.value <= 0 && usernameOk.value && displayNameOk.value && passwordOk.value && confirmOk.value,
)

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

async function submit() {
  touched.username = touched.displayName = touched.password = touched.confirm = true
  if (!canSubmit.value || busy.value) return
  error.value = ''
  busy.value = true
  try {
    await authApi.register({
      username: form.username.trim(),
      displayName: form.displayName.trim(),
      password: form.password,
    })
    const query: Record<string, string> = { registered: '1' }
    if (typeof route.query.redirect === 'string' && route.query.redirect.startsWith('/') && !route.query.redirect.startsWith('//')) {
      query.redirect = route.query.redirect
    }
    router.replace({ path: '/login', query })
  } catch (err) {
    const apiErr = err instanceof ApiError ? err : null
    if (apiErr?.status === 429) {
      const seconds = apiErr.retryAfter || 60
      startCooldown(seconds)
      error.value = `注册请求过于频繁，请在 ${cooldown.value} 秒后重试。`
    } else if (apiErr?.status === 409) {
      error.value = '该用户名不可用，请更换一个用户名后重试。'
    } else if (apiErr?.status === 422) {
      error.value = apiErr.fieldMessage('username') || apiErr.fieldMessage('displayName') || apiErr.fieldMessage('password') || apiErr.message
    } else {
      error.value = errorMessage(err, '注册没有成功，请稍后重试。')
    }
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <AuthLayout mode="register">
    <div class="reg-head">
      <span class="eyebrow">JOIN THE COURSE</span>
      <h2>创建学生账号</h2>
      <p>注册后，使用老师提供的课程邀请码加入课程，即可开始检索与提问。</p>
    </div>

    <form class="reg-form" novalidate @submit.prevent="submit">
      <div class="field">
        <label for="reg-username">用户名 <span class="optional">用于登录</span></label>
        <div class="input-wrap">
          <User />
          <input
            id="reg-username"
            v-model="form.username"
            class="input"
            name="username"
            type="text"
            autocomplete="username"
            autocapitalize="off"
            spellcheck="false"
            maxlength="32"
            placeholder="4–32 位字母、数字、_ . -"
            :class="{ invalid: !!usernameError }"
            :disabled="busy"
            @blur="touched.username = true"
          />
        </div>
        <span v-if="usernameError" class="error-text">{{ usernameError }}</span>
      </div>

      <div class="field">
        <label for="reg-display">显示名称 <span class="optional">同学与老师看到的名字</span></label>
        <div class="input-wrap">
          <UserRound />
          <input
            id="reg-display"
            v-model="form.displayName"
            class="input"
            name="displayName"
            type="text"
            autocomplete="nickname"
            maxlength="30"
            placeholder="例如：林同学"
            :class="{ invalid: !!displayNameError }"
            :disabled="busy"
            @blur="touched.displayName = true"
          />
        </div>
        <span v-if="displayNameError" class="error-text">{{ displayNameError }}</span>
      </div>

      <div class="field">
        <div class="label-row">
          <label for="reg-password">密码</label>
          <span class="label-hint">8–64 位，包含字母和数字</span>
        </div>
        <div class="input-wrap">
          <Lock />
          <input
            id="reg-password"
            v-model="form.password"
            class="input"
            name="password"
            :type="showPassword ? 'text' : 'password'"
            autocomplete="new-password"
            maxlength="64"
            placeholder="设置一个安全的登录密码"
            :class="{ invalid: !!passwordError }"
            :disabled="busy"
            @blur="touched.password = true"
          />
          <button
            class="input-eye"
            type="button"
            :aria-label="showPassword ? '隐藏密码' : '显示密码'"
            @click="showPassword = !showPassword"
          >
            <Eye v-if="!showPassword" /><EyeOff v-else />
          </button>
        </div>
        <div class="rule-row">
          <span :class="{ ok: passwordRules.length }"><Check />8–64 个字符</span>
          <span :class="{ ok: passwordRules.mixed }"><Check />包含字母与数字</span>
        </div>
        <span v-if="passwordError" class="error-text">{{ passwordError }}</span>
      </div>

      <div class="field">
        <label for="reg-confirm">确认密码</label>
        <div class="input-wrap">
          <Lock />
          <input
            id="reg-confirm"
            v-model="form.confirm"
            class="input"
            name="confirmPassword"
            :type="showPassword ? 'text' : 'password'"
            autocomplete="new-password"
            maxlength="64"
            placeholder="再次输入密码"
            :class="{ invalid: !!confirmError }"
            :disabled="busy"
            @blur="touched.confirm = true"
          />
        </div>
        <span v-if="confirmError" class="error-text">{{ confirmError }}</span>
      </div>

      <div v-if="error" class="form-error" role="alert">
        <TriangleAlert /><span>{{ error }}</span>
      </div>

      <button class="btn primary lg block reg-submit" type="submit" :disabled="!canSubmit">
        <span v-if="busy" class="spinner"></span>
        <template v-else><Sparkles />创建账号 <ArrowRight /></template>
      </button>

      <p class="reg-note">注册即表示你了解：回答由 AI 依据课程资料生成，请核对引用原文，重要事项以任课教师确认为准。</p>
    </form>

    <div class="reg-foot">
      <RouterLink :to="{ path: '/login', query: route.query.redirect ? { redirect: route.query.redirect } : {} }">
        <ArrowLeft />已有账号，返回登录
      </RouterLink>
      <span>教师与管理员账号由管理员开通，不通过此页面注册。</span>
    </div>
  </AuthLayout>
</template>

<style scoped lang="scss">
.reg-head {
  margin-bottom: 20px;
  .eyebrow { font-size: 10.5px; letter-spacing: 0.13em; margin-bottom: 12px; }
  h2 { font-size: 28px; font-weight: 720; letter-spacing: -0.025em; }
  p { color: var(--muted); font-size: 13px; margin-top: 7px; line-height: 1.7; }
}
.reg-form {
  display: flex;
  flex-direction: column;
  gap: 12px;
  .field { gap: 6px; }
  .label-row { display: flex; align-items: center; justify-content: space-between; gap: 8px; label { font-size: 13px; font-weight: 600; color: var(--ink-strong); } }
  .label-hint { font-size: 11px; color: var(--faint); }
  label > .optional { font-weight: 450; font-size: 11px; color: var(--faint); }
  .input { height: 44px; font-size: 13.5px; border-radius: 12px; padding-left: 38px; background: #fdfdfe; }
  .input.invalid { border-color: var(--danger); }
  .input-wrap > svg { left: 12px; width: 16px; height: 16px; color: #9aa0b5; }
  .input-eye {
    position: absolute;
    right: 6px;
    width: 32px;
    height: 32px;
    display: grid;
    place-items: center;
    color: var(--faint);
    border-radius: 9px;
    svg { width: 16px; height: 16px; }
    &:hover { color: var(--ink); background: var(--surface-2); }
  }
  .input-wrap > input { padding-right: 40px; }
}
.rule-row {
  display: flex;
  flex-wrap: wrap;
  gap: 5px 12px;
  font-size: 11px;
  color: var(--faint);
  span { display: inline-flex; align-items: center; gap: 3px; transition: color 0.16s; svg { width: 11px; height: 11px; opacity: 0.45; } }
  span.ok { color: var(--success); svg { opacity: 1; } }
}
.reg-submit {
  height: 46px;
  margin-top: 4px;
  font-size: 14px;
  svg { width: 16px; height: 16px; }
}
.reg-note { color: var(--faint); font-size: 10.5px; line-height: 1.65; text-align: center; margin-top: 1px; }
.reg-foot {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  margin-top: 18px;
  font-size: 11.5px;
  color: var(--faint);
  a { display: inline-flex; align-items: center; gap: 4px; font-size: 13px; font-weight: 600; svg { width: 14px; height: 14px; } }
}
</style>
