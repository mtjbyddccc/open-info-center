<script setup lang="ts">
/**
 * GovLedgerTabs · 口径台账内部页签（指标口径 / 计算参数）
 *
 * <p>两个模块是**相互独立**的台账（各自维护、各自审核、不串联），但同属
 * 「口径台账」入口——侧边栏只有一个入口，页面内用页签切换，避免菜单里出现
 * 两个平级的台账项。页签用路由名切换，刷新/直达链接仍能定位到具体页签。
 */
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'

type LedgerTab = 'metrics' | 'calc-params'

const route = useRoute()
const router = useRouter()

const active = computed<LedgerTab>(() => (route.name === 'gov-calc-params' ? 'calc-params' : 'metrics'))

function go(tab: LedgerTab) {
  const name = tab === 'metrics' ? 'gov-metrics' : 'gov-calc-params'
  if (route.name !== name) void router.push({ name })
}
</script>

<template>
  <div class="tabs gov-ledger-tabs">
    <div class="tab" :class="{ on: active === 'metrics' }" @click="go('metrics')">指标口径</div>
    <div class="tab" :class="{ on: active === 'calc-params' }" @click="go('calc-params')">计算参数</div>
  </div>
</template>

<style scoped>
.gov-ledger-tabs {
  background: #fff;
  border: 1px solid var(--border);
  border-radius: 6px;
  padding: 0 6px;
  margin-bottom: 10px;
}
</style>
