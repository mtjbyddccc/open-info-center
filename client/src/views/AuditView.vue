<script setup lang="ts">
/**
 * AuditView · 审计日志（接真实服务端 /api/v1/audit/*）
 *
 * 三个视图分别对应三张 append-only 表：
 *  - 查询日志   → audit_query_log（谁在什么时候查了哪张表）
 *  - 变更与授权 → audit_change_log（兼工单流转日志）
 *  - 导出事件   → audit_export_log（被拒绝的导出同样有记录）
 *
 * 过滤与分页都在服务端完成，不在前端全量加载 —— 审计表会持续增长。
 */
import { computed, onMounted, ref, watch } from 'vue'
import AppModal from '@/components/AppModal.vue'
import DsTierBadge from '@/components/DsTierBadge.vue'
import NiceSelect, { type NiceOption } from '@/components/NiceSelect.vue'
import Pager from '@/components/Pager.vue'
import SqlBlock from '@/components/SqlBlock.vue'
import { EXEC_STATUS, STMT_CLASS } from '@/api/ticket'
import { METRIC_STATUS, metricTypeText } from '@/api/gov'
import auditApi, {
  type AuditTableOption,
  type AuditUserOption,
  type ChangeLogItem,
  type ExportLogItem,
  type QueryLogItem,
} from '@/api/audit'
import { toast } from '@/composables/useToast'

type TabKey = 'query' | 'change' | 'export'
const tab = ref<TabKey>('change')

const TABS: { key: TabKey; label: string }[] = [
  { key: 'query', label: '查询日志' },
  { key: 'change', label: '变更与授权' },
  { key: 'export', label: '导出事件' },
]

const CATEGORY_OPTIONS = [
  { v: 'LOGIN', t: '登录会话' },
  { v: 'TICKET', t: '工单流转' },
  { v: 'PERMISSION', t: '角色权限' },
  { v: 'GRANT', t: '库表授权' },
  { v: 'DATASOURCE', t: '数据源配置' },
  { v: 'POLICY', t: '审批策略' },
  { v: 'AUDITOR', t: '审核人配置' },
]

/** 「分类」下拉的选项（首项「全部分类」= 空值，与后端语义一致） */
const categoryOptions = computed<NiceOption[]>(() => [
  { value: '', label: '全部分类' },
  ...CATEGORY_OPTIONS.map((o) => ({ value: o.v, label: o.t })),
])

/* ---------------- 检索条件 ---------------- */
const fUserId = ref<string | number>('')
/**
 * 分类筛选默认值：「变更与授权」日常主要看工单流转，
 * 登录会话 / 角色权限 / 数据源配置这些事件少，需要时手选「全部分类」即可。
 */
const defaultCategory = () => (tab.value === 'change' ? 'TICKET' : '')
const fCategory = ref(defaultCategory())
const fKeyword = ref('')
const timeFrom = ref('')
const timeTo = ref('')

/**
 * 人员筛选的可选项。
 *
 * <p>只列审计日志里真正出现过的人，不是全量用户 —— 审计员也没有用户列表权限。
 * 姓名可能为空（早期快照），退回显示 `用户 #id`，不能显示成空白项。
 */
const auditUsers = ref<AuditUserOption[]>([])
const userOptions = computed<NiceOption[]>(() => [
  { value: '', label: '全部人员' },
  ...auditUsers.value.map((u) => ({
    value: u.userId,
    label: u.userName || `用户 #${u.userId}`,
    // 部门对筛选没帮助（重名的很少，而且名字已经能认人），这里只显示 ID 后缀便于排重
    hint: u.userId ? `#${u.userId}` : '',
  })),
])

async function loadAuditUsers() {
  try {
    auditUsers.value = await auditApi.users()
  } catch (e) {
    // 人员下拉拿不到不应堵死整个页面：数据仍可查，只是少了这一个筛选维度
    toast(e instanceof Error ? e.message : '人员列表加载失败', 'warn')
  }
}

/* ---------------- 库 / 表 二级联动 ---------------- */
/** 当前筛中的库（dsId，空串 = 全部库） */
const fDsId = ref<string | number>('')
/** 当前筛中的表名（空串 = 该库全部表） */
const fTable = ref('')

/** 审计日志里实际出现过的「库 + 表」组合 */
const auditTables = ref<AuditTableOption[]>([])

/** 库出现顺序按 dsName 首次出现排列，保持与后端返回一致的稳定顺序 */
const dsOptions = computed<NiceOption[]>(() => {
  const seen = new Map<number, { dsName: string; dsTier: string | null }>()
  for (const t of auditTables.value) {
    if (!seen.has(t.dsId)) seen.set(t.dsId, { dsName: t.dsName || `库 #${t.dsId}`, dsTier: t.dsTier || null })
  }
  return [
    { value: '', label: '全部数据库' },
    ...[...seen].map(([dsId, v]) => ({ value: dsId, label: v.dsName, hint: v.dsTier || '' })),
  ]
})

