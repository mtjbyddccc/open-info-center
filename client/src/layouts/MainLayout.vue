<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useCounterStore } from '@/stores/counter'
import { toast } from '@/composables/useToast'
import WorkbenchGuide from '@/components/WorkbenchGuide.vue'
import AppTour from '@/components/AppTour.vue'
import { WORKBENCH_TOUR_STEPS } from '@/core/tour'

const router = useRouter()
const auth = useAuthStore()
const counter = useCounterStore()

/**
 * 侧边栏收起状态（收起后只留图标，宽度 190 → 56）。
 *
 * 持久化到 localStorage：这是纯展示偏好，刷新/重开客户端应保持用户上次的选择。
 * 反过来若只存内存，每次进来都要重新收一次，等于没做。
 */
const SIDEBAR_KEY = 'infocenter.sidebar.collapsed'
const collapsed = ref(localStorage.getItem(SIDEBAR_KEY) === '1')

function toggleSidebar() {
  collapsed.value = !collapsed.value
  localStorage.setItem(SIDEBAR_KEY, collapsed.value ? '1' : '0')
}

const navs = computed(() => {
  const list = [
    { name: 'workbench', label: 'SQL 工作台', show: true, badge: 0 },
    { name: 'tickets', label: '变更工单', show: true, badge: counter.pendingTickets },
    { name: 'my-grants', label: '我的权限', show: true, badge: 0 },
    { name: 'audit', label: '审计日志', show: auth.isAuditor, badge: 0 },
    // 运维审计：audit（看本人）或 opsaudit（看全部）任一权限即可进入
    { name: 'ops-audit', label: '运维审计', show: auth.hasPerm('audit') || auth.hasPerm('opsaudit'), badge: 0 },
    { name: 'gov-metrics', label: '口径台账', show: auth.hasPerm('governance'), badge: 0 },
    { name: 'admin', label: '系统管理', show: auth.isAdmin, badge: 0 },
    { name: 'settings', label: '设置', show: true, badge: 0 },
  ]
  return list.filter((n) => n.show)
})

const activeName = computed(() => {
  const p = router.currentRoute.value.path
  if (p.startsWith('/tickets')) return 'tickets'
  if (p.startsWith('/grants')) return 'my-grants'
  // 口径台账内部两个页签（指标口径 / 计算参数）共用同一个侧边栏入口
  if (p.startsWith('/gov/')) return 'gov-metrics'
  return router.currentRoute.value.name as string
})

function go(name: string) {
  router.push({ name })
}

async function onSwitchAccount() {
  await auth.logout()
  toast('已退出登录，请选择账号重新登录')
  await router.push({ name: 'login' })
}

/**
 * SQL 工作台操作手册（弹窗）。
 *
 * <p>入口放在**全局 topbar**而不是工作台自己的工具条：
 * 手册是给人查东西用的，用户在工单页、审计页想到「刚才那个快捷键是什么」时
 * 也应该能直接翻到，而不是先切回工作台。
 */
const guideShow = ref(false)

/** 新手演示（引导层） */
const tourShow = ref(false)

/**
 * 启动演示。
 *
 * <p>引导的每一步都是「指着工作台的某块区域说话」，所以：
 * <ol>
 *   <li>先关掉手册弹窗 —— 它的遮罩会把所有目标挡住；</li>
 *   <li>不在工作台就跳过去（工作台是 keep-alive 的，回来会保留现场）；</li>
 *   <li>等一帧再启动，否则 `.wb-left` 等目标可能还没渲染出来，第一步会走「居中卡片」分支。</li>
 * </ol>
 */
async function startTour() {
  guideShow.value = false
  if (router.currentRoute.value.name !== 'workbench') {
    await router.push({ name: 'workbench' })
  }
  await nextTick()
  // 300ms：给路由切换后的首屏渲染 + 对象树布局一点时间，避免量到 0 尺寸
  window.setTimeout(() => {
    tourShow.value = true
  }, 300)
}

onMounted(() => {
  void counter.refresh()
  void auth.checkServer()
})
watch(() => auth.role, () => counter.refresh())
</script>

