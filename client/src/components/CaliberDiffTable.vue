<script lang="ts">
/**
 * 口径审核动作文案（工单详情页 / 审计页共用）。
 *
 * <p>CALIBER 工单的 `ops_payload.op` 取值固定为 CREATE / UPDATE / DELETE。
 */
export const CALIBER_OP_TEXT: Record<string, string> = {
  CREATE: '新增指标',
  UPDATE: '修改指标',
  DELETE: '删除指标',
}
</script>

<script setup lang="ts">
/**
 * CaliberDiffTable · 口径审核快照的字段级「变更前 → 变更后」对照表
 *
 * <p>数据源：`ticket.ops_payload`（`biz_type='CALIBER'` 工单）——
 * `op` / `metricName` / `before` / `after` / `target` / `deleteSnapshot`。
 * 口径审核工单**没有 `ticket_sql` 行**，审核人要看「这次到底改了哪些口径字段」
 * 只能靠这份快照，因此工单详情页（审批前查看）与审计页（口径审核内容弹窗）共用本组件。
 *
 * <p>取值优先级与 GovMetricService 一致：
 * - 变更前：DELETE 取 `deleteSnapshot`（全量），其余取 `before`；
 * - 变更后：DELETE 无；其余取 `target`（全量），历史工单回退到 `after`（摘要字段）。
 */
import { computed } from 'vue'
import { METRIC_STATUS, metricTypeText } from '@/api/gov'

const props = defineProps<{
  /** CALIBER 工单的 ops_payload（缺失 = 历史数据或工单已删除） */
  payload?: Record<string, unknown> | null
  /**
   * 表格滚动区最大高度（css 长度）。默认 42vh：审计弹窗等固定区域用，
   * 字段多时表格自身滚动，不把容器撑长。
   */
  maxHeight?: string
  /**
   * 撑满父容器剩余高度（工单详情页用）：父级（.card-body）需为纵向 flex。
   * 此时不设 max-height，表格高度由布局决定，一屏内不再外滚。
   */
  fill?: boolean
}>()

/** 口径快照的字段顺序（与台账表单一致，diff 表按这个顺序排） */
const CALIBER_FIELDS: [string, string][] = [
  ['metricName', '指标名称'],
  ['businessAbbr', '业务缩写'],
  ['metricType', '指标类型'],
  ['aggType', '聚合类型'],
  ['unit', '计量单位'],
  ['customUnit', '自定义单位'],
  ['updateCycle', '更新周期'],
  ['status', '状态'],
  ['domain', '业务域'],
  ['scene', '业务场景'],
  ['owner', '负责人'],
  ['bizDesc', '业务口径'],
  ['metricDesc', '指标说明'],
  ['expression', '计算表达式'],
  ['filterCondition', '过滤条件'],
  ['analysisDims', '分析维度'],
  ['depFields', '依赖字段'],
  ['antiCaliber', '反口径 / 排除说明'],
  ['dsId', '数据源 ID'],
  ['dbName', '库名'],
  ['tableName', '表名'],
  ['sourceTable', '来源表'],
  ['storageLocation', '存储位置'],
  ['omMetricFqn', 'OM 指标 FQN'],
  ['omMetricId', 'OM 指标 ID'],
]

/** 快照字段值 → 可读文案（枚举转中文，空值统一 —） */
function caliberVal(key: string, v: unknown): string {
  if (v === null || v === undefined || v === '') return '—'
  if (key === 'metricType') return metricTypeText(String(v))
  if (key === 'status') return METRIC_STATUS[String(v)]?.t || String(v)
  if (typeof v === 'object') return JSON.stringify(v)
  return String(v)
}

/** 变更前后对比行：CREATE 只保留「变更后」；DELETE 只保留「变更前」（取删除快照） */
const rows = computed(() => {
  const p = (props.payload || {}) as Record<string, unknown>
  const action = String(p.op || '')
  const before = (action === 'DELETE' ? p.deleteSnapshot || p.before : p.before) as Record<string, unknown> | null
  const after = (action === 'DELETE' ? null : p.target || p.after) as Record<string, unknown> | null
  const b = before || {}
  const a = after || {}
  return CALIBER_FIELDS.map(([key, label]) => ({
    key,
    label,
    from: caliberVal(key, b[key]),
    to: caliberVal(key, a[key]),
  })).filter((r) =>
    action === 'DELETE' ? r.from !== '—' : action === 'CREATE' ? r.to !== '—' : r.from !== '—' || r.to !== '—',
  )
})
</script>

<template>
  <div v-if="!payload" class="loading-cell">该工单没有口径快照（历史数据或工单已删除）</div>
  <div v-else-if="!rows.length" class="loading-cell">该工单的口径快照为空</div>
  <!-- 一屏显示：字段多时只滚表格区域，表头吸顶；不把整页 / 弹窗撑长 -->
  <div
    v-else
    class="cal-scroll"
    :class="{ fill }"
    :style="fill ? undefined : { maxHeight: maxHeight || '42vh' }"
  >
    <table class="table">
      <thead>
        <tr>
          <th style="width: 170px">字段</th>
          <th>变更前</th>
          <th>变更后</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="r in rows" :key="r.key">
          <td class="nowrap" style="color: var(--text-2)">{{ r.label }}</td>
          <td
            class="wrap"
            style="font-size: 12px; max-width: 300px"
            :style="r.from !== r.to ? 'color: var(--red)' : 'color: var(--text-2)'"
          >
            {{ r.from }}
          </td>
          <td
            class="wrap"
            style="font-size: 12px; max-width: 300px"
            :style="r.from !== r.to ? 'color: var(--green)' : 'color: var(--text-2)'"
          >
            {{ r.to }}
          </td>
        </tr>
      </tbody>
    </table>
  </div>
</template>

<style scoped>
/* 表格自带滚动条：卡片高度不再随字段数量增长（一屏显示） */
.cal-scroll {
  overflow: auto;
  border: 1px solid var(--border);
  border-radius: 6px;
}
/* 撑满模式（详情页）：由父级 flex 分配高度，保底 120px 可读 */
.cal-scroll.fill {
  flex: 1 1 auto;
  min-height: 120px;
}
/* 吸顶表头：.table 是 border-collapse:collapse，滚动时 th 下边框会跟着走，用 inset 阴影补分隔线 */
.cal-scroll .table thead th {
  position: sticky;
  top: 0;
  z-index: 2;
  box-shadow: inset 0 -1px 0 var(--border);
}
</style>
