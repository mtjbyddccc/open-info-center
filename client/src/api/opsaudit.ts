/**
 * api/opsaudit.ts · 运维操作报备（V14，对应 `/api/v1/ops-audit/*`）
 *
 * 契约见 `server/api/06-ops-gov.md` §1：
 *  - `POST /ops-audit/apply`      提交报备（生成 `biz_type='OPS'` 工单，走既有会签，无执行环节）
 *  - `GET  /ops-audit`            留痕清单（持 `opsaudit` 可见全部；否则服务端强制只看本人）
 *  - `GET  /ops-audit/{id}`       留痕详情（审批快照内嵌；来源工单流转走 `/tickets/{no}/flow`）
 *  - `GET  /ops-audit/auditors`   审核人候选（全平台持 `opsaudit` 权限的在职在用用户）
 *
 * 特点：内容主体是自然语言描述（很多没有 SQL、定位不到具体库），
 * 所以 `dsId` 可空、审核人候选不按库配池。
 */
import { request } from './http'
import type { PageResult } from './admin'
import type { TicketView } from './ticket'

/** 提交报备请求体（字段与后端 `OpsApplyRequest` 一一对应） */
export interface OpsApplyPayload {
  /** 操作标题（如「刷新销售记录广告费」），≤255 */
  opTitle: string
  /** 操作描述（自然语言主体），≤5000 */
  opDesc: string
  /** 实际执行的 SQL（有则附） */
  opSql?: string | null
  /** 目标库（可空：很多操作定位不到库） */
  dsId?: number | null
  /** 操作实际发生时间 `yyyy-MM-dd HH:mm:ss`（可补录，缺省 = 提交时间） */
  opTime?: string | null
  /** 关联工单号，逗号分隔，≤255 */
  relatedTickets?: string | null
  /** 审核人 ≥1 人（服务端逐个校验须持 opsaudit，且不能是提交人本人） */
  auditorUserIds: number[]
}

/** 审核人候选（`GET /ops-audit/auditors`） */
export interface OpsAuditorOption {
  userId: number
  username: string
  name: string | null
  deptName: string | null
}

/** 审批快照（归档时从 ticket_approver 压平，见 OpsAuditService.approverSnapshot） */
export interface OpsApproverSnapshot {
  userId?: number
  userName?: string | null
  /** AUDITOR / OWNER */
  kind?: string | null
  opinion?: string | null
  actedAt?: string | null
  /** 快照 JSON 解析失败时服务端回退的 `{ raw: string }` 原文 */
  raw?: string
}

/** 留痕清单行（`ops_operation_log` + 审批快照） */
export interface OpsLogItem {
  id: number
  ticketId: number | null
  ticketNo: string | null
  opTitle: string
  opDesc: string
  opSql: string | null
  dsId: number | null
  dsName: string | null
  opTime: string | null
  relatedTickets: string | null
  approvers: OpsApproverSnapshot[]
  userId: number | null
  userName: string | null
  deptName: string | null
  ip: string | null
  remark: string | null
  createdAt: string | null
}

export interface OpsListParams {
  dsId?: number
  /** 标题 / 描述模糊匹配 */
  keyword?: string
  /** 按 op_time 区间（yyyy-MM-dd HH:mm:ss） */
  startTime?: string
  endTime?: string
  /**
   * all（默认）/ mine。
   * 无 `opsaudit` 权限时服务端**强制只看本人**（传 all 也被覆盖）。
   */
  scope?: 'all' | 'mine'
  page?: number
  size?: number
}

function qs<T extends object>(params: T): string {
  const parts: string[] = []
  for (const [k, v] of Object.entries(params)) {
    if (v === undefined || v === null || v === '') continue
    parts.push(`${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`)
  }
  return parts.length ? `?${parts.join('&')}` : ''
}

export const opsAuditApi = {
  /** 提交报备：返回 OPS 工单视图（可引导跳工单详情看会签进度） */
  apply(payload: OpsApplyPayload): Promise<TicketView> {
    return request<TicketView>('/ops-audit/apply', { method: 'POST', body: payload })
  },

  /** 审核人候选：全平台持 opsaudit 权限的用户 */
  auditors(): Promise<OpsAuditorOption[]> {
    return request<OpsAuditorOption[]>('/ops-audit/auditors')
  },

  /** 留痕清单（分页） */
  list(params: OpsListParams = {}): Promise<PageResult<OpsLogItem>> {
    return request<PageResult<OpsLogItem>>(`/ops-audit${qs(params)}`)
  },

  /** 留痕详情（申请人或持 opsaudit 者可看，否则 40301） */
  detail(id: number): Promise<OpsLogItem> {
    return request<OpsLogItem>(`/ops-audit/${id}`)
  },
}

export default opsAuditApi
