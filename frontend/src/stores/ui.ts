import { ref } from 'vue'
import { defineStore } from 'pinia'

export const useUiStore = defineStore('ui', () => {
  const sidebarCollapsed = ref(localStorage.getItem('icla_sidebar_collapsed') === '1')
  const mobileNavOpen = ref(false)
  const guideOpen = ref(false)

  function toggleSidebar() {
    sidebarCollapsed.value = !sidebarCollapsed.value
    localStorage.setItem('icla_sidebar_collapsed', sidebarCollapsed.value ? '1' : '0')
  }

  function closeMobileNav() {
    mobileNavOpen.value = false
  }

  return { sidebarCollapsed, mobileNavOpen, guideOpen, toggleSidebar, closeMobileNav }
})
