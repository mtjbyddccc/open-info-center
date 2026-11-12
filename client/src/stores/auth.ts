/**
 * useAuthStore · 登录态、角色与权限点（对接服务端认证域）
 *
 * 会话语义（对齐 selftest/01-登录与会话.md 与 AuthService）：
 *  - 无状态 JWT：令牌只存内存（`api/session.ts`），刷新页面/关闭 App 即失效
 *  - 静默续期：在访问令牌到期前自动 refresh，用户无感；续期会重新拉角色，回收即时生效
 *  - 禁用即时生效：服务端返回 40103 时由 `api/http.ts` 统一清会话并回登录页
 *
 * 角色/权限点只决定「能用哪些功能」（菜单可见性），是体验层；
 * 真正的权限校验在服务端逐接口进行。
 */
import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import type { CurrentUser, TokenResponse, UserProfile } from '@/types'
import authApi from '@/api/auth'
import { ApiError, notifySessionExpired, setRefreshHandler } from '@/api/http'
import { tokens, type SessionMode } from '@/api/session'

const ROLE_LABEL: Record<string, string> = {
  USER: '普通用户',
  AUDITOR: '审核人',
  ADMIN: '管理员',
}

/** 服务端档案 → 客户端 CurrentUser（`key` 缺失时退回姓名） */
function toCurrentUser(profile: UserProfile): CurrentUser {
  const roles = profile.roles ?? []
  const role = profile.role
    || (roles.includes('ADMIN') ? 'ADMIN' : roles.includes('AUDITOR') ? 'AUDITOR' : roles[0] || '')
  const roleTxt = profile.roleTxt || roles.map((r) => ROLE_LABEL[r] || r).join('、')
  return {
    key: profile.key || profile.name,
    name: profile.name,
    dept: profile.dept || '—',
    roleTxt: roleTxt || '未分配角色',
    role,
  }
}

function toMessage(err: unknown): string {
  if (err instanceof ApiError) return err.message
  if (err instanceof Error) return err.message
  return '登录失败，请稍后重试'
}

