<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Activity, KeyRound, LibraryBig, ListChecks, LogOut, Menu, ScrollText, ShieldCheck, Users } from 'lucide-vue-next'
import { useAuthStore } from '@/stores/auth'
import { initials } from '@/utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const mobileOpen = ref(false)

onMounted(() => {
  // Admin pages never fetch course content; the coordinator only holds account metadata.
})

watch(
  () => route.fullPath,
  () => {
    mobileOpen.value = false
  },
)

async function signOut() {
  await auth.logout()
  router.replace('/login')
}

function changePassword() {
  router.push('/account/password')
}
</script>

<template>
  <div class="admin-shell" :class="{ 'mobile-open': mobileOpen }">
    <div v-if="mobileOpen" class="shell-scrim" @click="mobileOpen = false"></div>
    <aside class="admin-side" aria-label="管理控制台导航">
      <div class="admin-brand">
        <img src="/logo.svg" alt="" />
        <div>
          <b>知课</b>
          <small>ICLA Admin</small>
        </div>
      </div>

      <div class="admin-note">
        <ShieldCheck />
        <div>
          <b>元数据治理边界</b>
          管理员可管理账号、课程状态与审计，不读取课程正文、资料或师生私人会话。
        </div>
      </div>

      <span class="side-label">平台治理</span>
      <nav>
        <RouterLink to="/admin/users"><Users />账号管理</RouterLink>
        <RouterLink to="/admin/courses"><LibraryBig />课程治理</RouterLink>
        <RouterLink to="/admin/tasks"><ListChecks />平台任务</RouterLink>
        <RouterLink to="/admin/audit"><ScrollText />审计日志</RouterLink>
        <RouterLink to="/admin/system"><Activity />运行状态</RouterLink>
      </nav>

      <div class="side-spacer"></div>

      <div class="admin-user">
        <div class="admin-user-row">
          <span class="avatar admin">{{ initials(auth.user?.displayName) }}</span>
          <div class="admin-user-info">
            <b>{{ auth.user?.displayName }}</b>
            <small>{{ auth.user?.username }} · 平台管理员</small>
          </div>
        </div>
        <div class="admin-user-actions">
          <button type="button" @click="changePassword"><KeyRound />修改密码</button>
          <button type="button" @click="signOut"><LogOut />退出登录</button>
        </div>
      </div>
    </aside>

    <main class="admin-main">
      <header class="topbar admin-top">
        <button class="icon-btn mobile-menu" type="button" aria-label="打开导航" @click="mobileOpen = true">
          <Menu />
        </button>
        <div class="top-title">
          <span class="top-root">{{ String(route.meta.title || '管理控制台') }}</span>
          <i></i>
          <span class="top-course">平台治理</span>
        </div>
        <div class="top-actions">
          <span class="badge tone-violet"><ShieldCheck />仅元数据</span>
          <button class="btn ghost sm" type="button" @click="signOut"><LogOut /><span>退出登录</span></button>
        </div>
      </header>
      <div class="app-scroll">
        <slot />
      </div>
    </main>
  </div>
</template>
