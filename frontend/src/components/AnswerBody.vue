<script setup lang="ts">
/**
 * Controlled, non-v-html Markdown renderer for QA answers.
 *
 * The only outputs are text VNodes and a tiny whitelist of elements:
 * p, headings, ul/ol/li, blockquote, strong, code, br, hr and citation buttons.
 * Raw HTML, images, links, event attributes and inline styles in the markdown are
 * never interpreted; they simply remain literal text. Citation markers are only
 * clickable in completed answers (interactiveCitations=true) and only when the
 * refNo exists in `citationRefNos` (parent maps it via answer.citations).
 */
import { computed, defineComponent, h, type PropType, type VNode } from 'vue'

type InlineNode = string | VNode

type Block =
  | { type: 'paragraph'; nodes: InlineNode[] }
  | { type: 'heading'; tag: string; nodes: InlineNode[] }
  | { type: 'list'; ordered: boolean; start: number; items: InlineNode[][] }
  | { type: 'blockquote'; nodes: InlineNode[] }
  | { type: 'code'; code: string; lang: string }
  | { type: 'hr' }

const props = withDefaults(
  defineProps<{
    markdown: string
    interactiveCitations?: boolean
    /** Formal citation numbers from answer.citations; unmatched [n] stays text. */
    citationRefNos?: number[] | null
  }>(),
  { interactiveCitations: false, citationRefNos: null },
)

const emit = defineEmits<{ cite: [refNo: number] }>()

interface InlineOptions {
  interactive: boolean
  allowed: Set<number> | null
}

function renderInline(text: string, opts: InlineOptions): InlineNode[] {
  const out: InlineNode[] = []
  let buffer = ''
  let i = 0
  const flush = () => {
    if (buffer) {
      out.push(buffer)
      buffer = ''
    }
  }

  while (i < text.length) {
    const ch = text[i]

    // Backslash escape: keep the next character literal.
    if (ch === '\\' && i + 1 < text.length) {
      buffer += text[i + 1]
      i += 2
      continue
    }

    if (ch === '\n') {
      flush()
      out.push(h('br'))
      i += 1
      continue
    }

    // Inline code: contents stay raw text (no citation/bold parsing inside).
    if (ch === '`') {
      let ticks = 1
      while (text[i + ticks] === '`') ticks += 1
      const fence = '`'.repeat(ticks)
      const end = text.indexOf(fence, i + ticks)
      if (end > i + ticks) {
        flush()
        out.push(h('code', { class: 'inline-code' }, text.slice(i + ticks, end)))
        i = end + ticks
        continue
      }
    }

    // **bold** (recursively parsed so citations and code work inside it).
    if (ch === '*' && text[i + 1] === '*') {
      const end = text.indexOf('**', i + 2)
      if (end > i + 2) {
        flush()
        out.push(h('strong', renderInline(text.slice(i + 2, end), opts)))
        i = end + 2
        continue
      }
    }

    // Citation marker [n]: only positive integers; never interpreted as a link.
    if (ch === '[') {
      const match = /^\[(\d{1,4})\]/.exec(text.slice(i))
      if (match) {
        const refNo = Number(match[1])
        if (Number.isInteger(refNo) && refNo > 0) {
          flush()
          const clickable = opts.interactive && (!opts.allowed || opts.allowed.has(refNo))
          if (clickable) {
            out.push(
              h(
                'button',
                {
                  type: 'button',
                  class: 'citation-ref',
                  'data-cite': String(refNo),
                  'aria-label': `查看引用 ${refNo} 的原文`,
                  title: `查看引用 ${refNo}`,
                  onClick: (event: MouseEvent) => {
                    event.preventDefault()
                    event.stopPropagation()
                    emit('cite', refNo)
                  },
                },
                String(refNo),
              ),
            )
          } else {
            out.push(
              h(
                'span',
                {
                  class: 'citation-ref is-static',
                  'data-cite': String(refNo),
                  title: opts.interactive ? '未匹配到正式引用' : '待核验草稿中的引用编号，暂不可点击',
                },
                String(refNo),
              ),
            )
          }
          i += match[0].length
          continue
        }
      }
    }

    buffer += ch
    i += 1
  }

  flush()
  return out
}

