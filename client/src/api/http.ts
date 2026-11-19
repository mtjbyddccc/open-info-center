/**
 * api/http.ts · 统一 HTTP 适配器
 *
 * 职责（业务代码不感知 HTTP 细节）：
 *  - 拼基址、注入 `Bearer` 令牌与 `X-Client-Version`
 *  - 拆统一响应体 `{code,msg,data}`：`code===0` 返回 `data`，否则抛 {@link ApiError}
 *  - 40101/40102（令牌缺失/失效）自动静默续期并重试一次
 *  - 续期失败 / 账号被禁用 → 清空内存令牌并通知上层回登录页
 *
 * 依赖方向：http → session（单向）。续期动作由 auth store 注册进来，
 * 避免 http 反向依赖 pinia / 路由。
 */
import { API_BASE, CLIENT_VERSION } from './config'
import { tokens } from './session'

/** 服务端统一响应体 */
interface Envelope<T> {
  code: number
  msg: string
  data?: T
}

/** 业务错误：`code` 为服务端错误码（如 40301），`status` 为 HTTP 状态码 */
export class ApiError extends Error {
  readonly code: number
  readonly status: number

  /**
   * 业务错误可能携带的结构化数据（统一响应体的 `data` 字段）。
   *
   * <p>为什么需要：多数失败只要 msg 就够了，但有些失败**必须带凭据才能继续** ——
   * 典型是成本熔断（`42203` 要回传 `confirmToken`）。不透传的话客户端只能
   * 反复重发同一个必然失败的请求，交互直接卡死。
   */
  readonly data?: unknown

  constructor(code: number, message: string, status: number, data?: unknown) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.status = status
    this.data = data
  }
}

export interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'DELETE'
  /** JSON 请求体；`undefined` 表示无请求体 */
  body?: unknown
  /** 是否携带访问令牌，默认 true */
  auth?: boolean
  /** 令牌失效时是否允许续期重试，默认 true */
  retryOnAuthError?: boolean
  signal?: AbortSignal
}

/** 可以靠续期恢复的错误码：令牌缺失 / 令牌无效 */
const RETRYABLE_AUTH_CODES = new Set([40101, 40102])

/** 客户端版本过低（服务端强制升级闸门） */
const CODE_CLIENT_VERSION_TOO_LOW = 40304

let refreshHandler: (() => Promise<void>) | null = null
let sessionExpiredHandler: (() => void) | null = null
let clientVersionTooLowHandler: ((err: ApiError) => void) | null = null
let refreshing: Promise<void> | null = null

/** 由 auth store 注册：用 refreshToken 换一对新令牌 */
export function setRefreshHandler(fn: (() => Promise<void>) | null): void {
  refreshHandler = fn
}

/** 由路由层注册：会话彻底失效时回登录页 */
export function setSessionExpiredHandler(fn: (() => void) | null): void {
  sessionExpiredHandler = fn
}

/**
 * 由 App 层注册：服务端判定客户端版本过低时弹出「强制升级」窗。
 *
 * <p><b>为什么放在 http 层统一拦</b>：40304 不只在登录时出现 —— 已登录用户在
 * 令牌有效期内继续请求时，JWT 过滤器也会拿版本强控再拦一次。只处理登录接口的话，
 * 用户会看到「点哪都报错」却收不到任何升级指引。
 *
 * <p><b>为什么这里不 "清会话"</b>：清令牌会让后续请求变成 401（令牌缺失），
 * 进而触发「登录状态已失效，请重新登录」—— 但真实原因是版本过低，那条提示会把人带偏，
 * 且用户重登也照样被拒。所以只弹窗，由遮罩拦住所有操作，升级后重启即恢复。
 */
export function setClientVersionTooLowHandler(fn: ((err: ApiError) => void) | null): void {
  clientVersionTooLowHandler = fn
}

/** 供 UI 展示"中心服务在线" */
export function notifySessionExpired(): void {
  tokens.clear()
  sessionExpiredHandler?.()
}

async function send<T>(path: string, options: RequestOptions): Promise<T> {
  const headers: Record<string, string> = {
    Accept: 'application/json',
    'X-Client-Version': CLIENT_VERSION,
  }
  const accessToken = tokens.accessToken
  if (options.auth !== false && accessToken) {
    headers.Authorization = `Bearer ${accessToken}`
  }

  let body: string | undefined
  if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json'
    body = JSON.stringify(options.body)
  }

  let res: Response
  try {
    res = await fetch(`${API_BASE}${path}`, {
      method: options.method ?? 'GET',
      headers,
      body,
      signal: options.signal,
    })
  } catch (err) {
    if (err instanceof DOMException && err.name === 'AbortError') throw err
    throw new ApiError(-1, '无法连接中心服务，请确认服务端已启动', 0)
  }

  const text = await res.text()
  let payload: Envelope<T> | null = null
  if (text) {
    try {
      payload = JSON.parse(text) as Envelope<T>
    } catch {
      throw new ApiError(-1, `服务端返回了非 JSON 响应（HTTP ${res.status}）`, res.status)
    }
  }

  if (!res.ok || (payload && payload.code !== 0)) {
    const code = payload?.code ?? -res.status
    const msg = payload?.msg || `请求失败（HTTP ${res.status}）`
    // 透传 data：成本熔断等场景要把 confirmToken 交给调用方才能继续
    throw new ApiError(code, msg, res.status, payload?.data ?? undefined)
  }
  return (payload?.data ?? undefined) as T
}

async function tryRefresh(): Promise<boolean> {
  if (!refreshHandler || !tokens.refreshToken) return false
  if (!refreshing) {
    refreshing = refreshHandler().finally(() => {
      refreshing = null
    })
  }
  try {
    await refreshing
    return true
  } catch {
    return false
  }
}

/**
 * 发送请求并按统一响应体拆包。
 *
 * @throws {ApiError} 业务失败 / 网络失败 / 未登录
 */
export async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  try {
    return await send<T>(path, options)
  } catch (err) {
    if (!(err instanceof ApiError)) throw err

    // 版本强控：弹「强制升级」窗。
    // 不续期、不重试 —— 版本不够重试一万次也一样被拒；
    // 也不清会话（清令牌会连带出「登录失效」的误导提示）。
    if (err.code === CODE_CLIENT_VERSION_TOO_LOW) {
      clientVersionTooLowHandler?.(err)
      throw err
    }

    const canRetry = options.auth !== false
      && options.retryOnAuthError !== false
      && RETRYABLE_AUTH_CODES.has(err.code)

    if (canRetry && (await tryRefresh())) {
      return send<T>(path, { ...options, retryOnAuthError: false })
    }

    // 会话不可恢复：令牌缺失/失效/账号被禁用
    // 注意：公开接口（auth:false）不做此处理 —— 密码登录失败不能把已有会话踹掉
    if (options.auth !== false && err.status === 401 && err.code !== 40104) {
      notifySessionExpired()
    }
    throw err
  }
}

/** 公开接口（不携带令牌、不触发续期） */
export function requestPublic<T>(path: string, options: Omit<RequestOptions, 'auth' | 'retryOnAuthError'> = {}): Promise<T> {
  return request<T>(path, { ...options, auth: false, retryOnAuthError: false })
}
