<script setup lang="ts">
import { onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { onAuthLost } from '@/api/http'
import AppShell from '@/components/AppShell.vue'
import AdminShell from '@/components/AdminShell.vue'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

onMounted(async () => {
  onAuthLost((err) => {
    auth.handleAuthLost(err.code === 'AUTH_SESSION_REVOKED' ? '登录会话已失效，请重新登录。' : '登录状态已过期，请重新登录。')
    if (route.path !== '/login') {
      router.replace({ path: '/login', query: { redirect: route.fullPath.startsWith('/courses') || route.fullPath.startsWith('/teacher') || route.fullPath.startsWith('/admin') ? route.fullPath : undefined } })
    }
  })
  await auth.restore()
})

watch(
  () => route.fullPath,
  () => {
    // Page transitions are intentionally not animated; keeps reduced-motion and low-end devices happy.
  },
)
</script>

<template>
  <div v-if="!auth.initialized" class="boot-screen">
    <div class="boot-glow"></div>
    <div class="boot-card">
      <img src="/logo.svg" alt="知课" width="54" height="54" />
      <div class="boot-brand">知课 <span>ICLA</span></div>
      <p v-if="!auth.bootError">正在打开你的课程学习空间…</p>
      <template v-else>
        <p class="boot-error">{{ auth.bootError }}</p>
        <button class="btn primary" type="button" @click="auth.retryRestore()">重新连接</button>
      </template>
      <div v-if="!auth.bootError" class="boot-dots"><i></i><i></i><i></i></div>
    </div>
  </div>
  <template v-else>
    <RouterView v-if="route.meta.standalone || !auth.isAuthenticated" />
    <AdminShell v-else-if="auth.isAdmin && String(route.path).startsWith('/admin')">
      <RouterView />
    </AdminShell>
    <AppShell v-else>
      <RouterView />
    </AppShell>
  </template>
</template>

<style scoped lang="scss">
.boot-screen {
  min-height: 100vh;
  display: grid;
  place-items: center;
  background: #fbfbfe;
  position: relative;
  overflow: hidden;
}
.boot-glow {
  position: absolute;
  inset: -20% -10% auto;
  height: 70vh;
  background: radial-gradient(ellipse at 50% 26%, #efedff 0, #f8f7ff 44%, rgba(255, 255, 255, 0) 72%);
  pointer-events: none;
}
.boot-card {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 40px 46px;
  border-radius: 24px;
  background: rgba(255, 255, 255, 0.82);
  border: 1px solid rgba(232, 233, 242, 0.9);
  box-shadow: 0 24px 60px rgba(47, 42, 100, 0.08);
  backdrop-filter: blur(12px);
  min-width: 300px;
}
.boot-brand {
  font-size: 23px;
  font-weight: 750;
  color: var(--ink-strong);
  letter-spacing: 0.5px;
  margin-top: 4px;
  span {
    font-size: 12px;
    font-weight: 700;
    letter-spacing: 1.4px;
    color: var(--accent);
    background: var(--lavender);
    padding: 3px 7px;
    border-radius: 6px;
    vertical-align: 3px;
    margin-left: 5px;
  }
}
.boot-card p {
  color: var(--muted);
  font-size: 14px;
  margin: 2px 0 6px;
}
.boot-error {
  max-width: 320px;
  text-align: center;
  line-height: 1.7;
}
.boot-dots {
  display: flex;
  gap: 6px;
  margin-top: 2px;
  i {
    width: 6px;
    height: 6px;
    border-radius: 50%;
    background: var(--accent);
    animation: boot-bounce 1s infinite ease-in-out;
    &:nth-child(2) { animation-delay: 0.14s; opacity: 0.7; }
    &:nth-child(3) { animation-delay: 0.28s; opacity: 0.45; }
  }
}
@keyframes boot-bounce {
  0%, 80%, 100% { transform: translateY(0); }
  40% { transform: translateY(-5px); }
}
</style>
