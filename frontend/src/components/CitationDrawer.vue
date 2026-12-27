<script setup lang="ts">
/**
 * G12 citation drawer ("文本定位视图").
 *
 * Opens only after a completed, visible answer. 410 means the source was withdrawn
 * or deleted: the drawer emits `expired`, closes itself and lets the page clear the
 * owning answer, then re-GET the attempt to confirm HIDDEN.
 */
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  ArrowLeft,
  BookOpen,
  CircleAlert,
  Clock3,
  Copy,
  FileText,
  FolderOpen,
  History,
  Info,
  MapPin,
  Quote,
  RefreshCw,
  ShieldCheck,
  TriangleAlert,
  X,
} from 'lucide-vue-next'
import { errorMessage, isApiError, qaApi } from '@/api'
import type { CitationDetail } from '@/types'
import { copyText, type CitationExpiredPayload } from '@/composables/useQaPresentation'
import { fileTypeLabel, formatDateTime } from '@/utils/format'

const props = withDefaults(
  defineProps<{
    open: boolean
    citationId: string | null
    /** Display-only fallback while loading; authoritative refNo comes from G12. */
    refNo?: number | null
  }>(),
  { refNo: null },
)

const emit = defineEmits<{
  close: []
  expired: [payload: CitationExpiredPayload]
}>()

interface DrawerError {
  title: string
  message: string
  requestId: string
  code: string
  retryable: boolean
}

const detail = ref<CitationDetail | null>(null)
const loading = ref(false)
const error = ref<DrawerError | null>(null)
const panelEl = ref<HTMLElement | null>(null)
const closeBtn = ref<HTMLButtonElement | null>(null)

let requestSeq = 0
let activated = false
let previousFocus: HTMLElement | null = null
let lockedScrollElements: Array<{ el: HTMLElement; overflow: string; overscroll: string }> = []

const FOCUSABLE_SELECTOR =
  'button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])'

function lockBackground(): void {
  if (lockedScrollElements.length) return
  const candidates: HTMLElement[] = []
  const appScroll = document.querySelector<HTMLElement>('.app-scroll')
  if (appScroll) candidates.push(appScroll)
  const threadScroll = document.querySelector<HTMLElement>('.thread-scroll')
  if (threadScroll) candidates.push(threadScroll)
  candidates.push(document.documentElement, document.body)
  lockedScrollElements = candidates.map((el) => {
    const overflow = el.style.overflow
    const overscroll = el.style.overscrollBehavior
    el.style.overflow = 'hidden'
    el.style.overscrollBehavior = 'contain'
    return { el, overflow, overscroll }
  })
}

function unlockBackground(): void {
  for (const item of lockedScrollElements) {
    item.el.style.overflow = item.overflow
    item.el.style.overscrollBehavior = item.overscroll
  }
  lockedScrollElements = []
}

function activate(): void {
  if (activated) return
  activated = true
  const active = document.activeElement
  previousFocus = active instanceof HTMLElement ? active : null
  lockBackground()
  window.addEventListener('keydown', onWindowKeydown, true)
  void nextTick(() => {
    closeBtn.value?.focus({ preventScroll: true })
  })
}

function deactivate(): void {
  if (!activated) return
  activated = false
  window.removeEventListener('keydown', onWindowKeydown, true)
  unlockBackground()
  const target = previousFocus
  previousFocus = null
  void nextTick(() => {
    if (target && target.isConnected) target.focus({ preventScroll: true })
  })
}

function onWindowKeydown(event: KeyboardEvent): void {
  if (!props.open) return
  if (event.key === 'Escape') {
    event.preventDefault()
    event.stopPropagation()
    close()
    return
  }
  if (event.key !== 'Tab') return
  const panel = panelEl.value
  if (!panel) return
  const focusable = Array.from(panel.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR)).filter(
    (el) => el.getClientRects().length > 0 && !el.hasAttribute('disabled'),
  )
  if (!focusable.length) {
    event.preventDefault()
    panel.focus({ preventScroll: true })
    return
  }
  const first = focusable[0]
  const last = focusable[focusable.length - 1]
  const current = document.activeElement
  if (!panel.contains(current)) {
    event.preventDefault()
    ;(event.shiftKey ? last : first).focus({ preventScroll: true })
    return
  }
  if (event.shiftKey && (current === first || current === panel)) {
    event.preventDefault()
    last.focus({ preventScroll: true })
  } else if (!event.shiftKey && current === last) {
    event.preventDefault()
    first.focus({ preventScroll: true })
  }
}

