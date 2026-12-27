<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  AlertCircle,
  Check,
  Copy,
  Info,
  KeyRound,
  LoaderCircle,
  LockKeyhole,
  RefreshCw,
  ShieldCheck,
  X,
} from 'lucide-vue-next'
import { courseApi } from '@/api'
import type { InviteCodeInfo } from '@/types'
import { formatFullDateTime } from '@/utils/format'
import { useAuthStore } from '@/stores/auth'
import { confirmListMessage, confirmTeacherAction } from '@/composables/useTeacherConfirm'
import { copyText } from '@/composables/useTeacherClipboard'
import {
  isTransientError,
  teacherErrorHeading,
  teacherErrorInfo,
  teacherErrorText,
  type TeacherErrorInfo,
} from '@/composables/useTeacherRequest'

const props = defineProps<{
  courseId: string
  courseName: string
}>()

const auth = useAuthStore()
const invite = ref<InviteCodeInfo | null>(null)
const loading = ref(true)
const error = ref<TeacherErrorInfo | null>(null)
const actionError = ref<TeacherErrorInfo | null>(null)
const busy = ref(false)
const oneTimeCode = ref('')
const resetFlag = ref(false)
const oneTimeCreatedAt = ref('')
const codeDialogOpen = ref(false)
const copied = ref(false)
let seq = 0
let copyTimer: ReturnType<typeof setTimeout> | null = null

const isActive = computed(() => !!invite.value?.active)
const maskedDisplay = computed(() => invite.value?.maskedCode || '••••-••••-••••')
const codeGroups = computed(() => oneTimeCode.value.split('-').filter(Boolean))
const codeAria = computed(() => `完整邀请码：${oneTimeCode.value}`)

const actionNote = computed(() => {
  const info = actionError.value
  if (!info) return ''
  if (info.code === 'INVITE_CONFLICT') return '这是并发重置冲突，旧邀请码状态以刷新后的信息为准；请稍后重试。'
  if (isTransientError(info)) return '生成结果尚未确认：若请求已成功，旧邀请码可能已失效。请再次点击“重置邀请码”获取新的可用邀请码。'
  if (info.code === 'RATE_LIMITED') return '生成 / 重置邀请码有频率限制，请稍后重试；限流不会撤销现有邀请码。'
  if (info.code === 'COURSE_DISABLED') return '课程停用期间无法生成邀请码，请等待管理员恢复课程。'
  if (info.code === 'FORBIDDEN') return '仅本课程的授课教师可以生成或重置邀请码。'
  return ''
})

async function load(background = false): Promise<void> {
  const mine = ++seq
  if (!background) {
    loading.value = true
    error.value = null
  }
  try {
    const data = await courseApi.getInvite(props.courseId)
    if (mine !== seq) return
    invite.value = data
    error.value = null
  } catch (e) {
    if (mine !== seq) return
    if (!background || !invite.value) {
      error.value = teacherErrorInfo(e, '邀请码信息加载失败，请稍后重试。')
    }
  } finally {
    if (mine === seq) loading.value = false
  }
}

watch(
  () => props.courseId,
  () => {
    invite.value = null
    error.value = null
    actionError.value = null
    void load()
  },
  { immediate: true },
)

function clearCopyTimer(): void {
  if (copyTimer) {
    clearTimeout(copyTimer)
    copyTimer = null
  }
}

