<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  ArrowRight,
  ArrowUpRight,
  BookOpen,
  CalendarDays,
  GraduationCap,
  LayoutDashboard,
  MessagesSquare,
  Plus,
  Quote,
  Search,
  ShieldCheck,
  Sparkles,
  TriangleAlert,
  UserPlus,
  Users,
} from 'lucide-vue-next'
import { ElMessage } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { useCoursesStore } from '@/stores/courses'
import { ApiError, courseApi, errorMessage } from '@/api'
import { formatDate, greetingByHour, memberRoleLabel } from '@/utils/format'
import CourseIcon from '@/components/CourseIcon.vue'
import { countCodePoints, formatInviteInput } from '@/utils/highlight'
import type { CourseSummary } from '@/types'

const router = useRouter()
const auth = useAuthStore()
const courses = useCoursesStore()

const loading = ref(true)
const loadError = ref('')
const createOpen = ref(false)
const joinOpen = ref(false)

const createForm = reactive({ name: '', description: '' })
const createTouched = reactive({ name: false })
const creating = ref(false)
const createError = ref('')

const inviteCode = ref('')
const joining = ref(false)
const joinError = ref('')
const joinCooldown = ref(0)
let joinTimer: number | undefined

const isTeacher = computed(() => auth.isTeacher)
const greeting = computed(() => greetingByHour())
const firstName = computed(() => auth.user?.displayName || '同学')
const activeCount = computed(() => courses.items.filter((c) => c.status === 'ACTIVE').length)
const pendingCount = computed(() => courses.items.filter((c) => c.status === 'DISABLED').length)
const showJoinHint = computed(() => auth.user?.username === 'student')

const createNameError = computed(() => {
  if (!createTouched.name) return ''
  const v = createForm.name.trim()
  if (!v) return '请输入课程名称。'
  if (countCodePoints(v) > 100) return '课程名称不能超过 100 个字符。'
  return ''
})
const canCreate = computed(() => !creating.value && createForm.name.trim().length > 0 && countCodePoints(createForm.name.trim()) <= 100)

onMounted(load)
onBeforeUnmount(() => {
  if (joinTimer) window.clearInterval(joinTimer)
})

async function load(showLoading = true) {
  if (showLoading) loading.value = true
  loadError.value = ''
  try {
    await courses.fetchCourses(true)
  } catch (err) {
    loadError.value = errorMessage(err, '课程列表加载失败，请稍后重试。')
  } finally {
    loading.value = false
  }
}

function openCourse(course: CourseSummary) {
  router.push(`/courses/${course.id}`)
}

function openWorkbench(course: CourseSummary) {
  if (course.status === 'DISABLED') {
    router.push(`/courses/${course.id}`)
    return
  }
  router.push(`/teacher/courses/${course.id}/materials`)
}

function openCreate() {
  createForm.name = ''
  createForm.description = ''
  createTouched.name = false
  createError.value = ''
  createOpen.value = true
}

async function submitCreate() {
  createTouched.name = true
  if (!canCreate.value || creating.value) return
  creating.value = true
  createError.value = ''
  try {
    const created = await courseApi.create({ name: createForm.name.trim(), description: createForm.description.trim() })
    createOpen.value = false
    await courses.fetchCourses(true)
    ElMessage.success(`课程「${created.name}」已创建，先来创建知识库并上传资料吧。`)
    router.push(`/teacher/courses/${created.id}/materials`)
  } catch (err) {
    createError.value = err instanceof ApiError ? (err.fieldMessage('name') || err.message) : errorMessage(err, '创建课程失败，请稍后重试。')
  } finally {
    creating.value = false
  }
}

function openJoin() {
  inviteCode.value = ''
  joinError.value = ''
  joinOpen.value = true
}

function onInviteInput(event: Event) {
  const target = event.target as HTMLInputElement
  const formatted = formatInviteInput(target.value)
  inviteCode.value = formatted
  if (target.value !== formatted) target.value = formatted
}

function startJoinCooldown(seconds: number) {
  joinCooldown.value = Math.max(1, Math.ceil(seconds))
  if (joinTimer) window.clearInterval(joinTimer)
  joinTimer = window.setInterval(() => {
    joinCooldown.value -= 1
    if (joinCooldown.value <= 0) {
      joinCooldown.value = 0
      if (joinTimer) window.clearInterval(joinTimer)
      joinTimer = undefined
    }
  }, 1000)
}