function close(): void {
  emit('close')
}

function copyRequestId(): void {
  const id = error.value?.requestId
  if (!id) return
  void copyText(id).then((ok) => {
    if (ok) ElMessage.success('请求号已复制。')
    else ElMessage.error('复制失败，请手动选择请求号复制。')
  })
}

function setErrorFrom(errorValue: unknown): void {
  if (isApiError(errorValue)) {
    const err = errorValue
    if (err.status === 410) {
      // Source withdrawn/deleted: never keep old content on screen.
      const payload: CitationExpiredPayload = {
        code: err.code,
        message: err.message,
        requestId: err.requestId,
        citationId: props.citationId,
      }
      detail.value = null
      emit('expired', payload)
      emit('close')
      return
    }
    if (err.status === 404) {
      error.value = {
        title: '引用不存在或无权访问',
        message: '该引用可能已被清理，或你已无权访问此内容。',
        requestId: err.requestId,
        code: err.code,
        retryable: false,
      }
      return
    }
    if (err.status === 403) {
      const disabled = err.code === 'COURSE_DISABLED'
      error.value = {
        title: disabled ? '当前课程已停用' : '无权查看该引用',
        message: disabled ? '课程停用期间无法查看引用原文；课程恢复后，有效成员可重新访问。' : '当前账号无权查看此引用。',
        requestId: err.requestId,
        code: err.code,
        retryable: false,
      }
      return
    }
    if (err.status === 401) {
      error.value = {
        title: '登录状态已失效',
        message: '请重新登录后再核对引用。',
        requestId: err.requestId,
        code: err.code,
        retryable: false,
      }
      return
    }
    if (err.status === 429) {
      error.value = {
        title: '操作过于频繁',
        message: err.retryAfter ? `请在约 ${err.retryAfter} 秒后重试。` : '请稍后重试。',
        requestId: err.requestId,
        code: err.code,
        retryable: true,
      }
      return
    }
    error.value = {
      title: '引用加载失败',
      message: err.message || '暂时无法加载引用详情，请稍后重试。',
      requestId: err.requestId,
      code: err.code,
      retryable: err.status === 0 || err.status >= 500 || err.retryable,
    }
    return
  }
  error.value = {
    title: '引用加载失败',
    message: errorMessage(errorValue, '暂时无法加载引用详情，请稍后重试。'),
    requestId: '',
    code: '',
    retryable: true,
  }
}

async function load(): Promise<void> {
  if (!props.open || !props.citationId) return
  const citationId = props.citationId
  const snapshot = ++requestSeq
  loading.value = true
  error.value = null
  detail.value = null
  try {
    const data = await qaApi.getCitation(citationId)
    if (snapshot !== requestSeq || !props.open) return
    detail.value = data
  } catch (err) {
    if (snapshot !== requestSeq || !props.open) return
    setErrorFrom(err)
  } finally {
    if (snapshot === requestSeq) loading.value = false
  }
}

function retry(): void {
  void load()
}

watch(
  () => [props.open, props.citationId] as const,
  ([open, id], old) => {
    if (open && id) {
      activate()
      void load()
    } else if (open && !id) {
      // Open without a citation: surface a friendly error instead of an empty shell.
      requestSeq += 1
      error.value = {
        title: '引用不存在或无权访问',
        message: '没有可打开的引用编号。',
        requestId: '',
        code: '',
        retryable: false,
      }
      loading.value = false
      detail.value = null
    } else if (!open) {
      requestSeq += 1
      loading.value = false
      detail.value = null
      error.value = null
      deactivate()
    }
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  requestSeq += 1
  window.removeEventListener('keydown', onWindowKeydown, true)
  unlockBackground()
  activated = false
})
</script>

