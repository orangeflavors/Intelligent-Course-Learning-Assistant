<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { AlertCircle, Check, Info, LibraryBig, LoaderCircle, Plus, RefreshCw, Sparkles, Upload } from 'lucide-vue-next'
import { materialApi } from '@/api'
import type { KnowledgeBase, MaterialStatus, MaterialSummary, UploadResult, VersionStatus } from '@/types'
import { materialStatusMeta, versionStatusMeta } from '@/utils/format'
import TeacherFileIcon from '@/components/teacher/TeacherFileIcon.vue'
import TeacherFilePicker from '@/components/teacher/TeacherFilePicker.vue'
import {
  duplicateSuggestion,
  fileUploadErrorHelp,
  TEACHER_UPLOAD_RULES,
  titleFromFilename,
  validateTeacherFile,
} from '@/composables/useTeacherUpload'
import { codePointLength } from '@/composables/useTeacherFormat'
import {
  detailText,
  fieldErrorOf,
  isTransientError,
  teacherErrorHeading,
  teacherErrorInfo,
  teacherErrorText,
  type TeacherErrorInfo,
} from '@/composables/useTeacherRequest'
import { useTeacherIdempotency } from '@/composables/useTeacherIdempotency'

const props = withDefaults(
  defineProps<{
    modelValue: boolean
    mode: 'new' | 'revision'
    courseId: string
    material?: MaterialSummary | null
    kbs: KnowledgeBase[]
    kbsLoading?: boolean
    kbsError?: TeacherErrorInfo | null
    initialKbId?: string
  }>(),
  { material: null, kbsLoading: false, kbsError: null, initialKbId: '' },
)

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  (e: 'uploaded', payload: { result: UploadResult; mode: 'new' | 'revision' }): void
  (e: 'go-kb'): void
  (e: 'retry-kbs'): void
}>()

const isNew = computed(() => props.mode === 'new')
const dialogTitle = computed(() => (isNew.value ? '新建资料' : '上传修订版'))

const kbId = ref('')
const title = ref('')
const titleTouched = ref(false)
const allowDuplicate = ref(false)
const file = ref<File | null>(null)
const fileError = ref('')
const titleError = ref('')
const kbError = ref('')
const formError = ref<TeacherErrorInfo | null>(null)
const submitting = ref(false)
const progress = ref(0)
const idem = useTeacherIdempotency()
const titleInputRef = ref<HTMLInputElement | null>(null)

const titleLen = computed(() => codePointLength(title.value))

type KbGate = 'loading' | 'error' | 'empty' | 'ready'
const kbGate = computed<KbGate>(() => {
  if (!isNew.value) return 'ready'
  if (props.kbsError) return 'error'
  if (!props.kbs.length) return props.kbsLoading ? 'loading' : 'empty'
  return 'ready'
})
const canShowForm = computed(() => !isNew.value || kbGate.value === 'ready')

const submitLabel = computed(() => {
  if (!isNew.value) return '上传修订版'
  return '上传并开始解析'
})

const progressLabel = computed(() => {
  if (progress.value >= 100) return '文件已传完，正在等待服务端确认…'
  if (progress.value > 0) return `正在上传文件 ${progress.value}%`
  return '正在上传文件…'
})

const formErrorHeading = computed(() => teacherErrorHeading(formError.value, '上传没有成功'))
const formErrorText = computed(() => teacherErrorText(formError.value))

const conflictNote = computed(() => {
  const info = formError.value
  if (!info) return ''
  if (info.code === 'MATERIAL_TITLE_EXISTS') {
    const existing = detailText(info, 'title') || detailText(info, 'existingTitle')
    return `该知识库中已存在同名资料${existing ? `《${existing}》` : ''}。默认不允许同名；如确需保留两份，可勾选“允许同名资料”或点击下方按钮后再上传。`
  }
  if (info.code === 'DUPLICATE_CONTENT') {
    const existingTitle = detailText(info, 'title') || detailText(info, 'existingTitle')
    const versionNo = detailText(info, 'existingVersionNo') || detailText(info, 'versionNo')
    const statusRaw = detailText(info, 'status')
    const statusLabel =
      versionStatusMeta[statusRaw as VersionStatus]?.label || materialStatusMeta[statusRaw as MaterialStatus]?.label || statusRaw
    let base = '相同内容已存在于'
    base += existingTitle ? `《${existingTitle}》` : '本知识库的已有资料'
    if (versionNo) base += ` v${versionNo}`
    if (statusLabel) base += `（${statusLabel}）`
    const suggestion = detailText(info, 'suggestion')
    return `${base}。${suggestion ? duplicateSuggestion(suggestion) : '请检查已有资料，避免重复创建。'}`
  }
  if (info.code === 'DRAFT_VERSION_EXISTS') {
    return '当前资料已有尚未完成的草稿版本。请关闭本窗口，在资料卡的“查看版本”中发布或删除该草稿后，再上传修订版。'
  }
  if (info.code === 'MATERIAL_WITHDRAWN') {
    return '资料处于已撤回状态，不能上传修订版。请先在资料列表中恢复资料，再上传修订版。'
  }
  if (info.code === 'KB_NOT_FOUND') {
    return '目标知识库可能已被删除。请关闭窗口刷新知识库列表后重试。'
  }
  return ''
})