function isBlockStarter(line: string): boolean {
  return (
    /^\s{0,3}#{1,6}\s+/.test(line) ||
    /^\s{0,3}>\s?/.test(line) ||
    /^\s{0,3}[-*+]\s+/.test(line) ||
    /^\s{0,3}\d{1,3}[.)]\s+/.test(line) ||
    /^\s*(```|~~~)/.test(line) ||
    /^\s{0,3}([-*_])(?:\s*\1){2,}\s*$/.test(line)
  )
}

function parseBlocks(source: string, opts: InlineOptions): Block[] {
  const lines = (source || '').replace(/\r\n?/g, '\n').split('\n')
  const blocks: Block[] = []
  let i = 0

  while (i < lines.length) {
    const line = lines[i]

    if (!line.trim()) {
      i += 1
      continue
    }

    // Fenced code block
    const fence = /^\s*(```+|~~~+)\s*([\w-]*)\s*$/.exec(line)
    if (fence) {
      const marker = fence[1]
      const lang = fence[2] || ''
      const closeRe = new RegExp(`^\\s*${marker[0] === '`' ? '`' : '~'}{${marker.length},}\\s*$`)
      i += 1
      const codeLines: string[] = []
      while (i < lines.length && !closeRe.test(lines[i])) {
        codeLines.push(lines[i])
        i += 1
      }
      if (i < lines.length) i += 1
      blocks.push({ type: 'code', code: codeLines.join('\n'), lang })
      continue
    }

    // ATX heading
    const heading = /^\s{0,3}(#{1,6})\s+(.+?)\s*#*\s*$/.exec(line)
    if (heading) {
      const level = heading[1].length
      const tag = level <= 1 ? 'h2' : level === 2 ? 'h3' : level === 3 ? 'h4' : 'h5'
      blocks.push({ type: 'heading', tag, nodes: renderInline(heading[2], opts) })
      i += 1
      continue
    }

    // Horizontal rule
    if (/^\s{0,3}([-*_])(?:\s*\1){2,}\s*$/.test(line)) {
      blocks.push({ type: 'hr' })
      i += 1
      continue
    }

    // Blockquote (used for the AI declaration and quoted notes)
    if (/^\s{0,3}>\s?/.test(line)) {
      const quoteLines: string[] = []
      while (i < lines.length && /^\s{0,3}>\s?/.test(lines[i])) {
        quoteLines.push(lines[i].replace(/^\s{0,3}>\s?/, ''))
        i += 1
      }
      blocks.push({ type: 'blockquote', nodes: renderInline(quoteLines.join('\n').trim(), opts) })
      continue
    }

    // Unordered list
    if (/^\s{0,3}[-*+]\s+/.test(line)) {
      const items: InlineNode[][] = []
      while (i < lines.length) {
        const item = /^\s{0,3}[-*+]\s+(.+)$/.exec(lines[i])
        if (!item) break
        items.push(renderInline(item[1].trim(), opts))
        i += 1
      }
      blocks.push({ type: 'list', ordered: false, start: 1, items })
      continue
    }

    // Ordered list
    const ordered = /^\s{0,3}(\d{1,3})[.)]\s+(.+)$/.exec(line)
    if (ordered) {
      const start = Number(ordered[1]) || 1
      const items: InlineNode[][] = []
      while (i < lines.length) {
        const item = /^\s{0,3}(\d{1,3})[.)]\s+(.+)$/.exec(lines[i])
        if (!item) break
        items.push(renderInline(item[2].trim(), opts))
        i += 1
      }
      blocks.push({ type: 'list', ordered: true, start, items })
      continue
    }

    // Paragraph: consecutive non-empty lines until the next block starter.
    const paragraph: string[] = []
    while (i < lines.length && lines[i].trim()) {
      if (paragraph.length > 0 && isBlockStarter(lines[i])) break
      paragraph.push(lines[i].trim())
      i += 1
    }
    if (paragraph.length) {
      blocks.push({ type: 'paragraph', nodes: renderInline(paragraph.join('\n'), opts) })
    }
  }

  return blocks
}

const Inline = defineComponent({
  name: 'AnswerInline',
  props: {
    nodes: { type: Array as PropType<InlineNode[]>, required: true },
  },
  setup(componentProps) {
    return () => componentProps.nodes
  },
})

