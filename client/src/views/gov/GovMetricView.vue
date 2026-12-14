<script setup lang="ts">
/**
 * GovMetricView · 指标口径台账（V15，口径审计 / 数据治理）
 *
 * 契约见 `server/api/06-ops-gov.md` §2。要点：
 *  - 台账是口径的**单一可信源**：增删改同事务写审计（字段级前后值），
 *    事务提交后异步推送 OpenMetadata，失败**不回滚**台账；
 *  - 「同步状态」列：未同步(0) → 上传中(2) → 已同步(1) / 失败(3，可重试)；
 *  - OM 未配置时推送静默跳过，状态恒「未同步」，台账功能完整可用；
 *  - 枚举字段（聚合 / 单位 / 周期）字面值必须与 OM entity 一致，只给下拉不给自由输入。
 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import AppModal from '@/components/AppModal.vue'
import DsSelect from '@/components/DsSelect.vue'
import GovLedgerTabs from '@/components/GovLedgerTabs.vue'
import MultiSelect, { type MultiSelectOption } from '@/components/MultiSelect.vue'
import NiceSelect, { type NiceOption } from '@/components/NiceSelect.vue'
import Pager from '@/components/Pager.vue'
import dsApi, { type DsView } from '@/api/ds'
import govApi, {
  AGG_TYPE_OPTIONS,
  METRIC_STATUS,
  METRIC_TYPE_OPTIONS,
  OM_SYNC_STATUS,
  UNIT_OPTIONS,
  UPDATE_CYCLE_OPTIONS,
  metricTypeText,
  unitText,
  type GovMetric,
  type GovMetricAuditorOption,
} from '@/api/gov'
import { pyOf } from '@/core/pinyin'
import { toast } from '@/composables/useToast'

const router = useRouter()

/* ---------------- 检索条件 ---------------- */
const fDomain = ref('')
const fOwner = ref('')
const fStatus = ref('')
const fKeyword = ref('')

const statusFilterOptions = computed<NiceOption[]>(() => [
  { value: '', label: '全部状态' },
  ...Object.entries(METRIC_STATUS).map(([k, v]) => ({ value: k, label: v.t })),
])

/* ---------------- 列表 ---------------- */
const rows = ref<GovMetric[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / size.value)))

/** silent=true 时不显示加载态（同步状态轮询用） */
async function load(silent = false) {
  if (!silent) loading.value = true
  try {
    const r = await govApi.list({
      domain: fDomain.value.trim() || undefined,
      owner: fOwner.value.trim() || undefined,
      status: fStatus.value || undefined,
      keyword: fKeyword.value.trim() || undefined,
      page: page.value,
      size: size.value,
    })
    rows.value = r.records
    total.value = r.total
  } catch (e) {
    if (!silent) {
      rows.value = []
      total.value = 0
    }
    toast(e instanceof Error ? e.message : '指标台账加载失败', 'warn')
  } finally {
    loading.value = false
  }
}

function search() {
  page.value = 1
  stopPolling()
  void load()
}

function reset() {
  fDomain.value = ''
  fOwner.value = ''
  fStatus.value = ''
  fKeyword.value = ''
  page.value = 1
  void load()
}

function goPage(delta: number) {
  const next = page.value + delta
  if (next < 1 || next > pageCount.value) return
  page.value = next
  void load()
}

function onSizeChange(n: number) {
  size.value = n
  page.value = 1
  void load()
}

/* ---------------- 同步状态轮询 ---------------- */
/**
 * 每次写操作后短轮询：OM 推送是「事务提交后异步」的，
 * 页面需要自己回看「上传中 → 已同步/失败」，否则用户只看到「未同步」。
 * 最大轮询次数有限（OM 未配置时状态不会变，不能无限轮询）。
 */
let pollTimer: number | null = null
let pollLeft = 0

function stopPolling() {
  if (pollTimer != null) {
    window.clearInterval(pollTimer)
    pollTimer = null
  }
}

function startPolling(times = 8) {
  stopPolling()
  pollLeft = times
  pollTimer = window.setInterval(() => {
    pollLeft -= 1
    void load(true)
    const busy = rows.value.some((r) => r.syncedToOm === 2)
    if (pollLeft <= 0 || !busy) stopPolling()
  }, 2500)
}

