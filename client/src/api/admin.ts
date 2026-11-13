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

export interface GrantItem {
  grantId: number
  userId: number
  userName?: string | null
  deptName?: string | null
  dsId: number
  dsName?: string | null
  dsCode?: string | null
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
  dsId: number
  userId: number
  userName?: string | null
  deptName?: string | null
  /** AUDITOR / OWNER */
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
  /** AUDITOR / OWNER */
  auditorKind: string
  isActive?: boolean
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
    page?: number
    size?: number
  } = {}): Promise<PageResult<AdminUserItem>> {
    return request<PageResult<AdminUserItem>>(`/admin/users${qs(params)}`)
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

/** 功能权限点短码 → 中文（与 `ClientPerms.DESCRIPTIONS` 一一对应，共 11 个） */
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
]

export default adminApi
