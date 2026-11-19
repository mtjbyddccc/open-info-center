/**
 * api/session.ts · 会话令牌仓
 *
 * <p><b>存储策略（2026-11-19 调整）</b>：令牌原来只放内存，导致浏览器里按下 F5
 * 刷新就掉回登录页 —— 内网客户端虽不常刷新，但开发与排查时几乎每次都要重登。
 *
 * <p>改为 **内存 + `sessionStorage` 双写**：
 * <ul>
 *   <li>`sessionStorage` 的生命周期正好是「标签页 / 窗口」：刷新不丢，**关窗即清**，
 *       与「App 关闭即销毁凭证」的安全假设完全一致；</li>
 *   <li>不写 `localStorage`（跨会话长期驻留），也不写磁盘 —— 关掉客户端凭据就没了。</li>
 * </ul>
 *
 * <p>`sessionStorage` 不可用时（隐私模式、部分 `file://` 环境会抛异常）
 * 静默退化为纯内存，不阻断登录。
 */

export interface TokenBundle {
  accessToken: string
  refreshToken: string
  tokenType?: string
  /** 访问令牌有效期（秒），服务端默认 1800 */
  expiresIn: number
}

/** 令牌获得方式（当前只有账号密码登录） */
export type SessionMode = 'password' | ''

interface State {
  accessToken: string | null
  refreshToken: string | null
  /** 访问令牌到期时间戳（ms） */
  expiresAt: number
  /** 令牌由哪种方式获得：账号密码 / dev-login / 企微票据 */
  mode: SessionMode
}

const STORAGE_KEY = 'infocenter.session'

const state: State = {
  accessToken: null,
  refreshToken: null,
  expiresAt: 0,
  mode: '',
}

/**
 * 取可用的 sessionStorage。
 *
 * <p>不直接 `window.sessionStorage` 是因为它在某些受限环境（隐私模式 / 沙箱 iframe）
 * 里访问属性本身就会抛 SecurityError，`try` 探测一次比在每个调用点兜异常干净。
 */
function storage(): Storage | null {
  try {
    const s = window.sessionStorage
    const probe = '__ic_probe__'
    s.setItem(probe, '1')
    s.removeItem(probe)
    return s
  } catch {
    return null
  }
}

/** 把当前内存态同步到 sessionStorage（无会话则删除条目） */
function persist(): void {
  const s = storage()
  if (!s) return
  try {
    if (!state.accessToken && !state.refreshToken) {
      s.removeItem(STORAGE_KEY)
      return
    }
    s.setItem(
      STORAGE_KEY,
      JSON.stringify({
        accessToken: state.accessToken,
        refreshToken: state.refreshToken,
        expiresAt: state.expiresAt,
        mode: state.mode,
      }),
    )
  } catch {
    /* 配额满 / 被禁用：退化为纯内存，不影响本次登录 */
  }
}

/**
 * 从 sessionStorage 恢复令牌（页面刷新后由 auth store 的 bootstrap 调用）。
 *
 * <p>只恢复「令牌」，用户档案（姓名 / 角色 / 权限点）必须重新向服务端取 ——
 * 缓存档案会在角色被回收后继续放行菜单，那份数据只有服务端说了算。
 *
 * @returns 是否恢复出了可用于续期的令牌
 */
export function restoreSession(): boolean {
  const s = storage()
  if (!s) return false
  const raw = s.getItem(STORAGE_KEY)
  if (!raw) return false
  try {
    const saved = JSON.parse(raw) as Partial<State>
    if (!saved || (!saved.accessToken && !saved.refreshToken)) return false
    state.accessToken = saved.accessToken ?? null
    state.refreshToken = saved.refreshToken ?? null
    state.expiresAt = typeof saved.expiresAt === 'number' ? saved.expiresAt : 0
    state.mode = saved.mode === 'password' ? 'password' : ''
    return true
  } catch {
    // 内容被篡改或版本不兼容：直接丢弃，让用户重新登录
    s.removeItem(STORAGE_KEY)
    return false
  }
}

export const tokens = {
  get accessToken(): string | null {
    return state.accessToken
  },
  get refreshToken(): string | null {
    return state.refreshToken
  },
  /** 访问令牌到期时间戳（ms）；0 表示无会话 */
  get expiresAt(): number {
    return state.expiresAt
  },
  get mode(): SessionMode {
    return state.mode
  },
  /** 是否已过期（留 10 秒时钟偏差余量） */
  isExpired(skewMs = 10_000): boolean {
    return !state.accessToken || Date.now() + skewMs >= state.expiresAt
  },
  set(bundle: TokenBundle, mode: SessionMode): void {
    state.accessToken = bundle.accessToken
    state.refreshToken = bundle.refreshToken
    state.expiresAt = Date.now() + Math.max(1, bundle.expiresIn) * 1000
    state.mode = mode
    persist()
  },
  /** 仅更新到期时间（续期后不换令牌体时用；当前续期会整体 set） */
  touch(expiresIn: number): void {
    state.expiresAt = Date.now() + Math.max(1, expiresIn) * 1000
    persist()
  },
  clear(): void {
    state.accessToken = null
    state.refreshToken = null
    state.expiresAt = 0
    state.mode = ''
    persist()
  },
}

