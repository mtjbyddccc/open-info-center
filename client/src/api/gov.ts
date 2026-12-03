/**
 * api/gov.ts · 指标口径台账（V15/V16，对应 `/api/v1/gov/metrics/*`）
 *
 * 契约见 `server/api/06-ops-gov.md` §2。台账是口径的单一可信源（SSOT）：
 *  - **V16 起新增/修改/删除一律交叉审核**：提交 `biz_type='CALIBER'` 工单，
 *    会签全通过后服务端自动落库 + 推 OM + 写 `audit_change_log`（字段级前后值），
 *    无人可免审（`governance` 只控制提交资格）；
 *  - 「同步状态」列展示 未同步(0) → 上传中(2) → 已同步(1) / 失败(3，可重推)。
 *
 * OM 未配置（`INFOCENTER_OM_HOST` / `INFOCENTER_OM_TOKEN` 缺失）时推送静默跳过，
 * 状态恒为「未同步」，台账功能独立可用。
 *
 * ⚠️ 枚举字面值必须与 OM entity 严格一致（服务端强校验），前端下拉直接用本文件的字典。
 */
import { request } from './http'
import type { PageResult } from './admin'
import type { TicketView } from './ticket'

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

/** 口径审核人候选（平台级口径审核池，结构同 `/ops-audit/auditors`） */
export interface GovMetricAuditorOption {
  userId: number
  username: string
  name: string | null
  deptName: string | null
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

  /**
   * 口径审核人候选（V16）：平台级口径审核池成员。
   * 池为空时返回 [] —— 前端提示「联系管理员在 管理台→审核人配置 添加」。
   */
  auditors(): Promise<GovMetricAuditorOption[]> {
    return request<GovMetricAuditorOption[]>('/gov/metrics/auditors')
  },

  /**
   * 提交「新增指标」审核（V16）：**不直接落库**，
   * 生成 `biz_type='CALIBER'` 工单，会签通过后自动落库 + 推 OM。
   */
  applyCreate(metric: GovMetric, auditorUserIds: number[]): Promise<TicketView> {
    return request<TicketView>('/gov/metrics/apply', {
      method: 'POST',
      body: { metric, auditorUserIds },
    })
  },

  /** 提交「修改指标」审核：工单通过后自动全字段更新 + 重推 OM */
  applyUpdate(id: number, metric: GovMetric, auditorUserIds: number[]): Promise<TicketView> {
    return request<TicketView>(`/gov/metrics/${id}/apply`, {
      method: 'PUT',
      body: { metric, auditorUserIds },
    })
  },

  /** 提交「删除指标」审核：工单通过后自动台账硬删 + OM 侧删除 */
  applyDelete(id: number, auditorUserIds: number[]): Promise<TicketView> {
    return request<TicketView>(`/gov/metrics/${id}/apply`, {
      method: 'DELETE',
      body: { auditorUserIds },
    })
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
