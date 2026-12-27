<script setup lang="ts">
import { onBeforeUnmount, watch } from 'vue'
import { X } from 'lucide-vue-next'

const props = withDefaults(defineProps<{ open: boolean; title: string; subtitle?: string; wide?: boolean }>(), {
  subtitle: '',
  wide: false,
})
const emit = defineEmits<{ (e: 'close'): void }>()

function onKey(event: KeyboardEvent) {
  if (event.key === 'Escape') emit('close')
}

watch(
  () => props.open,
  (open) => {
    if (typeof window === 'undefined') return
    if (open) {
      window.addEventListener('keydown', onKey)
      document.body.style.overflow = 'hidden'
    } else {
      window.removeEventListener('keydown', onKey)
      document.body.style.overflow = ''
    }
  },
)

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKey)
  document.body.style.overflow = ''
})
</script>

<template>
  <Teleport to="body">
    <Transition name="fade">
      <div v-if="open" class="drawer-mask" @click="emit('close')"></div>
    </Transition>
    <Transition name="fade">
      <aside v-if="open" class="drawer-panel" :class="{ wide }" role="dialog" aria-modal="true" :aria-label="title">
        <div class="drawer-head">
          <div class="grow">
            <h2>{{ title }}</h2>
            <p v-if="subtitle" class="drawer-sub">{{ subtitle }}</p>
          </div>
          <button class="icon-btn" type="button" aria-label="关闭抽屉" @click="emit('close')"><X /></button>
        </div>
        <div class="drawer-body">
          <slot />
        </div>
        <div v-if="$slots.footer" class="drawer-foot">
          <slot name="footer" />
        </div>
      </aside>
    </Transition>
  </Teleport>
</template>
