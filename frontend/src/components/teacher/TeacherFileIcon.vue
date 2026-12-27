<script setup lang="ts">
import { computed, type Component } from 'vue'
import { FileCode2, FileText, FileType as FileTypeIcon, Presentation } from 'lucide-vue-next'
import type { FileType } from '@/types'

const props = withDefaults(
  defineProps<{
    type: FileType
    size?: 'sm' | 'md' | 'lg'
  }>(),
  { size: 'md' },
)

const map: Record<FileType, { icon: Component; tone: string }> = {
  PDF: { icon: FileText, tone: 'rose' },
  DOCX: { icon: FileTypeIcon, tone: 'blue' },
  PPTX: { icon: Presentation, tone: 'orange' },
  TXT: { icon: FileCode2, tone: 'teal' },
  MARKDOWN: { icon: FileText, tone: 'violet' },
}

const visual = computed(() => map[props.type] || { icon: FileText, tone: 'violet' })
</script>

<template>
  <span class="file-icon" :class="[`tone-${visual.tone}`, `size-${size}`]" aria-hidden="true">
    <component :is="visual.icon" />
  </span>
</template>

<style scoped lang="scss">
.file-icon {
  --tone: var(--tone-violet);
  --tone-bg: var(--tone-violet-bg);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  color: var(--tone);
  background: var(--tone-bg);
  border: 1px solid color-mix(in srgb, var(--tone) 15%, transparent);
  border-radius: 13px;

  &.tone-rose { --tone: var(--tone-rose); --tone-bg: var(--tone-rose-bg); }
  &.tone-blue { --tone: var(--tone-blue); --tone-bg: var(--tone-blue-bg); }
  &.tone-orange { --tone: var(--tone-orange); --tone-bg: var(--tone-orange-bg); }
  &.tone-teal { --tone: var(--tone-teal); --tone-bg: var(--tone-teal-bg); }
  &.tone-violet { --tone: var(--tone-violet); --tone-bg: var(--tone-violet-bg); }

  &.size-sm { width: 34px; height: 34px; border-radius: 10px; svg { width: 17px; height: 17px; } }
  &.size-md { width: 46px; height: 46px; svg { width: 23px; height: 23px; } }
  &.size-lg { width: 56px; height: 56px; border-radius: 16px; svg { width: 28px; height: 28px; } }
}
</style>