onBeforeUnmount(stopPolling)

/* ---------------- 数据源（可空） ---------------- */
const dsList = ref<DsView[]>([])
const dsOptions = computed(() => [
  { value: '', label: '不指定（仅登记库表名）' },
  ...dsList.value.map((d) => ({ value: d.id, label: d.dsName, tier: d.tier, sub: d.dbName })),
])

async function loadDs() {
  try {
    dsList.value = await dsApi.listForCurrentUser()
  } catch {
    dsList.value = []
  }
}

onMounted(async () => {
  await loadDs()
  await load()
})

/* ---------------- 新增 / 编辑（V16：一律提交交叉审核） ---------------- */
const formShow = ref(false)
const formBusy = ref(false)
const editingId = ref<number | null>(null)

/* 口径审核人（平台级口径审核池，管理台「审核人配置」维护） */
const auditors = ref<GovMetricAuditorOption[]>([])
const auditorsLoading = ref(false)
const pickedAuditorIds = ref<number[]>([])

const auditorOptions = computed<MultiSelectOption[]>(() =>
  auditors.value.map((a) => {
    const py = pyOf(a.name || a.username)
    return {
      value: a.userId,
      label: a.name || a.username,
      sub: a.username,
      py: `${py.ini} ${py.full}`,
    }
  }),
)

/** MultiSelect 用数组 v-model */
const pickedAuditorPick = computed<(string | number)[]>({
  get: () => pickedAuditorIds.value,
  set: (v) => {
    pickedAuditorIds.value = v.map(Number)
  },
})

async function loadAuditors() {
  if (auditorsLoading.value) return
  auditorsLoading.value = true
  try {
    auditors.value = await govApi.auditors()
  } catch (e) {
    toast(e instanceof Error ? e.message : '口径审核人加载失败', 'warn')
  } finally {
    auditorsLoading.value = false
  }
}

/** 指标英文名：OM Metric.name / FQN 的字符集约束（与服务端 V23 校验同款） */
const OM_NAME_RE = /^[A-Za-z][A-Za-z0-9_]{0,198}$/

function blankForm(): GovMetric {
  return {
    metricName: '',
    omMetricName: '',
    businessAbbr: '',
    metricDesc: '',
    bizDesc: '',
    dsId: null,
    dbName: '',
    tableName: '',
    storageLocation: '',
    metricType: 'atomic',
    aggType: '',
    unit: '',
    customUnit: '',
    updateCycle: '',
    status: 'draft',
    owner: '',
    domain: '',
    scene: '',
    analysisDims: '',
    expression: '',
    filterCondition: '',
    sourceTable: '',
    depFields: '',
    antiCaliber: '',
  }
}

const form = ref<GovMetric>(blankForm())

const metricTypeOptions: NiceOption[] = METRIC_TYPE_OPTIONS.map((o) => ({ value: o.v, label: o.t }))
const statusOptions: NiceOption[] = Object.entries(METRIC_STATUS).map(([k, v]) => ({ value: k, label: v.t }))
const aggOptions: NiceOption[] = [{ value: '', label: '未指定' }, ...AGG_TYPE_OPTIONS.map((v) => ({ value: v, label: v }))]
const unitOptions: NiceOption[] = [{ value: '', label: '未指定' }, ...UNIT_OPTIONS.map((v) => ({ value: v, label: v }))]
const cycleOptions: NiceOption[] = [
  { value: '', label: '未指定' },
  ...UPDATE_CYCLE_OPTIONS.map((v) => ({ value: v, label: v })),
]

function openCreate() {
  editingId.value = null
  form.value = blankForm()
  pickedAuditorIds.value = []
  formShow.value = true
  void loadAuditors()
}

/* 下拉绑定：表单字段允许 null/undefined，组件只接受 string|number|boolean|null */
const formDsId = computed<string | number | null>({
  get: () => form.value.dsId ?? '',
  set: (v) => {
    form.value.dsId = v === '' || v === null ? null : Number(v)
  },
})

function strModel(key: 'aggType' | 'unit' | 'updateCycle') {
  return computed<string | number | boolean | null>({
    get: () => form.value[key] ?? '',
    set: (v) => {
      form.value[key] = v === null || v === undefined ? '' : String(v)
    },
  })
}
const aggModel = strModel('aggType')
const unitModel = strModel('unit')
const cycleModel = strModel('updateCycle')