async function submitJoin() {
  if (joining.value || joinCooldown.value > 0) return
  joinError.value = ''
  const clean = inviteCode.value.replace(/[^0-9A-Z]/g, '')
  if (clean.length !== 12) {
    joinError.value = '请输入完整的 12 位课程邀请码（形如 XXXX-XXXX-XXXX）。'
    return
  }
  joining.value = true
  try {
    const result = await courseApi.redeem(inviteCode.value)
    joinOpen.value = false
    await courses.fetchCourses(true)
    ElMessage.success(result.alreadyMember ? '你已经是该课程成员，正在进入课程。' : `已加入「${result.course.name}」。`)
    router.push(`/courses/${result.course.id}`)
  } catch (err) {
    const apiErr = err instanceof ApiError ? err : null
    if (apiErr?.status === 429) {
      const seconds = apiErr.retryAfter || 60
      startJoinCooldown(seconds)
      joinError.value = `尝试次数过多，请在 ${joinCooldown.value} 秒后重试。`
    } else if (apiErr?.code === 'INVITE_CODE_INVALID') {
      joinError.value = '邀请码无效或已失效，请向任课教师确认后重试。'
    } else if (apiErr?.code === 'FORBIDDEN') {
      joinError.value = '只有学生账号可以使用邀请码加入课程。'
    } else {
      joinError.value = errorMessage(err, '加入课程失败，请稍后重试。')
    }
  } finally {
    joining.value = false
  }
}

function fillDemoInvite() {
  inviteCode.value = 'JK25-QF02-J0V9'
  joinError.value = ''
}
</script>

