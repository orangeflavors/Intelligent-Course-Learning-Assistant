import { h, type VNode } from 'vue'
import { ElMessageBox } from 'element-plus'

export interface TeacherConfirmOptions {
  title: string
  message: string | VNode
  confirmText?: string
  cancelText?: string
  danger?: boolean
}

/**
 * Wraps ElMessageBox.confirm and always resolves to a boolean, so callers never leave an
 * unhandled rejection when the teacher cancels or closes the dialog.
 */
export async function confirmTeacherAction(options: TeacherConfirmOptions): Promise<boolean> {
  try {
    await ElMessageBox.confirm(options.message, options.title, {
      confirmButtonText: options.confirmText || '确认',
      cancelButtonText: options.cancelText || '取消',
      confirmButtonType: options.danger ? 'danger' : 'primary',
      type: options.danger ? 'warning' : 'info',
      customClass: 'teacher-confirm-box',
      closeOnClickModal: false,
      distinguishCancelAndClose: true,
      // Destructive confirmations must never focus the confirm button by default.
      autofocus: !options.danger,
    })
    return true
  } catch {
    return false
  }
}

export async function alertTeacher(options: { title: string; message: string | VNode; confirmText?: string }): Promise<void> {
  try {
    await ElMessageBox.alert(options.message, options.title, {
      confirmButtonText: options.confirmText || '知道了',
      customClass: 'teacher-confirm-box',
      closeOnClickModal: false,
    })
  } catch {
    // Dismissed via X / Esc — nothing to do.
  }
}

/** Structured message for destructive confirmations. Rendered by Vue, never as raw HTML. */
export function confirmListMessage(intro: string, items: string[], outro?: string): VNode {
  return h('div', { class: 'teacher-confirm-content' }, [
    h('p', { style: 'margin: 0 0 8px; color: var(--ink-strong); font-weight: 600; line-height: 1.7;' }, intro),
    h(
      'ul',
      { style: 'margin: 0 0 8px; padding-left: 18px; list-style: disc; display: flex; flex-direction: column; gap: 4px;' },
      items.map((item) => h('li', { style: 'line-height: 1.7;' }, item)),
    ),
    ...(outro ? [h('p', { style: 'margin: 0; color: var(--muted); font-size: 12.5px; line-height: 1.7;' }, outro)] : []),
  ])
}
