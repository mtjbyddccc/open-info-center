<script setup lang="ts">
/**
 * WorkbenchView · SQL 工作台
 *
 * 三条执行路径（与需求文档 §6 总体业务流程一致）：
 *  ① 全部只读           → 只读账号直连执行（真实实现：Electron 主进程 mysql2/pg）
 *  ② 含变更 + L1/L2 库  → 本地拦截弹窗，转工单或申请授权
 *  ③ 含变更 + L3 开发库 → 客户端直连执行（唯一破例），仅上报操作日志
 *
 * ⚠️ 本地拦截只是体验层；真正的强制在服务端 AST 重新判定 + 只读账号 DB 权限兜底。
 */
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import SqlEditor from '@/components/SqlEditor.vue'
import AppModal from '@/components/AppModal.vue'
import LevelBadge from '@/components/LevelBadge.vue'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/composables/useToast'
import dsHttp, { TIER_LABEL, type DsColumnItem, type DsTableItem } from '@/api/ds'
import queryApi, { sha256Hex, type CostConfirmPayload, type QueryHistoryItem } from '@/api/query'
import ticketApi from '@/api/ticket'
import { assess, matchGrant, LEVEL } from '@/core/assess'
import { classify, highlightSQL } from '@/core/sql'
import { DEMOS } from '@/core/demos'
import type { Assessment } from '@/types'

const auth = useAuthStore()
const router = useRouter()

/** 对象树 / 下拉框用的数据源显示结构（由 `GET /datasources` 映射而来） */
interface DsNode {
  name: string
  db: string
  type: string
  tier: string
  tierName: string
  host: string
}

/* ---------------- 数据源 / 对象树 ---------------- */
const dsList = ref<DsNode[]>([])
const curDs = ref('')
/** 真实数据源视图（与 dsList 同序，按 dsCode 对应），用于取 canSubmit / 阈值等闸门字段 */
const dsGrants = ref<Record<string, { canQuery: boolean; canSubmit: boolean; exportRowThreshold: number }>>({})
/** dsCode → 真实 dsId（调用 /query/run、/exports/* 都要用 id 而不是编码） */
const dsIdByCode = ref<Record<string, number>>({})
/** 加载中 / 错误，用于首屏体验 */
const dsLoading = ref(true)
const dsError = ref('')

/* ---------------- 库表结构（真实读取目标库） ---------------- */
const tables = ref<DsTableItem[]>([])
const tablesLoading = ref(false)
const tablesError = ref('')
/** 表名关键词过滤（336 张表下拉找不动，必须能搜） */
const tableFilter = ref('')

const filteredTables = computed(() => {
  const kw = tableFilter.value.trim().toLowerCase()
  if (!kw) return tables.value
  return tables.value.filter((t) => t.table.toLowerCase().includes(kw))
})

/** 切换数据源时重新拉表清单 */
async function loadTables(dsId: number) {
  tablesLoading.value = true
  tablesError.value = ''
  tables.value = []
  try {
    tables.value = await dsHttp.listTables(dsId)
  } catch (e) {
    tablesError.value = e instanceof Error ? e.message : '表清单加载失败'
  } finally {
    tablesLoading.value = false
  }
}

const curDsMeta = computed(() => dsList.value.find((d) => d.name === curDs.value))
const curTier = computed(() => curDsMeta.value?.tier || 'L1')
const isDirectWriteDs = computed(() => curTier.value === 'L3')

watch(curDs, (code) => {
  const id = dsIdByCode.value[code]
  tableFilter.value = ''
  if (id != null) void loadTables(id)
  else tables.value = []
})

/* ---------------- 编辑器多标签 ---------------- */
interface EditorTab {
  id: number
  title: string
  sql: string
}
let tabSeq = 1
const tabs = reactive<EditorTab[]>([{ id: tabSeq, title: '查询 1', sql: DEMOS.select }])
const activeTabId = ref(1)

const activeTab = computed(() => tabs.find((t) => t.id === activeTabId.value) || tabs[0])
const sqlText = computed({
  get: () => activeTab.value?.sql ?? '',
  set: (v: string) => {
    const t = tabs.find((x) => x.id === activeTabId.value)
    if (t) t.sql = v
  },
})

function addTab() {
  tabSeq++
  const id = tabSeq
  tabs.push({ id, title: `查询 ${id}`, sql: '' })
  activeTabId.value = id
}

function closeTab(id: number) {
  if (tabs.length === 1) return
  const i = tabs.findIndex((t) => t.id === id)
  tabs.splice(i, 1)
  if (activeTabId.value === id) activeTabId.value = tabs[Math.max(0, i - 1)].id
}

