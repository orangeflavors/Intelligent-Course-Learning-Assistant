import { fileExtOf } from '@/utils/format'
import { codePointLength } from './useTeacherFormat'

export const TEACHER_UPLOAD_ACCEPT = '.pdf,.docx,.pptx,.txt,.md'
export const TEACHER_UPLOAD_MAX_BYTES = 50 * 1024 * 1024
export const TEACHER_UPLOAD_MAX_LABEL = '50 MiB'
export const TEACHER_UPLOAD_EXTENSIONS = ['pdf', 'docx', 'pptx', 'txt', 'md']

export const TEACHER_UPLOAD_RULES = [
  '支持 PDF、DOCX、PPTX、TXT、Markdown（.md），每次仅上传一个文件。',
  '单文件不超过 50 MiB；PDF 不超过 200 页、PPTX 不超过 200 张幻灯片。',
  '仅提取文本层，不做 OCR：扫描件、图片中的文字或公式可能无法识别。',
]

/** Lightweight client-side pre-check only; real type/content checks stay on the server. */
export function validateTeacherFile(file: File): string | null {
  const ext = fileExtOf(file.name || '')
  if (!TEACHER_UPLOAD_EXTENSIONS.includes(ext)) {
    return '仅支持 .pdf、.docx、.pptx、.txt、.md 文件，请重新选择。'
  }
  if (!file.size || file.size <= 0) {
    return '文件内容为空，请重新选择。'
  }
  if (file.size > TEACHER_UPLOAD_MAX_BYTES) {
    return '文件超过 50 MiB 上限，请压缩或拆分后重新上传。'
  }
  return null
}

export function titleFromFilename(fileName: string): string {
  const rawName = (fileName || '').trim()
  const base = rawName.replace(/\.[^.]+$/, '').trim()
  const title = Array.from(base || rawName).slice(0, 150).join('').trim()
  return title || '未命名资料'
}

/** Friendly, actionable guidance for synchronous upload failures. */
export const fileUploadErrorHelp: Record<string, string> = {
  FILE_TOO_LARGE: '文件超过 50 MiB 上限，请压缩或拆分后重新上传。',
  FILE_TYPE_UNSUPPORTED: '仅支持 PDF、DOCX、PPTX、TXT、Markdown 文件，请重新选择。',
  FILE_FORMAT_MISMATCH: '文件实际格式与扩展名不符或包含不安全内容，请确认文件来源后重新导出。',
  FILE_ENCRYPTED: '文件已加密，请解除密码保护后重新上传。',
  FILE_EMPTY: '文件内容为空，请选择包含正文的文件。',
  FILE_CORRUPTED: '文件已损坏或无法打开，请重新导出后再上传。',
  FILE_PAGE_LIMIT_EXCEEDED: '文件页数或幻灯片数超过 200 页上限，请拆分后上传。',
  FILE_CONTENT_TOO_LARGE: '可提取文本过多，请拆分或精简文件后上传。',
  FILE_DECODE_FAILED: '文件文本编码无法识别，请另存为 UTF-8 后重试。',
}

/** Suggested next step included in DUPLICATE_CONTENT errors by the API. */
export const duplicateSuggestionText: Record<string, string> = {
  RETRY_FAILED_VERSION: '同一资料已有内容相同的失败版本，可在版本历史中重试该版本，无需重新上传。',
  UPLOAD_REVISED_FILE: '相同内容已存在于该资料的历史版本中，请修改内容后重新上传修订文件。',
  USE_EXISTING_MATERIAL: '相同内容已存在于本知识库的其他资料中，请前往该资料查看或上传修订版。',
}

export function duplicateSuggestion(code: string): string {
  return duplicateSuggestionText[code] || '请检查已有资料，避免重复创建。'
}

export function titleLength(value: string): number {
  return codePointLength(value.trim())
}