const errorNote = computed(() => {
  const info = formError.value
  if (!info) return ''
  if (isTransientError(info)) {
    return '当前表单内容已保留。可以重试上传；本次提交沿用同一幂等键，若服务端已受理不会重复创建。'
  }
  if (info.code === 'IDEMPOTENCY_IN_PROGRESS') return '上一次提交仍在处理中，请稍等几秒后重试；不会重复创建资料。'
  if (info.code === 'IDEMPOTENCY_KEY_REUSED') return '提交标识已重置，请再点一次上传。'
  if (info.code === 'RATE_LIMITED') return '当前表单内容会保留，请等待限流窗口结束后再试。'
  if (fileUploadErrorHelp[info.code]) return '当前表单内容已保留，请更换符合要求的文件后重试。'
  if (info.code === 'VALIDATION_FAILED' && info.fields.length === 0) return '请检查表单内容后再试。'
  return ''
})

const showTitleConflictAction = computed(
  () =>
    isNew.value &&
    !!formError.value &&
    formError.value.code === 'MATERIAL_TITLE_EXISTS' &&
    !allowDuplicate.value &&
    !submitting.value,
)

function resetForm(): void {
  kbId.value = ''
  title.value = ''
  titleTouched.value = false
  allowDuplicate.value = false
  file.value = null
  fileError.value = ''
  titleError.value = ''
  kbError.value = ''
  formError.value = null
  submitting.value = false
  progress.value = 0
  idem.reset()
  if (props.mode === 'new') {
    kbId.value =
      props.initialKbId && props.kbs.some((kb) => kb.id === props.initialKbId) ? props.initialKbId : props.kbs[0]?.id || ''
  }
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) resetForm()
  },
)

watch(
  () => props.kbs,
  (list) => {
    if (!props.modelValue || props.mode !== 'new') return
    if (!kbId.value || !list.some((kb) => kb.id === kbId.value)) {
      kbId.value = props.initialKbId && list.some((kb) => kb.id === props.initialKbId) ? props.initialKbId : list[0]?.id || ''
    }
  },
)

function clearFormError(): void {
  formError.value = null
}

function onTitleInput(): void {
  titleTouched.value = true
  titleError.value = ''
  clearFormError()
}

function onFieldEdit(): void {
  kbError.value = ''
  clearFormError()
}

function onAllowDuplicateChange(): void {
  titleError.value = ''
  if (formError.value?.code === 'MATERIAL_TITLE_EXISTS') clearFormError()
}

function onFileChange(next: File | null): void {
  file.value = next
  fileError.value = ''
  clearFormError()
  if (next && isNew.value && (!titleTouched.value || !title.value.trim())) {
    title.value = titleFromFilename(next.name)
    titleTouched.value = false
    titleError.value = ''
  }
}

function onFileRejected(message: string): void {
  file.value = null
  fileError.value = message
  clearFormError()
}

function applyServerFieldErrors(info: TeacherErrorInfo): void {
  const titleMsg = fieldErrorOf(info, 'title')
  if (titleMsg && isNew.value) titleError.value = titleMsg
  const kbMsg = fieldErrorOf(info, 'kbId')
  if (kbMsg && isNew.value) kbError.value = kbMsg
  const fileMsg = fieldErrorOf(info, 'file')
  if (fileMsg) fileError.value = fileMsg
  const allowMsg = fieldErrorOf(info, 'allowDuplicateTitle')
  if (allowMsg) formError.value = { ...info, message: allowMsg }
  if (fileUploadErrorHelp[info.code]) fileError.value = fileUploadErrorHelp[info.code]
  if (info.code === 'MATERIAL_TITLE_EXISTS' && isNew.value) {
    titleError.value = titleError.value || '同一知识库内已存在同名资料，请修改标题或允许同名后重试。'
  }
}

