<script setup lang="ts">
import { computed } from 'vue'
import { BookOpen, Bot, Cpu, Database, FunctionSquare, Globe2, Layers, Network, Sigma } from 'lucide-vue-next'

const props = withDefaults(
  defineProps<{
    name?: string
    size?: 'sm' | 'md' | 'lg' | 'xl'
  }>(),
  { name: '', size: 'md' },
)

const visual = computed(() => {
  const name = props.name || ''
  if (/数据结构|算法/.test(name)) return { icon: Network, tone: 'violet' }
  if (/操作系统/.test(name)) return { icon: Cpu, tone: 'blue' }
  if (/网络/.test(name)) return { icon: Globe2, tone: 'teal' }
  if (/数据库/.test(name)) return { icon: Database, tone: 'orange' }
  if (/软件工程/.test(name)) return { icon: Layers, tone: 'blue' }
  if (/数学|高数|微积分|线性代数/.test(name)) return { icon: props.name.includes('微积分') ? FunctionSquare : Sigma, tone: 'orange' }
  if (/人工智能|机器学习|AI|智能/.test(name)) return { icon: Bot, tone: 'teal' }
  return { icon: BookOpen, tone: 'violet' }
})
</script>

<template>
  <span class="course-icon" :class="[`tone-${visual.tone}`, `size-${size}`]" aria-hidden="true">
    <component :is="visual.icon" />
  </span>
</template>

<style scoped lang="scss">
.course-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  color: var(--tone);
  background: var(--tone-bg);
  border: 1px solid color-mix(in srgb, var(--tone) 14%, transparent);
  border-radius: 13px;

  svg { width: 22px; height: 22px; stroke-width: 1.75; }

  &.tone-violet { --tone: var(--tone-violet); --tone-bg: var(--tone-violet-bg); }
  &.tone-blue { --tone: var(--tone-blue); --tone-bg: var(--tone-blue-bg); }
  &.tone-teal { --tone: var(--tone-teal); --tone-bg: var(--tone-teal-bg); }
  &.tone-orange { --tone: var(--tone-orange); --tone-bg: var(--tone-orange-bg); }
  &.tone-rose { --tone: var(--tone-rose); --tone-bg: var(--tone-rose-bg); }
  &.tone-green { --tone: var(--tone-green); --tone-bg: var(--tone-green-bg); }

  &.size-sm { width: 32px; height: 32px; border-radius: 10px; svg { width: 17px; height: 17px; } }
  &.size-md { width: 42px; height: 42px; }
  &.size-lg { width: 50px; height: 50px; border-radius: 15px; svg { width: 25px; height: 25px; } }
  &.size-xl { width: 58px; height: 58px; border-radius: 17px; svg { width: 29px; height: 29px; } }
}
</style>
