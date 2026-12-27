<script setup lang="ts">
import { computed } from 'vue'
import { Copy, FileQuestion, LockKeyhole, ShieldX, TriangleAlert, WifiOff } from 'lucide-vue-next'
import { copyWithToast } from '@/composables/useTeacherClipboard'

const props = withDefaults(
  defineProps<{
    title: string
    message: string
    code?: string
    requestId?: string
    tone?: 'not-found' | 'forbidden' | 'disabled' | 'network' | 'error'
    compact?: boolean
    kicker?: string
  }>(),
  { code: '', requestId: '', tone: 'error', compact: false, kicker: '' },
)

const icons = {
  'not-found': FileQuestion,
  forbidden: ShieldX,
  disabled: LockKeyhole,
  network: WifiOff,
  error: TriangleAlert,
} as const

const kickers: Record<string, string> = {
  'not-found': '内容不可用',
  forbidden: '访问受限',
  disabled: '课程已停用',
  network: '加载失败',
  error: '加载失败',
}

const icon = computed(() => icons[props.tone] || TriangleAlert)
const kickerText = computed(() => props.kicker || kickers[props.tone] || '加载失败')

async function copyRequestId() {
  if (props.requestId) await copyWithToast(props.requestId, '请求号已复制')
}
</script>

<template>
  <section class="teacher-error-state" :class="[`tone-${tone}`, { compact }]" role="alert">
    <div class="err-art" aria-hidden="true">
      <component :is="icon" />
    </div>
    <div class="err-body">
      <span class="err-kicker">{{ kickerText }}</span>
      <h2 v-if="!compact" class="err-title">{{ title }}</h2>
      <h3 v-else class="err-compact-title">{{ title }}</h3>
      <p class="err-message">{{ message }}</p>
      <div v-if="code || requestId" class="err-meta">
        <span v-if="code" class="err-code mono">{{ code }}</span>
        <span v-if="requestId" class="err-req">
          <span class="faint">请求号</span>
          <span class="mono request-id">{{ requestId }}</span>
          <button type="button" class="copy-mini" aria-label="复制请求号" title="复制请求号" @click="copyRequestId">
            <Copy />
          </button>
        </span>
      </div>
      <div v-if="$slots.default" class="err-actions">
        <slot />
      </div>
    </div>
  </section>
</template>

<style scoped lang="scss">
.teacher-error-state {
  position: relative;
  display: flex;
  align-items: flex-start;
  gap: 18px;
  padding: 32px 30px;
  background:
    radial-gradient(ellipse 60% 100% at 0% 0%, rgba(239, 237, 255, 0.55), transparent 70%),
    var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-sm);
  overflow: hidden;

  &.compact {
    gap: 13px;
    padding: 20px 20px;
    box-shadow: none;
    background: var(--surface);
  }
}

.err-art {
  width: 52px;
  height: 52px;
  border-radius: 16px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  background: var(--accent-soft);
  color: var(--accent);
  border: 1px solid rgba(255, 255, 255, 0.7);
  svg { width: 25px; height: 25px; }
}

.compact .err-art {
  width: 38px;
  height: 38px;
  border-radius: 12px;
  svg { width: 19px; height: 19px; }
}

.tone-forbidden .err-art,
.tone-error .err-art {
  background: var(--danger-soft);
  color: var(--danger);
  border-color: var(--danger-line);
}
.tone-disabled .err-art {
  background: var(--warning-soft);
  color: var(--warning);
  border-color: var(--warning-line);
}
.tone-network .err-art {
  background: var(--info-soft);
  color: var(--info);
  border-color: var(--info-line);
}
.tone-not-found .err-art {
  background: var(--accent-soft);
  color: var(--accent);
  border-color: var(--accent-line);
}

.err-body {
  min-width: 0;
  flex: 1;
}

.err-kicker {
  display: block;
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.1em;
  text-transform: uppercase;
  color: var(--accent);
  margin-bottom: 5px;
}
.tone-forbidden .err-kicker,
.tone-error .err-kicker { color: var(--danger); }
.tone-disabled .err-kicker { color: var(--warning); }
.tone-network .err-kicker { color: var(--info); }

.err-title {
  font-size: 21px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--ink-strong);
  margin: 0;
}
.err-compact-title {
  font-size: 15.5px;
  font-weight: 680;
  color: var(--ink-strong);
  margin: 0;
}
.err-message {
  color: var(--muted);
  font-size: 13.5px;
  line-height: 1.8;
  margin-top: 6px;
  max-width: 640px;
  overflow-wrap: anywhere;
}
.compact .err-message { font-size: 12.5px; line-height: 1.7; margin-top: 3px; }

.err-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 10px;
  margin-top: 11px;
}
.err-code {
  font-size: 10px;
  letter-spacing: 0.03em;
  color: var(--muted);
  background: var(--surface-2);
  border: 1px solid var(--line);
  border-radius: 6px;
  padding: 2px 7px;
}
.err-req {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  min-width: 0;
}
.err-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 16px;
}
.compact .err-actions { margin-top: 11px; }

.copy-mini {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border-radius: 7px;
  color: var(--muted);
  transition: background 0.16s var(--ease), color 0.16s var(--ease);
  svg { width: 13px; height: 13px; }
  &:hover { background: var(--accent-soft); color: var(--accent); }
}

@media (max-width: 640px) {
  .teacher-error-state { padding: 22px 18px; gap: 12px; }
  .err-art { width: 42px; height: 42px; border-radius: 13px; svg { width: 20px; height: 20px; } }
  .err-title { font-size: 18px; }
}
</style>
