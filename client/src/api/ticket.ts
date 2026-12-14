/**
 * api/ticket.ts · 工单域（S3，对应 `/api/v1/tickets/*`）
 *
 * 契约见 `server/api/02-tickets.md`。11 个接口全覆盖。
 *
 * **红线**：提交时<b>不要</b>传任何等级 / 审批人数 / 危险项结论 ——
 * 服务端会完整重跑判定链路，客户端预检结果只用于渲染界面。
 *
 * 状态机：`DRAFT → PENDING → APPROVED → EXECUTING → SUCCESS/FAILED`；
 * `PENDING → REJECTED/CANCELED`；`APPROVED → CANCELED`；`FAILED → PENDING`。
 */
import { request } from './http'
import type { PageResult } from './admin'

/* ---------------- 判定预检 ---------------- */

export interface StmtAssessItem {
  seqNo: number
  sqlText: string
  /** SELECT / INSERT / UPDATE / DELETE / DDL / OTHER */
  statementType: string
  /** READ_ONLY / NORMAL / HIGH_RISK */
  stmtClass: string
  targetTable: string
  readTables: string[]
  hasWhere: boolean
  isTautology: boolean
  /** INSERT 等本无 WHERE 子句的语句：true 时「无 WHERE」不构成危险提示 */
  whereNotApplicable: boolean
  /** 命中的表级安全分级 L1~L4；未命中敏感表为 null（与库级 dsTier 是两套体系） */
  securityLevel?: string | null
  estAffectedRows: number | null
  /** R1~R8 */
  dangerRuleCodes: string[]
  whitelistHit: boolean
  judgeDetail: Record<string, unknown> | null
}

export interface Assessment {
  stmts: StmtAssessItem[]
  stmtCount: number
  stmtClass: string
  /** 0=免审批 / 1=单人 / ≥2=会签 */
  minApprovers: number
  requireOwner: boolean
  estAffectedRows: number | null
  estScanRows: number | null
  isFullTable: boolean
  dangerRuleCodes: string[]
  whitelistHit: boolean
  /** 0 = 全部只读，提交会被拒 */
  writeCount: number
  /** 整单命中的最高表级安全分级 L1~L4；未命中敏感表为 null */
  securityLevel?: string | null
}

/* ---------------- 候选审核人 ---------------- */

export interface AuditorOption {
  userId: number
  name: string
  deptName: string | null
  /** AUDITOR / OWNER */
  auditorKind: string
}

export interface AuditorPool {
  minApprovers: number
  requireOwner: boolean
  whitelistEnabled: boolean
  auditors: AuditorOption[]
}

/* ---------------- 列表 / 详情 ---------------- */

export interface TicketListItem {
  ticketNo: string
  bizType: string
  title: string
  dsName: string
  /** 数据源分级 L1/L2/L3 */
  dsTier?: string | null
  submitterName: string
  status: string
  stmtClass: string
  approverCount: number
  approvedCount: number
  rejectedCount: number
  myApprovalStatus: string | null
  createdAt: string
}

export interface UserSnapshot {
  userId: number
  name: string | null
  deptName: string | null
}

export interface ApproverItem {
  userId: number
  name: string | null
  deptName: string | null
  auditorKind: string
  seqNo: number
  status: string
  opinion: string | null
  rejectReasonCode: string | null
  actedAt: string | null
}

export interface TicketSqlItem {
  seqNo: number
  sqlText: string
  stmtTemplate: string | null
  statementType: string
  stmtClass: string
  targetTable: string
  hasWhere: boolean
  isTautology: boolean
  /** INSERT 等本无 WHERE 子句的语句：true 时「无 WHERE」不构成危险提示 */
  whereNotApplicable: boolean
  /** 命中的表级安全分级 L1~L4（提交时快照，不随清单后续改动回溯） */
  securityLevel?: string | null
  estAffectedRows: number | null
  estScanRows: number | null
  dangerRuleCodes: string[]
  /** PENDING / SUCCESS / FAILED / SKIPPED */
  execStatus: string
  affectedRows: number | null
  errorCode: string | null
  errorMsg: string | null
  executedAt: string | null
  durationMs: number | null
}

export interface TicketView {
  ticketNo: string
  bizType: string
  dsId: number
  dsName: string
  /** 数据源分级 L1/L2/L3 */
  dsTier?: string | null
  dbType: string | null
  title: string
  reason: string
  status: string
  submitter: UserSnapshot
  stmtClass: string
  minApprovers: number
  requireOwner: boolean
  estAffectedRows: number | null
  estScanRows: number | null
  isFullTable: boolean
  dangerSnapshot: Record<string, unknown> | null
  exportPayload: Record<string, unknown> | null
  /**
   * 申请内容快照（`ticket.ops_payload` 解析后），仅 OPS / CALIBER / CALC_PARAM 工单有值：
   * CALIBER = `op(CREATE/UPDATE/DELETE) / metricName / before / after / target / deleteSnapshot`；
   * CALC_PARAM = `op / paramName / before / target / deleteSnapshot`；OPS = `opTitle/opDesc/opSql/opTime…`。
   */
  opsPayload?: Record<string, unknown> | null
  expectExecAt: string | null
  submittedAt: string | null
  approvedAt: string | null
  executedAt: string | null
  execBatchNo: number
  revokedAt: string | null
  revokedBy: number | null
  errorMsg: string | null
  approvers: ApproverItem[]
  sqls: TicketSqlItem[]
  createdAt: string
  updatedAt: string
}

