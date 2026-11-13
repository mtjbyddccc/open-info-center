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
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import SqlEditor from '@/components/SqlEditor.vue'
import AppModal from '@/components/AppModal.vue'
import LevelBadge from '@/components/LevelBadge.vue'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/composables/useToast'
import api from '@/mock/api'
import dsHttp, { TIER_LABEL } from '@/api/ds'
import { assess, matchGrant, LEVEL } from '@/core/assess'
import { classify, highlightSQL } from '@/core/sql'
import { DEMOS, TABLES, T_ORDER_SCHEMA, SENSITIVE_TABLES, type DataSource } from '@/mock/seed'
import type { Assessment } from '@/types'

const auth = useAuthStore()
const router = useRouter()

/* ---------------- 数据源 / 对象树 ---------------- */
const dsList = ref<DataSource[]>([])
const curDs = ref('')
/** 真实数据源视图（与 dsList 同序，按 dsCode 对应），用于取 canSubmit / 阈值等闸门字段 */
const dsGrants = ref<Record<string, { canQuery: boolean; canSubmit: boolean; exportRowThreshold: number }>>({})
/** 加载中 / 错误，用于首屏体验 */
const dsLoading = ref(true)
const dsError = ref('')

const curDsMeta = computed(() => dsList.value.find((d) => d.name === curDs.value))
const curTier = computed(() => curDsMeta.value?.tier || 'L1')
const isDirectWriteDs = computed(() => curTier.value === 'L3')

const tables = computed<[string, string][]>(() => TABLES[curDs.value] || [])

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
  sqlText.value = DEMOS[key]
  if (key === 'devwrite') curDs.value = 'dev-order-db'
  if (key !== 'devwrite' && curDs.value === 'dev-order-db' && key === 'single') curDs.value = 'prod-order-db'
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
const rows = ref<(string | number)[][]>([])
const msgs = ref<string[]>([])
const history = ref<[string, string, string, string][]>([])
const statusText = ref('就绪 · 结果将以只读账号直连目标库执行')
const running = ref(false)

function pushMsg(m: string) {
  msgs.value.unshift(m)
  resTab.value = 'msg'
}

