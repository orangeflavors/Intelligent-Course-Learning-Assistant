<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ArrowRight,
  ArrowUpRight,
  BookOpen,
  CalendarDays,
  ChevronRight,
  Clock3,
  FileCode,
  FileText,
  FolderOpen,
  GraduationCap,
  LayoutDashboard,
  ListChecks,
  MessagesSquare,
  Presentation,
  RefreshCw,
  ScrollText,
  Search,
  Sparkles,
  TriangleAlert,
  Users,
} from 'lucide-vue-next'
import { ApiError, errorMessage, kbApi, materialApi, qaApi } from '@/api'
import { useCoursesStore } from '@/stores/courses'
import type { CourseSummary, KnowledgeBase, MaterialSummary, QaSessionListItem } from '@/types'
import { fileTypeLabel, formatDate, formatDateTime, materialStatusMeta, memberRoleLabel, timeAgo } from '@/utils/format'
import CourseIcon from '@/components/CourseIcon.vue'

const route = useRoute()
const router = useRouter()
const courses = useCoursesStore()

const courseId = computed(() => String(route.params.courseId || ''))
const loading = ref(true)
const error = ref('')
const disabled = ref(false)
const course = ref<CourseSummary | null>(null)
const kbs = ref<KnowledgeBase[]>([])
const materials = ref<MaterialSummary[]>([])
const sessions = ref<QaSessionListItem[]>([])
const selectedKb = ref('all')
const keyword = ref('')

const isTeacher = computed(() => course.value?.memberRole === 'TEACHER')
const publishedCount = computed(() => materials.value.filter((m) => m.status === 'PUBLISHED').length)
const draftCount = computed(() => materials.value.filter((m) => m.status === 'UNPUBLISHED' || m.status === 'WITHDRAWN').length)
const filteredMaterials = computed(() => {
  const q = keyword.value.trim().toLowerCase()
  return materials.value.filter((m) => {
    if (selectedKb.value !== 'all' && m.kbId !== selectedKb.value) return false
    if (q && !m.title.toLowerCase().includes(q) && !(m.kbName || '').toLowerCase().includes(q)) return false
    return true
  })
})
const selectedKbName = computed(() => {
  if (selectedKb.value === 'all') return '全部资料'
  return kbs.value.find((k) => k.id === selectedKb.value)?.name || '全部资料'
})

onMounted(() => load())
function reload() {
  return load(true)
}

async function load(force = false) {
  loading.value = true
  error.value = ''
  disabled.value = false
  try {
    const c = await courses.fetchCourse(courseId.value, force)
    course.value = c
    if (c.status === 'DISABLED') {
      disabled.value = true
      return
    }
    const [kbList, materialPage] = await Promise.all([
      kbApi.list(courseId.value),
      materialApi.list(courseId.value, { page: 1, pageSize: 100 }),
    ])
    kbs.value = kbList
    materials.value = materialPage.items
    if (selectedKb.value !== 'all' && !kbList.some((k) => k.id === selectedKb.value)) selectedKb.value = 'all'
    try {
      const sessionPage = await qaApi.listSessions(courseId.value, { limit: 4 })
      sessions.value = sessionPage.items
    } catch {
      sessions.value = []
    }
  } catch (err) {
    const apiErr = err instanceof ApiError ? err : null
    if (apiErr?.code === 'COURSE_DISABLED') {
      disabled.value = true
      if (!course.value) course.value = courses.findCourse(courseId.value) || null
    } else if (apiErr?.status === 404 || apiErr?.status === 403) {
      error.value = '课程不存在，或你没有访问这门课程的权限。'
    } else {
      error.value = errorMessage(err, '课程信息加载失败，请稍后重试。')
    }
  } finally {
    loading.value = false
  }
}

