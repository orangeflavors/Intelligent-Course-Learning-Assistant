<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  BookOpen,
  ChevronsUpDown,
  CircleHelp,
  KeyRound,
  LayoutDashboard,
  LibraryBig,
  ListChecks,
  LogOut,
  Menu,
  MessagesSquare,
  PanelLeft,
  ScrollText,
  Search,
  ShieldCheck,
  Sparkles,
} from 'lucide-vue-next'
import { useAuthStore } from '@/stores/auth'
import { useCoursesStore } from '@/stores/courses'
import { useUiStore } from '@/stores/ui'
import { initials, memberRoleLabel } from '@/utils/format'
import CourseIcon from '@/components/CourseIcon.vue'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const courses = useCoursesStore()
const ui = useUiStore()
const menuOpen = ref(false)

const courseId = computed(() => (typeof route.params.courseId === 'string' ? route.params.courseId : null))
const course = computed(() => (courseId.value ? courses.findCourse(courseId.value) : null))
const isTeacher = computed(() => auth.isTeacher)
const pageTitle = computed(() => String(route.meta.title || '学习空间'))

watch(
  () => route.params.courseId,
  async (id) => {
    if (typeof id === 'string' && id) {
      try {
        await courses.fetchCourse(id)
      } catch {
        // Page-level error states render the appropriate 403/404/retry UI.
      }
    }
  },
  { immediate: true },
)

watch(
  () => route.fullPath,
  () => {
    menuOpen.value = false
    ui.closeMobileNav()
  },
)

function selected(name: string) {
  if (name === 'courses') return route.name === 'courses'
  if (name === 'home') return route.name === 'course-home'
  if (name === 'search') return route.name === 'search'
  if (name === 'qa') return route.name === 'qa-home' || route.name === 'qa-session'
  if (name === 'materials') return route.name === 'teacher-materials'
  if (name === 'tasks') return route.name === 'teacher-tasks'
  if (name === 'audit') return route.name === 'teacher-audit'
  return false
}

async function signOut() {
  menuOpen.value = false
  await auth.logout()
  ui.closeMobileNav()
  router.replace('/login')
}

function changePassword() {
  menuOpen.value = false
  router.push('/account/password')
}
</script>