async function submit(): Promise<void> {
  if (submitting.value) return
  if (isNew.value && kbGate.value !== 'ready') return
  titleError.value = ''
  fileError.value = ''
  kbError.value = ''
  formError.value = null

  let invalid = false
  if (isNew.value) {
    if (!kbId.value || !props.kbs.some((kb) => kb.id === kbId.value)) {
      kbError.value = '请选择资料所属的知识库。'
      invalid = true
    }
    const cleanTitle = title.value.trim()
    if (!cleanTitle) {
      titleError.value = '请输入资料标题。'
      invalid = true
    } else if (codePointLength(cleanTitle) > 150) {
      titleError.value = '资料标题不能超过 150 个字符。'
      invalid = true
    }
  }
  const picked = file.value
  if (!picked) {
    fileError.value = '请选择一个要上传的文件。'
    invalid = true
  } else {
    const problem = validateTeacherFile(picked)
    if (problem) {
      fileError.value = problem
      invalid = true
    }
  }
  if (invalid || !picked) {
    await nextTick()
    if (titleError.value) titleInputRef.value?.focus()
    return
  }
  if (!isNew.value && !props.material) {
    formError.value = teacherErrorInfo(new Error('缺少目标资料，请关闭窗口后重试。'), '缺少目标资料，请关闭窗口后重试。')
    return
  }

  submitting.value = true
  progress.value = 0
  const onProgress = (percent: number) => {
    if (submitting.value) progress.value = Math.max(0, Math.min(100, percent))
  }

  try {
    let result: UploadResult
    if (isNew.value) {
      const cleanTitle = title.value.trim()
      const key = idem.forPayload(
        `new|${props.courseId}|${kbId.value}|${cleanTitle}|${allowDuplicate.value}|${picked.name}|${picked.size}|${picked.lastModified}`,
      )
      result = await materialApi.upload(
        props.courseId,
        { file: picked, kbId: kbId.value, title: cleanTitle, allowDuplicateTitle: allowDuplicate.value },
        key,
        onProgress,
      )
    } else {
      const target = props.material as MaterialSummary
      const key = idem.forPayload(`revision|${target.id}|${picked.name}|${picked.size}|${picked.lastModified}`)
      result = await materialApi.uploadVersion(target.id, picked, key, onProgress)
    }
    progress.value = 100
    idem.reset()
    if (isNew.value) {
      ElMessage.success('已上传，正在解析与建索引')
    } else if (result.reused) {
      ElMessage.success(`内容与已有版本一致，已复用现有版本${result.version?.versionNo ? ` v${result.version.versionNo}` : ''}`)
    } else {
      ElMessage.success('修订版已上传，正在解析与建索引')
    }
    emit('uploaded', { result, mode: props.mode })
    emit('update:modelValue', false)
  } catch (error) {
    const info = teacherErrorInfo(error, '上传没有成功，请稍后重试。')
    formError.value = info
    applyServerFieldErrors(info)
    if (info.code === 'IDEMPOTENCY_KEY_REUSED') idem.reset()
  } finally {
    submitting.value = false
  }
}

async function retryWithDuplicateTitle(): Promise<void> {
  if (submitting.value) return
  allowDuplicate.value = true
  titleError.value = ''
  formError.value = null
  await nextTick()
  await submit()
}

function beforeClose(done: () => void): void {
  if (submitting.value) {
    ElMessage.info('文件正在上传，请稍候完成后再关闭。')
    return
  }
  done()
}

function onVisibleChange(value: boolean): void {
  if (submitting.value && !value) return
  emit('update:modelValue', value)
}

function cancel(): void {
  if (submitting.value) return
  emit('update:modelValue', false)
}

