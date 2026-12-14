<script setup lang="ts">
/**
 * TicketNewView · 新建变更工单（接真实服务端 /api/v1/tickets）
 *
 * 判定预检走 POST /tickets/assess —— **服务端独立解析 SQL**，页面上的结论全部来自服务端，
 * 客户端不做任何等级判断（这是「服务端重做解析」红线的落地）。
 *
 * 审核人来自 GET /datasources/{dsId}/auditors，已由服务端排除提交人本人（自审禁止）。
 */
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import SqlEditor from '@/components/SqlEditor.vue'
import AppModal from '@/components/AppModal.vue'
import DsTierBadge from '@/components/DsTierBadge.vue'
import DsSelect from '@/components/DsSelect.vue'
import MultiSelect, { type MultiSelectOption } from '@/components/MultiSelect.vue'
import MultiStmtOption from '@/components/MultiStmtOption.vue'
import SecLevelBadge from '@/components/SecLevelBadge.vue'
import { looksMultiStatement, validateDelimiter } from '@/core/multistmt'
import { pyOf } from '@/core/pinyin'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/composables/useToast'
import { useColumnHints } from '@/composables/useColumnHints'
import dsApi, { type DsView } from '@/api/ds'
import ticketApi, {
  RULE_LABEL,
  STMT_CLASS,
  isUnparsableStmts,
  type Assessment,
  type AuditorPool,
} from '@/api/ticket'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

const dsList = ref<DsView[]>([])
const dsId = ref<number | null>(null)

const title = ref('')
const reason = ref('')
const sql = ref('')

/** V1.4 多语句开关（默认关 = 整段按一条语句判定，分号不切分） */
const multiStatement = ref(false)
const delimiter = ref(';')

/**
 * 预检时的「判定入参快照」。
 *
 * <p><b>为什么必须记快照</b>：服务端提交时会**重跑**判定链路。如果用户在预检后
 * 改了 SQL / 勾选状态 / 分隔符，提交时的判定就与看到的预检结论不一致 ——
 * 会出现「预检说 1 人，提交却要 2 人」或「预检说只读、提交却被判写」的错位。
 * 有快照才能明确告诉用户「你改过内容，结论已失效，请重新预检」。
 */
const precheckKey = ref('')

function currentAssessKey() {
  return JSON.stringify({
    sql: sql.value,
    multi: multiStatement.value,
    delim: multiStatement.value ? delimiter.value : null,
  })
}

/** 预检结论是否已因内容变更而失效 */
const precheckStale = computed(
  () => !!precheck.value && precheckKey.value !== '' && precheckKey.value !== currentAssessKey(),
)
const pool = ref<AuditorPool | null>(null)
const pickedAuditors = ref<number[]>([])

/**
 * 审核人选项：只来自该数据源配置的候选池（业务上限定好了，不需要再让用户找）。
 * OWNER 用右侧标记区分，避免「谁必须含 Owner」这个硬约束看不出来。
 */
const auditorOptions = computed<MultiSelectOption[]>(() =>
  (pool.value?.auditors || []).map((a) => {
    const py = pyOf(a.name)
    return {
      value: a.userId,
      label: a.name,
      // 部门不显示：审核人池已经很小，认人靠姓名；部门只会把行撑长
      py: `${py.ini} ${py.full}`,
      badge: a.auditorKind === 'OWNER' ? 'Owner' : undefined,
    }
  }),
)

/** MultiSelect 用数组 v-model，直接绑 pickedAuditors */
const pickedAuditorPick = computed<(string | number)[]>({
  get: () => pickedAuditors.value,
  set: (v) => {
    pickedAuditors.value = v.map(Number)
  },
})

const precheck = ref<Assessment | null>(null)
const checking = ref(false)
const submitting = ref(false)
const confirmShow = ref(false)
const loadError = ref('')

const curDs = computed(() => dsList.value.find((d) => d.id === dsId.value) || null)

/** 数据源下拉选项：分级用 L1/L2/L3 彩色小标签 */
const dsOptions = computed(() =>
  dsList.value.map((d) => ({ value: d.id, label: d.dsName, tier: d.tier, sub: d.dbName })),
)

/* ---------------- 编辑器补全（表名 + 列名） ---------------- */
/**
 * 变更 SQL 也需要补全：表名来自 `/datasources/{id}/tables`，
 * 列由编辑器解析出用到的表后按需拉取（失败一律静默，不影响提单）。
 */
