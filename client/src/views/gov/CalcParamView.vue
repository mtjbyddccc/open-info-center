<script setup lang="ts">
/**
 * CalcParamView · 计算参数台账（V22，口径台账模块之二）
 *
 * 契约见 `server/api/06-ops-gov.md` §3。要点：
 *  - 与「指标口径台账」**相互独立**：各自维护、各自审核、各自留痕，
 *    现阶段不串联（不挂 metric_id、不级联删除、不推 OpenMetadata）；
 *  - 写操作（新增 / 修改 / 删除）**一律交叉审核**：生成 `biz_type='CALC_PARAM'` 工单，
 *    审核人复用平台级口径审核池（`kind=CALIBER`），会签全通过后服务端自动落库 + 留审计；
 *  - `governance` 权限只控制模块可见与提交资格，无人可免审；驳回则台账不变。
 */
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import AppModal from '@/components/AppModal.vue'
import DsSelect from '@/components/DsSelect.vue'
import GovLedgerTabs from '@/components/GovLedgerTabs.vue'
import MultiSelect, { type MultiSelectOption } from '@/components/MultiSelect.vue'
import Pager from '@/components/Pager.vue'
import dsApi, { type DsView } from '@/api/ds'
import { calcParamApi, type GovCalcParam, type GovMetricAuditorOption } from '@/api/gov'
import { pyOf } from '@/core/pinyin'
import { toast } from '@/composables/useToast'

const router = useRouter()

/* ---------------- 检索条件 ---------------- */
const fOwner = ref('')
const fExecutor = ref('')
const fKeyword = ref('')

/* ---------------- 列表 ---------------- */
const rows = ref<GovCalcParam[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / size.value)))

async function load() {
  loading.value = true
  try {
    const r = await calcParamApi.list({
      owner: fOwner.value.trim() || undefined,
      executor: fExecutor.value.trim() || undefined,
      keyword: fKeyword.value.trim() || undefined,
      page: page.value,
      size: size.value,
    })
    rows.value = r.records
    total.value = r.total
  } catch (e) {
    rows.value = []
    total.value = 0
    toast(e instanceof Error ? e.message : '计算参数台账加载失败', 'warn')
  } finally {
    loading.value = false
  }
}

function search() {
  page.value = 1
  void load()
}

function reset() {
  fOwner.value = ''
  fExecutor.value = ''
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

/* ---------------- 新增 / 编辑（一律提交交叉审核） ---------------- */
const formShow = ref(false)
const formBusy = ref(false)
const editingId = ref<number | null>(null)

/* 口径审核人（平台级口径审核池，管理台「审核人配置」维护；与指标口径共用） */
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
    auditors.value = await calcParamApi.auditors()
  } catch (e) {
    toast(e instanceof Error ? e.message : '口径审核人加载失败', 'warn')
  } finally {
    auditorsLoading.value = false
  }
}

function blankForm(): GovCalcParam {
  return {
    title: '',
    paramName: '',
    bizScene: '',
    bizDesc: '',
    requester: '',
    owner: '',
    executor: '',
    dsId: null,
    storageLocation: '',
    dbName: '',
    tableName: '',
    paramField: '',
    formula: '',
  }
}

const form = ref<GovCalcParam>(blankForm())

/* 下拉绑定：表单字段允许 null/undefined，组件只接受 string|number|null */
const formDsId = computed<string | number | null>({
  get: () => form.value.dsId ?? '',
  set: (v) => {
    form.value.dsId = v === '' || v === null ? null : Number(v)
  },
})

function openCreate() {
  editingId.value = null
  form.value = blankForm()
  pickedAuditorIds.value = []
  formShow.value = true
  void loadAuditors()
}

function openEdit(m: GovCalcParam) {
  editingId.value = m.id ?? null
  form.value = {
    ...blankForm(),
    ...m,
    // 可空文本统一成 ''，避免 v-model 在 null 上出现「空但又不是空串」的怪状态
    bizScene: m.bizScene ?? '',
    bizDesc: m.bizDesc ?? '',
    requester: m.requester ?? '',
    owner: m.owner ?? '',
    executor: m.executor ?? '',
    storageLocation: m.storageLocation ?? '',
    dbName: m.dbName ?? '',
    tableName: m.tableName ?? '',
    paramField: m.paramField ?? '',
    formula: m.formula ?? '',
  }
  pickedAuditorIds.value = []
  formShow.value = true
  void loadAuditors()
}

