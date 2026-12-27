<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { AlertCircle, Clock3, LoaderCircle, RefreshCw, Search, SearchX, UserMinus, UsersRound, X } from 'lucide-vue-next'
import { courseApi, newIdempotencyKey } from '@/api'
import type { MemberSummary, Page } from '@/types'
import { formatDateTime, initials } from '@/utils/format'
import TeacherErrorState from '@/components/teacher/TeacherErrorState.vue'
import TeacherPager from '@/components/teacher/TeacherPager.vue'
import { confirmListMessage, confirmTeacherAction } from '@/composables/useTeacherConfirm'
import {
  teacherErrorHeading,
  teacherErrorInfo,
  teacherErrorText,
  type TeacherErrorInfo,
} from '@/composables/useTeacherRequest'

const props = defineProps<{ courseId: string }>()

const pageSize = 20
const searchInput = ref('')
const keyword = ref('')
const page = ref(1)
const data = ref<Page<MemberSummary> | null>(null)
const loading = ref(true)
const error = ref<TeacherErrorInfo | null>(null)
const actionError = ref<TeacherErrorInfo | null>(null)
const removingId = ref('')
const removeKeys = new Map<string, string>()
let seq = 0
let searchTimer: ReturnType<typeof setTimeout> | null = null

const members = computed(() => data.value?.items ?? [])
const total = computed(() => data.value?.total ?? 0)
const totalPages = computed(() => data.value?.totalPages ?? 0)
const hasKeyword = computed(() => !!keyword.value)

async function load(options: { silent?: boolean } = {}): Promise<void> {
  const targetCourse = props.courseId
  const mine = ++seq
  if (!options.silent) {
    loading.value = true
    error.value = null
  }
  try {
    const res = await courseApi.members(targetCourse, {
      keyword: keyword.value || undefined,
      page: page.value,
      pageSize,
    })
    if (mine !== seq) return
    // If the current page became empty (e.g. last row removed), fall back to the last real page.
    if (page.value > 1 && res.items.length === 0 && res.totalPages > 0 && page.value > res.totalPages) {
      page.value = Math.max(1, res.totalPages)
      await load()
      return
    }
    data.value = res
    error.value = null
  } catch (e) {
    if (mine !== seq) return
    error.value = teacherErrorInfo(e, '学生名单加载失败，请稍后重试。')
  } finally {
    if (mine === seq) loading.value = false
  }
}

watch(
  () => props.courseId,
  () => {
    searchInput.value = ''
    keyword.value = ''
    page.value = 1
    data.value = null
    error.value = null
    actionError.value = null
    removingId.value = ''
    removeKeys.clear()
    if (searchTimer) {
      clearTimeout(searchTimer)
      searchTimer = null
    }
    void load()
  },
  { immediate: true },
)

watch(searchInput, (value) => {
  if (searchTimer) clearTimeout(searchTimer)
  searchTimer = setTimeout(() => {
    searchTimer = null
    const next = value.trim()
    if (next === keyword.value && page.value === 1) return
    keyword.value = next
    page.value = 1
    void load()
  }, 340)
})

function applySearch(): void {
  if (searchTimer) {
    clearTimeout(searchTimer)
    searchTimer = null
  }
  const next = searchInput.value.trim()
  if (next === keyword.value && page.value === 1) {
    void load()
    return
  }
  keyword.value = next
  page.value = 1
  void load()
}

function clearSearch(): void {
  if (searchTimer) {
    clearTimeout(searchTimer)
    searchTimer = null
  }
  searchInput.value = ''
  keyword.value = ''
  page.value = 1
  void load()
}

function onPageChange(nextPage: number): void {
  if (loading.value || nextPage === page.value) return
  page.value = nextPage
  void load()
}

function refresh(): void {
  if (loading.value) return
  void load()
}