const sqlEditorRef = ref<InstanceType<typeof SqlEditor> | null>(null)
const {
  columns: hintColumns,
  ensure: ensureHintColumns,
  reset: resetHintColumns,
} = useColumnHints()
const tableNames = ref<string[]>([])

const editorDialect = computed<'mysql' | 'sqlserver'>(() =>
  (curDs.value?.dbType || '').toUpperCase() === 'SQLSERVER' ? 'sqlserver' : 'mysql',
)

async function loadTableNames(id: number) {
  try {
    const list = await dsApi.listTables(id)
    // 带 schema 前缀（SQL Server 的 `dbo.`），这样誊 `dbo.` 也能列出表
    tableNames.value = list.map((t) => {
      if (/[.[]/.test(t.table)) return t.table
      const sch = (t.schema || '').trim()
      return sch ? `${sch}.${t.table}` : t.table
    })
  } catch {
    // 表清单只是补全用，拿不到不影响写 SQL
    tableNames.value = []
  }
}

function onTablesDetected(names: string[]) {
  void ensureHintColumns(dsId.value, names)
}

/** 免审批（minApprovers=0 或命中放行名单） */
const exempt = computed(
  () => !!precheck.value && (precheck.value.minApprovers === 0 || precheck.value.whitelistHit),
)

/**
 * 预检结果里一条能识别的语句都没有（比如从工作台误带过来的 `*`）。
 *
 * 这种内容服务端会 fail-safe 判成「高危变更 + 需 N 人审批」，但实际是不可执行的东西，
 * 不能让它提交出去 —— 必须在预检结果里就把原因说清楚，并拦住提交按钮。
 */
const unparsable = computed(() => isUnparsableStmts(precheck.value))

const classOf = (s?: string | null) => (s && STMT_CLASS[s]) || { t: s || '—', c: 'gray' }
const ruleText = (code: string) => RULE_LABEL[code] || code

/* ---------------- 数据加载 ---------------- */

async function loadDs() {
  try {
    dsList.value = await dsApi.listForCurrentUser()
    if (!dsId.value && dsList.value.length) {
      dsId.value = dsList.value[0].id
    }
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : '数据源加载失败'
    toast(loadError.value, 'warn')
  }
}

async function loadPool() {
  if (dsId.value == null) return
  try {
    pool.value = await ticketApi.auditors(dsId.value)
    // 默认不预选任何审核人 —— 让提交人明确选择，而不是替他决定
    pickedAuditors.value = []
  } catch (e) {
    pool.value = null
    toast(e instanceof Error ? e.message : '候选审核人加载失败', 'warn')
  }
}

watch(dsId, () => {
  precheck.value = null
  precheckKey.value = ''
  // 换库后补全缓存失效（同名表在不同库里列不同）
  resetHintColumns()
  tableNames.value = []
  if (dsId.value != null) void loadTableNames(dsId.value)
  void nextTick(() => sqlEditorRef.value?.redetect())
  void loadPool()
})

/* ---------------- 预检 ---------------- */

async function runPrecheck() {
  if (dsId.value == null) return toast('请先选择数据源', 'warn')
  if (!sql.value.trim()) return toast('请先填写变更 SQL', 'warn')
  const dErr = validateDelimiter(multiStatement.value, delimiter.value)
  if (dErr) return toast(dErr, 'warn')
  checking.value = true
  // 先记快照再请求：请求期间的输入变更也算「预检之后改过」
  const key = currentAssessKey()
  try {
    precheck.value = await ticketApi.assess(
      dsId.value,
      sql.value,
      multiStatement.value,
      multiStatement.value ? delimiter.value : null,
    )
    precheckKey.value = key
    if (isUnparsableStmts(precheck.value)) {
      toast('SQL 无法解析：请填写完整可执行的语句（如 SELECT / UPDATE / DELETE / INSERT）', 'warn')
    } else if (precheck.value.writeCount === 0) {
      toast('当前 SQL 全是只读语句，工单至少需要 1 条变更语句', 'warn')
    } else {
      toast(`预检完成 · 识别 ${precheck.value.stmtCount} 条语句`)
    }
  } catch (e) {
    precheck.value = null
    precheckKey.value = ''
    toast(e instanceof Error ? e.message : '预检失败', 'warn')
  } finally {
    checking.value = false
  }
}

/* ---------------- 提交 ---------------- */

function submit() {
  if (dsId.value == null) return toast('请选择数据源', 'warn')
  if (!title.value.trim()) return toast('请填写标题', 'warn')
  if (!reason.value.trim()) return toast('请填写变更原因', 'warn')
  if (!sql.value.trim()) return toast('请填写变更 SQL', 'warn')
  if (!precheck.value) return toast('请先运行预检', 'warn')
  if (precheckStale.value) {
    return toast('预检后 SQL 或多语句设置已变更，判定结论已失效 —— 请重新运行预检', 'warn')
  }
  if (unparsable.value) {
    return toast('SQL 无法解析，请先补全成完整可执行的语句（如 SELECT / UPDATE / DELETE / INSERT）', 'warn')
  }
  if (precheck.value.writeCount === 0) return toast('工单内至少需要 1 条变更语句', 'warn')

  // 免审批时无需选人；需要审批时按服务端给出的下限校验（服务端会再校验一次）
  if (!exempt.value) {
    const need = precheck.value.minApprovers
    if (pickedAuditors.value.length < need) {
      return toast(`该工单需要至少 ${need} 名审核人，当前已选 ${pickedAuditors.value.length} 人`, 'warn')
    }
    if (precheck.value.requireOwner) {
      const owners = (pool.value?.auditors || []).filter(
        (a) => pickedAuditors.value.includes(a.userId) && a.auditorKind === 'OWNER',
      )
      if (!owners.length) return toast('该工单必须包含 1 名数据 Owner 审核', 'warn')
    }
  }

  // 高危二次确认
  if (precheck.value.stmtClass === 'HIGH_RISK') {
    confirmShow.value = true
    return
  }
  void doSubmit()
}

async function doSubmit() {
  confirmShow.value = false
  submitting.value = true
  try {
    const t = await ticketApi.submit({
      dsId: dsId.value!,
      title: title.value.trim(),
      reason: reason.value.trim(),
      sql: sql.value,
      auditorUserIds: exempt.value ? [] : pickedAuditors.value,
      multiStatement: multiStatement.value,
      delimiter: multiStatement.value ? delimiter.value : undefined,
    })
    if (t.status === 'APPROVED') {
      toast('工单已免审批通过，进入待执行（请到详情页点击执行）')
    } else {
      toast('工单已提交，等待审核')
    }
    router.push({ name: 'ticket-detail', params: { no: t.ticketNo } })
  } catch (e) {
    toast(e instanceof Error ? e.message : '提交失败', 'warn')
  } finally {
    submitting.value = false
  }
}

/* ---------------- 初始化 ---------------- */

/**
 * 从工作台拦截弹窗带过来的「表级提示」（V1.3）。
 *
 * <p>只做提示、不做判定：真正的审批要求仍以预检结果为准。
 * 它的作用是让用户在建单页就知道「这张表是 L3，人数会被就高提升」，
 * 而不是等预检出结果才发现要多选人、还得回头找审核人。
 */
const fromTable = ref('')
const fromSecLevel = ref('')

onMounted(async () => {
  await loadDs()
  // 从工作台「转为工单」/「去提工单」带入
  const qSql = route.query.sql as string | undefined
  const qDs = route.query.ds as string | number | undefined
  const qTable = route.query.table as string | undefined
  const qSec = route.query.sec as string | undefined
  if (qTable) fromTable.value = qTable
  if (qSec) fromSecLevel.value = qSec
  if (qDs != null) {
    // 兼容两种写法：新链接传真实 dsId；旧链接/手写 URL 可能传数据源编码。
    // 只认 id 会把编码静默忽略，回落到第一个数据源 —— 用户看到的目标库就错了。
    const raw = String(qDs)
    const n = Number(raw)
    const hit = Number.isFinite(n) && raw.trim() !== ''
      ? dsList.value.find((d) => d.id === n)
      : dsList.value.find((d) => d.dsCode === raw)
    if (hit) dsId.value = hit.id
  }
  if (qSql) sql.value = qSql
  /*
   * 从工作台带过来的往往是「SELECT …; UPDATE …」这样的多语句。
   * 若保持「不勾多语句」，服务端会把整段当成一条语句 → 解析失败 →
   * 预检直接判「无法解析 / 高危 / 2 人」并把提交按钮禁用 ——
   * 用户明明是被引导来提工单的，落地却是一堵墙。
   * 所以带进来的 SQL 只要看起来是多条，就自动勾上多语句（分隔符默认 `;`），
   * 让首屏预检就能得出正确结论；用户仍可自行关掉。
   *
   * 优先信工作台显式带的 `multi=1`（它已按多语句预检过，结论与服务端一致）；
   * 没有标记时才用分隔符启发式判断（兼容旧链接 / 手写 URL）。
   */
  if (qSql && (route.query.multi === '1' || looksMultiStatement(qSql))) {
    multiStatement.value = true
    delimiter.value = ';'
  }
  await loadPool()
  if (sql.value) await runPrecheck()
})
</script>

<template>
  <section id="pg-newticket" class="page on">
    <div class="page-head">
      <span class="back-link" @click="router.push({ name: 'tickets' })">← 返回工单列表</span>
      <h2 style="margin-left: 6px">新建变更工单</h2>
    </div>

    <div class="detail-wrap">
      <div v-if="loadError" class="hit-strip miss" style="margin-bottom: 10px">
        <span class="ic">!</span>
        <div>{{ loadError }}</div>
      </div>

      <!-- 从工作台拦截跳转过来的表级提示（只提示，判定仍以预检为准） -->
      <div v-if="fromTable" class="hit-strip miss" style="margin-bottom: 10px">
        <span class="ic">i</span>
        <div>
          从工作台跳转带入：表 <code>{{ fromTable }}</code>
          <template v-if="fromSecLevel">
            　为 <b>{{ fromSecLevel }}</b> 级数据 —— 审批要求将<b>按表级就高</b>
          </template>
          。预检结果以下方服务端判定为准。
        </div>
      </div>

      <div class="d-grid">
        <div class="l">
          <div class="card">
            <div class="card-title">工单信息</div>
            <div class="card-body">
              <div class="field">
                <label>标题 <span class="req">*</span></label>
                <input v-model="title" class="input" placeholder="一句话说明本次变更目的" />
              </div>

              <div class="field">
                <label>目标数据源 / 库 <span class="req">*</span></label>
                <DsSelect
                  v-model="dsId"
                  :options="dsOptions"
                  placeholder="请选择数据源"
                  empty-text="（无已授权数据源）"
                  style="width: 100%"
                />
                <div v-if="curDs" style="margin-top: 6px">
                  <DsTierBadge :tier="curDs.tier" short />
                  <span v-if="curDs.remark" style="font-size: 12px; color: var(--text-3); margin-left: 6px">
                    {{ curDs.remark }}
                  </span>
                </div>
                <div v-if="!dsList.length" style="font-size: 12px; color: var(--text-3); margin-top: 4px">
                  你还没有任何数据源的提交权限，请联系管理员在「管理台 → 数据源授权」开通。
                </div>
              </div>

              <div class="field">
                <label>
                  审核人
                  <span v-if="!exempt" class="req">*</span>
                  <span style="color: var(--text-3); font-weight: 400">
                    　来自该数据源配置的可选审核人 · 可多选：多人 = 会签，须全部通过后才可执行；任一驳回即终态
                  </span>
                </label>

                <div v-if="exempt" class="hit-strip hit" style="margin: 0">
                  <span class="ic">✓</span>
                  <div>
                    <b>本单免审批</b>
                    {{ precheck?.whitelistHit ? ' · 命中语句放行名单' : ' · 该库该等级审批人数为 0' }}
                    ，提交后直接进入「待执行」
                  </div>
                </div>

                <MultiSelect
                  v-else
                  v-model="pickedAuditorPick"
                  :options="auditorOptions"
                  :searchable="true"
                  search-placeholder="输入姓名 / 拼音 / 首字母"
                  placeholder="从该数据源的候选审核人中选择（可多选 = 会签）"
                  empty-text="该数据源未配置审核人，请联系管理员"
                />

                <div v-if="pool && !exempt" style="margin-top: 6px; font-size: 12px; color: var(--text-2)">
                  需要 {{ pool.minApprovers }} 人{{ pool.requireOwner ? '（须含 1 名 Owner）' : '' }} ·
                  已选 {{ pickedAuditors.length }} 人
                  <span v-if="pickedAuditors.length > 1" style="color: var(--amber)">= 会签，须全部通过</span>
                  <span v-if="!pool.whitelistEnabled" style="color: var(--amber)">
                    　· 所有变更语句均需审批（放行名单已关闭）
                  </span>
                </div>
              </div>

              <div class="field">
                <label>
                  变更 SQL <span class="req">*</span>　
                  <span style="color: var(--text-3); font-weight: 400">
                    变更与只读可混写；多条语句请勾选「多语句」并指定分隔符
                  </span>
                </label>
                <div class="editor" style="flex: none; height: 190px">
                  <SqlEditor
                    ref="sqlEditorRef"
                    v-model="sql"
                    :dialect="editorDialect"
                    :tables="tableNames"
                    :columns="hintColumns"
                    hint="在此输入变更 SQL · Ctrl+Enter 预检 · Ctrl+Space 唤出补全"
                    @run="runPrecheck"
                    @tables-detected="onTablesDetected"
                  />
                </div>
                <div style="margin-top: 7px">
                  <MultiStmtOption
                    v-model:multi="multiStatement"
                    v-model:delimiter="delimiter"
                    :disabled="checking || submitting"
                  />
                </div>
              </div>

              <div class="field">
                <label>变更原因 <span class="req">*</span></label>
                <textarea v-model="reason" class="textarea" rows="3" placeholder="说明变更背景、影响范围与回滚方案"></textarea>
              </div>
            </div>
          </div>
        </div>

        <div class="r">
          <div class="card precheck">
            <div class="card-title">
              服务端预检
              <button class="btn btn-sm sql-text-btn" :disabled="checking" @click="runPrecheck">
                {{ checking ? '预检中…' : '运行预检' }}
              </button>
            </div>
            <div class="card-body">
              <div v-if="!precheck" style="color: var(--text-3); padding: 20px 0; text-align: center">
                填写 SQL 后点击「运行预检」<br />
                <span style="font-size: 12px">服务端将独立解析 SQL（不信任客户端结论）</span>
              </div>
              <template v-else>
                <!--
                  预检后改了 SQL / 勾选状态 / 分隔符：服务端提交时会重跑判定，
                  看到的结论就不再代表将要执行的东西 —— 必须显式拦下来。
                -->
                <div v-if="precheckStale" class="hit-strip miss" style="margin-bottom: 8px">
                  <span class="ic">!</span>
                  <div>
                    <b>预检结论已过期</b>：SQL 或多语句设置改过了。
                    提交时服务端会重新判定，结论可能与上面不同 —— 请先重新运行预检。
                  </div>
                </div>

                <!--
                  整单一条能识别的语句都没有：服务端会保守判成「OTHER 高危」，
                  那是 fail-safe 的结果，不是真的高危变更。这里必须把真正原因讲清楚，
                  否则用户会以为自己写了什么危险的东西。
                -->
                <div v-if="unparsable" class="item err" style="margin-bottom: 8px">
                  <b style="flex: none">语法</b>
                  <span>
                    <b>SQL 无法解析</b>，请补全成完整可执行的语句
                    （如 <code>SELECT …</code> / <code>UPDATE 表 SET … WHERE …</code>）后再预检。
                    <br />
                    <span style="font-size: 11.5px; color: var(--text-3)">
                      当前提交已被禁用 —— 一条语句都识别不出来时，判定结果不可信
                    </span>
                  </span>
                </div>

                <div class="blast" :class="precheck.stmtClass === 'HIGH_RISK' ? 'L1' : precheck.stmtClass === 'NORMAL' ? 'L2' : 'L3'">
                  <div class="bh">判定结论</div>
                  <div class="bm">
                    <span class="badge" :class="'b-' + classOf(precheck.stmtClass).c">{{ classOf(precheck.stmtClass).t }}</span>
                    <span class="num">{{ precheck.stmtCount }} 条语句</span>
                    <span class="spacer"></span>
                    <span class="sub">
                      {{ precheck.writeCount }} 条变更 / {{ precheck.stmtCount - precheck.writeCount }} 条只读
                    </span>
                  </div>
                  <div class="bw">
                    审批要求：<b>{{ precheck.minApprovers === 0 ? '免审批' : precheck.minApprovers + ' 人' }}</b>
                    <template v-if="precheck.requireOwner"> · 须含数据 Owner</template>
                  </div>
                  <!-- 命中敏感表时把「为什么要更多人审」直接写出来，避免管理员以为是矩阵配错了 -->
                  <div v-if="precheck.securityLevel" class="bw">
                    涉敏感表：<SecLevelBadge :level="precheck.securityLevel" full />
                    <span style="margin-left: 6px; color: var(--text-3); font-size: 11.5px">
                      审批要求按表级就严
                    </span>
                  </div>
                </div>

                <div
                  v-for="s in precheck.stmts"
                  :key="s.seqNo"
                  class="item"
                  :class="s.statementType === 'SELECT' ? 'ok' : 'warn'"
                >
                  <span class="badge" :class="s.statementType === 'SELECT' ? 'b-green' : 'b-amber'">
                    {{ s.statementType }}
                  </span>
                  <div style="min-width: 0">
                    <b>{{ classOf(s.stmtClass).t }}</b> ·
                    <code style="font: 11.5px var(--mono)">{{ s.targetTable || '—' }}</code>
                    <div style="font-size: 11.5px; color: var(--text-3)">
                      {{ s.whereNotApplicable ? 'INSERT 无需 WHERE' : s.hasWhere ? '有 WHERE 过滤' : '无 WHERE' }}
                      <template v-if="s.isTautology"> · 谓词恒真</template>
                      <template v-if="s.securityLevel">
                        　· 表级 {{ s.securityLevel }}
                        <template v-if="s.judgeDetail && s.judgeDetail.secCrossCenter">（跨部门获取）</template>
                        → 审批要求按表级提升
                      </template>
                    </div>
                  </div>
                </div>

                <div
                  v-for="r in precheck.dangerRuleCodes"
                  :key="r"
                  class="item"
                  :class="r === 'R7' ? 'err' : 'warn'"
                >
                  <b style="flex: none">{{ r }}</b><span>{{ ruleText(r) }}</span>
                </div>

                <div v-if="precheck.isFullTable" class="item err">
                  <b style="flex: none">全表</b>
                  <span>本单含 UPDATE/DELETE 无 WHERE 或恒真谓词的变更，将命中最高审批要求</span>
                </div>

                <div class="hit-strip" :class="exempt ? 'hit' : 'miss'">
                  <span class="ic">{{ exempt ? '✓' : '○' }}</span>
                  <div v-if="exempt">
                    <b>免审批</b> → 提交后直接进入「待执行」，由你点击执行
                  </div>
                  <div v-else>
                    需人工审批（{{ precheck.minApprovers }} 人{{ precheck.requireOwner ? '，含 Owner' : '' }}）
                  </div>
                </div>
              </template>
            </div>
          </div>

          <div class="card">
            <div class="card-body" style="display: flex; gap: 8px; justify-content: flex-end">
              <button class="btn" @click="router.push({ name: 'tickets' })">取消</button>
              <button
                class="btn btn-primary"
                :disabled="submitting || checking || unparsable || precheckStale"
                :title="
                  unparsable
                    ? 'SQL 无法解析，请先补全语句'
                    : precheckStale
                      ? '预检结论已过期，请重新运行预检'
                      : ''
                "
                @click="submit"
              >
                {{ submitting ? '提交中…' : '提交审核' }}
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- 高危二次确认 -->
    <AppModal :show="confirmShow" title="高危变更二次确认" title-color="var(--red)" @close="confirmShow = false">
      <div v-if="precheck">
        本次变更被判定为
        <span class="badge" :class="'b-' + classOf(precheck.stmtClass).c">{{ classOf(precheck.stmtClass).t }}</span>
        ，共 <b>{{ precheck.stmtCount }}</b> 条语句。
      </div>
      <div v-if="precheck?.dangerRuleCodes.length" style="margin-top: 6px">
        命中规则：<span v-for="r in precheck.dangerRuleCodes" :key="r" class="badge b-red" style="margin-right: 4px">{{ r }}</span>
      </div>
      <div style="margin-top: 8px">
        <template v-if="exempt">本单免审批，提交后直接可执行。</template>
        <template v-else>
          提交后将通知以下审核人会签（须全部通过，任一驳回即终态）：
          <span v-for="uid in pickedAuditors" :key="uid" class="badge b-amber" style="margin: 0 4px">
            {{ (pool?.auditors || []).find((a) => a.userId === uid)?.name || uid }}
          </span>
        </template>
      </div>
      <div class="risk-line risk-HIGH" style="margin-top: 10px">
        <b style="flex: none">注意</b>
        <span>请确认变更范围与变更窗口已与审核人沟通一致；执行由服务端变更账号完成，失败时工单落「执行失败」可重新提审。</span>
      </div>
      <template #footer>
        <button class="btn" @click="confirmShow = false">再检查一下</button>
        <button class="btn btn-danger" :disabled="submitting" @click="doSubmit">确认提交</button>
      </template>
    </AppModal>
  </section>
</template>
