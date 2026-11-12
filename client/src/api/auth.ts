/**
 * api/auth.ts · 认证域（对应 `server/api/openapi.yaml` / AuthController）
 *
 * 四条通路：
 *  - `login`    账号密码登录（校验旧系统 `sys_user.password` 的 BCrypt 密文）
 *  - `refresh`  静默续期（服务端重新从库取角色，角色回收即时生效）
 *  - `logout`   服务端无状态，仅写 LOGOUT 审计
 *  - `me`       当前用户档案（roles / perms 驱动客户端菜单）
 *
 * 原企微扫码链路（exchange 换票）与 dev-login 已于 2026-11-12 移除。
 */
import { CLIENT_VERSION } from './config'
import { request, requestPublic } from './http'
import type { UserProfile, TokenResponse } from '@/types'

export const authApi = {
  /**
   * 账号密码登录（唯一登录入口）。
   *
   * 服务端比对旧系统共享表 `sys_user.password`（BCrypt），本项目不自建密码体系。
   * 失败时抛 ApiError：40105=账号或密码错误；42901=锁定中；40304=版本过低；40103=账号禁用。
   */
  login(username: string, password: string): Promise<TokenResponse> {
    return requestPublic('/auth/login', {
      method: 'POST',
      body: { username: username.trim(), password, clientVersion: CLIENT_VERSION },
    })
  },

  /** 静默续期 */
  refresh(refreshToken: string): Promise<TokenResponse> {
    return requestPublic('/auth/refresh', {
      method: 'POST',
      body: { refreshToken, clientVersion: CLIENT_VERSION },
    })
  },

  /** 登出（失败不阻断客户端销毁凭证） */
  logout(): Promise<void> {
    return request<void>('/auth/logout', { method: 'POST', body: {}, retryOnAuthError: false })
  },

  /** 当前用户档案 */
  me(): Promise<UserProfile> {
    return request<UserProfile>('/me')
  },

  /** 存活探测 */
  ping(): Promise<{ status: string; serverTime: string }> {
    return requestPublic('/ping')
  },
}

export default authApi
