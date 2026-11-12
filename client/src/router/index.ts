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
      { path: 'grants/apply', name: 'grant-apply', component: () => import('@/views/grants/GrantApplyView.vue'), meta: { title: '申请授权' } },
      {
        path: 'grants/approvals',
        name: 'grant-approvals',
        component: () => import('@/views/grants/GrantApprovalsView.vue'),
        meta: { title: '授权审批', roles: ['AUDITOR', 'ADMIN'] },
      },
      {
        path: 'grants/requests/:id',
        name: 'grant-detail',
        component: () => import('@/views/grants/GrantDetailView.vue'),
        meta: { title: '授权申请详情', roles: ['AUDITOR', 'ADMIN'] },
      },
      {
        path: 'audit',
        name: 'audit',
        component: () => import('@/views/AuditView.vue'),
        meta: { title: '审计日志', roles: ['AUDITOR', 'ADMIN'] },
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

router.beforeEach((to) => {
  const auth = useAuthStore()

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
  return true
})

export default router
