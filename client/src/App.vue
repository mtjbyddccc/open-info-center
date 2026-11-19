<script setup lang="ts">
/**
 * App.vue · 根组件
 *
 * 负责两件全局事务：
 *  1. 全局 Toast
 *  2. **强制升级闸门**：服务端返回 40304 时，无论当前在哪个页面都弹出升级弹窗
 *     （`api/http.ts` 统一拦截后回调到这里）。弹窗不可关闭 —— 版本不够时所有
 *     接口都会被拒，关掉只会回到「点哪都报错」的状态。
 */
import { ref } from 'vue'
import { useToastState } from '@/composables/useToast'
import { ApiError, setClientVersionTooLowHandler } from '@/api/http'
import ClientUpgradeModal from '@/components/ClientUpgradeModal.vue'
import type { ClientVersionPolicy } from '@/types'

const toasts = useToastState()

const upgradeShow = ref(false)
const upgradePolicy = ref<ClientVersionPolicy | null>(null)
const upgradeMessage = ref('')

setClientVersionTooLowHandler((err: ApiError) => {
  // 已经弹出就不再刷新内容，避免多个并发请求把弹窗文案来回覆盖
  upgradeMessage.value = err.message || ''
  const data = err.data as ClientVersionPolicy | undefined
  if (data && typeof data === 'object') upgradePolicy.value = data
  upgradeShow.value = true
})

function onUpgradeExit() {
  const bridge = window.infocenter
  if (bridge?.quit) {
    void bridge.quit()
    return
  }
  // 浏览器环境无法主动关窗（非脚本打开的窗口），退化为提示用户自行关闭
  window.close()
}
</script>

<template>
  <router-view />

  <!-- 全局 Toast -->
  <div id="toast-box">
    <div v-for="t in toasts" :key="t.id" class="toast" :class="t.type">
      {{ t.msg }}
    </div>
  </div>

  <!-- 强制升级闸门（不可关闭） -->
  <ClientUpgradeModal
    :show="upgradeShow"
    :policy="upgradePolicy"
    :message="upgradeMessage"
    @exit="onUpgradeExit"
  />
</template>
