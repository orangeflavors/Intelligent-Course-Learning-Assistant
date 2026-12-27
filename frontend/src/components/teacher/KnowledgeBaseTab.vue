<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { AlertCircle, BookMarked, LibraryBig, LoaderCircle, PencilLine, Plus, RefreshCw, Trash2, Upload, X } from 'lucide-vue-next'
import { kbApi, newIdempotencyKey } from '@/api'
import type { KnowledgeBase } from '@/types'
import { formatDateTime } from '@/utils/format'
import TeacherErrorState from '@/components/teacher/TeacherErrorState.vue'
import { alertTeacher, confirmTeacherAction, confirmListMessage } from '@/composables/useTeacherConfirm'
import { codePointLength } from '@/composables/useTeacherFormat'
import {
  fieldErrorOf,
  teacherErrorHeading,
  teacherErrorInfo,
  teacherErrorText,
  type TeacherErrorInfo,
} from '@/composables/useTeacherRequest'
import { useTeacherIdempotency } from '@/composables/useTeacherIdempotency'

const props = defineProps<{
  courseId: string
  kbs: KnowledgeBase[]
  loading: boolean
  error: TeacherErrorInfo | null
}>()

const emit = defineEmits<{
  (e: 'retry'): void
  (e: 'changed'): void
  (e: 'upload-to-kb', kbId: string): void
}>()

const dialogOpen = ref(false)
const editingId = ref<string | null>(null)
const name = ref('')
const description = ref('')
const nameError = ref('')
const descError = ref('')
const formError = ref<TeacherErrorInfo | null>(null)
const saving = ref(false)
const nameInputRef = ref<HTMLInputElement | null>(null)
const deleteBusyId = ref('')
const actionError = ref<TeacherErrorInfo | null>(null)
const idem = useTeacherIdempotency()

const isEditing = computed(() => !!editingId.value)
const dialogTitle = computed(() => (isEditing.value ? '编辑知识库' : '新建知识库'))
const nameLen = computed(() => codePointLength(name.value))
const descLen = computed(() => codePointLength(description.value))

function clearDialogErrors(): void {
  nameError.value = ''
  descError.value = ''
  formError.value = null
}

function openCreate(): void {
  editingId.value = null
  name.value = ''
  description.value = ''
  clearDialogErrors()
  idem.reset()
  dialogOpen.value = true
}

function openEdit(kb: KnowledgeBase): void {
  editingId.value = kb.id
  name.value = kb.name
  description.value = kb.description || ''
  clearDialogErrors()
  idem.reset()
  dialogOpen.value = true
}

function focusName(): void {
  nextTick(() => nameInputRef.value?.focus())
}

function resetDialog(): void {
  editingId.value = null
  name.value = ''
  description.value = ''
  clearDialogErrors()
  saving.value = false
  idem.reset()
}

function beforeDialogClose(done: () => void): void {
  if (saving.value) {
    ElMessage.info('正在保存知识库，请稍候…')
    return
  }
  done()
}

function onNameInput(): void {
  nameError.value = ''
  clearFormError()
}
function onDescInput(): void {
  descError.value = ''
  clearFormError()
}
function clearFormError(): void {
  formError.value = null
}

