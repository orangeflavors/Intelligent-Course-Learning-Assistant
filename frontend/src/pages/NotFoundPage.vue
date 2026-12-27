<script setup lang="ts">
import ErrorState from '@/components/ErrorState.vue'
</script>

<template>
  <ErrorState
    code="404"
    eyebrow="PAGE NOT FOUND"
    description="链接可能已失效，或你没有访问该内容的权限。为避免泄露资源是否存在，系统统一显示此页面。"
  />
</template>
