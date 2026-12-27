import { ElMessage } from 'element-plus'

/** Copy text without ever writing it to storage or logs. */
export async function copyText(text: string): Promise<boolean> {
  if (!text) return false
  try {
    if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
      return true
    }
  } catch {
    // Fall through to the legacy selection-based approach.
  }
  try {
    const area = document.createElement('textarea')
    area.value = text
    area.setAttribute('readonly', '')
    area.style.position = 'fixed'
    area.style.top = '-1000px'
    area.style.opacity = '0'
    document.body.appendChild(area)
    area.select()
    const ok = document.execCommand('copy')
    document.body.removeChild(area)
    return ok
  } catch {
    return false
  }
}

export async function copyWithToast(text: string, successMessage = '已复制'): Promise<boolean> {
  const ok = await copyText(text)
  if (ok) ElMessage.success(successMessage)
  else ElMessage.warning('复制失败，请手动选择文本后复制。')
  return ok
}