/* ---------------- 语句识别（本地预判） ---------------- */
const stmts = computed(() => classify(sqlText.value))
const writeCount = computed(() => stmts.value.filter((s) => !s.readonly).length)
const assessment = computed<Assessment>(() => assess(sqlText.value))

function loadDemo(key: string) {
  sqlText.value = DEMOS[key] ?? ''
}

function formatSQL() {
  // 演示级格式化：关键字大写 + 语句分隔换行
  const kws = [
    'select', 'from', 'where', 'update', 'set', 'delete', 'insert', 'into', 'values',
    'and', 'or', 'order by', 'group by', 'limit', 'join', 'left join', 'inner join', 'on',
  ]
  let s = sqlText.value
  for (const k of kws) {
    s = s.replace(new RegExp('\\b' + k.replace(' ', '\\s+') + '\\b', 'gi'), k.toUpperCase())
  }
  sqlText.value = s
  toast('已格式化（演示级：关键字大写）')
}

/* ---------------- 结果区 ---------------- */
type ResultTab = 'result' | 'msg' | 'hist'
const resTab = ref<ResultTab>('result')

const cols = ref<string[]>([])
const rows = ref<(string | number | null)[][]>([])
const msgs = ref<string[]>([])
const history = ref<QueryHistoryItem[]>([])
const statusText = ref('就绪 · 查询将由服务端用只读账号代执行')
const running = ref(false)

function pushMsg(m: string) {
  msgs.value.unshift(m)
  resTab.value = 'msg'
}

/* ---------------- 执行 ---------------- */

/** 成本熔断弹窗状态（42203 时服务端返回确认令牌） */
const confirmShow = ref(false)
const confirmPayload = ref<CostConfirmPayload | null>(null)
let pendingSql = ''

async function runSQL() {
  if (running.value) return
  const text = sqlText.value.trim()
  if (!text) return toast('请输入 SQL', 'warn')

  const dsId = dsIdByCode.value[curDs.value]
  if (dsId == null) return toast('数据源未加载完成，请稍后重试', 'warn')

  const writes = writeCount.value

  /*
   * 路径 ③：L3 开发测试库 + 含变更
   *
   * 模型 B 红线「客户端零直连」：已取消客户端直连写。
   * 真实路径 = 提交变更工单 →（免审批则）立即触发服务端执行。
   *
   * ⚠️ 不能假设「L3 一定免审批」：L3 只有 NORMAL 语句是 minApprovers=0，
   * HIGH_RISK（无 WHERE 的 UPDATE/DELETE、DROP、跨表写等）仍需 1 人审批。
   * 所以要先用 assess 拿真实人数，再决定「直通执行」还是「引导去选审核人」。
   */
  if (writes > 0 && isDirectWriteDs.value) {
    running.value = true
    statusText.value = '判定中…'
    try {
      const a = await ticketApi.assess(dsId, text)

      // 需要审批：不在工作台硬提，直接带去新建工单页（那里能选审核人）
      if (a.minApprovers > 0) {
        pushMsg(
          `[需审批] 该语句等级 ${a.stmtClass}，需 ${a.minApprovers} 名审核人` +
            `${a.requireOwner ? '（含 Owner）' : ''}，已跳转新建工单页`,
        )
        toast(`该语句需 ${a.minApprovers} 人审批，请在新页选择审核人`, 'warn')
        running.value = false
        statusText.value = '就绪'
        router.push({ name: 'ticket-new', query: { ds: String(dsId), sql: text } })
        return
      }

      statusText.value = 'L3 免审批直通：提交工单 → 服务端执行中…'
      const t = await ticketApi.submit({
        dsId,
        title: `L3 直连变更（${curDs.value}）`,
        reason: 'L3 开发测试库变更，走免审批快速通道（仍建单留痕）',
        sql: text,
        auditorUserIds: [],
      })
      if (t.status === 'APPROVED') {
        const done = await ticketApi.execute(t.ticketNo)
        if (done.status === 'SUCCESS') {
          const n = (done.sqls || []).reduce((s, x) => s + (x.affectedRows || 0), 0)
          pushMsg(`[L3 工单] ${t.ticketNo} 执行成功 · 影响 ${n} 行 · 审计已记录`)
          toast(`L3 变更执行成功 · 影响 ${n} 行`)
        } else {
          pushMsg(
            `[L3 工单] ${t.ticketNo} 状态 ${done.status}：${done.errorMsg || '未知原因'}` +
              `（工单可重新提审）`,
          )
          toast('L3 变更执行失败，详情见消息页', 'warn')
        }
      } else {
        pushMsg(`[L3 工单] ${t.ticketNo} 需要人工审批（状态 ${t.status}），请到工单详情补选审核人`)
        toast('该语句需要审批，已建单，请到工单页补选审核人', 'warn')
      }
    } catch (e) {
      pushMsg(`[错误] ${e instanceof Error ? e.message : String(e)}`)
      statusText.value = '执行失败'
    } finally {
      running.value = false
      if (statusText.value !== '执行失败') statusText.value = '就绪'
      void refreshHistory()
    }
    return
  }

  // 路径 ②：含变更 + L1/L2 → 拦截（服务端也会拒，这里只是提前拦避免无效请求）
  if (writes > 0) {
    openBlock()
    return
  }

  // 路径 ①：全部只读 → 服务端代执行
  await execReadOnly(dsId, text)
}

