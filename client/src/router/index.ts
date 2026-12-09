import { createRouter, createWebHashHistory, type RouteRecordRaw } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { setSessionExpiredHandler } from '@/api/http'
import { toast } from '@/composables/useToast'

/**
 * 使用 hash 路由：Electron 里加载 file:// 时无需额外配置，
 * 将来接 Electron 也不用改。
 */
const routes: RouteRecordRaw[] = [
  { path: '/login', name: 'login', component: () => import('@/views/LoginView.vue'), meta: { public: true } },
  {
    path: '/',
    component: () => import('@/layouts/MainLayout.vue'),
    redirect: '/workbench',
    children: [
      { path: 'workbench', name: 'workbench', component: () => import('@/views/WorkbenchView.vue'), meta: { title: 'SQL 工作台' } },
      { path: 'tickets', name: 'tickets', component: () => import('@/views/tickets/TicketListView.vue'), meta: { title: '变更工单' } },
      { path: 'tickets/new', name: 'ticket-new', component: () => import('@/views/tickets/TicketNewView.vue'), meta: { title: '新建工单' } },
      { path: 'tickets/:no', name: 'ticket-detail', component: () => import('@/views/tickets/TicketDetailView.vue'), meta: { title: '工单详情' } },
      { path: 'grants', name: 'my-grants', component: () => import('@/views/grants/MyGrantsView.vue'), meta: { title: '我的权限' } },
      {
        path: 'audit',
        name: 'audit',
        component: () => import('@/views/AuditView.vue'),
        meta: { title: '审计日志', roles: ['AUDITOR', 'ADMIN'] },
      },
      {
        path: 'ops-audit',
        name: 'ops-audit',
        component: () => import('@/views/ops/OpsAuditView.vue'),
        // 进入权限：audit 或 opsaudit 任一即可（只配 opsaudit 的运维/DBA 角色也要能进）；
        // 是否能看「全部」由 opsaudit 二次收敛（仅 audit 者强制只看本人）
        meta: { title: '运维审计', anyPerms: ['audit', 'opsaudit'] },
      },
      {
        path: 'gov/metrics',
        name: 'gov-metrics',
        component: () => import('@/views/gov/GovMetricView.vue'),
        meta: { title: '指标口径台账', perms: ['governance'] },
      },
      {
        // V22：口径台账模块之二（与指标口径相互独立），写操作同样走交叉审核。
        // 侧边栏不单独入口——它是「口径台账」页内 tab（见 components/GovLedgerTabs.vue）。
        path: 'gov/calc-params',
        name: 'gov-calc-params',
        component: () => import('@/views/gov/CalcParamView.vue'),
        meta: { title: '计算参数台账', perms: ['governance'] },
      },
      {
        path: 'admin',
        name: 'admin',
        component: () => import('@/views/AdminView.vue'),
        meta: { title: '系统管理', roles: ['ADMIN'] },
      },
      { path: 'settings', name: 'settings', component: () => import('@/views/SettingsView.vue'), meta: { title: '设置' } },
    ],
  },
  { path: '/:pathMatch(.*)*', redirect: '/workbench' },
]

const router = createRouter({
  history: createWebHashHistory(),
  routes,
})

/**
 * 会话彻底失效（令牌无效 / 账号被禁用 / 续期失败）时由 http 层回调：
 * 清空内存令牌并回登录页 —— 「禁用即时生效」在客户端的落地。
 */
setSessionExpiredHandler(() => {
  const auth = useAuthStore()
  const wasLoggedIn = auth.isLoggedIn
  auth.reset()
  const route = router.currentRoute.value
  if (route.meta.public || route.name === 'login') return
  if (wasLoggedIn) toast('登录状态已失效，请重新登录', 'warn')
  void router.push({ name: 'login' })
})

/**
 * 全局前置守卫。
 *
 * <p><b>必须先 await 会话恢复</b>：浏览器刷新后 Pinia 是全新实例，不等
 * `bootstrap()` 完成就判定 `isLoggedIn`，会把刚刷新的人当成未登录踢回登录页
 * —— 这正是「F5 就掉登录」的原因。`bootstrap()` 只真正跑一次，后续导航是空等。
 */
router.beforeEach(async (to) => {
  const auth = useAuthStore()
  await auth.bootstrap()

  // 未登录只能访问公开页
  if (!to.meta.public && !auth.isLoggedIn) {
    return { name: 'login' }
  }
  // 已登录访问登录页 → 回工作台
  if (to.meta.public && auth.isLoggedIn) {
    return { name: 'workbench' }
  }
  // 角色限制（体验层；服务端仍会逐接口校验）
  const roles = to.meta.roles as string[] | undefined
  if (roles && !roles.includes(auth.role)) {
    toast('当前身份无权访问该页面', 'warn')
    return { name: 'workbench' }
  }
  // 权限点限制（体验层；服务端仍会逐接口校验）
  const perms = to.meta.perms as string[] | undefined
  if (perms && !perms.every((p) => auth.hasPerm(p))) {
    toast('当前身份无权访问该页面', 'warn')
    return { name: 'workbench' }
  }
  // 任一权限点满足即可（如运维审计：audit 或 opsaudit）
  const anyPerms = to.meta.anyPerms as string[] | undefined
  if (anyPerms && !anyPerms.some((p) => auth.hasPerm(p))) {
    toast('当前身份无权访问该页面', 'warn')
    return { name: 'workbench' }
  }
  return true
})

export default router
