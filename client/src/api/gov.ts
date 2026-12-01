/**
 * api/gov.ts · 指标口径台账（V15，对应 `/api/v1/gov/metrics/*`）
 *
 * 契约见 `server/api/06-ops-gov.md` §2。台账是口径的单一可信源（SSOT）：
 *  - 增删改同事务写 `audit_change_log`（字段级前后值），权威留痕；
 *  - 事务提交后异步推送 OpenMetadata Metric（失败不回滚台账）；
 *  - 「同步状态」列展示 未同步(0) → 上传中(2) → 已同步(1) / 失败(3，可重推)。
 *
 * OM 未配置（`INFOCENTER_OM_HOST` / `INFOCENTER_OM_TOKEN` 缺失）时推送静默跳过，
 * 状态恒为「未同步」，台账功能独立可用。
 *
 * ⚠️ 枚举字面值必须与 OM entity 严格一致（服务端强校验），前端下拉直接用本文件的字典。
 */
import { request } from './http'
import type { PageResult } from './admin'

/** 指标口径台账行（与后端 `GovMetric` 实体同构） */
export interface GovMetric {
  id?: number | null
  /** 指标名称（UK，≤200；同步到 OM Metric.name） */
  metricName: string
  /** 业务缩写（派生/衍生 = 维度缩写_原子指标） */
  businessAbbr?: string | null
  /** 指标描述（同步到 OM description） */
  metricDesc?: string | null
  /** 来源库（未纳管时为空） */
  dsId?: number | null
  dbName?: string | null
  /** 来源表名（保存时服务端自动转小写） */
  tableName?: string | null
  /** 存储位置（如 192.168.3.91） */
  storageLocation?: string | null
  /** atomic / derived / derivative */
  metricType: string
  /** OM MetricType 12 种之一 */
  aggType?: string | null
  /** OM unitOfMeasurement 10 种之一；Other 时 customUnit 必填 */
  unit?: string | null
  customUnit?: string | null
  /** OM granularity 8 种之一 */
  updateCycle?: string | null
  /** active / draft / deprecated */
  status: string
  owner?: string | null
  domain?: string | null
  scene?: string | null
  analysisDims?: string | null
  /** 计算公式（同步到 OM metricExpression.code） */
  expression?: string | null
  filterCondition?: string | null
  sourceTable?: string | null
  depFields?: string | null
  antiCaliber?: string | null
  /* ---- 以下为同步组（服务端只读回写，提交时忽略） ---- */
  omMetricFqn?: string | null
  omMetricId?: string | null
  /** 0=未同步 2=上传中 1=已同步 3=同步失败 */
  syncedToOm?: number | null
  syncedAt?: string | null
  lastError?: string | null
  updatedBy?: number | null
  createdAt?: string | null
  updatedAt?: string | null
}

export interface GovListParams {
  domain?: string
  owner?: string
  status?: string
  /** 名称 / 缩写 / 描述模糊匹配 */
  keyword?: string
  page?: number
  size?: number
}

/** 删除结果：台账已删但 OM 侧可能失败（不影响台账功能） */
export interface GovDeleteResult {
  deleted: boolean
  omDeleted: boolean
  omError: string
}

function qs<T extends object>(params: T): string {
  const parts: string[] = []
  for (const [k, v] of Object.entries(params)) {
    if (v === undefined || v === null || v === '') continue
    parts.push(`${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`)
  }
  return parts.length ? `?${parts.join('&')}` : ''
}

export const govApi = {
  /** 分页检索（按 updatedAt 倒序） */
  list(params: GovListParams = {}): Promise<PageResult<GovMetric>> {
    return request<PageResult<GovMetric>>(`/gov/metrics${qs(params)}`)
  },

  detail(id: number): Promise<GovMetric> {
    return request<GovMetric>(`/gov/metrics/${id}`)
  },

  /** 新增（同事务留审计；提交后异步推 OM；名称重复 → 42201） */
  create(payload: GovMetric): Promise<GovMetric> {
    return request<GovMetric>('/gov/metrics', { method: 'POST', body: payload })
  },

  /** 修改（全量字段；字段级审计；重新推 OM 覆盖同实体） */
  update(id: number, payload: GovMetric): Promise<GovMetric> {
    return request<GovMetric>(`/gov/metrics/${id}`, { method: 'PUT', body: payload })
  },

  /** 删除（台账硬删 + OM 侧尽力删除；OM 失败不影响台账） */
  remove(id: number): Promise<GovDeleteResult> {
    return request<GovDeleteResult>(`/gov/metrics/${id}`, { method: 'DELETE' })
  },

  /** 手动重推 OM（同步失败时的「重试」） */
  resync(id: number): Promise<void> {
    return request<void>(`/gov/metrics/${id}/resync`, { method: 'POST', body: {} })
  },
}

/* ---------------- 展示字典（与 OM entity / 服务端校验一致） ---------------- */

export const METRIC_TYPE_OPTIONS = [
  { v: 'atomic', t: '原子指标' },
  { v: 'derived', t: '派生指标' },
  { v: 'derivative', t: '衍生指标' },
] as const

/** OM MetricType 12 种（服务端强校验，不能自由填写） */
export const AGG_TYPE_OPTIONS = [
  'Average',
  'Count',
  'Max',
  'Median',
  'Min',
  'Mode',
  'Other',
  'Percentage',
  'Ratio',
  'StandardDeviation',
  'Variance',
  'Sum',
] as const

/** OM unitOfMeasurement 10 种（Other 时须填自定义单位） */
export const UNIT_OPTIONS = [
  'Count',
  'Dollars',
  'Events',
  'Percentage',
  'Requests',
  'Size',
  'Timestamp',
  'Transactions',
  'None',
  'Other',
] as const

/** OM granularity 8 种 */
export const UPDATE_CYCLE_OPTIONS = [
  'Day',
  'Second',
  'Minute',
  'Hour',
  'Week',
  'Month',
  'Quarter',
  'Year',
] as const

export const METRIC_STATUS: Record<string, { t: string; c: string }> = {
  active: { t: '启用', c: 'green' },
  draft: { t: '草稿', c: 'gray' },
  deprecated: { t: '已废弃', c: 'red' },
}

/** 同步状态（synced_to_om）：0 未同步 / 2 上传中 / 1 已同步 / 3 失败 */
export const OM_SYNC_STATUS: Record<number, { t: string; c: string }> = {
  0: { t: '未同步', c: 'gray' },
  2: { t: '上传中', c: 'blue' },
  1: { t: '已同步', c: 'green' },
  3: { t: '同步失败', c: 'red' },
}

export const metricTypeText = (v?: string | null): string =>
  METRIC_TYPE_OPTIONS.find((o) => o.v === v)?.t || v || '—'

/** 计量单位展示：Other 显示自定义单位 */
export const unitText = (m: Pick<GovMetric, 'unit' | 'customUnit'>): string => {
  if (!m.unit) return '—'
  return m.unit === 'Other' ? m.customUnit || 'Other' : m.unit
}

export default govApi
