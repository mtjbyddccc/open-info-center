/**
 * api/ds.ts · 数据源授权闸门（S2，对应 `GET /api/v1/datasources`）
 *
 * 这是**第一道闸门（L-B：人 × 库 × 表）**：没授权 = 完全看不见。
 * 服务端只下发 `can_query` 或 `can_submit` 为真的库，且过滤 `status != ENABLED`。
 *
 * **模型 B 红线**：响应里不含任何凭证（账号 / 口令 / 密文），
 * 所有 SQL 都由服务端代为执行，客户端永远拿不到数据库账号密码。
 */
import { request } from './http'

/** 服务端下发的数据源视图（`DataSourceView`） */
export interface DsView {
  id: number
  /** 业务编码，如 `dev-sandbox-db` */
  dsCode: string
  /** 显示名，如 `开发沙箱库` */
  dsName: string
  /** MYSQL / SQLSERVER */
  dbType: string
  host: string
  port: number
  dbName: string
  /** L1 / L2 / L3 */
  tier: string
  /** 导出行数阈值（超过需走导出审批） */
  exportRowThreshold: number
  /** 当前用户是否可查询 */
  canQuery: boolean
  /** 当前用户是否可提单 */
  canSubmit: boolean
  /** 已授权的表；`["*"]` 表示整库 */
  grantedTables: string[]
  remark?: string | null
}

/**
 * 层级中文名（与 DB 设计的分级语义一致）。
 *
 * <p><b>编号方向 = 数据安全国标：数字越大越敏感</b>
 * （V13 与表级 security_level L1 公开 → L4 机密 同向）。
 */
export const TIER_LABEL: Record<string, string> = {
  L1: '开发测试库',
  L2: '一般业务库',
  L3: '核心生产库',
}

/**
 * 层级 → 徽章样式类。
 *
 * <p>集中一份：分级是安全语义（决定审批人数、能否直连写），
 * 各页各写一份配色迟早会不一致 —— 之前就有页面只显示裸 `L1` 没配色。
 *
 * <p>颜色跟着「敏感度」而不是编号：绿=可控、黄=中间、红=核心生产。
 */
export const TIER_CLASS: Record<string, string> = {
  L1: 'b-green',
  L2: 'b-amber',
  L3: 'b-red',
}

/** 分级的中文名，未知分级返回原值（不返回空串，免得表格里出现空单元格） */
export function tierText(tier?: string | null): string {
  const t = (tier || '').trim().toUpperCase()
  if (!t) return '—'
  return TIER_LABEL[t] || t
}

export const dsApi = {
  /**
   * 当前用户可见的数据源清单。
   *
   * 服务端按库实时算，改授权立即生效（不缓存，无需重新登录）。
   * 无任何授权时返回空数组。
   */
  listForCurrentUser(): Promise<DsView[]> {
    return request<DsView[]>('/datasources')
  },

  /**
   * 库表结构浏览：该数据源下的全部表。
   *
   * 服务端用**只读账号**查 `information_schema` / `INFORMATION_SCHEMA`，
   * 客户端只拿到表名与列数，拿不到任何连接信息。
   * 先过第一道闸门：没授权的人连表名都看不见。
   */
  listTables(dsId: number): Promise<DsTableItem[]> {
    return request<DsTableItem[]>(`/datasources/${dsId}/tables`)
  },

  /**
   * 单表字段清单（展开表时按需拉取，避免一次拉全库上万字段）。
   */
  listColumns(dsId: number, tableName: string): Promise<DsColumnItem[]> {
    return request<DsColumnItem[]>(
      `/datasources/${dsId}/tables/${encodeURIComponent(tableName)}/columns`,
    )
  },
}

/** 表清单项 */
export interface DsTableItem {
  schema?: string | null
  table: string
  columnCount: number
}

/** 字段清单项 */
export interface DsColumnItem {
  column: string
  dataType: string
  nullable: boolean
  position: number
}

export default dsApi
