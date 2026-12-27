/**
 * Shared rename dialog + delete confirmation for the QA home and session pages.
 * The dialog markup lives in the pages; this module owns validation, idempotency
 * and error classification so both entry points behave identically.
 */
import { computed, nextTick, ref, watch, type Ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { errorMessage, isApiError, newIdempotencyKey, qaApi } from '@/api'
import type { QaSession } from '@/types'
import { countCodePoints } from '@/utils/highlight'

export interface QaRenameHandlers {
  onUpdated: (session: QaSession) => void | Promise<void>
  /** Session disappeared (404 or deleted elsewhere). */
  onGone?: () => void | Promise<void>
  /** Course disabled or access revoked while renaming. */
  onDisabled?: () => void | Promise<void>
}

export interface QaRenameDialog {
  open: Ref<boolean>
  title: Ref<string>
  error: Ref<string>
  errorRequestId: Ref<string>
  saving: Ref<boolean>
  inputEl: Ref<HTMLInputElement | null>
  codePointLength: Ref<number>
  invalidReason: Ref<string>
  canSave: Ref<boolean>
  openFor: (target: { id: string; title: string }) => void
  toggle: (value: boolean) => void
  close: () => void
  submit: () => Promise<void>
}

export function useQaSessionRename(handlers: QaRenameHandlers): QaRenameDialog {
  const open = ref(false)
  const targetId = ref('')
  const title = ref('')
  const error = ref('')
  const errorRequestId = ref('')
  const saving = ref(false)
  const inputEl = ref<HTMLInputElement | null>(null)
  let key = newIdempotencyKey()

  const trimmed = computed(() => title.value.trim())
  const codePointLength = computed(() => countCodePoints(trimmed.value))
  const invalidReason = computed(() => {
    if (!trimmed.value) return '会话标题不能为空。'
    if (codePointLength.value > 60) return '会话标题不能超过 60 个字符。'
    if (/[\u0000-\u001f\u007f]/.test(title.value)) return '会话标题不能包含控制字符。'
    return ''
  })
  const canSave = computed(() => !saving.value && !invalidReason.value)

  watch(title, () => {
    // Idempotency fingerprint includes the title: a changed title is a new intent.
    key = newIdempotencyKey()
    error.value = ''
    errorRequestId.value = ''
  })

  function openFor(target: { id: string; title: string }) {
    targetId.value = target.id
    title.value = target.title
    error.value = ''
    errorRequestId.value = ''
    key = newIdempotencyKey()
    open.value = true
    void nextTick(() => {
      inputEl.value?.focus()
      inputEl.value?.select()
    })
  }

  function close() {
    if (saving.value) return
    open.value = false
  }

  function toggle(value: boolean) {
    if (saving.value && !value) return
    if (!value) error.value = ''
    open.value = value
  }

  function setError(message: string, requestId = '') {
    error.value = message
    errorRequestId.value = requestId
  }

  async function submit(): Promise<void> {
    if (saving.value || invalidReason.value || !targetId.value) return
    const nextTitle = title.value.trim()
    saving.value = true
    error.value = ''
    errorRequestId.value = ''
    try {
      const updated = await qaApi.renameSession(targetId.value, nextTitle, key)
      ElMessage.success('会话已重命名。')
      open.value = false
      await handlers.onUpdated(updated)
    } catch (err) {
      if (isApiError(err)) {
        if (err.status === 401) {
          open.value = false
          return
        }
        if (err.status === 404) {
          ElMessage.warning('会话不存在或已被删除。')
          open.value = false
          await handlers.onGone?.()
          return
        }
        if (err.status === 403) {
          if (err.code === 'COURSE_DISABLED') {
            open.value = false
            await handlers.onDisabled?.()
            return
          }
          setError('当前账号无权修改这个会话。', err.requestId)
          return
        }
        if (err.status === 409 && err.code === 'IDEMPOTENCY_KEY_REUSED') {
          key = newIdempotencyKey()
          setError('请求冲突，已准备重新提交，请再试一次。', err.requestId)
          return
        }
        if (err.status === 409 && err.code === 'IDEMPOTENCY_IN_PROGRESS') {
          setError('上一次改名仍在处理中，请稍候再试一次。', err.requestId)
          return
        }
        if (err.status === 429) {
          setError(err.retryAfter ? `操作过于频繁，请在约 ${err.retryAfter} 秒后重试。` : '操作过于频繁，请稍后重试。', err.requestId)
          return
        }
        if (err.status === 422) {
          setError(err.fieldMessage('title') || err.message || '标题不符合要求，请检查后重试。', err.requestId)
          return
        }
        setError('改名没有成功，请稍后重试。', err.requestId)
        return
      }
      // Ambiguous network/5xx failures keep the same key so a retry can replay safely.
      setError('改名请求未确认，请稍后重试。', '')
    } finally {
      saving.value = false
    }
  }

  return { open, title, error, errorRequestId, saving, inputEl, codePointLength, invalidReason, canSave, openFor, toggle, close, submit }
}

/**
 * Destructive confirmation for G6. Cancelling never fires a request; confirming
 * carries the exact consequences required by the design (immediate block, old
 * links and citations invalid, 24h cleanup, irreversible).
 */
export async function confirmDeleteSession(title: string): Promise<boolean> {
  const name = title.trim() || '该会话'
  try {
    await ElMessageBox.confirm(
      `删除后，会话「${name}」将立即被阻断：旧链接与其中的引用都将失效；系统将在 24 小时内清理相关数据，且不可恢复。`,
      '删除会话',
      {
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
        type: 'warning',
        autofocus: false,
        distinguishCancelAndClose: true,
        closeOnClickModal: false,
        confirmButtonClass: 'qa-confirm-danger',
      },
    )
    return true
  } catch {
    return false
  }
}

/** Builds a friendly request-id line from an API error without leaking internals. */
export function describeRequestError(err: unknown, fallback: string): { message: string; requestId: string } {
  if (isApiError(err)) {
    return { message: err.message || fallback, requestId: err.requestId || '' }
  }
  return { message: errorMessage(err, fallback), requestId: '' }
}
