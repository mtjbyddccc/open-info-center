/**
 * api/session.ts · 内存令牌仓
 *
 * ⚠️ 安全红线（见 `TokenResponse.java` 注释）：
 * 访问令牌 / 刷新令牌 **只放内存**，不写 localStorage、不写磁盘。
 * 「App 关闭即销毁凭证」是本方案的核心安全假设 —— 因此刷新页面后必然回到登录页。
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

const state: State = {
  accessToken: null,
  refreshToken: null,
  expiresAt: 0,
  mode: '',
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
  },
  clear(): void {
    state.accessToken = null
    state.refreshToken = null
    state.expiresAt = 0
    state.mode = ''
  },
}
