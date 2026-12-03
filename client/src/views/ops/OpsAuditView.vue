<script setup lang="ts">
/**
 * OpsAuditView · 运维审计（V14，运维操作报备）
 *
 * 链路（契约见 `server/api/06-ops-gov.md` §1）：
 *  - 提交报备 = 生成 `biz_type='OPS'` 工单，走既有会签（审核人从管理台配置的**平台级运维审核池**中勾选）；
 *  - 会签全部通过 → 服务端自动归档到 `ops_operation_log`，本页可见；
 *  - OPS 工单**没有执行环节**，审批通过即留痕完成。
 *
 * 可见性：持 `opsaudit` 可看全部（可切「我的报备」）；
 * 否则服务端强制只看本人 —— 前端切「全部」也会被覆盖，所以直接不显示该页签。
 */
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import AppModal from '@/components/AppModal.vue'
import DsSelect from '@/components/DsSelect.vue'
import MultiSelect, { type MultiSelectOption } from '@/components/MultiSelect.vue'
import Pager from '@/components/Pager.vue'
import SqlBlock from '@/components/SqlBlock.vue'
import dsApi, { type DsView } from '@/api/ds'
import { pyOf } from '@/core/pinyin'
import opsAuditApi, {
  type OpsApproverSnapshot,
  type OpsAuditorOption,
  type OpsLogItem,
} from '@/api/opsaudit'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/composables/useToast'

const auth = useAuthStore()
const router = useRouter()

/** 只有持 opsaudit 才能看全部；否则服务端强制只看本人 */
const canSeeAll = computed(() => auth.hasPerm('opsaudit'))
const canSubmit = computed(() => auth.hasPerm('submit'))

const scope = ref<'all' | 'mine'>(canSeeAll.value ? 'all' : 'mine')

/* ---------------- 检索条件 ---------------- */
const fDsId = ref<string | number>('')
const fKeyword = ref('')
const timeFrom = ref('')
const timeTo = ref('')

/** 数据源下拉：用「本人可见的数据源」；无授权时只有一个「全部数据源」 */
const dsList = ref<DsView[]>([])
const dsOptions = computed(() => [
  { value: '', label: '全部数据源' },
  ...dsList.value.map((d) => ({ value: d.id, label: d.dsName, tier: d.tier, sub: d.dbName })),
])

async function loadDs() {
  try {
    dsList.value = await dsApi.listForCurrentUser()
  } catch {
    dsList.value = []
  }
}

/** datetime-local（2026-12-01T15:30）→ 契约要求的 yyyy-MM-dd HH:mm:ss */
function toApiTime(v: string): string | undefined {
  if (!v) return undefined
  return v.replace('T', ' ') + (v.length === 16 ? ':00' : '')
}

/* ---------------- 清单 ---------------- */
const rows = ref<OpsLogItem[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / size.value)))

async function load() {
  loading.value = true
  try {
    const r = await opsAuditApi.list({
      dsId: fDsId.value === '' ? undefined : Number(fDsId.value),
      keyword: fKeyword.value.trim() || undefined,
      startTime: toApiTime(timeFrom.value),
      endTime: toApiTime(timeTo.value),
      scope: scope.value,
      page: page.value,
      size: size.value,
    })
    rows.value = r.records
    total.value = r.total
  } catch (e) {
    rows.value = []
    total.value = 0
    toast(e instanceof Error ? e.message : '运维留痕加载失败', 'warn')
  } finally {
    loading.value = false
  }
}

function search() {
  page.value = 1
  void load()
}

function reset() {
  fDsId.value = ''
  fKeyword.value = ''
  timeFrom.value = ''
  timeTo.value = ''
  page.value = 1
  void load()
}