export interface FlowItem {
  seqNo: number
  eventTime: string
  action: string
  /** 系统动作时为 null */
  operatorName: string | null
  /** USER / AUDITOR / ADMIN / SYSTEM */
  operatorRole: string
  fromValue: string | null
  toValue: string | null
  detail: string | null
  extra: Record<string, unknown> | null
}

/* ---------------- 提交参数 ---------------- */

export interface SubmitTicketPayload {
  dsId: number
  title: string
  reason: string
  sql: string
  auditorUserIds: number[]
  expectExecAt?: string
  /** V1.4：多语句开关，默认 false（整段按单条语句判定）；必须与预检值一致 */
  multiStatement?: boolean
  /** V1.4：多语句分隔符，multiStatement=true 时必填 */
  delimiter?: string
}

/**
 * 重新提审请求体（V1.4，字段全部可选）。
 *
 * <p>只传 `{}` = 旧行为（原语句重走会签）；传了 `sql` 就按新语句重跑判定，
 * 此时审核人人数按**新判定**校验。
 */
export interface ResubmitPayload {
  sql?: string
  multiStatement?: boolean
  delimiter?: string | null
  title?: string
  reason?: string
  auditorUserIds?: number[]
}

function qs(params: Record<string, unknown>): string {
  const parts: string[] = []
  for (const [k, v] of Object.entries(params)) {
    if (v === undefined || v === null || v === '') continue
    parts.push(`${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`)
  }
  return parts.length ? `?${parts.join('&')}` : ''
}

export const ticketApi = {
  /** 判定预检（不落库，纯计算） */
  assess(dsId: number, sql: string, multiStatement?: boolean, delimiter?: string | null): Promise<Assessment> {
    return request<Assessment>('/tickets/assess', {
      method: 'POST',
      body: { dsId, sql, multiStatement: multiStatement ?? false, delimiter: multiStatement ? delimiter : null },
    })
  },

  /** 提交工单 */
  submit(payload: SubmitTicketPayload): Promise<TicketView> {
    return request<TicketView>('/tickets', { method: 'POST', body: payload })
  },

  /** 提单前候选审核人池（已排除提交人本人） */
  auditors(dsId: number): Promise<AuditorPool> {
    return request<AuditorPool>(`/datasources/${dsId}/auditors`)
  },

  /**
   * 工单列表。
   *
   * @param scope mine（默认，我提交的）/ pending（待我审核）/ all（需 approve 权限）
   */
  list(params: {
    scope?: 'mine' | 'pending' | 'all'
    status?: string
    dsId?: number
    bizType?: string
    page?: number
    size?: number
  } = {}): Promise<PageResult<TicketListItem>> {
    return request<PageResult<TicketListItem>>(`/tickets${qs(params)}`)
  },

  detail(ticketNo: string): Promise<TicketView> {
    return request<TicketView>(`/tickets/${encodeURIComponent(ticketNo)}`)
  },

  /** 审批；驳回时 opinion 与 rejectReasonCode 均为必填 */
  approve(
    ticketNo: string,
    decision: 'APPROVED' | 'REJECTED',
    opinion?: string,
    rejectReasonCode?: string,
  ): Promise<TicketView> {
    return request<TicketView>(`/tickets/${encodeURIComponent(ticketNo)}/approve`, {
      method: 'POST',
      body: { decision, opinion, rejectReasonCode },
    })
  },

  cancel(ticketNo: string): Promise<TicketView> {
    return request<TicketView>(`/tickets/${encodeURIComponent(ticketNo)}/cancel`, {
      method: 'POST',
      body: {},
    })
  },

  execute(ticketNo: string): Promise<TicketView> {
    return request<TicketView>(`/tickets/${encodeURIComponent(ticketNo)}/execute`, {
      method: 'POST',
      body: {},
    })
  },

  /** 执行失败后重新提审（会签重置；可带新 SQL / 标题 / 原因 / 审核人） */
  resubmit(ticketNo: string, payload: ResubmitPayload = {}): Promise<TicketView> {
    return request<TicketView>(`/tickets/${encodeURIComponent(ticketNo)}/resubmit`, {
      method: 'POST',
      body: payload,
    })
  },

  /** 撤销该工单带来的语句放行资格（不改变工单状态） */
  revokeWhitelist(ticketNo: string, reason?: string): Promise<TicketView> {
    return request<TicketView>(`/tickets/${encodeURIComponent(ticketNo)}/revoke-whitelist`, {
      method: 'POST',
      body: { reason },
    })
  },

  /** 流转时间线（数据源为审计变更日志） */
  flow(ticketNo: string): Promise<FlowItem[]> {
    return request<FlowItem[]>(`/tickets/${encodeURIComponent(ticketNo)}/flow`)
  },
}

