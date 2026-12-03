/**
 * api/admin.ts · 管理台（S6，对应 `/api/v1/admin/*`）
 *
 * 覆盖：用户与角色 · 数据源授权 · 审核人候选池。
 * 全部需要对应权限点（`usermgr` / `role` / `grant` / `auditor`），无权限返回 40301。
 *
 * 契约细节见 `server/api/05-admin.md`。
 */
import { request } from './http'

/* ---------------- 类型 ---------------- */

export interface AdminUserItem {
  userId: number
  username: string
  wecomUserid?: string | null
  name: string
  deptName?: string | null
  /** 已掩码（138****5678），PII */
  mobile?: string | null
  /** ACTIVE / DISABLED / LEFT */
  status: string
  roleCodes: string[]
  roleTxt: string
  lastLoginAt?: string | null
  dsGrantCount: number
}

export interface RoleItem {
  roleId: number
  roleCode: string
  roleName: string
  roleType?: string | null
  isLocked: boolean
  description?: string | null
  perms: string[]
}

/** 新建 / 修改角色的请求体 */
export interface RoleUpsertPayload {
  roleCode?: string
  roleName: string
  description?: string
  perms: string[]
  reason: string
}

export interface GrantItem {
  grantId: number
  userId: number
  userName?: string | null
  deptName?: string | null
  dsId: number
  dsName?: string | null
  dsCode?: string | null
  /** 数据源分级 L1/L2/L3 */
  dsTier?: string | null
  /** `*` = 整库 */
  tableName: string
  canQuery: boolean
  canSubmit: boolean
  grantedByName?: string | null
  grantedAt?: string | null
  updatedAt?: string | null
}

export interface DsAuditorItem {
  id: number
  /** 0 = 平台级审核池（运维/口径），>0 = 数据源审核池 */
  dsId: number
  userId: number
  userName?: string | null
  deptName?: string | null
  /** AUDITOR / OWNER（数据源池） / OPSAUDIT（平台·运维审核） / CALIBER（平台·口径审核） */
  auditorKind: string
  isActive: boolean
}

/** 管理视角的数据源（平台纳管全量，非「我能用哪些」） */
export interface DatasourceItem {
  dsId: number
  dsCode: string
  dsName: string
  dbType?: string | null
  host?: string | null
  port?: number | null
  dbName?: string | null
  tier?: string | null
  status?: string | null
  exportRowThreshold?: number | null
  isStmtWhitelistEnabled: boolean
  remark?: string | null
}

export interface PageResult<T> {
  records: T[]
  total: number
  page: number
  size: number
}

export interface GrantUpsertItem {
  userId: number
  dsId: number
  /** `*` = 整库 */
  tableName?: string
  canQuery?: boolean
  canSubmit?: boolean
}

export interface AuditorUpsertItem {
  userId: number
  /** AUDITOR / OWNER（数据源池） / OPSAUDIT / CALIBER（平台级池 dsId=0） */
  auditorKind: string
  isActive?: boolean
}

/** 选人搜索的精简结果（`GET /admin/users/search`，在职在用） */
export interface AdminSearchUser {
  userId: number
  username: string
  name: string | null
  deptName: string | null
}

/** 数据源凭证明细（**不含口令**，口令入库后不可读） */
export interface DsCredentialItem {
  credId: number
  /** RO_READONLY / RW_EXEC / RW_ADMIN */
  credType: string
  username: string
  /** ACTIVE / ROTATING / DISABLED */
  status: string
  lastRotatedAt?: string | null
}

/** 登记 / 修改数据源时的凭证入参（口令只在此处出现一次） */
export interface DsCredentialUpsert {
  /** RO_READONLY / RW_EXEC / RW_ADMIN */
  credType: string
  username: string
  password: string
}

/** 测试连接的临时入参（口令不落库，仅用于本次握手） */
export interface DsTestConnectionRequest {
  dbType: string
  host: string
  port: number
  dbName: string
  username: string
  password: string
}

/**
 * 测试连接结论。
 *
 * <p>`ok=false` 是业务结论（账号错 / 端口不通 / 库名不存在），不是接口失败。
 */