function openEdit(m: GovMetric) {
  editingId.value = m.id ?? null
  form.value = {
    ...blankForm(),
    ...m,
    // 可空文本统一成 ''，避免 v-model 在 null 上出现「空但又不是空串」的怪状态
    omMetricName: m.omMetricName ?? '',
    businessAbbr: m.businessAbbr ?? '',
    metricDesc: m.metricDesc ?? '',
    bizDesc: m.bizDesc ?? '',
    dbName: m.dbName ?? '',
    tableName: m.tableName ?? '',
    storageLocation: m.storageLocation ?? '',
    aggType: m.aggType ?? '',
    unit: m.unit ?? '',
    customUnit: m.customUnit ?? '',
    updateCycle: m.updateCycle ?? '',
    owner: m.owner ?? '',
    domain: m.domain ?? '',
    scene: m.scene ?? '',
    analysisDims: m.analysisDims ?? '',
    expression: m.expression ?? '',
    filterCondition: m.filterCondition ?? '',
    sourceTable: m.sourceTable ?? '',
    depFields: m.depFields ?? '',
    antiCaliber: m.antiCaliber ?? '',
  }
  pickedAuditorIds.value = []
  formShow.value = true
  void loadAuditors()
}

async function submitForm() {
  const f = form.value
  if (!f.metricName.trim()) return toast('请填写指标名称', 'warn')
  if (f.metricName.trim().length > 200) return toast('指标名称不能超过 200 字', 'warn')
  // V23：英文名选填；一旦填写必须是 OM 可接受的实体名，否则推送阶段才失败
  const omName = f.omMetricName?.trim() || ''
  if (omName && !OM_NAME_RE.test(omName)) {
    return toast('指标英文名需以字母开头，仅含字母/数字/下划线（最长 199 位）', 'warn')
  }
  if (!f.metricType) return toast('请选择指标类型', 'warn')
  if (!f.status) return toast('请选择指标状态', 'warn')
  if (f.unit === 'Other' && !f.customUnit?.trim()) {
    return toast('单位选择 Other 时必须填写自定义单位（如 标识/编号）', 'warn')
  }
  if (!pickedAuditorIds.value.length) {
    return toast('请至少勾选 1 名口径审核人（须在平台级口径审核池中）', 'warn')
  }

  // 只提交可编辑字段：同步组 / id / 时间戳是服务端回写的只读数据，
  // 原样回传既无意义，也会受时间格式影响（服务端已做宽松解析，但仍应保持请求最小化）
  const payload: GovMetric = {
    metricName: f.metricName.trim(),
    omMetricName: omName || null,
    businessAbbr: f.businessAbbr?.trim() || null,
    metricDesc: f.metricDesc?.trim() || null,
    bizDesc: f.bizDesc?.trim() || null,
    dsId: f.dsId === null || f.dsId === undefined || (f.dsId as unknown) === '' ? null : Number(f.dsId),
    dbName: f.dbName?.trim() || null,
    tableName: f.tableName?.trim() || null,
    storageLocation: f.storageLocation?.trim() || null,
    metricType: f.metricType,
    aggType: f.aggType?.trim() || null,
    unit: f.unit?.trim() || null,
    customUnit: f.unit === 'Other' ? f.customUnit?.trim() || null : null,
    updateCycle: f.updateCycle?.trim() || null,
    status: f.status,
    owner: f.owner?.trim() || null,
    domain: f.domain?.trim() || null,
    scene: f.scene?.trim() || null,
    analysisDims: f.analysisDims?.trim() || null,
    expression: f.expression?.trim() || null,
    filterCondition: f.filterCondition?.trim() || null,
    sourceTable: f.sourceTable?.trim() || null,
    depFields: f.depFields?.trim() || null,
    antiCaliber: f.antiCaliber?.trim() || null,
  }

  formBusy.value = true
  try {
    // V16：不直接落库——生成 CALIBER 审核工单，会签通过后由服务端自动落库 + 推 OM
    const t = editingId.value == null
      ? await govApi.applyCreate(payload, pickedAuditorIds.value)
      : await govApi.applyUpdate(editingId.value, payload, pickedAuditorIds.value)
    formShow.value = false
    toast(`已提交口径审核：${t.ticketNo}，等待审核人处理`)
    router.push({ name: 'ticket-detail', params: { no: t.ticketNo } })
  } catch (e) {
    toast(e instanceof Error ? e.message : '提交审核失败', 'warn')
  } finally {
    formBusy.value = false
  }
}