async function removeMember(member: MemberSummary): Promise<void> {
  if (removingId.value || loading.value) return
  const ok = await confirmTeacherAction({
    title: `移除学生「${member.displayName}」？`,
    message: confirmListMessage(
      '移除后，该学生将立即失去本课程访问权限：',
      [
        '下一次请求即被拒绝，无法再查看课程资料、检索、问答或历史会话；',
        '该学生进行中的回答会被停止；',
        '移除不影响其账号与其他课程；如需重新加入，须重新输入当前邀请码。',
      ],
      '请确认该学生确实不再需要访问本课程。',
    ),
    confirmText: '移除学生',
    danger: true,
  })
  if (!ok) return
  actionError.value = null
  removingId.value = member.userId
  let key = removeKeys.get(member.userId)
  if (!key) {
    key = newIdempotencyKey()
    removeKeys.set(member.userId, key)
  }
  try {
    await courseApi.removeMember(props.courseId, member.userId, key)
    removeKeys.delete(member.userId)
    ElMessage.success('已移除，下一次请求即失效')
    if (page.value > 1 && members.value.length === 1) page.value -= 1
    await load()
  } catch (e) {
    const info = teacherErrorInfo(e, '移除学生没有成功，请稍后重试。')
    if (info.status > 0) removeKeys.delete(member.userId)
    if (info.code === 'COURSE_MEMBER_NOT_FOUND' || info.status === 404) {
      actionError.value = {
        ...info,
        code: info.code === 'COURSE_MEMBER_NOT_FOUND' ? info.code : 'COURSE_MEMBER_NOT_FOUND',
        message: info.message || '该学生可能已被移除，列表已刷新。',
      }
      await load()
    } else {
      actionError.value = info
    }
  } finally {
    removingId.value = ''
  }
}

onBeforeUnmount(() => {
  if (searchTimer) clearTimeout(searchTimer)
})
</script>

<template>
  <section class="roster-section">
    <div class="roster-head">
      <div>
        <div class="roster-title-row">
          <h3>学生名单</h3>
          <span v-if="data" class="count-chip" role="status">{{ total }} 人</span>
          <span v-if="hasKeyword" class="badge tone-violet">搜索：{{ keyword }}</span>
        </div>
        <p class="roster-sub">仅列出当前有效学生，按加入时间排序。移除后，该学生下一次请求即失去课程访问权限。</p>
      </div>
      <div class="roster-tools">
        <div class="input-wrap roster-search">
          <Search />
          <input
            v-model="searchInput"
            class="input input-sm"
            type="search"
            placeholder="搜索显示名或用户名…"
            aria-label="搜索学生显示名或用户名"
            maxlength="100"
            @keyup.enter="applySearch"
          />
          <span class="input-suffix">
            <button v-if="searchInput" type="button" class="search-clear" aria-label="清空搜索" @click="clearSearch"><X /></button>
          </span>
        </div>
        <button type="button" class="btn outline sm" :disabled="loading" @click="refresh">
          <RefreshCw :class="{ spin: loading }" />刷新
        </button>
      </div>
    </div>

    <div v-if="actionError" class="form-error roster-action-error" role="alert">
      <AlertCircle />
      <div class="grow">
        <b>{{ teacherErrorHeading(actionError, '移除学生没有成功') }}</b>
        <p>{{ teacherErrorText(actionError) }}</p>
        <span v-if="actionError.requestId" class="req-line">
          <span class="faint">请求号</span><span class="mono request-id">{{ actionError.requestId }}</span>
        </span>
      </div>
      <button type="button" class="icon-btn" aria-label="关闭错误提示" @click="actionError = null"><X /></button>
    </div>

    <div v-if="loading && !data" class="roster-list card" aria-label="正在加载学生名单">
      <div v-for="i in 3" :key="i" class="roster-row skeleton-row">
        <div class="skeleton" style="width: 38px; height: 38px; border-radius: 12px"></div>
        <div class="grow">
          <div class="skeleton" style="height: 14px; width: 30%"></div>
          <div class="skeleton" style="height: 10px; width: 42%; margin-top: 7px"></div>
        </div>
        <div class="skeleton" style="height: 28px; width: 56px; border-radius: 9px"></div>
      </div>
    </div>

    <TeacherErrorState
      v-else-if="error"
      compact
      title="学生名单加载失败"
      :message="teacherErrorText(error)"
      :code="error.code"
      :request-id="error.requestId"
      tone="error"
    >
      <button type="button" class="btn primary sm" @click="load()"><RefreshCw />重新加载</button>
      <button v-if="hasKeyword" type="button" class="btn outline sm" @click="clearSearch">清空搜索</button>
    </TeacherErrorState>

    <div v-else-if="!members.length" class="empty-state card roster-empty">
      <div class="empty-icon"><SearchX v-if="hasKeyword" /><UsersRound v-else /></div>
      <h3>{{ hasKeyword ? '没有找到匹配的学生' : '还没有学生加入课程' }}</h3>
      <p v-if="hasKeyword">没有显示名或用户名包含“{{ keyword }}”的有效学生。请尝试其他关键词，或清空搜索查看全部学生。</p>
      <p v-else>把上方邀请码发给学生，学生登录后输入邀请码即可加入；加入后会出现在这里。</p>
      <div class="empty-actions">
        <button v-if="hasKeyword" type="button" class="btn outline" @click="clearSearch"><X />清空搜索</button>
      </div>
    </div>

    <template v-else>
      <div class="roster-list card" :class="{ 'is-loading': loading }" :aria-busy="loading">
        <div v-for="member in members" :key="member.userId" class="roster-row">
          <span class="student-avatar" aria-hidden="true">{{ initials(member.displayName) }}</span>
          <div class="roster-main">
            <div class="roster-name-row">
              <b :title="member.displayName">{{ member.displayName }}</b>
              <span class="username mono" :title="member.username">@{{ member.username }}</span>
            </div>
            <div class="roster-meta">
              <span><Clock3 />{{ formatDateTime(member.joinedAt) }} 加入</span>
            </div>
          </div>
          <button
            type="button"
            class="btn ghost sm remove-btn"
            :disabled="!!removingId || loading"
            :aria-label="`移除学生 ${member.displayName}`"
            @click="removeMember(member)"
          >
            <LoaderCircle v-if="removingId === member.userId" class="spin" />
            <UserMinus v-else />
            {{ removingId === member.userId ? '移除中…' : '移除' }}
          </button>
        </div>
      </div>
      <TeacherPager
        :page="page"
        :page-size="pageSize"
        :total="total"
        :total-pages="totalPages"
        :disabled="loading"
        @change="onPageChange"
      />
    </template>
  </section>
