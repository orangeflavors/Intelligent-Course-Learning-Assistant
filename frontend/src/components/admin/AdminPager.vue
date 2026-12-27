<script setup lang="ts">
import { ChevronLeft, ChevronRight } from 'lucide-vue-next'

const props = withDefaults(defineProps<{ page: number; total: number; totalPages: number; pageSize: number; disabled?: boolean }>(), {
  disabled: false,
})
const emit = defineEmits<{ (e: 'change', page: number): void }>()

function go(target: number) {
  if (props.disabled) return
  if (target < 1 || target > Math.max(1, props.totalPages) || target === props.page) return
  emit('change', target)
}
</script>

<template>
  <div v-if="total > 0" class="pagination-row">
    <span>共 {{ total }} 条 · 第 {{ page }} / {{ Math.max(1, totalPages) }} 页 · 每页 {{ pageSize }} 条</span>
    <div class="pager">
      <button type="button" :disabled="disabled || page <= 1" aria-label="上一页" @click="go(page - 1)"><ChevronLeft />上一页</button>
      <button v-for="p in [page]" :key="p" type="button" class="active" aria-current="page">{{ p }}</button>
      <button type="button" :disabled="disabled || page >= totalPages" aria-label="下一页" @click="go(page + 1)">下一页<ChevronRight /></button>
    </div>
  </div>
</template>
