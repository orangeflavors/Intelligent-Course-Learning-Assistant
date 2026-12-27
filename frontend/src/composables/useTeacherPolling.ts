import { onBeforeUnmount, onMounted, ref, watch } from 'vue'

export interface TeacherPollingOptions {
  /** Read reactively; polling only runs while this returns true. */
  active: () => boolean
  /** One refresh round. Errors are swallowed here and surfaced by the caller's own loader. */
  task: () => Promise<void> | void
  intervalMs?: number
  maxTicks?: number
}

/**
 * Visibility-aware polling used for ingestion progress:
 * - starts when `active` becomes true and stops when it becomes false;
 * - pauses while the tab is hidden and refreshes immediately when it becomes visible again;
 * - stops automatically after `maxTicks` rounds (callers can restart after a manual refresh);
 * - never overlaps rounds and always cleans up on unmount.
 */
export function useTeacherPolling(options: TeacherPollingOptions) {
  const intervalMs = options.intervalMs ?? 3000
  const maxTicks = options.maxTicks ?? 30
  const polling = ref(false)
  const autoStopped = ref(false)
  const ticks = ref(0)

  let timer: ReturnType<typeof setTimeout> | null = null
  let disposed = false
  let running = false

  function clearTimer(): void {
    if (timer !== null) {
      clearTimeout(timer)
      timer = null
    }
  }

  function isHidden(): boolean {
    return typeof document !== 'undefined' && document.visibilityState === 'hidden'
  }

  function resetCycle(): void {
    ticks.value = 0
    autoStopped.value = false
  }

  function schedule(delay: number): void {
    clearTimer()
    if (disposed || running || autoStopped.value || isHidden() || !options.active()) return
    timer = setTimeout(() => {
      timer = null
      void tick()
    }, Math.max(0, delay))
  }

  async function tick(): Promise<void> {
    if (disposed || running || autoStopped.value || isHidden() || !options.active()) return
    running = true
    polling.value = true
    try {
      await options.task()
    } catch {
      // The caller's loader owns error presentation; polling must never reject unhandled.
    } finally {
      running = false
      polling.value = false
    }
    if (disposed) return
    if (!options.active()) {
      clearTimer()
      resetCycle()
      return
    }
    ticks.value += 1
    if (ticks.value >= maxTicks) {
      autoStopped.value = true
      clearTimer()
      return
    }
    schedule(intervalMs)
  }

  function start(delay = intervalMs): void {
    if (disposed || autoStopped.value || running || !options.active()) return
    if (timer === null) schedule(delay)
  }

  function stop(): void {
    clearTimer()
  }

  /** Reset the automatic-stop budget and resume after a manual refresh. */
  function restart(): void {
    if (disposed) return
    clearTimer()
    resetCycle()
    if (options.active()) schedule(intervalMs)
  }

  function refreshNow(): void {
    if (disposed || running || autoStopped.value || !options.active()) return
    clearTimer()
    schedule(0)
  }

  function onVisibilityChange(): void {
    if (disposed) return
    if (isHidden()) {
      clearTimer()
      return
    }
    // Coming back to the tab: refresh right away instead of waiting for the next interval.
    if (!running && !autoStopped.value && options.active()) schedule(0)
  }

  watch(
    () => options.active(),
    (active) => {
      if (active) {
        if (!autoStopped.value) schedule(intervalMs)
      } else {
        clearTimer()
        resetCycle()
      }
    },
  )

  onMounted(() => {
    if (typeof document !== 'undefined') document.addEventListener('visibilitychange', onVisibilityChange)
    start()
  })

  onBeforeUnmount(() => {
    disposed = true
    clearTimer()
    if (typeof document !== 'undefined') document.removeEventListener('visibilitychange', onVisibilityChange)
  })

  return { polling, autoStopped, ticks, start, stop, restart, refreshNow }
}
