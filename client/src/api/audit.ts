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
  /** 数据源分级 L1/L2/L3（按 dsId 实时关联，非事件时快照） */
  dsTier?: string | null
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

/** 工单类变更日志附带的语句明细（审计页回看「具体做了哪几条 SQL」） */
export interface AuditTicketSqlItem {
  seqNo: number
  sqlText: string
  /** SELECT / INSERT / UPDATE / DELETE / DDL / OTHER */
  statementType: string | null
  /** READ_ONLY / NORMAL / HIGH_RISK */
  stmtClass: string | null
  targetTable: string | null
  /** PENDING / SUCCESS / FAILED / SKIPPED */
  execStatus: string | null
  affectedRows: number | null
  errorCode: string | null
  errorMsg: string | null
  durationMs: number | null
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
  /** 数据源分级 L1/L2/L3（按 dsId 实时关联） */
  dsTier?: string | null
  fromValue?: string | null
  toValue?: string | null
  detail?: string | null
  extra?: string | null
  /**
   * 工单类（category=TICKET）日志附带的工单语句明细。
   *
   * <p>其它分类（授权 / 角色 / 数据源配置）没有语句，字段缺失；
   * 导出工单同样没有 ticket_sql 行，也是缺失。
   */
  sqls?: AuditTicketSqlItem[]
  /**
   * 工单业务类型（仅 category=TICKET 有值）：
   * CHANGE（SQL 工作台变更）/ EXPORT（导出审批）/ OPS（运维审计报备）/
   * CALIBER（口径台账·指标口径）/ CALC_PARAM（口径台账·计算参数）。
   * 历史行该列可能为 NULL，服务端会用 `ticket.biz_type` 兜底。
   */
  ticketBizType?: string | null
  /**
   * OPS / CALIBER / CALC_PARAM 工单的申请内容（服务端从 `ticket.ops_payload` 解析）。
   *
   * <p>CHANGE 工单看 `sqls`；OPS / CALIBER / CALC_PARAM 工单没有 `ticket_sql` 行，内容全在这里：
   * OPS = `opTitle/opDesc/opSql/opTime/...`；
   * CALIBER = `op(CREATE/UPDATE/DELETE) / metricName / before / after / target / deleteSnapshot`；
   * CALC_PARAM = `op / paramName / before / target / deleteSnapshot`（口径台账·计算参数）。
   */
  payload?: Record<string, unknown> | null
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
  /** 数据源分级 L1/L2/L3（按 dsId 实时关联） */
  dsTier?: string | null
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

/** 审计检索页「人员」筛选的可选项（来自审计表里实际出现过的操作人） */
export interface AuditUserOption {
  userId: number
  userName?: string | null
  deptName?: string | null
}

/**
 * 审计检索页「库 → 表」二级联动下拉的可选项。
 *
 * <p>粒度是「库 + 表」组合：同一个表名可能出现在多个库里，只按表名筛会串库。
 */
export interface AuditTableOption {
  dsId: number
  dsName?: string | null
  /** 数据源分级 L1/L2/L3（按 dsId 实时关联） */
  dsTier?: string | null
  tableName: string
}

export const auditApi = {
  /**
   * 人员筛选选项：三张审计表里实际出现过的操作人。
   *
   * 不用 `/admin/users`：那个接口要 USERMGR 权限，审计员通常没有；
   * 而且只需要「真的产生过审计事件的人」，全量用户会多出一堆无关项。
   */
  users(): Promise<AuditUserOption[]> {
    return request<AuditUserOption[]>('/audit/users')
  },

  /**
   * 库表筛选选项：查询/导出日志里实际出现过的「库 + 表」组合。
   *
   * 不用 `/datasources/{id}/tables`：要 WB 权限且返回全库表，筛审计日志用不上。
   */
  tables(): Promise<AuditTableOption[]> {
    return request<AuditTableOption[]>('/audit/tables')
  },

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

  /**
   * 查询日志批量补报（断网恢复后的唯一批量入口）。
   *
   * **幂等**：`clientBatchId` 是去重键，重试必须用**同一个**值，否则同一批会重复入库。
   * **整批拒收**：批内只要有 1 条指向未授权数据源，整批 40302，不做「好的入库坏的丢弃」。
   */
  batchReportQueryLogs(
    clientBatchId: string,
    logs: AuditQueryLogReport[],
  ): Promise<{ accepted: number; duplicated: number }> {
    return request<{ accepted: number; duplicated: number }>('/audit/query-logs/batch', {
      method: 'POST',
      body: { clientBatchId, logs },
    })
  },

  /**
   * 导出事件上报（与 `queryApi.reportExport` 是同一个后端接口的等价入口）。
   *
   * 导出是合规关键事件，**不排队**：失败须立即重试并向用户提示「导出审计未确认」。
   */
  reportExport(payload: AuditExportLogReport): Promise<void> {
    return request<void>('/audit/exports', { method: 'POST', body: payload })
  },
}

/** 单条查询日志上报体（批量补报的元素） */
export interface AuditQueryLogReport {
  /** 查询发生时间（客户端本地时钟，不能用上报时间代替） */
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
  clientVersion?: string | null
}

/** 导出事件上报体 */
export interface AuditExportLogReport {
  eventTime: string
  dsId: number
  tableName: string
  rowCount: number
  columns?: string[]
  /** 导出文件指纹（64 位 hex） */
  fileSha256: string
  fileSize?: number | null
  isApproved?: boolean
  approveTicketNo?: string | null
  denyReason?: string | null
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