/** 二级选项：只列当前选中库有审计记录的表；未选库时列出全部（带库名前缀以免串库） */
const tableOptions = computed<NiceOption[]>(() => {
  const dsId = fDsId.value === '' ? null : Number(fDsId.value)
  const rows = dsId == null ? auditTables.value : auditTables.value.filter((t) => t.dsId === dsId)
  // 同一表名在未选库时会从多个库重复出现，按「库名.表名」去重展示
  const seen = new Map<string, NiceOption>()
  for (const t of rows) {
    const key = dsId == null ? `${t.dsId}:${t.tableName}` : t.tableName
    if (seen.has(key)) continue
    seen.set(key, {
      value: t.tableName,
      label: t.tableName,
      hint: dsId == null ? t.dsName || '' : '',
    })
  }
  return [{ value: '', label: '全部表' }, ...seen.values()]
})

async function loadAuditTables() {
  try {
    auditTables.value = await auditApi.tables()
  } catch (e) {
    toast(e instanceof Error ? e.message : '库表列表加载失败', 'warn')
  }
}

/**
 * 切换库时把表清空。
 *
 * <p>不保留原表名：上一库的 `t_order` 在新库里可能也存在，但语义完全不同 ——
 * 带着旧表名切库会静默变成另一个筛选条件，比清空更难发现。
 */
function onDsChange() {
  fTable.value = ''
  search()
}

/* ---------------- 数据 ---------------- */
const loading = ref(false)
const error = ref('')

/**
 * 变更日志行 + 前端派生的「变更类型」标记。
 *
 * <p>分类（category）只是事件大类，分不出「哪个功能模块产生的」：
 * 工单流转里混着 SQL 工作台的变更工单、口径台账（指标口径 / 计算参数两个子模块）的
 * 口径审核、运维审计的报备；口径与计算参数落库又都记在 DATASOURCE 大类下
 * （action=METRIC_* / CALC_PARAM_*）。
 * 因此在加载时一次性算出 changeType，表格直接渲染，不在模板里反复判定。
 */
type ChangeLogRow = ChangeLogItem & { changeType: { t: string; c: string } | null }

const queryRows = ref<QueryLogItem[]>([])
const changeRows = ref<ChangeLogRow[]>([])
const exportRows = ref<ExportLogItem[]>([])

const total = ref(0)
const page = ref(1)
const size = ref(20)
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / size.value)))

function numOrUndef(v: string | number): number | undefined {
  if (v === '' || v === null || v === undefined) return undefined
  const n = Number(v)
  return Number.isFinite(n) ? n : undefined
}

/** datetime-local（2026-11-12T15:30）→ 契约要求的 yyyy-MM-dd HH:mm:ss */
function toApiTime(v: string): string | undefined {
  if (!v) return undefined
  return v.replace('T', ' ') + (v.length === 16 ? ':00' : '')
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const common = {
      userId: numOrUndef(fUserId.value),
      timeFrom: toApiTime(timeFrom.value),
      timeTo: toApiTime(timeTo.value),
      page: page.value,
      size: size.value,
    }
    /*
     * 库 / 表筛选：两个只读页签（查询日志、导出事件）都有 table_name 维度。
     * 变更与授权是工单流转，没有表名 —— 那边保留「工单号」输入框。
     */
    const dsId = numOrUndef(fDsId.value)
    const tableName = fTable.value.trim() || undefined
    if (tab.value === 'query') {
      const r = await auditApi.queryLogs({
        ...common,
        dsId,
        tableName,
        sqlKeyword: fKeyword.value.trim() || undefined,
      })
      queryRows.value = r.records
      total.value = r.total
    } else if (tab.value === 'change') {
      const r = await auditApi.changeLogs({
        ...common,
        category: fCategory.value || undefined,
        bizNo: fKeyword.value.trim() || undefined,
      })
      changeRows.value = r.records.map((row) => ({ ...row, changeType: changeTypeOf(row) }))
      total.value = r.total
    } else {
      const r = await auditApi.exportLogs({ ...common, dsId, tableName })
      exportRows.value = r.records
      total.value = r.total
    }
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载失败'
    toast(error.value, 'warn')
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  void loadAuditUsers()
  void loadAuditTables()
  void load()
})

watch(tab, () => {
  page.value = 1
  // 「变更与授权」回到工单流转（该页签的默认分类），其余页签分类不适用
  fCategory.value = defaultCategory()
  fKeyword.value = ''
  fTable.value = ''
  void load()
})

function search() {
  page.value = 1
  void load()
}

function reset() {
  fUserId.value = ''
  // 重置回到该页签的默认分类（变更与授权 = 工单流转），而不是空成「全部分类」
  fCategory.value = defaultCategory()
  fKeyword.value = ''
  fDsId.value = ''
  fTable.value = ''
  timeFrom.value = ''
  timeTo.value = ''
  page.value = 1
  void load()
}