export interface DsTestConnectionResult {
  ok: boolean
  durationMs: number
  /** 连上时的目标库版本 */
  dbVersion?: string | null
  /** 连上时实际使用的账号 */
  username?: string | null
  /** 失败分类：AUTH_FAILED / UNREACHABLE / DB_NOT_FOUND / DRIVER_MISSING / INVALID_PARAM / SQL_ERROR */
  errorType?: string
  /** 驱动原始错误（已截断） */
  errorMsg?: string
  /** 面向管理员的一句话建议 */
  hint?: string
  message: string
}

export interface DsUpsertRequest {
  dsCode: string
  dsName: string
  /** MYSQL / SQLSERVER */
  dbType: string
  host: string
  port: number
  dbName: string
  schemaName?: string | null
  /** L1 / L2 / L3 */
  tier: string
  exportRowThreshold?: number
  isStmtWhitelistEnabled?: boolean
  roIpWhitelist?: string | null
  connectTimeoutSec?: number
  maxConnections?: number
  remark?: string | null
  /** ENABLED / DISABLED；修改时可空 = 不改 */
  status?: string | null
  /** 修改时可空 = 不动凭证；非空按 credType 整体替换口令 */
  credentials?: DsCredentialUpsert[]
  /** L1→L3 跨级变更必填 */
  tierChangeReason?: string | null
  reason: string
}

/** 策略矩阵行（库分级 × 语句类别 → 审批人数） */
export interface PolicyMatrixItem {
  id: number
  /** L1 / L2 / L3 */
  dsTier: string
  /** READ_ONLY / NORMAL / HIGH_RISK */
  stmtClass: string
  /** 0=免审批 / 1=单人 / ≥2=会签 */
  minApprovers: number
  requireOwner: boolean
  notifyAuditors: boolean
  enabled: boolean
  updatedByName?: string | null
  updatedAt?: string | null
}

/* ---------------- 敏感表分级（V12 / 表级安全分级） ---------------- */

/**
 * 表级安全分级清单行。
 *
 * <p><b>与库级 {@link DatasourceItem.tier} 是两套独立体系</b>：
 * 库 tier 表达运维风险（L1/L2/L3），本清单表达数据敏感度（L1~L4）。
 * 判定上「有表级记录以表级为主，没有则按库 tier 现状」。
 */
export interface SecLevelItem {
  id: number
  /** 数据源 id；<b>库未纳管时为 null</b>（台账行，按 dbName 回退匹配） */
  dsId: number | null
  dbName: string
  tableName: string
  tableComment?: string | null
  systemName?: string | null
  /** 最终安全等级 L1~L4（= 分项就高，可上调不可下调） */
  securityLevel: string
  securityLevelDesc?: string | null
  /** 分项依据：null=无，L2/L3/L4=该部分敏感度 */
  hasPersonalInfo?: string | null
  hasSensitiveInfo?: string | null
  hasTradeSecret?: string | null
  securityRemark?: string | null
  centerName?: string | null
  deptCode?: string | null
  /** 运维三件套（预留，本期只存储不判定） */
  opsLevel?: string | null
  opsImpact?: string | null
  opsRecover?: string | null
  /** ACTIVE 参与判定 / DISABLED 停用 */
  status: string
  remark?: string | null
  updatedBy?: number | null
  /** 更新人姓名（服务端批量关联；查不到时为 null，前端退回显示 ID） */
  updatedByName?: string | null
  createdAt?: string | null
  updatedAt?: string | null
}

/** 新增 / 编辑敏感表分级的请求体（编辑时等级只能上调） */
export interface SecLevelUpsertPayload {
  /** 可空 = 台账行（此时 dbName 必填） */
  dsId?: number | null
  dbName?: string | null
  tableName: string
  tableComment?: string | null
  systemName?: string | null
  securityLevel: string
  hasPersonalInfo?: string | null
  hasSensitiveInfo?: string | null
  hasTradeSecret?: string | null
  securityRemark?: string | null
  /** 默认「信息管理中心」 */
  centerName?: string | null
  deptCode?: string | null
  opsLevel?: string | null
  opsImpact?: string | null
  opsRecover?: string | null
  remark?: string | null
}

/** 安全等级徽章配色：L1 灰 / L2 蓝 / L3 橙 / L4 红（与全站 badge 类一致） */
export const SEC_LEVEL_CLASS: Record<string, string> = {
  L1: 'b-gray',
  L2: 'b-blue',
  L3: 'b-amber',
  L4: 'b-red',
}

