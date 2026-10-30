<script setup lang="ts">
import { useToastState } from '@/composables/useToast'

const toasts = useToastState()
</script>

<template>
  <router-view />

  <!-- 全局 Toast -->
  <div id="toast-box">
    <div v-for="t in toasts" :key="t.id" class="toast" :class="t.type">
      {{ t.msg }}
    </div>
  </div>
</template>