function fileIcon(type: string) {
  if (type === 'PPTX') return Presentation
  if (type === 'TXT' || type === 'MARKDOWN') return FileCode
  return FileText
}
function fileTone(type: string) {
  if (type === 'PDF') return 'rose'
  if (type === 'DOCX') return 'blue'
  if (type === 'PPTX') return 'orange'
  if (type === 'MARKDOWN') return 'violet'
  return 'teal'
}
function goQa(sessionId?: string) {
  router.push(sessionId ? `/courses/${courseId.value}/qa/${sessionId}` : `/courses/${courseId.value}/qa`)
}
function openMaterial(m: MaterialSummary) {
  if (isTeacher.value) {
    if (m.draftVersion?.id) router.push(`/teacher/versions/${m.draftVersion.id}/preview`)
    else router.push(`/teacher/courses/${courseId.value}/materials`)
  } else {
    router.push(`/courses/${courseId.value}/search`)
  }
}
function materialStatus(m: MaterialSummary) {
  if (isTeacher.value) return materialStatusMeta[m.status] || { label: m.status, tone: 'neutral' }
  return { label: '已发布', tone: 'success' }
}
function materialHint(m: MaterialSummary) {
  if (!isTeacher.value) return `生效版本 v${m.effectiveVersion?.versionNo ?? 1}`
  if (m.effectiveVersion) return `生效版本 v${m.effectiveVersion.versionNo}`
  if (m.draftVersion) return `草稿版本 v${m.draftVersion.versionNo}`
  return '暂无生效版本'
}
</script>