async function generate(): Promise<void> {
  if (busy.value) return
  const active = isActive.value
  const ok = await confirmTeacherAction({
    title: active ? '重置邀请码？' : '生成邀请码？',
    message: confirmListMessage(
      active ? '重置后，旧邀请码会立即失效：' : '生成后，学生可凭邀请码加入课程：',
      active
        ? ['正在使用旧邀请码的学生将无法再加入；', '已加入课程的学生不受影响；', '新的完整邀请码仅显示一次，关闭弹窗后无法找回。']
        : ['完整邀请码只在生成当次显示一次；', '关闭弹窗后只能看到掩码与末四位；', '请准备好发给学生后再确认生成。'],
      active ? '如需再次更换，可随时重新重置。' : '邀请码不会写入浏览器存储或 URL。',
    ),
    confirmText: active ? '确认重置' : '确认生成',
    danger: active,
  })
  if (!ok) return

  busy.value = true
  actionError.value = null
  try {
    // A fresh key is generated for every click: reusing a key could replay a response without
    // the one-time plaintext code. A retry therefore rotates again and shows a brand-new code.
    const res = await courseApi.generateInvite(props.courseId)
    const creator = invite.value?.createdBy || (auth.user ? { id: auth.user.id, displayName: auth.user.displayName } : null)
    invite.value = {
      active: true,
      maskedCode: res.maskedCode,
      last4: res.last4,
      createdAt: res.createdAt,
      ...(creator ? { createdBy: creator } : {}),
    }
    error.value = null
    if (res.code) {
      oneTimeCode.value = res.code
      resetFlag.value = !!res.reset
      oneTimeCreatedAt.value = res.createdAt
      copied.value = false
      codeDialogOpen.value = true
    } else {
      // Extremely defensive: the server only returns the plaintext once and never replays it.
      await alertMissingCode()
      void load(true)
    }
  } catch (e) {
    const info = teacherErrorInfo(e, '生成邀请码没有成功，请稍后重试。')
    actionError.value = info
    // A conflict or a lost response can leave the old code revoked; re-read the authoritative mask.
    void load(true)
  } finally {
    busy.value = false
  }
}

async function alertMissingCode(): Promise<void> {
  actionError.value = {
    status: 0,
    code: 'INVITE_CODE_NOT_RETURNED',
    message: '服务端没有返回完整邀请码。为保障安全，完整邀请码只在生成当次返回；请再次点击“重置邀请码”生成新码。',
    requestId: '',
    retryable: true,
    retryAfter: null,
    fields: [],
    details: null,
  }
}

async function copyCode(): Promise<void> {
  if (!oneTimeCode.value) return
  const ok = await copyText(oneTimeCode.value)
  if (!ok) {
    ElMessage.warning('复制失败，请手动选择邀请码复制。')
    return
  }
  copied.value = true
  ElMessage.success('邀请码已复制')
  clearCopyTimer()
  copyTimer = setTimeout(() => {
    copied.value = false
  }, 1800)
}

function closeCodeDialog(): void {
  codeDialogOpen.value = false
}

function onCodeDialogClosed(): void {
  oneTimeCode.value = ''
  resetFlag.value = false
  oneTimeCreatedAt.value = ''
  copied.value = false
  clearCopyTimer()
  // Refresh metadata so creator / timestamp reflect the authoritative record.
  if (props.courseId) void load(true)
}

onBeforeUnmount(() => {
  oneTimeCode.value = ''
  clearCopyTimer()
})
</script>

