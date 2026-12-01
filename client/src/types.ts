/**
 * 全局类型定义
 * 注意：这些类型是「前端契约」，将来服务端 OpenAPI 对齐时以此为准同步；
 * 字段命名刻意贴近需求文档与数据库设计，方便与 DBA 的建表对齐。
 */

/** 授权等级：RO=只读，L3=单行级，L2=行集级，L1=表级 */
export type Level = 'RO' | 'L3' | 'L2' | 'L1'

/** 可写集合的实现方式 */
export type ScopeKind = 'VIEW' | 'RLS' | 'TEMPLATE' | 'TABLE'

/** 数据源分级 */
export type DsTier = 'L1' | 'L2' | 'L3'

/** 语句分类结果 */
export interface Statement {
  sql: string
  /** SELECT / UPDATE / DELETE / INSERT / DDL / UNKNOWN */
  type: string
  readonly: boolean
}

/** 单条判定依据 */
export interface Hit {
  code: string
  sev: 'err' | 'warn' | 'tip' | 'ok'
  text: string
}

/** 谓词判定结果 */
export interface ScopeJudgement {
  kind: 'none' | 'true' | 'approx' | 'or' | 'normal'
  label: string
  parts?: string[]
}

/** 单语句评估结果 */
export interface StmtAssessment {
  type: string
  sql: string
  table: string
  where: string
  scope: ScopeJudgement | null
  level: Level
  blast: string
  est: number | null
  hits: Hit[]
  readonly: boolean
}

/** 多语句汇总评估结果 */
export interface Assessment {
  stmts: StmtAssessment[]
  level: Level
  est: number | null
  table: string
  hits: Hit[]
  writeCount: number
  scope: ScopeJudgement | null
  blast: string
}

/** 授权（Grant）：批的是一个「可写集合」 */
export interface Grant {
  id: string
  subject: string
  dept: string
  ds: string
  op: string
  table: string
  scopeKind: ScopeKind
  scopeName: string
  scopeDesc: string
  scopeCol?: string
  scopeVal?: string
  tmpl?: string
  maxRows: number
  level: Level
  from: string
  to: string
  autoApprove: boolean
  /** APPROVED / PENDING / EXPIRED / REVOKED / SUSPENDED */
  status: string
  used: number
  lastUsed: string
  grantedBy: string
  approvedAt: string
  reason: string
}

/** 授权申请单 */
export interface GrantRequest {
  id: string
  subject: string
  dept: string
  ds: string
  op: string
  table: string
  scopeKind: ScopeKind
  scopeName: string
  scopeDesc: string
  scopeCol?: string
  scopeVal?: string
  tmpl?: string
  sql: string
  maxRows: number
  level: Level
  from: string
  to: string
  autoApprove: boolean
  reason: string
  /** PENDING / APPROVED / REJECTED / EXPIRED / REVOKED */
  status: string
  submittedAt: string
  approver: string
  level2: string
  auto: boolean
  flow: FlowItem[]
}

/** 工单流转记录项 */
export interface FlowItem {
  t: string
  u: string
  a: string
  cls: string
  note: string
}

/** 会签进度项 */
export interface Approval {
  /** ok = 通过，no = 驳回 */
  r: 'ok' | 'no'
  note: string
  at: string
}

/** 单条 SQL 的执行结果 */
export interface SqlExec {
  status: string
  rows: number | null
  dur?: string
  err?: string
}

export interface TicketSql {
  type: string
  est: string
  text: string
  exec?: SqlExec
}

/** 变更工单 */
export interface Ticket {
  no: string
  title: string
  ds: string
  submitter: string
  risk: 'HIGH' | 'MID' | 'LOW'
  /** DRAFT / PENDING / APPROVED / EXECUTING / SUCCESS / REJECTED / FAILED / CANCELED */
  status: string
  createdAt: string
  auditors: string[]
  /** 会签进度：姓名 → 意见 */
  approvals: Record<string, Approval>
  reason: string
  expect: string
  risks: string[]
  level: Level
  blast: string
  grantId: string
  sqls: TicketSql[]
  flow: FlowItem[]
  autoApproved?: boolean
  auditor?: string
  /** 执行前备份快照（P0.5 备份与回滚） */
  backup?: TicketBackup
}

/** 执行前备份快照 */
export interface TicketBackup {
  method: string
  snapshotId: string
  rows: number
  rollbackSql: string
  expireAt: string
}

/** 审计日志条目（来源 CLIENT=客户端上报 / DB=数据库侧采集 / SERVER=服务端记录） */
export interface AuditLog {
  ts: string
  user: string
  dept: string
  action: string
  ds: string
  detail: string
  ip: string
  source: 'CLIENT' | 'DB' | 'SERVER'
}

/** 当前登录用户 */
export interface CurrentUser {
  key: string
  name: string
  dept: string
  roleTxt: string
  role: string
}

/**
 * 服务端用户档案（`/api/v1/me` 与 `TokenResponse.user`）
 *
 * 服务端 Jackson 配置 `default-property-inclusion: non_null`，空字段可能整个缺失，
 * 因此除 `name` 外一律按可选处理。
 */
export interface UserProfile {
  /** 企微 UserID（旧系统共享表可能为空） */
  key?: string | null
  name: string
  dept?: string | null
  /** 角色显示名（多角色用「、」连接） */
  roleTxt?: string
  /** 最高角色 code：ADMIN > AUDITOR > USER，零角色为空串 */
  role?: string
  /** 全部角色 code（可叠加） */
  roles?: string[]
  /** 功能权限点短码（wb/export/submit/approve/audit/usermgr/role/grant/ds/auditor/cfg/opsaudit/governance） */
  perms?: string[]
  /** 平台要求的最低客户端版本 */
  minClientVersion?: string
}

/**
 * 版本强控（`40304`）下发的结构化策略。
 *
 * <p>服务端 {@code infocenter.versionPolicyData(...)} 产出，登录接口与 JWT 过滤器两处一致。
 * 只为一句 msg 的话，用户被拦下来既不知道该升到哪版，也没法自助下载。
 */
export interface ClientVersionPolicy {
  /** 客户端当前上报的版本 */
  currentVersion?: string
  /** 最低可用版本 */
  minVersion?: string
  /** 最新安装包下载地址（可能未配置） */
  downloadUrl?: string
  /** 新版本说明 */
  releaseNote?: string
}

/** 登录 / 续期响应 */
export interface TokenResponse {
  accessToken: string
  refreshToken: string
  tokenType: string
  /** 访问令牌有效期（秒） */
  expiresIn: number
  user: UserProfile
}

/** 字典条目（文案 + 颜色） */
export interface DictItem {
  t: string
  c: string
}

/** 服务端统一响应包装（与 `ApiResponse` 一致：code=0 为成功） */
export interface ApiResult<T> {
  code: number
  msg: string
  data: T
}