/** 安全等级中文名（与服务端 `SecurityLevel.getDesc()` 一致） */
export const SEC_LEVEL_LABEL: Record<string, string> = {
  L1: '公开级',
  L2: '内部级',
  L3: '秘密级',
  L4: '机密级',
}

/** 等级序（L1 最低 L4 最高），用于前端取「整单最严」 */
export function secLevelRank(l?: string | null): number {
  return l && SEC_LEVEL_LABEL[l] ? l.charCodeAt(1) - 48 : 0
}

/* ---------------- 工具 ---------------- */

function qs(params: Record<string, unknown>): string {
  const parts: string[] = []
  for (const [k, v] of Object.entries(params)) {
    if (v === undefined || v === null || v === '') continue
    parts.push(`${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`)
  }
  return parts.length ? `?${parts.join('&')}` : ''
}

/* ---------------- API ---------------- */

export const adminApi = {
  /* ---- §2 用户与角色 ---- */

  /** 用户列表（分页，手机号已掩码） */
  listUsers(params: {
    keyword?: string
    deptName?: string
    /** ACTIVE / DISABLED / LEFT */
    status?: string
    roleId?: number
    /** true = 仅有角色的；false = 仅无角色的（不传 = 不过滤） */
    hasRole?: boolean
    /** true = 仅有有效数据源授权的；false = 仅未授权（不传 = 不过滤） */
    hasGrant?: boolean
    page?: number
    size?: number
  } = {}): Promise<PageResult<AdminUserItem>> {
    return request<PageResult<AdminUserItem>>(`/admin/users${qs(params)}`)
  },

  /**
   * 选人搜索（V1.6）：按姓名 / 登录名模糊匹配在职在用账号。
   *
   * <p>选人下拉已改为「一次拉全量 + 前端本地模糊（含拼音）」（见 `core/pinyin.ts`），
   * 本接口保留给需要服务端检索的调用方。
   */
  searchUsers(keyword: string, limit = 20): Promise<AdminSearchUser[]> {
    const kw = keyword.trim()
    if (!kw) return Promise.resolve([])
    return request<AdminSearchUser[]>(`/admin/users/search${qs({ keyword: kw, limit })}`)
  },

  /** 管理员预建档（唯一建档入口） */
  createUser(payload: {
    username: string
    wecomUserid?: string
    name: string
    deptName?: string
    mobile?: string
    roleCodes?: string[]
    reason: string
  }): Promise<AdminUserItem> {
    return request<AdminUserItem>('/admin/users', { method: 'POST', body: payload })
  },

  /** 调整用户角色（全量替换式；空数组 = 清空角色） */
  updateRoles(userId: number, roleCodes: string[], reason: string): Promise<{ roleCodes: string[] }> {
    return request<{ roleCodes: string[] }>(`/admin/users/${userId}/roles`, {
      method: 'POST',
      body: { roleCodes, reason },
    })
  },

  /** 启用 / 禁用（禁用即时生效；LEFT 由源系统维护，不可设置） */
  updateStatus(userId: number, status: 'ACTIVE' | 'DISABLED', reason: string): Promise<{ status: string }> {
    return request<{ status: string }>(`/admin/users/${userId}/status`, {
      method: 'POST',
      body: { status, reason },
    })
  },

  /** 角色清单（含各角色权限点） */
  listRoles(): Promise<RoleItem[]> {
    return request<RoleItem[]>('/admin/roles')
  },

  /**
   * 新建自定义角色。
   *
   * <p>权限点取值必须在 {@link PERM_ORDER} 之内（服务端会再校验一次）；
   * 角色编码是大写字母/数字/下划线，且建好后不可改。
   */
  createRole(payload: RoleUpsertPayload): Promise<RoleItem> {
    return request<RoleItem>('/admin/roles', { method: 'POST', body: payload })
  },

  /** 修改自定义角色（权限点全量替换；系统角色会被服务端拒绝） */
  updateRole(roleId: number, payload: Omit<RoleUpsertPayload, 'roleCode'>): Promise<RoleItem> {
    return request<RoleItem>(`/admin/roles/${roleId}`, { method: 'PUT', body: payload })
  },

  /** 删除自定义角色（仍被用户持有、或系统角色时会被拒绝） */
  deleteRole(roleId: number, reason: string): Promise<{ deleted: boolean }> {
    return request<{ deleted: boolean }>(
      `/admin/roles/${roleId}${qs({ reason: reason || undefined })}`,
      { method: 'DELETE' },
    )
  },

  /* ---- §4 数据源授权 ---- */

  /**
   * 数据源清单（平台纳管全量）。
   *
   * 与 `dsApi.listForCurrentUser` 的区别：那个是「我能用哪些」，这个是「平台纳管了哪些」。
   * 管理员做授权矩阵与审核人配置必须看到全量。
   */
  listDatasources(): Promise<DatasourceItem[]> {
    return request<DatasourceItem[]>('/admin/datasources')
  },

  /* ---- §3 数据源管理（登记 / 修改 / 轮换） ---- */

  /**
   * 登记数据源。
   *
   * 口令在本请求里只出现一次，服务端 AES-256-GCM 加密落库后**不可再读取**，
   * 所以没有「查看口令」接口 —— 忘了只能轮换。
   */
  createDatasource(payload: DsUpsertRequest): Promise<DatasourceItem> {
    return request<DatasourceItem>('/admin/datasources', { method: 'POST', body: payload })
  },

  /**
   * 修改数据源。
   *
   * 三类变更各自留痕：`tier` → TIER_CHANGE（L3↔L1 跨级须给理由）、
   * `isStmtWhitelistEnabled` → WHITELIST_TOGGLE、`status` → STATUS_CHANGE。
   */
  updateDatasource(dsId: number, payload: DsUpsertRequest): Promise<DatasourceItem> {
    return request<DatasourceItem>(`/admin/datasources/${dsId}`, { method: 'PUT', body: payload })
  },

  /** 轮换指定类型凭证的口令（旧口令即刻失效） */
  rotateCredential(
    dsId: number,
    credType: 'RO_READONLY' | 'RW_EXEC' | 'RW_ADMIN',
    newPassword: string,
  ): Promise<{ credType: string; status: string; lastRotatedAt: string }> {
    return request<{ credType: string; status: string; lastRotatedAt: string }>(
      `/admin/datasources/${dsId}/credentials/rotate`,
      { method: 'POST', body: { credType, newPassword } },
    )
  },

  /** 查看某数据源已配置的账号类型与轮换时间（**不含口令**） */
  listCredentials(dsId: number): Promise<DsCredentialItem[]> {
    return request<DsCredentialItem[]>(`/admin/datasources/${dsId}/credentials`)
  },

  /**
   * 测试连接：用表单里的临时参数实际连一次目标库（**不落库、不写审计**）。
   *
   * <p>返回 `ok=false` 是正常的<b>业务结论</b>而非接口错误 ——
   * 「密码错」「端口不通」都要照实告诉管理员，因此不抛异常。
   */
  testConnection(payload: DsTestConnectionRequest): Promise<DsTestConnectionResult> {
    return request<DsTestConnectionResult>('/admin/datasources/test-connection', {
      method: 'POST',
      body: payload,
    })
  },

  /* ---- §6 审批策略矩阵 ---- */

  /** 查看全部 9 行（L1/L2/L3 × READ_ONLY/NORMAL/HIGH_RISK） */
  listPolicyMatrix(): Promise<PolicyMatrixItem[]> {
    return request<PolicyMatrixItem[]>('/admin/policy-matrix')
  },

  /**
   * 逐行修改矩阵。
   *
   * `dsTier / stmtClass` 不可改（组合即唯一键）。服务端硬约束：
   * `minApprovers=0` 仅允许 L1+NORMAL；L3 非只读行必须 ≥2 且 requireOwner。
   */
  updatePolicyRow(
    id: number,
    payload: {
      minApprovers: number
      requireOwner: boolean
      notifyAuditors?: boolean
      enabled?: boolean
      reason: string
    },
  ): Promise<PolicyMatrixItem> {
    return request<PolicyMatrixItem>(`/admin/policy-matrix/${id}`, { method: 'PUT', body: payload })
  },

  /* ---- §7 敏感表分级（V12） ---- */

  /**
   * 分页查询清单。
   *
   * @param dsId 数据源过滤；**-1 = 只看台账行**（ds_id IS NULL，库未纳管）；不传 = 全部
   * @param level L1~L4
   * @param keyword 表名 / 中文名 / 系统名模糊匹配
   */
  listSecLevels(params: {
    dsId?: number
    level?: string
    keyword?: string
    page?: number
    size?: number
  } = {}): Promise<PageResult<SecLevelItem>> {
    return request<PageResult<SecLevelItem>>(`/admin/sec-table-levels${qs(params)}`)
  },

  /** 新增一条分级（唯一键冲突 / 等级低于分项就高 → 42202） */
  createSecLevel(payload: SecLevelUpsertPayload): Promise<SecLevelItem> {
    return request<SecLevelItem>('/admin/sec-table-levels', { method: 'POST', body: payload })
  },

  /** 编辑（等级只能上调，服务端强制） */
  updateSecLevel(id: number, payload: SecLevelUpsertPayload): Promise<SecLevelItem> {
    return request<SecLevelItem>(`/admin/sec-table-levels/${id}`, { method: 'PUT', body: payload })
  },

  /** 启停（幂等）：停用行不参与判定 */
  toggleSecLevel(id: number, status: 'ACTIVE' | 'DISABLED'): Promise<SecLevelItem> {
    return request<SecLevelItem>(`/admin/sec-table-levels/${id}/status`, {
      method: 'PUT',
      body: { status },
    })
  },

  /** 授权清单（分页） */
  listGrants(params: { userId?: number; dsId?: number; page?: number; size?: number } = {}): Promise<PageResult<GrantItem>> {
    return request<PageResult<GrantItem>>(`/admin/grants${qs(params)}`)
  },

  /**
   * 批量设置授权（幂等 upsert）。
   *
   * ⚠️ 联动由服务端强制：`canSubmit=1` 自动开 `canQuery`；`canQuery=0` 自动关 `canSubmit`。
   * 两者都 false 等价于「收回」，行保留供审计追溯。
   */
  updateGrants(items: GrantUpsertItem[], reason: string): Promise<{ updated: number }> {
    return request<{ updated: number }>('/admin/grants', {
      method: 'PUT',
      body: { items, reason },
    })
  },

  /* ---- §5 审核人候选池 ---- */

  /**
   * 审核人候选人：**在职 + 已分配角色**的人（一次请求全量返回）。
   *
   * <p>选人下拉不再自己分页拉 `/admin/users`（1500+ 人 = 8 个请求 + 每页 N+1），
   * 直接拿这个接口的候选（没角色 = 没权限点，加进审核池也履职不了，本来就不该出现）。
   */
  listAuditorCandidates(): Promise<AdminUserItem[]> {
    return request<AdminUserItem[]>('/admin/auditor-candidates')
  },

  /** 查看候选池（含已停用） */
  listAuditors(dsId: number): Promise<DsAuditorItem[]> {
    return request<DsAuditorItem[]>(`/admin/datasources/${dsId}/auditors`)
  },

  /** 调整候选池（全量替换式；未在列表中的置停用，不物理删除） */
  updateAuditors(dsId: number, items: AuditorUpsertItem[], reason: string): Promise<{ changed: number }> {
    return request<{ changed: number }>(`/admin/datasources/${dsId}/auditors`, {
      method: 'PUT',
      body: { items, reason },
    })
  },
}

/** 功能权限点短码 → 中文（与 `ClientPerms.DESCRIPTIONS` 一一对应，共 13 个） */
export const PERM_LABEL: Record<string, string> = {
  wb: 'SQL 工作台（直连查询）',
  export: '结果导出（CSV / Excel）',
  submit: '提交变更工单',
  approve: '审批工单（通过 / 驳回）',
  audit: '审计日志查询',
  usermgr: '用户与角色管理',
  role: '角色权限配置',
  grant: '用户数据源授权',
  ds: '数据源管理',
  auditor: '审核人配置',
  cfg: '系统参数',
  opsaudit: '运维审计（操作报备审核与查看）',
  governance: '数据治理（指标口径台账维护）',
}

/** 权限点展示顺序（与 `ClientPerms.ALL` 一致） */
export const PERM_ORDER = [
  'wb',
  'export',
  'submit',
  'approve',
  'audit',
  'usermgr',
  'role',
  'grant',
  'ds',
  'auditor',
  'cfg',
  'opsaudit',
  'governance',
]

export default adminApi
