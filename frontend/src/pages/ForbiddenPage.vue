<script setup lang="ts">
import ErrorState from '@/components/ErrorState.vue'
</script>

<template>
  <ErrorState
    code="403"
    eyebrow="ACCESS RESTRICTED"
    description="你的账号当前无法进入该页面。角色与课程权限都由服务端逐次校验；即使绕过前端菜单直接请求，也会被拒绝。"
  />
</template>