<template>
  <Teleport to="body">
    <Transition name="fade">
      <div v-if="open" class="drawer-mask citation-mask" @click="close"></div>
    </Transition>
    <Transition name="fade">
      <aside
        v-if="open"
        ref="panelEl"
        class="drawer-panel cite-drawer"
        role="dialog"
        aria-modal="true"
        aria-labelledby="citation-drawer-title"
        tabindex="-1"
      >
        <header class="drawer-head cite-head">
          <div class="cite-head-main">
            <span class="drawer-eyebrow"><Quote />REFERENCE CHECK · 引用核对</span>
            <h2 id="citation-drawer-title">{{ detail?.material.title || (loading ? '正在核对引用…' : '引用详情') }}</h2>
            <div v-if="detail" class="cite-head-meta">
              <span class="badge" :class="detail.version.relation === 'HISTORICAL' ? 'tone-warning' : 'tone-success'">
                <History v-if="detail.version.relation === 'HISTORICAL'" />
                <ShieldCheck v-else />
                {{ detail.version.relation === 'HISTORICAL' ? '历史版本' : '当前版本' }}
              </span>
              <span class="badge tone-violet">引用 [{{ detail.refNo }}]</span>
              <span class="file-badge"><FileText />{{ fileTypeLabel[detail.material.fileType] }}</span>
              <span v-if="detail.material.kbName" class="cite-kb"><FolderOpen />{{ detail.material.kbName }}</span>
            </div>
            <div v-else-if="loading && refNo" class="cite-head-meta">
              <span class="badge tone-violet">引用 [{{ refNo }}]</span>
            </div>
          </div>
          <button ref="closeBtn" class="icon-btn drawer-close" type="button" aria-label="关闭引用" title="关闭引用（Esc）" @click="close">
            <X />
          </button>
        </header>

        <div class="drawer-body cite-body">
          <!-- Loading skeleton -->
          <div v-if="loading" class="cite-loading" aria-busy="true">
            <span class="sr-only">正在加载引用详情…</span>
            <div class="skeleton sk-line w25"></div>
            <div class="skeleton sk-line w72 big"></div>
            <div class="skeleton sk-facts"></div>
            <div class="skeleton sk-quote"></div>
            <div class="skeleton sk-block"></div>
            <div class="skeleton sk-block short"></div>
          </div>

          <!-- Error / unavailable -->
          <div v-else-if="error" class="cite-error" role="alert">
            <div class="state-icon" :class="error.retryable ? 'warning' : 'danger'">
              <TriangleAlert v-if="error.retryable" />
              <CircleAlert v-else />
            </div>
            <h3>{{ error.title }}</h3>
            <p>{{ error.message }}</p>
            <p v-if="error.requestId" class="cite-error-req">
              <span>请求号</span>
              <code class="request-id">{{ error.requestId }}</code>
              <button class="copy-btn" type="button" aria-label="复制请求号" title="复制请求号" @click="copyRequestId"><Copy />复制</button>
            </p>
            <div class="cite-error-actions">
              <button v-if="error.retryable" class="btn primary sm" type="button" @click="retry"><RefreshCw />重试</button>
              <button class="btn outline sm" type="button" @click="close"><ArrowLeft v-if="error.retryable" />关闭</button>
            </div>
            <p class="cite-error-note">如果资料刚刚被撤回或删除，回答正文会同步隐藏，以服务端当前状态为准。</p>
          </div>

          <!-- Citation detail -->
          <template v-else-if="detail">
            <div v-if="detail.version.relation === 'HISTORICAL'" class="cite-history-banner" role="note">
              <History />
              <div>
                <b>这是历史版本引用</b>
                <p>
                  该引用来自 v{{ detail.version.versionNo }}，资料当前生效版本为
                  <template v-if="detail.version.currentVersionNo">v{{ detail.version.currentVersionNo }}</template>
                  <template v-else>更新版本</template>。引用保留提问时的原文，不会自动改指新版；请结合当前版本核对。
                </p>
              </div>
            </div>

            <div v-if="detail.notice" class="cite-notice" role="note">
              <Info />
              <span>{{ detail.notice }}</span>
            </div>

            <dl class="cite-facts">
              <div>
                <dt>资料标题</dt>
                <dd>{{ detail.material.title }}</dd>
              </div>
              <div>
                <dt>引用版本</dt>
                <dd>
                  v{{ detail.version.versionNo }}
                  <span class="fact-sub">· {{ detail.version.relation === 'HISTORICAL' ? '历史版本' : '当前生效版本' }}</span>
                </dd>
              </div>
              <div>
                <dt>定位</dt>
                <dd><MapPin />{{ detail.locatorLabel }}</dd>
              </div>
              <div v-if="detail.material.kbName">
                <dt>所属知识库</dt>
                <dd><FolderOpen />{{ detail.material.kbName }}</dd>
              </div>
              <div v-if="detail.version.publishedAt">
                <dt>版本发布时间</dt>
                <dd><Clock3 />{{ formatDateTime(detail.version.publishedAt) }}</dd>
              </div>
              <div>
                <dt>引用编号</dt>
                <dd>[{{ detail.refNo }}] <span class="fact-sub">· 仅在本条回答内有效</span></dd>
              </div>
            </dl>

            <section class="cite-quote-card" aria-labelledby="cite-quote-title">
              <div class="quote-head">
                <div class="quote-mark"><Quote /></div>
                <div>
                  <b id="cite-quote-title">引文全文</b>
                  <small>{{ detail.locatorLabel }} · 来自 {{ detail.material.title }} v{{ detail.version.versionNo }}</small>
                </div>
                <span v-if="detail.quote.truncated" class="badge tone-warning">展示层截断</span>
                <span v-else class="badge tone-success">完整引文</span>
              </div>
              <div class="cite-content">{{ detail.quote.text }}</div>
              <div class="quote-foot">
                <span><BookOpen />{{ detail.material.title }} · v{{ detail.version.versionNo }}</span>
                <span>文本定位视图</span>
              </div>
            </section>

            <p v-if="detail.quote.truncated" class="cite-truncate-note">
              <CircleAlert />
              引文因展示长度限制省略了中间部分，未改写原文；请以解析文本为准。
            </p>

            <section class="cite-context" aria-label="相邻上下文">
              <div class="context-label">
                <span>相邻上下文</span>
                <i></i>
                <small>仅用于理解引文，不构成引用来源</small>
              </div>
              <div v-if="detail.context.before" class="context-card before">
                <div class="context-tag"><ArrowLeft />上文</div>
                <p>{{ detail.context.before }}</p>
              </div>
              <div v-if="detail.context.after" class="context-card after">
                <div class="context-tag">下文<ArrowLeft class="flip" /></div>
                <p>{{ detail.context.after }}</p>
              </div>
              <p v-if="!detail.context.before && !detail.context.after" class="context-empty">
                <Info />该片段前后没有更多可展示的相邻上下文。
              </p>
            </section>

            <div class="cite-tips">
              <div>
                <span class="tip-icon"><ShieldCheck /></span>
                <p><b>为什么是“文本定位视图”？</b>系统只展示解析后的文本与定位，不提供原文件下载、原版面渲染或外链；请以课程发布的原始资料为准。</p>
              </div>
              <div>
                <span class="tip-icon"><History /></span>
                <p><b>版本关系来自当前生效指针。</b>引用内容与定位均取自提问时快照；换版不会改写历史引用，也不会自动替换为当前版本的内容。</p>
              </div>
            </div>
          </template>
        </div>

        <footer class="drawer-foot cite-foot">
          <span class="cite-foot-note"><ShieldCheck />文本定位视图 · 以解析文本为准，不提供原文件下载</span>
          <button class="btn ghost sm" type="button" @click="close">关闭</button>
        </footer>
      </aside>
    </Transition>
  </Teleport>
