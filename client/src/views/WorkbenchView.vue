<script setup lang="ts">
/**
 * WorkbenchView · SQL 工作台
 *
 * 三条执行路径（与需求文档 §6 总体业务流程一致）：
 *  ① 全部只读           → 只读账号直连执行（真实实现：Electron 主进程 mysql2/pg）
 *  ② 含变更 + L2/L3 库  → 本地拦截弹窗，转工单或申请授权
 *  ③ 含变更 + L1 开发库 → 客户端直连执行（唯一破例），仅上报操作日志
 *
 * ⚠️ 本地拦截只是体验层；真正的强制在服务端 AST 重新判定 + 只读账号 DB 权限兜底。
 */
import { computed, nextTick, onActivated, onBeforeUnmount, onDeactivated, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import SqlEditor from '@/components/SqlEditor.vue'
import SqlBlock from '@/components/SqlBlock.vue'
import SecLevelBadge from '@/components/SecLevelBadge.vue'
import AppModal from '@/components/AppModal.vue'
import DsTierBadge from '@/components/DsTierBadge.vue'
import DsSelect from '@/components/DsSelect.vue'
import NiceSelect, { type NiceOption } from '@/components/NiceSelect.vue'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/composables/useToast'
import dsHttp, { TIER_LABEL, type DsColumnItem, type DsTableItem } from '@/api/ds'
import queryApi, {
  asBlockContext,
  sha256Hex,
  type CostConfirmPayload,
  type QueryBlockContext,
  type QueryHistoryItem,
} from '@/api/query'
import ticketApi, {
  RULE_LABEL,
  STMT_CLASS,
  isUnparsableStmts,
  type Assessment as SrvAssessment,
} from '@/api/ticket'
import { assess } from '@/core/assess'
import { classify, formatSql, highlightSQL } from '@/core/sql'
import { copyText } from '@/core/clipboard'
import { DEMOS } from '@/core/demos'
import { looksMultiStatement, looksUnseparatedStatements } from '@/core/multistmt'
import {
  isSqlFileName,
  openSqlFiles,
  readDroppedSqlFile,
  saveSqlFile,
  suggestSqlFileName,
  type OpenedSqlFile,
  type SqlFileHandle,
} from '@/core/sqlFile'
import { useColumnHints } from '@/composables/useColumnHints'
import type { Assessment } from '@/types'

/**
 * 显式声明组件名 —— `MainLayout` 的 `<keep-alive :include="['WorkbenchView']">`
 * 是按名字匹配的，不写死的话（依赖文件名推断）改文件名/构建配置就会静默失效，
 * 表现成「切换模块回来状态又没了」。
 */
defineOptions({ name: 'WorkbenchView' })

const auth = useAuthStore()
const router = useRouter()

/** 对象树 / 下拉框用的数据源显示结构（由 `GET /datasources` 映射而来） */
interface DsNode {
  /** 唯一键 = dsCode（查询/导出接口都按它映射 dsId） */
  name: string
  /** 显示名（中文名，下拉框优先显示它） */
  dsName: string
  db: string
  type: string
  tier: string
  tierName: string
  host: string
}

/* ---------------- 编辑器草稿缓存（本机） ----------------
 *
 * <p>「写了一半、还没提交审核的语句，切走 / 刷新 / 重启后还能继续编辑」：
 * 标签页的标题 / SQL / 绑定的数据源按<b>登录人</b>存 localStorage，进入工作台时优先恢复。
 *
 * <p>三条边界：
 *   1. 只存编辑器现场，不存查询结果 / 消息（结果可能几十万行，不该进本地存储）；
 *   2. key 带登录人 —— 同一台机器换账号登录不会看到别人的语句；
 *   3. 上限：最多 20 个标签、单条 SQL 20 万字符，防止脏数据把 localStorage 配额撑爆。
 *
 * <p>只是「本机工作现场」，不是跨设备同步：未提交审核前语句不上传，服务端不参与。
 */
const DRAFT_PREFIX = 'infocenter.workbench.draft'
const DRAFT_MAX_TABS = 20
const DRAFT_MAX_SQL = 200_000

/** 按登录人隔离的草稿 key（档案还没加载时退回 anon，绝不共用同一个 key 混存） */
function draftKey(): string {
  const who = auth.profile?.key || auth.currentUser?.key || 'anon'
  return `${DRAFT_PREFIX}.${who}`
}

/** 草稿里的单个标签页（不含 id / 结果：id 恢复时重新分配） */
interface DraftTab {
  title: string
  sql: string
  ds: string
  tableName?: string | null
  autoGen?: boolean
  /** 关联的本地文件显示名（导入 / 保存后才有） */
  fileName?: string | null
  /** 关联文件绝对路径（仅 Electron 原生对话框 / 拖拽能拿到） */
  filePath?: string | null
  /** 有未保存到文件的修改（不存 savedSql 全文，避免草稿体积翻倍） */
  dirty?: boolean
}

interface DraftSnapshot {
  v: 1
  savedAt: number
  tabs: DraftTab[]
  /** 活动标签在 tabs 里的下标 */
  active: number
}

/** 读取本机草稿；脏数据 / 隐私模式禁写一律当成「没有草稿」，不能因此打不开工作台 */
function loadDraft(): DraftSnapshot | null {
  try {
    const raw = localStorage.getItem(draftKey())
    if (!raw) return null
    const o = JSON.parse(raw) as Partial<DraftSnapshot> | null
    if (!o || o.v !== 1 || !Array.isArray(o.tabs)) return null
    const list: DraftTab[] = []
    for (const t of o.tabs.slice(0, DRAFT_MAX_TABS)) {
      if (!t || typeof t.sql !== 'string') continue
      list.push({
        title: typeof t.title === 'string' && t.title.trim() ? t.title.slice(0, 40) : `查询 ${list.length + 1}`,
        sql: t.sql.slice(0, DRAFT_MAX_SQL),
        ds: typeof t.ds === 'string' ? t.ds : '',
        tableName: typeof t.tableName === 'string' ? t.tableName : null,
        autoGen: !!t.autoGen,
        fileName: typeof t.fileName === 'string' && t.fileName.trim() ? t.fileName.slice(0, 120) : null,
        filePath: typeof t.filePath === 'string' && t.filePath.trim() ? t.filePath : null,
        dirty: t.dirty === true,
      })
    }
    if (!list.length) return null
    return {
      v: 1,
      savedAt: typeof o.savedAt === 'number' ? o.savedAt : 0,
      active: typeof o.active === 'number' ? o.active : 0,
      tabs: list,
    }
  } catch {
    return null
  }
}

/* ---------------- 编辑器多标签 ----------------
   ⚠️ 这段必须放在 `curDs` 之前：curDs 是「读取 activeTab.ds」的 computed，
   而 `watch(curDs)` 在 setup 阶段就会立即求值一次做依赖收集，
   放到后面会 `Cannot access 'activeTab' before initialization`（实测踩过）。 */

/** 结果区当前展示哪一页（结果表格 / 消息 / 历史） */
type ResultTab = 'result' | 'msg' | 'hist'

interface EditorTab {
  id: number
  title: string
  sql: string
  /**
   * 本标签页绑定的数据源（dsCode）。
   *
   * <p>对齐 SSMS / DBeaver 的模型：<b>一个查询标签页就是一条独立连接</b>。
   * 「查询 1」绑 A 库、「查询 2」绑 B 库，切标签页时顶部数据源跟着切，
   * 执行 / 导出 / 表清单都走该标签页自己的库 —— 否则「正在操作哪个库」只能靠记。
   */
  ds: string
  /** 内容由「点表名」自动生成（仅作记录；新开/复用规则见 openTableQuery） */
  autoGen?: boolean
  /** 该标签页对应的表名（`null`/空 = 手写查询），用于「同表不重复开」去重 */
  tableName?: string | null
  /** 关联的本地文件显示名（打开 / 保存 / 另存为后才有），标签标题优先显示它 */
  fileName?: string | null
  /** 关联文件绝对路径（仅 Electron 原生对话框 / 拖拽能拿到；浏览器为 null） */
  filePath?: string | null
  /**
   * 最近一次落盘 / 载入时的内容快照，用于计算脏标记。
   *
   * <p>`null` = 明确有未保存修改（草稿恢复时用）：不把整篇 SQL 再存一份，
   * 否则 localStorage 里的每条语句都要翻倍。
   */
  savedSql?: string | null
  /** 浏览器 File System Access 句柄（仅内存，用于「再次保存静默写回」；不持久化） */
  fileHandle?: SqlFileHandle | null
  /** 本标签页的结果（懒初始化，见 curResult） */
  result?: TabResult
  /**
   * 本标签页结果区停在哪一页。
   *
   * <p>必须按标签页存：A 标签页执行失败会 `pushMsg` 把结果区切到「消息」页，
   * 若这个状态全页共用，切回 B 标签页时会停在消息页 —— B 明明查成功了，
   * 用户看到的却是「暂无消息」，以为结果丢了。
   */
  resTab?: ResultTab
}
let tabSeq = 1
/** 上次未提交的编辑器现场：有草稿就恢复（标签 id 重新分配），没有才用示例 SQL 起一个标签页 */
const restoredDraft = loadDraft()
const tabs = reactive<EditorTab[]>(
  restoredDraft
    ? restoredDraft.tabs.map((t) => ({
        id: ++tabSeq,
        title: t.title,
        sql: t.sql,
        ds: t.ds,
        tableName: t.tableName ?? null,
        autoGen: !!t.autoGen,
        fileName: t.fileName ?? null,
        filePath: t.filePath ?? null,
        // 草稿只记 dirty 布尔：恢复后把「基线」补回来，后续编辑仍能正常算出脏状态
        savedSql: t.dirty ? null : t.sql,
      }))
    : [
        {
          id: tabSeq,
          title: '查询 1',
          sql: DEMOS.select,
          ds: '',
          savedSql: DEMOS.select,
        },
      ],
)
const activeTabId = ref(restoredDraft ? tabs[Math.min(restoredDraft.active, tabs.length - 1)].id : 1)
/** 最近一次草稿写入时间（0 = 本机还没有草稿）；状态条据此显示「草稿已保存」 */
const draftSavedAt = ref(restoredDraft?.savedAt ?? 0)

const activeTab = computed(() => tabs.find((t) => t.id === activeTabId.value) || tabs[0])

/* ---------------- 数据源 / 对象树 ---------------- */
const dsList = ref<DsNode[]>([])
/**
 * 当前生效的数据源 = **当前标签页绑定的数据源**。
 *
 * <p>不再是一个全局独立的 ref：改成读写 `activeTab.ds` 之后，
 * 切标签页就自动切连接（SSMS 的模型），顶部下拉改值也只影响当前标签页，
 * 不会把别的标签页悄悄改到另一个库上。
 *
 * <p>用一个 computed 做唯一真相，避免「curDs 与 activeTab.ds 双向 watch」——
 * 那种写法两个值来回同步，很容易出现无限循环或中间态闪烁。
 */
const curDs = computed({
  get: () => activeTab.value?.ds || '',
  set: (v: string) => {
    const t = tabs.find((x) => x.id === activeTabId.value)
    if (t) t.ds = v
  },
})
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
/** 表名关键词过滤（337 张表平铺找不动，必须能搜） */
const tableFilter = ref('')

/** 对象树操作提示（点表名后短暂说明做了什么，避免「点了没反应」的错觉） */
const treeTip = ref('')
let treeTipTimer: number | undefined
function showTreeTip(msg: string) {
  treeTip.value = msg
  if (treeTipTimer) window.clearTimeout(treeTipTimer)
  treeTipTimer = window.setTimeout(() => (treeTip.value = ''), 2600)
}

/**
 * 搜索过滤 + 收藏置顶。
 *
 * <p>336 张表平铺时，「找上次用过的那张」全靠搜索太慢 —— 收藏项固定在最前，
 * 用户一进来就能点到常用表。收藏与搜索是叠加关系：搜索时也在收藏里优先。
 */
const filteredTables = computed(() => {
  const kw = tableFilter.value.trim().toLowerCase()
  const list = kw ? tables.value.filter((t) => t.table.toLowerCase().includes(kw)) : tables.value
  if (!favorites.value.size) return list
  const favs: DsTableItem[] = []
  const rest: DsTableItem[] = []
  for (const t of list) (isFav(t) ? favs : rest).push(t)
  return [...favs, ...rest]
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

/** 顶部「库」只读展示项（当前数据源的默认库） */
const dbOptions = computed<NiceOption[]>(() => {
  const db = curDsMeta.value?.db
  return db ? [{ value: db, label: db }] : []
})

/** 顶部下拉的选项：L1/L2/L3 彩色标签 + 数据源名 + 类型/库名（不再拖长串中文说明） */
const dsOptions = computed(() =>
  dsList.value.map((d) => ({
    value: d.name,
    label: d.dsName || d.name,
    tier: d.tier,
    sub: `${d.type} · ${d.db}`,
  })),
)
/** 分级缺失时按最敏感兜底（L3 核心生产），避免拿不到分级就当成测试库放行 */
const curTier = computed(() => curDsMeta.value?.tier || 'L3')
/** 只有 L1 开发测试库允许工作台直连执行变更（免审批快速通道） */
const isDirectWriteDs = computed(() => curTier.value === 'L1')

watch(curDs, (code) => {
  const id = dsIdByCode.value[code]
  tableFilter.value = ''
  // 不同库同名表的列完全不同，切库必须清空补全缓存，再让编辑器重新上报表名
  resetHintColumns()
  /*
   * 切标签页 / 切数据源时，把对象树展开到对应库 —— 这是「让用户知道自己在操作哪个库」
   * 的关键一环：左上角树会跟着跳，而不是停在上一页展开的那个库上。
   */
  expandedDs.value = new Set(code ? [code] : [])
  if (id != null) void loadTables(id)
  else tables.value = []
  void nextTick(() => editorRef.value?.redetect())
})

/* ---------------- 对象树交互 ---------------- */
/** 已展开的数据源集合（默认只有当前数据源展开；点标题可折叠） */
const expandedDs = ref<Set<string>>(new Set())

function toggleDs(name: string) {
  // 切换数据源 = 选中它并展开（保持「当前数据源一定展开」的直觉）
  if (curDs.value !== name) {
    pickDs(name)
    return
  }
  const next = new Set(expandedDs.value)
  if (next.has(name)) next.delete(name)
  else next.add(name)
  expandedDs.value = next
}

/**
 * 切换当前标签页绑定的数据源（页顶下拉与左侧对象树共用）。
 *
 * <p><b>只换连接，不动编辑器内容</b>：SSMS / DBeaver 都是这个语义 ——
 * 切库不应该把写了一半的 SQL 清掉。但代价是「SQL 属于 A 库，现在连接已经是 B 库」，
 * 用户在 B 上按 F5 就会报方言 / 表不存在。所以只要有内容就弹一句提示，
 * 把「库换了、SQL 没换」这件事说破。
 */
function pickDs(v: string | number | null) {
  const code = v == null ? '' : String(v)
  if (!code || code === curDs.value) return
  const hadSql = !!activeTab.value?.sql.trim()
  curDs.value = code
  expandedDs.value = new Set([code])
  if (hadSql) {
    const label = dsList.value.find((d) => d.name === code)?.dsName || code
    showTreeTip(`已切到 ${label} · 编辑器里的 SQL 未改动，确认语句属于该库再执行`)
  }
}

/* ---------------- 对象树：收藏 / 展开字段 / 右键菜单 / 刷新粒度 ---------------- */

/**
 * 收藏键 = 数据源编码 + 表名。
 *
 * <p><b>必须带库</b>：不同库常有同名表（`sys_user` 这种到处都是），
 * 只用表名做键会导致在 A 库收藏的表跑到 B 库里也显示成已收藏。
 * 用 `\0` 分隔而不是 `::`，避免表名里恰好含分隔符时撞键。
 */
function favKey(dsCode: string, table: string): string {
  return `${dsCode}\u0000${table}`
}

/** 当前库下某张表的键（收藏 / 展开 / 列缓存共用同一套键） */
function tableKey(t: DsTableItem): string {
  return favKey(curDs.value, t.table)
}

const FAV_KEY = 'infocenter.workbench.favTables'

/** 收藏列表存 localStorage：这是「用户习惯」，跨重启要保留（与 token 的会话级存储不同） */
function loadFavs(): Set<string> {
  try {
    const raw = localStorage.getItem(FAV_KEY)
    if (!raw) return new Set()
    const arr: unknown = JSON.parse(raw)
    return new Set(Array.isArray(arr) ? arr.filter((x): x is string => typeof x === 'string') : [])
  } catch {
    // 脏数据不能把树搞挂，静默从空收藏开始
    return new Set()
  }
}

const favorites = ref<Set<string>>(loadFavs())

function isFav(t: DsTableItem): boolean {
  return favorites.value.has(tableKey(t))
}

function toggleFav(t: DsTableItem, e?: MouseEvent) {
  e?.stopPropagation()
  const k = tableKey(t)
  const next = new Set(favorites.value)
  if (next.has(k)) next.delete(k)
  else next.add(k)
  favorites.value = next
  try {
    localStorage.setItem(FAV_KEY, JSON.stringify([...next]))
  } catch {
    // 隐私模式/配额满：本次会话内仍然生效，只是下次启动会丢
  }
  showTreeTip(next.has(k) ? `已收藏 ${t.table}，将置顶显示` : `已取消收藏 ${t.table}`)
}

/* ---- 字段缓存（只服务 INSERT / UPDATE 模板） ----
 *
 * <p>对象树里「展开表看列」这个二级列表已移除 —— 表行上已有「结构」按钮能看
 * 完整字段清单（含类型/可空），再叠一层展开既占高度也容易和结构弹窗混淆。
 * 这里保留的缓存只给模板生成用，避免同一次会话反复拉同一张表的字段。
 */
const tableCols = ref<Record<string, DsColumnItem[]>>({})

/** 取某张表的字段（有缓存就用缓存） */
async function fetchTableCols(t: DsTableItem): Promise<DsColumnItem[]> {
  const k = tableKey(t)
  const cached = tableCols.value[k]
  if (cached) return cached
  const dsId = dsIdByCode.value[curDs.value]
  if (dsId == null) throw new Error('数据源未加载完成')
  const cols = await dsHttp.listColumns(dsId, t.table)
  tableCols.value = { ...tableCols.value, [k]: cols }
  return cols
}

/* ---- 表右键菜单 ---- */
const treeMenu = reactive<{ show: boolean; x: number; y: number; table: DsTableItem | null }>({
  show: false,
  x: 0,
  y: 0,
  table: null,
})

function openTableMenu(e: MouseEvent, t: DsTableItem) {
  e.preventDefault()
  e.stopPropagation()
  // 夹在视口内：对象树贴左边，但底部最后几张表右键时菜单会掉出屏幕
  treeMenu.x = Math.min(e.clientX, window.innerWidth - 224)
  treeMenu.y = Math.min(e.clientY, window.innerHeight - 330)
  treeMenu.table = t
  treeMenu.show = true
}

function closeTreeMenu() {
  treeMenu.show = false
}

/** 模板里给数值列填 0、其余填空串，用户改起来比一片占位符快 */
function placeholderFor(c: DsColumnItem): string {
  return /int|decimal|numeric|float|double|real|money|bit/i.test(c.dataType) ? '0' : "''"
}

/**
 * 生成 INSERT / UPDATE 模板。
 *
 * <p>UPDATE 的 WHERE 刻意写成 `1 = 0`：模板只是脚手架，用户必然会改；
 * 万一他顺手就执行了，`1 = 0` 保证<b>一行都不会被改</b>，
 * 而随手写个 `WHERE id = 0` 在某些表上可能真的命中数据。
 */
async function openTemplate(t: DsTableItem, kind: 'insert' | 'update') {
  if (dsIdByCode.value[curDs.value] == null) return toast('数据源未加载完成', 'warn')

  let cols: DsColumnItem[]
  try {
    cols = await fetchTableCols(t)
  } catch (e) {
    return toast(e instanceof Error ? e.message : '字段读取失败', 'warn')
  }
  if (!cols.length) return toast('该表没有读到字段，无法生成模板', 'warn')

  const name = qualifiedName(t)
  // 时间戳类列一般由库/业务自动维护，放进模板只会诱使用户手填错值
  const skip = /^(created_at|create_time|updated_at|update_time|created|modified|gmt_create|gmt_modified)$/i
  const usable = cols.filter((c) => !skip.test(c.column))
  const list = usable.length ? usable : cols

  let sql: string
  let selStart: number
  if (kind === 'insert') {
    const names = list.map((c) => c.column).join(', ')
    const vals = list.map(placeholderFor).join(', ')
    sql = `INSERT INTO ${name} (${names})\nVALUES (${vals});`
    selStart = sql.indexOf('VALUES')
  } else {
    const sets = list.map((c) => `  ${c.column} = ${placeholderFor(c)}`).join(',\n')
    sql =
      `-- ⚠ 请把 WHERE 改成真实主键条件后再执行（当前 1 = 0 表示不会更新任何行）\n` +
      `UPDATE ${name}\nSET\n${sets}\nWHERE 1 = 0;`
    selStart = sql.indexOf('WHERE')
  }
  openInNewTab(`${kind === 'insert' ? 'INSERT' : 'UPDATE'} ${t.table}`, sql, selStart, sql.length)
  showTreeTip(`已生成 ${t.table} 的 ${kind.toUpperCase()} 模板（含 ${list.length} 列），请改完再执行`)
}

/** 新开标签页并填入模板；不设 tableName，避免与「点表名生成的查询」互相覆盖 */
function openInNewTab(title: string, sql: string, selStart: number, selEnd: number) {
  tabSeq++
  const id = tabSeq
  tabs.push({ id, title, sql, ds: curDs.value, tableName: null, autoGen: true, savedSql: sql })
  activeTabId.value = id
  void nextTick(() => editorRef.value?.replaceAll(sql, selStart, selEnd))
}

/**
 * 只刷新当前库的表清单。
 *
 * <p>原来只有整体 `⟳`（会连数据源授权一起重拉）。授权没变、只是库里新增了几张表时，
 * 走这条粒度更小的路径，既快也不会顺手把用户在看的数据源列表换掉。
 */
async function refreshCurrentTables() {
  const id = dsIdByCode.value[curDs.value]
  if (id == null) return
  await loadTables(id)
  if (tablesError.value) return
  // 表清单变了，字段缓存可能已过期（列改过/表重建），统一清掉重来
  tableCols.value = {}
  showTreeTip(`已刷新 ${curDsMeta.value?.dsName || curDs.value} 的表清单（${tables.value.length} 张）`)
}

/** 右键菜单动作分发 */
async function treeMenuAction(
  kind: 'select' | 'schema' | 'insert' | 'update' | 'copyName' | 'copyQualified' | 'fav' | 'refreshTables',
) {
  const t = treeMenu.table
  closeTreeMenu()
  if (!t) return
  switch (kind) {
    case 'select':
      openTableQuery(t)
      break
    case 'schema':
      void openSchema(t.table)
      break
    case 'insert':
    case 'update':
      await openTemplate(t, kind)
      break
    case 'copyName': {
      const ok = await copyText(t.table)
      toast(ok ? `已复制表名：${t.table}` : '复制失败，请手动选中复制', ok ? 'ok' : 'warn')
      break
    }
    case 'copyQualified': {
      const q = qualifiedName(t)
      const ok = await copyText(q)
      toast(ok ? `已复制：${q}` : '复制失败，请手动选中复制', ok ? 'ok' : 'warn')
      break
    }
    case 'fav':
      toggleFav(t)
      break
    case 'refreshTables':
      await refreshCurrentTables()
      break
  }
}

const editorRef = ref<InstanceType<typeof SqlEditor> | null>(null)

/** 光标行列（1 起）—— 长 SQL 里定位问题靠它，状态条上实时显示 */
const cursorPos = reactive({ line: 0, col: 0 })
function onCursorChange(line: number, col: number) {
  cursorPos.line = line
  cursorPos.col = col
}

/* ---------------- 编辑器补全（表名 + 列名） ---------------- */
/**
 * 补全的口径：表清单来自对象树（`/datasources/{id}/tables`），
 * 列按需取（编辑器解析出 SQL 里用到的表后才去拉），避免一上来打满几百个请求。
 */
const {
  columns: hintColumns,
  ensure: ensureHintColumns,
  reset: resetHintColumns,
} = useColumnHints()

const editorTables = computed(() => tables.value.map((t) => qualifiedName(t)))

/** 方言决定补全关键字集合（SQL Server 有 TOP、没有 LIMIT） */
const editorDialect = computed<'mysql' | 'sqlserver'>(() =>
  (curDsMeta.value?.type || '').includes('SQL Server') ? 'sqlserver' : 'mysql',
)

/** 编辑器上报「当前 SQL 用了哪些表」→ 按需补列 */
function onTablesDetected(names: string[]) {
  void ensureHintColumns(dsIdByCode.value[curDs.value], names)
}

/** 表名是否已带 schema 前缀（`dbo.xxx` / `[dbo].[xxx]`），避免重复拼接 */
function qualifiedName(t: DsTableItem): string {
  const tbl = t.table
  if (/[.[]/.test(tbl)) return tbl
  const sch = (t.schema || '').trim()
  return sch ? `${sch}.${tbl}` : tbl
}

/**
 * 按当前数据源方言生成可执行查询模板。
 *
 *  - SQL Server：`SELECT TOP 100 *`（没有 LIMIT，写 LIMIT 直接语法错）
 *  - MySQL    ：`SELECT * ... LIMIT 100`
 *
 * <p>同时返回 `*` 在文本里的区间，供编辑器生成后直接选中它 ——
 * 用户敲第一个字符就替换掉占位符，不用再手动定位。
 */
function buildSelectTemplate(t: DsTableItem): { sql: string; selStart: number; selEnd: number } {
  const name = qualifiedName(t)
  const isSqlServer = (curDsMeta.value?.type || '').includes('SQL Server')
  const sql = isSqlServer ? `SELECT TOP 100 *\nFROM ${name};` : `SELECT *\nFROM ${name}\nLIMIT 100;`
  const star = sql.indexOf('*')
  return { sql, selStart: star, selEnd: star + 1 }
}

/**
 * 点击表名 → 打开一张表的查询标签页（数据库客户端的常见交互）。
 *
 * <p>规则按优先级：
 * <ol>
 *   <li><b>该表已经开过标签页</b> → 直接切过去（含 Alt+单击之外的一切情况），
 *       不重复开同名的，避免点十次堆十个一样的 tab；</li>
 *   <li><b>当前标签页是「空的初始页」</b>（没内容、也没绑过表）→ 复用它。
 *       否则第一次点表就在「查询 1」旁边多一个空壳，越用越乱；</li>
 *   <li>其余情况 → <b>新开一个标签页</b>，原有 SQL 一概不动。</li>
 * </ol>
 *
 * <p>新开的标签页会把 `*` 选中，用户敲第一个字符就替换成列名。
 */
function openTableQuery(t: DsTableItem) {
  // ① 同一张表已经开着 → 切过去即可
  const existing = tabs.find((x) => x.tableName === t.table)
  if (existing) {
    activeTabId.value = existing.id
    void nextTick(() => editorRef.value?.focus())
    showTreeTip(`已切换到 ${t.table} 的标签页`)
    return
  }

  const { sql, selStart, selEnd } = buildSelectTemplate(t)
  const cur = activeTab.value

  // ② 当前是空白的初始标签页 → 原地复用，不留空壳
  //    关联了本地文件的标签页不算「空白页」：复用它会把文件内容覆盖成模板，
  //    之后 Ctrl+S 还会静默写回原文件，是隐性的数据破坏。
  if (cur && !cur.sql.trim() && !cur.tableName && !cur.fileName) {
    cur.sql = sql
    cur.savedSql = sql
    cur.title = t.table
    cur.tableName = t.table
    cur.autoGen = true
  } else {
    // ③ 新开一个标签页（继承当前数据源连接，与 SSMS 在哪个连接下新建查询一致）
    tabSeq++
    const id = tabSeq
    tabs.push({ id, title: t.table, sql, ds: curDs.value, tableName: t.table, autoGen: true, savedSql: sql })
    activeTabId.value = id
  }

  // 等新内容渲染进 textarea 后再设选区，否则会被 :value 覆盖
  void nextTick(() => editorRef.value?.replaceAll(sql, selStart, selEnd))
  showTreeTip(`已为 ${t.table} 新开标签页 · 光标已选中 *，直接敲列名即可`)
}

/** 表名点击入口：Alt+单击退化为「只插入表名」，供拼复杂语句时使用 */
function onTableClick(t: DsTableItem, e: MouseEvent) {
  if (e.altKey) {
    editorRef.value?.insertText(t.table)
    showTreeTip(`已插入 ${t.table}（单击表名可生成可执行查询）`)
    return
  }
  openTableQuery(t)
}

/* ---------------- 编辑器多标签（状态定义已提前到数据源之前） ---------------- */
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
  // 新标签页沿用当前连接：在 A 库下点「＋ 新建查询」，预期还是 A，不是清空成未绑定
  tabs.push({ id, title: `查询 ${id}`, sql: '', ds: curDs.value, tableName: null, savedSql: '' })
  activeTabId.value = id
}

/* ---------------- 标签页上的「这是哪个库」标识 ---------------- */

/**
 * 标签页绑定的数据源信息（找不到 = 授权已收回或未加载完）。
 *
 * <p>把库信息印在标签上，是为了回答用户最常问的一句话：<b>「我现在在操作哪个库？」</b>
 * 顶部下拉只看得到当前页的库，切回别的标签页时就不知道那条 SQL 是连在哪了 ——
 * 一旦在错误的库上按 F5，后果不可逆（L3 走审批还能拦，L1 直通）。
 */
function tabDs(t: EditorTab): DsNode | undefined {
  return dsList.value.find((d) => d.name === t.ds)
}

/** 标签上的库短名：去掉 `-db` 之类的尾巴太主观，这里只做长度兜底 */
function tabDsLabel(t: EditorTab): string {
  const d = tabDs(t)
  if (!d) return t.ds ? '库已失效' : '未选库'
  return d.dsName || d.name
}

function tabTitle(t: EditorTab): string {
  const d = tabDs(t)
  const dbPart = d ? `${d.dsName || d.name}（${d.type} · ${d.db}）` : t.ds ? '绑定的库已不可用' : '未选择数据源'
  const tbl = t.tableName ? `表 ${t.tableName} · ` : ''
  const file = t.filePath || t.fileName
    ? `文件 ${t.filePath || t.fileName}${isDirty(t) ? '（有未保存修改）' : ''} · `
    : ''
  return `${file}${tbl}${dbPart} · 中键可关闭`
}

/**
 * 标签页是否有「未保存到文件」的修改。
 *
 * <p>口径是「与最近一次落盘 / 载入的内容比较」，而不是模糊的「改过没有」：
 * 点表名生成的模板、示例 SQL、历史语句载入都算初始基线，用户没再改过就不脏。
 * `savedSql === null` 是草稿恢复时的「明确有改动」标记（不把整篇 SQL 再存一份）。
 */
function isDirty(t: EditorTab | undefined | null): boolean {
  if (!t) return false
  if (t.savedSql === undefined) return false
  return t.savedSql === null || t.sql !== t.savedSql
}

function closeTab(id: number) {
  if (tabs.length === 1) return
  const i = tabs.findIndex((t) => t.id === id)
  tabs.splice(i, 1)
  if (activeTabId.value === id) activeTabId.value = tabs[Math.max(0, i - 1)].id
}

/** 中键点击标签页关闭（数据库客户端的习惯操作） */
function onTabMouseDown(e: MouseEvent, id: number) {
  if (e.button === 1) {
    e.preventDefault()
    closeTab(id)
  }
}

/* ---------------- 标签页右键菜单：重命名 / 关闭其他 / 关闭全部 ---------------- */
const tabMenu = reactive<{ show: boolean; x: number; y: number; id: number }>({
  show: false,
  x: 0,
  y: 0,
  id: 0,
})

function openTabMenu(e: MouseEvent, id: number) {
  e.preventDefault()
  // 夹在视口内：标签页多的时候右键靠右的那几个，菜单会弹到屏幕外
  tabMenu.x = Math.min(e.clientX, window.innerWidth - 176)
  tabMenu.y = Math.min(e.clientY, window.innerHeight - 150)
  tabMenu.id = id
  tabMenu.show = true
  activeTabId.value = id
}

function closeTabMenu() {
  tabMenu.show = false
}

/** 关闭除指定标签页以外的全部（至少保留这一个） */
function closeOtherTabs(id: number) {
  const keep = tabs.find((t) => t.id === id)
  if (!keep) return
  tabs.splice(0, tabs.length, keep)
  activeTabId.value = id
  closeTabMenu()
  toast(`已关闭其他标签页，保留「${keep.title}」`)
}

/** 关闭全部：留一个空白页，否则编辑器区什么都没有，用户会以为界面坏了 */
function closeAllTabs() {
  tabSeq++
  const id = tabSeq
  tabs.splice(0, tabs.length, {
    id,
    title: `查询 ${id}`,
    sql: '',
    ds: curDs.value,
    tableName: null,
    savedSql: '',
  })
  activeTabId.value = id
  closeTabMenu()
  toast('已关闭全部标签页')
}

/* ---------------- 本地 .sql 文件：打开 / 保存 / 另存为 / 拖拽导入 ----------------
 *
 * 交互语义对齐 SSMS：
 *   - 首次保存 / 另存为 → 弹系统保存对话框；
 *   - 再次 Ctrl+S → 静默写回已关联文件，不重复弹框；
 *   - 打开文件 → 空标签页原地复用，否则新开（与 openTableQuery 同规则）；
 *   - 标签标题显示关联文件名，有未保存修改时加 ● 脏标记。
 *
 * Electron 走主进程 IPC（能记住绝对路径），网页端走 File System Access / 下载兜底，
 * 详见 core/sqlFile.ts。
 */
const savingTab = ref(false)
const importingSql = ref(false)

async function saveActiveTab(opts: { saveAs?: boolean } = {}) {
  const t = activeTab.value
  if (!t || savingTab.value) return
  savingTab.value = true
  // 落盘的是「按下按钮这一刻」的内容；对话框期间继续编辑不应被误清脏标记
  const content = t.sql
  try {
    const r = await saveSqlFile({
      content,
      defaultName: suggestSqlFileName(t.fileName || t.title),
      path: opts.saveAs ? null : t.filePath ?? null,
      handle: opts.saveAs ? null : t.fileHandle ?? null,
      saveAs: !!opts.saveAs,
    })
    if (r.canceled) return
    t.fileName = r.name || t.fileName || suggestSqlFileName(t.title)
    t.filePath = r.path ?? t.filePath ?? null
    if (r.handle) t.fileHandle = r.handle
    t.savedSql = content
    // SSMS 语义：保存后标签标题改为文件名
    t.title = t.fileName
    if (!r.path && !r.handle) {
      toast(`已下载 ${t.fileName}（网页端不支持写回原文件，下次保存会重新下载）`, 'warn')
    } else {
      toast(`已保存 ${t.fileName}`, 'ok')
    }
  } catch (e) {
    toast(e instanceof Error ? e.message : '保存失败', 'warn')
  } finally {
    savingTab.value = false
  }
}

/**
 * 把已读到的文件灌进标签页。
 *
 * <p>复用规则与 openTableQuery 一致：当前标签页是「空的初始页」→ 原地复用，
 * 其余文件逐个新开；多个文件时激活第一个（与打开顺序一致）。
 */
function loadSqlFiles(files: OpenedSqlFile[]) {
  const usable = files.filter((f) => f && typeof f.content === 'string')
  if (!usable.length) return
  const cur = activeTab.value
  let reuse: EditorTab | null =
    cur && !cur.sql.trim() && !cur.tableName && !cur.fileName ? cur : null
  const opened: EditorTab[] = []

  for (const f of usable) {
    const name = f.name || 'query.sql'
    if (reuse) {
      reuse.title = name
      reuse.sql = f.content
      reuse.savedSql = f.content
      reuse.fileName = name
      reuse.filePath = f.path
      reuse.fileHandle = null
      reuse.tableName = null
      reuse.autoGen = false
      opened.push(reuse)
      reuse = null
    } else {
      tabSeq++
      const t: EditorTab = {
        id: tabSeq,
        title: name,
        sql: f.content,
        ds: curDs.value,
        tableName: null,
        autoGen: false,
        fileName: name,
        filePath: f.path,
        savedSql: f.content,
        fileHandle: null,
      }
      tabs.push(t)
      opened.push(t)
    }
  }

  activeTabId.value = opened[0].id
  // 内容由 sqlText → v-model watch 同步进编辑器，这里只负责把焦点交回去
  void nextTick(() => editorRef.value?.focus())

  const big = usable.some((f) => f.content.length > DRAFT_MAX_SQL)
  const enc = usable.find((f) => /gbk|utf-16/i.test(f.encoding))?.encoding
  if (big) {
    toast(`已打开 ${opened.length} 个文件 · 文件超过 20 万字符，本机草稿只保留前 20 万，建议直接保存到文件`, 'warn')
  } else {
    toast(
      `已打开 ${opened.length === 1 ? opened[0].title : `${opened.length} 个 SQL 文件`}` +
        (enc ? `（按 ${enc.toUpperCase()} 解码）` : ''),
      'ok',
    )
  }
}

/** 「打开」按钮 / Ctrl+O：选本地 .sql / .txt 并载入标签页 */
async function openSqlFilesFromDisk() {
  if (importingSql.value) return
  importingSql.value = true
  try {
    const r = await openSqlFiles()
    if (r.error) toast(r.error, 'warn')
    if (r.canceled || !r.files.length) return
    loadSqlFiles(r.files)
  } catch (e) {
    toast(e instanceof Error ? e.message : '打开文件失败', 'warn')
  } finally {
    importingSql.value = false
  }
}

/* ---- 拖拽 .sql 到编辑区 ----
 *
 * 用深度计数而不是直接 true/false：dragleave 在子元素之间移动时也会触发，
 * 直接置 false 会让遮罩一闪一闪。遮罩本身 pointer-events:none，不影响 drop。
 */
const dragDepth = ref(0)
const dragActive = computed(() => dragDepth.value > 0)

function hasFileDrag(e: DragEvent): boolean {
  const dt = e.dataTransfer
  if (!dt) return false
  return Array.from(dt.types || []).includes('Files')
}

function onEditorDragEnter(e: DragEvent) {
  if (!hasFileDrag(e)) return
  e.preventDefault()
  // 捕获阶段拦下来：否则 CodeMirror 会把文件名当文本插入编辑器
  e.stopPropagation()
  dragDepth.value++
}

function onEditorDragOver(e: DragEvent) {
  if (!hasFileDrag(e)) return
  e.preventDefault()
  e.stopPropagation()
  if (e.dataTransfer) e.dataTransfer.dropEffect = 'copy'
}

function onEditorDragLeave(e: DragEvent) {
  if (!hasFileDrag(e)) return
  e.preventDefault()
  e.stopPropagation()
  dragDepth.value = Math.max(0, dragDepth.value - 1)
}

async function onEditorDrop(e: DragEvent) {
  if (!hasFileDrag(e)) return
  e.preventDefault()
  e.stopPropagation()
  dragDepth.value = 0
  const all = Array.from(e.dataTransfer?.files || [])
  const sqls = all.filter((f) => isSqlFileName(f.name))
  if (!sqls.length) {
    toast(`只支持 .sql / .txt 文件（拖入了 ${all.length} 个不支持的文件）`, 'warn')
    return
  }
  if (all.length > sqls.length) {
    toast(`已忽略 ${all.length - sqls.length} 个非 .sql 文件`, 'warn')
  }
  importingSql.value = true
  try {
    const opened: OpenedSqlFile[] = []
    for (const f of sqls) opened.push(await readDroppedSqlFile(f))
    loadSqlFiles(opened)
  } catch (err) {
    toast(err instanceof Error ? err.message : '读取拖入文件失败', 'warn')
  } finally {
    importingSql.value = false
  }
}

/**
 * 页面级兜底：文件拖到编辑区以外时，浏览器 / Electron 默认会直接导航到该文件，
 * 当前工作台现场（标签、结果）全部丢失。这里统一 preventDefault，只提示导入位置。
 */
function onWindowDragOverFile(e: DragEvent) {
  if (!pageActive.value || !hasFileDrag(e)) return
  e.preventDefault()
}

function onWindowDropFile(e: DragEvent) {
  if (!pageActive.value || !hasFileDrag(e)) return
  e.preventDefault()
  dragDepth.value = 0
  const el = e.target as Node | null
  if (el && editorPaneRef.value?.contains(el)) return
  toast('请把 .sql 文件拖到编辑区（SQL 编辑器区域）内导入', 'warn')
}

/* ---------------- 草稿自动保存 ----------------
 *
 * 编辑（含增删标签、重命名、切库）后 500ms 防抖落盘；关闭 / 刷新页面前兜底 flush。
 * 写失败（隐私模式 / 配额满）只影响「下次能不能恢复」，不影响当前使用。
 */
let draftTimer: number | undefined
/**
 * 执行「清除本机草稿」时的内容指纹。
 *
 * <p>清除后编辑器内容还在内存里，`beforeunload` / 卸载时的兜底保存会把同一份内容
 * 又写回去，等于没清。这里比较指纹：内容没再变过就不回写；用户一编辑（内容变了）
 * 就自动恢复「继续保存」的正常行为。
 */
let clearedFingerprint = ''

function draftFingerprint(): string {
  return JSON.stringify(tabs.map((t) => [t.title, t.sql, t.ds, t.tableName ?? null, t.fileName ?? null]))
}

function saveDraftNow() {
  if (draftTimer) {
    window.clearTimeout(draftTimer)
    draftTimer = undefined
  }
  // 刚清除过草稿且内容未再编辑：不能回写
  if (clearedFingerprint && draftFingerprint() === clearedFingerprint) return
  clearedFingerprint = ''
  try {
    const snapshot: DraftSnapshot = {
      v: 1,
      savedAt: Date.now(),
      active: Math.max(0, tabs.findIndex((t) => t.id === activeTabId.value)),
      tabs: tabs.slice(0, DRAFT_MAX_TABS).map((t) => ({
        title: t.title,
        sql: t.sql.slice(0, DRAFT_MAX_SQL),
        ds: t.ds,
        tableName: t.tableName ?? null,
        autoGen: !!t.autoGen,
        fileName: t.fileName ?? null,
        filePath: t.filePath ?? null,
        dirty: isDirty(t),
      })),
    }
    localStorage.setItem(draftKey(), JSON.stringify(snapshot))
    draftSavedAt.value = snapshot.savedAt
  } catch {
    // 写不进去（配额满 / 隐私模式）不影响当前会话，只是下次打不开了而已
  }
}

function scheduleSaveDraft() {
  if (draftTimer) window.clearTimeout(draftTimer)
  draftTimer = window.setTimeout(saveDraftNow, 500)
}

// 深监听：SQL 每个字符、标签增删 / 重命名、绑定库变化都会重置防抖计时
watch([tabs, activeTabId], scheduleSaveDraft, { deep: true })

function onBeforeUnloadDraft() {
  saveDraftNow()
}

/**
 * 清除本机草稿：只删 localStorage 记录，<b>不动当前编辑器内容</b>
 * （继续编辑会重新自动保存）。给「不想让语句留在本机」留一个出口。
 */
function clearDraft() {
  try {
    localStorage.removeItem(draftKey())
  } catch {
    // ignore
  }
  if (draftTimer) {
    window.clearTimeout(draftTimer)
    draftTimer = undefined
  }
  clearedFingerprint = draftFingerprint()
  draftSavedAt.value = 0
  closeTabMenu()
  toast('已清除本机保存的 SQL 草稿（编辑器内容不受影响，继续编辑会重新保存）')
}

/** 状态条上的草稿时间文案（MM-DD HH:mm） */
const draftTimeText = computed(() => {
  if (!draftSavedAt.value) return ''
  const d = new Date(draftSavedAt.value)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
})

/* ---- 重命名 ---- */
const renameShow = ref(false)
const renameId = ref(0)
const renameText = ref('')

function startRename(id: number) {
  const t = tabs.find((x) => x.id === id)
  if (!t) return
  renameId.value = id
  renameText.value = t.title
  renameShow.value = true
  closeTabMenu()
}

function applyRename() {
  const name = renameText.value.trim()
  const t = tabs.find((x) => x.id === renameId.value)
  if (t && name) t.title = name
  renameShow.value = false
}

/* ---------------- 语句识别（本地预判） ---------------- */
/**
 * 编辑器里选中的文本（无选区为空串）。
 *
 * <p>有了它，「执行什么」「识别成什么语句」「什么危险等级」三者才是一致的：
 * 敲了一整篇脚本、只选中一句按 F5 时，应该只跑那一句、也只按那一句判定等级 ——
 * 否则选中一句只读 SELECT 也会被全文里的 UPDATE 拦下来，非常莫名其妙。
 */
const selText = ref('')

/**
 * 选区内容是否「看起来是一条完整的 SQL」。
 *
 * <p><b>为什么需要</b>：CodeMirror 的选区在编辑器<b>失焦后依然保留</b>
 * （只是视觉上不再高亮）。而「点表名→生成查询」会把 `*` 选中当作占位符，
 * 用户点「执行」时编辑器失焦、选区看不见了，但内部选区还是 `*` ——
 * 结果执行的是 `*`：既跑不出东西，又会被服务端判成「OTHER 高危」，
 * 弹出一个莫名其妙的拦截窗。用户的主观感受就是「我没选中，怎么就执行了 `*`」。
 *
 * <p>这里只用「是否以 SQL 主干关键字开头」做粗筛：<b>不是等级判定</b>
 * （判定仍然全部在服务端），只用来决定「这个残留选区该不该忽略」。
 */
function looksLikeCompleteSql(s: string): boolean {
  const t = s.trim()
  if (!t) return false
  return /^(select|with|insert|update|delete|merge|alter|drop|create|truncate|declare|exec|execute|call|show|desc|describe|explain|use|set|begin|commit|rollback)\b/i.test(
    t,
  )
}

/**
 * 实际要执行 / 判定的 SQL。
 *
 * <p>有「有效选区」就用选区，否则用全文。两个刻意的取舍：
 * <ol>
 *   <li><b>选区必须是完整语句</b>：残留占位符（`*`）、半截语句一律忽略并回退全文。
 *       否则「点表名 → 直接点执行」会跑 `*`，用户完全无法理解发生了什么；</li>
 *   <li><b>收在此处统一定义</b>：语句识别（`stmts`）、变更条数（`writeCount`）、
 *       执行、拦截弹窗全部读它，保证「看到什么就执行什么」不会各说各话。</li>
 * </ol>
 */
const runText = computed(() => {
  const sel = selText.value
  return sel.trim() && looksLikeCompleteSql(sel) ? sel : sqlText.value
})

/** 当前是否有「有效」选中片段（模板据此提示「只执行选中部分」） */
const hasSelection = computed(() => !!selText.value.trim() && looksLikeCompleteSql(selText.value))

/** 是否有被忽略的残留选区（用于在页面上提示，而不是悄悄忽略） */
const staleSelection = computed(
  () => !!selText.value.trim() && !looksLikeCompleteSql(selText.value) && !!sqlText.value.trim(),
)

/** 编辑器选区变化（含光标移动清空选区） */
function onSelectionChange(t: string) {
  selText.value = t
}

const stmts = computed(() => classify(runText.value))
const writeCount = computed(() => stmts.value.filter((s) => !s.readonly).length)
const assessment = computed<Assessment>(() => assess(runText.value))

function loadDemo(key: string) {
  sqlText.value = DEMOS[key] ?? ''
  // 示例 SQL 现在是用户正在看的内容，后续点表名应新开标签页而不是覆盖它
  const t = tabs.find((x) => x.id === activeTabId.value)
  if (t) {
    t.autoGen = false
    // 示例是「载入的初始内容」，不算用户未保存修改
    t.savedSql = t.sql
  }
}

function formatSQL() {
  const before = sqlText.value
  if (!before.trim()) return toast('编辑器里还没有 SQL', 'warn')
  const after = formatSql(before)
  // 只有真的变了才回写：否则 setState 会清掉选区与滚动位置，用户以为按了没反应
  if (after === before) return toast('已是最简格式，无需调整')
  sqlText.value = after
  toast('已格式化：关键字大写 + 主子句换行（字符串与注释内容不动）')
}

/* ---------------- 对象树 / 主区 竖直分隔条 ---------------- */
/* ⚠️ 这三个常量必须写在 leftWidth 之前：下面的 ref 初始化会立刻调 loadLeftWidth()，
   函数体里读 MIN_LEFT_W 时若还在 TDZ 会直接抛 ReferenceError（同文件里踩过一次）。 */
/** 对象树宽度下限：再窄连「结构」按钮和表名都放不下 */
const MIN_LEFT_W = 180
/** 上限按容器比例取，避免把编辑器挤到只剩一条缝 */
const MAX_LEFT_W = 560
const LEFT_W_KEY = 'infocenter.workbench.leftWidth'

/**
 * 左侧对象树宽度（px）。`null` = 用 CSS 默认的 245px。
 *
 * <p><b>为什么需要可调</b>：表名长短差别很大 —— 窄了 `arrival_abnormal_deal_photo`
 * 被截成 `arrival_…`，只能靠猜；宽了又白占 SQL 区的横向空间。默认 245 只是折中值，
 * 真实需要多宽只有用户自己知道。
 */
const leftPaneRef = ref<HTMLElement | null>(null)
const leftWidth = ref<number | null>(loadLeftWidth())
const vsplitDragging = ref(false)

const leftPaneStyle = computed(() =>
  leftWidth.value == null ? undefined : { flex: `0 0 ${leftWidth.value}px`, width: `${leftWidth.value}px` },
)

function clampLeftWidth(w: number): number {
  const pg = leftPaneRef.value?.parentElement
  // 用真实容器宽度算上限：窗口缩小时旧的固定值会把主区挤没
  const byView = pg ? Math.floor(pg.clientWidth * 0.55) : MAX_LEFT_W
  const max = Math.max(MIN_LEFT_W, Math.min(MAX_LEFT_W, byView))
  return Math.min(Math.max(MIN_LEFT_W, w), max)
}

/**
 * 读上次拖到的宽度。
 *
 * <p>写 localStorage 而不是跟会话走：面板宽度是「这台机器上我习惯的工作区形状」，
 * 关掉客户端再开还得重新拖一遍会很烦。与侧边栏折起状态用同一套约定。
 */
function loadLeftWidth(): number | null {
  try {
    const raw = window.localStorage.getItem(LEFT_W_KEY)
    if (!raw) return null
    const n = Number(raw)
    return Number.isFinite(n) && n >= MIN_LEFT_W && n <= MAX_LEFT_W ? n : null
  } catch {
    // 隐私模式 / 沙箱里 localStorage 会抛异常，宽度变成不可记忆即可，不该影响页面
    return null
  }
}

function saveLeftWidth(w: number | null) {
  try {
    if (w == null) window.localStorage.removeItem(LEFT_W_KEY)
    else window.localStorage.setItem(LEFT_W_KEY, String(w))
  } catch {
    /* 存不下就算了，本次会话仍然生效 */
  }
}

let vsplitStartX = 0
let vsplitStartW = 0
/**
 * 拖动中的宽度预览 —— **拖动期间不改任何真实布局**。
 *
 * <p>为什么改成「预览线」而不是实时改宽度（实测数据）：
 * <ul>
 *   <li>对象树 338 行：每次改宽度，所有行的省略号都要重算 →
 *       单次重排 5.5ms（峰值 25ms）；</li>
 *   <li>主区更贵：CodeMirror 被 ResizeObserver 触发重测重绘 + 结果表格重排，
 *       即使把树内容冻结（只做裁剪），一帧仍要 17.7ms —— 正好卡在 60fps 边缘，
 *       掉一帧就是肉眼可见的「卡」。</li>
 * </ul>
 * 所以拖动期间只移动一条线（纯 `transform`，走合成器，不触发布局），
 * 松手时一次成型。代价是看不到实时内容变化，换来的是任何数据量下都跟手。
 */
const vsplitGhostRef = ref<HTMLElement | null>(null)

/** 拖动中的实时宽度（只用于更新预览线，不写进响应式状态） */
let vsplitLiveW = 0
/** 预览线所在的基准几何（down 时量一次；用视口坐标，避免依赖祖先定位） */
let vsplitBaseX = 0
let vsplitBaseY = 0
let vsplitBaseH = 0
/** 本次拖拽的右边界，down 时算一次（拖动中反复读 clientWidth 会强制同步布局） */
let vsplitMaxW = MAX_LEFT_W
let vsplitRaf = 0
let vsplitPendingX = 0
let vsplitMoved = false

/** 更新预览线位置与数值标签（每帧最多一次，只碰 style / textContent） */
function applyVSplitDrag() {
  vsplitRaf = 0
  if (!vsplitDragging.value) return
  const raw = vsplitStartW + (vsplitPendingX - vsplitStartX)
  const w = Math.round(Math.min(Math.max(MIN_LEFT_W, raw), vsplitMaxW))
  if (w !== vsplitLiveW) vsplitMoved = true
  vsplitLiveW = w
  const g = vsplitGhostRef.value
  if (!g) return
  // translateX 而不是 left：只影响合成，不触发布局
  g.style.transform = `translateX(${w}px)`
  const label = g.querySelector('.wb-ghost-w')
  if (label) label.textContent = `${w}px`
}

function onVSplitterDown(e: PointerEvent) {
  const pane = leftPaneRef.value
  if (!pane) return
  e.preventDefault()
  vsplitDragging.value = true
  vsplitStartX = e.clientX
  const rect = pane.getBoundingClientRect()
  vsplitStartW = rect.width
  vsplitLiveW = rect.width
  vsplitMoved = false
  // 预览线用视口坐标：从左侧面板左边缘起算，纵向覆盖整个工作台高度
  vsplitBaseX = rect.left
  vsplitBaseY = rect.top
  vsplitBaseH = rect.height
  const pg = pane.parentElement
  vsplitMaxW = pg
    ? Math.max(MIN_LEFT_W, Math.min(MAX_LEFT_W, Math.floor(pg.clientWidth * 0.55)))
    : MAX_LEFT_W
  /*
   * 先挂监听器、再 setPointerCapture。
   *
   * setPointerCapture 在某些环境会抛（pointerId 失效 / 非活跃指针），
   * 之前写成「先 capture 再挂监听」——一旦抛异常，双方都没了：
   * dragging 已是 true，但 pointermove 永远不触发，分隔条就卡在拖拽态。
   */
  window.addEventListener('pointermove', onVSplitterMove)
  window.addEventListener('pointerup', onVSplitterUp)
  window.addEventListener('pointercancel', onVSplitterUp)
  try {
    ;(e.currentTarget as HTMLElement).setPointerCapture?.(e.pointerId)
  } catch {
    // 捕获失败不影响拖拽：监听器挂在 window 上，鼠标移出元素仍能收到事件
  }
  // 拖拽期间禁掉文本选中和光标样式，否则鼠标扫过整片文字会泛蓝
  document.body.style.userSelect = 'none'
  document.body.style.cursor = 'col-resize'
  const g = vsplitGhostRef.value
  if (g) {
    g.style.display = 'block'
    g.style.left = `${vsplitBaseX}px`
    g.style.top = `${vsplitBaseY}px`
    g.style.height = `${vsplitBaseH}px`
    applyVSplitDrag()
  }
}

function onVSplitterMove(e: PointerEvent) {
  if (!vsplitDragging.value) return
  vsplitPendingX = e.clientX
  // rAF 节流：高频 pointermove（部分鼠标 1000Hz）不节流会把主线程排满
  if (vsplitRaf) return
  vsplitRaf = window.requestAnimationFrame(applyVSplitDrag)
}

function onVSplitterUp() {
  if (!vsplitDragging.value) return
  if (vsplitRaf) {
    window.cancelAnimationFrame(vsplitRaf)
    vsplitRaf = 0
    applyVSplitDrag()
  }
  vsplitDragging.value = false
  window.removeEventListener('pointermove', onVSplitterMove)
  window.removeEventListener('pointerup', onVSplitterUp)
  window.removeEventListener('pointercancel', onVSplitterUp)
  document.body.style.userSelect = ''
  document.body.style.cursor = ''
  const g = vsplitGhostRef.value
  if (g) g.style.display = 'none'
  /*
   * 松手才提交到响应式状态 —— 这次布局只发生一次。
   * 没真正拖动过（只是点了一下分隔条）就不提交，
   * 否则原本的「CSS 默认弹性比例」会被钉成固定像素。
   */
  if (vsplitMoved) {
    leftWidth.value = vsplitLiveW
    saveLeftWidth(leftWidth.value)
  }
}

/** 双击竖直分隔条：回到 CSS 默认宽度 */
function resetVSplit() {
  leftWidth.value = null
  saveLeftWidth(null)
  toast('已恢复默认宽度')
}

/* ---------------- 编辑区 / 结果区 分隔条 ---------------- */
const mainRef = ref<HTMLElement | null>(null)
const editorPaneRef = ref<HTMLElement | null>(null)

/**
 * 编辑器高度（px）。`null` = 不干预，用 CSS 里 editor:1.05 / result:1 的默认比例。
 *
 * 只有用户真正拖过分隔条才会变成固定像素 —— 否则一上来就被钉死，
 * 窗口变高变矮时反而不如弹性分配合理。
 */
const editorHeight = ref<number | null>(null)
const splitDragging = ref(false)

/** 两区最小高度：与 CSS 里 .editor / .wb-result 的 min-height 保持一致，
 *  否则夹到 96 也会被 CSS 的 120 顶回去，拖拽上限算出来是假的 */
const MIN_EDITOR_H = 120
const MIN_RESULT_H = 120

/** 上下拖动的预览线 */
const splitGhostRef = ref<HTMLElement | null>(null)

const editorPaneStyle = computed(() =>
  editorHeight.value == null ? undefined : { flex: `0 0 ${editorHeight.value}px` },
)

/** 把目标高度夹到合法区间（不能把任何一区挤没，也不能超出容器） */
function clampEditorHeight(h: number): number {
  const main = mainRef.value
  const pane = editorPaneRef.value
  if (!main || !pane) return Math.max(MIN_EDITOR_H, h)
  // 按真实几何算上限，不按「topbar + gap」去推 ——
  // 分隔条用的是负外边距，加减起来容易差一截（差 20px 就会把结果区挤到 130 而不是 120）
  const paneTop = pane.getBoundingClientRect().top
  const mainBottom = main.getBoundingClientRect().bottom
  // 编辑器底 → 结果区底 之间是「10px 间隙 + 结果区最小高度」
  const max = Math.max(MIN_EDITOR_H, Math.floor(mainBottom - paneTop - 10 - MIN_RESULT_H))
  return Math.min(Math.max(MIN_EDITOR_H, h), max)
}

let splitStartY = 0
let splitStartH = 0
/** 拖动中的实时高度（只用于更新预览线，不写响应式 —— 理由同左右分隔条） */
let splitLiveH = 0
let splitMaxH = 0
let splitRaf = 0
let splitPendingY = 0
let splitMoved = false
/** 预览线基准几何（视口坐标） */
let splitBaseX = 0
let splitBaseY = 0
let splitBaseW = 0

function onSplitterDown(e: PointerEvent) {
  const pane = editorPaneRef.value
  if (!pane) return
  e.preventDefault()
  splitDragging.value = true
  splitStartY = e.clientY
  const rect = pane.getBoundingClientRect()
  splitStartH = rect.height
  splitLiveH = rect.height
  splitMoved = false
  splitBaseX = rect.left
  splitBaseY = rect.top
  splitBaseW = rect.width
  // 上限在 down 时算一次：拖动中每帧读 getBoundingClientRect 会强制同步布局
  const main = mainRef.value
  splitMaxH = main
    ? Math.max(MIN_EDITOR_H, Math.floor(main.getBoundingClientRect().bottom - rect.top - 10 - MIN_RESULT_H))
    : splitStartH
  // 先挂监听再 capture：capture 抛异常时不会留下「dragging=true 但收不到 move」的卡死态
  window.addEventListener('pointermove', onSplitterMove)
  window.addEventListener('pointerup', onSplitterUp)
  window.addEventListener('pointercancel', onSplitterUp)
  try {
    ;(e.currentTarget as HTMLElement).setPointerCapture?.(e.pointerId)
  } catch {
    /* 捕获失败不影响拖拽，监听器在 window 上 */
  }
  // 拖拽期间禁掉文本选中和光标样式，否则鼠标扫过整片文字会泛蓝
  document.body.style.userSelect = 'none'
  document.body.style.cursor = 'row-resize'
  const g = splitGhostRef.value
  if (g) {
    g.style.display = 'block'
    g.style.left = `${splitBaseX}px`
    g.style.top = `${splitBaseY}px`
    g.style.width = `${splitBaseW}px`
    applySplitDrag()
  }
}

/** 每帧最多算一次；只移动预览线，不触发布局 */
function applySplitDrag() {
  splitRaf = 0
  if (!splitDragging.value) return
  // 向下拖（clientY 变大）编辑器变高、结果区变矮
  const raw = splitStartH + (splitPendingY - splitStartY)
  const h = Math.round(Math.min(Math.max(MIN_EDITOR_H, raw), splitMaxH))
  if (h !== splitLiveH) splitMoved = true
  splitLiveH = h
  const g = splitGhostRef.value
  if (!g) return
  g.style.transform = `translateY(${h}px)`
  const label = g.querySelector('.wb-ghost-w')
  if (label) label.textContent = `${h}px`
}

function onSplitterMove(e: PointerEvent) {
  if (!splitDragging.value) return
  splitPendingY = e.clientY
  if (splitRaf) return
  splitRaf = window.requestAnimationFrame(applySplitDrag)
}

function onSplitterUp() {
  if (!splitDragging.value) return
  if (splitRaf) {
    window.cancelAnimationFrame(splitRaf)
    splitRaf = 0
    applySplitDrag()
  }
  splitDragging.value = false
  window.removeEventListener('pointermove', onSplitterMove)
  window.removeEventListener('pointerup', onSplitterUp)
  window.removeEventListener('pointercancel', onSplitterUp)
  document.body.style.userSelect = ''
  document.body.style.cursor = ''
  const g = splitGhostRef.value
  if (g) g.style.display = 'none'
  // 松手才提交；没拖动就不提交，不把弹性比例钉成固定像素
  if (splitMoved) editorHeight.value = splitLiveH
}


/** 双击分隔条：回到默认弹性比例 */
function resetSplit() {
  editorHeight.value = null
  toast('已恢复默认高度')
}

/** 窗口尺寸变化后，旧的固定高度可能把结果区挤没，重新夹一次 */
function onWinResize() {
  if (editorHeight.value != null) editorHeight.value = clampEditorHeight(editorHeight.value)
  // 左右同理：窗口变窄时左侧固定宽会把主区挤到最小宽度以下
  if (leftWidth.value != null) leftWidth.value = clampLeftWidth(leftWidth.value)
}

/**
 * F5 兜底 + 全局文件快捷键。
 *
 * <p>编辑器内的 F5 由 CodeMirror keymap 接管（返回 true 即 preventDefault）。
 * 但焦点落在结果区、按钮、或页面空白处时，F5 仍是浏览器/Electron 的默认「刷新」——
 * 一按整页重载、查询结果全丢，这在客户端里代价太大。
 *
 * <p>Ctrl/Cmd+S / Shift+S / O 也在这里兜：
 * 焦点不在编辑器内时同样要生效，且必须 preventDefault 拦掉浏览器默认的「保存网页」；
 * 编辑器内 CodeMirror 没绑定这两个组合，事件会正常冒泡到这里。
 *
 * <p>例外：焦点在输入框 / 文本域里时，F5 交给原生处理（那些地方 F5 没有刷新语义，
 * 但也不该被我们拦下来触发查询，避免「填变更原因时误执行 SQL」）；
 * Ctrl+S 不受此限制 —— 保存是全局语义，填备注时按 Ctrl+S 也应该保存当前标签页。
 */
function onWindowKeydown(e: KeyboardEvent) {
  // 工作台被 keep-alive 缓存：切到别的模块后监听器仍在，不能在那里劫持 F5 / Ctrl+S
  if (!pageActive.value) return

  const mod = e.ctrlKey || e.metaKey
  if (mod && !e.altKey) {
    const k = e.key.toLowerCase()
    if (k === 's') {
      e.preventDefault()
      void saveActiveTab({ saveAs: e.shiftKey })
      return
    }
    if (k === 'o' && !e.shiftKey) {
      e.preventDefault()
      void openSqlFilesFromDisk()
      return
    }
  }

  if (e.key !== 'F5' || e.ctrlKey || e.metaKey || e.altKey) return
  const el = e.target as HTMLElement | null
  const tag = el?.tagName
  if (tag === 'INPUT' || tag === 'TEXTAREA' || el?.isContentEditable) return
  e.preventDefault()
  void runSQL()
}

/** 当前工作台是否处于激活状态（keep-alive 失活时不再接管全局快捷键） */
const pageActive = ref(true)
onActivated(() => (pageActive.value = true))
onDeactivated(() => (pageActive.value = false))

onBeforeUnmount(() => {
  onSplitterUp()
  window.removeEventListener('resize', onWinResize)
  window.removeEventListener('keydown', onWindowKeydown)
  document.removeEventListener('click', closeCtxMenu)
  document.removeEventListener('click', closeTabMenu)
  document.removeEventListener('click', closeTreeMenu)
})

/* ---------------- 结果区 ---------------- */

/**
 * 每个标签页自己的结果。
 *
 * <p><b>必须按标签页隔离</b>：结果区如果全页共用，切到另一个库的标签页时
 * 下面还挂着上一个库的数据 —— 用户会以为「这条 SQL 在 B 库查出了这些行」，
 * 比没有结果更危险（据此做判断就会做错）。
 *
 * <p>按标签页缓存而不是切页清空：切回来还能看到上次结果，
 * 这是数据库客户端的常规体验，频繁重跑很烦。
 */
interface TabResult {
  cols: string[]
  rows: (string | number | null)[][]
  /** 最近一次执行的结局 —— 不能用 `rows.length` 判断「有没有执行过」：
   *  查询成功但命中 0 行时 `rows` 也是空的，按空数组判会误报「尚未执行查询」。 */
  runState: 'idle' | 'ok' | 'fail'
  statusText: string
  msgs: string[]
  /**
   * 结果集的「视图状态」——<b>全部按标签页隔离</b>，且**只影响显示**：
   * `rows` 永远保留服务端原始顺序，排序/筛选在 `viewRows` 里派生，
   * 这样「清空排序」能无损还原，也不会把展示逻辑写回数据本身。
   */
  /** 列头排序；null = 原始顺序 */
  sort?: SortState | null
  /** 逐列筛选条件（AND 关系） */
  filters?: ColFilter[]
  /** 列宽：列索引 → px（用户拖过才有值） */
  colWidths?: Record<number, number>
  /** 行高紧凑模式（宽表一屏多看几行） */
  dense?: boolean
}

/** 结果集排序状态 */
interface SortState {
  /** 列索引 */
  col: number
  dir: 'asc' | 'desc'
}

/** 结果集单列筛选 */
interface ColFilter {
  col: number
  /** 包含 / 等于 / 不等于 / 为空 / 不为空 */
  mode: 'contains' | 'eq' | 'ne' | 'empty' | 'notempty'
  value: string
}

function emptyResult(): TabResult {
  return {
    cols: [],
    rows: [],
    runState: 'idle',
    statusText: '就绪 · 查询将由服务端用只读账号代执行',
    msgs: [],
    sort: null,
    filters: [],
    colWidths: {},
    dense: false,
  }
}

/** 当前标签页的结果（所有读写都落在这个 tab 上） */
const curResult = computed<TabResult>(() => {
  const t = activeTab.value
  if (!t) return emptyResult()
  if (!t.result) t.result = emptyResult()
  return t.result
})

const cols = computed({
  get: () => curResult.value.cols,
  set: (v: string[]) => {
    curResult.value.cols = v
  },
})
const rows = computed({
  get: () => curResult.value.rows,
  set: (v: (string | number | null)[][]) => {
    curResult.value.rows = v
  },
})
const runState = computed({
  get: () => curResult.value.runState,
  set: (v: 'idle' | 'ok' | 'fail') => {
    curResult.value.runState = v
  },
})
const statusText = computed({
  get: () => curResult.value.statusText,
  set: (v: string) => {
    curResult.value.statusText = v
  },
})
const msgs = computed({
  get: () => curResult.value.msgs,
  set: (v: string[]) => {
    curResult.value.msgs = v
  },
})

/** 结果区停在「结果 / 消息 / 历史」哪一页 —— 与 cols/rows 一样按标签页隔离 */
const resTab = computed<ResultTab>({
  get: () => activeTab.value?.resTab || 'result',
  set: (v: ResultTab) => {
    const t = tabs.find((x) => x.id === activeTabId.value)
    if (t) t.resTab = v
  },
})

/* ---------------- 结果集视图：排序 / 筛选 / 列宽 / 行高 ---------------- */

/**
 * 补齐视图状态的可选字段。
 *
 * <p>为什么需要：`result` 是懒初始化的，且组件被 keep-alive 缓存 ——
 * 老对象（或将来字段增减时）可能缺某个键，直接 `r.filters.push()` 会炸。
 * 所有读写前先过一遍这里，语义上等价于「默认值」。
 */
function ensureView(r: TabResult): TabResult {
  if (r.sort === undefined) r.sort = null
  if (r.filters === undefined) r.filters = []
  if (r.colWidths === undefined) r.colWidths = {}
  if (r.dense === undefined) r.dense = false
  return r
}

const sortState = computed<SortState | null>({
  get: () => ensureView(curResult.value).sort ?? null,
  set: (v) => {
    ensureView(curResult.value).sort = v
  },
})

const colFilters = computed<ColFilter[]>({
  get: () => ensureView(curResult.value).filters!,
  set: (v) => {
    ensureView(curResult.value).filters = v
  },
})

const colWidths = computed<Record<number, number>>({
  get: () => ensureView(curResult.value).colWidths!,
  set: (v) => {
    ensureView(curResult.value).colWidths = v
  },
})

const denseRows = computed<boolean>({
  get: () => !!ensureView(curResult.value).dense,
  set: (v) => {
    ensureView(curResult.value).dense = v
  },
})

/** 单元格是否为空（NULL 与空串都算「空」，筛选「为空」时两者都要命中） */
function isEmptyCell(v: string | number | null | undefined): boolean {
  return v === null || v === undefined || String(v) === ''
}

/** 排序比较：数字按数值、其余按字符串；NULL 恒排最后（升降序都不占用首位） */
function compareCell(a: string | number | null | undefined, b: string | number | null | undefined): number {
  const ae = isEmptyCell(a)
  const be = isEmptyCell(b)
  if (ae && be) return 0
  // NULL 之外的空串也排后面，避免一列空值把有效数据顶到看不见的位置
  if (ae) return 1
  if (be) return -1
  if (typeof a === 'number' && typeof b === 'number') return a - b
  const an = Number(a)
  const bn = Number(b)
  if (Number.isFinite(an) && Number.isFinite(bn) && String(a).trim() !== '' && String(b).trim() !== '') {
    return an - bn
  }
  return String(a).localeCompare(String(b), 'zh-CN')
}

/**
 * 表格实际渲染的行 = 原始 rows → 逐列筛选 → 排序。
 *
 * <p><b>不改动 `rows` 本身</b>：清空筛选/排序要能无损还原；
 * 导出也读这里（「看到什么就导出什么」，筛选后导出符合直觉）。
 */
const viewRows = computed<(string | number | null)[][]>(() => {
  let out = rows.value
  const fs = colFilters.value
  if (fs.length) {
    out = out.filter((r) =>
      fs.every((f) => {
        const v = r[f.col]
        switch (f.mode) {
          case 'empty':
            return isEmptyCell(v)
          case 'notempty':
            return !isEmptyCell(v)
          case 'eq':
            return !isEmptyCell(v) && String(v) === f.value
          case 'ne':
            return isEmptyCell(v) || String(v) !== f.value
          default:
            return !isEmptyCell(v) && String(v).toLowerCase().includes(f.value.toLowerCase())
        }
      }),
    )
  }
  const s = sortState.value
  if (s && s.col >= 0 && s.col < cols.value.length) {
    const sign = s.dir === 'desc' ? -1 : 1
    // 复制一份再排：Array.sort 就地修改，直接排会打乱 rows 的原始顺序。
    // 空值提前判掉：乘 sign 之后降序会把 NULL 翻到最前面来（compareCell 只保证「大」）。
    out = out.slice().sort((x, y) => {
      const xa = x[s.col]
      const ya = y[s.col]
      const xe = isEmptyCell(xa)
      const ye = isEmptyCell(ya)
      if (xe || ye) return xe && ye ? 0 : xe ? 1 : -1
      return sign * compareCell(xa, ya)
    })
  }
  return out
})

/** 是否有任何视图变换（用于顶部提示「已筛选 M/N 行」） */
const viewFiltered = computed(() => colFilters.value.length > 0)

/** 点列头：升序 → 降序 → 取消 */
function toggleSort(col: number) {
  const cur = sortState.value
  if (!cur || cur.col !== col) sortState.value = { col, dir: 'asc' }
  else if (cur.dir === 'asc') sortState.value = { col, dir: 'desc' }
  else sortState.value = null
}

/** 列头排序图标 */
function sortIcon(col: number): string {
  const s = sortState.value
  if (!s || s.col !== col) return ''
  return s.dir === 'asc' ? '▲' : '▼'
}

/* ---- 筛选栏 ---- */
/** 筛选条常驻在结果区 tabs 行里，没有「展开/收起」状态 */
const filterCol = ref<number>(0)
const filterMode = ref<ColFilter['mode']>('contains')
const filterValue = ref('')

const filterColOptions = computed<NiceOption[]>(() =>
  cols.value.map((c, i) => ({ value: i, label: c })),
)
const FILTER_MODES: { v: ColFilter['mode']; t: string }[] = [
  { v: 'contains', t: '包含' },
  { v: 'eq', t: '等于' },
  { v: 'ne', t: '不等于' },
  { v: 'empty', t: '为空' },
  { v: 'notempty', t: '不为空' },
]
const filterModeOptions = computed<NiceOption[]>(() => FILTER_MODES.map((m) => ({ value: m.v, label: m.t })))

/** 该模式不需要输入值 */
const filterNeedsValue = computed(() => filterMode.value === 'contains' || filterMode.value === 'eq' || filterMode.value === 'ne')

function addFilter() {
  const col = Number(filterCol.value)
  if (!Number.isFinite(col) || col < 0 || col >= cols.value.length) return toast('请先选择要筛选的列', 'warn')
  const value = filterValue.value
  if (filterNeedsValue.value && !value.trim()) return toast('请填写筛选值', 'warn')
  const next = colFilters.value.filter((f) => f.col !== col)
  next.push({ col, mode: filterMode.value, value: value.trim() })
  colFilters.value = next
  filterValue.value = ''
}

function removeFilter(col: number) {
  colFilters.value = colFilters.value.filter((f) => f.col !== col)
}

function clearFilters() {
  colFilters.value = []
  filterValue.value = ''
}

function filterLabel(f: ColFilter): string {
  const name = cols.value[f.col] ?? `#${f.col}`
  const mode = FILTER_MODES.find((m) => m.v === f.mode)?.t || f.mode
  return f.mode === 'empty' || f.mode === 'notempty' ? `${name} ${mode}` : `${name} ${mode} ${f.value}`
}

/* ---- 列宽拖拽 ---- */
/** 正在拖的列（-1 = 未拖） */
const resizingCol = ref(-1)
let resizeStartX = 0
let resizeStartW = 0

/** 列的实际渲染宽度；未拖过返回 null（交给 CSS 自适应） */
function colWidth(col: number): number | null {
  const w = colWidths.value[col]
  return w && w > 0 ? w : null
}

/**
 * 开始拖动列宽。
 *
 * <p>监听挂在 window 上而不是元素上：鼠标移出表头（甚至拖到表格外）时
 * 元素级 mousemove 会断掉，列宽就卡住不跟手。
 */
function startColResize(e: MouseEvent, col: number) {
  e.preventDefault()
  e.stopPropagation()
  const th = (e.currentTarget as HTMLElement).closest('th')
  resizeStartX = e.clientX
  resizeStartW = th?.getBoundingClientRect().width ?? 120
  resizingCol.value = col
  window.addEventListener('mousemove', onColResizeMove)
  window.addEventListener('mouseup', stopColResize)
}

function onColResizeMove(e: MouseEvent) {
  if (resizingCol.value < 0) return
  const next = Math.max(48, Math.round(resizeStartW + (e.clientX - resizeStartX)))
  colWidths.value = { ...colWidths.value, [resizingCol.value]: next }
}

function stopColResize() {
  resizingCol.value = -1
  window.removeEventListener('mousemove', onColResizeMove)
  window.removeEventListener('mouseup', stopColResize)
}

onBeforeUnmount(stopColResize)

/** 双击列分隔线：恢复该列的自适应宽度 */
function resetColWidth(col: number) {
  const next = { ...colWidths.value }
  delete next[col]
  colWidths.value = next
}

/* ---- 单元格右键菜单 ---- */
const ctxMenu = reactive<{ show: boolean; x: number; y: number; row: number; col: number }>({
  show: false,
  x: 0,
  y: 0,
  row: -1,
  col: -1,
})

function openCtxMenu(e: MouseEvent, i: number, j: number) {
  e.preventDefault()
  // 贴着鼠标弹出，但要夹在视口内，否则右侧/底部的列会弹出到屏幕外
  const menuW = 210
  const menuH = 232
  ctxMenu.x = Math.min(e.clientX, window.innerWidth - menuW - 8)
  ctxMenu.y = Math.min(e.clientY, window.innerHeight - menuH - 8)
  ctxMenu.row = i
  ctxMenu.col = j
  ctxMenu.show = true
}

function closeCtxMenu() {
  ctxMenu.show = false
}

/** 右键菜单动作 */
async function ctxCopy(kind: 'cell' | 'row' | 'col' | 'inList' | 'insert' | 'names') {
  const i = ctxMenu.row
  const j = ctxMenu.col
  const r = viewRows.value[i]
  if (!r) return
  let text = ''
  let tip = ''
  switch (kind) {
    case 'cell':
      text = isEmptyCell(r[j]) ? '' : String(r[j])
      tip = '已复制单元格'
      break
    case 'row':
      // TSV：直接粘到 Excel 会按列分开
      text = r.map((v) => (isEmptyCell(v) ? '' : String(v))).join('\t')
      tip = '已复制整行（TSV，可直接粘 Excel）'
      break
    case 'col':
      text = viewRows.value.map((row) => (isEmptyCell(row[j]) ? '' : String(row[j]))).join('\n')
      tip = `已复制「${cols.value[j]}」整列（${viewRows.value.length} 行）`
      break
    case 'inList': {
      const vals = viewRows.value
        .map((row) => row[j])
        .filter((v) => !isEmptyCell(v))
        .map((v) => (typeof v === 'number' ? String(v) : `'${String(v).replace(/'/g, "''")}'`))
      // 去重：IN 列表里重复值纯属噪音
      const uniq = [...new Set(vals)]
      text = uniq.join(', ')
      tip = `已复制 IN 列表（${uniq.length} 个值）`
      break
    }
    case 'insert': {
      const table = assessment.value.table && assessment.value.table !== 'unknown' ? assessment.value.table : 'your_table'
      const names = cols.value.join(', ')
      text = viewRows.value
        .map((row) => {
          const vals = row
            .map((v) => (isEmptyCell(v) ? 'NULL' : typeof v === 'number' ? String(v) : `'${String(v).replace(/'/g, "''")}'`))
            .join(', ')
          return `INSERT INTO ${table} (${names}) VALUES (${vals});`
        })
        .join('\n')
      tip = `已复制 ${viewRows.value.length} 条 INSERT 语句`
      break
    }
    default:
      text = cols.value.join(', ')
      tip = '已复制列名清单'
      break
  }
  const ok = await copyText(text)
  closeCtxMenu()
  toast(ok ? tip : '复制失败，请手动选中复制', ok ? 'ok' : 'warn')
}

const history = ref<QueryHistoryItem[]>([])
const running = ref(false)

/**
 * 单元格展示值。
 *
 * <p><b>NULL 必须与空字符串区分</b>：数据库客户端约定用灰斜体 NULL 表示，
 * 否则「字段是 NULL」和「字段是 ''」在界面上长得一模一样，排查数据时会误判。
 */
function cellText(v: string | number | null | undefined): string {
  if (v === null || v === undefined) return 'NULL'
  return String(v)
}

function isNullCell(v: string | number | null | undefined): boolean {
  return v === null || v === undefined
}

/* ---------------- 单元格单击复制 ---------------- */
/** 刚刚复制过的单元格（`行:列`），用于闪一下底色给反馈；不记录值本身 */
const copiedCell = ref('')
let copiedTimer: number | undefined

onBeforeUnmount(() => {
  if (copiedTimer) window.clearTimeout(copiedTimer)
})

/**
 * 单元格单击 → 复制该值。
 *
 * <p><b>正在拖选文本时不抢</b>：用户可能是想手动选中一段自己复制，
 * 此时 `getSelection()` 非空，直接返回，保持原生选区行为。
 *
 * <p><b>NULL 复制空串而不是字符串 "NULL"</b>：粘到 SQL / Excel 里
 * 字面的 NULL 是错的，空串才是这个值本身。提示里会写明「NULL 空值」，
 * 避免用户以为复制失败。
 */
async function onCellClick(v: string | number | null | undefined, i: number, j: number) {
  if ((window.getSelection()?.toString() ?? '').trim()) return

  const isNull = isNullCell(v)
  const text = isNull ? '' : String(v)
  const ok = await copyText(text)

  if (!ok) {
    toast('复制失败：浏览器未授权访问剪贴板', 'warn')
    return
  }

  // 闪一下单元格，让「点了确实生效」看得见（复制成功但没有粘贴之前是看不出来的）
  copiedCell.value = `${i}:${j}`
  if (copiedTimer) window.clearTimeout(copiedTimer)
  copiedTimer = window.setTimeout(() => (copiedCell.value = ''), 900)

  // 空串与 NULL 都要在文案里说清楚：否则提示会变成「已复制：」这种半句话，
  // 用户分不清是复制成功还是没取到值。
  const preview = isNull
    ? 'NULL 空值'
    : text === ''
      ? '（空字符串）'
      : text.length > 40
        ? `${text.slice(0, 40)}…`
        : text
  toast(`已复制：${preview}`)
}

function pushMsg(m: string) {
  msgs.value.unshift(m)
  resTab.value = 'msg'
}

/* ---------------- 执行 ---------------- */

/** 成本熔断弹窗状态（42203 时服务端返回确认令牌） */
const confirmShow = ref(false)
const confirmPayload = ref<CostConfirmPayload | null>(null)
let pendingSql = ''

/**
 * 本次「点执行」真正要跑的那段 SQL。
 *
 * <p>为什么不能只用 `runText`：`runText` 只区分「选区 / 全文」，
 * 覆盖不到「Ctrl+Enter 只跑光标所在那一句」这种情形。
 * 拦截弹窗、`/tickets/assess`、转为工单都必须拿到**真正要执行的那一份**，
 * 否则会出现「只选中一句 SELECT 执行，弹窗却按全文里的 UPDATE 判定要审批」。
 */
const execSql = ref('')

/**
 * 执行入口。
 *
 * @param mode `stmt` = Ctrl+Enter（有有效选区则跑选区，否则只跑光标所在语句）
 *             `all`  = Ctrl+Shift+Enter（强制全文，忽略选区）
 *             省略   = F5 / 顶栏「▶ 执行」（原语义：有有效选区跑选区，否则全文）
 */
async function runSQL(mode?: 'stmt' | 'all') {
  if (running.value) return

  /*
   * 残留选区处理（必须先做，否则后面全错）。
   *
   * 场景：点表名生成 `SELECT TOP 100 * FROM ...` 并自动选中 `*`；
   * 用户点「执行」时编辑器失焦、选区看不见，但选区内容仍是 `*`。
   * 若不处理，就会「执行 `*`」→ 服务端判 OTHER 高危 → 弹出误导性的拦截窗。
   *
   * 处理：选区不像完整 SQL（如 `*`、单个词、半截语句）时忽略选区，
   * 并明确告知用户「刚才那个不是有效选区」。
   */
  // Ctrl+Shift+Enter 是明确的「跑全文」指令，选区一律不参与
  let usedSelection = mode === 'all' ? false : hasSelection.value
  if (usedSelection && !looksLikeCompleteSql(selText.value)) {
    const brief = selText.value.trim().slice(0, 30)
    pushMsg(
      `[忽略选区] 「${brief}」不是完整语句（多半是点表名后自动选中的占位符 *），` +
        `本次改为执行${mode === 'stmt' ? '光标所在语句' : '编辑器全文'}`,
    )
    toast('编辑器里残留的选区不是完整语句，已忽略选区', 'warn')
    usedSelection = false
  }

  // 有选中就只执行选中部分（数据库客户端通行语义：选中一句 F5 只跑那一句）；
  // 没选中且是 Ctrl+Enter 时，只跑光标所在那一句（不必先手动框选）
  let text = ''
  if (usedSelection) text = selText.value.trim()
  else if (mode === 'stmt') text = (editorRef.value?.getStatementAtCursor() || '').trim()
  else text = sqlText.value.trim()

  if (!text) {
    return toast(usedSelection ? '选中的内容为空' : '请输入 SQL', 'warn')
  }
  execSql.value = text

  // 有选区时交代一句，避免用户以为整篇都跑了
  if (usedSelection) {
    pushMsg(`[选中执行] 本次只执行选中的 ${classify(text).length} 条语句，其余内容不动`)
  } else if (mode === 'stmt' && text !== sqlText.value.trim()) {
    pushMsg(`[单句执行] 本次只执行光标所在的那一条语句（Ctrl+Shift+Enter 可执行全文）`)
  }

  const dsId = dsIdByCode.value[curDs.value]
  if (dsId == null) return toast('数据源未加载完成，请稍后重试', 'warn')

  // 判定必须按「真正要执行的那段」算：整篇里可能有变更语句，但这次只跑一句 SELECT
  const writes = text === runText.value.trim() ? writeCount.value : classify(text).filter((s) => !s.readonly).length

  /*
   * 路径 ③：L1 开发测试库 + 含变更
   *
   * 模型 B 红线「客户端零直连」：已取消客户端直连写。
   * 真实路径 = 提交变更工单 →（免审批则）立即触发服务端执行。
   *
   * ⚠️ 不能假设「L1 一定免审批」：L1 只有 NORMAL 语句是 minApprovers=0，
   * HIGH_RISK（无 WHERE 的 UPDATE/DELETE、DROP、跨表写等）仍需 1 人审批。
   * 所以要先用 assess 拿真实人数，再决定「直通执行」还是「引导去选审核人」。
   */
  if (writes > 0 && isDirectWriteDs.value) {
    running.value = true
    statusText.value = '判定中…'
    try {
      // 多语句必须按多语句模式判定，否则整段被当成一条 → 解析失败（同 openBlock）
      const multi = looksMultiStatement(text)
      const a = await ticketApi.assess(dsId, text, multi, multi ? ';' : null)

      /*
       * 语法就没解析出来（例如只写了 `*`、半截 SQL）：
       * 服务端为保守会把这类内容 fail-safe 成「高危变更」，但直接拿它去提单
       * 只会让用户看到「高危及需 1 人审批」这种莫名其妙的结论。
       * 这里明确告知是 SQL 不完整，并停在原地。
       */
      if (isUnparsableStmts(a)) {
        const brief = text.length > 60 ? text.slice(0, 60) + '…' : text
        // 多行但没分隔符：直接告诉他缺什么，否则只能干看着「无法解析」
        if (looksUnseparatedStatements(text)) {
          pushMsg('[缺分隔符] 检测到多行语句但没有分隔符：请用分号（;）把每条语句隔开后重新执行')
          toast('检测到多行语句但没有分隔符；请用分号（;）分隔后再执行', 'warn')
          statusText.value = '就绪'
          return
        }
        pushMsg(`[语法错误] 无法解析：${brief}（需是完整可执行的 SQL）`)
        /*
         * 最常见的情况：点表名生成的模板会自动选中 `*`，用户没注意就按了执行，
         * 于是跑的是「`*`」而不是整条 SELECT。这里把出路直接讲清楚，
         * 否则用户只会看到一句「无法解析」，不知道该改哪里。
         */
        if (hasSelection.value) {
          toast(
            `当前只执行了选中的「${brief}」，它不是一个完整语句。若要执行整篇 SQL，请先取消编辑器选区（点一下空白处）再执行。`,
            'warn',
          )
        } else {
          toast('SQL 无法解析，请补全成完整可执行的语句再执行（如 SELECT / UPDATE / DELETE / INSERT）', 'warn')
        }
        statusText.value = '就绪'
        return
      }

      // 需要审批：不在工作台硬提，直接带去新建工单页（那里能选审核人）
      if (a.minApprovers > 0) {
        pushMsg(
          `[需审批] 该语句等级 ${a.stmtClass}，需 ${a.minApprovers} 名审核人` +
            `${a.requireOwner ? '（含 Owner）' : ''}，已跳转新建工单页`,
        )
        toast(`该语句需 ${a.minApprovers} 人审批，请在新页选择审核人`, 'warn')
        running.value = false
        statusText.value = '就绪'
        router.push({
          name: 'ticket-new',
          query: { ds: String(dsId), sql: text, ...(multi ? { multi: '1' } : {}) },
        })
        return
      }

      statusText.value = 'L1 免审批直通：提交工单 → 服务端执行中…'
      const t = await ticketApi.submit({
        dsId,
        title: `L1 直连变更（${curDs.value}）`,
        reason: 'L1 开发测试库变更，走免审批快速通道（仍建单留痕）',
        sql: text,
        auditorUserIds: [],
        // 必须与上面 assess 的口径一致：否则服务端重跑判定时又按单语句解析 → 42201
        multiStatement: multi,
        ...(multi ? { delimiter: ';' } : {}),
      })
      if (t.status === 'APPROVED') {
        const done = await ticketApi.execute(t.ticketNo)
        if (done.status === 'SUCCESS') {
          const n = (done.sqls || []).reduce((s, x) => s + (x.affectedRows || 0), 0)
          pushMsg(`[L1 工单] ${t.ticketNo} 执行成功 · 影响 ${n} 行 · 审计已记录`)
          toast(`L1 变更执行成功 · 影响 ${n} 行`)
        } else {
          pushMsg(
            `[L1 工单] ${t.ticketNo} 状态 ${done.status}：${done.errorMsg || '未知原因'}` +
              `（工单可重新提审）`,
          )
          toast('L1 变更执行失败，详情见消息页', 'warn')
        }
      } else {
        pushMsg(`[L1 工单] ${t.ticketNo} 需要人工审批（状态 ${t.status}），请到工单详情补选审核人`)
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

  // 路径 ②：含变更 + L2/L3 → 拦截（服务端也会拒，这里只是提前拦避免无效请求）
  if (writes > 0) {
    openBlock()
    return
  }

  // 路径 ①：全部只读 → 服务端代执行
  await execReadOnly(dsId, text)
}

/* ---------------- 执行参数（行数上限 / 超时，可配 + 本地记忆） ----------------

   原来写死 1000 行 / 30s：小表嫌少、大表又不敢放宽，每次都得改代码。
   放到顶栏之后，同一个浏览器记住你的选择（存 localStorage，不含任何业务数据）。 */
const EXEC_OPTS_KEY = 'infocenter.workbench.execOpts'
const MAXROWS_PRESETS = [200, 1000, 5000, 10000]
const TIMEOUT_PRESETS = [10, 30, 60, 120]

function loadExecOpts(): { maxRows: number; timeoutSec: number } {
  try {
    const raw = localStorage.getItem(EXEC_OPTS_KEY)
    if (raw) {
      const o = JSON.parse(raw) as { maxRows?: number; timeoutSec?: number }
      const maxRows = Number(o.maxRows)
      const timeoutSec = Number(o.timeoutSec)
      return {
        maxRows: maxRows > 0 ? maxRows : 1000,
        timeoutSec: timeoutSec > 0 ? timeoutSec : 30,
      }
    }
  } catch {
    // 存的是脏数据就静默回落默认值，不能因为一个本地缓存把工作台卡死
  }
  return { maxRows: 1000, timeoutSec: 30 }
}

const execOpts = reactive(loadExecOpts())
watch(execOpts, () => {
  try {
    localStorage.setItem(EXEC_OPTS_KEY, JSON.stringify({ maxRows: execOpts.maxRows, timeoutSec: execOpts.timeoutSec }))
  } catch {
    // 隐私模式 / 配额满时写不进去也不影响本次使用
  }
})

const maxRowsOptions = computed<NiceOption[]>(() => MAXROWS_PRESETS.map((v) => ({ value: v, label: `最多 ${v} 行` })))
const timeoutOptions = computed<NiceOption[]>(() => TIMEOUT_PRESETS.map((v) => ({ value: v, label: `超时 ${v}s` })))

/** 下拉回写：NiceSelect 会回传 null（清空），一律回落到预设默认值而不是把 0 传给服务端 */
function onMaxRowsChange(v: string | number | boolean | null) {
  const n = Number(v)
  execOpts.maxRows = MAXROWS_PRESETS.includes(n) ? n : 1000
}

function onTimeoutChange(v: string | number | boolean | null) {
  const n = Number(v)
  execOpts.timeoutSec = TIMEOUT_PRESETS.includes(n) ? n : 30
}

/**
 * 查询被服务端拦截时的「去提工单」上下文（V1.3）。
 *
 * <p>被拦后最自然的下一步就是提工单。只弹一句报错的话，用户得自己回想
 * 「刚才查的是哪个库、哪段 SQL」，再去建单页手动选一遍 —— 选错库很容易发生。
 * 服务端现在把上下文一起下发（`data.reason/dsId/tableName/secLevel`），
 * 这里据此给一个按钮，点一下就把「库 + SQL」带到建单页。
 */
const blockedCtx = ref<QueryBlockContext | null>(null)
/** 触发拦截的那段 SQL（跳转时要原样带过去） */
let blockedSql = ''

/** 拦截文案：按 reason 区分「为什么拦」和「下一步做什么」 */
const blockedText = computed(() => {
  const c = blockedCtx.value
  if (!c) return { title: '', desc: '' }
  if (c.reason === 'SEC_LEVEL_CROSS_CENTER') {
    const tbl = c.tableName ? `表 ${c.tableName} ` : ''
    const lv = c.secLevel ? `为 ${c.secLevel} 级敏感数据，` : '为敏感数据，'
    return {
      title: '跨部门访问敏感表，已被拦截',
      desc: `${tbl}${lv}跨部门获取需提交审批工单。提交时审批要求会按表级就高（L3 → 至少 1 人；L4 → 至少 2 人且须含 Owner）。`,
    }
  }
  return {
    title: 'SQL 里混入了变更语句',
    desc: '查询通道只接受 SELECT。变更语句必须走工单，由服务端用变更账号执行并留痕。',
  }
})

/** 去建单页，带上库 / SQL / 表级提示（缺字段时建单页照常可用，只是要手动选库） */
function goTicketFromBlock() {
  const c = blockedCtx.value
  blockedCtx.value = null
  const query: Record<string, string> = { sql: blockedSql }
  if (c?.dsId != null) query.ds = String(c.dsId)
  if (c?.tableName) query.table = c.tableName
  if (c?.secLevel) query.sec = c.secLevel
  router.push({ name: 'ticket-new', query })
}

/** 只读查询执行（含成本熔断的二次确认） */
async function execReadOnly(dsId: number, text: string, confirmToken?: string) {
  running.value = true
  statusText.value = '服务端执行中…'
  try {
    const r = await queryApi.run(dsId, text, {
      maxRows: execOpts.maxRows,
      timeoutSec: execOpts.timeoutSec,
      confirmToken,
    })
    cols.value = r.cols
    rows.value = r.rows
    // 新结果集列可能完全不同，旧的排序/筛选/列宽全部失效，必须清掉
    resetViewState()
    runState.value = 'ok'
    resTab.value = 'result'
    const trunc = r.truncated ? `（已截断，仅返回前 ${execOpts.maxRows} 行）` : ''
    statusText.value = `查询成功 · ${r.rowCount} 行 · ${r.cols.length} 列 · ${r.durationMs}ms${trunc}${r.isSlow ? ' · 慢查询' : ''}`
    if (r.truncated) pushMsg(`结果超过 ${execOpts.maxRows} 行上限，已截断；请加 LIMIT 或缩小范围，或在顶栏调大「最多 N 行」`)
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
    /*
     * 被拦截且服务端给了跳转上下文（42202 混入写语句 / 42203 跨中心敏感表）：
     * 弹一个带「去提工单」的弹窗，并把「库 + 这段 SQL」带过去。
     * 老后端不带 data 时走下面的 toast 兜底，不会因此丢掉提示。
     */
    const ctx = asBlockContext(err.data)
    if (ctx && (err.code === 42202 || err.code === 42203)) {
      blockedCtx.value = ctx
      blockedSql = text
      pushMsg(`[已拦截] ${err.message || blockedText.value.desc}`)
      statusText.value = '该查询被拦截 · 可转为工单提交审批'
      cols.value = []
      rows.value = []
      runState.value = 'fail'
      return
    }
    if (err.code === 42203) {
      /*
       * 不带 confirmToken 的 42203 = 表级敏感分级拦截（老后端未带 data）。
       * 服务端 message 已是完整中文说明，直接 toast 让用户立刻看到原因 ——
       * 只写进「消息」页签的话，用户会以为查询卡住了。
       */
      toast(err.message || '该查询被拦截', 'warn')
    }
    pushMsg(`[错误] ${err.message || String(e)}`)
    statusText.value = '执行失败'
    // 清掉上一次的结果，避免把旧语句的数据当成这次的结果看
    cols.value = []
    rows.value = []
    runState.value = 'fail'
  } finally {
    running.value = false
  }
}

/** 清空结果集的视图状态（排序 / 筛选 / 列宽 / 行高） */
function resetViewState() {
  const r = ensureView(curResult.value)
  r.sort = null
  r.filters = []
  r.colWidths = {}
  r.dense = false
  // 列可能换了一整套，筛选栏的「当前选中列」也要回到第一列，否则指向不存在的列
  filterCol.value = 0
  filterValue.value = ''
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

/**
 * 从查询历史开一个新标签页并把 SQL 填进去。
 *
 * <p>历史接口只回显示名（`dsName`，中文名），执行要的是 dsCode，
 * 所以按显示名反查当前可见的数据源；查不到（比如授权已被收回）就落到当前标签页的库上，
 * 让用户自己确认 —— 总比静默绑错库执行要好。
 */
function loadHistoryToTab(h: QueryHistoryItem) {
  const code = dsList.value.find((d) => d.dsName === h.dsName)?.name || curDs.value
  const t: EditorTab = {
    id: ++tabSeq,
    title: `历史 ${new Date().toLocaleTimeString('zh-CN', { hour12: false })}`,
    sql: h.sqlText,
    ds: code,
    savedSql: h.sqlText,
  }
  tabs.push(t)
  activeTabId.value = t.id
  toast(h.sqlText.length >= 200 ? '已载入历史 SQL（记录截断至 200 字符，请补全后执行）' : '已载入历史 SQL', 'ok')
}


/* ---------------- 拦截弹窗 ---------------- */
const blockShow = ref(false)

/**
 * 服务端判定结论（`POST /tickets/assess`）。
 *
 * <p><b>弹窗里的一切等级/审批/规则都必须来自这里</b>，不能用客户端 `core/assess.ts`：
 * 那份是「演示级近似」（正则形态识别 + 硬编码 TBL_META 算命），
 * 和提单时服务端真正执行的判定会打架 —— 弹窗说「L3 需 2 人」、提单只要求 1 人，
 * 用户会直接不信整个系统。
 */
const srvAssess = ref<SrvAssessment | null>(null)
const srvAssessLoading = ref(false)
const srvAssessError = ref('')

/** 拦截弹窗里服务端预检的「无法解析」状态（用于禁用「转为工单」） */
const srvUnparsable = computed(() => isUnparsableStmts(srvAssess.value))

/** 打开拦截弹窗时向服务端要真实判定 */
async function openBlock() {
  blockShow.value = true
  srvAssess.value = null
  srvAssessError.value = ''

  const dsId = dsIdByCode.value[curDs.value]
  // 用「本次真正要执行的那段」：execSql 是点执行时定下的（可能只是光标所在的一句话），
  // 没有它才回退到 runText（有效选区或全文）
  const sql = (execSql.value || runText.value).trim()
  if (dsId == null || !sql) {
    srvAssessError.value = '数据源或 SQL 为空，无法预检'
    return
  }

  srvAssessLoading.value = true
  try {
    /*
     * 多语句：必须按多语句模式去问服务端。
     *
     * 不传的话服务端把整段当一条 → 「insert…;\nupdate…;\ndelete…;」直接判「无法解析」
     * → 弹窗被关掉、提示「不是完整可执行的 SQL」，用户根本上不了工单页。
     * 判据用分隔符（与提单页同一份 `looksMultiStatement`），默认分隔符 `;`。
     */
    const multi = looksMultiStatement(sql)
    srvAssess.value = await ticketApi.assess(dsId, sql, multi, multi ? ';' : null)
    /*
     * 整单都解析不出来（典型是只写了 `*`、半截 SQL）：
     * 这时候弹「已拦截：包含变更语句 / 2 名审核人」完全是误导 ——
     * 用户写的并不是一个变更，而是根本没写完。关掉弹窗、直说问题在哪。
     */
    if (isUnparsableStmts(srvAssess.value)) {
      blockShow.value = false
      const brief = sql.length > 60 ? sql.slice(0, 60) + '…' : sql
      if (looksUnseparatedStatements(sql)) {
        pushMsg('[缺分隔符] 检测到多行语句但没有分隔符：请用分号（;）把每条语句隔开后重新执行')
        toast('检测到多行语句但没有分隔符；请用分号（;）分隔后再执行', 'warn')
        return
      }
      pushMsg(`[语法错误] 无法解析：${brief}（需是完整可执行的 SQL）`)
      toast(
        '当前内容不是完整可执行的 SQL，无法判定也无法提工单；请补全后再执行（如 SELECT / UPDATE / DELETE / INSERT）',
        'warn',
      )
    }
  } catch (e) {
    srvAssessError.value = e instanceof Error ? e.message : '服务端预检失败'
  } finally {
    srvAssessLoading.value = false
  }
}

/** 服务端等级 → 徽章 */
function srvClass(kind: string | undefined | null) {
  return STMT_CLASS[kind || ''] || { t: kind || '—', c: 'gray' }
}

/** 该库在服务端判下来的审批要求（一句话） */
const srvApprovalText = computed(() => {
  const a = srvAssess.value
  if (!a) return ''
  if (a.whitelistHit) return '已命中语句放行名单，提交后免人工审批'
  if (a.minApprovers === 0) return '免人工审批，提交后由服务端直接执行'
  const owner = a.requireOwner ? ' 且必须含 1 名数据 Owner' : ''
  return `需要 ${a.minApprovers} 名审核人${owner}，全部通过后由你点击执行`
})

function blockToTicket() {
  blockShow.value = false
  // 带上「实际要执行的那段」：execSql 已排除残留占位符选区，且可能只是光标所在的一句
  const text = execSql.value || runText.value
  // multi=1：让提单页直接勾上「多语句」——
  // 不带的话那边只能靠分隔符猜，多行写法的工单得再手动勾一次才得到正确判定
  //
  // ds 必须传真实 dsId：curDs 是数据源编码（如 local-cxtrade），
  // 建单页按 id 匹配，传编码会匹配不上而回落到第一个数据源 → 目标库显示错误。
  const id = dsIdByCode.value[curDs.value]
  router.push({
    name: 'ticket-new',
    query: {
      sql: text,
      ...(id != null ? { ds: String(id) } : {}),
      ...(looksMultiStatement(text) ? { multi: '1' } : {}),
    },
  })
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
  if (!viewRows.value.length) return toast('请先执行查询得到结果', 'warn')
  const dsId = dsIdByCode.value[curDs.value]
  if (dsId == null) return toast('数据源未加载完成', 'warn')

  const t = assessment.value.table || 'unknown'
  // 导出跟随当前视图：筛掉的、排序后的就是用户眼前这批行，报给审计的行数必须与文件一致
  const n = viewRows.value.length
  const filtered = viewFiltered.value || !!sortState.value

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
    if (filtered) exportInfo.reason += '（当前结果已筛选/排序，仅导出可见行）'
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
  for (const r of viewRows.value) lines.push(r.map(esc).join(','))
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
  window.addEventListener('resize', onWinResize)
  window.addEventListener('keydown', onWindowKeydown)
  // 文件拖到编辑区外时不要让浏览器直接打开它（见 onWindowDropFile）
  window.addEventListener('dragover', onWindowDragOverFile)
  window.addEventListener('drop', onWindowDropFile)
  // 关闭 / 刷新前把防抖窗口里还没落盘的最后一笔编辑写掉
  window.addEventListener('beforeunload', onBeforeUnloadDraft)
  // 右键菜单：点页面任意位置关闭（菜单自身的点击已 stopPropagation）
  document.addEventListener('click', closeCtxMenu)
  document.addEventListener('click', closeTabMenu)
  document.addEventListener('click', closeTreeMenu)

  // 恢复的不是空草稿才提示 —— 全是空标签页时默默恢复，不打扰
  if (restoredDraft && restoredDraft.tabs.some((t) => t.sql.trim())) {
    let when = ''
    if (restoredDraft.savedAt) {
      const d = new Date(restoredDraft.savedAt)
      const p = (n: number) => String(n).padStart(2, '0')
      when = `（保存于 ${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}）`
    }
    toast(`已恢复上次未提交的 ${restoredDraft.tabs.length} 个标签页${when}`, 'ok')
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('beforeunload', onBeforeUnloadDraft)
  window.removeEventListener('dragover', onWindowDragOverFile)
  window.removeEventListener('drop', onWindowDropFile)
  // 切模块（keep-alive 失活）/ 登出时不一定会触发 beforeunload，这里再兜底一次
  saveDraftNow()
})

/**
 * 拉取「我有权限的」数据源清单（服务端第一道闸门）。
 *
 * 服务端只下发 can_query / can_submit 为真的库，并过滤停用库；
 * 这里把结果映射成本前端沿用的 DataSource 结构，供对象树与下拉框使用。
 * 无授权时列表为空 —— 界面应显示「未授权」提示而不是报错。
 *
 * @param keepUi 保留用户的展开状态（手动刷新时用）；首屏加载传 false 走默认展开
 */
async function loadDatasources(keepUi = false) {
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
        dsName: v.dsName,
        db: v.dbName,
        // 类型只用于界面展示，但显示错的库类型会让人误判 SQL 方言，必须如实反映
        type: v.dbType === 'SQLSERVER' ? 'SQL Server' : v.dbType === 'MYSQL' ? 'MySQL' : v.dbType,
        // 分级缺失按最敏感兜底（L3），不能默认成可直连的 L1
        tier: v.tier || 'L3',
        tierName: TIER_LABEL[v.tier] || v.tier,
        host: `${v.host}:${v.port}`,
      }
    })
    dsGrants.value = grants
    dsIdByCode.value = ids

    /*
     * 修所有标签页的绑定，而不只是当前页：
     * 授权是可能在管理台被收回的（本页 keep-alive，切走再回来不会自动重拉）。
     * 若某标签页绑的库已不可见，它的 ds 就成了死值 —— 执行会报「数据源未加载完成」，
     * 而用户完全不知道为什么。这里统一回落到第一个可用库。
     */
    const alive = new Set(dsList.value.map((d) => d.name))
    const fallback = dsList.value[0]?.name || ''
    for (const t of tabs) {
      if (!alive.has(t.ds)) t.ds = fallback
    }

    // 首屏默认展开当前数据源，否则进来只看到一排折叠行，还得再点一下。
    // 手动刷新时不动它 —— 用户特意展开的数据源不该因为点一下刷新就收回去。
    if (!keepUi && curDs.value) expandedDs.value = new Set([curDs.value])
  } catch (e) {
    dsError.value = e instanceof Error ? e.message : '数据源加载失败'
  } finally {
    dsLoading.value = false
  }
}

/**
 * 手动同步：数据源授权变了（在管理台被收回 / 新开）之后点刷新用。
 *
 * <p><b>为什么需要它</b>：工作台被 `keep-alive` 缓存，切到别的模块再回来
 * 不会重新拉授权 —— 这是「保持现场」的代价。没有这个出口的话，
 * 管理员刚收回的库在工作台里仍然可见可查（虽然后端会拒），会造成误解。
 *
 * <p>刷新时保留：当前选中的数据源、对象树的展开状态。只有原来选中的库
 * 被收回了才会切到第一个。
 */
async function reloadDatasources() {
  const prevDs = curDs.value
  const prevExpanded = new Set(expandedDs.value)

  await loadDatasources(true)

  // curDs 没变时 watch 不会触发，表清单得自己重拉（否则新加的表看不到）
  if (curDs.value === prevDs) {
    const id = dsIdByCode.value[curDs.value]
    if (id != null) await loadTables(id)
  }

  // 恢复展开状态：只保留仍然存在的库，并确保当前库是展开的
  const alive = new Set([...prevExpanded].filter((n) => dsList.value.some((d) => d.name === n)))
  if (curDs.value) alive.add(curDs.value)
  expandedDs.value = alive

  if (dsList.value.length) toast('数据源与表清单已同步')
}
</script>

<template>
  <section id="pg-workbench" class="page on">
    <!-- 左侧对象树（宽度可拖，见 .wb-vsplitter） -->
    <div ref="leftPaneRef" class="wb-left" :style="leftPaneStyle">
      <div class="hd">
        <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
          <ellipse cx="12" cy="5" rx="8" ry="3" />
          <path d="M4 5v14c0 1.66 3.58 3 8 3s8-1.34 8-3V5" />
          <path d="M4 13c0 1.66 3.58 3 8 3s8-1.34 8-3" />
        </svg>
        对象浏览
        <!--
          工作台被 keep-alive 缓存，切走再回来不会自动重新拉授权。
          管理员在别处改了授权后，用它手动同步 —— 否则会看到过期清单。
        -->
        <button
          class="hd-refresh"
          type="button"
          :disabled="dsLoading"
          :title="dsLoading ? '同步中…' : '重新拉取数据源与表清单（授权变更后点这里）'"
          @click="reloadDatasources"
        >
          ⟳
        </button>
      </div>
      <div class="tree">
        <div class="grp">我的数据源（按授权下发）</div>
        <div v-if="dsLoading" class="hint">正在加载数据源…</div>
        <div v-else-if="dsError" class="hint" style="color: var(--red)">{{ dsError }}</div>
        <div v-else-if="!dsList.length" class="hint">
          暂无已授权数据源<br />请联系管理员在「管理台 → 数据源授权」为你开通
        </div>

        <template v-for="d in dsList" :key="d.name">
          <div class="ds" :class="{ cur: d.name === curDs }" @click="toggleDs(d.name)">
            <span class="caret" :class="{ open: expandedDs.has(d.name) }">▸</span>
            <span class="ds-name">{{ d.name }}</span>
            <!--
              库级刷新：只重拉这个库的表清单。
              整体 ⟳ 会连数据源授权一起重来，授权没变时属于过度操作。
            -->
            <button
              v-if="d.name === curDs"
              class="ds-refresh"
              type="button"
              :disabled="tablesLoading"
              :title="tablesLoading ? '刷新中…' : '只刷新这个库的表清单'"
              @click.stop="refreshCurrentTables"
            >
              ⟳
            </button>
            <span class="cur-mark">{{ d.tier }}</span>
          </div>

          <div v-if="d.name === curDs && expandedDs.has(d.name)" class="tbl-box">
            <div class="tbl-filter">
              <input
                v-model="tableFilter"
                type="text"
                placeholder="搜索表名…"
                :disabled="tablesLoading || !tables.length"
              />
              <span v-if="tables.length && !tablesLoading" class="cnt">{{ filteredTables.length }}/{{ tables.length }}</span>
            </div>

            <div class="tbl-tip">
              单击表名 → 生成查询（选中 *）　·　Alt+单击 → 只插入表名<br />
              右键表名 → 模板 / 复制 / 收藏　·　点「结构」看字段与类型
            </div>

            <div v-if="tablesLoading" class="hint">正在从目标库读取表清单…</div>
            <div v-else-if="tablesError" class="hint" style="color: var(--red)">{{ tablesError }}</div>
            <div v-else-if="!tables.length" class="hint">该库未读到任何表</div>
            <template v-else>
              <div
                v-for="t in filteredTables"
                :key="t.table"
                class="tbl"
                :class="{ fav: isFav(t) }"
                :title="`${t.table}（${t.columnCount} 列）\n单击：生成可执行查询（选中 *）\nAlt+单击：只插入表名\n右键：模板 / 复制 / 收藏`"
                @click="onTableClick(t, $event)"
                @contextmenu.prevent="openTableMenu($event, t)"
              >
                <span class="tbl-name">{{ t.table }}</span>
                <span class="rows">{{ t.columnCount }}</span>
                <span
                  class="star"
                  :class="{ on: isFav(t) }"
                  :title="isFav(t) ? '取消收藏' : '收藏并置顶'"
                  @click.stop="toggleFav(t, $event)"
                  >{{ isFav(t) ? '★' : '☆' }}</span
                >
                <span class="st" title="查看表结构（字段名 / 类型 / 可空）" @click.stop="openSchema(t.table)">结构</span>
              </div>
              <div v-if="!filteredTables.length" class="hint">没有匹配「{{ tableFilter }}」的表</div>
            </template>
          </div>
        </template>

        <div v-if="treeTip" class="tree-toast">{{ treeTip }}</div>
        <div v-if="dsList.length" class="hint">
          表清单由服务端用只读账号从目标库实时读取。<br />
          L1 开发测试库的写操作走免审批工单，仍会建单留痕。
        </div>
      </div>
    </div>

    <!-- 竖直分隔条：左右拖动调整对象树宽度，双击恢复默认 -->
    <div
      class="wb-vsplitter"
      :class="{ dragging: vsplitDragging }"
      role="separator"
      aria-orientation="vertical"
      aria-label="调整对象树宽度"
      title="左右拖动调整对象树宽度 · 双击恢复默认"
      @pointerdown="onVSplitterDown"
      @dblclick="resetVSplit"
    >
      <span class="grip"></span>
    </div>

    <!-- 主区 -->
    <div ref="mainRef" class="wb-main">
      <div class="wb-topbar">
        <span style="color: var(--text-3); font-size: 12px">数据源</span>
        <DsSelect
          :model-value="curDs"
          :options="dsOptions"
          :disabled="!dsList.length"
          placeholder="请选择数据源"
          empty-text="（无已授权数据源）"
          style="width: 250px; flex: none"
          @update:model-value="pickDs"
        />
        <span style="color: var(--text-3); font-size: 12px">库</span>
        <!-- 库固定为该数据源的默认库：服务端 /query/run 只收 dsId，没有「切库」参数。
             原来用一个能点但点了毫无效果的 <select> 是假控件，这里明确置灰并说明原因。 -->
        <NiceSelect
          :model-value="curDsMeta?.db || ''"
          :options="dbOptions"
          :disabled="true"
          placeholder="—"
          style="width: 170px; flex: none"
          title="查询固定在该数据源的默认库执行（服务端按 dsId 代执行，不支持切库）"
        />
        <div class="divider"></div>
        <button class="btn btn-primary btn-sm" :disabled="running || !dsList.length" @click="runSQL()">▶ 执行</button>
        <button class="btn btn-sm" :disabled="running" title="Ctrl+Shift+Enter：执行编辑器全文" @click="runSQL('all')">
          执行全文
        </button>
        <button class="btn btn-sm" @click="formatSQL">格式化</button>
        <!--
          「■ 停止」原来是个假按钮（点一下只弹「已中断（演示）」）。
          真中断需要服务端取消正在执行的语句（见 doc/sql工作台优化建议.md §7），
          留着它会让人以为查询真的能被停下 —— 直接摘掉，执行中状态由 ▶ 执行 置灰体现。
        -->
        <button class="btn btn-sm" :disabled="!dsList.length" @click="doExport">导出</button>
        <div class="divider"></div>
        <span style="color: var(--text-3); font-size: 12px">上限</span>
        <NiceSelect
          :model-value="execOpts.maxRows"
          :options="maxRowsOptions"
          style="width: 118px; flex: none"
          title="单次查询最多返回多少行（超出会被服务端截断）"
          @update:model-value="onMaxRowsChange"
        />
        <NiceSelect
          :model-value="execOpts.timeoutSec"
          :options="timeoutOptions"
          style="width: 108px; flex: none"
          title="单次查询的服务端超时时间"
          @update:model-value="onTimeoutChange"
        />
        <div class="spacer"></div>
        <div class="run-tip" title="Ctrl+Enter 执行光标所在语句 · Ctrl+Shift+Enter 执行全文 · F5 执行选中或全文">
          <span class="kbd">Ctrl</span>+<span class="kbd">Enter</span>当前语句
          <span v-if="hasSelection" style="color: #9fc0ff">· 有选区</span>
          <template v-if="cursorPos.line">· {{ cursorPos.line }}:{{ cursorPos.col }}</template>
        </div>
      </div>

      <!-- 编辑器 -->
      <div
        ref="editorPaneRef"
        class="editor"
        :style="editorPaneStyle"
        @dragenter.capture="onEditorDragEnter"
        @dragover.capture="onEditorDragOver"
        @dragleave.capture="onEditorDragLeave"
        @drop.capture="onEditorDrop"
      >
        <div class="ed-tabs">
          <!-- 标签页多了要能横向滚动，否则新开的表会被挤出可视区 -->
          <div class="ed-tabs-scroll">
            <div
              v-for="t in tabs"
              :key="t.id"
              class="ed-tab"
              :class="{ on: t.id === activeTabId, tbl: !!t.tableName }"
              :title="tabTitle(t)"
              @click="activeTabId = t.id"
              @mousedown="onTabMouseDown($event, t.id)"
              @contextmenu.prevent="openTabMenu($event, t.id)"
            >
              <!-- 表标签页加个小图标，和手写查询区分开 -->
              <span v-if="t.tableName" class="tbl-ic" aria-hidden="true">▤</span>
              <span class="t-name">{{ t.title }}</span>
              <!-- 脏标记：编辑后出现，保存 / 载入后消失 -->
              <span v-if="isDirty(t)" class="dirty-dot" title="有未保存到文件的修改">●</span>
              <!-- 每个标签页绑定的库都印在标签上：切回来时一眼知道这条 SQL 连的是哪个库 -->
              <span class="t-ds" :class="'dot-' + (tabDs(t)?.tier || 'none')">{{ tabDsLabel(t) }}</span>
              <span v-if="tabs.length > 1" class="x" title="关闭" @click.stop="closeTab(t.id)">✕</span>
            </div>
          </div>
          <div class="ed-tab add" title="新建查询标签页" @click="addTab">＋</div>
          <!-- 文件操作：与 SSMS 的 Open / Save / Save As 对齐；不放进顶栏是因为
               顶栏已有执行 / 导出 / 上限等控件，再多会把运行提示挤掉 -->
          <div class="ed-file-acts">
            <button
              type="button"
              class="ed-fact"
              :disabled="importingSql"
              title="打开本地 .sql / .txt 文件（Ctrl+O）；也可以直接把文件拖进编辑区"
              @click="openSqlFilesFromDisk"
            >
              打开
            </button>
            <button
              type="button"
              class="ed-fact"
              :class="{ dirty: isDirty(activeTab) }"
              :disabled="savingTab"
              title="保存到关联文件（Ctrl+S）；未关联文件时弹出另存为"
              @click="saveActiveTab()"
            >
              保存
            </button>
            <button
              type="button"
              class="ed-fact"
              :disabled="savingTab"
              title="另存为…（Ctrl+Shift+S），保存后标签关联新文件"
              @click="saveActiveTab({ saveAs: true })"
            >
              另存为
            </button>
          </div>
        </div>

        <SqlEditor
          ref="editorRef"
          v-model="sqlText"
          :dialect="editorDialect"
          :tables="editorTables"
          :columns="hintColumns"
          @run="runSQL"
          @tables-detected="onTablesDetected"
          @selection-change="onSelectionChange"
          @cursor-change="onCursorChange"
        />

        <!-- 拖拽遮罩：只提示，不挡事件（pointer-events:none） -->
        <div v-if="dragActive" class="ed-drop-mask">
          <div class="ed-drop-box">
            松开导入 SQL 文件
            <span>.sql / .txt · 可多选</span>
          </div>
        </div>

        <div class="stmt-bar">
          <span>语句识别：</span>
          <span v-if="!stmts.length" class="lit">（空）</span>
          <span v-for="(s, i) in stmts" :key="i" class="lit">
            <span :class="s.readonly ? 'ok' : 'bad'">{{ s.readonly ? '只读' : '变更' }}</span>
            {{ s.type }}
          </span>
          <!--
            这里不再显示「综合等级 L1/L2/L3」：
            那个是客户端 core/assess.ts 的演示级估算（正则 + 硬编码表行数算命），
            与提单时服务端真正判定的等级会打架（弹窗说 L3 需 2 人、提单只要求 1 人）。
            等级与审批人数只在真正预检时由服务端给出 —— 宁可不显示，也不显示错的。
          -->
          <span v-if="hasSelection" class="lit sel-flag" title="F5 / Ctrl+Enter 只执行选中的这部分">
            已选中 · 仅执行选中 {{ stmts.length }} 条
          </span>
          <span style="margin-left: auto" class="ok">仅语句类型识别 · 等级与审批人数以服务端预检为准</span>
          <div class="demo-btns">
            <button @click="loadDemo('select')">示例：查询</button>
            <button @click="loadDemo('update')">示例：变更</button>
            <button @click="loadDemo('single')">示例：单行变更</button>
            <button @click="loadDemo('pseudo')">示例：伪 WHERE</button>
            <button @click="loadDemo('danger')">示例：高危 DELETE</button>
          </div>
        </div>
      </div>

      <!-- 拖动分隔条：上下拉分配编辑区 / 结果区高度，双击恢复默认 -->
      <div
        class="wb-splitter"
        :class="{ dragging: splitDragging }"
        role="separator"
        aria-orientation="horizontal"
        title="上下拖动调整编辑区 / 结果区高度 · 双击恢复默认"
        @pointerdown="onSplitterDown"
        @dblclick="resetSplit"
      >
        <span class="grip"></span>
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
          <!--
            筛选条常驻在 tabs 同一行、紧贴页签靠左。
            原来要先点「筛选」按钮才展开，藏起来等于每次多点一下；
            而结果页的宽度本来有富余，放在这一行既省一整行高度，也不用记「筛选藏在哪」。
          -->
          <div
            v-if="resTab === 'result' && cols.length"
            class="res-filter"
            title="多列筛选为「且」关系；空值与 NULL 视为同一类"
          >
            <select v-model.number="filterCol" title="按哪一列筛选">
              <option v-for="(c, j) in cols" :key="c" :value="j">{{ c }}</option>
            </select>
            <select v-model="filterMode" title="匹配方式">
              <option v-for="m in FILTER_MODES" :key="m.v" :value="m.v">{{ m.t }}</option>
            </select>
            <input
              v-if="filterNeedsValue"
              v-model="filterValue"
              class="res-filter-input"
              :placeholder="filterMode === 'contains' ? '包含…（不区分大小写）' : '精确值'"
              @keydown.enter.prevent="addFilter"
            />
            <!-- 类名必须写 btn-sm：写成 btn sm 不是有效类，会按默认 .btn 的大尺寸渲染 -->
            <button class="btn btn-sm res-filter-add" type="button" title="添加筛选条件" @click="addFilter">
              添加
            </button>
          </div>
          <span class="res-spacer"></span>
          <!-- 结果集工具条：只对「结果」页有意义 -->
          <template v-if="resTab === 'result' && cols.length">
            <button
              class="res-tool"
              type="button"
              :class="{ on: denseRows }"
              :title="denseRows ? '切换为舒适行高' : '切换为紧凑行高（一屏多看几行）'"
              @click="denseRows = !denseRows"
            >
              {{ denseRows ? '紧凑' : '舒适' }}
            </button>
            <button
              v-if="sortState || colFilters.length || Object.keys(colWidths).length"
              class="res-tool"
              type="button"
              title="清除排序 / 筛选 / 列宽，恢复原始视图"
              @click="resetViewState"
            >
              还原
            </button>
          </template>
        </div>

        <!-- 生效中的筛选条件（收起面板时也能看见、能移除） -->
        <div v-if="resTab === 'result' && colFilters.length" class="res-chips">
          <span v-for="f in colFilters" :key="f.col" class="res-chip">
            {{ filterLabel(f) }}
            <b title="移除" @click="removeFilter(f.col)">×</b>
          </span>
          <a class="res-chip-clear" @click="clearFilters">清空筛选</a>
          <span class="res-chip-tip">显示 {{ viewRows.length }} / {{ rows.length }} 行</span>
        </div>

        <div class="res-body">
          <!-- 结果 -->
          <template v-if="resTab === 'result'">
            <!-- 有列头就渲染表格：0 行时保留列头，一眼能看出「查了，只是没数据」 -->
            <table v-if="cols.length" class="grid" :class="{ dense: denseRows }">
              <thead>
                <tr>
                  <th class="rowno">#</th>
                  <th
                    v-for="(c, j) in cols"
                    :key="c"
                    :class="{ sorted: sortState?.col === j }"
                    :style="
                      colWidth(j)
                        ? { width: colWidth(j) + 'px', minWidth: colWidth(j) + 'px', maxWidth: colWidth(j) + 'px' }
                        : undefined
                    "
                    :title="`${c} · 点击排序（升序 / 降序 / 取消）`"
                    @click="toggleSort(j)"
                  >
                    <span class="th-txt">{{ c }}</span>
                    <span v-if="sortIcon(j)" class="th-sort">{{ sortIcon(j) }}</span>
                    <!-- 列宽拖拽把手：鼠标事件 stop 掉，否则拖拽结束会顺带触发一次排序 -->
                    <span
                      class="col-resizer"
                      title="拖动调整列宽 · 双击恢复自适应"
                      @mousedown="startColResize($event, j)"
                      @click.stop
                      @dblclick.stop="resetColWidth(j)"
                    ></span>
                  </th>
                  <!-- 填充列：只用来吸收富余宽度，让网格线铺满面板 -->
                  <th class="filler"></th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(r, i) in viewRows" :key="i">
                  <td class="rowno" @contextmenu.prevent="openCtxMenu($event, i, 0)">{{ i + 1 }}</td>
                  <td
                    v-for="(v, j) in r"
                    :key="j"
                    :class="{
                      num: typeof v === 'number',
                      'is-null': isNullCell(v),
                      copied: copiedCell === `${i}:${j}`,
                    }"
                    :style="
                      colWidth(j)
                        ? { width: colWidth(j) + 'px', minWidth: colWidth(j) + 'px', maxWidth: colWidth(j) + 'px' }
                        : undefined
                    "
                    :title="isNullCell(v) ? 'NULL · 单击复制 · 右键更多' : `${String(v)} · 单击复制 · 右键更多`"
                    @click="onCellClick(v, i, j)"
                    @contextmenu.prevent="openCtxMenu($event, i, j)"
                  >
                    <!-- 内层块才是截断主体：td 的 max-width 在 auto 表格布局下不生效 -->
                    <span class="cell" :style="colWidth(j) ? { maxWidth: colWidth(j)! - 20 + 'px' } : undefined">{{
                      cellText(v)
                    }}</span>
                  </td>
                  <td class="filler"></td>
                </tr>
              </tbody>
            </table>
            <!-- 筛掉了全部行：不能复用「0 行」文案，否则用户以为是查询没数据 -->
            <div
              v-if="runState === 'ok' && rows.length && !viewRows.length"
              class="loading-cell"
            >
              当前筛选条件下没有匹配行（原结果 {{ rows.length }} 行）
              <a class="res-chip-clear" style="margin-left: 8px" @click="clearFilters">清空筛选</a>
            </div>
            <div v-else-if="runState === 'ok' && !rows.length" class="loading-cell">
              查询成功 · 0 行 —— 语句已执行，没有符合条件的数据
            </div>
            <div v-else-if="runState === 'fail'" class="loading-cell" style="color: var(--red)">
              执行失败 · 详情见「消息」页签
            </div>
            <div v-else-if="runState === 'idle'" class="loading-cell">
              尚未执行查询 · 输入只读语句后按 Ctrl+Enter
            </div>
          </template>

          <!-- 消息 -->
          <template v-else-if="resTab === 'msg'">
            <div class="msg-log">
              <div v-if="!msgs.length" style="color: var(--text-3)">
                暂无消息 · 截断预警、成本熔断、执行失败等提示会出现在这里
              </div>
              <div v-for="(m, i) in msgs" :key="i">{{ m }}</div>
            </div>
          </template>

          <!-- 历史 -->
          <template v-else>
            <table class="table">
              <thead>
                <tr>
                  <th style="min-width: 140px">时间</th>
                  <th style="min-width: 130px">数据源</th>
                  <th>SQL</th>
                  <th style="min-width: 80px">耗时</th>
                  <th style="min-width: 60px">行数</th>
                  <th style="min-width: 80px">标记</th>
                  <th style="min-width: 70px">操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(h, i) in history" :key="i">
                  <td class="num nowrap">{{ h.eventTime }}</td>
                  <td class="nowrap">
                    {{ h.dsName || '—' }}
                    <DsTierBadge :tier="h.dsTier" short style="margin-left: 6px" />
                  </td>
                  <td class="wrap" style="font: 11.5px var(--mono)">{{ h.sqlText }}</td>
                  <td class="num nowrap">{{ h.durationMs != null ? h.durationMs + ' ms' : '—' }}</td>
                  <td class="num nowrap">{{ h.rowCount ?? '—' }}</td>
                  <td class="nowrap">
                    <span v-if="h.isTimeout" class="badge b-red">超时</span>
                    <span v-else-if="h.isSlow" class="badge b-amber">慢查询</span>
                    <span v-else style="color: var(--text-3)">—</span>
                  </td>
                  <td class="nowrap">
                    <button class="btn btn-sm" type="button" title="把这条 SQL 载入新标签页" @click="loadHistoryToTab(h)">
                      载入
                    </button>
                  </td>
                </tr>
                <tr v-if="!history.length">
                  <td colspan="7" class="loading-cell">暂无查询记录</td>
                </tr>
              </tbody>
            </table>
          </template>
        </div>

        <div class="res-status">
          <span class="dot"></span>{{ statusText }}
          <!-- 草稿态：告诉用户「未提交的语句已存在本机」，刷新 / 重启后可继续编辑 -->
          <span
            v-if="draftSavedAt"
            class="draft-pill"
            :title="`未提交审核的语句已保存在本机（不上传服务端），刷新 / 重启后可继续编辑。最近保存：${draftTimeText}；右键任意标签页可清除本机草稿`"
          >
            草稿已保存 {{ draftTimeText }}
          </span>
        </div>
      </div>
    </div>

    <!--
      单元格右键菜单：Teleport 到 body。
      .wb-result 带 overflow:hidden，留在里面会被裁掉一半。
    -->
    <Teleport to="body">
      <div
        v-if="ctxMenu.show"
        class="ctx-menu"
        :style="{ left: ctxMenu.x + 'px', top: ctxMenu.y + 'px' }"
        @click.stop
        @contextmenu.prevent
      >
        <div class="ctx-hd">{{ cols[ctxMenu.col] }} · 第 {{ ctxMenu.row + 1 }} 行</div>
        <div class="ctx-item" @click="ctxCopy('cell')">复制单元格</div>
        <div class="ctx-item" @click="ctxCopy('row')">复制整行（TSV）</div>
        <div class="ctx-item" @click="ctxCopy('col')">复制整列</div>
        <div class="ctx-sep"></div>
        <div class="ctx-item" @click="ctxCopy('inList')">复制为 IN 列表</div>
        <div class="ctx-item" @click="ctxCopy('insert')">复制为 INSERT 语句</div>
        <div class="ctx-item" @click="ctxCopy('names')">复制全部列名</div>
      </div>
    </Teleport>

    <!--
      拖动预览线：拖动期间只移动这两条线（纯 transform，走合成器），
      松手才真正改宽度。见 onVSplitterDown 的注释说明为什么不能用实时改宽。
      Teleport 到 body：用 position:fixed + 视口坐标，不受任何祖先 overflow/定位影响。
    -->
    <Teleport to="body">
      <div ref="vsplitGhostRef" class="wb-ghost v" style="display: none">
        <span class="wb-ghost-w"></span>
      </div>
      <div ref="splitGhostRef" class="wb-ghost h" style="display: none">
        <span class="wb-ghost-w"></span>
      </div>
    </Teleport>

    <!-- 表右键菜单 -->
    <Teleport to="body">
      <div
        v-if="treeMenu.show && treeMenu.table"
        class="ctx-menu"
        :style="{ left: treeMenu.x + 'px', top: treeMenu.y + 'px' }"
        @click.stop
        @contextmenu.prevent
      >
        <div class="ctx-hd">{{ treeMenu.table.table }}（{{ treeMenu.table.columnCount }} 列）</div>
        <div class="ctx-item" @click="treeMenuAction('select')">查询前 100 行</div>
        <div class="ctx-item" @click="treeMenuAction('schema')">查看表结构</div>
        <div class="ctx-sep"></div>
        <div class="ctx-item" @click="treeMenuAction('insert')">生成 INSERT 模板</div>
        <div class="ctx-item" @click="treeMenuAction('update')">生成 UPDATE 模板</div>
        <div class="ctx-sep"></div>
        <div class="ctx-item" @click="treeMenuAction('copyName')">复制表名</div>
        <div class="ctx-item" @click="treeMenuAction('copyQualified')">复制全名（{{ qualifiedName(treeMenu.table) }}）</div>
        <div class="ctx-sep"></div>
        <div class="ctx-item" @click="treeMenuAction('fav')">
          {{ isFav(treeMenu.table) ? '取消收藏' : '收藏并置顶' }}
        </div>
        <div class="ctx-item" @click="treeMenuAction('refreshTables')">刷新本库表清单</div>
      </div>
    </Teleport>

    <!-- 标签页右键菜单 -->
    <Teleport to="body">
      <div
        v-if="tabMenu.show"
        class="ctx-menu"
        :style="{ left: tabMenu.x + 'px', top: tabMenu.y + 'px' }"
        @click.stop
        @contextmenu.prevent
      >
        <div class="ctx-item" @click="startRename(tabMenu.id)">重命名标签页</div>
        <div class="ctx-item" @click="(closeTab(tabMenu.id), closeTabMenu())">关闭</div>
        <div class="ctx-sep"></div>
        <div class="ctx-item" @click="closeOtherTabs(tabMenu.id)">关闭其他标签页</div>
        <div class="ctx-item" @click="closeAllTabs">关闭全部标签页</div>
        <div class="ctx-sep"></div>
        <!-- 语句可能含库表等敏感信息：给「不想留在本机」留一个出口 -->
        <div class="ctx-item" @click="clearDraft">清除本机草稿（不清空编辑器）</div>
      </div>
    </Teleport>

    <!-- 重命名弹窗 -->
    <AppModal :show="renameShow" title="重命名标签页" @close="renameShow = false">
      <div style="display: flex; flex-direction: column; gap: 8px">
        <input
          v-model="renameText"
          class="rename-input"
          maxlength="40"
          placeholder="标签页名称"
          @keydown.enter.prevent="applyRename"
        />
        <div style="font-size: 12px; color: var(--text-3)">
          只改显示名，不影响 SQL 内容；给同一张表的多个查询起个名字会更好找。
        </div>
      </div>
      <template #footer>
        <button class="btn btn-sm" type="button" @click="renameShow = false">取消</button>
        <button class="btn btn-primary btn-sm" type="button" :disabled="!renameText.trim()" @click="applyRename">
          确定
        </button>
      </template>
    </AppModal>

    <!-- ============ 变更拦截弹窗（判定全部来自服务端 /tickets/assess） ============ -->
    <AppModal :show="blockShow" wide title="⚠ 已拦截：包含变更语句" title-color="var(--red)" @close="blockShow = false">
      <div>
        当前数据源 <b>{{ curDs }}</b>
        <DsTierBadge :tier="curTier" short style="margin-left: 4px" />
        （{{ curDsMeta?.tierName }}）为 <b>{{ curTier }}</b> 级，
        变更语句不允许在客户端直连执行 —— 请提交工单，审核通过后由你点击执行。
      </div>
      <div style="font-size: 12px; color: var(--text-3)">
        提示：<b>L1 开发测试库</b>的普通变更可走免审批直通，但<b>仍会建单留痕</b>；
        UPDATE/DELETE 无 WHERE、恒真谓词、DDL 在 L1 同样需要审批。
      </div>

      <!-- 服务端预检中 -->
      <div v-if="srvAssessLoading" class="loading-cell">
        <span class="spinner"></span>正在请求服务端预检…
      </div>
      <div v-else-if="srvAssessError" class="loading-cell" style="color: var(--red)">
        服务端预检失败：{{ srvAssessError }}
      </div>

      <template v-else-if="srvAssess">
        <!-- 逐条语句（服务端解析结果） -->
        <div class="block-list">
          <div v-for="s in srvAssess.stmts" :key="s.seqNo" class="li">
            <span class="badge" :class="'b-' + srvClass(s.stmtClass).c">{{ srvClass(s.stmtClass).t }}</span>
            <span style="font-weight: 600">{{ s.statementType }}</span>
            <!-- 表级敏感等级：与库分级两套体系，命中时会抬高审批要求 -->
            <SecLevelBadge :level="s.securityLevel" />
            <!-- 这里把换行压成单行以免堆高列表，完整原文点右侧按钮看 -->
            <code>{{ s.sqlText.replace(/\s+/g, ' ') }}</code>
            <SqlBlock
              :sql="s.sqlText"
              :preview="false"
              label="完整 SQL"
              :title="`完整 SQL · 第 ${s.seqNo} 条`"
              :meta="`${s.statementType} · ${srvClass(s.stmtClass).t}`"
              style="flex: none"
            />
          </div>
        </div>

        <!-- 整单结论 -->
        <div class="blast" :class="srvAssess.stmtClass === 'HIGH_RISK' ? 'L1' : 'L2'">
          <div class="bh">服务端判定结论</div>
          <div class="bm">
            <span class="badge" :class="'b-' + srvClass(srvAssess.stmtClass).c">
              {{ srvClass(srvAssess.stmtClass).t }}
            </span>
            <span class="num">
              {{ srvAssess.stmtCount }} 条语句 · {{ srvAssess.writeCount }} 条变更
              <template v-if="srvAssess.isFullTable"> · 全表变更</template>
            </span>
          </div>
          <div class="bw">
            审批要求：<b>{{ srvApprovalText }}</b>
          </div>
          <div v-if="srvAssess.securityLevel" class="bw">
            涉敏感表：<SecLevelBadge :level="srvAssess.securityLevel" full />
            <span style="margin-left: 6px; color: var(--text-3); font-size: 11.5px">审批要求按表级就严</span>
          </div>
          <div v-if="!srvAssess.isFullTable && srvAssess.stmts[0]?.targetTable" class="bw">
            影响对象：<b>{{ srvAssess.stmts[0].targetTable }}</b>
            <template v-if="srvAssess.stmts[0].whereNotApplicable">（INSERT 无需 WHERE）</template>
            <template v-else-if="srvAssess.stmts[0].hasWhere">
              （带 WHERE 条件<template v-if="srvAssess.stmts[0].isTautology">，但谓词恒真</template>）
            </template>
            <template v-else>（无 WHERE 条件）</template>
          </div>
          <div class="bw" style="color: var(--text-3)">
            预估影响行数：{{ srvAssess.estAffectedRows != null
              ? srvAssess.estAffectedRows.toLocaleString() + ' 行'
              : '服务端本期不做 EXPLAIN 预估（依赖目标库连通性），以实际执行为准' }}
          </div>
        </div>

        <!-- 命中的危险规则 -->
        <template v-if="srvAssess.dangerRuleCodes.length">
          <div
            v-for="code in srvAssess.dangerRuleCodes"
            :key="code"
            class="risk-line"
            :class="code === 'R7' ? 'risk-HIGH' : code === 'R1' || code === 'R2' || code === 'R5' ? 'risk-HIGH' : 'risk-MID'"
          >
            <b style="flex: none">{{ code }}</b><span>{{ RULE_LABEL[code] || code }}</span>
          </div>
        </template>
        <div v-else class="risk-line risk-LOW">
          <b style="flex: none">—</b><span>未命中任何危险规则</span>
        </div>

        <!-- 审批要求（放行名单已由服务端整体关闭，所有变更语句一律走审批） -->
        <div class="hit-strip" :class="srvAssess.whitelistHit ? 'hit' : 'miss'">
          <span class="ic">{{ srvAssess.whitelistHit ? '✓' : '○' }}</span>
          <div v-if="srvAssess.whitelistHit">
            <b>已命中语句放行名单</b> → 提交后免人工审批（仍建单并留审计）
          </div>
          <div v-else>
            <b>所有变更语句均需审批</b>（放行名单已关闭），{{ srvApprovalText }}
          </div>
        </div>
      </template>

      <div class="guard-tip">
        双层防御：客户端拦截仅为体验层；即使被绕过，服务端只读账号在数据库层也将直接拒绝写入（解析失败按变更处理）。
      </div>

      <template #footer>
        <button class="btn" @click="blockShow = false">返回修改</button>
        <button class="btn" @click="blockToGrant">申请此范围权限</button>
        <button
          class="btn btn-primary"
          :disabled="srvAssessLoading || srvUnparsable"
          :title="srvUnparsable ? 'SQL 无法解析，请先补全语句' : ''"
          @click="blockToTicket"
        >
          转为工单，提交审核 →
        </button>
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

    <!--
      ============ 查询被拦截 → 去提工单（V1.3 上下文继承） ============
      服务端在 42202 / 42203 的 data 里给了 dsId / tableName / secLevel，
      点「去提工单」就把库与这段 SQL 带到建单页，不用再手动选一遍。
    -->
    <AppModal
      :show="!!blockedCtx"
      title="查询被拦截"
      title-color="var(--amber)"
      @close="blockedCtx = null"
    >
      <div class="scope-box">
        <div class="t">{{ blockedText.title }}</div>
        <div>{{ blockedText.desc }}</div>
        <div v-if="blockedCtx" style="margin-top: 8px; font-size: 12px; color: var(--text-2)">
          <template v-if="blockedCtx.dsName">
            目标数据源：<b>{{ blockedCtx.dsName }}</b>
            <span v-if="blockedCtx.dbName"> · 库 {{ blockedCtx.dbName }}</span>
          </template>
          <template v-if="blockedCtx.tableName">
            <br />涉及表：<code>{{ blockedCtx.tableName }}</code>
            <template v-if="blockedCtx.secLevel">
              　· 表级 <b>{{ blockedCtx.secLevel }}</b>（审批要求按表级就高）
            </template>
          </template>
        </div>
      </div>
      <div class="risk-line risk-MID" style="margin-top: 10px">
        <b style="flex: none">说明</b>
        <span>
          「去提工单」会把当前这段 SQL 与数据源一起带过去，你只需补标题与变更原因；
          审核通过后由你点击执行。
        </span>
      </div>
      <template #footer>
        <button class="btn" @click="blockedCtx = null">留在这里改 SQL</button>
        <button class="btn btn-primary" @click="goTicketFromBlock">去提工单</button>
      </template>
    </AppModal>
  </section>
</template>
