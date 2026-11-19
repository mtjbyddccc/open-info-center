/**
 * api/me.ts · 当前用户自身的权限视图（对应 `/api/v1/me/*`）
 *
 * **只读本人**：服务端不接受 `userId` 参数，避免横向越权枚举他人授权。
 *
 * 返回的是**授权行**而不是合并后的结论：一行 = 人 × 库 × 表，
 * `tableName = '*'` 表示整库。这样用户能看见「我哪张表被单独收紧了」，
 * 而不是只看到一个被合并过的布尔值。
 *
 * `effective` 由服务端算好（库停用 / 两个能力都为 0 → false），前端不重复判定。
 */
import { request } from './http'

/** 我的一条库表授权 */
export interface MyGrantItem {
  grantId: number
  dsId: number
  dsCode?: string | null
  dsName?: string | null
  /** MYSQL / SQLSERVER */
  dbType?: string | null
  /** L1 / L2 / L3 */
  tier?: string | null
  /** ENABLED / DISABLED */
  dsStatus?: string | null
  /** `*` = 整库 */
  tableName: string
  canQuery: boolean
  canSubmit: boolean
  /** 该行是否实际可用（库启用 且 至少一项能力为真） */
  effective: boolean
  grantedAt?: string | null
  updatedAt?: string | null
}

/** 按数据源聚合后的视图（前端展示用；不改变服务端「行」的语义） */
export interface MyGrantGroup {
  dsId: number
  dsCode?: string | null
  dsName?: string | null
  dbType?: string | null
  tier?: string | null
  dsStatus?: string | null
  canQuery: boolean
  canSubmit: boolean
  effective: boolean
  /** 整库授权的行 */
  wildcard?: MyGrantItem
  /** 单独收紧 / 单独放开的表级行 */
  tableRows: MyGrantItem[]
}

export const meApi = {
  /** 我的库表授权（原始行） */
  myGrants(): Promise<MyGrantItem[]> {
    return request<MyGrantItem[]>('/me/grants')
  },
}

/**
 * 把服务端的「授权行」按数据源聚合成前端展示结构。
 *
 * 保持「表级行优先于 `*` 行」的语义：只要存在表级行，就以表级行作为该表的结论，
 * 但整库行仍然单独保留展示（用户需要看到「我本来有整库，只是这张被收了」）。
 */
export function groupGrants(rows: MyGrantItem[]): MyGrantGroup[] {
  const map = new Map<number, MyGrantGroup>()
  for (const r of rows) {
    let g = map.get(r.dsId)
    if (!g) {
      g = {
        dsId: r.dsId,
        dsCode: r.dsCode,
        dsName: r.dsName,
        dbType: r.dbType,
        tier: r.tier,
        dsStatus: r.dsStatus,
        canQuery: false,
        canSubmit: false,
        effective: false,
        tableRows: [],
      }
      map.set(r.dsId, g)
    }
    if (r.tableName === '*') {
      g.wildcard = r
      g.canQuery = g.canQuery || r.canQuery
      g.canSubmit = g.canSubmit || r.canSubmit
      g.effective = g.effective || r.effective
    } else {
      g.tableRows.push(r)
      g.canQuery = g.canQuery || r.canQuery
      g.canSubmit = g.canSubmit || r.canSubmit
      g.effective = g.effective || r.effective
    }
  }
  // 表级行按表名排序，便于阅读
  for (const g of map.values()) {
    g.tableRows.sort((a, b) => a.tableName.localeCompare(b.tableName))
  }
  return [...map.values()].sort((a, b) => (a.dsName ?? '').localeCompare(b.dsName ?? ''))
}

export default meApi