</template>

<style scoped lang="scss">
.citation-mask {
  z-index: 80;
}

.cite-drawer {
  width: min(620px, 96vw);
  z-index: 81;
  outline: none;
  overscroll-behavior: contain;
}

.cite-head {
  padding: 20px 24px 15px;
  padding-bottom: 14px;
  background: #fff;
}

.cite-head-main {
  flex: 1;
  min-width: 0;
}

.drawer-eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 9.5px;
  font-weight: 680;
  letter-spacing: 0.09em;
  color: var(--accent);
  margin-bottom: 5px;

  svg {
    width: 11px;
    height: 11px;
  }
}

.cite-head h2 {
  font-size: 19px;
  font-weight: 700;
  color: var(--ink-strong);
  line-height: 1.45;
  overflow-wrap: anywhere;
  padding-right: 8px;
}

.cite-head-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
  font-size: 11px;
  color: var(--muted);

  .badge {
    font-size: 10px;
    min-height: 21px;
    padding: 2px 8px;
  }
}

.file-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 10.5px;
  font-weight: 600;
  color: var(--muted);
  background: var(--surface-2);
  border: 1px solid var(--line);
  border-radius: 6px;
  padding: 2px 7px;

  svg {
    width: 11px;
    height: 11px;
  }
}

.cite-kb {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 10.5px;
  color: var(--muted);

  svg {
    width: 12px;
    height: 12px;
    color: #a4a8bc;
  }
}

.drawer-close {
  margin-top: -2px;
}

.cite-body {
  background: #fcfcfe;
  padding-top: 17px;
  padding-bottom: 24px;
}