<template>
  <div class="topbar">
    <div class="logo">
      <div class="mark">DB</div>
      InfoCenter<small>数据库审计客户端</small>
    </div>
    <div class="topbar-right">
      <div class="srv-status">
        <i :class="{ off: auth.online === false }"></i>
        中心服务 · {{ auth.online === false ? '离线' : auth.online ? '在线' : '检测中' }}
      </div>
      <button class="btn btn-sm" title="销毁本地凭证并回到登录页" @click="onSwitchAccount">切换账号</button>
      <button
        class="btn btn-sm"
        type="button"
        title="SQL 工作台操作手册（含快捷键、结果集操作、导出与变更流程）"
        @click="guideShow = true"
      >
        操作手册
      </button>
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
    <div class="sidebar" :class="{ collapsed }">
      <div class="nav">
        <div
          v-for="n in navs"
          :key="n.name"
          class="nav-item"
          :class="{ on: activeName === n.name }"
          :title="collapsed ? n.label : undefined"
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
            <template v-else-if="n.name === 'audit'">
              <path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z" /><polyline points="9 12 11 14 15 10" />
            </template>
            <template v-else-if="n.name === 'ops-audit'">
              <path d="M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2" />
              <rect x="8" y="2" width="8" height="4" rx="1" /><polyline points="9 13 11 15 15 11" />
            </template>
            <template v-else-if="n.name === 'gov-metrics'">
              <path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20" />
              <path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z" />
              <line x1="8" y1="7" x2="16" y2="7" /><line x1="8" y1="11" x2="14" y2="11" />
            </template>
            <template v-else-if="n.name === 'admin'">
              <circle cx="12" cy="12" r="3" />
              <path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33h.01a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51h.01a1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82v.01a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z" />
            </template>
            <template v-else>
              <circle cx="12" cy="8" r="4" /><path d="M4 21v-1a7 7 0 0 1 13-3.5" /><path d="M17.5 17.5l3 3" /><path d="M20.5 17.5l-3 3" />
            </template>
          </svg>
          <span class="nav-label">{{ n.label }}</span>
          <span v-if="n.badge > 0 && !collapsed" class="badge b-red">{{ n.badge }}</span>
          <!-- 收起时数字会没有位置放，退化成一个小红点（悬浮 title 里给出条数） -->
          <i
            v-else-if="n.badge > 0"
            class="nav-dot"
            :title="`${n.badge} 条待处理`"
          ></i>
        </div>
      </div>
      <div v-if="!collapsed" class="side-foot">
        <div><i></i>只读直连 · 正常</div>
        <div>客户端 v0.1.0 · 已对接中心服务</div>
      </div>

      <!-- 收起 / 展开：收起后只留图标，给结果表格腾出 134px -->
      <button
        class="side-toggle"
        type="button"
        :title="collapsed ? '展开侧边栏' : '收起侧边栏（只保留图标）'"
        @click="toggleSidebar"
      >
        <svg
          class="ic chev"
          :class="{ flipped: collapsed }"
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          stroke-width="1.8"
          stroke-linecap="round"
          stroke-linejoin="round"
        >
          <polyline points="15 6 9 12 15 18" />
        </svg>
        <span v-if="!collapsed">收起</span>
      </button>
    </div>

    <div class="main">
      <!--
        只缓存工作台：切到别的模块再回来，SQL、结果集、对象树展开状态都还在
        （用户要的「去设置完回来还是刚刚的」）。

        为什么只 include WorkbenchView 而不是全量缓存：
        工单 / 审计 / 管理台这些页面缓存后会拿到过期数据 —— 在别处改完再回来
        看到的还是旧列表，比重新加载更糟。
      -->
      <router-view v-slot="{ Component }">
        <keep-alive :include="['WorkbenchView']">
          <component :is="Component" />
        </keep-alive>
      </router-view>
    </div>
  </div>

  <!-- 操作手册弹窗（topbar 入口打开，全站可用） -->
  <WorkbenchGuide :show="guideShow" @close="guideShow = false" @tour="startTour" />

  <!-- 新手演示：高亮工作台各区域逐步解说 -->
  <AppTour :show="tourShow" :steps="WORKBENCH_TOUR_STEPS" @close="tourShow = false" />
</template>

<style scoped>
.srv-status i.off {
  background: var(--red);
  animation: none;
}
</style>
