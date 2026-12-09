<script setup lang="ts">
/**
 * TicketListView · 变更工单列表（接真实服务端 /api/v1/tickets）
 *
 * 三个 scope 由服务端过滤，不在前端拉全量再筛：
 *  - mine    我提交的
 *  - pending 待我审核（联查 ticket_approver，仅 PENDING 且我未审）
 *  - all     全部（需 approve 权限，无权限服务端返 40301）
 */
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/composables/useToast'
import DsTierBadge from '@/components/DsTierBadge.vue'
import DsSelect from '@/components/DsSelect.vue'
import NiceSelect, { type NiceOption } from '@/components/NiceSelect.vue'
import Pager from '@/components/Pager.vue'
import ticketApi, { STMT_CLASS, TICKET_STATUS, type TicketListItem } from '@/api/ticket'
import dsApi, { type DsView } from '@/api/ds'

const auth = useAuthStore()
const router = useRouter()

type Scope = 'mine' | 'pending' | 'all'
const scope = ref<Scope>('mine')

const rows = ref<TicketListItem[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)

const fStatus = ref('')
const fDsId = ref<string | number>('')
const kw = ref('')

const dsList = ref<DsView[]>([])

/** 数据源筛选选项：分级用 L1/L2/L3 彩色标签 */
const dsOptions = computed(() =>
  dsList.value.map((d) => ({ value: d.id, label: d.dsName, tier: d.tier, sub: d.dbName })),
)

/** 状态筛选选项（空值 = 全部状态） */
const statusOptions = computed<NiceOption[]>(() => [
  { value: '', label: '全部状态' },
  ...Object.entries(TICKET_STATUS).map(([k, v]) => ({ value: k, label: v.t })),
])

const pageCount = computed(() => Math.max(1, Math.ceil(total.value / size.value)))

/** 关键词在前端过滤当前页（服务端无 keyword 参数） */
const list = computed(() => {
  const k = kw.value.trim().toLowerCase()
  if (!k) return rows.value
  return rows.value.filter(
    (t) =>
      t.ticketNo.toLowerCase().includes(k) ||
      (t.title || '').toLowerCase().includes(k) ||
      (t.submitterName || '').toLowerCase().includes(k),
  )
})

async function load() {
  loading.value = true
  try {
    const r = await ticketApi.list({
      scope: scope.value,
      status: fStatus.value || undefined,
      dsId: fDsId.value === '' ? undefined : Number(fDsId.value),
      page: page.value,
      size: size.value,
    })
    rows.value = r.records
    total.value = r.total
  } catch (e) {
    rows.value = []
    total.value = 0
    toast(e instanceof Error ? e.message : '工单列表加载失败', 'warn')
  } finally {
    loading.value = false
  }
}

async function loadDs() {
  try {
    // 用「我能看到的数据源」而不是管理员全量清单：审批人通常没有 grant 权限，
    // 调 /admin/datasources 会拿到 403 并在控制台报错。筛选只需要本人可见范围。
    dsList.value = await dsApi.listForCurrentUser()
  } catch {
    dsList.value = []
  }
}

const pendingCount = ref<number | null>(null)

async function loadPendingCount() {
  // 平台级审核池成员可能没有 approve 权限点，但依然是 OPS/CALIBER/CALC_PARAM 工单的审批人
  try {
    const r = await ticketApi.list({ scope: 'pending', page: 1, size: 1 })
    pendingCount.value = r.total
  } catch {
    pendingCount.value = null
  }
}

onMounted(async () => {
  await loadDs()
  await load()
  await loadPendingCount()
})

watch(scope, () => {
  page.value = 1
  void load()
})
watch([fStatus, fDsId], () => {
  page.value = 1
  void load()
})

function goPage(delta: number) {
  const next = page.value + delta
  if (next < 1 || next > pageCount.value) return
  page.value = next
  void load()
}

/** 每页条数变了：页码重回 1，否则可能停在越界页看到空列表 */
function onSizeChange(n: number) {
  size.value = n
  page.value = 1
  void load()
}

/** 会签进度：免审批 / 单人 1/1 / 多人 n/m / 已驳回 */
function signText(t: TicketListItem) {
  if (t.approverCount === 0) return '免审批'
  if (t.rejectedCount > 0) return t.approverCount + ' 人会签 · 已驳回'
  if (t.approvedCount >= t.approverCount) return t.approverCount + ' 人会签 · 已全部通过'
  return t.approverCount + ' 人会签 · ' + t.approvedCount + '/' + t.approverCount
}