</template>

<style scoped lang="scss">
.roster-section {
  margin-top: 4px;
}
.roster-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
  margin-bottom: 12px;
  h3 { font-size: 17px; font-weight: 690; color: var(--ink-strong); }
}
.roster-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.count-chip {
  font-size: 11px;
  font-weight: 650;
  color: var(--accent-strong);
  background: var(--accent-soft);
  border: 1px solid var(--accent-line);
  border-radius: 999px;
  padding: 2px 8px;
  font-variant-numeric: tabular-nums;
}
.roster-sub {
  margin-top: 4px;
  max-width: 640px;
  color: var(--muted);
  font-size: 12.5px;
  line-height: 1.7;
}
.roster-tools {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.roster-search {
  width: 250px;
  > input { padding-right: 32px; }
}
.search-clear {
  width: 24px;
  height: 24px;
  border-radius: 7px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: var(--muted);
  svg { width: 13px; height: 13px; }
  &:hover { background: var(--surface-3); color: var(--ink-strong); }
}
.roster-action-error {
  margin-bottom: 12px;
  align-items: flex-start;
  > svg { flex-shrink: 0; margin-top: 2px; }
  b { display: block; font-size: 12.5px; }
  p { font-size: 12px; line-height: 1.65; margin-top: 1px; }
  .req-line { display: inline-flex; align-items: center; gap: 4px; font-size: 10.5px; margin-top: 5px; }
}
.roster-list {
  overflow: hidden;
  transition: opacity 0.18s var(--ease);
  &.is-loading { opacity: 0.58; }
}
.roster-row {
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 12px 16px;
  border-bottom: 1px solid var(--line-soft);
  transition: background 0.15s var(--ease);
  &:last-child { border-bottom: 0; }
  &:hover { background: #fcfcff; }
}
.student-avatar {
  width: 38px;
  height: 38px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  color: var(--accent-strong);
  background: linear-gradient(140deg, #f1efff, #e7e2ff);
  border: 1px solid #e0dbfb;
  font-size: 14.5px;
  font-weight: 700;
}
.roster-main {
  flex: 1;
  min-width: 0;
}
.roster-name-row {
  display: flex;
  align-items: baseline;
  gap: 7px;
  flex-wrap: wrap;
  b {
    font-size: 13.5px;
    font-weight: 650;
    color: var(--ink-strong);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    max-width: 100%;
  }
}
.username {
  font-size: 11.5px;
  color: var(--muted);
  overflow-wrap: anywhere;
}
.roster-meta {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin-top: 3px;
  font-size: 11px;
  color: var(--faint);
  span { display: inline-flex; align-items: center; gap: 4px; }
  svg { width: 11.5px; height: 11.5px; }
}
.remove-btn {
  flex-shrink: 0;
  color: var(--muted);
  &:hover:not(:disabled) { color: var(--danger); background: var(--danger-soft); }
}
.skeleton-row:hover { background: var(--surface); }
.roster-empty {
  padding: 38px 24px;
}
@media (max-width: 700px) {
  .roster-search { width: 100%; }
  .roster-tools { width: 100%; }
  .roster-search { flex: 1; min-width: 180px; }
}
</style>