function onScopeChange(v: 'all' | 'mine') {
  scope.value = v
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

onMounted(async () => {
  await loadDs()
  await load()
})

/* ---------------- 详情弹窗 ---------------- */
const detailShow = ref(false)
const detail = ref<OpsLogItem | null>(null)

function openDetail(l: OpsLogItem) {
  detail.value = l
  detailShow.value = true
  // 列表已带全量字段，但详情接口有行级守卫（申请人 / opsaudit），
  // 重新拉一次保证看到的是最新快照
  void opsAuditApi
    .detail(l.id)
    .then((d) => {
      detail.value = d
    })
    .catch(() => {
      /* 列表数据仍可展示，失败静默 */
    })
}

const approverName = (a: OpsApproverSnapshot) => a.userName || (a.userId ? `用户 #${a.userId}` : '—')
const kindText = (k?: string | null) => (k === 'OWNER' ? 'Owner' : k || '审核人')

function openTicket(no: string | null | undefined) {
  if (!no) return
  detailShow.value = false
  router.push({ name: 'ticket-detail', params: { no } })
}

/* ---------------- 发起报备 ---------------- */
const applyShow = ref(false)
const applyBusy = ref(false)
const auditors = ref<OpsAuditorOption[]>([])
const auditorsLoading = ref(false)

const form = ref({
  opTitle: '',
  opDesc: '',
  opSql: '',
  dsId: '' as string | number,
  opTime: '',
  relatedTickets: '',
  auditorUserIds: [] as number[],
})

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
  get: () => form.value.auditorUserIds,
  set: (v) => {
    form.value.auditorUserIds = v.map(Number)
  },
})

async function openApply() {
  form.value = {
    opTitle: '',
    opDesc: '',
    opSql: '',
    dsId: '',
    opTime: '',
    relatedTickets: '',
    auditorUserIds: [],
  }
  applyShow.value = true
  if (!auditors.value.length) {
    auditorsLoading.value = true
    try {
      auditors.value = await opsAuditApi.auditors()
    } catch (e) {
      toast(e instanceof Error ? e.message : '审核人候选加载失败', 'warn')
    } finally {
      auditorsLoading.value = false
    }
  }
}

async function submitApply() {
  const f = form.value
  if (!f.opTitle.trim()) return toast('请填写操作标题', 'warn')
  if (!f.opDesc.trim()) return toast('请填写操作描述', 'warn')
  if (!f.auditorUserIds.length) return toast('请至少勾选 1 名审核人', 'warn')
  if (f.opTime && !toApiTime(f.opTime)) return toast('操作时间格式不正确', 'warn')

  applyBusy.value = true
  try {
    const t = await opsAuditApi.apply({
      opTitle: f.opTitle.trim(),
      opDesc: f.opDesc.trim(),
      opSql: f.opSql.trim() || null,
      dsId: f.dsId === '' ? null : Number(f.dsId),
      opTime: toApiTime(f.opTime) || null,
      relatedTickets: f.relatedTickets.trim() || null,
      auditorUserIds: f.auditorUserIds,
    })
    applyShow.value = false
    toast(`报备已提交：${t.ticketNo}，等待审核人处理`)
    router.push({ name: 'ticket-detail', params: { no: t.ticketNo } })
  } catch (e) {
    toast(e instanceof Error ? e.message : '提交报备失败', 'warn')
  } finally {
    applyBusy.value = false
  }
}
</script>

