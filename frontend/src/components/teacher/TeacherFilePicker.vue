<script setup lang="ts">
import { computed, ref } from 'vue'
import { FileCheck2, UploadCloud } from 'lucide-vue-next'
import { fileExtOf, formatBytes } from '@/utils/format'
import { TEACHER_UPLOAD_ACCEPT, validateTeacherFile } from '@/composables/useTeacherUpload'

const props = withDefaults(
  defineProps<{
    file: File | null
    disabled?: boolean
    accept?: string
    invalid?: boolean
  }>(),
  { disabled: false, accept: TEACHER_UPLOAD_ACCEPT, invalid: false },
)

const emit = defineEmits<{
  (e: 'update:file', value: File | null): void
  (e: 'error', message: string): void
}>()

const inputRef = ref<HTMLInputElement | null>(null)
const dragging = ref(false)

const fileKind = computed(() => {
  const map: Record<string, string> = { pdf: 'PDF', docx: 'Word', pptx: 'PPT', txt: 'TXT', md: 'Markdown' }
  return map[fileExtOf(props.file?.name || '')] || '文件'
})

function openPicker(): void {
  if (props.disabled) return
  inputRef.value?.click()
}

function handleFiles(files: FileList | null): void {
  if (props.disabled) return
  const list = files ? Array.from(files) : []
  if (!list.length) return
  if (list.length > 1) {
    emit('error', '每次仅支持上传一个文件，请只选择一个文件。')
    return
  }
  const picked = list[0]
  const problem = validateTeacherFile(picked)
  if (problem) {
    emit('error', problem)
    return
  }
  emit('update:file', picked)
}

function onInputChange(event: Event): void {
  const input = event.target as HTMLInputElement
  handleFiles(input.files)
  input.value = ''
}

function onDragEnter(): void {
  if (!props.disabled) dragging.value = true
}

function onDragLeave(event: DragEvent): void {
  const root = event.currentTarget as HTMLElement | null
  const related = event.relatedTarget
  if (root && related instanceof Node && root.contains(related)) return
  dragging.value = false
}

function onDrop(event: DragEvent): void {
  dragging.value = false
  if (props.disabled) return
  handleFiles(event.dataTransfer?.files ?? null)
}
</script>

<template>
  <div
    class="file-picker"
    :class="{ dragging, disabled, 'has-file': !!file, invalid }"
    @click="openPicker"
    @dragenter.prevent="onDragEnter"
    @dragover.prevent
    @dragleave.prevent="onDragLeave"
    @drop.prevent="onDrop"
  >
    <input
      ref="inputRef"
      class="sr-only"
      type="file"
      :accept="accept"
      :disabled="disabled"
      tabindex="-1"
      aria-hidden="true"
      @change="onInputChange"
    />
    <span class="picker-art" aria-hidden="true">
      <UploadCloud v-if="!file" />
      <FileCheck2 v-else />
    </span>
    <div class="picker-copy">
      <b v-if="file">{{ file.name }}</b>
      <b v-else>将文件拖到此处，或点击选择</b>
      <span v-if="file">{{ fileKind }} · {{ formatBytes(file.size) }} · 点击可更换文件</span>
      <span v-else>PDF · DOCX · PPTX · TXT · MD，单文件 ≤ 50 MiB</span>
    </div>
    <button type="button" class="btn outline sm picker-btn" :disabled="disabled" @click.stop="openPicker">
      {{ file ? '更换文件' : '选择文件' }}
    </button>
  </div>
</template>

<style scoped lang="scss">
.file-picker {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 15px 16px;
  border: 1.5px dashed #d7d3ef;
  border-radius: 16px;
  background:
    radial-gradient(ellipse 70% 120% at 0% 0%, rgba(239, 237, 255, 0.7), transparent 70%),
    #fcfcff;
  cursor: pointer;
  transition: border-color 0.18s var(--ease), background 0.18s var(--ease), box-shadow 0.18s var(--ease);

  &:hover:not(.disabled) {
    border-color: var(--accent);
    box-shadow: 0 0 0 3px rgba(101, 86, 234, 0.07);
  }
  &.dragging {
    border-color: var(--accent);
    background: var(--accent-soft);
    box-shadow: 0 0 0 4px rgba(101, 86, 234, 0.1);
  }
  &.has-file {
    border-style: solid;
    border-color: var(--accent-line);
    background: linear-gradient(140deg, #f6f4ff 0%, #fcfbff 70%);
  }
  &.invalid {
    border-color: var(--danger-line);
    background: #fffafa;
  }
  &.disabled {
    opacity: 0.62;
    cursor: not-allowed;
  }
}

.picker-art {
  width: 42px;
  height: 42px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  background: var(--surface);
  border: 1px solid var(--line);
  color: var(--accent);
  box-shadow: var(--shadow-xs);
  svg { width: 21px; height: 21px; }
  .has-file & { color: var(--success); background: #f4fdf9; border-color: var(--success-line); }
}

.picker-copy {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
  b {
    font-size: 13px;
    font-weight: 650;
    color: var(--ink-strong);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  span {
    font-size: 11.5px;
    color: var(--muted);
    line-height: 1.5;
  }
}

.picker-btn {
  flex-shrink: 0;
  background: var(--surface);
}

@media (max-width: 560px) {
  .file-picker { flex-wrap: wrap; }
  .picker-copy { flex-basis: calc(100% - 56px); }
  .picker-btn { margin-left: 54px; }
}
</style>
