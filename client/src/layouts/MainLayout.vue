<script setup lang="ts">
import { computed, onMounted, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useCounterStore } from '@/stores/counter'
import { toast } from '@/composables/useToast'

const router = useRouter()
const auth = useAuthStore()
const counter = useCounterStore()

const navs = computed(() => {
  const list = [
    { name: 'workbench', label: 'SQL 工作台', show: true, badge: 0 },
    { name: 'tickets', label: '变更工单', show: true, badge: counter.pendingTickets },
    { name: 'my-grants', label: '我的权限', show: true, badge: 0 },
    { name: 'grant-approvals', label: '授权审批', show: auth.isAuditor, badge: counter.pendingGrants },
    { name: 'audit', label: '审计日志', show: auth.isAuditor, badge: 0 },
    { name: 'admin', label: '系统管理', show: auth.isAdmin, badge: 0 },
    { name: 'settings', label: '设置', show: true, badge: 0 },
  ]
  return list.filter((n) => n.show)
})

const activeName = computed(() => {
  const p = router.currentRoute.value.path
  if (p.startsWith('/tickets')) return 'tickets'
  if (p.startsWith('/grants/approvals') || p.startsWith('/grants/requests')) return 'grant-approvals'
  if (p.startsWith('/grants')) return 'my-grants'
  return router.currentRoute.value.name as string
})

function go(name: string) {
  router.push({ name })
}

async function onSwitchRole(e: Event) {
  const v = (e.target as HTMLSelectElement).value
  await auth.switchRole(v)
  toast(`已切换演示身份：${auth.currentUser?.name}（${auth.currentUser?.roleTxt}）`)
  await counter.refresh()
  // 若当前页无权访问，回工作台
  const route = router.currentRoute.value
  const roles = route.meta.roles as string[] | undefined
  if (roles && !roles.includes(auth.role)) router.push({ name: 'workbench' })
}

onMounted(() => counter.refresh())
watch(() => auth.role, () => counter.refresh())
</script>

<template>
  <div class="topbar">
    <div class="logo">
      <div class="mark">DB</div>
      InfoCenter<small>数据库审计客户端</small>
    </div>
    <div class="topbar-right">
      <div class="srv-status"><i></i>中心服务 · 在线（Mock）</div>
      <select class="role-switch" :value="auth.role" @change="onSwitchRole">
        <option value="USER">演示身份：张三（普通用户）</option>
        <option value="AUDITOR">演示身份：李四（审核人）</option>
        <option value="ADMIN">演示身份：王五（管理员）</option>
      </select>
      <div class="user-chip" @click="go('settings')">
        <div class="avatar">{{ auth.currentUser?.name.slice(0, 1) }}</div>
        <div class="info">
          <b>{{ auth.currentUser?.name }}</b>
          <span>{{ auth.currentUser?.dept }} · {{ auth.currentUser?.roleTxt }}</span>
        </div>
      </div>
    </div>
  </div>

  <div class="shell">
    <div class="sidebar">
      <div class="nav">
        <div
          v-for="n in navs"
          :key="n.name"
          class="nav-item"
          :class="{ on: activeName === n.name }"
          @click="go(n.name)"
        >
          <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <template v-if="n.name === 'workbench'">
              <polyline points="4 17 10 11 4 5" /><line x1="12" y1="19" x2="20" y2="19" />
            </template>
            <template v-else-if="n.name === 'tickets'">
              <path d="M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2" />
              <rect x="8" y="2" width="8" height="4" rx="1" /><line x1="8" y1="12" x2="16" y2="12" /><line x1="8" y1="16" x2="13" y2="16" />
            </template>
            <template v-else-if="n.name === 'my-grants'">
              <circle cx="7.5" cy="15.5" r="4.5" /><path d="m10.7 12.3 8.8-8.8" /><path d="m17 6 3 3" /><path d="m14 9 3 3" />
            </template>
            <template v-else-if="n.name === 'grant-approvals'">
              <path d="M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2" /><circle cx="9" cy="7" r="4" /><path d="m16 11 2 2 4-4" />
            </template>
            <template v-else-if="n.name === 'audit'">
              <path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z" /><polyline points="9 12 11 14 15 10" />
            </template>
            <template v-else-if="n.name === 'admin'">
              <circle cx="12" cy="12" r="3" />
              <path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33h.01a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51h.01a1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82v.01a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z" />
            </template>
            <template v-else>
              <circle cx="12" cy="8" r="4" /><path d="M4 21v-1a7 7 0 0 1 13-3.5" /><path d="M17.5 17.5l3 3" /><path d="M20.5 17.5l-3 3" />
            </template>
          </svg>
          {{ n.label }}
          <span v-if="n.badge > 0" class="badge" :class="n.name === 'tickets' ? 'b-red' : 'b-amber'">{{ n.badge }}</span>
        </div>
      </div>
      <div class="side-foot">
        <div><i></i>只读直连 · 正常</div>
        <div>客户端 v0.1.0（Mock）</div>
      </div>
    </div>

    <div class="main">
      <router-view />
    </div>
  </div>
</template>