<template>
  <div class="page-shell course-home">
    <!-- loading -->
    <template v-if="loading">
      <div class="home-hero skeleton-hero">
        <div class="skeleton sk-ico"></div>
        <div class="sk-copy">
          <div class="skeleton sk-line w30"></div>
          <div class="skeleton sk-line w55 big"></div>
          <div class="skeleton sk-line w72"></div>
          <div class="skeleton sk-line w42"></div>
        </div>
      </div>
      <div class="home-layout mt-4">
        <div class="stack">
          <div v-for="i in 3" :key="i" class="card card-pad skeleton-row"><div class="skeleton sk-line w65"></div><div class="skeleton sk-line w90"></div></div>
        </div>
        <div class="skeleton side-sk"></div>
      </div>
    </template>

    <template v-else-if="error">
      <div class="card unavailable-card">
        <div class="unavailable-icon"><TriangleAlert /></div>
        <span class="eyebrow">COURSE UNAVAILABLE</span>
        <h1>无法打开这门课程</h1>
        <p>{{ error }}</p>
        <div class="row-wrap center-row">
          <button class="btn primary" type="button" @click="reload"><RefreshCw />重试</button>
          <RouterLink class="btn outline" to="/courses"><ArrowRight class="flip" />返回我的课程</RouterLink>
        </div>
      </div>
    </template>

    <template v-else-if="disabled">
      <div class="card disabled-card">
        <div class="disabled-badge"><span class="badge tone-warning lg"><i class="dot"></i>课程已停用</span></div>
        <CourseIcon :name="course?.name" size="xl" />
        <span class="eyebrow">COURSE DISABLED</span>
        <h1>{{ course?.name || '课程' }} 暂时不可用</h1>
        <p v-if="course?.memberRole === 'TEACHER'">管理员已停用该课程。停用期间课程资料、检索、问答与教学管理均不可访问，原活动回答不会继续生成。</p>
        <p v-else>管理员已停用该课程。停用期间你无法查看资料、检索或提问；课程恢复后，原成员可重新访问。若你已被移除，请联系任课教师。</p>
        <div class="disabled-note">
          <TriangleAlert />
          <span>课程恢复后，已完成的会话可以重新查看；停用期间暂停的生成不会自动恢复。若你已不在课程成员中，请联系任课教师。</span>
        </div>
        <div class="row-wrap center-row">
          <RouterLink class="btn primary" to="/courses"><ArrowRight class="flip" />返回我的课程</RouterLink>
        </div>
      </div>
    </template>

    <template v-else-if="course">
      <section class="home-hero">
        <div class="hero-pattern" aria-hidden="true"></div>
        <div class="hero-top">
          <CourseIcon :name="course.name" size="xl" />
          <div class="hero-title-block">
            <div class="hero-badges">
              <span class="badge tone-violet">{{ memberRoleLabel[course.memberRole] }}</span>
              <span class="badge" :class="course.status === 'ACTIVE' ? 'tone-success' : 'tone-warning'"><i class="dot"></i>{{ course.status === 'ACTIVE' ? '课程进行中' : '课程已停用' }}</span>
              <span class="badge tone-neutral"><CalendarDays />{{ formatDate(course.createdAt) }} 创建</span>
            </div>
            <h1>{{ course.name }}</h1>
            <p class="hero-desc">{{ course.description || '这门课程还没有填写简介。' }}</p>
          </div>
        </div>
        <div class="hero-bottom">
          <div class="hero-teacher">
            <span class="teacher-avatar">{{ course.teacher?.displayName?.slice(0, 1) || '师' }}</span>
            <div>
              <b>{{ course.teacher?.displayName || '授课教师' }}</b>
              <small>授课教师{{ course.memberRole === 'TEACHER' ? ' · 也是本课程创建者' : '' }}</small>
            </div>
          </div>
          <div class="hero-actions">
            <button class="btn primary" type="button" @click="goQa()"><MessagesSquare />智能问答</button>
            <RouterLink class="btn outline" :to="`/courses/${courseId}/search`"><Search />知识检索</RouterLink>
            <RouterLink v-if="isTeacher" class="btn soft" :to="`/teacher/courses/${courseId}/materials`"><LayoutDashboard />教学管理</RouterLink>
          </div>
        </div>
      </section>

      <div class="home-stats">
        <div class="mini-stat">
          <span class="mini-ico tone-violet"><BookOpen /></span>
          <div><b>{{ publishedCount }}</b><small>已发布资料</small></div>
        </div>
        <div class="mini-stat">
          <span class="mini-ico tone-blue"><FolderOpen /></span>
          <div><b>{{ kbs.length }}</b><small>知识库</small></div>
        </div>
        <div class="mini-stat">
          <span class="mini-ico tone-teal"><Users /></span>
          <div>
            <b>{{ isTeacher ? (course.memberCount ?? '—') : (course.memberCount ?? '—') }}</b>
            <small>{{ isTeacher ? '课程学生' : '课程成员' }}</small>
          </div>
        </div>
        <div class="mini-stat">
          <span class="mini-ico tone-orange"><Clock3 /></span>
          <div><b class="stat-date">{{ formatDate(course.updatedAt) }}</b><small>最近更新</small></div>
        </div>
        <div v-if="isTeacher" class="mini-stat clickable" role="link" tabindex="0" @click="router.push(`/teacher/courses/${courseId}/materials`)" @keydown.enter="router.push(`/teacher/courses/${courseId}/materials`)">
          <span class="mini-ico tone-rose"><LayoutDashboard /></span>
          <div><b class="stat-link">进入教学管理 <ArrowUpRight /></b><small>{{ draftCount }} 份未发布/已撤回</small></div>
        </div>
      </div>

      <div class="home-layout">
        <div class="home-main">
          <div class="section-head">
            <div>
              <h2><BookOpen />{{ isTeacher ? '资料目录' : '已发布资料' }}</h2>
              <p class="section-sub">{{ isTeacher ? '这里展示全部未删除资料；学生只能看到已发布生效版本。' : '仅展示当前已发布并生效的资料，点击进入检索，或围绕课程资料提问。' }}</p>
            </div>
            <RouterLink v-if="isTeacher" class="btn outline sm" :to="`/teacher/courses/${courseId}/materials`"><LayoutDashboard />管理资料<ArrowUpRight /></RouterLink>
          </div>

          <div v-if="materials.length" class="material-toolbar">
            <div class="kb-chip-row">
              <button type="button" class="chip" :class="{ active: selectedKb === 'all' }" @click="selectedKb = 'all'">
                全部 <span class="chip-count">{{ materials.length }}</span>
              </button>
              <button v-for="kb in kbs" :key="kb.id" type="button" class="chip" :class="{ active: selectedKb === kb.id }" @click="selectedKb = kb.id">
                {{ kb.name }} <span class="chip-count">{{ isTeacher ? kb.materialCount : kb.publishedMaterialCount }}</span>
              </button>
            </div>
            <div class="input-wrap material-search">
              <Search />
              <input v-model="keyword" class="input input-sm" type="search" placeholder="筛选资料标题…" aria-label="筛选资料标题" />
            </div>
          </div>

          <div v-if="!materials.length" class="card empty-state material-empty">
            <div class="empty-icon"><BookOpen /></div>
            <template v-if="isTeacher">
              <h3>还没有上传任何资料</h3>
              <p>先创建知识库，再上传 PDF / Word / PPT / TXT / Markdown 讲义。解析完成后预览并确认发布，学生才能检索到。</p>
              <div class="empty-actions">
                <RouterLink class="btn primary" :to="`/teacher/courses/${courseId}/materials`"><LayoutDashboard />前往教学管理</RouterLink>
              </div>
            </template>
            <template v-else>
              <h3>老师还没有发布课程资料</h3>
              <p>资料发布后会出现在这里，并可用于知识检索与智能问答。你可以先查看课程信息，稍后再来。</p>
              <div class="empty-actions"><button class="btn outline" type="button" @click="reload"><RefreshCw />刷新看看</button></div>
            </template>
          </div>

          <div v-else-if="!filteredMaterials.length" class="card empty-state material-empty compact">
            <div class="empty-icon"><Search /></div>
            <h3>没有符合条件的资料</h3>
            <p>尝试更换关键词，或切换到“全部”知识库。</p>
            <div class="empty-actions"><button class="btn outline sm" type="button" @click="keyword = ''; selectedKb = 'all'">清除筛选</button></div>
          </div>

          <div v-else class="material-list">
            <article v-for="m in filteredMaterials" :key="m.id" class="material-card" :class="{ clickable: isTeacher }" @click="isTeacher && openMaterial(m)">
              <span class="file-tile" :class="`tone-${fileTone(m.fileType)}`">
                <component :is="fileIcon(m.fileType)" />
                <small>{{ m.fileType === 'MARKDOWN' ? 'MD' : m.fileType }}</small>
              </span>
              <div class="material-body">
                <div class="material-title-row">
                  <h3>{{ m.title }}</h3>
                  <span class="badge" :class="`tone-${materialStatus(m).tone}`"><i class="dot"></i>{{ materialStatus(m).label }}</span>
                </div>
                <div class="material-meta">
                  <span><FolderOpen />{{ m.kbName || '未分类' }}</span>
                  <i></i>
                  <span>{{ materialHint(m) }}</span>
                  <i></i>
                  <span>{{ fileTypeLabel[m.fileType] || m.fileType }}</span>
                  <i></i>
                  <span><Clock3 />{{ formatDateTime(m.updatedAt) }} 更新</span>
                </div>
                <div v-if="isTeacher && m.draftVersion" class="draft-hint">
                  <span class="badge" :class="`tone-${m.draftVersion.status === 'FAILED' ? 'danger' : m.draftVersion.status === 'PENDING_PUBLISH' ? 'warning' : 'info'}`">
                    {{ m.draftVersion.status === 'PENDING_PUBLISH' ? '待发布' : m.draftVersion.status === 'FAILED' ? '处理失败' : '处理中' }} · v{{ m.draftVersion.versionNo }}
                  </span>
                  <span v-if="m.draftVersion.status === 'PENDING_PUBLISH'">解析完成，预览并确认警告后即可发布。</span>
                  <span v-else-if="m.draftVersion.status === 'FAILED'">不影响当前生效版本；可前往任务页查看或重试。</span>
                  <span v-else>正在解析与建索引，稍后刷新查看。</span>
                </div>
              </div>
              <div class="material-action">
                <button v-if="isTeacher" class="btn ghost sm" type="button" @click.stop="openMaterial(m)">
                  {{ m.draftVersion ? '查看草稿' : '管理资料' }}<ChevronRight />
                </button>
                <template v-else>
                  <RouterLink class="btn soft sm" :to="`/courses/${courseId}/qa`" @click.stop><MessagesSquare />去提问</RouterLink>
                </template>
              </div>
            </article>
          </div>

          <div v-if="materials.length && !isTeacher" class="material-footnote">
            <Sparkles />
            <span>检索与问答只会使用当前生效版本；教师发布修订版后，新问题会自动使用新版，旧回答仍保留当时引用的版本。</span>
          </div>
        </div>

        <aside class="home-side">
          <section class="side-card quick-card">
            <div class="side-card-head">
              <h3><Sparkles />开始学习</h3>
              <span class="badge tone-violet">P0 学习闭环</span>
            </div>
            <button class="quick-action primary-soft" type="button" @click="goQa()">
              <span class="quick-ico"><MessagesSquare /></span>
              <div><b>基于资料提问</b><small>固定知识库范围，逐条引用并核验</small></div>
              <ArrowRight />
            </button>
            <RouterLink class="quick-action" :to="`/courses/${courseId}/search`">
              <span class="quick-ico blue"><Search /></span>
              <div><b>检索原文片段</b><small>关键词 + 语义双路检索，可核对来源</small></div>
              <ArrowRight />
            </RouterLink>
            <RouterLink v-if="isTeacher" class="quick-action" :to="`/teacher/courses/${courseId}/materials`">
              <span class="quick-ico orange"><LayoutDashboard /></span>
              <div><b>教学管理</b><small>知识库、资料上传、发布与成员邀请</small></div>
              <ArrowRight />
            </RouterLink>
          </section>

          <section class="side-card sessions-card">
            <div class="side-card-head">
              <h3><MessagesSquare />我的最近会话</h3>
              <RouterLink class="link-btn" :to="`/courses/${courseId}/qa`">全部<ArrowRight /></RouterLink>
            </div>
            <div v-if="sessions.length" class="session-list">
              <button v-for="s in sessions" :key="s.id" class="session-row" type="button" @click="goQa(s.id)">
                <span class="session-mark"><MessagesSquare /></span>
                <div>
                  <b>{{ s.title }}</b>
                  <small>{{ s.lastTurn?.question || '还没有提问' }} · {{ timeAgo(s.updatedAt) }}</small>
                </div>
                <ChevronRight />
              </button>
            </div>
            <div v-else class="side-empty">
              <p>还没有属于你的会话。</p>
              <button class="btn soft sm" type="button" @click="goQa()"><Sparkles />发起第一次提问</button>
            </div>
          </section>

          <section v-if="isTeacher" class="side-card teacher-links">
            <div class="side-card-head"><h3><LayoutDashboard />课程工作台</h3></div>
            <RouterLink :to="`/teacher/courses/${courseId}/materials`" class="side-link"><FolderOpen /><span><b>教学管理</b><small>知识库、资料与成员邀请</small></span><ChevronRight /></RouterLink>
            <RouterLink :to="`/teacher/courses/${courseId}/tasks`" class="side-link"><ListChecks /><span><b>入库任务</b><small>解析进度、失败原因与重试</small></span><ChevronRight /></RouterLink>
            <RouterLink :to="`/teacher/courses/${courseId}/audit`" class="side-link"><ScrollText /><span><b>课程审计</b><small>仅本课元数据，不含正文</small></span><ChevronRight /></RouterLink>
          </section>

          <section class="side-card course-info-card">
            <div class="side-card-head"><h3><GraduationCap />课程信息</h3></div>
            <dl class="info-list">
              <div><dt>授课教师</dt><dd>{{ course.teacher?.displayName }}</dd></div>
              <div><dt>我的身份</dt><dd>{{ memberRoleLabel[course.memberRole] }}</dd></div>
              <div><dt>加入/创建时间</dt><dd>{{ formatDateTime(course.joinedAt || course.createdAt) }}</dd></div>
              <div><dt>课程状态</dt><dd><span class="badge" :class="course.status === 'ACTIVE' ? 'tone-success' : 'tone-warning'"><i class="dot"></i>{{ course.status === 'ACTIVE' ? '正常开放' : '已停用' }}</span></dd></div>
              <div><dt>最近更新</dt><dd>{{ formatDateTime(course.updatedAt) }}</dd></div>
            </dl>
            <div class="info-note"><TriangleAlert />课程资料与回答仅用于课程学习；重要结论请核对引用原文。</div>
          </section>
        </aside>
      </div>
    </template>
  </div>