function goPage(delta: number) {
  const next = page.value + delta
  if (next < 1 || next > pageCount.value) return
  page.value = next
  void load()
}

/** 每页条数变了：页码必须重回 1，否则可能停在越界页看到空列表 */
function onSizeChange(n: number) {
  size.value = n
  page.value = 1
  void load()
}

/** 数据来源标记（三表共用口径） */
const SRC_TXT: Record<string, { t: string; c: string }> = {
  CLIENT: { t: '客户端上报', c: 'blue' },
  DB: { t: 'DB 侧采集', c: 'green' },
  SERVER: { t: '服务端记录', c: 'purple' },
  RECONCILED: { t: '对账补录', c: 'amber' },
}
const srcOf = (s?: string | null) => (s && SRC_TXT[s]) || { t: s || '—', c: 'gray' }

/** 动作颜色：先看 category 再看 action（REVOKE 在 TICKET 与 PERMISSION 下含义不同） */
function actionClass(category?: string | null, action?: string): string {
  if (action === 'LOGIN' || action === 'LOGOUT') return 'b-green'
  if (action === 'LOGIN_FAIL') return 'b-red'
  if (category === 'PERMISSION' || category === 'GRANT') {
    return action === 'REVOKE' || action === 'DELETE' ? 'b-red' : 'b-blue'
  }
  if (category === 'TICKET') {
    return action === 'REJECT' || action === 'EXEC_FAIL' ? 'b-red' : 'b-purple'
  }
  return 'b-gray'
}

const categoryTxt = (c?: string | null) => (c ? (CATEGORY_OPTIONS.find((o) => o.v === c)?.t || c) : '—')

/**
 * 变更类型 = 这条留痕由哪个功能模块产生（与左侧菜单口径一致）。
 *
 * 判定顺序：工单业务类型 → action 前缀 → 分类大类，返回 null 表示没有模块归属（登录会话）。
 * - TICKET 行带 `ticketBizType` 快照（服务端对历史行还会回查工单兜底）；
 * - 口径台账包含「指标口径」与「计算参数」两个子模块：CALIBER / CALC_PARAM 工单、
 *   METRIC_* / CALC_PARAM_* 自动落库审计，一律归到「口径台账」，不单独列功能模块；
 * - 其余 PERMISSION / GRANT / DATASOURCE / POLICY / AUDITOR 均出自「系统管理」页。
 */
const CHANGE_TYPE_OF_BIZ: Record<string, { t: string; c: string }> = {
  CHANGE: { t: 'SQL 工作台', c: 'blue' },
  EXPORT: { t: '导出审批', c: 'green' },
  OPS: { t: '运维审计', c: 'amber' },
  CALIBER: { t: '口径台账', c: 'purple' },
  CALC_PARAM: { t: '口径台账', c: 'purple' },
}

function changeTypeOf(l: ChangeLogItem): { t: string; c: string } | null {
  if (l.category === 'TICKET') {
    // 工单被删且快照为 NULL 的历史行无法判定模块，宁可不显示也不猜
    return (l.ticketBizType && CHANGE_TYPE_OF_BIZ[l.ticketBizType]) || null
  }
  const action = l.action || ''
  if (action.startsWith('METRIC_') || action.startsWith('CALC_PARAM_')) {
    return { t: '口径台账', c: 'purple' }
  }
  if (
    l.category === 'PERMISSION' ||
    l.category === 'GRANT' ||
    l.category === 'DATASOURCE' ||
    l.category === 'POLICY' ||
    l.category === 'AUDITOR'
  ) {
    return { t: '系统管理', c: 'gray' }
  }
  return null
}

/* ---------------- 工单语句明细弹窗 ---------------- */
/**
 * 变更与授权的工单类记录自带 sqls（服务端按 bizId 回查 ticket_sql），
 * 让审计员不离开本页就能看到「这次审批/执行的到底是哪几条 SQL」。
 */
const sqlShow = ref(false)
const sqlRow = ref<ChangeLogItem | null>(null)

function openSql(l: ChangeLogItem) {
  sqlRow.value = l
  sqlShow.value = true
}

const stmtClassOf = (c?: string | null) => (c && STMT_CLASS[c]) || { t: c || '—', c: 'gray' }
const execStatusOf = (s?: string | null) => (s && EXEC_STATUS[s]) || { t: s || '未执行', c: 'gray' }

/* ---------------- OPS / CALIBER 工单内容弹窗 ---------------- */
/**
 * OPS（运维报备）与 CALIBER（口径审核）工单**没有 ticket_sql 行**，
 * 内容都在 `ticket.ops_payload` 里，服务端已在列表接口随行返回（`payload`）。
 * 审计页不跳工单详情就能看到「这次报备/改口径到底改了什么」。
 */
const caliberShow = ref(false)
const caliberRow = ref<ChangeLogItem | null>(null)
const opsShow = ref(false)
const opsRow = ref<ChangeLogItem | null>(null)