<template>
  <div class="page-shell courses-page">
    <section class="courses-hero">
      <div class="hero-main">
        <span class="eyebrow"><Sparkles />{{ isTeacher ? 'TEACHING STUDIO' : 'LEARNING SPACE' }}</span>
        <h1>{{ greeting }}，{{ firstName }}<span class="hero-dot">.</span></h1>
        <p v-if="isTeacher">在这里管理你的课程与资料；也可以像学生一样检索、提问，检查学习端的真实体验。</p>
        <p v-else>你已加入的课程都在这里。选一门课开始检索或提问，每个结论都能回到课程原文核对。</p>
        <div class="hero-actions">
          <button v-if="isTeacher" class="btn primary lg" type="button" @click="openCreate"><Plus />创建新课程</button>
          <button v-else class="btn primary lg" type="button" @click="openJoin"><UserPlus />用邀请码加入课程</button>
          <button v-if="courses.items.length" class="btn outline lg" type="button" @click="router.push(`/courses/${courses.items[0].id}`)">
            <BookOpen />进入最近课程
          </button>
        </div>
        <div v-if="!loading && !loadError" class="hero-meta">
          <span><b>{{ courses.items.length }}</b> 门课程</span>
          <i></i>
          <span><b>{{ activeCount }}</b> 门进行中</span>
          <template v-if="pendingCount">
            <i></i>
            <span class="warn"><b>{{ pendingCount }}</b> 门已停用</span>
          </template>
          <i></i>
          <span>{{ isTeacher ? '教师身份' : '学生身份' }}</span>
        </div>
      </div>

      <div class="hero-flow" aria-hidden="true">
        <div class="flow-head"><span>学习闭环</span><span class="flow-pill">可核验 · 可追溯</span></div>
        <div class="flow-step">
          <span class="flow-icon tone-violet"><Search /></span>
          <div><b>检索资料</b><small>混合检索已发布生效版本</small></div>
          <span class="flow-num">01</span>
        </div>
        <div class="flow-line"></div>
        <div class="flow-step">
          <span class="flow-icon tone-teal"><MessagesSquare /></span>
          <div><b>有据回答</b><small>逐条引用，完成核验后才展示</small></div>
          <span class="flow-num">02</span>
        </div>
        <div class="flow-line"></div>
        <div class="flow-step">
          <span class="flow-icon tone-orange"><Quote /></span>
          <div><b>核对原文</b><small>回到版本、位置与上下文</small></div>
          <span class="flow-num">03</span>
        </div>
        <div class="flow-foot"><ShieldCheck /> 每一次回答，都能指向具体片段</div>
      </div>
    </section>

    <div class="section-head courses-section-head">
      <div>
        <h2><BookOpen />{{ isTeacher ? '我创建的课程' : '我加入的课程' }}</h2>
        <p class="section-sub">{{ isTeacher ? '仅你可管理本人创建的课程；管理员不代建、不指派教师。' : '只展示你当前有效成员关系对应的课程。' }}</p>
      </div>
      <button class="btn ghost sm" type="button" :disabled="loading" @click="load()">
        <span v-if="loading" class="spinner"></span><span v-else>刷新</span>
      </button>
    </div>

    <div v-if="loadError" class="card load-error">
      <div class="empty-icon"><TriangleAlert /></div>
      <h3>课程列表暂时加载失败</h3>
      <p>{{ loadError }}</p>
      <button class="btn primary" type="button" @click="load()">重新加载</button>
    </div>

    <div v-else-if="loading && !courses.items.length" class="course-grid" aria-label="正在加载课程">
      <div v-for="i in 4" :key="i" class="course-card skeleton-card">
        <div class="skeleton sk-icon"></div>
        <div class="skeleton sk-line w60"></div>
        <div class="skeleton sk-line w90"></div>
        <div class="skeleton sk-line w75"></div>
        <div class="skeleton sk-line w40"></div>
      </div>
    </div>

    <div v-else-if="!courses.items.length" class="card empty-state courses-empty">
      <div class="empty-icon"><GraduationCap /></div>
      <template v-if="isTeacher">
        <h3>还没有创建课程</h3>
        <p>创建你的第一门课程，然后建立知识库、上传讲义并确认发布，学生才能检索与提问。</p>
        <div class="empty-actions"><button class="btn primary" type="button" @click="openCreate"><Plus />创建新课程</button></div>
      </template>
      <template v-else>
        <h3>还没有加入任何课程</h3>
        <p>向任课教师获取课程邀请码，加入后即可查看已发布资料、进行检索和问答。</p>
        <div class="empty-actions"><button class="btn primary" type="button" @click="openJoin"><UserPlus />输入邀请码加入</button></div>
      </template>
    </div>

    <div v-else class="course-grid">
      <article
        v-for="course in courses.items"
        :key="course.id"
        class="course-card"
        :class="{ disabled: course.status === 'DISABLED' }"
        tabindex="0"
        role="link"
        :aria-label="`进入课程 ${course.name}`"
        @click="openCourse(course)"
        @keydown.enter="openCourse(course)"
      >
        <div class="course-card-top">
          <CourseIcon :name="course.name" size="lg" />
          <div class="course-badges">
            <span class="badge" :class="course.status === 'ACTIVE' ? 'tone-success' : 'tone-warning'">
              <i class="dot"></i>{{ course.status === 'ACTIVE' ? '进行中' : '已停用' }}
            </span>
            <span class="badge tone-violet">{{ memberRoleLabel[course.memberRole] }}</span>
          </div>
        </div>

        <h3 class="course-name">{{ course.name }}</h3>
        <p class="course-desc clamp-2">{{ course.description || '这门课程还没有填写简介。' }}</p>

        <div class="course-teacher">
          <span class="teacher-avatar">{{ course.teacher?.displayName?.slice(0, 1) || '师' }}</span>
          <div>
            <b>{{ course.teacher?.displayName || '授课教师' }}</b>
            <small>授课教师</small>
          </div>
          <span class="course-date"><CalendarDays />{{ formatDate(course.joinedAt || course.updatedAt) }}</span>
        </div>

        <div v-if="isTeacher" class="course-stats">
          <span><Users /><b>{{ course.memberCount ?? 0 }}</b> 名学生</span>
          <span><BookOpen /><b>{{ course.knowledgeBaseCount ?? 0 }}</b> 个知识库</span>
          <span><Quote /><b>{{ course.publishedMaterialCount ?? 0 }}</b> 份已发布</span>
        </div>
        <div v-else class="course-stats student-stats">
          <span><BookOpen />{{ formatDate(course.joinedAt) }} 加入</span>
          <span class="stat-tip"><ShieldCheck />仅已发布资料可检索</span>
        </div>

        <div class="course-card-foot">
          <button class="btn ghost sm card-enter" type="button" @click.stop="openCourse(course)">
            {{ course.status === 'DISABLED' ? '查看状态' : '进入课程' }}<ArrowRight />
          </button>
          <button
            v-if="isTeacher"
            class="btn soft sm"
            type="button"
            @click.stop="openWorkbench(course)"
          >
            <LayoutDashboard />教学管理<ArrowUpRight />
          </button>
        </div>
        <span v-if="course.status === 'DISABLED'" class="disabled-ribbon">由管理员停用</span>
      </article>
    </div>

    <div v-if="!loadError && !loading && courses.items.length" class="courses-tip">
      <ShieldCheck />
      <span>课程权限按课程分别计算：学生只能访问已加入课程中的已发布资料；教师只能管理本人创建的课程。</span>
    </div>

    <!-- Create course -->
    <el-dialog v-model="createOpen" title="创建新课程" width="500px" @closed="createError = ''">
      <form class="dialog-form" novalidate @submit.prevent="submitCreate">
        <p class="dialog-lead">创建后你将自动成为该课程的唯一授课教师，并可建立知识库、上传和发布资料。</p>
        <div class="field">
          <label for="course-name">课程名称 <span class="req">*</span></label>
          <input
            id="course-name"
            v-model="createForm.name"
            class="input"
            type="text"
            maxlength="100"
            placeholder="例如：数据结构与算法"
            :class="{ invalid: !!createNameError }"
            @blur="createTouched.name = true"
          />
          <div class="hint-row">
            <span v-if="createNameError" class="error-text">{{ createNameError }}</span>
            <span v-else class="hint">1–100 个字符；同一教师可创建多门课程。</span>
            <span class="counter">{{ countCodePoints(createForm.name.trim()) }}/100</span>
          </div>
        </div>
        <div class="field">
          <label for="course-desc">课程说明 <span class="optional">选填</span></label>
          <textarea
            id="course-desc"
            v-model="createForm.description"
            class="textarea"
            rows="3"
            maxlength="500"
            placeholder="用一两句话介绍这门课程的学习目标与主要内容"
          ></textarea>
          <div class="hint-row"><span class="hint">0–500 个字符，可换行。</span><span class="counter">{{ countCodePoints(createForm.description.trim()) }}/500</span></div>
        </div>
        <div v-if="createError" class="form-error" role="alert"><TriangleAlert /><span>{{ createError }}</span></div>
      </form>
      <template #footer>
        <div class="dialog-actions">
          <button class="btn ghost" type="button" :disabled="creating" @click="createOpen = false">取消</button>
          <button class="btn primary" type="button" :disabled="!canCreate" @click="submitCreate">
            <span v-if="creating" class="spinner"></span><template v-else><Plus />创建课程</template>
          </button>
        </div>
      </template>
    </el-dialog>

    <!-- Join course -->
    <el-dialog v-model="joinOpen" title="使用邀请码加入课程" width="480px" @closed="joinError = ''">
      <form class="dialog-form" novalidate @submit.prevent="submitJoin">
        <div class="invite-hero">
          <span class="invite-icon"><GraduationCap /></span>
          <div>
            <b>从老师那里获取课程邀请码</b>
            <p>输入邀请码后，你会立即成为课程学生，可访问该课程已发布的资料并开始检索与问答。</p>
          </div>
        </div>
        <div class="field">
          <label for="invite-code">课程邀请码</label>
          <input
            id="invite-code"
            :value="inviteCode"
            class="input invite-input"
            type="text"
            inputmode="text"
            autocomplete="off"
            autocapitalize="characters"
            spellcheck="false"
            maxlength="14"
            placeholder="XXXX-XXXX-XXXX"
            :disabled="joining"
            @input="onInviteInput"
            @keydown.enter.prevent="submitJoin"
          />
          <div class="hint-row"><span class="hint">邀请码不区分大小写，自动规范为 12 位 Crockford Base32。</span></div>
        </div>
        <div v-if="joinError" class="form-error" role="alert"><TriangleAlert /><span>{{ joinError }}</span></div>
        <div v-if="showJoinHint" class="demo-invite">
          <div><Sparkles /><span><b>演示环境提示</b>可用邀请码加入《人工智能导论》</span></div>
          <button type="button" class="btn text sm" @click="fillDemoInvite">填入 JK25-QF02-J0V9</button>
        </div>
        <p class="join-note">找不到邀请码？请联系任课教师生成或重置。邀请码仅能由教师查看掩码，明文只在生成时显示一次。</p>
      </form>
      <template #footer>
        <div class="dialog-actions">
          <button class="btn ghost" type="button" :disabled="joining" @click="joinOpen = false">取消</button>
          <button class="btn primary" type="button" :disabled="joining || joinCooldown > 0" @click="submitJoin">
            <span v-if="joining" class="spinner"></span>
            <template v-else-if="joinCooldown > 0">请等待 {{ joinCooldown }} 秒</template>
            <template v-else><UserPlus />加入课程</template>
          </button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped lang="scss">
