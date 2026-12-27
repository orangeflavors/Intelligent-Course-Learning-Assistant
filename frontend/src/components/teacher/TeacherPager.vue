<script setup lang="ts">
import { computed } from 'vue'
import { ChevronLeft, ChevronRight } from 'lucide-vue-next'

const props = withDefaults(
  defineProps<{
    page: number
    pageSize: number
    total: number
    totalPages: number
    disabled?: boolean
    pageSizeOptions?: number[]
    unit?: string
  }>(),
  { disabled: false, pageSizeOptions: () => [], unit: '条' },
)

const emit = defineEmits<{ (e: 'change', page: number, pageSize: number): void }>()

const safeTotalPages = computed(() => Math.max(1, props.totalPages || 0))
const rangeStart = computed(() => (props.total <= 0 ? 0 : (Math.max(1, props.page) - 1) * props.pageSize + 1))
const rangeEnd = computed(() => Math.min(props.total, Math.max(1, props.page) * props.pageSize))
const showSize = computed(() => props.pageSizeOptions.length > 1)

const pageItems = computed<Array<number | 'left' | 'right'>>(() => {
  const totalPages = safeTotalPages.value
  const current = Math.min(Math.max(1, props.page), totalPages)
  if (totalPages <= 7) return Array.from({ length: totalPages }, (_, i) => i + 1)
  const items: Array<number | 'left' | 'right'> = [1]
  const start = Math.max(2, current - 1)
  const end = Math.min(totalPages - 1, current + 1)
  if (start > 2) items.push('left')
  for (let i = start; i <= end; i += 1) items.push(i)
  if (end < totalPages - 1) items.push('right')
  items.push(totalPages)
  return items
})

function go(target: number): void {
  if (props.disabled) return
  if (target < 1 || target > safeTotalPages.value || target === props.page) return
  emit('change', target, props.pageSize)
}

function onSizeChange(event: Event): void {
  if (props.disabled) return
  const next = Number((event.target as HTMLSelectElement).value)
  if (!Number.isFinite(next) || next <= 0 || next === props.pageSize) return
  emit('change', 1, next)
}
</script>

<template>
  <nav v-if="total > 0" class="teacher-pager" aria-label="分页">
    <div class="pager-info">
      <span>第 {{ rangeStart }}–{{ rangeEnd }} {{ unit }} · 共 {{ total }} {{ unit }}</span>
      <i aria-hidden="true"></i>
      <span>第 {{ Math.min(Math.max(1, page), safeTotalPages) }} / {{ safeTotalPages }} 页</span>
    </div>
    <div class="pager-tools">
      <label v-if="showSize" class="pager-size">
        <span>每页</span>
        <select class="select-native input-sm" :value="pageSize" :disabled="disabled" aria-label="每页条数" @change="onSizeChange">
          <option v-for="size in pageSizeOptions" :key="size" :value="size">{{ size }} 条</option>
        </select>
      </label>
      <div class="pager">
        <button type="button" :disabled="disabled || page <= 1" aria-label="上一页" title="上一页" @click="go(page - 1)">
          <ChevronLeft />
        </button>
        <template v-for="(item, index) in pageItems" :key="`${item}-${index}`">
          <span v-if="typeof item === 'string'" class="pager-ellipsis" aria-hidden="true">…</span>
          <button
            v-else
            type="button"
            :class="{ active: item === page }"
            :aria-current="item === page ? 'page' : undefined"
            :aria-label="`第 ${item} 页`"
            :disabled="disabled"
            @click="go(item)"
          >
            {{ item }}
          </button>
        </template>
        <button type="button" :disabled="disabled || page >= safeTotalPages" aria-label="下一页" title="下一页" @click="go(page + 1)">
          <ChevronRight />
        </button>
      </div>
    </div>
  </nav>
</template>

<style scoped lang="scss">
.teacher-pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px 16px;
  flex-wrap: wrap;
  padding-top: 16px;
  color: var(--muted);
  font-size: 12.5px;
}
.pager-info {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  > i {
    width: 3px;
    height: 3px;
    border-radius: 50%;
    background: var(--line-strong);
  }
}
.pager-tools {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.pager-size {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--muted);
  select {
    width: auto;
    min-height: 32px;
    padding: 4px 28px 4px 9px;
    border-radius: 9px;
    font-size: 12.5px;
    color: var(--ink);
  }
}
.pager {
  gap: 4px;
  button {
    min-width: 32px;
    height: 32px;
    padding: 0 8px;
    border-radius: 9px;
    font-size: 12.5px;
    transition: background 0.15s var(--ease), color 0.15s var(--ease), border-color 0.15s var(--ease);
    &:hover:not(:disabled) { background: var(--accent-soft); }
    &.active { box-shadow: 0 4px 12px rgba(101, 86, 234, 0.24); }
  }
}
.pager-ellipsis {
  display: inline-grid;
  place-items: center;
  width: 22px;
  height: 32px;
  color: var(--faint);
  font-size: 12px;
  user-select: none;
}
</style>
