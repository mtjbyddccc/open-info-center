/**
 * API/gov.ts · 口径台账（V15/V16 指标口径 + V22 计算参数，对应 `/api/v1/gov/*`）
 *
 * 契约见 `server/api/06-ops-gov.md` §2 / §3。口径台账拆分为两个**相互独立**的模块：
 *  - 指标口径台账（`gov/metrics`）：SSOT，**V16 起新增/修改/删除一律交叉审核**
 *    （`biz_type='CALIBER'` 工单），通过后自动落库 + 推 OM + 写审计（字段级前后值）；
 *  - 计算参数台账（`gov/calc-params`，V22）：与指标口径平级，**不挂 metric_id、
 *    不级联删除、不推 OM**；写操作同样走 `biz_type='CALC_PARAM'` 交叉审核，
 *    审核人复用平台级口径审核池（`kind=CALIBER`）。
 *
 * 两个模块的写操作都**不直接落库**：`governance` 只控制模块可见与提交资格，无人可免审。
 *
 * OM 未配置（`INFOCENTER_OM_HOST` / `INFOCENTER_OM_TOKEN` 缺失）时指标推送静默跳过，
 * 状态恒为「未同步」，台账功能独立可用。
 *
 * ⚠️ 指标枚举字面值必须与 OM entity 严格一致（服务端强校验），前端下拉直接用本文件的字典。
 */
import { request } from './http'
import type { PageResult } from './admin'
import type { TicketView } from './ticket'

/** 指标口径台账行（与后端 `GovMetric` 实体同构） */
export interface GovMetric {
  id?: number | null
  /** 指标名称（UK，≤200；中文名，同步到 OM Metric.displayName） */
  metricName: string
  /**
   * 指标英文名（V23，UK，选填；OM Metric.name / FQN）。
   * OM 实体名拒收中文，推送 OM 时英文名必填：字母开头，仅字母/数字/下划线。
   */
  omMetricName?: string | null
  /** 业务缩写（派生/衍生 = 维度缩写_原子指标） */
  businessAbbr?: string | null
  /** 指标描述（同步到 OM description） */
  metricDesc?: string | null
  /** 业务描述（V19，如「海运入库行为」；仅台账展示，不推 OM） */
  bizDesc?: string | null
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

  /** 手动重推 OM（仅 active 且 未同步(0)/失败(3) 可用；其余状态服务端 40902） */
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

/* =====================================================================
 * 计算参数台账（V22 · 口径台账模块之二，对应 `/api/v1/gov/calc-params/*`）
 *
 * 与指标口径台账**相互独立**：不挂 metric_id、不级联删除、不推 OpenMetadata。
 * 写操作（新增/修改/删除）一律建 `biz_type='CALC_PARAM'` 工单交叉审核，
 * 审核人复用平台级口径审核池（`kind=CALIBER`），会签通过后服务端自动落库 + 留审计。
 * ===================================================================== */

/** 计算参数台账行（与后端 `GovCalcParam` 实体同构） */
export interface GovCalcParam {
  id?: number | null
  /** 标题（第一个字段，必填 ≤200，一句话概括如「修改系数」「修改公式」） */
  title: string
  /** 参数名（UK，必填 ≤200） */
  paramName: string
  /** 核心业务场景（如「订单下载」） */
  bizScene?: string | null
  /** 业务描述（整体公式场景描述） */
  bizDesc?: string | null
  /** 需求方（部门或个人） */
  requester?: string | null
  /** 责任人（姓名/工号，邮件源头） */
  owner?: string | null
  /** 执行人（公式修改人） */
  executor?: string | null
  /** 数据源（可空 = 未纳管） */
  dsId?: number | null
  /** 存储位置（如 192.168.3.91） */
  storageLocation?: string | null
  /** 库名（如 dwd） */
  dbName?: string | null
  /** 来源表名（保存时服务端自动转小写） */
  tableName?: string | null
  /** 参数字段（修改参数的字段） */
  paramField?: string | null
  /** 公式（自由文本） */
  formula?: string | null
  updatedBy?: number | null
  createdAt?: string | null
  updatedAt?: string | null
}

export interface CalcParamListParams {
  /** 责任人精确过滤 */
  owner?: string
  /** 执行人精确过滤 */
  executor?: string
  /** 标题 / 参数名 / 场景 / 描述模糊匹配 */
  keyword?: string
  page?: number
  size?: number
}

export const calcParamApi = {
  /** 分页检索（按 updatedAt 倒序） */
  list(params: CalcParamListParams = {}): Promise<PageResult<GovCalcParam>> {
    return request<PageResult<GovCalcParam>>(`/gov/calc-params${qs(params)}`)
  },

  detail(id: number): Promise<GovCalcParam> {
    return request<GovCalcParam>(`/gov/calc-params/${id}`)
  },

  /** 审核人候选（复用平台级口径审核池，与 `/gov/metrics/auditors` 同数据） */
  auditors(): Promise<GovMetricAuditorOption[]> {
    return request<GovMetricAuditorOption[]>('/gov/calc-params/auditors')
  },

  /** 提交「新增计算参数」审核：不直接落库，会签通过后自动落库 */
  applyCreate(param: GovCalcParam, auditorUserIds: number[]): Promise<TicketView> {
    return request<TicketView>('/gov/calc-params/apply', {
      method: 'POST',
      body: { param, auditorUserIds },
    })
  },

  /** 提交「修改计算参数」审核：工单通过后自动全字段更新 */
  applyUpdate(id: number, param: GovCalcParam, auditorUserIds: number[]): Promise<TicketView> {
    return request<TicketView>(`/gov/calc-params/${id}/apply`, {
      method: 'PUT',
      body: { param, auditorUserIds },
    })
  },

  /** 提交「删除计算参数」审核：工单通过后自动删除 */
  applyDelete(id: number, auditorUserIds: number[]): Promise<TicketView> {
    return request<TicketView>(`/gov/calc-params/${id}/apply`, {
      method: 'DELETE',
      body: { auditorUserIds },
    })
  },
}

export default govApi