async function submit(): Promise<void> {
  if (saving.value) return
  nameError.value = ''
  descError.value = ''
  formError.value = null
  const cleanName = name.value.trim()
  const cleanDesc = description.value.trim()
  const rawDescLen = codePointLength(description.value)

  if (!cleanName) {
    nameError.value = '请输入知识库名称。'
    await nextTick()
    nameInputRef.value?.focus()
    return
  }
  if (codePointLength(cleanName) > 50) {
    nameError.value = '知识库名称不能超过 50 个字符。'
    await nextTick()
    nameInputRef.value?.focus()
    return
  }
  if (rawDescLen > 300) {
    descError.value = '知识库说明不能超过 300 个字符。'
    return
  }
  if (saving.value) return
  saving.value = true
  const targetId = editingId.value
  const fp = `${targetId || 'create'}|${props.courseId}|${cleanName}|${cleanDesc}`
  const key = idem.forPayload(fp)
  try {
    if (targetId) await kbApi.update(targetId, { name: cleanName, description: cleanDesc }, key)
    else await kbApi.create(props.courseId, { name: cleanName, description: cleanDesc }, key)
    ElMessage.success(targetId ? '知识库已更新' : '知识库已创建')
    idem.reset()
    dialogOpen.value = false
    emit('changed')
  } catch (e) {
    const info = teacherErrorInfo(e, '保存知识库没有成功，请稍后重试。')
    if (info.status > 0) idem.reset()
    if (info.code === 'KB_NAME_CONFLICT') {
      nameError.value = info.message || '同一课程内已存在同名知识库，请更换名称。'
      await nextTick()
      nameInputRef.value?.focus()
    } else if (info.code === 'VALIDATION_FAILED') {
      const n = fieldErrorOf(info, 'name')
      const d = fieldErrorOf(info, 'description')
      if (n) nameError.value = n
      if (d) descError.value = d
      if (!n && !d) formError.value = info
      if (n) {
        await nextTick()
        nameInputRef.value?.focus()
      }
    } else {
      formError.value = info
      if (info.code === 'KB_NOT_FOUND' || info.status === 404) emit('changed')
    }
  } finally {
    saving.value = false
  }
}

async function removeKb(kb: KnowledgeBase): Promise<void> {
  if (deleteBusyId.value) return
  if (kb.materialCount > 0) {
    await alertTeacher({
      title: '仅空知识库可删除',
      message: `知识库「${kb.name}」中还有 ${kb.materialCount} 份资料。请先删除或移走库内资料，再回来删除知识库。`,
      confirmText: '知道了',
    })
    return
  }
  const ok = await confirmTeacherAction({
    title: `删除知识库「${kb.name}」？`,
    message: confirmListMessage(
      '该知识库为空，删除后将从课程中移除，且不可恢复：',
      ['知识库名称与说明会被删除，不能再用于上传或筛选；', '不会影响课程中的其他知识库或资料；', '如仍需使用，需要重新创建知识库。'],
    ),
    confirmText: '删除知识库',
    danger: true,
  })
  if (!ok) return
  actionError.value = null
  deleteBusyId.value = kb.id
  try {
    await kbApi.remove(kb.id, newIdempotencyKey())
    ElMessage.success('知识库已删除')
    emit('changed')
  } catch (e) {
    const info = teacherErrorInfo(e, '删除知识库没有成功，请稍后重试。')
    if (info.code === 'KB_NOT_EMPTY') {
      await alertTeacher({
        title: '知识库中仍有资料',
        message: `${teacherErrorText(info)} 请先删除或移走该知识库下的全部资料，再回来删除知识库。`,
      })
      emit('changed')
    } else {
      actionError.value = info
      if (info.code === 'KB_NOT_FOUND' || info.status === 404) emit('changed')
    }
  } finally {
    deleteBusyId.value = ''
  }
}

function uploadInto(kbId: string): void {
  emit('upload-to-kb', kbId)
}

defineExpose({ openCreate })
</script>

