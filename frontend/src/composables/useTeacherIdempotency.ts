import { ref } from 'vue'
import { newIdempotencyKey } from '@/api'

/**
 * Keeps one Idempotency-Key for as long as the logical payload is unchanged. Retrying the
 * same payload after a timeout / network loss therefore reuses the key (safe replay), while
 * any edit to the payload starts a new logical submission with a new key.
 */
export function useTeacherIdempotency() {
  const key = ref<string | null>(null)
  const fingerprint = ref<string | null>(null)

  function forPayload(payloadFingerprint: string): string {
    if (!key.value || fingerprint.value !== payloadFingerprint) {
      key.value = newIdempotencyKey()
      fingerprint.value = payloadFingerprint
    }
    return key.value
  }

  function reset(): void {
    key.value = null
    fingerprint.value = null
  }

  return { key, fingerprint, forPayload, reset }
}