/** 只读查询执行（含成本熔断的二次确认） */
async function execReadOnly(dsId: number, text: string, confirmToken?: string) {
  running.value = true
  statusText.value = '服务端执行中…'
  try {
    const r = await queryApi.run(dsId, text, { maxRows: 1000, timeoutSec: 30, confirmToken })
    cols.value = r.cols
    rows.value = r.rows
    resTab.value = 'result'
    const trunc = r.truncated ? '（已截断，仅返回前 1000 行）' : ''
    statusText.value = `查询成功 · ${r.rowCount} 行 · ${r.durationMs}ms${trunc}${r.isSlow ? ' · 慢查询' : ''}`
    if (r.truncated) pushMsg(`结果超过 1000 行上限，已截断；请加 LIMIT 或缩小范围`)
  } catch (e) {
    const err = e as { code?: number; message?: string; data?: unknown }
    // 成本熔断：服务端返回 42203 + 确认令牌，需用户二次确认后携令牌重发
    if (err.code === 42203) {
      const d = err.data as CostConfirmPayload | undefined
      if (d && d.confirmToken) {
        confirmPayload.value = d
        pendingSql = text
        confirmShow.value = true
        statusText.value = '该查询无 WHERE 过滤（全表扫描），等待确认'
        return
      }
    }
    pushMsg(`[错误] ${err.message || String(e)}`)
    statusText.value = '执行失败'
  } finally {
    running.value = false
  }
}

/** 确认执行高成本查询 */
async function confirmHighCost() {
  const p = confirmPayload.value
  confirmShow.value = false
  const dsId = dsIdByCode.value[curDs.value]
  if (!p || dsId == null) return
  await execReadOnly(dsId, pendingSql, p.confirmToken)
}

async function refreshHistory() {
  try {
    const r = await queryApi.history(1, 20)
    history.value = r.records
  } catch {
    // 历史拉取失败不影响主流程
    history.value = []
  }
}

/* ---------------- 拦截弹窗 ---------------- */
const blockShow = ref(false)
const blockHits = computed(() => {
  const first = assessment.value.stmts.find((s) => !s.readonly)
  if (!first || !auth.currentUser) return null
  return matchGrant(first, auth.currentUser.name, curDs.value, [])
})

function openBlock() {
  blockShow.value = true
}

function blockToTicket() {
  blockShow.value = false
  router.push({ name: 'ticket-new', query: { sql: sqlText.value, ds: curDs.value } })
}

function blockToGrant() {
  blockShow.value = false
  // 授权由管理员配置（没有自助申请单），这里只引导去看自己的权限清单
  toast('请把这条语句发给管理员，在「系统管理 → 数据源授权」为你开通', 'warn')
  router.push({ name: 'my-grants' })
}

/* ---------------- 表结构弹窗（真实读取目标库） ---------------- */
const schemaShow = ref(false)
const schemaTable = ref('')
const schemaCols = ref<DsColumnItem[]>([])
const schemaLoading = ref(false)
const schemaError = ref('')

async function openSchema(t: string) {
  schemaTable.value = t
  schemaCols.value = []
  schemaError.value = ''
  schemaShow.value = true
  const dsId = dsIdByCode.value[curDs.value]
  if (dsId == null) {
    schemaError.value = '数据源未加载完成'
    return
  }
  schemaLoading.value = true
  try {
    schemaCols.value = await dsHttp.listColumns(dsId, t)
  } catch (e) {
    schemaError.value = e instanceof Error ? e.message : '字段读取失败'
  } finally {
    schemaLoading.value = false
  }
}

/* ---------------- 导出管控 ---------------- */
const exportShow = ref(false)
const exportInfo = reactive({
  table: '',
  rows: 0,
  cols: 0,
  blocked: false,
  needApprove: false,
  reason: '',
  /** 服务端判定的 decision（ALLOW / NEED_APPROVAL / DENY） */
  decision: 'ALLOW' as 'ALLOW' | 'NEED_APPROVAL' | 'DENY',
  threshold: 10000,
  exporting: false,
})

