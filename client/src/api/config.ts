/**
 * api/config.ts · 服务端连接配置（唯一入口）
 *
 * 基址取值优先级：
 *  1. `VITE_API_BASE_URL`（含 `/api/v1`，如 `http://127.0.0.1:8099/api/v1`）
 *  2. Electron 生产形态（页面由 `file://` 加载）→ 本机服务 `http://127.0.0.1:8099/api/v1`
 *  3. 其余（Vite dev / electron:dev）→ `/api/v1`，由 dev server 代理转发（见 vite.config.ts）
 */

/** 协议版本（服务端 `infocenter.min-client-version` 强控，低于 1.0.0 拒绝登录） */
export const CLIENT_VERSION = (import.meta.env.VITE_CLIENT_VERSION || '1.0.0').trim()

function resolveApiBase(): string {
  const fromEnv = (import.meta.env.VITE_API_BASE_URL || '').trim()
  if (fromEnv) return fromEnv.replace(/\/+$/, '')
  if (typeof window !== 'undefined' && window.location.protocol === 'file:') {
    return 'http://127.0.0.1:8099/api/v1'
  }
  return '/api/v1'
}

/** API 基址（已含 `/api/v1`） */
export const API_BASE = resolveApiBase()

/** 是否运行在 Electron 壳内 */
export const IS_ELECTRON = typeof window !== 'undefined' && !!window.infocenter?.isElectron