.courses-page { padding-top: 28px; }

.courses-hero {
  position: relative;
  display: grid;
  grid-template-columns: minmax(0, 1.2fr) minmax(320px, 0.8fr);
  gap: 34px;
  padding: 34px 36px;
  border-radius: 26px;
  border: 1px solid #e9e6fb;
  background:
    radial-gradient(ellipse 64% 90% at 96% 4%, #e9e4ff 0%, rgba(238, 234, 255, 0.36) 48%, rgba(255, 255, 255, 0) 74%),
    linear-gradient(140deg, #fbfaff 0%, #f6f4ff 55%, #fdfcff 100%);
  overflow: hidden;
  margin-bottom: 30px;
  &::before {
    content: '';
    position: absolute;
    width: 260px;
    height: 260px;
    right: -80px;
    top: -120px;
    border-radius: 50%;
    background: radial-gradient(circle, rgba(161, 144, 255, 0.24), transparent 68%);
    pointer-events: none;
  }
}
.hero-main { position: relative; z-index: 1; }
.hero-main .eyebrow { margin-bottom: 13px; font-size: 10.5px; letter-spacing: 0.13em; }
.hero-main h1 {
  font-size: clamp(28px, 2.8vw, 38px);
  font-weight: 730;
  letter-spacing: -0.03em;
  line-height: 1.3;
  color: var(--ink-strong);
  .hero-dot { color: var(--accent); }
}
.hero-main p {
  color: var(--muted);
  font-size: 14px;
  line-height: 1.85;
  max-width: 560px;
  margin-top: 12px;
}
.hero-actions { display: flex; flex-wrap: wrap; gap: 10px; margin-top: 23px; }
.hero-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 9px;
  margin-top: 22px;
  color: var(--muted);
  font-size: 12px;
  b { color: var(--ink-strong); font-weight: 680; font-size: 13px; margin-right: 1px; }
  i { width: 1px; height: 11px; background: var(--line-strong); }
  .warn b { color: var(--warning); }
}

.hero-flow {
  position: relative;
  z-index: 1;
  background: rgba(255, 255, 255, 0.78);
  border: 1px solid rgba(229, 226, 248, 0.9);
  border-radius: 20px;
  padding: 17px 18px 14px;
  box-shadow: 0 16px 40px rgba(65, 52, 145, 0.08);
  backdrop-filter: blur(8px);
  align-self: center;
}
.flow-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11.5px;
  font-weight: 650;
  color: var(--ink-strong);
  margin-bottom: 11px;
  .flow-pill { font-size: 10px; font-weight: 600; color: var(--accent-strong); background: var(--accent-soft); padding: 3px 7px; border-radius: 999px; }
}
.flow-step {
  display: flex;
  align-items: center;
  gap: 10px;
  .flow-icon { width: 32px; height: 32px; border-radius: 10px; display: grid; place-items: center; flex-shrink: 0; svg { width: 16px; height: 16px; } }
  .flow-icon.tone-violet { color: var(--tone-violet); background: var(--tone-violet-bg); }
  .flow-icon.tone-teal { color: var(--tone-teal); background: var(--tone-teal-bg); }
  .flow-icon.tone-orange { color: var(--tone-orange); background: var(--tone-orange-bg); }
  b { display: block; font-size: 12px; font-weight: 650; color: var(--ink-strong); line-height: 1.4; }
  small { display: block; font-size: 10.5px; color: var(--muted); margin-top: 1px; }
  .flow-num { margin-left: auto; font-family: var(--font-mono); font-size: 10px; color: #c1c4d2; letter-spacing: 0.04em; }
}
.flow-line { width: 1px; height: 10px; background: #dedbf3; margin-left: 16px; }
.flow-foot {
  display: flex;
  align-items: center;
  gap: 5px;
  margin-top: 11px;
  padding-top: 10px;
  border-top: 1px solid var(--line-soft);
  color: var(--faint);
  font-size: 10.5px;
  svg { width: 12px; height: 12px; color: var(--accent); }
}

.courses-section-head { margin-bottom: 16px; h2 { font-size: 18px; } h2 svg { width: 19px; height: 19px; color: var(--accent); } }
.courses-section-head .section-sub { margin-top: 5px; }

.course-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 17px;
}

.course-card {
  position: relative;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: 20px;
  padding: 20px 21px 16px;
  box-shadow: var(--shadow-xs);
  cursor: pointer;
  display: flex;
  flex-direction: column;
  min-height: 245px;
  transition: transform 0.22s var(--ease), border-color 0.22s var(--ease), box-shadow 0.22s var(--ease);
  overflow: hidden;

  &::after {
    content: '';
    position: absolute;
    width: 180px;
    height: 180px;
    right: -70px;
    top: -80px;
    border-radius: 50%;
    background: radial-gradient(circle, rgba(101, 86, 234, 0.06), transparent 68%);
    opacity: 0;
    transition: opacity 0.25s;
    pointer-events: none;
  }
  &:hover, &:focus-visible {
    border-color: var(--accent-line);
    box-shadow: 0 18px 40px rgba(47, 40, 112, 0.10);
    transform: translateY(-3px);
    &::after { opacity: 1; }
    .card-enter { color: var(--accent); }
  }
  &.disabled { background: #fcfcfe; }
  &.disabled .course-name { color: var(--muted); }
}
.course-card-top { display: flex; align-items: flex-start; justify-content: space-between; gap: 10px; margin-bottom: 13px; }
.course-badges { display: flex; flex-wrap: wrap; gap: 5px; justify-content: flex-end; }
.course-name { font-size: 17.5px; font-weight: 690; letter-spacing: -0.015em; margin-bottom: 6px; color: var(--ink-strong); }
.course-desc { color: var(--muted); font-size: 12.5px; line-height: 1.75; min-height: 43px; }
.course-teacher {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--line-soft);
  .teacher-avatar {
    width: 27px;
    height: 27px;
    border-radius: 9px;
    background: var(--accent-soft);
    color: var(--accent-strong);
    display: grid;
    place-items: center;
    font-size: 11px;
    font-weight: 700;
    flex-shrink: 0;
  }
  b { display: block; font-size: 11.5px; font-weight: 620; color: var(--ink); line-height: 1.35; }
  small { display: block; font-size: 10px; color: var(--faint); margin-top: 1px; }
  .course-date { margin-left: auto; display: inline-flex; align-items: center; gap: 4px; color: var(--faint); font-size: 10.5px; svg { width: 12px; height: 12px; } }
}
.course-stats {
  display: flex;
  flex-wrap: wrap;
  gap: 5px 12px;
  margin-top: 10px;
  color: var(--muted);
  font-size: 11px;
  span { display: inline-flex; align-items: center; gap: 3px; }
  svg { width: 12px; height: 12px; color: #a6a9bd; }
  b { color: var(--ink); font-weight: 650; }
  &.student-stats { color: var(--faint); .stat-tip { margin-left: auto; color: var(--faint); svg { color: var(--success); } } }
}
.course-card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: auto;
  padding-top: 13px;
  .card-enter { padding-left: 0; color: var(--ink-strong); font-weight: 620; svg { transition: transform 0.18s; } &:hover { background: transparent; color: var(--accent); svg { transform: translateX(3px); } } }
}
.disabled-ribbon {
  position: absolute;
  top: 0;
  right: 0;
  font-size: 9.5px;
  color: var(--warning);
  background: var(--warning-soft);
  border-bottom-left-radius: 9px;
  padding: 3px 9px;
  border-left: 1px solid var(--warning-line);
  border-bottom: 1px solid var(--warning-line);
}

.skeleton-card { cursor: default; gap: 11px; pointer-events: none; .sk-icon { width: 50px; height: 50px; border-radius: 15px; } .sk-line { height: 11px; border-radius: 6px; } .w60 { width: 60%; } .w90 { width: 90%; } .w75 { width: 75%; } .w40 { width: 40%; } }

.load-error {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 46px 24px;
  text-align: center;
  color: var(--muted);
  .empty-icon { width: 54px; height: 54px; border-radius: 16px; background: var(--danger-soft); color: var(--danger); display: grid; place-items: center; margin-bottom: 5px; svg { width: 25px; height: 25px; } }
  h3 { color: var(--ink-strong); font-size: 15px; }
  p { font-size: 12.5px; max-width: 420px; }
  .btn { margin-top: 8px; }
}
.courses-empty { padding: 54px 24px; }
.courses-tip {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin-top: 20px;
  color: var(--faint);
  font-size: 11.5px;
  line-height: 1.7;
  svg { width: 14px; height: 14px; color: var(--accent); flex-shrink: 0; margin-top: 2px; }
}

/* dialogs */
.dialog-form { display: flex; flex-direction: column; gap: 15px; }
.dialog-lead { color: var(--muted); font-size: 12.5px; line-height: 1.75; }
.dialog-form .field > label { font-size: 13px; font-weight: 600; color: var(--ink-strong); .req { color: var(--danger); } .optional { font-weight: 450; font-size: 11px; color: var(--faint); } }
.dialog-form .input.invalid { border-color: var(--danger); }
.hint-row { display: flex; align-items: center; justify-content: space-between; gap: 10px; min-height: 17px; .error-text { font-size: 11.5px; } .hint { font-size: 11px; } .counter { font-size: 10.5px; color: var(--faint); font-variant-numeric: tabular-nums; flex-shrink: 0; } }
.dialog-actions { display: flex; justify-content: flex-end; gap: 9px; }
.invite-hero {
  display: flex;
  gap: 11px;
  align-items: flex-start;
  padding: 13px;
  border-radius: 13px;
  background: var(--gradient-soft);
  border: 1px solid #eae7fb;
  .invite-icon { width: 34px; height: 34px; border-radius: 10px; background: var(--accent-soft); color: var(--accent); display: grid; place-items: center; flex-shrink: 0; svg { width: 18px; height: 18px; } }
  b { display: block; font-size: 12.5px; color: var(--ink-strong); font-weight: 650; }
  p { font-size: 11.5px; color: var(--muted); line-height: 1.7; margin-top: 2px; }
}
.invite-input {
  height: 50px;
  font-family: var(--font-mono);
  font-size: 18px;
  letter-spacing: 0.11em;
  text-align: center;
  font-weight: 600;
  border-radius: 13px;
  &::placeholder { font-size: 15px; letter-spacing: 0.08em; font-weight: 500; }
}
.demo-invite {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  padding: 8px 10px 8px 11px;
  border-radius: 10px;
  border: 1px dashed var(--accent-line);
  background: #fbfaff;
  font-size: 11.5px;
  color: var(--muted);
  > div { display: flex; align-items: center; gap: 6px; svg { width: 13px; height: 13px; color: var(--accent); flex-shrink: 0; } b { color: var(--ink-strong); font-weight: 620; margin-right: 4px; } }
  .btn.text { min-height: 26px; font-size: 11.5px; }
}
.join-note { font-size: 11px; color: var(--faint); line-height: 1.65; }

@media (max-width: 1100px) {
  .courses-hero { grid-template-columns: 1fr; padding: 28px; gap: 22px; }
  .hero-flow { max-width: 520px; }
}
@media (max-width: 760px) {
  .course-grid { grid-template-columns: 1fr; }
  .hero-main h1 { font-size: 27px; }
  .courses-hero { padding: 22px; }
  .hero-meta { font-size: 11px; }
  .hero-actions .btn { flex: 1; }
}
</style>