.cite-loading {
  display: flex;
  flex-direction: column;
  gap: 11px;

  .sk-line {
    height: 11px;
  }
  .w25 { width: 25%; }
  .w72 { width: 72%; }
  .sk-line.big {
    height: 18px;
  }
  .sk-facts {
    height: 112px;
    border-radius: 14px;
    margin-top: 4px;
  }
  .sk-quote {
    height: 150px;
    border-radius: 16px;
  }
  .sk-block {
    height: 92px;
    border-radius: 14px;
  }
  .sk-block.short {
    height: 58px;
  }
}

.cite-error {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  text-align: center;
  padding: 42px 18px 30px;

  h3 {
    font-size: 17px;
    font-weight: 680;
    color: var(--ink-strong);
  }
  p {
    font-size: 12.5px;
    line-height: 1.8;
    color: var(--muted);
    max-width: 390px;
  }
  .state-icon {
    width: 55px;
    height: 55px;
    border-radius: 16px;
    display: grid;
    place-items: center;
    margin-bottom: 5px;

    svg {
      width: 25px;
      height: 25px;
    }
    &.warning {
      background: var(--warning-soft);
      color: var(--warning);
    }
    &.danger {
      background: var(--danger-soft);
      color: var(--danger);
    }
  }
  .cite-error-req {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    justify-content: center;
    gap: 6px;
    font-size: 11px;
    color: var(--faint);
  }
  .cite-error-actions {
    display: flex;
    gap: 8px;
    flex-wrap: wrap;
    justify-content: center;
    margin-top: 8px;
  }
  .cite-error-note {
    font-size: 10.5px;
    color: var(--faint);
    margin-top: 8px;
    max-width: 360px;
  }
}

.copy-btn {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 10.5px;
  color: var(--accent);
  padding: 2px 5px;
  border-radius: 5px;

  svg {
    width: 11px;
    height: 11px;
  }
  &:hover {
    background: var(--accent-soft);
  }
}

.cite-history-banner {
  display: flex;
  gap: 10px;
  align-items: flex-start;
  padding: 11px 13px;
  border-radius: 13px;
  background: var(--warning-soft);
  border: 1px solid var(--warning-line);
  color: #8f5c0d;
  margin-bottom: 11px;

  > svg {
    width: 17px;
    height: 17px;
    flex-shrink: 0;
    margin-top: 1px;
  }
  b {
    display: block;
    font-size: 12.5px;
    font-weight: 660;
    margin-bottom: 2px;
  }
  p {
    font-size: 11.5px;
    line-height: 1.72;
  }
}

.cite-notice {
  display: flex;
  align-items: flex-start;
  gap: 7px;
  padding: 9px 11px;
  border-radius: 10px;
  background: var(--accent-soft);
  border: 1px solid #e5e0ff;
  color: #5149a8;
  font-size: 11.5px;
  line-height: 1.65;
  margin-bottom: 12px;

  svg {
    width: 14px;
    height: 14px;
    flex-shrink: 0;
    margin-top: 2px;
  }
}

.cite-facts {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 1px;
  background: var(--line);
  border: 1px solid var(--line);
  border-radius: 14px;
  overflow: hidden;
  margin: 0 0 14px;

  > div {
    background: #fff;
    padding: 9px 12px;
    min-width: 0;
  }
  dt {
    font-size: 10px;
    font-weight: 600;
    letter-spacing: 0.04em;
    color: var(--faint);
    margin-bottom: 2px;
  }
  dd {
    margin: 0;
    font-size: 12.5px;
    font-weight: 570;
    color: var(--ink-strong);
    line-height: 1.55;
    overflow-wrap: anywhere;
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 4px;

    svg {
      width: 12px;
      height: 12px;
      color: var(--faint);
      flex-shrink: 0;
    }
  }
  .fact-sub {
    font-size: 10.5px;
    font-weight: 450;
    color: var(--muted);
  }
}