export const useAuthStore = defineStore('auth', () => {
  const currentUser = ref<CurrentUser | null>(null)
  /** 服务端完整档案（roles / perms / minClientVersion） */
  const profile = ref<UserProfile | null>(null)
  const loading = ref(false)
  const refreshing = ref(false)
  /** 最近一次失败提示（登录页直接展示） */
  const error = ref('')
  /** 中心服务连通性：null=未探测 */
  const online = ref<boolean | null>(null)
  /** 访问令牌到期时间戳（ms），设置页展示用 */
  const expiresAt = ref(0)
  /** 令牌获得方式：password / dev-login / 企微票据 */
  const sessionMode = ref<SessionMode>('')

  let refreshTimer: ReturnType<typeof setTimeout> | null = null

  const isLoggedIn = computed(() => currentUser.value !== null)
  const role = computed(() => currentUser.value?.role || '')
  const roles = computed(() => profile.value?.roles ?? [])
  const perms = computed(() => profile.value?.perms ?? [])
  const isAuditor = computed(
    () => role.value === 'AUDITOR' || role.value === 'ADMIN' || perms.value.includes('approve'),
  )
  const isAdmin = computed(() => role.value === 'ADMIN' || perms.value.includes('usermgr'))
  const canQuery = computed(() => isLoggedIn.value && perms.value.includes('wb'))
  const canAudit = computed(() => perms.value.includes('audit'))

  function hasPerm(perm: string): boolean {
    return perms.value.includes(perm)
  }

  /* ---------------- 令牌落地与静默续期 ---------------- */

  function clearRefreshTimer(): void {
    if (refreshTimer) {
      clearTimeout(refreshTimer)
      refreshTimer = null
    }
  }

  function scheduleRefresh(expiresInSeconds: number): void {
    clearRefreshTimer()
    // 提前 20%（最多 5 分钟、至少 30 秒）续期，避免到期边界抖动
    const lead = Math.min(300, Math.max(30, Math.floor(expiresInSeconds * 0.2)))
    const delayMs = Math.max(30, expiresInSeconds - lead) * 1000
    refreshTimer = setTimeout(() => {
      void silentRefresh().catch(() => {
        /* 失败已由 http 层统一清会话并回登录页 */
      })
    }, delayMs)
  }

  function applyToken(res: TokenResponse, mode: SessionMode): void {
    tokens.set(
      {
        accessToken: res.accessToken,
        refreshToken: res.refreshToken,
        tokenType: res.tokenType,
        expiresIn: res.expiresIn,
      },
      mode,
    )
    profile.value = res.user
    currentUser.value = toCurrentUser(res.user)
    expiresAt.value = tokens.expiresAt
    sessionMode.value = mode
    error.value = ''
    scheduleRefresh(res.expiresIn)
  }

  /** 静默续期（续期后角色/权限点以服务端最新为准） */
  async function silentRefresh(): Promise<void> {
    const refreshToken = tokens.refreshToken
    if (!refreshToken) {
      notifySessionExpired()
      throw new ApiError(40104, '登录状态已过期，请重新登录', 401)
    }
    refreshing.value = true
    try {
      const res = await authApi.refresh(refreshToken)
      // 续期保持原登录方式不变（当前只有账号密码登录）
      applyToken(res, tokens.mode || 'password')
    } catch (err) {
      // 刷新令牌失效 / 账号被禁用：清会话并回登录页（由路由层注册的处理器完成）
      notifySessionExpired()
      throw err
    } finally {
      refreshing.value = false
    }
  }

  /** 清空登录态（令牌只存内存，这里即"销毁凭证"） */
  function reset(): void {
    clearRefreshTimer()
    tokens.clear()
    profile.value = null
    currentUser.value = null
    expiresAt.value = 0
    sessionMode.value = ''
    error.value = ''
  }

  /* ---------------- 登录 / 登出 ---------------- */

  /**
   * 账号密码登录（内网部署主路径）。
   *
   * 口令校验在服务端（旧系统 BCrypt），客户端全程不存储密码。
   * 服务端连错 5 次会锁定 5 分钟（42901），提示直接透传。
   */
  async function login(username: string, password: string): Promise<CurrentUser | null> {
    loading.value = true
    error.value = ''
    try {
      const res = await authApi.login(username, password)
      applyToken(res, 'password')
      return currentUser.value
    } catch (err) {
      error.value = toMessage(err)
      throw err
    } finally {
      loading.value = false
    }
  }

  /**
   * 登出：服务端只留痕（无会话可吊销），客户端销毁内存凭证。
   * 服务端失败不阻断本地登出。
   */
  async function logout(): Promise<void> {
    if (tokens.accessToken) {
      try {
        await authApi.logout()
      } catch {
        /* 审计留痕失败不影响本地销毁凭证 */
      }
    }
    reset()
  }

  /** 重新拉取档案（权限点变更后感知，对应 T1.2 菜单依据） */
  async function refreshProfile(): Promise<void> {
    const p = await authApi.me()
    profile.value = p
    currentUser.value = toCurrentUser(p)
  }

  /** 探测中心服务连通性 */
  async function checkServer(): Promise<boolean> {
    try {
      await authApi.ping()
      online.value = true
    } catch {
      online.value = false
    }
    return online.value === true
  }

  // 401 时由 http 层回调本方法续期（每次请求前都会重新读内存令牌）
  setRefreshHandler(silentRefresh)

  return {
    currentUser,
    profile,
    loading,
    refreshing,
    error,
    online,
    expiresAt,
    sessionMode,
    roles,
    perms,
    isLoggedIn,
    role,
    isAuditor,
    isAdmin,
    canQuery,
    canAudit,
    hasPerm,
    login,
    logout,
    reset,
    refreshProfile,
    checkServer,
  }
})