async function submitForm() {
  const f = form.value
  if (!f.title.trim()) return toast('请填写标题', 'warn')
  if (f.title.trim().length > 200) return toast('标题不能超过 200 字', 'warn')
  if (!f.paramName.trim()) return toast('请填写参数名', 'warn')
  if (f.paramName.trim().length > 200) return toast('参数名不能超过 200 字', 'warn')
  if (!pickedAuditorIds.value.length) {
    return toast('请至少勾选 1 名口径审核人（须在平台级口径审核池中）', 'warn')
  }

  // 只提交可编辑字段：id / 留痕字段由服务端回写
  const payload: GovCalcParam = {
    title: f.title.trim(),
    paramName: f.paramName.trim(),
    bizScene: f.bizScene?.trim() || null,
    bizDesc: f.bizDesc?.trim() || null,
    requester: f.requester?.trim() || null,
    owner: f.owner?.trim() || null,
    executor: f.executor?.trim() || null,
    dsId: f.dsId === null || f.dsId === undefined || (f.dsId as unknown) === '' ? null : Number(f.dsId),
    storageLocation: f.storageLocation?.trim() || null,
    dbName: f.dbName?.trim() || null,
    tableName: f.tableName?.trim() || null,
    paramField: f.paramField?.trim() || null,
    formula: f.formula?.trim() || null,
  }

  formBusy.value = true
  try {
    // 不直接落库——生成 CALC_PARAM 审核工单，会签通过后由服务端自动落库
    const t = editingId.value == null
      ? await calcParamApi.applyCreate(payload, pickedAuditorIds.value)
      : await calcParamApi.applyUpdate(editingId.value, payload, pickedAuditorIds.value)
    formShow.value = false
    toast(`已提交计算参数审核：${t.ticketNo}，等待审核人处理`)
    router.push({ name: 'ticket-detail', params: { no: t.ticketNo } })
  } catch (e) {
    toast(e instanceof Error ? e.message : '提交审核失败', 'warn')
  } finally {
    formBusy.value = false
  }
}

/* ---------------- 删除（同样提交审核） ---------------- */
const delTarget = ref<GovCalcParam | null>(null)
const delBusy = ref(false)
const delAuditorIds = ref<number[]>([])

const delAuditorPick = computed<(string | number)[]>({
  get: () => delAuditorIds.value,
  set: (v) => {
    delAuditorIds.value = v.map(Number)
  },
})

function openDelete(m: GovCalcParam) {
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
    const t = await calcParamApi.applyDelete(m.id, delAuditorIds.value)
    delTarget.value = null
    toast(`已提交删除审核：${t.ticketNo}，通过后自动删除`)
    router.push({ name: 'ticket-detail', params: { no: t.ticketNo } })
  } catch (e) {
    toast(e instanceof Error ? e.message : '提交删除审核失败', 'warn')
  } finally {
    delBusy.value = false
  }
}
</script>

