import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

const routes: RouteRecordRaw[] = [
  { path: '/', redirect: '/courses' },
  {
    path: '/login',
    name: 'login',
    component: () => import('@/pages/LoginPage.vue'),
    meta: { title: '登录', public: true, standalone: true },
  },
  {
    path: '/register',
    name: 'register',
    component: () => import('@/pages/RegisterPage.vue'),
    meta: { title: '注册学生账号', public: true, standalone: true },
  },
  {
    path: '/courses',
    name: 'courses',
    component: () => import('@/pages/CoursesPage.vue'),
    meta: { title: '我的课程', roles: ['STUDENT', 'TEACHER'] },
  },
  {
    path: '/courses/:courseId',
    name: 'course-home',
    component: () => import('@/pages/CourseHomePage.vue'),
    meta: { title: '课程空间', roles: ['STUDENT', 'TEACHER'] },
  },
  {
    path: '/courses/:courseId/search',
    name: 'search',
    component: () => import('@/pages/SearchPage.vue'),
    meta: { title: '知识检索', roles: ['STUDENT', 'TEACHER'] },
  },
  {
    path: '/courses/:courseId/qa',
    name: 'qa-home',
    component: () => import('@/pages/QaHomePage.vue'),
    meta: { title: '智能问答', roles: ['STUDENT', 'TEACHER'] },
  },
  {
    path: '/courses/:courseId/qa/:sessionId',
    name: 'qa-session',
    component: () => import('@/pages/QaSessionPage.vue'),
    meta: { title: '智能问答', roles: ['STUDENT', 'TEACHER'] },
  },
  {
    path: '/teacher/courses/:courseId/materials',
    name: 'teacher-materials',
    component: () => import('@/pages/teacher/TeacherMaterialsPage.vue'),
    meta: { title: '教学管理', roles: ['TEACHER'] },
  },
  {
    path: '/teacher/courses/:courseId/tasks',
    name: 'teacher-tasks',
    component: () => import('@/pages/teacher/TeacherTasksPage.vue'),
    meta: { title: '入库任务', roles: ['TEACHER'] },
  },
  {
    path: '/teacher/courses/:courseId/audit',
    name: 'teacher-audit',
    component: () => import('@/pages/teacher/TeacherAuditPage.vue'),
    meta: { title: '课程审计', roles: ['TEACHER'] },
  },
  {
    path: '/teacher/versions/:versionId/preview',
    name: 'teacher-preview',
    component: () => import('@/pages/teacher/TeacherPreviewPage.vue'),
    meta: { title: '预览与发布', roles: ['TEACHER'] },
  },
  {
    path: '/admin/users',
    name: 'admin-users',
    component: () => import('@/pages/admin/AdminUsersPage.vue'),
    meta: { title: '账号管理', roles: ['ADMIN'], admin: true },
  },
  {
    path: '/admin/courses',
    name: 'admin-courses',
    component: () => import('@/pages/admin/AdminCoursesPage.vue'),
    meta: { title: '课程治理', roles: ['ADMIN'], admin: true },
  },
  {
    path: '/admin/tasks',
    name: 'admin-tasks',
    component: () => import('@/pages/admin/AdminTasksPage.vue'),
    meta: { title: '平台任务', roles: ['ADMIN'], admin: true },
  },
  {
    path: '/admin/audit',
    name: 'admin-audit',
    component: () => import('@/pages/admin/AdminAuditPage.vue'),
    meta: { title: '审计日志', roles: ['ADMIN'], admin: true },
  },
  {
    path: '/admin/system',
    name: 'admin-system',
    component: () => import('@/pages/admin/AdminSystemPage.vue'),
    meta: { title: '运行状态', roles: ['ADMIN'], admin: true },
  },
  {
    path: '/account/password',
    name: 'account-password',
    component: () => import('@/pages/PasswordPage.vue'),
    meta: { title: '账号安全' },
  },
  {
    path: '/403',
    name: 'forbidden',
    component: () => import('@/pages/ForbiddenPage.vue'),
    meta: { title: '无权访问', public: true, standalone: true },
  },
  {
    path: '/404',
    name: 'not-found',
    component: () => import('@/pages/NotFoundPage.vue'),
    meta: { title: '页面不存在', public: true, standalone: true },
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'catch-all',
    component: () => import('@/pages/NotFoundPage.vue'),
    meta: { title: '页面不存在', public: true, standalone: true },
  },
]

export const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior(to, from, savedPosition) {
    if (savedPosition) return savedPosition
    if (to.hash) return { el: to.hash, behavior: 'smooth' }
    return { top: 0 }
  },
})

function safeRedirect(value: unknown): string | null {
  if (typeof value !== 'string') return null
  if (!value.startsWith('/') || value.startsWith('//') || value.startsWith('/login') || value.startsWith('/register')) return null
  return value
}

router.beforeEach(async (to) => {
  const auth = useAuthStore()
  if (!auth.initialized) {
    await auth.restore()
  }
  if (to.meta.public) {
    if (auth.isAuthenticated && (to.name === 'login' || to.name === 'register')) {
      if (auth.mustChangePassword) return { path: '/account/password', query: { force: '1' } }
      return auth.homePath
    }
    return true
  }
  if (!auth.isAuthenticated) {
    const redirect = safeRedirect(to.fullPath)
    return { path: '/login', query: redirect && redirect !== '/courses' ? { redirect } : {} }
  }
  if (auth.mustChangePassword && to.path !== '/account/password') {
    return { path: '/account/password', query: { force: '1' } }
  }
  const roles = to.meta.roles as string[] | undefined
  if (roles && auth.user && !roles.includes(auth.user.platformRole)) {
    return '/403'
  }
  if (auth.isAdmin && (to.path.startsWith('/courses') || to.path.startsWith('/teacher'))) {
    return '/403'
  }
  if (to.meta.admin && !auth.isAdmin) return '/403'
  return true
})

router.afterEach((to) => {
  const base = '知课 ICLA'
  document.title = `${String(to.meta.title || '学习空间')} · ${base}`
})