/* ---------------- 删除（V16：同样提交审核） ---------------- */
const delTarget = ref<GovMetric | null>(null)
const delBusy = ref(false)
const delAuditorIds = ref<number[]>([])

const delAuditorPick = computed<(string | number)[]>({
  get: () => delAuditorIds.value,
  set: (v) => {
    delAuditorIds.value = v.map(Number)
  },
})

function openDelete(m: GovMetric) {
  delTarget.value = m
  delAuditorIds.value = []
  void loadAuditors()
}

async function confirmDelete() {
  const m = delTarget.value
  if (!m?.id) return
  if (!delAuditorIds.value.length) {
    return toast('请至少勾选 1 名口径审核人（须在平台级口径审核池中）', 'warn')
  }
  delBusy.value = true
  try {
    const t = await govApi.applyDelete(m.id, delAuditorIds.value)
    delTarget.value = null
    toast(`已提交删除审核：${t.ticketNo}，通过后自动删除`)
    router.push({ name: 'ticket-detail', params: { no: t.ticketNo } })
  } catch (e) {
    toast(e instanceof Error ? e.message : '提交删除审核失败', 'warn')
  } finally {
    delBusy.value = false
  }
}

/* ---------------- 手动重推 ---------------- */
const resyncing = ref<number | null>(null)

async function doResync(m: GovMetric) {
  if (!m.id) return
  resyncing.value = m.id
  try {
    await govApi.resync(m.id)
    toast(`已重新推送到 OpenMetadata：${m.metricName}`)
    await load()
    startPolling()
  } catch (e) {
    toast(e instanceof Error ? e.message : '重推失败', 'warn')
  } finally {
    resyncing.value = null
  }
}

/* ---------------- 展示辅助 ---------------- */
const statusOf = (s?: string | null) => (s && METRIC_STATUS[s]) || { t: s || '—', c: 'gray' }
const syncOf = (n?: number | null) => OM_SYNC_STATUS[n ?? 0] || { t: '—', c: 'gray' }
</script>

