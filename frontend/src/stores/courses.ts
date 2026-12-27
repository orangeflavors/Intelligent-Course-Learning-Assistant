import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { courseApi } from '@/api'
import type { CourseSummary } from '@/types'

export const useCoursesStore = defineStore('courses', () => {
  const items = ref<CourseSummary[]>([])
  const current = ref<CourseSummary | null>(null)
  const loading = ref(false)
  const loaded = ref(false)

  const teacherCourses = computed(() => items.value.filter((c) => c.memberRole === 'TEACHER'))
  const studentCourses = computed(() => items.value.filter((c) => c.memberRole === 'STUDENT'))

  async function fetchCourses(force = false) {
    if (loaded.value && !force) return items.value
    loading.value = true
    try {
      const page = await courseApi.list({ page: 1, pageSize: 100 })
      items.value = page.items
      loaded.value = true
      return items.value
    } finally {
      loading.value = false
    }
  }

  async function fetchCourse(courseId: string, force = false) {
    if (!force && current.value?.id === courseId) return current.value
    loading.value = true
    try {
      const course = await courseApi.get(courseId)
      current.value = course
      const index = items.value.findIndex((c) => c.id === courseId)
      if (index >= 0) items.value[index] = course
      else items.value = [...items.value, course]
      return course
    } finally {
      loading.value = false
    }
  }

  function findCourse(courseId: string | undefined | null): CourseSummary | undefined {
    if (!courseId) return undefined
    return items.value.find((c) => c.id === courseId) || (current.value?.id === courseId ? current.value : undefined)
  }

  function clearCurrent() {
    current.value = null
  }

  function reset() {
    items.value = []
    current.value = null
    loaded.value = false
    loading.value = false
  }

  return { items, current, loading, loaded, teacherCourses, studentCourses, fetchCourses, fetchCourse, findCourse, clearCurrent, reset }
})