const statusOf = (s: string) => TICKET_STATUS[s] || { t: s, c: 'gray' }
/**
 * 状态展示：OPS 审批通过即归档留痕；CALIBER / CALC_PARAM 审批通过即自动落库生效
 * ——三者都没有「待执行」环节。
 */
const statusBadge = (t: TicketListItem) => {
  if (t.status === 'APPROVED') {
    if (t.bizType === 'OPS') return { t: '已归档', c: 'green' }
    if (t.bizType === 'CALIBER') return { t: '已生效', c: 'green' }
    if (t.bizType === 'CALC_PARAM') return { t: '已生效', c: 'green' }
  }
  return statusOf(t.status)
}
const classOf = (s: string) => STMT_CLASS[s] || { t: s, c: 'gray' }

function open(no: string) {
  router.push({ name: 'ticket-detail', params: { no } })
}
</script>

<template>
  <section id="pg-tickets" class="page on">
    <div class="page-head">
      <h2>变更工单</h2>
      <span class="desc">写操作一律工单化 · 多审核人会签，全部通过后由提交人点击执行</span>
      <div class="spacer"></div>
      <button class="btn btn-primary" @click="router.push({ name: 'ticket-new' })">＋ 新建工单</button>
    </div>

    <div
      class="tabs"
      style="background: #fff; border: 1px solid var(--border); border-radius: 6px 6px 0 0; margin-bottom: -1px"
    >
      <div class="tab" :class="{ on: scope === 'mine' }" @click="scope = 'mine'">我提交的</div>
      <div
        class="tab"
        :class="{ on: scope === 'pending' }"
        @click="scope = 'pending'"
      >
        待我审核
        <span v-if="pendingCount" class="cnt">{{ pendingCount }}</span>
      </div>
      <div v-if="auth.hasPerm('approve')" class="tab" :class="{ on: scope === 'all' }" @click="scope = 'all'">
        全部
      </div>
    </div>

    <div class="filters">
      <NiceSelect v-model="fStatus" :options="statusOptions" placeholder="全部状态" style="width: 132px; flex: none" />
      <DsSelect
        v-model="fDsId"
        :options="[{ value: '', label: '全部数据源' }, ...dsOptions]"
        placeholder="全部数据源"
        style="width: 230px; flex: none"
      />
      <input v-model="kw" class="input" placeholder="搜索工单号 / 标题 / 提交人（当前页）" />
      <span v-if="loading" style="font-size: 12px; color: var(--text-2)">加载中…</span>
    </div>

    <div class="list-card">
      <div class="list-scroll">
        <table class="table">
          <thead>
            <tr>
              <th>工单号</th>
              <th>标题</th>
              <th>数据源</th>
              <th>提交人</th>
              <th>语句等级</th>
              <th>会签进度</th>
              <th>状态</th>
              <th>创建时间</th>
              <th>我的审批</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="t in list" :key="t.ticketNo" class="clickable" @click="open(t.ticketNo)">
              <td class="num nowrap" style="color: var(--primary); font-weight: 600">{{ t.ticketNo }}</td>
              <td class="wrap">{{ t.title }}</td>
              <td class="nowrap">
                {{ t.dsName || '—' }}
                <DsTierBadge :tier="t.dsTier" short style="margin-left: 6px" />
              </td>
              <td class="nowrap">{{ t.submitterName || '—' }}</td>
              <td>
                <span class="badge" :class="'b-' + classOf(t.stmtClass).c">{{ classOf(t.stmtClass).t }}</span>
              </td>
              <td class="nowrap" style="font-size: 12px; color: var(--text-2)">{{ signText(t) }}</td>
              <td>
                <span class="badge" :class="'b-' + statusBadge(t).c">{{ statusBadge(t).t }}</span>
              </td>
              <td class="num nowrap">{{ t.createdAt }}</td>
              <td class="nowrap" style="font-size: 12px">
                <span v-if="t.myApprovalStatus" class="badge b-gray">{{ t.myApprovalStatus }}</span>
                <span v-else style="color: var(--text-3)">—</span>
              </td>
            </tr>
            <tr v-if="!list.length && !loading">
              <td colspan="9" class="loading-cell">没有符合条件的工单</td>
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
        <span>共 {{ total }} 条 · 服务端记录全生命周期，不可篡改</span>
      </Pager>
    </div>
  </section>
</template>