.cite-quote-card {
  background: #fff;
  border: 1px solid #e5e1f8;
  border-radius: 16px;
  padding: 15px 16px 13px;
  box-shadow: 0 8px 22px rgba(45, 38, 100, 0.06);
  position: relative;
  overflow: hidden;
  margin-bottom: 10px;

  &::before {
    content: '';
    position: absolute;
    left: 0;
    top: 0;
    bottom: 0;
    width: 3px;
    background: linear-gradient(180deg, #8c7bfa, #6556ea);
  }
}

.quote-head {
  display: flex;
  align-items: center;
  gap: 9px;
  margin-bottom: 10px;

  .quote-mark {
    width: 29px;
    height: 29px;
    border-radius: 9px;
    background: var(--accent-soft);
    color: var(--accent);
    display: grid;
    place-items: center;
    flex-shrink: 0;
    svg { width: 14px; height: 14px; }
  }
  > div:nth-child(2) {
    flex: 1;
    min-width: 0;
  }
  b {
    display: block;
    font-size: 11.5px;
    font-weight: 650;
    color: var(--ink-strong);
    line-height: 1.4;
  }
  small {
    display: block;
    font-size: 10px;
    color: var(--muted);
    margin-top: 1px;
    overflow-wrap: anywhere;
  }
  .badge {
    margin-left: auto;
    font-size: 9.5px;
    min-height: 20px;
    padding: 2px 7px;
    flex-shrink: 0;
  }
}

.cite-content {
  font-family: var(--font-serif);
  font-size: 15px;
  line-height: 2.05;
  color: #2e3248;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  letter-spacing: 0.01em;
  padding: 2px 1px 6px;
}

.quote-foot {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: 6px;
  padding-top: 9px;
  border-top: 1px solid var(--line-soft);
  color: var(--faint);
  font-size: 10px;

  span {
    display: inline-flex;
    align-items: center;
    gap: 3px;
    overflow-wrap: anywhere;
  }
  svg {
    width: 11px;
    height: 11px;
  }
}

.cite-truncate-note {
  display: flex;
  gap: 6px;
  align-items: flex-start;
  font-size: 11px;
  line-height: 1.7;
  color: #94600e;
  background: var(--warning-soft);
  border: 1px solid var(--warning-line);
  padding: 8px 10px;
  border-radius: 10px;
  margin: 0 0 13px;

  svg {
    width: 13px;
    height: 13px;
    flex-shrink: 0;
    margin-top: 2px;
  }
}

.cite-context {
  margin-top: 15px;
}

.context-label {
  display: flex;
  align-items: center;
  gap: 7px;
  margin-bottom: 6px;

  span {
    font-size: 10.5px;
    font-weight: 650;
    color: var(--muted);
    letter-spacing: 0.04em;
  }
  i {
    flex: 1;
    height: 1px;
    background: var(--line);
  }
  small {
    font-size: 9.5px;
    color: var(--faint);
  }
}

.context-card {
  padding: 11px 13px;
  border-radius: 12px;
  border: 1px dashed #dcdae9;
  background: rgba(255, 255, 255, 0.68);
  margin-bottom: 8px;

  .context-tag {
    display: inline-flex;
    align-items: center;
    gap: 3px;
    font-size: 10px;
    font-weight: 600;
    color: var(--faint);
    margin-bottom: 4px;

    svg {
      width: 11px;
      height: 11px;
    }
    .flip {
      transform: rotate(180deg);
    }
  }
  p {
    font-size: 12.5px;
    line-height: 1.9;
    color: #6b7188;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
  }
}

.context-empty {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 11px;
  color: var(--faint);

  svg {
    width: 12px;
    height: 12px;
  }
}

.cite-tips {
  margin-top: 16px;
  display: flex;
  flex-direction: column;
  gap: 9px;

  > div {
    display: flex;
    gap: 8px;
    align-items: flex-start;
  }
  .tip-icon {
    width: 26px;
    height: 26px;
    border-radius: 8px;
    background: #fff;
    border: 1px solid var(--line);
    color: var(--muted);
    display: grid;
    place-items: center;
    flex-shrink: 0;

    svg {
      width: 13px;
      height: 13px;
    }
  }
  p {
    font-size: 10.5px;
    line-height: 1.75;
    color: var(--faint);
  }
  b {
    display: block;
    color: var(--muted);
    font-weight: 600;
    font-size: 11px;
    margin-bottom: 1px;
  }
}

.cite-foot {
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  background: #fff;
}

.cite-foot-note {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 10.5px;
  color: var(--muted);
  line-height: 1.5;

  svg {
    width: 13px;
    height: 13px;
    color: var(--success);
    flex-shrink: 0;
  }
}

@media (max-width: 640px) {
  .cite-facts {
    grid-template-columns: 1fr;
  }
  .cite-head {
    padding: 16px 18px 12px;
  }
  .cite-body {
    padding: 14px 18px 20px;
  }
  .cite-foot {
    padding: 11px 18px;
  }
  .quote-head {
    flex-wrap: wrap;
    .badge {
      margin-left: 0;
    }
  }
}
</style>