<template>
  <section id="pg-gov-metrics" class="page on">
    <div class="page-head">
      <h2>指标口径台账</h2>
      <span class="desc">口径单一可信源 · 增删改一律交叉审核（平台级口径审核池）· 通过后自动落库并异步同步 OpenMetadata</span>
      <div class="spacer"></div>
      <button class="btn btn-primary" @click="openCreate">＋ 新增指标</button>
    </div>

    <GovLedgerTabs />

    <div class="filters">
      <input v-model="fDomain" class="input" style="width: 130px" placeholder="域" @keyup.enter="search" />
      <input v-model="fOwner" class="input" style="width: 130px" placeholder="责任人" @keyup.enter="search" />
      <NiceSelect
        v-model="fStatus"
        :options="statusFilterOptions"
        placeholder="全部状态"
        style="width: 120px; flex: none"
        @change="search"
      />
      <input v-model="fKeyword" class="input" placeholder="搜索名称 / 缩写 / 描述" @keyup.enter="search" />
      <button class="btn btn-sm btn-primary" :disabled="loading" @click="search">查询</button>
      <button class="btn btn-sm" @click="reset">重置</button>
      <span v-if="loading" style="color: var(--text-2); font-size: 12px">加载中…</span>
    </div>

    <div class="list-card">
      <div class="list-scroll">
        <table class="table">
          <thead>
            <tr>
              <th>指标名称</th>
              <th>类型</th>
              <th>聚合 · 单位 · 周期</th>
              <th>来源（库.表）</th>
              <th>责任人 / 域</th>
              <th>状态</th>
              <th>同步状态</th>
              <th>更新时间</th>
              <th style="width: 130px">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="m in rows" :key="m.id ?? m.metricName" class="clickable" @click="openEdit(m)">
              <td class="wrap">
                <div style="font-weight: 600">{{ m.metricName }}</div>
                <div v-if="m.omMetricName" style="font-size: 11.5px; color: var(--text-3)">
                  <code>{{ m.omMetricName }}</code>
                </div>
                <div v-if="m.businessAbbr" style="font-size: 11.5px; color: var(--text-3)">
                  {{ m.businessAbbr }}
                </div>
              </td>
              <td class="nowrap">
                <span class="badge" :class="m.metricType === 'atomic' ? 'b-blue' : m.metricType === 'derived' ? 'b-purple' : 'b-amber'">
                  {{ metricTypeText(m.metricType) }}
                </span>
              </td>
              <td class="wrap" style="font-size: 12px">
                {{ m.aggType || '—' }} · {{ unitText(m) }} · {{ m.updateCycle || '—' }}
              </td>
              <td class="wrap" style="font-size: 12px">
                <template v-if="m.dbName || m.tableName">
                  <code>{{ m.dbName || '—' }}.{{ m.tableName || '—' }}</code>
                  <span v-if="m.dsId" class="badge b-gray" style="margin-left: 4px">ds#{{ m.dsId }}</span>
                </template>
                <span v-else style="color: var(--text-3)">—</span>
              </td>
              <td class="nowrap">
                <div>{{ m.owner || '—' }}</div>
                <div v-if="m.domain" style="font-size: 11.5px; color: var(--text-3)">{{ m.domain }}</div>
              </td>
              <td>
                <span class="badge" :class="'b-' + statusOf(m.status).c">{{ statusOf(m.status).t }}</span>
              </td>
              <td class="nowrap">
                <span class="badge" :class="'b-' + syncOf(m.syncedToOm).c" :title="m.lastError || ''">
                  {{ syncOf(m.syncedToOm).t }}
                </span>
                <!--
                  「重推」只对 active 且 未同步(0)/失败(3) 显示：
                  draft 不推 OM；deprecated 行恒「未同步」+ lastError「已废弃，OM 侧已下线」是预期状态。
                -->
                <button
                  v-if="m.status === 'active' && (m.syncedToOm === 0 || m.syncedToOm === 3)"
                  class="btn btn-sm"
                  style="margin-left: 6px"
                  :disabled="resyncing === m.id"
                  @click.stop="doResync(m)"
                >
                  {{ resyncing === m.id ? '推送中…' : '重推' }}
                </button>
              </td>
              <td class="num nowrap">{{ m.updatedAt || '—' }}</td>
              <td class="nowrap" @click.stop>
                <button class="btn btn-sm" @click="openEdit(m)">编辑</button>
                <button class="btn btn-sm btn-danger" style="margin-left: 6px" @click="openDelete(m)">删除</button>
              </td>
            </tr>
            <tr v-if="!rows.length && !loading">
              <td colspan="9" class="loading-cell">暂无指标口径记录，点击右上「＋ 新增指标」开始登记</td>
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
        <span>共 {{ total }} 条 · 变更留痕可在「审计日志 → 变更与授权」查看</span>
      </Pager>
    </div>

    <!-- 新增 / 编辑 -->
    <AppModal
      :show="formShow"
      :title="editingId == null ? '新增指标口径（提交审核）' : '编辑指标口径（提交审核）'"
      wide
      @close="formShow = false"
    >
      <div class="form-sec">定位</div>
      <div class="two-col">
        <div class="field">
          <label>指标名称 <span class="req">*</span><span class="tip">（唯一，≤200 字；中文名同步到 OM displayName）</span></label>
          <input v-model="form.metricName" class="input" maxlength="200" placeholder="如：日销售额" />
        </div>
        <div class="field">
          <label>
            指标英文名
            <span class="tip">（同步 OpenMetadata 用，字母开头，仅字母/数字/下划线；选填，但推送 OM 必填）</span>
          </label>
          <input
            v-model="form.omMetricName"
            class="input"
            maxlength="199"
            pattern="[A-Za-z][A-Za-z0-9_]*"
            placeholder="如：big_location_count"
          />
        </div>
      </div>
      <div class="two-col">
        <div class="field">
          <label>业务缩写<span class="tip">（派生/衍生 = 维度缩写_原子指标）</span></label>
          <input v-model="form.businessAbbr" class="input" placeholder="如：day_sales_amt" />
        </div>
        <div class="field">
          <label>业务描述<span class="tip">（如：海运入库行为；仅台账展示，不推 OM）</span></label>
          <input v-model="form.bizDesc" class="input" placeholder="如：海运入库行为" />
        </div>
      </div>
      <div class="field">
        <label>指标描述<span class="tip">（同步到 OM description）</span></label>
        <textarea v-model="form.metricDesc" class="textarea" rows="2" placeholder="口径的业务含义与计算范围"></textarea>
      </div>

      <div class="form-sec">存储</div>
      <div class="two-col">
        <div class="field">
          <label>来源数据源（可空）</label>
          <DsSelect v-model="formDsId" :options="dsOptions" placeholder="不指定数据源" style="width: 100%" />
        </div>
        <div class="field">
          <label>存储位置</label>
          <input v-model="form.storageLocation" class="input" placeholder="如：192.168.3.91" />
        </div>
        <div class="field">
          <label>库名</label>
          <input v-model="form.dbName" class="input" placeholder="如：dwd" />
        </div>
        <div class="field">
          <label>表名<span class="tip">（保存自动转小写）</span></label>
          <input v-model="form.tableName" class="input" placeholder="如：dwd_sales_day" />
        </div>
      </div>

      <div class="form-sec">分类<span class="tip">（枚举字面值与 OM entity 一致，服务端强校验）</span></div>
      <div class="two-col">
        <div class="field">
          <label>指标类型 <span class="req">*</span></label>
          <NiceSelect v-model="form.metricType" :options="metricTypeOptions" placeholder="请选择" />
        </div>
        <div class="field">
          <label>状态 <span class="req">*</span></label>
          <NiceSelect v-model="form.status" :options="statusOptions" placeholder="请选择" />
        </div>
        <div class="field">
          <label>聚合类型（OM MetricType）</label>
          <NiceSelect v-model="aggModel" :options="aggOptions" placeholder="未指定" />
        </div>
        <div class="field">
          <label>更新周期（OM granularity）</label>
          <NiceSelect v-model="cycleModel" :options="cycleOptions" placeholder="未指定" />
        </div>
        <div class="field">
          <label>计量单位（OM unitOfMeasurement）</label>
          <NiceSelect v-model="unitModel" :options="unitOptions" placeholder="未指定" />
        </div>
        <div v-if="form.unit === 'Other'" class="field">
          <label>自定义单位 <span class="req">*</span></label>
          <input v-model="form.customUnit" class="input" placeholder="如：标识 / 编号" />
        </div>
      </div>

      <div class="form-sec">归属</div>
      <div class="two-col">
        <div class="field">
          <label>责任人</label>
          <input v-model="form.owner" class="input" placeholder="姓名 / 工号" />
        </div>
        <div class="field">
          <label>域</label>
          <input v-model="form.domain" class="input" placeholder="如：销售域" />
        </div>
        <div class="field">
          <label>适用场景</label>
          <input v-model="form.scene" class="input" placeholder="如：经营日报" />
        </div>
        <div class="field">
          <label>分析维度</label>
          <input v-model="form.analysisDims" class="input" placeholder="如：日期、门店、品类" />
        </div>
      </div>

      <div class="form-sec">定义</div>
      <div class="field">
        <label>计算公式<span class="tip">（同步到 OM metricExpression.code）</span></label>
        <textarea v-model="form.expression" class="textarea" rows="2" placeholder="如：SUM(pay_amount) / COUNT(DISTINCT order_id)"></textarea>
      </div>
      <div class="two-col">
        <div class="field">
          <label>过滤条件</label>
          <input v-model="form.filterCondition" class="input" placeholder="如：order_status = 'PAID'" />
        </div>
        <div class="field">
          <label>指标来源表</label>
          <input v-model="form.sourceTable" class="input" placeholder="如：理论库存表" />
        </div>
        <div class="field">
          <label>依赖字段</label>
          <input v-model="form.depFields" class="input" placeholder="如：pay_amount, order_id" />
        </div>
        <div class="field">
          <label>反面口径</label>
          <input v-model="form.antiCaliber" class="input" placeholder="明确不属于本指标的情形" />
        </div>
      </div>

      <div v-if="editingId != null" class="sync-note">
        同步信息：指标英文名 <code>{{ form.omMetricName || '（未填）' }}</code> · FQN
        <code>{{ form.omMetricFqn || '（尚未同步）' }}</code> · 最近成功时间
        {{ form.syncedAt || '—' }}
        <div v-if="form.lastError" style="color: var(--red); margin-top: 2px">最近错误：{{ form.lastError }}</div>
      </div>

      <div class="form-sec">审核（V16：无人可免审）</div>
      <div class="field">
        <label>
          口径审核人 <span class="req">*</span>
          <span class="tip">（平台级口径审核池成员；会签通过后自动落库并推送 OM）</span>
        </label>
        <MultiSelect
          v-model="pickedAuditorPick"
          :options="auditorOptions"
          :searchable="true"
          search-placeholder="输入姓名 / 拼音 / 首字母"
          :empty-text="auditorsLoading ? '加载中…' : '口径审核池为空'"
          placeholder="请选择口径审核人（可多选 = 会签）"
        />
        <div v-if="!auditorsLoading && !auditors.length" class="pool-hint">
          口径审核池为空：请管理员到「系统管理 → 审核人配置 → 平台级审核池」添加口径审核人
        </div>
        <div v-else-if="pickedAuditorIds.length" class="pool-hint">
          已选 {{ pickedAuditorIds.length }} 人 · 须全部通过才落库
        </div>
      </div>

      <template #footer>
        <button class="btn" :disabled="formBusy" @click="formShow = false">取消</button>
        <button class="btn btn-primary" :disabled="formBusy" @click="submitForm">
          {{ formBusy ? '提交中…' : editingId == null ? '提交新增审核' : '提交修改审核' }}
        </button>
      </template>
    </AppModal>

    <!-- 删除确认（V16：同样提交审核） -->
    <AppModal :show="!!delTarget" title="提交删除审核" title-color="var(--red)" @close="delTarget = null">
      <div class="scope-box">
        <div class="t">确认删除「{{ delTarget?.metricName }}」？</div>
        <div>
          删除将生成<b>口径审核工单</b>，审核通过后台账硬删除，并尝试同步删除 OpenMetadata 侧同名实体。
          <br />审核期间台账<b>保持不变</b>；驳回则数据不动。
        </div>
      </div>
      <div class="field" style="margin-top: 10px; margin-bottom: 0">
        <label>
          口径审核人 <span class="req">*</span>
          <span class="tip">（平台级口径审核池成员）</span>
        </label>
        <MultiSelect
          v-model="delAuditorPick"
          :options="auditorOptions"
          :searchable="true"
          search-placeholder="输入姓名 / 拼音 / 首字母"
          :empty-text="auditorsLoading ? '加载中…' : '口径审核池为空'"
          placeholder="请选择口径审核人（可多选 = 会签）"
        />
        <div v-if="!auditorsLoading && !auditors.length" class="pool-hint">
          口径审核池为空：请管理员到「系统管理 → 审核人配置 → 平台级审核池」添加口径审核人
        </div>
      </div>
      <template #footer>
        <button class="btn" :disabled="delBusy" @click="delTarget = null">取消</button>
        <button class="btn btn-danger" :disabled="delBusy" @click="confirmDelete">
          {{ delBusy ? '提交中…' : '提交删除审核' }}
        </button>
      </template>
    </AppModal>
  </section>
</template>

<style scoped>
.form-sec {
  margin: 12px 0 6px;
  font-size: 12px;
  font-weight: 600;
  color: var(--primary);
  border-bottom: 1px solid var(--border);
  padding-bottom: 4px;
}
.form-sec:first-child {
  margin-top: 0;
}
.tip {
  color: var(--text-3);
  font-weight: 400;
  margin-left: 4px;
}
.two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 16px;
}
.sync-note {
  margin-top: 8px;
  font-size: 11.5px;
  color: var(--text-3);
  background: #fafbfc;
  border: 1px solid var(--border);
  border-radius: 6px;
  padding: 6px 10px;
}
.pool-hint {
  margin-top: 4px;
  font-size: 11.5px;
  color: var(--text-3);
}
</style>