<template>
  <div class="kb-tab">
    <div class="tab-toolbar">
      <div>
        <h2 class="tab-heading">知识库</h2>
        <p class="tab-desc">资料按知识库归类，也是检索与问答的筛选范围。仅空知识库可删除；删除知识库不会影响其他知识库。</p>
        <span v-if="loading && kbs.length" class="mini-loading"><span class="spinner"></span>正在同步知识库…</span>
      </div>
      <button type="button" class="btn primary" @click="openCreate"><Plus />新建知识库</button>
    </div>

    <div v-if="actionError" class="form-error kb-action-error" role="alert">
      <AlertCircle />
      <div class="grow">
        <b>{{ teacherErrorHeading(actionError, '操作没有成功') }}</b>
        <p>{{ teacherErrorText(actionError) }}</p>
        <span v-if="actionError.requestId" class="req-line">
          <span class="faint">请求号</span><span class="mono request-id">{{ actionError.requestId }}</span>
        </span>
      </div>
      <button type="button" class="icon-btn" aria-label="关闭错误提示" @click="actionError = null"><X /></button>
    </div>

    <div v-if="loading && !kbs.length" class="kb-grid" aria-label="正在加载知识库">
      <div v-for="i in 4" :key="i" class="kb-skeleton card">
        <div class="row">
          <div class="skeleton" style="width: 42px; height: 42px; border-radius: 13px"></div>
          <div class="grow">
            <div class="skeleton" style="height: 17px; width: 46%"></div>
            <div class="skeleton" style="height: 11px; width: 32%; margin-top: 8px"></div>
          </div>
        </div>
        <div class="skeleton" style="height: 13px; width: 86%; margin-top: 16px"></div>
        <div class="skeleton" style="height: 13px; width: 62%; margin-top: 8px"></div>
        <div class="skeleton" style="height: 30px; width: 100%; margin-top: 18px"></div>
      </div>
    </div>

    <TeacherErrorState
      v-else-if="error"
      compact
      title="知识库列表加载失败"
      :message="teacherErrorText(error)"
      :code="error.code"
      :request-id="error.requestId"
      tone="error"
    >
      <button type="button" class="btn primary sm" @click="emit('retry')"><RefreshCw />重新加载</button>
    </TeacherErrorState>

    <div v-else-if="!kbs.length" class="empty-state card kb-empty">
      <div class="empty-icon"><LibraryBig /></div>
      <h3>还没有知识库</h3>
      <p>知识库用于归类课程资料，并决定检索与问答可筛选的范围。请先创建第一个知识库，再上传资料。</p>
      <div class="empty-actions">
        <button type="button" class="btn primary" @click="openCreate"><Plus />创建第一个知识库</button>
      </div>
    </div>

    <div v-else class="kb-grid">
      <article v-for="kb in kbs" :key="kb.id" class="kb-card card card-hover">
        <div class="kb-card-head">
          <span class="kb-icon" aria-hidden="true"><LibraryBig /></span>
          <div class="grow">
            <h3 :title="kb.name">{{ kb.name }}</h3>
            <span class="kb-updated">更新于 {{ formatDateTime(kb.updatedAt) }}</span>
          </div>
          <span class="badge" :class="kb.materialCount > 0 ? 'tone-violet' : 'tone-neutral'">
            {{ kb.materialCount > 0 ? `${kb.materialCount} 份资料` : '空知识库' }}
          </span>
        </div>

        <p class="kb-desc" :class="{ placeholder: !kb.description }">
          {{ kb.description || '暂无说明，可在编辑中补充该知识库的范围与用途。' }}
        </p>

        <div class="kb-stats">
          <div class="kb-stat">
            <span>资料</span>
            <b>{{ kb.materialCount }}</b>
          </div>
          <div class="kb-stat">
            <span>已发布</span>
            <b>{{ kb.publishedMaterialCount }}</b>
          </div>
          <span class="grow"></span>
          <span class="kb-seal"><BookMarked />可设为学生检索范围</span>
        </div>

        <div class="kb-foot">
          <button type="button" class="btn ghost sm" @click="openEdit(kb)"><PencilLine />编辑</button>
          <span
            class="del-wrap"
            :title="kb.materialCount > 0 ? '仅空知识库可删除；请先移走或删除该知识库中的资料' : '删除空知识库'"
          >
            <button
              type="button"
              class="btn ghost sm kb-del"
              :disabled="kb.materialCount > 0 || deleteBusyId === kb.id"
              :aria-label="`删除知识库 ${kb.name}`"
              @click="removeKb(kb)"
            >
              <LoaderCircle v-if="deleteBusyId === kb.id" class="spin" />
              <Trash2 v-else />删除
            </button>
          </span>
          <span class="grow"></span>
          <button type="button" class="link-btn" @click="uploadInto(kb.id)"><Upload />上传资料</button>
        </div>
      </article>
    </div>

    <p class="kb-footnote">
      <BookMarked />
      <span>学生在检索与问答中只能命中已发布资料。知识库仅作为分类与筛选范围，不会改变资料的发布状态。</span>
    </p>

    <el-dialog
      v-model="dialogOpen"
      :title="dialogTitle"
      width="540px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!saving"
      :show-close="!saving"
      :before-close="beforeDialogClose"
      @opened="focusName"
      @closed="resetDialog"
    >
      <div class="kb-dialog">
        <div class="field">
          <label for="teacher-kb-name">
            <span>知识库名称 <span class="req-mark">*</span></span>
            <span class="counter" :class="{ over: nameLen > 50 }">{{ nameLen }}/50</span>
          </label>
          <input
            id="teacher-kb-name"
            ref="nameInputRef"
            v-model="name"
            class="input"
            :class="{ 'is-invalid': !!nameError }"
            type="text"
            maxlength="50"
            placeholder="例如：数据结构 · 核心讲义"
            autocomplete="off"
            :disabled="saving"
            :aria-invalid="!!nameError"
            aria-describedby="teacher-kb-name-err teacher-kb-name-hint"
            @input="onNameInput"
          />
          <p id="teacher-kb-name-hint" class="hint">同一课程内知识库名称不能重复（忽略首尾空白与大小写）。</p>
          <p v-if="nameError" id="teacher-kb-name-err" class="error-text" role="alert">{{ nameError }}</p>
        </div>

        <div class="field">
          <label for="teacher-kb-desc">
            <span>说明 <span class="optional">选填</span></span>
            <span class="counter" :class="{ over: descLen > 300 }">{{ descLen }}/300</span>
          </label>
          <textarea
            id="teacher-kb-desc"
            v-model="description"
            class="textarea"
            :class="{ 'is-invalid': !!descError }"
            rows="4"
            maxlength="300"
            placeholder="说明该知识库覆盖的章节、资料类型或使用范围，便于整理与筛选。"
            :disabled="saving"
            :aria-invalid="!!descError"
            aria-describedby="teacher-kb-desc-err"
            @input="onDescInput"
          ></textarea>
          <p v-if="descError" id="teacher-kb-desc-err" class="error-text" role="alert">{{ descError }}</p>
        </div>

        <div v-if="formError" class="form-error kb-form-error" role="alert">
          <AlertCircle />
          <div class="grow">
            <b>{{ teacherErrorHeading(formError, '保存没有成功') }}</b>
            <p>{{ teacherErrorText(formError) }}</p>
            <span v-if="formError.requestId" class="req-line">
              <span class="faint">请求号</span><span class="mono request-id">{{ formError.requestId }}</span>
            </span>
          </div>
        </div>

        <p class="dialog-tip">
          <BookMarked />
          <span>{{ isEditing ? '修改只影响该知识库的名称与说明，不会改变其中资料的归属或发布状态。' : '创建后即可在上传资料时选择该知识库；空知识库也可以稍后再上传。' }}</span>
        </p>
      </div>

      <template #footer>
        <div class="dialog-footer">
          <span class="foot-hint">{{ isEditing ? '保存后立即更新知识库信息' : '创建后立即生效，可随时编辑' }}</span>
          <div class="foot-actions">
            <button type="button" class="btn ghost" :disabled="saving" @click="dialogOpen = false">取消</button>
            <button type="button" class="btn primary" :disabled="saving" @click="submit">
              <LoaderCircle v-if="saving" class="spin" />
              <Plus v-else-if="!isEditing" />
              <PencilLine v-else />
              {{ saving ? '正在保存…' : isEditing ? '保存修改' : '创建知识库' }}
            </button>
          </div>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped lang="scss">