function goCreateKb(): void {
  if (submitting.value) return
  emit('go-kb')
  emit('update:modelValue', false)
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    :title="dialogTitle"
    width="640px"
    class="teacher-upload-dialog"
    append-to-body
    :close-on-click-modal="false"
    :close-on-press-escape="!submitting"
    :show-close="!submitting"
    :before-close="beforeClose"
    @update:model-value="onVisibleChange"
    @closed="resetForm"
  >
    <div class="upload-dialog">
      <div v-if="!isNew && material" class="target-card">
        <TeacherFileIcon :type="material.fileType" size="md" />
        <div class="target-copy">
          <span class="target-kicker">正在为以下资料上传修订版</span>
          <b>{{ material.title }}</b>
          <div class="target-meta">
            <span>{{ material.kbName }}</span>
            <i aria-hidden="true"></i>
            <span v-if="material.effectiveVersion">当前生效 v{{ material.effectiveVersion.versionNo }}</span>
            <span v-else>暂无生效版本</span>
            <i aria-hidden="true"></i>
            <span>{{ material.versionCount ?? '—' }} 个版本</span>
          </div>
        </div>
      </div>

      <div class="hint-panel upload-flow-hint">
        <Sparkles />
        <span v-if="isNew">
          上传成功后先进入解析与建索引。处理完成后，在资料卡的“查看版本”中预览并确认发布；发布前学生不可见，也不会影响已有生效版本。
        </span>
        <span v-else>
          修订版会先生成草稿并解析入库，不会改变当前生效版本；核对预览并确认发布后，新问题才会使用新版本，旧回答仍保留原版本引用。
        </span>
      </div>

      <template v-if="isNew">
        <div v-if="kbGate === 'loading'" class="kb-gate">
          <span class="spinner"></span>
          <div><b>正在加载知识库…</b><p>请稍候，资料必须归属本课程的一个知识库。</p></div>
        </div>
        <div v-else-if="kbGate === 'error'" class="kb-gate is-error">
          <span class="gate-icon"><AlertCircle /></span>
          <div class="grow">
            <b>知识库列表加载失败</b>
            <p>{{ kbsError ? teacherErrorText(kbsError) : '暂时无法读取知识库，请稍后重试。' }}</p>
          </div>
          <button type="button" class="btn outline sm" :disabled="kbsLoading" @click="emit('retry-kbs')">
            <RefreshCw :class="{ spin: kbsLoading }" />重新加载
          </button>
        </div>
        <div v-else-if="kbGate === 'empty'" class="kb-gate is-empty">
          <span class="gate-icon"><LibraryBig /></span>
          <div class="grow">
            <b>还没有知识库</b>
            <p>资料必须归属一个知识库。请先创建知识库，再回来上传第一份资料。</p>
          </div>
          <button type="button" class="btn primary sm" @click="goCreateKb"><Plus />去创建知识库</button>
        </div>
      </template>

      <template v-if="canShowForm">
        <div v-if="isNew" class="field">
          <label for="teacher-upload-kb">所属知识库 <span class="req-mark">*</span></label>
          <select
            id="teacher-upload-kb"
            v-model="kbId"
            class="select-native"
            :class="{ 'is-invalid': !!kbError }"
            :disabled="submitting"
            :aria-invalid="!!kbError"
            aria-describedby="teacher-upload-kb-err"
            @change="onFieldEdit"
          >
            <option v-for="kb in kbs" :key="kb.id" :value="kb.id">{{ kb.name }}（{{ kb.materialCount }} 份资料）</option>
          </select>
          <p v-if="kbError" id="teacher-upload-kb-err" class="error-text" role="alert">{{ kbError }}</p>
        </div>

        <div v-if="isNew" class="field">
          <label for="teacher-upload-title">
            <span>资料标题 <span class="req-mark">*</span></span>
            <span class="counter" :class="{ over: titleLen > 150 }">{{ titleLen }}/150</span>
          </label>
          <input
            id="teacher-upload-title"
            ref="titleInputRef"
            v-model="title"
            class="input"
            :class="{ 'is-invalid': !!titleError }"
            type="text"
            maxlength="150"
            placeholder="默认使用文件名（不含扩展名）"
            autocomplete="off"
            :disabled="submitting"
            :aria-invalid="!!titleError"
            aria-describedby="teacher-upload-title-err teacher-upload-title-hint"
            @input="onTitleInput"
          />
          <p id="teacher-upload-title-hint" class="hint">选择文件后会自动填入去掉扩展名的文件名，可手动修改。</p>
          <p v-if="titleError" id="teacher-upload-title-err" class="error-text" role="alert">{{ titleError }}</p>
        </div>

        <div v-if="isNew" class="allow-dup">
          <label class="check-line">
            <input v-model="allowDuplicate" type="checkbox" :disabled="submitting" @change="onAllowDuplicateChange" />
            <span>允许同一知识库内存在同名资料</span>
          </label>
          <p class="hint">默认不允许同名。仅当确需保留同名资料时勾选；相同内容仍会被重复检测拦截。</p>
        </div>

        <div class="field">
          <label>上传文件 <span class="req-mark">*</span></label>
          <TeacherFilePicker
            :file="file"
            :disabled="submitting"
            :invalid="!!fileError"
            @update:file="onFileChange"
            @error="onFileRejected"
          />
          <p v-if="fileError" class="error-text" role="alert">{{ fileError }}</p>
        </div>

        <div class="upload-rules">
          <div class="rules-title"><Info />上传前请确认</div>
          <ul>
            <li v-for="rule in TEACHER_UPLOAD_RULES" :key="rule">{{ rule }}</li>
          </ul>
        </div>

        <div v-if="submitting" class="upload-progress" role="status" aria-live="polite">
          <div class="progress-head">
            <span><LoaderCircle class="spin" />{{ progressLabel }}</span>
            <b>{{ progress }}%</b>
          </div>
          <div class="progress-track">
            <div class="progress-fill" :style="{ width: `${progress > 0 ? progress : 8}%` }"></div>
          </div>
          <p class="hint">请保持页面打开；上传完成后会自动返回资料目录并开始解析建索引。</p>
        </div>

        <div v-if="formError" class="form-error upload-error" role="alert">
          <AlertCircle />
          <div class="upload-error-body">
            <b>{{ formErrorHeading }}</b>
            <p>{{ formErrorText }}</p>
            <p v-if="conflictNote" class="conflict-note">{{ conflictNote }}</p>
            <p v-if="errorNote" class="error-note">{{ errorNote }}</p>
            <div class="error-foot">
              <span v-if="formError.requestId" class="req-line">
                <span class="faint">请求号</span>
                <span class="mono request-id">{{ formError.requestId }}</span>
              </span>
              <button
                v-if="showTitleConflictAction"
                type="button"
                class="btn primary sm"
                :disabled="submitting"
                @click="retryWithDuplicateTitle"
              >
                <Check />仍作为同名新资料上传
              </button>
            </div>
          </div>
        </div>
      </template>
    </div>

    <template #footer>
      <div class="dialog-footer">
        <span class="foot-hint">上传成功后将进入解析与建索引；未发布前学生不可见。</span>
        <div class="foot-actions">
          <button type="button" class="btn ghost" :disabled="submitting" @click="cancel">取消</button>
          <button v-if="canShowForm" type="button" class="btn primary" :disabled="submitting" @click="submit">
            <LoaderCircle v-if="submitting" class="spin" />
            <Upload v-else />
            {{ submitting ? '正在上传…' : submitLabel }}
          </button>
          <button v-else-if="kbGate === 'empty'" type="button" class="btn primary" @click="goCreateKb">
            <Plus />去创建知识库
          </button>
          <button v-else-if="kbGate === 'error'" type="button" class="btn primary" :disabled="kbsLoading" @click="emit('retry-kbs')">
            <RefreshCw :class="{ spin: kbsLoading }" />重新加载知识库
          </button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped lang="scss">
.upload-dialog {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.upload-flow-hint {
  padding: 12px 14px;
  font-size: 12.5px;
  line-height: 1.7;
}

.target-card {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 13px 14px;
  border-radius: 15px;
  border: 1px solid var(--line);
  background: linear-gradient(140deg, #fbfaff 0%, #ffffff 75%);
  box-shadow: var(--shadow-xs);
}
.target-copy {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
  b {
    font-size: 14.5px;
    font-weight: 680;
    color: var(--ink-strong);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}
.target-kicker {
  font-size: 10.5px;
  font-weight: 650;
  letter-spacing: 0.05em;
  color: var(--accent);
}
.target-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 7px;
  margin-top: 2px;
  font-size: 11.5px;
  color: var(--muted);
  > i { width: 3px; height: 3px; border-radius: 50%; background: var(--line-strong); }
}

.kb-gate {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 16px;
  border-radius: 15px;
  border: 1px solid var(--line);
  background: var(--surface-2);
  color: var(--muted);
  font-size: 12.5px;
  line-height: 1.65;
  b { display: block; font-size: 13.5px; color: var(--ink-strong); font-weight: 650; }
  p { margin-top: 2px; }
  .gate-icon {
    width: 40px;
    height: 40px;
    border-radius: 12px;
    display: grid;
    place-items: center;
    flex-shrink: 0;
    background: var(--surface);
    border: 1px solid var(--line);
    color: var(--accent);
    svg { width: 20px; height: 20px; }
  }
  &.is-empty {
    background: var(--gradient-soft);
    border-color: #e9e6fb;
  }
  &.is-error {
    background: var(--danger-soft);
    border-color: var(--danger-line);
    color: #a64253;
    .gate-icon { color: var(--danger); background: #fff; border-color: var(--danger-line); }
    b { color: #933548; }
  }
  > .btn { flex-shrink: 0; }
}

.req-mark {
  color: var(--danger);
  font-weight: 600;
}
.counter {
  font-size: 11px;
  font-weight: 500;
  color: var(--faint);
  font-variant-numeric: tabular-nums;
  &.over { color: var(--danger); }
}
.input.is-invalid,
.select-native.is-invalid {
  border-color: var(--danger);
  box-shadow: 0 0 0 3px rgba(214, 76, 96, 0.09);
}

.allow-dup {
  padding: 11px 13px;
  border-radius: 12px;
  background: var(--surface-2);
  border: 1px solid var(--line-soft);
  .hint { margin-top: 3px; padding-left: 23px; font-size: 11.5px; line-height: 1.6; }
}
.check-line {
  display: inline-flex;
  align-items: flex-start;
  gap: 7px;
  cursor: pointer;
  font-size: 12.5px;
  font-weight: 560;
  color: var(--ink);
  line-height: 1.5;
  input {
    width: 15px;
    height: 15px;
    margin-top: 2px;
    accent-color: var(--accent);
    flex-shrink: 0;
    cursor: pointer;
  }
}

.upload-rules {
  padding: 11px 14px;
  border-radius: 13px;
  background: var(--surface-2);
  border: 1px solid var(--line-soft);
  .rules-title {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 12px;
    font-weight: 650;
    color: var(--ink);
    margin-bottom: 4px;
    svg { width: 14px; height: 14px; color: var(--accent); }
  }
  ul {
    display: flex;
    flex-direction: column;
    gap: 2px;
    padding-left: 20px;
    list-style: disc;
    color: var(--muted);
    font-size: 11.5px;
    line-height: 1.65;
    li::marker { color: #b7b1e6; }
  }
}

.upload-progress {
  padding: 13px 14px;
  border-radius: 13px;
  background: var(--accent-soft);
  border: 1px solid var(--accent-line);
  .progress-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    font-size: 12.5px;
    font-weight: 600;
    color: #4c43a8;
    span { display: inline-flex; align-items: center; gap: 6px; }
    svg { width: 15px; height: 15px; }
    b { font-variant-numeric: tabular-nums; font-weight: 700; }
  }
  .progress-track {
    height: 7px;
    border-radius: 999px;
    background: rgba(101, 86, 234, 0.13);
    margin-top: 8px;
    overflow: hidden;
  }
  .progress-fill {
    height: 100%;
    border-radius: 999px;
    background: var(--gradient);
    transition: width 0.24s var(--ease);
  }
  .hint { margin-top: 6px; font-size: 11.5px; color: #5d54b5; }
}

.upload-error {
  color: #a23d50;
  padding: 12px 13px;
  align-items: flex-start;
  > svg { width: 17px; height: 17px; flex-shrink: 0; margin-top: 2px; }
  .upload-error-body { flex: 1; min-width: 0; }
  b { display: block; font-size: 13px; font-weight: 680; }
  p { font-size: 12.5px; line-height: 1.7; margin-top: 2px; overflow-wrap: anywhere; }
  .conflict-note {
    margin-top: 6px;
    padding: 7px 9px;
    border-radius: 8px;
    background: rgba(255, 255, 255, 0.64);
    border: 1px solid var(--danger-line);
    color: #8e394a;
  }
  .error-note { color: #a05a66; font-size: 12px; }
  .error-foot {
    display: flex;
    align-items: center;
    justify-content: space-between;
    flex-wrap: wrap;
    gap: 7px;
    margin-top: 8px;
  }
  .req-line { display: inline-flex; align-items: center; gap: 5px; font-size: 11px; color: #a05a66; }
  .req-line .request-id { background: rgba(255, 255, 255, 0.7); border-color: var(--danger-line); user-select: all; }
  .error-foot .btn { flex-shrink: 0; }
}

.dialog-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  width: 100%;
}
.foot-hint {
  font-size: 11.5px;
  color: var(--faint);
  line-height: 1.6;
  text-align: left;
  flex: 1;
  min-width: 180px;
}
.foot-actions {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

:global(.teacher-upload-dialog .el-dialog__body) {
  padding-top: 14px;
}

@media (max-width: 640px) {
  .kb-gate { flex-wrap: wrap; }
  .kb-gate > .btn { margin-left: 52px; }
  .dialog-footer { align-items: flex-end; }
}
</style>
