import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useCoursesStore } from '@/stores/courses'
import type { CourseSummary } from '@/types'
import { teacherErrorInfo, type TeacherErrorInfo } from './useTeacherRequest'

export type TeacherCourseErrorTone = 'not-found' | 'forbidden' | 'disabled' | 'network' | 'error'

export interface TeacherCourseErrorCopy {
  tone: TeacherCourseErrorTone
  title: string
  message: string
  canRetry: boolean
}

/** Turn a course-load failure into teacher-facing copy without leaking internals. */
export function courseAccessCopy(info: TeacherErrorInfo): TeacherCourseErrorCopy {
  if (info.code === 'COURSE_DISABLED') {
    return {
      tone: 'disabled',
      title: '课程已停用',
      message: '课程停用期间无法访问教学管理。请等待管理员恢复课程后再试，恢复后刷新本页即可继续。',
      canRetry: true,
    }
  }
  if (info.status === 404 || info.code === 'RESOURCE_NOT_FOUND' || info.code === 'COURSE_NOT_FOUND') {
    return {
      tone: 'not-found',
      title: '未找到这门课程',
      message: '课程可能不存在，或当前账号不是该课程的授课教师。',
      canRetry: false,
    }
  }
  if (info.status === 403 || info.code === 'FORBIDDEN') {
    return {
      tone: 'forbidden',
      title: '无权管理这门课程',
      message: '仅本课程的授课教师可以进入教学工作台。',
      canRetry: false,
    }
  }
  return {
    tone: 'network',
    title: '课程信息加载失败',
    message: info.message || '暂时无法加载课程信息，请稍后重试。',
    canRetry: true,
  }
}

/**
 * Loads the course for a teacher workspace route through the shared courses store,
 * keeping the page's loading / error state separate from the store's global flag.
 */
export function useTeacherCourse() {
  const route = useRoute()
  const courses = useCoursesStore()
  const courseId = computed(() => (typeof route.params.courseId === 'string' ? route.params.courseId : ''))
  const course = ref<CourseSummary | null>(null)
  const loading = ref(true)
  const error = ref<TeacherErrorInfo | null>(null)
  let seq = 0

  async function reload(): Promise<void> {
    const id = courseId.value
    const mine = ++seq
    loading.value = true
    error.value = null
    if (!id) {
      error.value = teacherErrorInfo(new Error('缺少课程标识，无法进入教学管理。'), '缺少课程标识，无法进入教学管理。')
      loading.value = false
      return
    }
    try {
      const res = await courses.fetchCourse(id, true)
      if (mine !== seq) return
      if (res.memberRole !== 'TEACHER') {
        course.value = null
        error.value = {
          ...teacherErrorInfo(new Error('仅本课程的授课教师可以进入教学工作台。')),
          status: 403,
          code: 'FORBIDDEN',
          message: '仅本课程的授课教师可以进入教学工作台。',
        }
        return
      }
      course.value = res
    } catch (e) {
      if (mine !== seq) return
      course.value = courses.findCourse(id) ?? null
      error.value = teacherErrorInfo(e, '课程信息加载失败，请稍后重试。')
    } finally {
      if (mine === seq) loading.value = false
    }
  }

  /** Refresh course name/status/counts without replacing the current page with a skeleton. */
  async function refreshSilently(): Promise<void> {
    const id = courseId.value
    if (!id) return
    try {
      const res = await courses.fetchCourse(id, true)
      if (res.id === courseId.value && res.memberRole === 'TEACHER') course.value = res
    } catch {
      // Keep the current view; individual actions surface their own failures.
    }
  }

  watch(
    courseId,
    () => {
      course.value = null
      error.value = null
      void reload()
    },
    { immediate: true },
  )

  return { courseId, course, loading, error, reload, refreshSilently }
}
