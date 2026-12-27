import type { Highlight } from '@/types'

export interface HighlightSegment {
  text: string
  hit: boolean
}

/**
 * Converts API highlight ranges (Unicode code-point offsets, half-open) into safe
 * segments over the snippet. Out-of-range, overlapping, or malformed ranges are ignored.
 */
export function buildHighlightSegments(snippet: string, highlights: Highlight[] | undefined | null): HighlightSegment[] {
  if (!snippet) return []
  const chars = Array.from(snippet)
  if (chars.length === 0) return []
  const ranges: Array<[number, number]> = []
  let cursor = 0
  const sorted = [...(highlights || [])]
    .map((h) => ({ start: Number(h.start), end: Number(h.end) }))
    .filter((h) => Number.isInteger(h.start) && Number.isInteger(h.end) && h.start >= 0 && h.end > h.start && h.end <= chars.length)
    .sort((a, b) => a.start - b.start || a.end - b.end)
  for (const h of sorted) {
    if (h.start < cursor) continue
    if (ranges.length >= 10) break
    ranges.push([h.start, h.end])
    cursor = h.end
  }
  const out: HighlightSegment[] = []
  let pos = 0
  for (const [start, end] of ranges) {
    if (start > pos) out.push({ text: chars.slice(pos, start).join(''), hit: false })
    out.push({ text: chars.slice(start, end).join(''), hit: true })
    pos = end
  }
  if (pos < chars.length) out.push({ text: chars.slice(pos).join(''), hit: false })
  return out.length ? out : [{ text: snippet, hit: false }]
}

/** Normalizes a user-entered invite code to the display form XXXX-XXXX-XXXX. */
export function formatInviteInput(raw: string): string {
  const clean = raw
    .toUpperCase()
    .replace(/[^0-9A-Z]/g, '')
    .replace(/[IL]/g, '1')
    .replace(/O/g, '0')
    .slice(0, 12)
  return clean.replace(/(.{4})(?=.)/g, '$1-')
}

export function countCodePoints(text: string): number {
  return Array.from(text).length
}