/**
 * 点「导出」→ 先问服务端三态决策，再决定直接导 / 走审批 / 拒绝。
 *
 * 客户端本地不再自行判断阈值 —— 敏感表清单已砍（D15），只剩行数阈值一道闸，
 * 而阈值存在 `ds_datasource.export_row_threshold`，只有服务端知道。
 */
async function doExport() {
  if (!rows.value.length) return toast('请先执行查询得到结果', 'warn')
  const dsId = dsIdByCode.value[curDs.value]
  if (dsId == null) return toast('数据源未加载完成', 'warn')

  const t = assessment.value.table || 'unknown'
  const n = rows.value.length

  exportInfo.table = t
  exportInfo.rows = n
  exportInfo.cols = cols.value.length
  exportInfo.blocked = false
  exportInfo.needApprove = false
  exportInfo.reason = ''
  exportInfo.decision = 'ALLOW'
  exportInfo.exporting = false

  try {
    const r = await queryApi.checkExport(dsId, t, n, cols.value)
    exportInfo.decision = r.decision
    exportInfo.threshold = r.threshold
    if (r.decision === 'DENY') {
      exportInfo.blocked = true
      exportInfo.reason = r.denyReason || '服务端拒绝本次导出'
    } else if (r.decision === 'NEED_APPROVAL') {
      exportInfo.needApprove = true
      exportInfo.reason = `导出 ${n.toLocaleString()} 行，超过该库阈值 ${r.threshold.toLocaleString()} 行 · 需提交导出审批`
    } else {
      exportInfo.reason = `未超阈值（${r.threshold.toLocaleString()} 行），可直接导出；导出事件将写入审计`
    }
  } catch (e) {
    exportInfo.blocked = true
    exportInfo.reason = e instanceof Error ? e.message : '导出前检查失败'
  }
  exportShow.value = true
}