function openCaliber(l: ChangeLogItem) {
  caliberRow.value = l
  caliberShow.value = true
}

function openOps(l: ChangeLogItem) {
  opsRow.value = l
  opsShow.value = true
}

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

const CALIBER_OP_TEXT: Record<string, string> = {
  CREATE: '新增指标',
  UPDATE: '修改指标',
  DELETE: '删除指标',
}

/** 快照字段值 → 可读文案（枚举转中文，空值统一 —） */
function caliberVal(key: string, v: unknown): string {
  if (v === null || v === undefined || v === '') return '—'
  if (key === 'metricType') return metricTypeText(String(v))
  if (key === 'status') return METRIC_STATUS[String(v)]?.t || String(v)
  if (typeof v === 'object') return JSON.stringify(v)
  return String(v)
}

/** 变更前后对比行：CREATE 只有「变更后」；DELETE 只有「变更前」（取删除快照） */
const caliberDiff = computed(() => {
  const p = (caliberRow.value?.payload || {}) as Record<string, unknown>
  const op = String(p.op || '')
  const before = (op === 'DELETE' ? p.deleteSnapshot || p.before : p.before) as Record<string, unknown> | null
  const after = (op === 'DELETE' ? null : p.target || p.after) as Record<string, unknown> | null
  const b = before || {}
  const a = after || {}
  return CALIBER_FIELDS.map(([key, label]) => ({
    key,
    label,
    from: caliberVal(key, b[key]),
    to: caliberVal(key, a[key]),
  })).filter((r) => (op === 'DELETE' ? r.from !== '—' : op === 'CREATE' ? r.to !== '—' : r.from !== '—' || r.to !== '—'))
})

/* ---------------- CALC_PARAM（V22 计算参数）工单内容弹窗 ---------------- */
/**
 * 计算参数审核工单（`ticketBizType='CALC_PARAM'`）同样没有 ticket_sql 行，
 * 内容在 `ticket.ops_payload`（`op / paramName / before / target / deleteSnapshot`）。
 * 与指标口径分开一套字段，避免「指标字段表印在计算参数弹窗里」。
 */
const calcParamShow = ref(false)
const calcParamRow = ref<ChangeLogItem | null>(null)

function openCalcParam(l: ChangeLogItem) {
  calcParamRow.value = l
  calcParamShow.value = true
}

const CALC_PARAM_FIELDS: [string, string][] = [
  ['title', '标题'],
  ['paramName', '参数名'],
  ['bizScene', '核心业务场景'],
  ['bizDesc', '业务描述'],
  ['requester', '需求方'],
  ['owner', '责任人'],
  ['executor', '执行人'],
  ['dsId', '数据源 ID'],
  ['storageLocation', '存储位置'],
  ['dbName', '库名'],
  ['tableName', '表名'],
  ['paramField', '参数字段'],
  ['formula', '公式'],
]

const CALC_PARAM_OP_TEXT: Record<string, string> = {
  CREATE: '新增计算参数',
  UPDATE: '修改计算参数',
  DELETE: '删除计算参数',
}

const calcParamDiff = computed(() => {
  const p = (calcParamRow.value?.payload || {}) as Record<string, unknown>
  const op = String(p.op || '')
  const before = (op === 'DELETE' ? p.deleteSnapshot || p.before : p.before) as Record<string, unknown> | null
  const after = (op === 'DELETE' ? null : p.target || p.after) as Record<string, unknown> | null
  const b = before || {}
  const a = after || {}
  return CALC_PARAM_FIELDS.map(([key, label]) => ({
    key,
    label,
    from: caliberVal(key, b[key]),
    to: caliberVal(key, a[key]),
  })).filter((r) => (op === 'DELETE' ? r.from !== '—' : op === 'CREATE' ? r.to !== '—' : r.from !== '—' || r.to !== '—'))
})
</script>