/* ---------------- 展示字典 ---------------- */

export const TICKET_STATUS: Record<string, { t: string; c: string }> = {
  DRAFT: { t: '草稿', c: 'gray' },
  PENDING: { t: '待审核', c: 'amber' },
  APPROVED: { t: '待执行', c: 'blue' },
  EXECUTING: { t: '执行中', c: 'purple' },
  SUCCESS: { t: '执行成功', c: 'green' },
  FAILED: { t: '执行失败', c: 'red' },
  REJECTED: { t: '已驳回', c: 'red' },
  CANCELED: { t: '已取消', c: 'gray' },
}

export const STMT_CLASS: Record<string, { t: string; c: string }> = {
  READ_ONLY: { t: '只读', c: 'green' },
  NORMAL: { t: '普通', c: 'blue' },
  HIGH_RISK: { t: '高危', c: 'red' },
}

export const APPROVER_STATUS: Record<string, { t: string; c: string }> = {
  PENDING: { t: '待审批', c: 'amber' },
  APPROVED: { t: '已通过', c: 'green' },
  REJECTED: { t: '已驳回', c: 'red' },
  SKIPPED: { t: '已跳过', c: 'gray' },
}

export const EXEC_STATUS: Record<string, { t: string; c: string }> = {
  // PENDING 用「未执行」而不是「待执行」：工单处在「待审核」阶段时语句也未执行，
  // 若叫「待执行」会和工单状态「待执行(APPROVED)」混淆。
  PENDING: { t: '未执行', c: 'gray' },
  SUCCESS: { t: '成功', c: 'green' },
  FAILED: { t: '失败', c: 'red' },
  SKIPPED: { t: '已跳过', c: 'gray' },
}

/** 驳回归因（后端 rejectReasonCode 的合法取值） */
export const REJECT_REASONS = [
  { v: 'SCOPE_TOO_LARGE', t: '影响范围过大' },
  { v: 'REASON_INSUFFICIENT', t: '变更理由不充分' },
  { v: 'TIMING_UNSUITABLE', t: '执行时机不合适' },
  { v: 'USE_SCRIPT', t: '应改用脚本/其他方式' },
  { v: 'OTHER', t: '其他' },
]

/** 危险规则码 → 中文说明 */
export const RULE_LABEL: Record<string, string> = {
  R1: 'UPDATE/DELETE 无 WHERE 或恒真谓词',
  R2: 'DROP / TRUNCATE 破坏性 DDL',
  R3: '影响行数超阈值',
  R4: '单工单语句数超限',
  R5: 'ALTER 删列 / 改列类型',
  R6: 'DELETE 无条件',
  R7: '存储过程 / 动态 SQL（禁止提交）',
  R8: '跨表写（JOIN 写 / INSERT...SELECT）',
  MATRIX_FALLBACK: '审批矩阵缺失，已按高危兜底',
  SEC_LEVEL_RISK: '命中敏感表分级，审批要求按表级就严提升',
}

/**
 * 判断整单是否「一条能识别的语句都没有」。
 *
 * <p><b>为什么需要</b>：服务端解析失败的语句会被 fail-safe 当成 OTHER + 高危
 * （保守设计，避免解析不了就放行）。但这类内容（例如只写了 `*`、半截 SQL）
 * 根本不是可提交的变更 —— 若前端照单全收，会把「高危及需 N 人审批」这种
 * 莫名其妙的结论带到提单页，用户完全不知道自己哪里做错了。
 *
 * <p>只要还有一条能被识别（SELECT/UPDATE/DELETE/INSERT/DDL），就照常走判定；
 * 只有<b>全部</b>都解析失败时才认定是语法问题。
 */
export function isUnparsableStmts(a: { stmts: StmtAssessItem[] } | null | undefined): boolean {
  if (!a || !a.stmts.length) return false
  return a.stmts.every((s) => {
    const d = s.judgeDetail as Record<string, unknown> | null
    return !!d && d.parseFailed === true
  })
}

/** 时间线条目的动作中文 */
export const FLOW_ACTION: Record<string, string> = {
  SUBMIT: '提交工单',
  RESUBMIT: '重新提审',
  APPROVE: '审批通过',
  REJECT: '审批驳回',
  SKIP: '审批人跳过',
  CANCEL: '取消工单',
  EXECUTE: '开始执行',
  EXEC_SUCCESS: '执行成功',
  EXEC_FAIL: '执行失败',
  REVOKE: '撤销放行',
}

export default ticketApi