</template>

<style scoped lang="scss">
.course-home { padding-top: 28px; }
.flip { transform: rotate(180deg); }
.center-row { justify-content: center; }

.home-hero {
  position: relative;
  border-radius: 26px;
  border: 1px solid #e8e5fa;
  background:
    radial-gradient(ellipse 54% 120% at 92% -20%, #e8e2ff 0%, rgba(235, 231, 255, 0.35) 54%, rgba(255, 255, 255, 0) 78%),
    linear-gradient(140deg, #fbfaff 0%, #f7f5ff 54%, #fdfcff 100%);
  padding: 30px 32px 23px;
  overflow: hidden;
  margin-bottom: 16px;
}
.hero-pattern {
  position: absolute;
  right: 0;
  top: 0;
  width: 340px;
  height: 100%;
  background-image: radial-gradient(#dcd6fb 1px, transparent 1px);
  background-size: 17px 17px;
  opacity: 0.45;
  mask-image: linear-gradient(100deg, transparent 10%, #000 90%);
  pointer-events: none;
}
.hero-top { position: relative; display: flex; align-items: flex-start; gap: 17px; }
.hero-title-block { min-width: 0; flex: 1; }
.hero-badges { display: flex; flex-wrap: wrap; gap: 5px; margin-bottom: 9px; }
.hero-title-block h1 {
  font-size: clamp(25px, 2.5vw, 34px);
  font-weight: 730;
  letter-spacing: -0.03em;
  line-height: 1.28;
  color: var(--ink-strong);
}
.hero-desc { color: var(--muted); font-size: 13.5px; line-height: 1.85; margin-top: 8px; max-width: 720px; }
.hero-bottom {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-top: 20px;
  padding-top: 16px;
  border-top: 1px solid rgba(224, 220, 248, 0.8);
}
.hero-teacher {
  display: flex;
  align-items: center;
  gap: 9px;
  .teacher-avatar { width: 33px; height: 33px; border-radius: 10px; background: #fff; border: 1px solid #e5e1f8; color: var(--accent-strong); display: grid; place-items: center; font-size: 13px; font-weight: 700; box-shadow: var(--shadow-xs); }
  b { display: block; font-size: 12.5px; font-weight: 650; color: var(--ink-strong); line-height: 1.4; }
  small { display: block; font-size: 10.5px; color: var(--muted); margin-top: 1px; }
}
.hero-actions { display: flex; flex-wrap: wrap; gap: 8px; }

.home-stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 26px;
}
.mini-stat {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 11px 13px;
  border: 1px solid var(--line);
  background: var(--surface);
  border-radius: 14px;
  box-shadow: var(--shadow-xs);
  min-width: 0;
  .mini-ico { width: 34px; height: 34px; border-radius: 10px; display: grid; place-items: center; flex-shrink: 0; svg { width: 17px; height: 17px; } }
  .tone-violet { color: var(--tone-violet); background: var(--tone-violet-bg); }
  .tone-blue { color: var(--tone-blue); background: var(--tone-blue-bg); }
  .tone-teal { color: var(--tone-teal); background: var(--tone-teal-bg); }
  .tone-orange { color: var(--tone-orange); background: var(--tone-orange-bg); }
  .tone-rose { color: var(--tone-rose); background: var(--tone-rose-bg); }
  b { display: block; font-size: 18px; font-weight: 700; color: var(--ink-strong); line-height: 1.25; letter-spacing: -0.02em; }
  small { display: block; font-size: 10.5px; color: var(--muted); margin-top: 1px; white-space: nowrap; }
  .stat-date { font-size: 14px; letter-spacing: -0.01em; }
  .stat-link { display: flex; align-items: center; gap: 3px; font-size: 12.5px; svg { width: 13px; height: 13px; } }
  &.clickable { cursor: pointer; transition: border-color 0.16s var(--ease), box-shadow 0.16s var(--ease); &:hover { border-color: var(--accent-line); box-shadow: var(--shadow-sm); } }
  &:last-child:nth-child(4) { grid-column: auto; }
}

.home-layout { display: grid; grid-template-columns: minmax(0, 1fr) 310px; gap: 22px; align-items: start; }
.home-main { min-width: 0; }

.material-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}
.kb-chip-row { display: flex; flex-wrap: wrap; gap: 6px; }
.chip-count { font-size: 10px; font-weight: 650; background: rgba(101, 86, 234, 0.09); color: var(--accent-strong); border-radius: 5px; padding: 0 5px; line-height: 1.6; }
.chip:not(.active) .chip-count { color: var(--muted); background: var(--surface-2); }
.material-search { width: 190px; flex-shrink: 0; > svg { width: 14px; height: 14px; left: 10px; } > input { padding-left: 31px; } }

.material-list { display: flex; flex-direction: column; gap: 9px; }
.material-card {
  display: flex;
  align-items: center;
  gap: 13px;
  padding: 13px 14px;
  border-radius: 16px;
  border: 1px solid var(--line);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
  transition: border-color 0.17s var(--ease), box-shadow 0.17s var(--ease), transform 0.17s var(--ease);
  &.clickable { cursor: pointer; }
  &.clickable:hover { border-color: var(--accent-line); box-shadow: var(--shadow-sm); transform: translateY(-1px); }
}
.file-tile {
  width: 47px;
  height: 53px;
  border-radius: 11px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 1px;
  flex-shrink: 0;
  border: 1px solid transparent;
  svg { width: 20px; height: 20px; }
  small { font-size: 8px; font-weight: 750; letter-spacing: 0.04em; }
  &.tone-rose { color: #cf526a; background: #fff1f4; border-color: #f9dfe4; }
  &.tone-blue { color: #3d72d8; background: #eff4ff; border-color: #dce8ff; }
  &.tone-orange { color: #cc7d23; background: #fff6eb; border-color: #f8e7d1; }
  &.tone-violet { color: var(--accent-strong); background: var(--accent-soft); border-color: #e0dcff; }
  &.tone-teal { color: #0c8f80; background: #eaf9f6; border-color: #d1f1eb; }
}
.material-body { flex: 1; min-width: 0; }
.material-title-row { display: flex; align-items: center; flex-wrap: wrap; gap: 7px; h3 { font-size: 14px; font-weight: 650; color: var(--ink-strong); line-height: 1.5; overflow-wrap: anywhere; } }
.material-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px 7px;
  margin-top: 4px;
  color: var(--muted);
  font-size: 11px;
  span { display: inline-flex; align-items: center; gap: 3px; }
  svg { width: 11px; height: 11px; color: #a7abbf; }
  i { width: 1px; height: 9px; background: var(--line); }
}
.draft-hint {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 7px;
  font-size: 10.5px;
  color: var(--muted);
  line-height: 1.5;
}
.material-action { flex-shrink: 0; display: flex; align-items: center; }
.material-footnote { display: flex; align-items: flex-start; gap: 6px; color: var(--faint); font-size: 11px; line-height: 1.7; margin-top: 13px; padding: 0 3px; svg { width: 13px; height: 13px; color: var(--accent); flex-shrink: 0; margin-top: 2px; } }

.home-side { display: flex; flex-direction: column; gap: 12px; min-width: 0; }
.side-card { background: var(--surface); border: 1px solid var(--line); border-radius: 18px; padding: 15px 15px 14px; box-shadow: var(--shadow-xs); }
.side-card-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 10px; h3 { font-size: 13px; font-weight: 660; color: var(--ink-strong); display: flex; align-items: center; gap: 6px; svg { width: 15px; height: 15px; color: var(--accent); } } .link-btn { font-size: 11.5px; } }
.quick-card { background: linear-gradient(155deg, #fbfaff, #ffffff 70%); }
.quick-action {
  display: flex;
  align-items: center;
  gap: 9px;
  width: 100%;
  text-align: left;
  padding: 9px 8px;
  border-radius: 11px;
  color: var(--ink);
  transition: background 0.16s var(--ease);
  & + .quick-action { margin-top: 3px; }
  .quick-ico { width: 32px; height: 32px; border-radius: 10px; display: grid; place-items: center; flex-shrink: 0; background: var(--accent-soft); color: var(--accent); svg { width: 16px; height: 16px; } &.blue { background: var(--tone-blue-bg); color: var(--tone-blue); } &.orange { background: var(--tone-orange-bg); color: var(--tone-orange); } }
  > div { flex: 1; min-width: 0; }
  b { display: block; font-size: 12px; font-weight: 620; color: var(--ink-strong); line-height: 1.45; }
  small { display: block; font-size: 10.5px; color: var(--muted); line-height: 1.5; margin-top: 1px; }
  > svg { width: 14px; height: 14px; color: var(--faint); flex-shrink: 0; transition: transform 0.16s, color 0.16s; }
  &:hover { background: #f7f5ff; > svg { color: var(--accent); transform: translateX(2px); } }
  &.primary-soft { background: var(--gradient-soft); border: 1px solid #ece8fb; }
}
.sessions-card { min-height: 100px; }
.session-list { display: flex; flex-direction: column; gap: 2px; }
.session-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  text-align: left;
  padding: 7px 6px;
  border-radius: 10px;
  transition: background 0.16s var(--ease);
  .session-mark { width: 27px; height: 27px; border-radius: 8px; background: var(--surface-2); color: var(--muted); display: grid; place-items: center; flex-shrink: 0; svg { width: 13px; height: 13px; } }
  > div { flex: 1; min-width: 0; }
  b { display: block; font-size: 11.5px; font-weight: 600; color: var(--ink-strong); line-height: 1.45; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  small { display: block; font-size: 10px; color: var(--muted); margin-top: 1px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  > svg { width: 13px; height: 13px; color: var(--faint); flex-shrink: 0; }
  &:hover { background: var(--surface-2); }
}
.side-empty { text-align: center; padding: 8px 4px 5px; p { color: var(--muted); font-size: 11.5px; margin-bottom: 8px; } }
.teacher-links { padding-bottom: 8px; }
.side-link {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 8px 6px;
  border-radius: 10px;
  color: var(--ink);
  transition: background 0.16s;
  > svg:first-child { width: 16px; height: 16px; color: var(--accent); flex-shrink: 0; }
  > span { flex: 1; min-width: 0; }
  b { display: block; font-size: 11.5px; font-weight: 620; color: var(--ink-strong); line-height: 1.4; }
  small { display: block; font-size: 10px; color: var(--muted); margin-top: 1px; }
  > svg:last-child { width: 13px; height: 13px; color: var(--faint); }
  &:hover { background: var(--surface-2); }
}
.info-list {
  display: flex;
  flex-direction: column;
  gap: 7px;
  > div { display: flex; align-items: center; justify-content: space-between; gap: 10px; font-size: 11px; }
  dt { color: var(--muted); flex-shrink: 0; }
  dd { color: var(--ink); text-align: right; font-weight: 520; overflow-wrap: anywhere; }
  .badge { font-size: 10px; min-height: 19px; padding: 2px 7px; }
}
.info-note { display: flex; gap: 5px; align-items: flex-start; margin-top: 11px; padding-top: 9px; border-top: 1px solid var(--line-soft); color: var(--faint); font-size: 10px; line-height: 1.65; svg { width: 12px; height: 12px; flex-shrink: 0; margin-top: 2px; } }

.material-empty { padding: 38px 22px; }
.material-empty.compact { padding: 28px 20px; }
.skeleton-hero { display: flex; gap: 20px; align-items: flex-start; min-height: 190px; }
.skeleton-hero .sk-ico { width: 58px; height: 58px; border-radius: 17px; flex-shrink: 0; }
.skeleton-hero .sk-copy { flex: 1; display: flex; flex-direction: column; gap: 11px; }
.sk-line { height: 11px; border-radius: 6px; } .w30 { width: 30%; } .w42 { width: 42%; } .w55 { width: 55%; } .w65 { width: 65%; } .w72 { width: 72%; } .w90 { width: 90%; } .big { height: 28px; }
.skeleton-row { display: flex; flex-direction: column; gap: 9px; min-height: 90px; }
.side-sk { height: 320px; border-radius: 18px; }
.skeleton-hero, .skeleton-row { background: var(--surface); border: 1px solid var(--line); }

.unavailable-card, .disabled-card {
  max-width: 720px;
  margin: 34px auto 0;
  padding: 42px 38px;
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  .eyebrow { margin-bottom: 2px; }
  h1 { font-size: 24px; font-weight: 710; margin-top: 3px; }
  p { color: var(--muted); font-size: 13px; line-height: 1.85; max-width: 510px; }
  .row-wrap { margin-top: 12px; }
  .unavailable-icon { width: 58px; height: 58px; border-radius: 17px; display: grid; place-items: center; background: var(--warning-soft); color: var(--warning); margin-bottom: 6px; svg { width: 27px; height: 27px; } }
}
.disabled-card { background: linear-gradient(150deg, #fffdf9, #ffffff 64%); border-color: #f1e9da; .disabled-badge { margin-bottom: 6px; } }
.disabled-note { display: flex; gap: 7px; align-items: flex-start; text-align: left; margin-top: 10px; padding: 11px 13px; background: var(--warning-soft); border: 1px solid var(--warning-line); border-radius: 11px; color: #8f6519; font-size: 11.5px; line-height: 1.7; max-width: 530px; svg { width: 14px; height: 14px; flex-shrink: 0; margin-top: 2px; } }

@media (max-width: 1100px) {
  .home-layout { grid-template-columns: minmax(0, 1fr) 280px; gap: 16px; }
  .home-stats { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 900px) {
  .home-layout { grid-template-columns: 1fr; }
  .home-side { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); align-items: start; }
  .info-note { display: none; }
}
@media (max-width: 640px) {
  .home-hero { padding: 20px 18px; }
  .hero-top { flex-direction: column; gap: 10px; }
  .home-stats { grid-template-columns: repeat(2, 1fr); }
  .home-side { grid-template-columns: 1fr; }
  .material-card { flex-wrap: wrap; }
  .material-action { width: 100%; justify-content: flex-end; }
  .material-search { width: 100%; }
  .material-toolbar { align-items: stretch; }
}
</style>