.kb-tab {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.tab-toolbar {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}
.tab-heading {
  font-size: 18px;
  font-weight: 700;
  letter-spacing: -0.015em;
  color: var(--ink-strong);
}
.tab-desc {
  margin-top: 4px;
  max-width: 680px;
  color: var(--muted);
  font-size: 12.5px;
  line-height: 1.75;
}
.mini-loading {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-top: 5px;
  font-size: 11.5px;
  color: var(--accent);
  .spinner { width: 12px; height: 12px; border-width: 1.5px; }
}
.kb-action-error {
  align-items: flex-start;
  > svg { flex-shrink: 0; margin-top: 2px; }
  b { display: block; font-size: 12.5px; }
  p { font-size: 12px; line-height: 1.65; margin-top: 1px; }
  .req-line { display: inline-flex; align-items: center; gap: 4px; font-size: 10.5px; margin-top: 5px; }
}
.kb-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}
.kb-skeleton {
  padding: 20px;
}
.kb-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 19px 20px 13px;
  min-width: 0;
}
.kb-card-head {
  display: flex;
  align-items: flex-start;
  gap: 11px;
  .grow { min-width: 0; }
  h3 {
    font-size: 16px;
    font-weight: 680;
    color: var(--ink-strong);
    letter-spacing: -0.012em;
    line-height: 1.4;
    overflow-wrap: anywhere;
  }
}
.kb-icon {
  width: 42px;
  height: 42px;
  border-radius: 13px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  color: var(--accent);
  background: var(--accent-soft);
  border: 1px solid #e3dfff;
  svg { width: 21px; height: 21px; }
}
.kb-updated {
  display: block;
  margin-top: 2px;
  font-size: 11px;
  color: var(--faint);
}
.kb-desc {
  color: var(--muted);
  font-size: 12.5px;
  line-height: 1.75;
  min-height: 44px;
  overflow-wrap: anywhere;
  white-space: pre-line;
  display: -webkit-box;
  -webkit-line-clamp: 3;
  -webkit-box-orient: vertical;
  overflow: hidden;
  &.placeholder { color: var(--faint); font-style: italic; }
}
.kb-stats {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 10px 12px;
  border-radius: 11px;
  background: var(--surface-2);
  border: 1px solid var(--line-soft);
}
.kb-stat {
  display: flex;
  align-items: baseline;
  gap: 5px;
  span { font-size: 11px; color: var(--muted); }
  b {
    font-size: 16px;
    font-weight: 720;
    color: var(--ink-strong);
    font-variant-numeric: tabular-nums;
    line-height: 1.2;
  }
}
.kb-seal {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 10.5px;
  color: var(--faint);
  white-space: nowrap;
  svg { width: 12px; height: 12px; }
}
.kb-foot {
  display: flex;
  align-items: center;
  gap: 3px;
  flex-wrap: wrap;
  padding-top: 9px;
  border-top: 1px solid var(--line-soft);
  margin-top: auto;
  .kb-del {
    color: var(--danger);
    &:hover:not(:disabled) { background: var(--danger-soft); }
    &:disabled { opacity: 0.36; }
  }
  .link-btn { font-size: 12px; }
}
.kb-footnote {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  color: var(--faint);
  font-size: 11.5px;
  line-height: 1.7;
  padding: 0 2px;
  svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 3px; color: var(--accent); }
}
.kb-empty {
  padding: 48px 24px;
}
.kb-dialog {
  display: flex;
  flex-direction: column;
  gap: 15px;
}
.req-mark { color: var(--danger); font-weight: 600; }
.counter {
  font-size: 11px;
  font-weight: 500;
  color: var(--faint);
  font-variant-numeric: tabular-nums;
  &.over { color: var(--danger); }
}
.input.is-invalid,
.textarea.is-invalid {
  border-color: var(--danger);
  box-shadow: 0 0 0 3px rgba(214, 76, 96, 0.09);
}
.kb-form-error {
  align-items: flex-start;
  > svg { flex-shrink: 0; margin-top: 2px; }
  b { display: block; font-size: 12.5px; }
  p { font-size: 12px; line-height: 1.65; margin-top: 1px; }
  .req-line { display: inline-flex; align-items: center; gap: 4px; font-size: 10.5px; margin-top: 5px; }
}
.dialog-tip {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.7;
  background: var(--surface-2);
  border: 1px solid var(--line-soft);
  border-radius: 10px;
  padding: 9px 11px;
  svg { width: 13px; height: 13px; flex-shrink: 0; margin-top: 3px; color: var(--accent); }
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
  flex: 1;
  min-width: 140px;
  text-align: left;
}
.foot-actions {
  display: inline-flex;
  gap: 8px;
  flex-shrink: 0;
}
@media (max-width: 900px) {
  .kb-grid { grid-template-columns: 1fr; }
}
</style>
