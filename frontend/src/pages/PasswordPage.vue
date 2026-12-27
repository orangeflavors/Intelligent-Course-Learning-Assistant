<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Check, Eye, EyeOff, KeyRound, Lock, LogOut, ShieldCheck, TriangleAlert } from 'lucide-vue-next'
import { useAuthStore } from '@/stores/auth'
import { ApiError, errorMessage } from '@/api'
import { countCodePoints } from '@/utils/highlight'
import { formatDate, roleLabel } from '@/utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const force = computed(() => route.query.force === '1' || auth.mustChangePassword)
const form = reactive({ current: '', next: '', confirm: '' })
const showCurrent = ref(false)
const showNext = ref(false)
const busy = ref(false)
const error = ref('')
const fieldErrors = reactive({ current: '', next: '', confirm: '' })
const cooldown = ref(0)
let timer: number | undefined

const nextLength = computed(() => countCodePoints(form.next))
const checks = computed(() => ({
  length: nextLength.value >= 8 && nextLength.value <= 64,
  mixed: /[A-Za-z]/.test(form.next) && /\d/.test(form.next),
  differ: form.next.length > 0 && form.next !== form.current,
  confirm: form.confirm.length > 0 && form.confirm === form.next,
}))
const canSubmit = computed(() => {
  return !busy.value && cooldown.value <= 0 && !!form.current && checks.value.length && checks.value.mixed && checks.value.differ && checks.value.confirm && !!form.current
})

onBeforeUnmount(() => {
  if (timer) window.clearInterval(timer)
})

function startCooldown(seconds: number) {
  cooldown.value = Math.max(1, Math.ceil(seconds))
  if (timer) window.clearInterval(timer)
  timer = window.setInterval(() => {
    cooldown.value -= 1
    if (cooldown.value <= 0) {
      cooldown.value = 0
      if (timer) window.clearInterval(timer)
      timer = undefined
    }
  }, 1000)
}

function validate(): boolean {
  fieldErrors.current = ''
  fieldErrors.next = ''
  fieldErrors.confirm = ''
  let ok = true
  if (!form.current) { fieldErrors.current = '请输入当前密码。'; ok = false }
  if (!form.next) { fieldErrors.next = '请输入新密码。'; ok = false }
  else if (!checks.value.length || !checks.value.mixed) { fieldErrors.next = '新密码须为 8–64 个字符，并同时包含字母和数字。'; ok = false }
  else if (!checks.value.differ) { fieldErrors.next = '新密码不能与当前密码相同。'; ok = false }
  if (!form.confirm) { fieldErrors.confirm = '请再次输入新密码。'; ok = false }
  else if (form.confirm !== form.next) { fieldErrors.confirm = '两次输入的新密码不一致。'; ok = false }
  return ok
}

async function submit() {
  if (busy.value || cooldown.value > 0) return
  error.value = ''
  if (!validate()) return
  busy.value = true
  try {
    await auth.changePassword(form.current, form.next)
    await router.replace('/login')
  } catch (err) {
    const apiErr = err instanceof ApiError ? err : null
    if (apiErr?.status === 429) {
      const sec = apiErr.retryAfter || 60
      startCooldown(sec)
      error.value = `尝试次数过多，请在 ${cooldown.value} 秒后重试。`
    } else if (apiErr?.code === 'CURRENT_PASSWORD_INCORRECT') {
      fieldErrors.current = '当前密码不正确，请重新输入。'
    } else if (apiErr?.code === 'PASSWORD_POLICY_VIOLATION') {
      fieldErrors.next = apiErr.message || '新密码不符合安全策略。'
    } else if (apiErr?.status === 401) {
      // Auth lost; http interceptor / guard handles redirection.
    } else {
      error.value = errorMessage(err, '修改密码失败，请稍后重试。')
    }
  } finally {
    busy.value = false
  }
}

async function signOut() {
  await auth.logout()
  router.replace('/login')
}
</script>