<template>
  <section id="pg-audit" class="page on">
    <div class="page-head">
      <h2>审计日志</h2>
      <span class="desc">客户端上报（体验层）+ 数据库侧采集（强制层）· 仅追加不可篡改</span>
      <div class="spacer"></div>
    </div>

    <div class="stat-row">
      <div class="stat-card c-blue">
        <div class="v" :class="{ empty: tab !== 'query' }">{{ tab === 'query' ? total : '—' }}</div>
        <div class="k">查询记录（符合条件）</div>
      </div>
      <div class="stat-card c-purple">
        <div class="v" :class="{ empty: tab !== 'change' }">{{ tab === 'change' ? total : '—' }}</div>
        <div class="k">变更与授权记录</div>
      </div>
      <div class="stat-card c-amber">
        <div class="v" :class="{ empty: tab !== 'export' }">{{ tab === 'export' ? total : '—' }}</div>
        <div class="k">导出事件</div>
      </div>
    </div>

    <div class="tabs audit-tabs">
      <div v-for="t in TABS" :key="t.key" class="tab" :class="{ on: tab === t.key }" @click="tab = t.key">
        {{ t.label }}
      </div>
    </div>

    <div class="filters">
      <NiceSelect
        v-model="fUserId"
        :options="userOptions"
        placeholder="全部人员"
        empty-text="暂无审计人员"
        style="width: 150px; flex: none"
        @change="search"
      />
      <NiceSelect
        v-if="tab === 'change'"
        v-model="fCategory"
        :options="categoryOptions"
        placeholder="全部分类"
        style="width: 148px; flex: none"
        @change="search"
      />
      <!-- 库 → 表 二级联动：审计里的表名必须带库，同名表在不同库含义完全不同 -->
      <template v-if="tab !== 'change'">
        <NiceSelect
          v-model="fDsId"
          :options="dsOptions"
          placeholder="全部数据库"
          empty-text="暂无库记录"
          style="width: 158px; flex: none"
          @change="onDsChange"
        />
        <NiceSelect
          v-model="fTable"
          :options="tableOptions"
          placeholder="全部表"
          empty-text="该库暂无表级记录"
          style="width: 180px; flex: none"
          @change="search"
        />
      </template>
      <!--
        关键词框只在「真的能筛」的页签出现：
        查询日志 → SQL 关键词；变更与授权 → 工单号。
        导出事件原来这个框是筛表名的，现在表名改成了上面的二级下拉，
        留着只会变成一个输了也没用的假输入框。
      -->
      <input
        v-if="tab !== 'export'"
        v-model="fKeyword"
        class="input"
        :placeholder="tab === 'query' ? 'SQL 关键词' : '工单号'"
        @keyup.enter="search"
      />
      <input v-model="timeFrom" class="input" type="datetime-local" style="width: 190px" />
      <span style="color: var(--text-2)">至</span>
      <input v-model="timeTo" class="input" type="datetime-local" style="width: 190px" />
      <button class="btn btn-sm btn-primary" :disabled="loading" @click="search">查询</button>
      <button class="btn btn-sm" @click="reset">重置</button>
      <span v-if="loading" style="color: var(--text-2); font-size: 12px">加载中…</span>
      <span v-else-if="error" style="color: var(--red); font-size: 12px">{{ error }}</span>
    </div>

    <div class="list-card">
      <div class="list-scroll">
        <!-- 查询日志 -->
        <table v-if="tab === 'query'" class="table">
          <thead>
            <tr>
              <th style="min-width: 140px">发生时间</th>
              <th>人员</th>
              <th>部门</th>
              <th>数据源</th>
              <th>表</th>
              <th>SQL</th>
              <th class="num">耗时</th>
              <th class="num">返回行</th>
              <th>标记</th>
              <th>来源</th>
              <th>IP</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="l in queryRows" :key="l.id">
              <td class="num nowrap">{{ l.eventTime }}</td>
              <td class="nowrap">{{ l.userName || '—' }}</td>
              <td class="nowrap">{{ l.deptName || '—' }}</td>
              <td class="nowrap">
                {{ l.dsName || '—' }}
                <DsTierBadge :tier="l.dsTier" short style="margin-left: 6px" />
              </td>
              <td class="nowrap">{{ l.tableName || '—' }}</td>
              <!-- 长 SQL 折叠到约 3 行：短 SQL 原样显示，超长时出现「查看完整 SQL」打开弹窗看全文 -->
              <td class="wrap" style="max-width: 420px">
                <SqlBlock
                  :sql="l.sqlText"
                  :max-height="54"
                  title="完整 SQL"
                  :meta="`${l.userName || '—'} · ${l.dsName || '—'} · ${l.eventTime}`"
                />
              </td>
              <td class="num nowrap">{{ l.durationMs != null ? l.durationMs + ' ms' : '—' }}</td>
              <td class="num nowrap">{{ l.rowCount ?? '—' }}</td>
              <td class="nowrap">
                <span v-if="l.isSlow" class="badge b-amber">慢查询</span>
                <span v-if="l.isTimeout" class="badge b-red" style="margin-left: 4px">超时</span>
                <span v-if="!l.isSlow && !l.isTimeout" style="color: var(--text-2)">—</span>
              </td>
              <td class="nowrap">
                <span class="badge" :class="'b-' + srcOf(l.source).c">{{ srcOf(l.source).t }}</span>
              </td>
              <td class="num nowrap">{{ l.ip || '—' }}</td>
            </tr>
            <tr v-if="!queryRows.length && !loading">
              <td colspan="11" class="loading-cell">没有符合条件的查询日志</td>
            </tr>
          </tbody>
        </table>

        <!-- 变更与授权日志 -->
        <table v-else-if="tab === 'change'" class="table">
          <thead>
            <tr>
              <th style="min-width: 140px">发生时间</th>
              <th>分类 / 变更类型</th>
              <th>动作</th>
              <th>人员</th>
              <th>角色</th>
              <th>对象</th>
              <th>变更前 → 变更后</th>
              <th>详情</th>
              <th>IP</th>
              <th style="width: 110px">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="l in changeRows" :key="l.id">
              <td class="num nowrap">{{ l.eventTime }}</td>
              <!-- 分类只是事件大类；第二行「变更类型」回答这条留痕来自哪个功能模块（工作台/口径台账/运维审计/系统管理） -->
              <td class="nowrap">
                <div>{{ categoryTxt(l.category) }}</div>
                <span
                  v-if="l.changeType"
                  class="badge"
                  :class="'b-' + l.changeType.c"
                  style="font-size: 11px; line-height: 16px; margin-top: 2px"
                >
                  {{ l.changeType.t }}
                </span>
              </td>
              <td class="nowrap">
                <span class="badge" :class="actionClass(l.category, l.action)">{{ l.action }}</span>
              </td>
              <td class="nowrap">{{ l.userName || '—' }}</td>
              <td class="nowrap">{{ l.operatorRole || '—' }}</td>
              <td class="nowrap">
                <span v-if="l.bizNo" style="font-family: var(--mono); font-size: 12px">{{ l.bizNo }}</span>
                <span v-else>{{ l.bizType || '—' }}</span>
                <!-- 变更日志里凡是涉及某个库的动作，都要能看到该库的分级 -->
                <div v-if="l.dsName" style="font-size: 11px; color: var(--text-3)">
                  {{ l.dsName }}
                  <DsTierBadge :tier="l.dsTier" short style="margin-left: 4px" />
                </div>
              </td>
              <td class="wrap" style="font-size: 12px; max-width: 260px">
                <span style="color: var(--red)">{{ l.fromValue || '∅' }}</span>
                <span style="color: var(--text-2)"> → </span>
                <span style="color: var(--green)">{{ l.toValue || '∅' }}</span>
              </td>
              <td class="wrap" style="font-size: 12px; color: var(--text-2); max-width: 320px">{{ l.detail || '—' }}</td>
              <td class="num nowrap">{{ l.ip || '—' }}</td>
              <!-- 操作列固定在最右：工单类日志按内容类型给入口（SQL / 口径快照 / 运维报备） -->
              <td class="nowrap">
                <button v-if="l.sqls && l.sqls.length" class="btn btn-sm sql-text-btn" @click="openSql(l)">
                  查看 SQL（{{ l.sqls.length }}）
                </button>
                <button
                  v-else-if="l.ticketBizType === 'CALIBER'"
                  class="btn btn-sm sql-text-btn"
                  @click="openCaliber(l)"
                >
                  查看口径
                </button>
                <button
                  v-else-if="l.ticketBizType === 'CALC_PARAM'"
                  class="btn btn-sm sql-text-btn"
                  @click="openCalcParam(l)"
                >
                  查看计算参数
                </button>
                <button v-else-if="l.ticketBizType === 'OPS'" class="btn btn-sm sql-text-btn" @click="openOps(l)">
                  查看报备
                </button>
                <span v-else style="color: var(--text-3)">—</span>
              </td>
            </tr>
            <tr v-if="!changeRows.length && !loading">
              <td colspan="10" class="loading-cell">没有符合条件的变更日志</td>
            </tr>
          </tbody>
        </table>

        <!-- 导出日志 -->
        <table v-else class="table">
          <thead>
            <tr>
              <th style="min-width: 140px">发生时间</th>
              <th>人员</th>
              <th>部门</th>
              <th>数据源 / 表</th>
              <th class="num">行数</th>
              <th class="num">文件大小</th>
              <th>审批</th>
              <th>SHA256</th>
              <th>渠道</th>
              <th>IP</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="l in exportRows" :key="l.id">
              <td class="num nowrap">{{ l.eventTime }}</td>
              <td class="nowrap">{{ l.userName || '—' }}</td>
              <td class="nowrap">{{ l.deptName || '—' }}</td>
              <td class="nowrap">
                {{ l.dsName || '—' }} / {{ l.tableName || '—' }}
                <DsTierBadge :tier="l.dsTier" short style="margin-left: 6px" />
              </td>
              <td class="num nowrap">{{ l.rowCount ?? '—' }}</td>
              <td class="num nowrap">{{ l.fileSize != null ? (l.fileSize / 1024).toFixed(1) + ' KB' : '—' }}</td>
              <td class="nowrap">
                <span class="badge" :class="l.isApproved ? 'b-green' : 'b-red'">
                  {{ l.isApproved ? '已批准' : '已拒绝' }}
                </span>
                <span v-if="!l.isApproved && l.denyReason" style="font-size: 12px; color: var(--text-2); margin-left: 4px">
                  {{ l.denyReason }}
                </span>
              </td>
              <td class="nowrap" style="font-family: var(--mono); font-size: 11px">
                {{ l.fileSha256 ? l.fileSha256.slice(0, 12) + '…' : '—' }}
              </td>
              <td class="nowrap">{{ l.exportChannel || '—' }}</td>
              <td class="num nowrap">{{ l.ip || '—' }}</td>
            </tr>
            <tr v-if="!exportRows.length && !loading">
              <td colspan="10" class="loading-cell">没有符合条件的导出记录</td>
            </tr>
          </tbody>
        </table>
      </div>

      <Pager
        :total="total"
        :page="page"
        :page-count="pageCount"
        :size="size"
        :loading="loading"
        @go="goPage"
        @size="onSizeChange"
      >
        <span>共 {{ total }} 条 · 审计日志 append-only（应用层 + DB 账号双重限制）</span>
      </Pager>
    </div>

    <!-- 工单语句明细：审计页直接看到「具体执行的 SQL」 -->
    <AppModal :show="sqlShow" wide title="工单语句明细" @close="sqlShow = false">
      <template v-if="sqlRow">
        <div class="meta" style="display: flex; flex-wrap: wrap; gap: 10px; font-size: 12.5px; margin-bottom: 10px">
          <span>工单：<b style="font-family: var(--mono)">{{ sqlRow.bizNo || '—' }}</b></span>
          <span>动作：<span class="badge" :class="actionClass(sqlRow.category, sqlRow.action)">{{ sqlRow.action }}</span></span>
          <span>人员：<b>{{ sqlRow.userName || '—' }}</b></span>
          <span>时间：{{ sqlRow.eventTime }}</span>
          <span v-if="sqlRow.dsName">
            数据源：<b>{{ sqlRow.dsName }}</b>
            <DsTierBadge :tier="sqlRow.dsTier" short style="margin-left: 4px" />
          </span>
        </div>
        <div v-if="!sqlRow.sqls || !sqlRow.sqls.length" style="color: var(--text-3); font-size: 12.5px">
          该工单没有语句明细（导出审批工单不落 ticket_sql）
        </div>
        <div v-for="s in sqlRow.sqls" :key="s.seqNo" class="sql-item" style="margin-bottom: 10px">
          <div class="hd">
            <span class="badge b-blue">{{ s.statementType || '—' }}</span>
            <span class="badge" :class="'b-' + stmtClassOf(s.stmtClass).c">{{ stmtClassOf(s.stmtClass).t }}</span>
            <span style="color: var(--text-3)">表 <code>{{ s.targetTable || '—' }}</code></span>
            <span class="badge" :class="'b-' + execStatusOf(s.execStatus).c">
              {{ execStatusOf(s.execStatus).t }}
              <template v-if="s.execStatus === 'SUCCESS'"> · 影响 {{ s.affectedRows ?? 0 }} 行</template>
              <template v-if="s.durationMs != null"> · {{ s.durationMs }}ms</template>
            </span>
          </div>
          <!-- 弹窗内直接展示全文（自身滚动）：不撑高弹窗，也不再多套一层弹窗 -->
          <SqlBlock :sql="s.sqlText" :scroll="true" :max-height="200" />
          <div v-if="s.errorMsg" style="font-size: 12px; color: var(--red); margin-top: 4px">
            {{ s.errorCode }} · {{ s.errorMsg }}
          </div>
        </div>
        <div style="color: var(--text-3); font-size: 11.5px">
          语句为工单当前快照（失败重试会重置逐条执行结果），用于回看变更内容与执行结果。
        </div>
      </template>
      <template #footer>
        <button class="btn" @click="sqlShow = false">关闭</button>
      </template>
    </AppModal>

    <!-- 口径审核内容：指标字段级「变更前 → 变更后」 -->
    <AppModal :show="caliberShow" wide title="口径审核内容" @close="caliberShow = false">
      <template v-if="caliberRow">
        <div class="meta" style="display: flex; flex-wrap: wrap; gap: 10px; font-size: 12.5px; margin-bottom: 10px">
          <span>工单：<b style="font-family: var(--mono)">{{ caliberRow.bizNo || '—' }}</b></span>
          <span>
            动作：
            <span class="badge" :class="actionClass(caliberRow.category, caliberRow.action)">{{ caliberRow.action }}</span>
          </span>
          <span>人员：<b>{{ caliberRow.userName || '—' }}</b></span>
          <span>时间：{{ caliberRow.eventTime }}</span>
          <span>
            操作类型：
            <b>{{ CALIBER_OP_TEXT[String(caliberRow.payload?.op || '')] || caliberRow.payload?.op || '—' }}</b>
          </span>
          <span v-if="caliberRow.payload?.metricName">
            指标：<b>{{ caliberRow.payload.metricName }}</b>
          </span>
        </div>
        <div v-if="!caliberRow.payload" class="loading-cell">该工单没有口径快照（历史数据或工单已删除）</div>
        <table v-else class="table">
          <thead>
            <tr>
              <th style="width: 170px">字段</th>
              <th>变更前</th>
              <th>变更后</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in caliberDiff" :key="r.key">
              <td class="nowrap" style="color: var(--text-2)">{{ r.label }}</td>
              <td class="wrap" style="font-size: 12px; color: var(--red); max-width: 300px">{{ r.from }}</td>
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
        <div style="color: var(--text-3); font-size: 11.5px; margin-top: 6px">
          快照取自工单申请时的 payload；口径台账在会签全部通过后才落库。
          <template v-if="caliberRow.payload?.op === 'UPDATE'">
            历史工单的「变更前」只记录了摘要字段，显示为「—」的字段表示当时未纳入快照。
          </template>
        </div>
      </template>
      <template #footer>
        <button class="btn" @click="caliberShow = false">关闭</button>
      </template>
    </AppModal>

    <!-- 运维报备内容 -->
    <AppModal :show="opsShow" wide title="运维报备内容" @close="opsShow = false">
      <template v-if="opsRow">
        <div class="meta" style="display: flex; flex-wrap: wrap; gap: 10px; font-size: 12.5px; margin-bottom: 10px">
          <span>工单：<b style="font-family: var(--mono)">{{ opsRow.bizNo || '—' }}</b></span>
          <span>
            动作：
            <span class="badge" :class="actionClass(opsRow.category, opsRow.action)">{{ opsRow.action }}</span>
          </span>
          <span>人员：<b>{{ opsRow.userName || '—' }}</b></span>
          <span>时间：{{ opsRow.eventTime }}</span>
        </div>
        <div v-if="!opsRow.payload" class="loading-cell">该工单没有报备内容（历史数据或工单已删除）</div>
        <template v-else>
          <div class="field">
            <label>操作标题</label>
            <div>{{ opsRow.payload.opTitle || '—' }}</div>
          </div>
          <div class="field">
            <label>操作说明</label>
            <div style="white-space: pre-wrap">{{ opsRow.payload.opDesc || '—' }}</div>
          </div>
          <div class="field">
            <label>计划操作时间</label>
            <div>{{ opsRow.payload.opTime || '—' }}</div>
          </div>
          <div class="field">
            <label>关联工单</label>
            <div style="font-family: var(--mono); font-size: 12px">{{ opsRow.payload.relatedTickets || '—' }}</div>
          </div>
          <div class="field">
            <label>操作 SQL</label>
            <SqlBlock v-if="opsRow.payload.opSql" :sql="String(opsRow.payload.opSql)" :scroll="true" :max-height="220" />
            <div v-else style="color: var(--text-3)">—</div>
          </div>
        </template>
      </template>
      <template #footer>
        <button class="btn" @click="opsShow = false">关闭</button>
      </template>
    </AppModal>

    <!-- 口径台账 · 计算参数审核内容（V22）：字段级「变更前 → 变更后」 -->
    <AppModal :show="calcParamShow" wide title="口径台账 · 计算参数审核内容" @close="calcParamShow = false">
      <template v-if="calcParamRow">
        <div class="meta" style="display: flex; flex-wrap: wrap; gap: 10px; font-size: 12.5px; margin-bottom: 10px">
          <span>工单：<b style="font-family: var(--mono)">{{ calcParamRow.bizNo || '—' }}</b></span>
          <span>
            动作：
            <span class="badge" :class="actionClass(calcParamRow.category, calcParamRow.action)">
              {{ calcParamRow.action }}
            </span>
          </span>
          <span>人员：<b>{{ calcParamRow.userName || '—' }}</b></span>
          <span>时间：{{ calcParamRow.eventTime }}</span>
          <span>
            操作类型：
            <b>
              {{ CALC_PARAM_OP_TEXT[String(calcParamRow.payload?.op || '')] || calcParamRow.payload?.op || '—' }}
            </b>
          </span>
          <span v-if="calcParamRow.payload?.paramTitle || calcParamRow.payload?.paramName">
            参数：<b>{{ calcParamRow.payload?.paramTitle || calcParamRow.payload?.paramName }}</b>
          </span>
        </div>
        <div v-if="!calcParamRow.payload" class="loading-cell">该工单没有计算参数快照（历史数据或工单已删除）</div>
        <table v-else class="table">
          <thead>
            <tr>
              <th style="width: 170px">字段</th>
              <th>变更前</th>
              <th>变更后</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in calcParamDiff" :key="r.key">
              <td class="nowrap" style="color: var(--text-2)">{{ r.label }}</td>
              <td class="wrap" style="font-size: 12px; color: var(--red); max-width: 300px">{{ r.from }}</td>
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
        <div style="color: var(--text-3); font-size: 11.5px; margin-top: 6px">
          快照取自工单申请时的 payload；计算参数台账在会签全部通过后才落库（与指标口径相互独立，不推 OpenMetadata）。
        </div>
      </template>
      <template #footer>
        <button class="btn" @click="calcParamShow = false">关闭</button>
      </template>
    </AppModal>
  </section>
</template>
