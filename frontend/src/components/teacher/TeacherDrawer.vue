<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { X } from 'lucide-vue-next'

const props = withDefaults(
  defineProps<{
    modelValue: boolean
    title: string
    subtitle?: string
    wide?: boolean
    closeOnMask?: boolean
  }>(),
  { subtitle: '', wide: false, closeOnMask: true },
)

const emit = defineEmits<{ (e: 'update:modelValue', value: boolean): void }>()

const panelRef = ref<HTMLElement | null>(null)
let lastActive: HTMLElement | null = null
let previousOverflow = ''
let locked = false

function close(): void {
  emit('update:modelValue', false)
}

function onMask(): void {
  if (props.closeOnMask) close()
}

function lockScroll(lock: boolean): void {
  if (typeof document === 'undefined') return
  if (lock) {
    if (locked) return
    previousOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    locked = true
  } else if (locked) {
    document.body.style.overflow = previousOverflow || ''
    locked = false
  }
}

function focusableNodes(): HTMLElement[] {
  const root = panelRef.value
  if (!root) return []
  const nodes = root.querySelectorAll<HTMLElement>(
    'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])',
  )
  return Array.from(nodes).filter((el) => el.getClientRects().length > 0)
}

function onKeydown(event: KeyboardEvent): void {
  if (event.key !== 'Tab') return
  const list = focusableNodes()
  if (!list.length) {
    event.preventDefault()
    panelRef.value?.focus()
    return
  }
  const first = list[0]
  const last = list[list.length - 1]
  const active = document.activeElement
  if (event.shiftKey) {
    if (active === first || !panelRef.value?.contains(active)) {
      event.preventDefault()
      last.focus()
    }
  } else if (active === last || !panelRef.value?.contains(active)) {
    event.preventDefault()
    first.focus()
  }
}

function onDocumentKeydown(event: KeyboardEvent): void {
  if (event.key !== 'Escape' || event.defaultPrevented || !props.modelValue) return
  const target = event.target as HTMLElement | null
  // Let Element Plus message boxes / dialogs / poppers handle their own Escape first.
  if (target && target.closest('.el-overlay, .el-message-box, .el-dialog, .el-popper')) return
  event.preventDefault()
  close()
}

watch(
  () => props.modelValue,
  async (open) => {
    if (open) {
      lastActive = document.activeElement instanceof HTMLElement ? document.activeElement : null
      lockScroll(true)
      document.addEventListener('keydown', onDocumentKeydown, true)
      await nextTick()
      panelRef.value?.focus()
    } else {
      document.removeEventListener('keydown', onDocumentKeydown, true)
      lockScroll(false)
      const back = lastActive
      lastActive = null
      await nextTick()
      if (back && document.contains(back)) back.focus()
    }
  },
)

onBeforeUnmount(() => {
  document.removeEventListener('keydown', onDocumentKeydown, true)
  lockScroll(false)
})
</script>

<template>
  <Teleport to="body">
    <div v-if="modelValue" class="teacher-drawer-root">
      <div class="drawer-mask teacher-drawer-mask" @click="onMask"></div>
      <aside
        ref="panelRef"
        class="drawer-panel teacher-drawer-panel"
        :class="{ wide }"
        role="dialog"
        aria-modal="true"
        :aria-label="title"
        tabindex="-1"
        @keydown="onKeydown"
      >
        <header class="drawer-head teacher-drawer-head">
          <div class="drawer-head-copy">
            <slot name="eyebrow" />
            <h2>{{ title }}</h2>
            <div v-if="subtitle || $slots.subtitle" class="drawer-sub">
              <slot name="subtitle">{{ subtitle }}</slot>
            </div>
          </div>
          <button type="button" class="icon-btn drawer-close" aria-label="关闭抽屉" title="关闭（Esc）" @click="close">
            <X />
          </button>
        </header>
        <div class="drawer-body teacher-drawer-body">
          <slot />
        </div>
        <footer v-if="$slots.footer" class="drawer-foot teacher-drawer-foot">
          <slot name="footer" />
        </footer>
      </aside>
    </div>
  </Teleport>
</template>

<style scoped lang="scss">
.teacher-drawer-mask {
  animation: teacher-mask-in 0.22s var(--ease);
}
.teacher-drawer-panel {
  max-width: 100vw;
  outline: none;
}
.teacher-drawer-head {
  align-items: flex-start;
  padding-top: 22px;
}
.drawer-head-copy {
  flex: 1;
  min-width: 0;
}
.drawer-close {
  flex-shrink: 0;
  margin-top: -4px;
  margin-right: -6px;
}
.teacher-drawer-body {
  overscroll-behavior: contain;
}
.teacher-drawer-foot {
  align-items: center;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 8px;
}
@keyframes teacher-mask-in {
  from { opacity: 0; }
  to { opacity: 1; }
}
</style>