/* ---------------- 执行 ---------------- */
async function runSQL() {
  if (running.value) return
  const text = sqlText.value.trim()
  if (!text) return toast('请输入 SQL', 'warn')

  const writes = writeCount.value

  // 路径 ③：L3 开发测试库 → 允许直连写
  if (writes > 0 && isDirectWriteDs.value) {
    running.value = true
    statusText.value = `L3 库直连执行中…（不经服务端，仅记录操作日志）`
    try {
      const r = await api.query.directWrite(text, curDs.value, auth.currentUser!)
      pushMsg(`[L3 直连] ${curDs.value} · 影响 ${r.rows} 行 · ${r.ms}ms · 操作日志已上报（CLIENT）`)
      toast('L3 库直连写执行成功 · 已记录操作日志')
    } catch (e: any) {
      pushMsg(`[错误] ${e.message}`)
    } finally {
      running.value = false
      statusText.value = '就绪'
    }
    return
  }

  // 路径 ②：含变更 + L1/L2 → 拦截
  if (writes > 0) {
    openBlock()
    return
  }

  // 路径 ①：全部只读 → 直连执行
  running.value = true
  statusText.value = '执行中…'
  try {
    const r = await api.query.run(text, curDs.value, auth.currentUser!)
    cols.value = r.cols
    rows.value = r.rows
    resTab.value = 'result'
    statusText.value = `查询成功 · ${r.rows.length} 行 · ${r.ms}ms · 只读账号直连 ${curDs.value}`
    history.value = await api.query.history()
  } catch (e: any) {
    pushMsg(`[错误] ${e.message}`)
    statusText.value = '执行失败'
  } finally {
    running.value = false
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
  router.push({ name: 'grant-apply', query: { sql: sqlText.value, ds: curDs.value } })
}

/* ---------------- 表结构弹窗 ---------------- */
const schemaShow = ref(false)
const schemaTable = ref('')

function openSchema(t: string) {
  schemaTable.value = t
  schemaShow.value = true
}

/* ---------------- 导出管控 ---------------- */
const exportShow = ref(false)
const exportInfo = reactive({ table: 't_order', rows: 0, cols: 0, blocked: false, needApprove: false, reason: '' })

function doExport() {
  if (!rows.value.length) return toast('请先执行查询得到结果', 'warn')

  const t = assessment.value.table || 't_order'
  const sens = SENSITIVE_TABLES.find((s) => s.table === t)
  const n = rows.value.length
  exportInfo.table = t
  exportInfo.rows = n
  exportInfo.cols = cols.value.length
  exportInfo.blocked = false
  exportInfo.needApprove = false
  exportInfo.reason = ''

  if (sens && sens.policy.includes('禁止导出')) {
    exportInfo.blocked = true
    exportInfo.reason = `命中敏感表 ${t}（${sens.lvl}）· ${sens.policy}`
  } else if (n > 10000) {
    exportInfo.needApprove = true
    exportInfo.reason = `导出 ${n.toLocaleString()} 行，超过阈值 10,000 行 · 需提交导出审批`
  } else if (sens) {
    exportInfo.needApprove = true
    exportInfo.reason = `命中敏感表 ${t}（${sens.lvl}）· ${sens.policy}`
  } else {
    exportInfo.reason = '未超阈值、未命中敏感表，可直接导出（导出动作本身将写入审计）'
  }
  exportShow.value = true
}

async function confirmExport() {
  if (exportInfo.blocked) return toast('该表禁止导出，请走数据申请流程', 'warn')
  await api.audit.reportExport(auth.currentUser!, curDs.value, exportInfo.table, exportInfo.rows, exportInfo.cols)
  exportShow.value = false
  toast(exportInfo.needApprove ? '导出审批已提交（演示：待审批）' : '导出成功 · 已写入导出审计')
}

/* ---------------- 初始化 ---------------- */
onMounted(async () => {
  await loadDatasources()
  history.value = await api.query.history()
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
    dsList.value = views.map((v) => {
      grants[v.dsCode] = {
        canQuery: v.canQuery,
        canSubmit: v.canSubmit,
        exportRowThreshold: v.exportRowThreshold,
      }
      return {
        name: v.dsCode,
        db: v.dbName,
        type: v.dbType === 'SQLSERVER' ? 'PostgreSQL' : 'MySQL',
        tier: (v.tier as DataSource['tier']) || 'L1',
        tierName: TIER_LABEL[v.tier] || v.tier,
        host: `${v.host}:${v.port}`,
        // 凭证永不下发（模型 B），此处仅占位给旧模板用
        readonlyAccount: '—',
        auditors: [],
        status: 1,
      } as DataSource
    })
    dsGrants.value = grants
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
            <div v-for="[t, cnt] in tables" :key="t" class="tbl">
              <span @click="sqlText = `SELECT * FROM ${t} LIMIT 100;`">{{ t }}</span>
              <span class="rows">{{ cnt }}</span>
              <span class="st" title="表结构" @click.stop="openSchema(t)">结构</span>
            </div>
          </template>
        </template>
        <div v-if="dsList.length" class="hint">
          表清单按我的授权范围渲染；未授权数据源不下发清单与只读凭证。<br />
          L3 开发测试库的写操作可直连执行。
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
            <button @click="loadDemo('single')">示例：L3 单行</button>
            <button @click="loadDemo('pseudo')">示例：伪 WHERE</button>
            <button @click="loadDemo('danger')">示例：高危 DELETE</button>
            <button @click="loadDemo('devwrite')">示例：L3 库直连变更</button>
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
                <tr><th>时间</th><th>数据源</th><th>SQL</th><th>结果</th></tr>
              </thead>
              <tbody>
                <tr v-for="(h, i) in history" :key="i">
                  <td class="num nowrap">{{ h[0] }}</td>
                  <td class="nowrap">{{ h[1] }}</td>
                  <td class="wrap" style="font: 11.5px var(--mono)">{{ h[2] }}</td>
                  <td><span class="badge b-green">{{ h[3] }}</span></td>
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

    <!-- ============ 表结构弹窗 ============ -->
    <AppModal :show="schemaShow" wide :title="`表结构 · ${schemaTable}`" @close="schemaShow = false">
      <div style="padding: 0; margin: -16px -18px">
        <table class="table">
          <thead>
            <tr><th>字段</th><th>类型</th><th>可空</th><th>键</th><th>默认值</th><th>说明</th></tr>
          </thead>
          <tbody>
            <tr v-for="(r, i) in T_ORDER_SCHEMA" :key="i">
              <td><b>{{ r[0] }}</b></td>
              <td class="num">{{ r[1] }}</td>
              <td>{{ r[2] }}</td>
              <td><span v-if="r[3]" class="badge b-blue">{{ r[3] }}</span></td>
              <td class="num">{{ r[4] }}</td>
              <td style="color: var(--text-2)">{{ r[5] }}</td>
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
        <div class="row"><span class="k">行数阈值</span><span class="v">10,000 行（超过需审批）</span></div>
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
        <button class="btn btn-primary" @click="confirmExport">
          {{ exportInfo.blocked ? '申请数据导出' : exportInfo.needApprove ? '提交导出审批' : '确认导出' }}
        </button>
      </template>
    </AppModal>
  </section>
</template>