<template>
  <section class="invite-card card">
    <div class="invite-glow" aria-hidden="true"></div>
    <div class="invite-head">
      <span class="invite-icon" aria-hidden="true"><KeyRound /></span>
      <div class="invite-copy">
        <div class="invite-title-row">
          <h3>学生邀请码</h3>
          <span v-if="isActive" class="badge tone-success"><i class="dot"></i>生效中</span>
          <span v-else-if="invite && !loading" class="badge tone-neutral">尚未生成</span>
        </div>
        <p class="invite-sub">
          学生凭邀请码加入课程。为保护邀请码，完整码只在生成 / 重置当次显示一次，之后仅保留掩码与末四位。
        </p>
      </div>
      <button
        v-if="invite && !loading"
        type="button"
        class="btn invite-btn"
        :class="isActive ? 'outline' : 'primary'"
        :disabled="busy"
        @click="generate"
      >
        <LoaderCircle v-if="busy" class="spin" />
        <RefreshCw v-else-if="isActive" />
        <KeyRound v-else />
        {{ busy ? (isActive ? '正在重置…' : '正在生成…') : isActive ? '重置邀请码' : '生成邀请码' }}
      </button>
    </div>

    <div v-if="loading && !invite" class="invite-loading" aria-label="正在加载邀请码">
      <div class="skeleton" style="height: 64px; width: 100%; border-radius: 14px"></div>
      <div class="skeleton" style="height: 12px; width: 56%; margin-top: 12px"></div>
    </div>

    <div v-else-if="error" class="invite-inline-error" role="alert">
      <AlertCircle />
      <div class="grow">
        <b>邀请码信息加载失败</b>
        <p>{{ teacherErrorText(error) }}</p>
        <span v-if="error.requestId" class="req-line">
          <span class="faint">请求号</span><span class="mono request-id">{{ error.requestId }}</span>
        </span>
      </div>
      <button type="button" class="btn primary sm" @click="load()"><RefreshCw />重试</button>
    </div>

    <div v-else class="invite-body">
      <template v-if="isActive">
        <div class="masked-panel">
          <div class="masked-main">
            <span class="masked-label"><LockKeyhole />当前邀请码（仅显示掩码）</span>
            <div class="masked-code mono">{{ maskedDisplay }}</div>
          </div>
          <div class="masked-meta">
            <div class="meta-item">
              <span>末四位</span>
              <b class="mono">{{ invite?.last4 || '—' }}</b>
            </div>
            <div class="meta-item">
              <span>创建人</span>
              <b>{{ invite?.createdBy?.displayName || '—' }}</b>
            </div>
            <div class="meta-item">
              <span>创建时间</span>
              <b>{{ formatFullDateTime(invite?.createdAt) }}</b>
            </div>
          </div>
        </div>
        <p class="invite-note">
          <ShieldCheck />
          <span>完整邀请码不会再次显示。如学生遗失，请重置邀请码；重置后旧码立即失效，已加入的学生不受影响。</span>
        </p>
      </template>

      <div v-else class="invite-empty">
        <span class="empty-ico"><KeyRound /></span>
        <div>
          <b>尚未生成邀请码</b>
          <p>学生暂时无法通过邀请码加入课程。点击“生成邀请码”后会一次性展示完整邀请码，请准备好发给学生。</p>
        </div>
      </div>

      <div v-if="actionError" class="form-error invite-action-error" role="alert">
        <AlertCircle />
        <div class="grow">
          <b>{{ teacherErrorHeading(actionError, '生成邀请码没有成功') }}</b>
          <p>{{ teacherErrorText(actionError) }}</p>
          <p v-if="actionNote" class="error-note">{{ actionNote }}</p>
          <span v-if="actionError.requestId" class="req-line">
            <span class="faint">请求号</span><span class="mono request-id">{{ actionError.requestId }}</span>
          </span>
        </div>
        <button type="button" class="icon-btn" aria-label="关闭错误提示" @click="actionError = null"><X /></button>
      </div>
    </div>

    <el-dialog
      v-model="codeDialogOpen"
      :title="resetFlag ? '邀请码已重置' : '邀请码已生成'"
      width="560px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="false"
      :show-close="false"
      destroy-on-close
      @closed="onCodeDialogClosed"
    >
      <div v-if="oneTimeCode" class="code-dialog">
        <div class="code-alert">
          <span class="code-alert-icon"><ShieldCheck /></span>
          <div>
            <b>仅本次显示，关闭后无法找回；请立即发给学生。</b>
            <p>系统只保存掩码与末四位。关闭本窗口后，即使刷新页面或重新打开也不会再次显示完整邀请码。</p>
          </div>
        </div>

        <div class="code-block">
          <span class="code-label">课程邀请码</span>
          <div class="code-display" role="textbox" aria-readonly="true" :aria-label="codeAria" tabindex="0">
            <template v-for="(group, index) in codeGroups" :key="`${group}-${index}`">
              <span class="code-group">{{ group }}</span>
              <span v-if="index < codeGroups.length - 1" class="code-sep" aria-hidden="true">–</span>
            </template>
          </div>
          <div class="code-meta">
            <span>{{ courseName }}</span>
            <i aria-hidden="true"></i>
            <span>{{ formatFullDateTime(oneTimeCreatedAt) }} 生成</span>
            <template v-if="resetFlag">
              <i aria-hidden="true"></i>
              <span class="old-code-off">旧邀请码已立即失效</span>
            </template>
          </div>
        </div>

        <p class="code-hint">
          <Info />
          <span>学生登录后，在“我的课程”页面输入邀请码即可加入。邀请码只能用于当前课程；请通过可靠渠道发送给学生，不要公开张贴。</span>
        </p>
      </div>
      <template #footer>
        <div class="code-footer">
          <button type="button" class="btn outline" @click="copyCode">
            <Check v-if="copied" /><Copy v-else />{{ copied ? '已复制' : '复制邀请码' }}
          </button>
          <button type="button" class="btn primary" @click="closeCodeDialog">我已保存，关闭</button>
        </div>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped lang="scss">