<template>
  <section id="pg-gov-calc-params" class="page on">
    <div class="page-head">
      <h2>计算参数台账</h2>
      <span class="desc">
        口径台账模块之二 · 与指标口径相互独立（不挂指标、不级联、不推 OM）· 增删改一律交叉审核（平台级口径审核池）
      </span>
      <div class="spacer"></div>
      <button class="btn btn-primary" @click="openCreate">＋ 新增计算参数</button>
    </div>

    <GovLedgerTabs />

    <div class="filters">
      <input v-model="fOwner" class="input" style="width: 140px" placeholder="责任人" @keyup.enter="search" />
      <input v-model="fExecutor" class="input" style="width: 140px" placeholder="执行人" @keyup.enter="search" />
      <input v-model="fKeyword" class="input" placeholder="搜索标题 / 参数名 / 场景 / 描述" @keyup.enter="search" />
      <button class="btn btn-sm btn-primary" :disabled="loading" @click="search">查询</button>
      <button class="btn btn-sm" @click="reset">重置</button>
      <span v-if="loading" style="color: var(--text-2); font-size: 12px">加载中…</span>
    </div>

    <div class="list-card">
      <div class="list-scroll">
        <table class="table">
          <thead>
            <tr>
              <th style="min-width: 200px">标题 / 参数名</th>
              <th style="min-width: 120px">核心业务场景</th>
              <th style="min-width: 170px">归属</th>
              <th style="min-width: 170px">存储（库.表）</th>
              <th style="min-width: 170px">参数定义</th>
              <th style="min-width: 140px">更新时间</th>
              <th style="min-width: 130px">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="m in rows" :key="m.id ?? m.paramName" class="clickable" @click="openEdit(m)">
              <td class="wrap">
                <div style="font-weight: 600">{{ m.title || '—' }}</div>
                <div style="font-size: 11.5px; color: var(--text-3)">
                  <code>{{ m.paramName }}</code>
                </div>
              </td>
              <td class="wrap" style="font-size: 12px">
                {{ m.bizScene || '—' }}
                <div v-if="m.bizDesc" class="cp-desc" :title="m.bizDesc">{{ m.bizDesc }}</div>
              </td>
              <td class="wrap" style="font-size: 12px">
                <div>需求方：{{ m.requester || '—' }}</div>
                <div>责任人：{{ m.owner || '—' }}</div>
                <div>执行人：{{ m.executor || '—' }}</div>
              </td>
              <td class="wrap" style="font-size: 12px">
                <template v-if="m.dbName || m.tableName">
                  <code>{{ m.dbName || '—' }}.{{ m.tableName || '—' }}</code>
                  <span v-if="m.dsId" class="badge b-gray" style="margin-left: 4px">ds#{{ m.dsId }}</span>
                </template>
                <span v-else style="color: var(--text-3)">—</span>
                <div v-if="m.storageLocation" style="font-size: 11.5px; color: var(--text-3)">
                  {{ m.storageLocation }}
                </div>
              </td>
              <td class="wrap" style="font-size: 12px">
                <div v-if="m.paramField">字段：<code>{{ m.paramField }}</code></div>
                <div v-if="m.formula" class="cp-desc" :title="m.formula">公式：{{ m.formula }}</div>
                <span v-if="!m.paramField && !m.formula" style="color: var(--text-3)">—</span>
              </td>
              <td class="num nowrap">{{ m.updatedAt || '—' }}</td>
              <td class="nowrap" @click.stop>
                <button class="btn btn-sm" @click="openEdit(m)">编辑</button>
                <button class="btn btn-sm btn-danger" style="margin-left: 6px" @click="openDelete(m)">删除</button>
              </td>
            </tr>
            <tr v-if="!rows.length && !loading">
              <td colspan="7" class="loading-cell">暂无计算参数，点击右上「＋ 新增计算参数」开始登记</td>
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
      :title="editingId == null ? '新增计算参数（提交审核）' : '编辑计算参数（提交审核）'"
      wide
      @close="formShow = false"
    >
      <div class="form-sec">定位</div>
      <div class="two-col">
        <div class="field">
          <label>标题 <span class="req">*</span><span class="tip">（一句话概括，如「修改系数」「修改公式」，≤200 字）</span></label>
          <input v-model="form.title" class="input" maxlength="200" placeholder="如：修改系数" />
        </div>
        <div class="field">
          <label>参数名 <span class="req">*</span><span class="tip">（全局唯一，≤200 字）</span></label>
          <input v-model="form.paramName" class="input" maxlength="200" placeholder="如：order_download_coef" />
        </div>
      </div>
      <div class="two-col">
        <div class="field">
          <label>核心业务场景</label>
          <input v-model="form.bizScene" class="input" maxlength="200" placeholder="如：订单下载" />
        </div>
        <div class="field">
          <label>业务描述</label>
          <input v-model="form.bizDesc" class="input" placeholder="整体公式场景描述" />
        </div>
      </div>

      <div class="form-sec">归属</div>
      <div class="two-col">
        <div class="field">
          <label>需求方</label>
          <input v-model="form.requester" class="input" maxlength="200" placeholder="部门或个人" />
        </div>
        <div class="field">
          <label>责任人</label>
          <input v-model="form.owner" class="input" maxlength="64" placeholder="姓名 / 工号（邮件源头）" />
        </div>
        <div class="field">
          <label>执行人</label>
          <input v-model="form.executor" class="input" maxlength="64" placeholder="公式修改人" />
        </div>
      </div>

      <div class="form-sec">存储</div>
      <div class="two-col">
        <div class="field">
          <label>来源数据源（可空）</label>
          <DsSelect v-model="formDsId" :options="dsOptions" placeholder="不指定数据源" style="width: 100%" />
        </div>
        <div class="field">
          <label>存储位置</label>
          <input v-model="form.storageLocation" class="input" maxlength="100" placeholder="如：192.168.3.91" />
        </div>
        <div class="field">
          <label>库名</label>
          <input v-model="form.dbName" class="input" maxlength="128" placeholder="如：dwd" />
        </div>
        <div class="field">
          <label>表名<span class="tip">（保存自动转小写）</span></label>
          <input v-model="form.tableName" class="input" maxlength="128" placeholder="如：dwd_ord_ordinfo_r" />
        </div>
      </div>

      <div class="form-sec">定义</div>
      <div class="two-col">
        <div class="field">
          <label>参数字段</label>
          <input v-model="form.paramField" class="input" maxlength="200" placeholder="修改参数的字段" />
        </div>
        <div class="field">
          <label>公式</label>
          <textarea v-model="form.formula" class="textarea" rows="2" placeholder="如：sum(a)+sum(b)=指标"></textarea>
        </div>
      </div>

      <div class="form-sec">审核（无人可免审）</div>
      <div class="field">
        <label>
          口径审核人 <span class="req">*</span>
          <span class="tip">（平台级口径审核池成员；会签通过后自动落库）</span>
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

    <!-- 删除确认（同样提交审核） -->
    <AppModal :show="!!delTarget" title="提交删除审核" title-color="var(--red)" @close="delTarget = null">
      <div class="scope-box">
        <div class="t">确认删除「{{ delTarget?.title || delTarget?.paramName }}」？</div>
        <div>
          删除将生成<b>计算参数审核工单</b>，审核通过后台账硬删除。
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
.pool-hint {
  margin-top: 4px;
  font-size: 11.5px;
  color: var(--text-3);
}
/* 长文本（业务描述 / 公式）单行截断，完整内容靠 title 悬浮或编辑弹窗查看 */
.cp-desc {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 100%;
  font-size: 11.5px;
  color: var(--text-3);
}
</style>