<template>
  <section id="pg-ops-audit" class="page on">
    <div class="page-head">
      <h2>运维审计</h2>
      <span class="desc">运维操作主动报备 · 审批通过即归档留痕（无执行环节）</span>
      <div class="spacer"></div>
      <button v-if="canSubmit" class="btn btn-primary" @click="openApply">＋ 发起报备</button>
    </div>

    <div
      v-if="canSeeAll"
      class="tabs"
      style="background: #fff; border: 1px solid var(--border); border-radius: 6px 6px 0 0; margin-bottom: -1px"
    >
      <div class="tab" :class="{ on: scope === 'all' }" @click="onScopeChange('all')">全部留痕</div>
      <div class="tab" :class="{ on: scope === 'mine' }" @click="onScopeChange('mine')">我的报备</div>
    </div>

    <div class="filters">
      <DsSelect
        v-model="fDsId"
        :options="dsOptions"
        placeholder="全部数据源"
        style="width: 230px; flex: none"
        @change="search"
      />
      <input v-model="fKeyword" class="input" placeholder="搜索操作标题 / 描述" @keyup.enter="search" />
      <input v-model="timeFrom" class="input" type="datetime-local" style="width: 190px" />
      <span style="color: var(--text-2)">至</span>
      <input v-model="timeTo" class="input" type="datetime-local" style="width: 190px" />
      <button class="btn btn-sm btn-primary" :disabled="loading" @click="search">查询</button>
      <button class="btn btn-sm" @click="reset">重置</button>
      <span v-if="loading" style="color: var(--text-2); font-size: 12px">加载中…</span>
    </div>

    <div class="list-card">
      <div class="list-scroll">
        <table class="table">
          <thead>
            <tr>
              <th>操作标题</th>
              <th>申请人</th>
              <th>目标库</th>
              <th>操作时间</th>
              <th>关联工单</th>
              <th>审批人</th>
              <th>留痕时间</th>
              <th>来源工单</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="l in rows" :key="l.id" class="clickable" @click="openDetail(l)">
              <td class="wrap" style="font-weight: 600">{{ l.opTitle }}</td>
              <td class="nowrap">
                {{ l.userName || '—' }}
                <div v-if="l.deptName" style="font-size: 11.5px; color: var(--text-3)">{{ l.deptName }}</div>
              </td>
              <td class="nowrap">{{ l.dsName || '未指定' }}</td>
              <td class="num nowrap">{{ l.opTime || '—' }}</td>
              <td class="wrap" style="font-size: 12px">{{ l.relatedTickets || '—' }}</td>
              <td class="wrap" style="font-size: 12px">
                <span v-for="(a, i) in l.approvers" :key="a.userId || i" class="badge b-blue" style="margin: 1px 4px 1px 0">
                  {{ approverName(a) }}
                </span>
                <span v-if="!l.approvers.length" style="color: var(--text-3)">—</span>
              </td>
              <td class="num nowrap">{{ l.createdAt || '—' }}</td>
              <td class="num nowrap" style="color: var(--primary)">{{ l.ticketNo || '—' }}</td>
            </tr>
            <tr v-if="!rows.length && !loading">
              <td colspan="8" class="loading-cell">
                暂无运维操作留痕（报备审批通过后才会归档到这里）
              </td>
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
        <span>共 {{ total }} 条 · 审批通过即归档，不可篡改</span>
      </Pager>
    </div>

    <!-- 留痕详情 -->
    <AppModal :show="detailShow" title="运维操作留痕" wide @close="detailShow = false">
      <div v-if="detail">
        <div class="field" style="margin-bottom: 8px">
          <label>操作标题</label>
          <div style="font-weight: 600">{{ detail.opTitle }}</div>
        </div>
        <div class="field" style="margin-bottom: 8px">
          <label>操作描述</label>
          <div class="ops-desc">{{ detail.opDesc }}</div>
        </div>
        <div v-if="detail.opSql" class="field" style="margin-bottom: 8px">
          <label>实际执行的 SQL</label>
          <SqlBlock :sql="detail.opSql" :max-height="220" title="运维报备 SQL" />
        </div>
        <div class="kv-grid">
          <div><span class="k">目标库</span><span class="v">{{ detail.dsName || '未指定' }}</span></div>
          <div><span class="k">操作时间</span><span class="v">{{ detail.opTime || '—' }}</span></div>
          <div><span class="k">关联工单</span><span class="v">{{ detail.relatedTickets || '—' }}</span></div>
          <div><span class="k">申请人</span><span class="v">{{ detail.userName || '—' }}<template v-if="detail.deptName">（{{ detail.deptName }}）</template></span></div>
          <div><span class="k">申请 IP</span><span class="v">{{ detail.ip || '—' }}</span></div>
          <div><span class="k">留痕时间</span><span class="v">{{ detail.createdAt || '—' }}</span></div>
        </div>

        <div class="field" style="margin: 10px 0 6px">
          <label>审批快照</label>
          <div v-for="(a, i) in detail.approvers" :key="a.userId || i" class="approver-row">
            <span class="badge b-blue">{{ approverName(a) }}</span>
            <span class="badge b-gray">{{ kindText(a.kind) }}</span>
            <span v-if="a.actedAt" class="time">{{ a.actedAt }}</span>
            <div v-if="a.opinion" class="opinion">{{ a.opinion }}</div>
            <div v-if="a.raw" class="opinion">{{ a.raw }}</div>
          </div>
          <div v-if="!detail.approvers.length" style="color: var(--text-3); font-size: 12.5px">无审批快照</div>
        </div>
      </div>
      <template #footer>
        <button class="btn" @click="detailShow = false">关闭</button>
        <button v-if="detail?.ticketNo" class="btn btn-primary" @click="openTicket(detail?.ticketNo)">
          查看来源工单
        </button>
      </template>
    </AppModal>

    <!-- 发起报备 -->
    <AppModal :show="applyShow" title="发起运维操作报备" wide @close="applyShow = false">
      <div class="field">
        <label>操作标题 <span class="req">*</span></label>
        <input v-model="form.opTitle" class="input" maxlength="255" placeholder="如：刷新销售记录广告费" />
      </div>
      <div class="field">
        <label>操作描述 <span class="req">*</span></label>
        <textarea
          v-model="form.opDesc"
          class="textarea"
          rows="4"
          maxlength="5000"
          placeholder="用自然语言说明本次运维操作的内容、范围与原因（这是审核人判断合理性的主要依据）"
        ></textarea>
      </div>
      <div class="field">
        <label>实际执行的 SQL（有则附）</label>
        <textarea v-model="form.opSql" class="textarea" rows="3" placeholder="很多运维操作没有 SQL，可留空"></textarea>
      </div>
      <div class="two-col">
        <div class="field">
          <label>目标数据源（可空）</label>
          <DsSelect
            v-model="form.dsId"
            :options="[{ value: '', label: '不指定数据源' }, ...dsOptions.slice(1)]"
            placeholder="不指定数据源"
            style="width: 100%"
          />
        </div>
        <div class="field">
          <label>操作发生时间（可补录，缺省 = 提交时间）</label>
          <input v-model="form.opTime" class="input" type="datetime-local" style="width: 100%" />
        </div>
      </div>
      <div class="field">
        <label>关联工单号（可选，逗号分隔）</label>
        <input v-model="form.relatedTickets" class="input" maxlength="255" placeholder="如：TK202612010001,TK202612010002" />
      </div>
      <div class="field">
        <label>
          审核人 <span class="req">*</span>
          <span style="color: var(--text-3); margin-left: 6px">（平台级运维审核池成员；不能选自己）</span>
        </label>
        <MultiSelect
          v-model="pickedAuditorPick"
          :options="auditorOptions"
          :searchable="true"
          search-placeholder="输入姓名 / 拼音 / 首字母"
          :empty-text="auditorsLoading ? '加载中…' : '运维审核池为空（管理台 → 审核人配置 → 平台级审核池添加）'"
          placeholder="请选择审核人"
        />
        <div v-if="form.auditorUserIds.length" style="font-size: 11.5px; color: var(--text-3); margin-top: 4px">
          已选 {{ form.auditorUserIds.length }} 人 · 须全部通过才归档留痕
        </div>
      </div>
      <template #footer>
        <button class="btn" :disabled="applyBusy" @click="applyShow = false">取消</button>
        <button class="btn btn-primary" :disabled="applyBusy" @click="submitApply">
          {{ applyBusy ? '提交中…' : '提交报备' }}
        </button>
      </template>
    </AppModal>
  </section>
</template>

<style scoped>
.ops-desc {
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 12.5px;
  line-height: 1.7;
  color: var(--text);
  background: #fafbfc;
  border: 1px solid var(--border);
  border-radius: 6px;
  padding: 8px 10px;
  max-height: 240px;
  overflow: auto;
}
.kv-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px 24px;
  font-size: 12.5px;
  margin: 6px 0;
}
.kv-grid .k {
  display: inline-block;
  min-width: 64px;
  color: var(--text-3);
}
.approver-row {
  padding: 6px 0;
  border-bottom: 1px dashed var(--border);
  font-size: 12.5px;
}
.approver-row:last-child {
  border-bottom: 0;
}
.approver-row .time {
  color: var(--text-3);
  font-size: 11.5px;
  margin-left: 6px;
}
.approver-row .opinion {
  color: var(--text-2);
  margin-top: 3px;
  white-space: pre-wrap;
}
.two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 16px;
}
</style>