.invite-card {
  position: relative;
  padding: 21px 22px 18px;
  overflow: hidden;
  background:
    radial-gradient(ellipse 55% 130% at 100% 0%, rgba(239, 237, 255, 0.9), transparent 70%),
    var(--surface);
}
.invite-glow {
  position: absolute;
  width: 210px;
  height: 210px;
  right: -80px;
  top: -110px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(139, 124, 255, 0.16), transparent 68%);
  pointer-events: none;
}
.invite-head {
  position: relative;
  display: flex;
  align-items: flex-start;
  gap: 12px;
  flex-wrap: wrap;
}
.invite-icon {
  width: 44px;
  height: 44px;
  border-radius: 14px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  color: var(--accent);
  background: var(--surface);
  border: 1px solid #e5e1fb;
  box-shadow: var(--shadow-xs);
  svg { width: 22px; height: 22px; }
}
.invite-copy {
  flex: 1;
  min-width: 220px;
  .invite-title-row {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
    h3 { font-size: 17px; font-weight: 690; color: var(--ink-strong); }
  }
}
.invite-sub {
  margin-top: 4px;
  max-width: 640px;
  color: var(--muted);
  font-size: 12.5px;
  line-height: 1.7;
}
.invite-btn { flex-shrink: 0; }
.invite-loading {
  margin-top: 16px;
}
.invite-body {
  position: relative;
  margin-top: 15px;
}
.invite-inline-error {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  margin-top: 15px;
  padding: 12px 14px;
  border-radius: 13px;
  border: 1px solid var(--danger-line);
  background: var(--danger-soft);
  color: #a33d4f;
  font-size: 12.5px;
  line-height: 1.65;
  > svg { width: 17px; height: 17px; flex-shrink: 0; margin-top: 2px; }
  b { display: block; font-weight: 680; }
  p { margin-top: 1px; }
  .btn { flex-shrink: 0; }
  .req-line { display: inline-flex; align-items: center; gap: 4px; font-size: 10.5px; margin-top: 5px; }
  .request-id { background: rgba(255, 255, 255, 0.65); border-color: var(--danger-line); }
}
.masked-panel {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  padding: 14px 16px;
  border-radius: 15px;
  border: 1px dashed #d7d2f3;
  background: linear-gradient(140deg, #fbfaff 0%, #ffffff 78%);
}
.masked-main {
  min-width: 0;
}
.masked-label {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--muted);
  font-size: 11.5px;
  svg { width: 13px; height: 13px; color: var(--accent); }
}
.masked-code {
  margin-top: 4px;
  color: var(--ink-strong);
  font-size: 25px;
  font-weight: 600;
  letter-spacing: 0.1em;
  line-height: 1.25;
  user-select: all;
  overflow-wrap: anywhere;
}
.masked-meta {
  display: grid;
  grid-template-columns: repeat(3, auto);
  gap: 6px 22px;
}
.meta-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  > span {
    font-size: 10px;
    color: var(--faint);
    letter-spacing: 0.04em;
  }
  b {
    font-size: 12px;
    color: var(--ink);
    font-weight: 600;
    white-space: nowrap;
  }
  b.mono { font-size: 12.5px; letter-spacing: 0.03em; }
}
.invite-note {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin-top: 10px;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.7;
  svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 3px; color: var(--accent); }
}
.invite-empty {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 14px 16px;
  border-radius: 14px;
  border: 1px dashed var(--line-strong);
  background: var(--surface-2);
  b { display: block; font-size: 13.5px; font-weight: 650; color: var(--ink-strong); }
  p { margin-top: 2px; color: var(--muted); font-size: 12px; line-height: 1.65; }
  .empty-ico {
    width: 38px;
    height: 38px;
    border-radius: 12px;
    display: grid;
    place-items: center;
    flex-shrink: 0;
    background: var(--surface);
    border: 1px solid var(--line);
    color: var(--faint);
    svg { width: 18px; height: 18px; }
  }
}
.invite-action-error {
  margin-top: 12px;
  align-items: flex-start;
  > svg { flex-shrink: 0; margin-top: 2px; }
  b { display: block; font-size: 12.5px; }
  p { font-size: 12px; line-height: 1.65; margin-top: 1px; }
  .error-note { color: #9c5a66; font-size: 11.5px; }
  .req-line { display: inline-flex; align-items: center; gap: 4px; font-size: 10.5px; margin-top: 5px; }
}

.code-dialog {
  display: flex;
  flex-direction: column;
  gap: 15px;
}
.code-alert {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 12px 13px;
  border-radius: 13px;
  background: var(--warning-soft);
  border: 1px solid var(--warning-line);
  color: #8f5c10;
  b { display: block; font-size: 13px; font-weight: 680; }
  p { margin-top: 2px; font-size: 11.5px; line-height: 1.65; color: #9a6a22; }
}
.code-alert-icon {
  width: 32px;
  height: 32px;
  border-radius: 10px;
  background: #fff;
  border: 1px solid var(--warning-line);
  display: grid;
  place-items: center;
  flex-shrink: 0;
  color: var(--warning);
  svg { width: 17px; height: 17px; }
}
.code-block {
  padding: 18px 16px 14px;
  border-radius: 16px;
  border: 1px solid var(--accent-line);
  background:
    radial-gradient(ellipse 80% 100% at 50% 0%, #f2f0ff 0%, #fcfbff 60%, #ffffff 100%);
  text-align: center;
}
.code-label {
  display: block;
  font-size: 10.5px;
  font-weight: 680;
  letter-spacing: 0.12em;
  color: var(--accent);
  text-transform: uppercase;
}
.code-display {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 4px;
  margin: 10px 0 10px;
  padding: 8px 6px 10px;
  font-family: var(--font-mono);
  color: var(--ink-strong);
  user-select: all;
  cursor: text;
  outline: none;
  &:focus-visible {
    outline: 3px solid rgba(101, 86, 234, 0.32);
    outline-offset: 2px;
    border-radius: 10px;
  }
}
.code-group {
  font-size: 34px;
  font-weight: 700;
  letter-spacing: 0.12em;
  line-height: 1.25;
  padding: 2px 2px 2px 7px;
  border-radius: 9px;
  background: rgba(255, 255, 255, 0.7);
}
.code-sep {
  font-size: 24px;
  font-weight: 500;
  color: #b7b0ea;
  padding: 0 1px;
}
.code-meta {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 4px 8px;
  color: var(--muted);
  font-size: 11px;
  > i { width: 3px; height: 3px; border-radius: 50%; background: var(--line-strong); }
  .old-code-off { color: var(--warning); font-weight: 600; }
}
.code-hint {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.7;
  svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 3px; color: var(--accent); }
}
.code-footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 8px;
}

@media (max-width: 760px) {
  .masked-meta { grid-template-columns: repeat(2, auto); }
  .invite-btn { width: 100%; }
  .code-group { font-size: 27px; }
}
</style>
