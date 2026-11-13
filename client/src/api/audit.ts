/**
 * api/audit.ts · 审计检索（S5，对应 `/api/v1/audit/*`）
 *
 * 三张审计表都是 **append-only**：本层只有查询，没有更新/删除。
 * 返回的 `userName / deptName / dsName` 都是**事件发生时的快照**，不是实时关联。
 *
 * 时间语义：`eventTime` 是行为真正发生的时间；`createdAt` 是入库时间。
 * 断网补报时两者可差数小时，检索默认按 `eventTime` 倒序。
 *
 * 契约见 `server/api/04-audit.md`。
 */
import { request } from './http'
import type { PageResult } from './admin'

/** 三表共用的检索参数 */
export interface AuditSearchParams {
  userId?: number
  dsId?: number
  /** yyyy-MM-dd HH:mm:ss，闭区间 */
  timeFrom?: string
  timeTo?: string
  page?: number
  size?: number
}

/** 查询日志的扩展过滤 */
export interface QueryLogParams extends AuditSearchParams {
  tableName?: string
  sqlKeyword?: string
  isSlow?: boolean
  isTimeout?: boolean
  /** CLIENT / DB / RECONCILED */
  source?: string
}

/** 变更日志的扩展过滤 */
export interface ChangeLogParams extends AuditSearchParams {
  /** LOGIN / TICKET / PERMISSION / GRANT / DATASOURCE / POLICY / AUDITOR */
  category?: string
  action?: string
  bizType?: string
  /** 传工单号可看完整生命周期 */
  bizNo?: string
  operatorRole?: string
}

/** 导出日志的扩展过滤 */
export interface ExportLogParams extends AuditSearchParams {
  tableName?: string
  isApproved?: boolean
}

export interface QueryLogItem {
  id: number
  eventTime: string
  createdAt?: string
  userId?: number | null
  userName?: string | null
  deptName?: string | null
  dsId?: number | null
  dsName?: string | null
  dbType?: string | null
  tableName?: string | null
  sqlText: string
  durationMs?: number | null
  rowCount?: number | null
  scanRows?: number | null
  isSlow: boolean
  isTimeout: boolean
  errorMsg?: string | null
  source?: string | null
  clientVersion?: string | null
  ip?: string | null
}

export interface ChangeLogItem {
  id: number
  eventTime: string
  createdAt?: string
  category?: string | null
  action: string
  bizType?: string | null
  bizId?: number | null
  bizNo?: string | null
  seqNo?: number | null
  userId?: number | null
  userName?: string | null
  deptName?: string | null
  operatorRole?: string | null
  dsId?: number | null
  dsName?: string | null
  fromValue?: string | null
  toValue?: string | null
  detail?: string | null
  extra?: string | null
  ip?: string | null
  clientVersion?: string | null
  source?: string | null
}

export interface ExportLogItem {
  id: number
  eventTime: string
  createdAt?: string
  userId?: number | null
  userName?: string | null
  deptName?: string | null
  dsId?: number | null
  dsName?: string | null
  dbType?: string | null
  tableName?: string | null
  rowCount?: number | null
  columnsJson?: string | null
  fileSha256?: string | null
  fileSize?: number | null
  exportChannel?: string | null
  isApproved: boolean
  approveTicketNo?: string | null
  denyReason?: string | null
  source?: string | null
  ip?: string | null
  clientVersion?: string | null
}

/** 查询串构造（泛型收口，避免各过滤接口都需要索引签名） */
function qs<T extends object>(params: T): string {
  const parts: string[] = []
  for (const [k, v] of Object.entries(params)) {
    if (v === undefined || v === null || v === '') continue
    parts.push(`${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`)
  }
  return parts.length ? `?${parts.join('&')}` : ''
}

export const auditApi = {
  /** 查询日志（谁在什么时候查了哪张表） */
  queryLogs(params: QueryLogParams = {}): Promise<PageResult<QueryLogItem>> {
    return request<PageResult<QueryLogItem>>(`/audit/query-logs${qs(params)}`)
  },

  /** 变更日志（兼工单流转日志；传 bizNo=工单号看全生命周期） */
  changeLogs(params: ChangeLogParams = {}): Promise<PageResult<ChangeLogItem>> {
    return request<PageResult<ChangeLogItem>>(`/audit/change-logs${qs(params)}`)
  },

  /** 导出日志（被拒绝的导出同样有记录） */
  exportLogs(params: ExportLogParams = {}): Promise<PageResult<ExportLogItem>> {
    return request<PageResult<ExportLogItem>>(`/audit/export-logs${qs(params)}`)
  },
}

/** 变更日志分类的中文名（与 AuditCategory 枚举一致） */
export const CATEGORY_LABEL: Record<string, string> = {
  LOGIN: '登录会话',
  TICKET: '工单流转',
  PERMISSION: '角色权限',
  GRANT: '库表授权',
  DATASOURCE: '数据源配置',
  POLICY: '审批策略',
  AUDITOR: '审核人配置',
}

export default auditApi