<template>
  <div class="page-shell password-page">
    <div class="page-head">
      <div class="page-head-main">
        <span class="eyebrow"><ShieldCheck />ACCOUNT SECURITY</span>
        <h1 class="page-title">{{ force ? '请先修改初始密码' : '账号与密码安全' }}</h1>
        <p class="page-sub">{{ force ? '你的账号由管理员创建或重置了密码，首次登录须设置自己的新密码。' : '定期更新密码可以保护你的学习记录与个人会话。' }}</p>
      </div>
      <div v-if="!force" class="page-actions">
        <button class="btn ghost" type="button" @click="router.back()"><ArrowLeft />返回上一页</button>
      </div>
    </div>

    <div class="password-layout">
      <section class="card card-pad password-card">
        <div v-if="force" class="force-banner">
          <KeyRound />
          <div>
            <b>需要先完成密码修改</b>
            <p>当前账号仍使用系统生成或重置的临时密码。修改成功后，所有旧会话都会失效，请使用新密码重新登录。</p>
          </div>
        </div>

        <form class="password-form" novalidate @submit.prevent="submit">
          <div class="field">
            <label for="current-password">当前密码 <span class="req">*</span></label>
            <div class="input-wrap">
              <Lock />
              <input
                id="current-password"
                v-model="form.current"
                class="input"
                :type="showCurrent ? 'text' : 'password'"
                autocomplete="current-password"
                maxlength="64"
                placeholder="输入当前使用的密码"
                :class="{ invalid: !!fieldErrors.current }"
                :disabled="busy"
              />
              <button class="eye-btn" type="button" :aria-label="showCurrent ? '隐藏当前密码' : '显示当前密码'" @click="showCurrent = !showCurrent">
                <Eye v-if="!showCurrent" /><EyeOff v-else />
              </button>
            </div>
            <span v-if="fieldErrors.current" class="error-text">{{ fieldErrors.current }}</span>
          </div>

          <div class="form-sep"></div>

          <div class="field">
            <div class="label-row">
              <label for="new-password">新密码 <span class="req">*</span></label>
              <span class="label-hint">8–64 个字符，包含字母和数字</span>
            </div>
            <div class="input-wrap">
              <Lock />
              <input
                id="new-password"
                v-model="form.next"
                class="input"
                :type="showNext ? 'text' : 'password'"
                autocomplete="new-password"
                maxlength="64"
                placeholder="设置新的登录密码"
                :class="{ invalid: !!fieldErrors.next }"
                :disabled="busy"
              />
              <button class="eye-btn" type="button" :aria-label="showNext ? '隐藏新密码' : '显示新密码'" @click="showNext = !showNext">
                <Eye v-if="!showNext" /><EyeOff v-else />
              </button>
            </div>
            <span v-if="fieldErrors.next" class="error-text">{{ fieldErrors.next }}</span>
          </div>

          <div class="check-grid">
            <span :class="{ ok: checks.length }"><Check />长度 8–64 个字符</span>
            <span :class="{ ok: checks.mixed }"><Check />同时包含字母与数字</span>
            <span :class="{ ok: checks.differ }"><Check />与当前密码不同</span>
            <span :class="{ ok: checks.confirm }"><Check />两次输入一致</span>
          </div>

          <div class="field">
            <label for="confirm-password">确认新密码 <span class="req">*</span></label>
            <div class="input-wrap">
              <Lock />
              <input
                id="confirm-password"
                v-model="form.confirm"
                class="input"
                :type="showNext ? 'text' : 'password'"
                autocomplete="new-password"
                maxlength="64"
                placeholder="再次输入新密码"
                :class="{ invalid: !!fieldErrors.confirm }"
                :disabled="busy"
              />
            </div>
            <span v-if="fieldErrors.confirm" class="error-text">{{ fieldErrors.confirm }}</span>
          </div>

          <div v-if="error" class="form-error" role="alert"><TriangleAlert /><span>{{ error }}</span></div>

          <div class="form-actions">
            <button class="btn primary lg" type="submit" :disabled="!canSubmit">
              <span v-if="busy" class="spinner"></span>
              <template v-else><ShieldCheck />{{ force ? '修改并重新登录' : '保存新密码' }}</template>
            </button>
            <button v-if="force" class="btn ghost" type="button" :disabled="busy" @click="signOut"><LogOut />退出登录</button>
          </div>
        </form>

        <div class="password-tips">
          <ShieldCheck />
          <div>
            <b>修改成功后会发生什么？</b>
            <p>你的全部登录会话与刷新令牌会立即失效，需要用新密码重新登录。当前页面上的旧登录状态也会被清除。</p>
          </div>
        </div>
      </section>

      <aside class="password-side">
        <section class="card card-pad account-card">
          <div class="account-head">
            <span class="avatar lg" :class="auth.isAdmin ? 'admin' : auth.isTeacher ? 'teacher' : 'student'">{{ (auth.user?.displayName || '?').slice(0, 1) }}</span>
            <div>
              <b>{{ auth.user?.displayName }}</b>
              <small>@{{ auth.user?.username }}</small>
            </div>
            <span class="badge tone-violet">{{ roleLabel[auth.user?.platformRole || 'STUDENT'] || auth.roleLabel }}</span>
          </div>
          <dl class="account-info">
            <div><dt>账号状态</dt><dd><span class="badge tone-success"><i class="dot"></i>正常</span></dd></div>
            <div><dt>账号创建</dt><dd>{{ formatDate(auth.user?.createdAt) }}</dd></div>
            <div><dt>登录方式</dt><dd>用户名 + 密码</dd></div>
          </dl>
        </section>

        <section class="card card-pad security-card">
          <h3><ShieldCheck />安全建议</h3>
          <ul>
            <li>不要把密码告诉他人，也不要在多个网站使用同一个密码。</li>
            <li>不要将密码、验证码或登录令牌粘贴到问题、资料或聊天中。</li>
            <li>如怀疑账号被他人使用，请立即修改密码并联系管理员。</li>
            <li>忘记密码时，首期 P0 不提供自助找回，请联系管理员重置临时密码。</li>
          </ul>
        </section>
      </aside>
    </div>
  </div>