<template>
  <div class="app-shell" :class="{ collapsed: ui.sidebarCollapsed, 'mobile-open': ui.mobileNavOpen }">
    <div v-if="ui.mobileNavOpen" class="shell-scrim" @click="ui.closeMobileNav()"></div>
    <aside class="app-side" aria-label="学习空间导航">
      <div class="side-brand">
        <RouterLink to="/courses" class="brand-link" aria-label="知课 ICLA 首页">
          <img src="/logo.svg" alt="" />
          <span>知课</span>
          <em>ICLA</em>
        </RouterLink>
        <button class="icon-btn side-fold" type="button" aria-label="收起侧栏" title="收起侧栏" @click="ui.toggleSidebar()">
          <PanelLeft />
        </button>
      </div>

      <div v-if="course" class="side-course">
        <span class="side-label">当前课程</span>
        <RouterLink :to="`/courses/${course.id}`" class="side-course-card">
          <CourseIcon :name="course.name" size="sm" />
          <div>
            <b>{{ course.name }}</b>
            <small>{{ memberRoleLabel[course.memberRole] || '成员' }} · {{ course.status === 'DISABLED' ? '已停用' : '进行中' }}</small>
          </div>
        </RouterLink>
      </div>

      <nav class="side-nav">
        <span class="side-label">学习空间</span>
        <RouterLink to="/courses" :class="{ selected: selected('courses') }">
          <LibraryBig />我的课程
        </RouterLink>
        <template v-if="courseId">
          <RouterLink :to="`/courses/${courseId}`" :class="{ selected: selected('home') }">
            <BookOpen />课程资料
          </RouterLink>
          <RouterLink :to="`/courses/${courseId}/qa`" :class="{ selected: selected('qa') }">
            <MessagesSquare />智能问答
          </RouterLink>
          <RouterLink :to="`/courses/${courseId}/search`" :class="{ selected: selected('search') }">
            <Search />知识检索
          </RouterLink>
        </template>

        <template v-if="isTeacher && courseId">
          <span class="side-label labeled">教学工作台</span>
          <RouterLink :to="`/teacher/courses/${courseId}/materials`" :class="{ selected: selected('materials') }">
            <LayoutDashboard />教学管理
          </RouterLink>
          <RouterLink :to="`/teacher/courses/${courseId}/tasks`" :class="{ selected: selected('tasks') }">
            <ListChecks />入库任务
          </RouterLink>
          <RouterLink :to="`/teacher/courses/${courseId}/audit`" :class="{ selected: selected('audit') }">
            <ScrollText />课程审计
          </RouterLink>
        </template>
      </nav>

      <div v-if="courseId && !isTeacher" class="side-tip">
        <Sparkles />
        <div>
          <b>学习小提示</b>
          先检索定位资料，再针对原文提问；回答中的编号可以点开核对来源。
        </div>
      </div>

      <div class="side-spacer"></div>

      <div class="side-user">
        <div v-if="menuOpen" class="user-mask" @click="menuOpen = false"></div>
        <div v-if="menuOpen" class="user-pop">
          <div class="pop-caption">
            <strong>{{ auth.user?.displayName }}</strong>
            {{ auth.user?.username }} · {{ auth.roleLabel }}
          </div>
          <button type="button" @click="changePassword"><KeyRound />修改密码</button>
          <button type="button" class="danger" @click="signOut"><LogOut />退出登录</button>
        </div>
        <button class="user-card" type="button" aria-label="账户菜单" @click="menuOpen = !menuOpen">
          <span class="avatar" :class="auth.user?.platformRole === 'TEACHER' ? 'teacher' : 'student'">{{ initials(auth.user?.displayName) }}</span>
          <div>
            <b>{{ auth.user?.displayName }}</b>
            <small>{{ auth.roleLabel }} · {{ auth.user?.username }}</small>
          </div>
          <ChevronsUpDown />
        </button>
      </div>
    </aside>

    <main class="app-main">
      <header class="topbar">
        <button class="icon-btn mobile-menu" type="button" aria-label="打开导航" @click="ui.mobileNavOpen = true">
          <Menu />
        </button>
        <button v-if="ui.sidebarCollapsed" class="icon-btn desktop-fold" type="button" aria-label="展开侧栏" title="展开侧栏" @click="ui.toggleSidebar()">
          <PanelLeft />
        </button>
        <div class="top-title">
          <span class="top-root">{{ pageTitle }}</span>
          <template v-if="course">
            <i></i>
            <span class="top-course">{{ course.name }}</span>
          </template>
        </div>
        <div class="top-actions">
          <span class="role-chip"><ShieldCheck />{{ auth.roleLabel }}</span>
          <button class="btn ghost sm" type="button" @click="ui.guideOpen = true">
            <CircleHelp /><span>使用指南</span>
          </button>
        </div>
      </header>
      <div class="app-scroll">
        <slot />
      </div>
    </main>

    <el-dialog v-model="ui.guideOpen" title="使用指南" width="590px" append-to-body>
      <div class="guide">
        <div class="guide-intro">
          <img src="/logo.svg" alt="" width="40" height="40" />
          <div>
            <b>知课 ICLA · 面向课程学习的智能回答与知识检索系统</b>
            <p>所有回答只依据课程内已发布资料生成；请点开引用原文核对，再作学习判断。</p>
          </div>
        </div>
        <section>
          <h4><Search />知识检索</h4>
          <p>输入关键词或自然语言问题，可按知识库、资料和文件类型缩小范围。结果按相关性排序，不代表“可信度”；点“查看原文”可阅读完整片段与相邻上下文。</p>
        </section>
        <section>
          <h4><MessagesSquare />智能问答</h4>
          <p>新建会话时固定的知识库范围不会改变。系统每轮都重新检索当前生效资料，回答会标注“有据 / 部分有据 / 证据不足 / 需澄清 / 来源冲突”等结果类型。生成中可随时停止；失败或停止后可同轮重试。</p>
        </section>
        <section>
          <h4><BookOpen />引用与版本</h4>
          <p>回答中的编号 [1]、[2] 可点开查看资料标题、版本、位置、引文与上下文。换版后旧引用会标为“历史版本”；资料被撤回或删除时，依赖它的回答会整体隐藏。</p>
        </section>
        <section v-if="isTeacher">
          <h4><LayoutDashboard />教师工作台</h4>
          <p>在“教学管理”中维护知识库、上传资料、核对解析预览并确认发布；新版本发布后新问题使用新版，旧回答仍保留当时引用的版本。学生与教师各自的会话互不可见。</p>
        </section>
        <div class="guide-foot">回答由 AI 依据课程资料生成，不构成教师正式答复或成绩认定。</div>
      </div>
    </el-dialog>
  </div>
</template>

<style scoped lang="scss">
.guide {
  display: flex;
  flex-direction: column;
  gap: 15px;
}
.guide-intro {
  display: flex;
  gap: 12px;
  align-items: flex-start;
  padding: 14px;
  border-radius: 14px;
  background: var(--gradient-soft);
  border: 1px solid #eae7fb;
  img { border-radius: 11px; flex-shrink: 0; }
  b { display: block; color: var(--ink-strong); font-size: 13.5px; line-height: 1.5; }
  p { margin-top: 3px; color: var(--muted); font-size: 12.5px; line-height: 1.65; }
}
.guide section {
  h4 {
    display: flex;
    align-items: center;
    gap: 7px;
    font-size: 13.5px;
    margin-bottom: 4px;
    svg { width: 15px; height: 15px; color: var(--accent); }
  }
  p { color: var(--muted); font-size: 12.5px; line-height: 1.8; }
}
.guide-foot {
  font-size: 11.5px;
  color: var(--faint);
  border-top: 1px solid var(--line);
  padding-top: 12px;
  text-align: center;
}
.desktop-fold { margin-right: 1px; }
</style>
