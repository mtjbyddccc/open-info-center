/**
 * api/query.ts · 查询与导出管控（S4，对应 `/api/v1/query/*`、`/api/v1/exports/*`）
 *
 * 契约见 `server/api/03-query-export.md`。
 *
 * **模型 B 红线**：`/query/run` 只返回数据本身，不含任何连接信息 ——
 * 客户端零直连，SQL 全部由服务端用只读账号代执行。
 *
 * **只读通道**：混入任何非 SELECT 语句整批被拒（42202），变更请走工单。
 */
import { request } from './http'
import type { PageResult } from './admin'

/* ---------------- 查询 ---------------- */

export interface QueryResult {
  cols: string[]
  rows: (string | number | null)[][]
  rowCount: number
  durationMs: number
  /** 是否因 maxRows 被截断 */
  truncated: boolean
  /** 慢查询（>5s） */
  isSlow: boolean
  /** 本条审计日志 ID，对账用 */
  logId: number | null
}

export interface QueryHistoryItem {
  /** 查询发生时间（不是入库时间） */
  eventTime: string
  dsName: string
  /** 数据源分级 L1/L2/L3 */
  dsTier?: string | null
  /** 已截断至 200 字符 */
  sqlText: string
  durationMs: number | null
  rowCount: number | null
  isSlow: boolean
  isTimeout: boolean
}

/** 成本熔断时服务端在错误响应 `data` 里返回的确认凭据 */
export interface CostConfirmPayload {
  confirmRequired: boolean
  estScanRows: number
  /** 一次性令牌，5 分钟有效；携此令牌重发同一 SQL 才会放行 */
  confirmToken: string
  expireInSec: number
}

/**
 * 查询被拦截时服务端下发的「跳转上下文」（V1.3）。
 *
 * <ul>
 *   <li>{@code WRITE_IN_QUERY}（42202）：语句里混了写操作，应去提工单；</li>
 *   <li>{@code SEC_LEVEL_CROSS_CENTER}（42203）：跨部门访问敏感表，需审批；</li>
 * </ul>
 *
 * <p>字段全部可空：老后端或其它错误不带 data，客户端应回退为「手动选库」，
 * 不能因为缺字段而把「去提工单」整个藏掉 —— 用户至少还能自己走建单页。
 */
export interface QueryBlockContext {
  reason: 'WRITE_IN_QUERY' | 'SEC_LEVEL_CROSS_CENTER' | string
  dsId?: number
  dsName?: string
  dbName?: string
  tableName?: string
  /** 命中表的表级分级 L2~L4（仅 SEC_LEVEL_CROSS_CENTER 有） */
  secLevel?: string
}

/** 判断错误响应里的 data 是否是跳转上下文 */
export function asBlockContext(data: unknown): QueryBlockContext | null {
  if (!data || typeof data !== 'object') return null
  const d = data as Record<string, unknown>
  // 成本熔断的 data 有 confirmToken，不是拦截上下文
  if (typeof d.confirmToken === 'string') return null
  if (typeof d.reason !== 'string') return null
  return d as unknown as QueryBlockContext
}

/* ---------------- 导出 ---------------- */

/** ALLOW 直接导出 / NEED_APPROVAL 需走导出审批工单 / DENY 拒绝 */
export type ExportDecision = 'ALLOW' | 'NEED_APPROVAL' | 'DENY'

export interface ExportCheckResult {
  decision: ExportDecision
  threshold: number
  denyReason: string | null
}

export const queryApi = {
  /**
   * 服务端代执行 SELECT。
   *
   * @param confirmToken 成本熔断后的二次确认令牌（首次不带）
   */
  run(dsId: number, sql: string, opts: {
    maxRows?: number
    timeoutSec?: number
    confirmToken?: string
  } = {}): Promise<QueryResult> {
    return request<QueryResult>('/query/run', {
      method: 'POST',
      body: {
        dsId,
        sql,
        maxRows: opts.maxRows,
        timeoutSec: opts.timeoutSec,
        confirmToken: opts.confirmToken,
      },
    })
  },

  /** 当前用户的查询历史（含客户端补报记录） */
  history(page = 1, size = 10): Promise<PageResult<QueryHistoryItem>> {
    return request<PageResult<QueryHistoryItem>>(`/query/history?page=${page}&size=${size}`)
  },

  /** 补报一条查询记录（客户端本地缓存用）；身份字段由服务端补全 */
  reportQuery(payload: {
    eventTime: string
    dsId: number
    tableName?: string | null
    sqlText: string
    durationMs?: number | null
    rowCount?: number | null
    scanRows?: number | null
    isSlow?: boolean
    isTimeout?: boolean
    errorMsg?: string | null
  }): Promise<void> {
    return request<void>('/query/audit', { method: 'POST', body: payload })
  },

  /** 导出前三态决策 */
  checkExport(dsId: number, tableName: string, rowCount: number, columns?: string[]): Promise<ExportCheckResult> {
    return request<ExportCheckResult>('/exports/check', {
      method: 'POST',
      body: { dsId, tableName, rowCount, columns },
    })
  },

  /**
   * 记录导出事件 —— **成功与被拒都要调**。
   *
   * 三种合法情形：
   *  - 未超阈值直接导出：`isApproved=false`、无 `denyReason`
   *  - 审批后导出：`isApproved=true` + `approveTicketNo`
   *  - 被拒留痕：`isApproved=false` + `denyReason` 有值
   */
  reportExport(payload: {
    eventTime: string
    dsId: number
    tableName: string
    rowCount: number
    columns?: string[]
    fileSha256: string
    fileSize?: number | null
    isApproved?: boolean
    approveTicketNo?: string | null
    denyReason?: string | null
  }): Promise<void> {
    return request<void>('/exports', { method: 'POST', body: payload })
  },

  /** 提交导出审批工单（超阈值时必须走） */
  submitExportTicket(payload: {
    dsId: number
    tableName: string
    rowCount: number
    columns?: string[]
    filter?: string | null
    reason: string
    auditorUserIds: number[]
  }): Promise<{ ticketNo: string; bizType: string; status: string }> {
    return request<{ ticketNo: string; bizType: string; status: string }>('/exports/tickets', {
      method: 'POST',
      body: payload,
    })
  },
}

/* ---------------- 工具 ---------------- */

/**
 * 计算字符串的 SHA-256（hex 小写，64 位）。
 *
 * 导出审计要求 `file_sha256` 为 64 位 hex —— 这是「导出文件指纹」，
 * 用于事后证明「审计里记的那次导出，对应的是哪个文件」。
 *
 * 用 Web Crypto 而不是引第三方库：`crypto.subtle` 浏览器与 Electron 都原生支持。
 */
export async function sha256Hex(text: string): Promise<string> {
  const buf = new TextEncoder().encode(text)
  const digest = await crypto.subtle.digest('SHA-256', buf)
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('')
}

export default queryApi