</template>

<style scoped lang="scss">
.password-page { max-width: 1080px; }
.password-layout { display: grid; grid-template-columns: minmax(0, 1fr) 300px; gap: 18px; align-items: start; }
.password-card { padding: 26px 28px; }
.force-banner {
  display: flex;
  gap: 11px;
  align-items: flex-start;
  padding: 13px 14px;
  margin-bottom: 20px;
  border-radius: 13px;
  background: var(--accent-soft);
  border: 1px solid #e2ddff;
  color: #5148a7;
  > svg { width: 19px; height: 19px; flex-shrink: 0; margin-top: 1px; }
  b { display: block; font-size: 13px; font-weight: 650; color: #443b96; }
  p { font-size: 11.5px; line-height: 1.7; margin-top: 2px; color: #625ab3; }
}
.password-form { display: flex; flex-direction: column; gap: 14px; max-width: 480px; }
.field > label, .label-row label { font-size: 13px; font-weight: 600; color: var(--ink-strong); }
.field .req { color: var(--danger); }
.label-row { display: flex; align-items: center; justify-content: space-between; gap: 8px; .label-hint { font-size: 10.5px; color: var(--faint); } }
.field .input { height: 44px; border-radius: 11px; padding-left: 37px; padding-right: 42px; }
.field .input.invalid { border-color: var(--danger); }
.input-wrap > svg { left: 12px; width: 16px; height: 16px; color: #9aa0b5; }
.eye-btn { position: absolute; right: 5px; width: 33px; height: 33px; display: grid; place-items: center; color: var(--faint); border-radius: 9px; svg { width: 16px; height: 16px; } &:hover { background: var(--surface-2); color: var(--ink); } }
.form-sep { height: 1px; background: var(--line-soft); margin: 2px 0; }
.check-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 5px 12px; margin-top: -4px; span { display: inline-flex; align-items: center; gap: 4px; font-size: 11px; color: var(--faint); svg { width: 12px; height: 12px; opacity: 0.45; } &.ok { color: var(--success); svg { opacity: 1; } } } }
.form-actions { display: flex; gap: 9px; align-items: center; flex-wrap: wrap; margin-top: 4px; .btn.lg { min-height: 44px; } }
.password-tips { display: flex; gap: 9px; align-items: flex-start; margin-top: 22px; padding: 12px 13px; border-radius: 12px; background: var(--surface-2); border: 1px solid var(--line-soft); > svg { width: 16px; height: 16px; color: var(--accent); flex-shrink: 0; margin-top: 1px; } b { display: block; font-size: 11.5px; font-weight: 620; color: var(--ink); } p { font-size: 11px; color: var(--muted); line-height: 1.7; margin-top: 2px; } }
.password-side { display: flex; flex-direction: column; gap: 12px; }
.account-head { display: flex; align-items: center; gap: 9px; margin-bottom: 13px; > div { flex: 1; min-width: 0; } b { display: block; font-size: 14px; font-weight: 670; color: var(--ink-strong); line-height: 1.4; } small { display: block; font-size: 11px; color: var(--muted); margin-top: 1px; } .badge { flex-shrink: 0; } }
.account-info { display: flex; flex-direction: column; gap: 8px; border-top: 1px solid var(--line-soft); padding-top: 11px; > div { display: flex; align-items: center; justify-content: space-between; gap: 8px; font-size: 11.5px; } dt { color: var(--muted); } dd { color: var(--ink); font-weight: 520; } .badge { min-height: 21px; font-size: 10px; padding: 2px 7px; } }
.security-card { h3 { display: flex; align-items: center; gap: 6px; font-size: 13px; margin-bottom: 9px; svg { width: 15px; height: 15px; color: var(--accent); } } ul { display: flex; flex-direction: column; gap: 7px; } li { position: relative; padding-left: 12px; color: var(--muted); font-size: 11.5px; line-height: 1.7; &::before { content: ''; position: absolute; left: 1px; top: 8px; width: 4px; height: 4px; border-radius: 50%; background: #c4c6db; } } }
@media (max-width: 900px) { .password-layout { grid-template-columns: 1fr; } .password-side { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); align-items: start; } }
@media (max-width: 640px) { .password-card { padding: 18px; } .password-side { grid-template-columns: 1fr; } .check-grid { grid-template-columns: 1fr; } }
</style>