const blocks = computed<Block[]>(() => {
  const allowed = props.citationRefNos ? new Set(props.citationRefNos.filter((n) => Number.isInteger(n) && n > 0)) : null
  return parseBlocks(props.markdown || '', {
    interactive: props.interactiveCitations !== false,
    allowed,
  })
})
</script>

<template>
  <div class="answer-markdown" :class="{ 'is-draft': !interactiveCitations }">
    <template v-for="(block, index) in blocks" :key="`block-${index}`">
      <p v-if="block.type === 'paragraph'"><Inline :nodes="block.nodes" /></p>
      <component :is="block.tag" v-else-if="block.type === 'heading'" class="answer-heading">
        <Inline :nodes="block.nodes" />
      </component>
      <ul v-else-if="block.type === 'list' && !block.ordered">
        <li v-for="(item, itemIndex) in block.items" :key="`li-${index}-${itemIndex}`"><Inline :nodes="item" /></li>
      </ul>
      <ol v-else-if="block.type === 'list' && block.ordered" :start="block.start">
        <li v-for="(item, itemIndex) in block.items" :key="`oli-${index}-${itemIndex}`"><Inline :nodes="item" /></li>
      </ol>
      <blockquote v-else-if="block.type === 'blockquote'" class="answer-quote">
        <Inline :nodes="block.nodes" />
      </blockquote>
      <div v-else-if="block.type === 'code'" class="answer-code">
        <span v-if="block.lang" class="code-lang">{{ block.lang }}</span>
        <pre><code>{{ block.code }}</code></pre>
      </div>
      <hr v-else-if="block.type === 'hr'" />
    </template>
  </div>
</template>

<style scoped lang="scss">
.answer-markdown {
  position: relative;

  :deep(.citation-ref) {
    font-family: inherit;
    line-height: 1;
    vertical-align: 2px;
  }

  :deep(.citation-ref.is-static) {
    cursor: default;
    background: var(--surface-3);
    color: #7d8399;
    border: 1px solid var(--line-soft);

    &:hover {
      background: var(--surface-3);
      color: #7d8399;
      transform: none;
    }
  }

  :deep(button.citation-ref) {
    border: 0;
    outline-offset: 2px;
    &:focus-visible {
      outline: 2px solid rgba(101, 86, 234, 0.55);
    }
  }

  :deep(strong) {
    color: var(--ink-strong);
    font-weight: 660;
  }

  :deep(.inline-code) {
    background: var(--surface-3);
    border-radius: 6px;
    padding: 2px 6px;
    color: #4b3ec9;
    font-size: 0.9em;
    overflow-wrap: anywhere;
  }

  :deep(br) {
    line-height: 1.9;
  }

  &.is-draft {
    color: #535a72;

    :deep(.citation-ref.is-static) {
      background: #f1f2f7;
      color: #8b90a4;
    }
  }
}

.answer-quote {
  margin: 12px 0 2px;
  padding: 8px 12px;
  border-left: 3px solid var(--accent-line);
  background: #fbfaff;
  border-radius: 0 10px 10px 0;
  color: var(--muted);
  font-size: 12.5px;
  line-height: 1.7;

  :deep(strong) {
    color: #555c74;
  }
}

.answer-heading {
  margin: 15px 0 8px;
  color: var(--ink-strong);
  font-weight: 670;
  line-height: 1.55;
  font-size: 15.5px;

  &:first-child {
    margin-top: 0;
  }
}

.answer-code {
  position: relative;
  margin: 10px 0 12px;
  border-radius: 12px;
  border: 1px solid var(--line);
  background: #f8f8fc;
  overflow: hidden;

  .code-lang {
    display: block;
    padding: 5px 12px;
    font-size: 10px;
    font-weight: 650;
    letter-spacing: 0.06em;
    text-transform: uppercase;
    color: var(--faint);
    border-bottom: 1px solid var(--line-soft);
    background: #fbfbfe;
  }

  pre {
    margin: 0;
    padding: 11px 13px;
    overflow-x: auto;
    font-size: 12.5px;
    line-height: 1.75;
    color: #3b405a;
    white-space: pre;
  }

  code {
    padding: 0;
    background: transparent;
    color: inherit;
    font-size: inherit;
    border-radius: 0;
  }
}

hr {
  margin: 16px 0;
  border: 0;
  border-top: 1px dashed var(--line-strong);
}
</style>