/** 把当前结果集序列化成 CSV（导出文件本体，用于算指纹与落盘） */
function toCsv(): string {
  const esc = (v: unknown) => {
    const s = v === null || v === undefined ? '' : String(v)
    return /[",\n]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s
  }
  const lines = [cols.value.map(esc).join(',')]
  for (const r of rows.value) lines.push(r.map(esc).join(','))
  return lines.join('\r\n')
}

async function confirmExport() {
  if (exportInfo.blocked) {
    // 被拒也要留痕：服务端要求 denyReason 有值
    const dsId = dsIdByCode.value[curDs.value]
    if (dsId != null) {
      try {
        await queryApi.reportExport({
          eventTime: nowText(),
          dsId,
          tableName: exportInfo.table,
          rowCount: exportInfo.rows,
          columns: cols.value,
          // 被拒时没有真实文件，用「拒绝原因 + 表名」的指纹占位，保证 64 位格式
          fileSha256: await sha256Hex(`denied|${exportInfo.table}|${exportInfo.reason}`),
          isApproved: false,
          denyReason: exportInfo.reason,
        })
        toast('导出已被拒绝，事件已留痕')
      } catch (e) {
        toast(e instanceof Error ? e.message : '留痕失败', 'warn')
      }
    }
    exportShow.value = false
    return
  }

  if (exportInfo.needApprove) {
    // 超阈值：提交导出审批工单，审批通过后再回来导出
    const dsId = dsIdByCode.value[curDs.value]
    if (dsId == null) return
    exportInfo.exporting = true
    try {
      // 审核人从服务端候选池取（自审禁止，服务端已排除本人）
      const pool = await ticketApi.auditors(dsId)
      if (!pool.auditors.length) {
        toast('该数据源未配置审核人，无法提交导出审批，请联系管理员', 'warn')
        return
      }
      const need = Math.max(pool.minApprovers, 1)
      const picked = pool.auditors.slice(0, Math.max(need, pool.requireOwner ? 2 : need))
      const t = await queryApi.submitExportTicket({
        dsId,
        tableName: exportInfo.table,
        rowCount: exportInfo.rows,
        columns: cols.value,
        reason: `结果导出：${exportInfo.table} ${exportInfo.rows} 行`,
        auditorUserIds: picked.map((a) => a.userId),
      })
      exportShow.value = false
      toast(`导出审批工单 ${t.ticketNo} 已提交，请在工单页跟进`)
      router.push({ name: 'ticket-detail', params: { no: t.ticketNo } })
    } catch (e) {
      toast(e instanceof Error ? e.message : '提交导出审批失败', 'warn')
    } finally {
      exportInfo.exporting = false
    }
    return
  }

  // ALLOW：生成 CSV → 算指纹 → 下载 → 上报审计
  const dsId = dsIdByCode.value[curDs.value]
  if (dsId == null) return
  exportInfo.exporting = true
  try {
    const csv = toCsv()
    const hash = await sha256Hex(csv)
    const bytes = new TextEncoder().encode(csv).length

    // 触发浏览器下载
    const blob = new Blob(['\ufeff' + csv], { type: 'text/csv;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `${exportInfo.table}_${Date.now()}.csv`
    a.click()
    URL.revokeObjectURL(url)

    await queryApi.reportExport({
      eventTime: nowText(),
      dsId,
      tableName: exportInfo.table,
      rowCount: exportInfo.rows,
      columns: cols.value,
      fileSha256: hash,
      fileSize: bytes,
      isApproved: false, // 未超阈值，无需审批
    })
    exportShow.value = false
    toast(`导出成功 · ${exportInfo.rows} 行 · 已写入导出审计`)
  } catch (e) {
    toast(e instanceof Error ? e.message : '导出失败', 'warn')
  } finally {
    exportInfo.exporting = false
  }
}

/** 服务端要求 yyyy-MM-dd HH:mm:ss 格式 */
function nowText(): string {
  const d = new Date()
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

/* ---------------- 初始化 ---------------- */
onMounted(async () => {
  await loadDatasources()
  await refreshHistory()
})

/**
 * 拉取「我有权限的」数据源清单（服务端第一道闸门）。
 *
 * 服务端只下发 can_query / can_submit 为真的库，并过滤停用库；
 * 这里把结果映射成本前端沿用的 DataSource 结构，供对象树与下拉框使用。
 * 无授权时列表为空 —— 界面应显示「未授权」提示而不是报错。
 */
async function loadDatasources() {
  dsLoading.value = true
  dsError.value = ''
  try {
    const views = await dsHttp.listForCurrentUser()
    const grants: Record<string, { canQuery: boolean; canSubmit: boolean; exportRowThreshold: number }> = {}
    const ids: Record<string, number> = {}
    dsList.value = views.map((v) => {
      grants[v.dsCode] = {
        canQuery: v.canQuery,
        canSubmit: v.canSubmit,
        exportRowThreshold: v.exportRowThreshold,
      }
      // 查询/导出接口都按真实 dsId 调用，这里留一份编码 → id 的映射
      ids[v.dsCode] = v.id
      return {
        name: v.dsCode,
        db: v.dbName,
        // 类型只用于界面展示，但显示错的库类型会让人误判 SQL 方言，必须如实反映
        type: v.dbType === 'SQLSERVER' ? 'SQL Server' : v.dbType === 'MYSQL' ? 'MySQL' : v.dbType,
        tier: v.tier || 'L1',
        tierName: TIER_LABEL[v.tier] || v.tier,
        host: `${v.host}:${v.port}`,
      }
    })
    dsGrants.value = grants
    dsIdByCode.value = ids
    if (dsList.value.length && !dsList.value.some((d) => d.name === curDs.value)) {
      curDs.value = dsList.value[0].name
    }
  } catch (e) {
    dsError.value = e instanceof Error ? e.message : '数据源加载失败'
  } finally {
    dsLoading.value = false
  }
}
</script>

<template>
  <section id="pg-workbench" class="page on">
    <!-- 左侧对象树 -->
    <div class="wb-left">
      <div class="hd">
        <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
          <ellipse cx="12" cy="5" rx="8" ry="3" />
          <path d="M4 5v14c0 1.66 3.58 3 8 3s8-1.34 8-3V5" />
          <path d="M4 13c0 1.66 3.58 3 8 3s8-1.34 8-3" />
        </svg>
        对象浏览
      </div>
      <div class="tree">
        <div class="grp">我的数据源（按授权下发）</div>
        <div v-if="dsLoading" class="hint">正在加载数据源…</div>
        <div v-else-if="dsError" class="hint" style="color: var(--red)">{{ dsError }}</div>
        <div v-else-if="!dsList.length" class="hint">
          暂无已授权数据源<br />请联系管理员在「管理台 → 数据源授权」为你开通
        </div>
        <template v-for="d in dsList" :key="d.name">
          <div class="ds" :class="{ cur: d.name === curDs }" @click="curDs = d.name">
            <span>{{ d.name }}</span>
            <span class="cur-mark">{{ d.tier }}</span>
          </div>
          <template v-if="d.name === curDs">
            <div class="tbl-filter">
              <input
                v-model="tableFilter"
                type="text"
                placeholder="搜索表名…"
                :disabled="tablesLoading || !tables.length"
              />
            </div>
            <div v-if="tablesLoading" class="hint">正在从目标库读取表清单…</div>
            <div v-else-if="tablesError" class="hint" style="color: var(--red)">{{ tablesError }}</div>
            <div v-else-if="!tables.length" class="hint">该库未读到任何表</div>
            <template v-else>
              <div v-for="t in filteredTables" :key="t.table" class="tbl">
                <span @click="sqlText = `SELECT TOP 100 * FROM ${t.table};`">{{ t.table }}</span>
                <span class="rows">{{ t.columnCount }} 列</span>
                <span class="st" title="表结构" @click.stop="openSchema(t.table)">结构</span>
              </div>
              <div v-if="!filteredTables.length" class="hint">没有匹配「{{ tableFilter }}」的表</div>
            </template>
          </template>
        </template>
        <div v-if="dsList.length" class="hint">
          表清单由服务端用只读账号从目标库实时读取（共 {{ tables.length }} 张）。<br />
          L3 开发测试库的写操作走免审批工单，仍会建单留痕。
        </div>
      </div>
    </div>

    <!-- 主区 -->
    <div class="wb-main">
      <div class="wb-topbar">
        <span style="color: var(--text-3); font-size: 12px">数据源</span>
        <select v-model="curDs" :disabled="!dsList.length">
          <option v-for="d in dsList" :key="d.name" :value="d.name">
            {{ d.name }} · {{ d.type }}（{{ d.tierName }}）
          </option>
          <option v-if="!dsList.length" value="">（无已授权数据源）</option>
        </select>
        <span style="color: var(--text-3); font-size: 12px">库</span>
        <select :disabled="!dsList.length">
          <option>{{ curDsMeta?.db || '—' }}</option>
          <option v-if="curDsMeta?.db">information_schema</option>
        </select>
        <div class="divider"></div>
        <button class="btn btn-primary btn-sm" :disabled="running || !dsList.length" @click="runSQL">▶ 执行</button>
        <button class="btn btn-sm" @click="formatSQL">格式化</button>
        <button class="btn btn-sm" @click="toast('查询已中断（演示）', 'warn')">■ 停止</button>
        <button class="btn btn-sm" :disabled="!dsList.length" @click="doExport">导出</button>
        <div class="spacer"></div>
        <div class="run-tip">执行 <span class="kbd">Ctrl</span>+<span class="kbd">Enter</span> · 超时 30s · 最多加载 1000 行</div>
      </div>

      <!-- 编辑器 -->
      <div class="editor">
        <div class="ed-tabs">
          <div
            v-for="t in tabs"
            :key="t.id"
            class="ed-tab"
            :class="{ on: t.id === activeTabId }"
            @click="activeTabId = t.id"
          >
            {{ t.title }}
            <span v-if="tabs.length > 1" class="x" @click.stop="closeTab(t.id)">✕</span>
          </div>
          <div class="ed-tab" style="border-right: 0" @click="addTab">＋</div>
        </div>

        <SqlEditor v-model="sqlText" @run="runSQL" />

        <div class="stmt-bar">
          <span>语句识别：</span>
          <span v-if="!stmts.length" class="lit">（空）</span>
          <span v-for="(s, i) in stmts" :key="i" class="lit">
            <span :class="s.readonly ? 'ok' : 'bad'">{{ s.readonly ? '只读' : '变更' }}</span>
            {{ s.type }}
          </span>
          <span v-if="writeCount" class="lit">
            综合等级 <LevelBadge :level="assessment.level" />
          </span>
          <span style="margin-left: auto" class="ok">本地 SqlGuard · 仅为体验层</span>
          <div class="demo-btns">
            <button @click="loadDemo('select')">示例：查询</button>
            <button @click="loadDemo('update')">示例：变更</button>
            <button @click="loadDemo('single')">示例：单行变更</button>
            <button @click="loadDemo('pseudo')">示例：伪 WHERE</button>
            <button @click="loadDemo('danger')">示例：高危 DELETE</button>
          </div>
        </div>
      </div>

      <!-- 结果区 -->
      <div class="wb-result">
        <div class="res-tabs">
          <div class="res-tab" :class="{ on: resTab === 'result' }" @click="resTab = 'result'">结果</div>
          <div class="res-tab" :class="{ on: resTab === 'msg' }" @click="resTab = 'msg'">
            消息<span v-if="msgs.length" class="cnt">{{ msgs.length }}</span>
          </div>
          <div class="res-tab" :class="{ on: resTab === 'hist' }" @click="resTab = 'hist'">
            查询历史<span class="cnt">{{ history.length }}</span>
          </div>
        </div>

        <div class="res-body">
          <!-- 结果 -->
          <template v-if="resTab === 'result'">
            <table v-if="rows.length" class="table">
              <thead>
                <tr>
                  <th v-for="c in cols" :key="c">{{ c }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(r, i) in rows" :key="i">
                  <td v-for="(v, j) in r" :key="j" :class="typeof v === 'number' ? 'num' : ''">{{ v }}</td>
                </tr>
              </tbody>
            </table>
            <div v-else class="loading-cell">尚未执行查询 · 输入只读语句后按 Ctrl+Enter</div>
          </template>

          <!-- 消息 -->
          <template v-else-if="resTab === 'msg'">
            <div class="msg-log">
              <div v-if="!msgs.length" style="color: var(--text-3)">暂无消息</div>
              <div v-for="(m, i) in msgs" :key="i">{{ m }}</div>
            </div>
          </template>

          <!-- 历史 -->
          <template v-else>
            <table class="table">
              <thead>
                <tr><th>时间</th><th>数据源</th><th>SQL</th><th>耗时</th><th>行数</th><th>标记</th></tr>
              </thead>
              <tbody>
                <tr v-for="(h, i) in history" :key="i">
                  <td class="num nowrap">{{ h.eventTime }}</td>
                  <td class="nowrap">{{ h.dsName || '—' }}</td>
                  <td class="wrap" style="font: 11.5px var(--mono)">{{ h.sqlText }}</td>
                  <td class="num nowrap">{{ h.durationMs != null ? h.durationMs + ' ms' : '—' }}</td>
                  <td class="num nowrap">{{ h.rowCount ?? '—' }}</td>
                  <td class="nowrap">
                    <span v-if="h.isTimeout" class="badge b-red">超时</span>
                    <span v-else-if="h.isSlow" class="badge b-amber">慢查询</span>
                    <span v-else style="color: var(--text-3)">—</span>
                  </td>
                </tr>
                <tr v-if="!history.length">
                  <td colspan="6" class="loading-cell">暂无查询记录</td>
                </tr>
              </tbody>
            </table>
          </template>
        </div>

        <div class="res-status"><span class="dot"></span>{{ statusText }}</div>
      </div>
    </div>

    <!-- ============ 变更拦截弹窗 ============ -->
    <AppModal :show="blockShow" wide title="⚠ 已拦截：包含变更语句" title-color="var(--red)" @close="blockShow = false">
      <div>
        检测到 <b>{{ stmts.length }}</b> 条语句，其中 <b style="color: var(--red)">{{ writeCount }}</b> 条为<b>变更操作</b>。
        当前数据源 <b>{{ curDs }}</b>（{{ curTier }} {{ curDsMeta?.tierName }}），变更语句不允许在客户端直接执行，
        请提交工单，审核全部通过后由你点击执行。
      </div>
      <div style="font-size: 12px; color: var(--text-3)">
        提示：L3 开发测试库（如 dev-order-db）的写操作可直连执行，仅记录操作日志 —— 可在左上角切换数据源体验。
      </div>

      <div class="block-list">
        <div v-for="(s, i) in stmts" :key="i" class="li">
          <span class="badge" :class="s.readonly ? 'b-green' : 'b-red'">{{ s.readonly ? '只读' : '变更' }}</span>
          <span style="font-weight: 600">{{ s.type }}</span>
          <code>{{ s.sql.replace(/\s+/g, ' ') }}</code>
        </div>
      </div>

      <!-- 可写集合分析 -->
      <div class="blast" :class="assessment.level">
        <div class="bh">可写集合（平台执行时能保证触及的行集合上界）</div>
        <div class="bm">
          <LevelBadge :level="assessment.level" />
          <span class="num">{{ assessment.blast }}</span>
          <span class="spacer"></span>
          <span v-if="assessment.est != null" class="sub">
            EXPLAIN 预估 <b>{{ assessment.est.toLocaleString() }}</b> 行
          </span>
        </div>
        <div class="bw">
          判定依据：<b>{{ assessment.scope?.label || '—' }}</b>
        </div>
      </div>

      <!-- 判定明细 -->
      <div v-for="(h, i) in assessment.hits" :key="i" class="risk-line" :class="h.sev === 'err' ? 'risk-HIGH' : h.sev === 'warn' ? 'risk-MID' : 'risk-LOW'">
        <b style="flex: none">{{ h.code }}</b><span>{{ h.text }}</span>
      </div>

      <!-- 命中授权 -->
      <div class="hit-strip" :class="blockHits ? 'hit' : 'miss'">
        <span class="ic">{{ blockHits ? '✓' : '○' }}</span>
        <div v-if="blockHits">
          <b>命中授权 {{ blockHits.id }}</b>（{{ blockHits.scopeDesc }}）→
          {{ blockHits.autoApprove ? '可免人工审批，服务端直接排队执行' : '需审核人确认' }}
        </div>
        <div v-else>
          该语句<b>未命中任何生效授权</b>，提交后需人工审批。
          <span v-if="assessment.level === 'L1'">且因等级为 L1，须走<b>二级审批</b>。</span>
        </div>
      </div>

      <div class="guard-tip">
        双层防御：本地解析仅为体验层拦截；即使被绕过，只读账号在数据库层也将直接拒绝写入（解析失败按变更处理）。
      </div>

      <template #footer>
        <button class="btn" @click="blockShow = false">返回修改</button>
        <button class="btn" @click="blockToGrant">申请此范围权限</button>
        <button class="btn btn-primary" @click="blockToTicket">转为工单，提交审核 →</button>
      </template>
    </AppModal>

    <!-- ============ 表结构弹窗（真实字段） ============ -->
    <AppModal :show="schemaShow" wide :title="`表结构 · ${schemaTable}`" @close="schemaShow = false">
      <div style="padding: 0; margin: -16px -18px">
        <div v-if="schemaLoading" class="loading-cell">正在从目标库读取字段…</div>
        <div v-else-if="schemaError" class="loading-cell" style="color: var(--red)">{{ schemaError }}</div>
        <div v-else-if="!schemaCols.length" class="loading-cell">该表没有读到字段</div>
        <table v-else class="table">
          <thead>
            <tr><th>#</th><th>字段</th><th>类型</th><th>可空</th></tr>
          </thead>
          <tbody>
            <tr v-for="c in schemaCols" :key="c.column">
              <td class="num">{{ c.position }}</td>
              <td><b>{{ c.column }}</b></td>
              <td class="num">{{ c.dataType }}</td>
              <td>
                <span class="badge" :class="c.nullable ? 'b-gray' : 'b-blue'">
                  {{ c.nullable ? '是' : '否' }}
                </span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <template #footer>
        <button class="btn" @click="schemaShow = false">关闭</button>
      </template>
    </AppModal>

    <!-- ============ 导出管控弹窗 ============ -->
    <AppModal :show="exportShow" title="数据导出管控" @close="exportShow = false">
      <div class="info-list" style="margin-bottom: 10px">
        <div class="row"><span class="k">数据源</span><span class="v">{{ curDs }}</span></div>
        <div class="row"><span class="k">表</span><span class="v">{{ exportInfo.table }}</span></div>
        <div class="row"><span class="k">行数</span><span class="v">{{ exportInfo.rows.toLocaleString() }} 行</span></div>
        <div class="row"><span class="k">列数</span><span class="v">{{ exportInfo.cols }} 列</span></div>
        <div class="row"><span class="k">行数阈值</span><span class="v">{{ exportInfo.threshold.toLocaleString() }} 行（超过需审批）</span></div>
      </div>
      <div
        class="risk-line"
        :class="exportInfo.blocked ? 'risk-HIGH' : exportInfo.needApprove ? 'risk-MID' : 'risk-LOW'"
      >
        <b style="flex: none">{{ exportInfo.blocked ? '禁止' : exportInfo.needApprove ? '需审批' : '允许' }}</b>
        <span>{{ exportInfo.reason }}</span>
      </div>
      <div style="color: var(--text-3); font-size: 12px; margin-top: 6px">
        导出是独立审计事件：记录用户、数据源、表、行数、涉及列、文件 SHA-256 指纹与时间，永久留痕。
      </div>
      <template #footer>
        <button class="btn" @click="exportShow = false">取消</button>
        <button class="btn btn-primary" :disabled="exportInfo.exporting" @click="confirmExport">
          {{
            exportInfo.exporting
              ? '处理中…'
              : exportInfo.blocked
                ? '记录拒绝'
                : exportInfo.needApprove
                  ? '提交导出审批'
                  : '确认导出'
          }}
        </button>
      </template>
    </AppModal>

    <!-- ============ 高成本查询二次确认（成本熔断） ============ -->
    <AppModal :show="confirmShow" title="高成本查询二次确认" title-color="var(--amber)" @close="confirmShow = false">
      <div class="scope-box">
        <div class="t">该查询没有 WHERE 过滤（全表扫描）</div>
        <div>
          服务端预估扫描行数超过
          <b>{{ (confirmPayload?.estScanRows || 0).toLocaleString() }}</b>
          行，直接执行可能拖慢目标库。
        </div>
        <div style="margin-top: 6px">
          确认令牌 <code>{{ (confirmPayload?.confirmToken || '').slice(0, 16) }}…</code>
          · {{ confirmPayload?.expireInSec }} 秒内有效 · 仅可使用一次
        </div>
      </div>
      <div class="risk-line risk-MID" style="margin-top: 10px">
        <b style="flex: none">建议</b>
        <span>加上 WHERE 条件或 LIMIT 缩小范围，比确认全表扫描更安全；确认执行也会记入审计。</span>
      </div>
      <template #footer>
        <button class="btn" @click="confirmShow = false">取消，我去改 SQL</button>
        <button class="btn btn-primary" @click="confirmHighCost">确认执行全表扫描</button>
      </template>
    </AppModal>
  </section>
</template>
