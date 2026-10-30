<script setup lang="ts">
/**
 * TicketListView · 变更工单列表
 * 会签进度在「审核人」列体现；只有「待我审核」tab 会过滤出我未审的工单。
 */
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import LevelBadge from '@/components/LevelBadge.vue'
import { useAuthStore } from '@/stores/auth'
import api from '@/mock/api'
import { RISK, ST } from '@/mock/seed'
import type { Ticket } from '@/types'

const auth = useAuthStore()
const router = useRouter()

const tickets = ref<Ticket[]>([])
const filter = ref<'all' | 'mine' | 'audit'>('all')
const fStatus = ref('')
const fDs = ref('')
const kw = ref('')

async function load() {
  tickets.value = await api.ticket.list()
}
onMounted(load)

const dsNames = computed(() => Array.from(new Set(tickets.value.map((t) => t.ds))))

/** 待我审核 = 我是审核人 + 工单待审 + 我还没审 */
const pendingForMe = computed(() =>
  tickets.value.filter((t) => t.status === 'PENDING' && t.auditors.includes(auth.currentUser!.name) && !t.approvals[auth.currentUser!.name]),
)

const counts = computed(() => ({
  all: tickets.value.length,
  mine: tickets.value.filter((t) => t.submitter === auth.currentUser!.name).length,
  audit: pendingForMe.value.length,
}))

const list = computed(() => {
  let arr = tickets.value
  if (filter.value === 'mine') arr = arr.filter((t) => t.submitter === auth.currentUser!.name)
  if (filter.value === 'audit') arr = pendingForMe.value
  if (fStatus.value) arr = arr.filter((t) => t.status === fStatus.value)
  if (fDs.value) arr = arr.filter((t) => t.ds === fDs.value)
  if (kw.value.trim()) {
    const k = kw.value.trim().toLowerCase()
    arr = arr.filter(
      (t) => t.no.toLowerCase().includes(k) || t.title.toLowerCase().includes(k) || t.submitter.includes(k),
    )
  }
  return arr
})

/** 会签进度文案：2/3 或 已驳回 */
function signText(t: Ticket) {
  if (!t.auditors.length) return t.autoApproved ? '系统（自动审批）' : '—'
  const ok = t.auditors.filter((a) => t.approvals[a]?.r === 'ok').length
  const no = t.auditors.some((a) => t.approvals[a]?.r === 'no')
  if (no) return `${t.auditors.length} 人会签 · 已驳回`
  return `${t.auditors.length} 人会签 · ${ok}/${t.auditors.length}`
}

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
      <div class="tab" :class="{ on: filter === 'all' }" @click="filter = 'all'">
        全部<span class="cnt">{{ counts.all }}</span>
      </div>
      <div class="tab" :class="{ on: filter === 'mine' }" @click="filter = 'mine'">
        我提交的<span class="cnt">{{ counts.mine }}</span>
      </div>
      <div v-if="auth.isAuditor" class="tab" :class="{ on: filter === 'audit' }" @click="filter = 'audit'">
        待我审核<span class="cnt">{{ counts.audit }}</span>
      </div>
    </div>

    <div class="filters">
      <select v-model="fStatus">
        <option value="">全部状态</option>
        <option v-for="(v, k) in ST" :key="k" :value="k">{{ v.t }}</option>
      </select>
      <select v-model="fDs">
        <option value="">全部数据源</option>
        <option v-for="d in dsNames" :key="d" :value="d">{{ d }}</option>
      </select>
      <input v-model="kw" class="input" placeholder="搜索工单号 / 标题 / 提交人" />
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
              <th>语句</th>
              <th>可写集合</th>
              <th>等级</th>
              <th>风险</th>
              <th>状态</th>
              <th>创建时间</th>
              <th>审核人</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="t in list" :key="t.no" class="clickable" @click="open(t.no)">
              <td class="num nowrap" style="color: var(--primary); font-weight: 600">{{ t.no }}</td>
              <td class="wrap">{{ t.title }}</td>
              <td class="nowrap">{{ t.ds }}</td>
              <td class="nowrap">{{ t.submitter }}</td>
              <td>
                <span v-for="(s, i) in t.sqls" :key="i" class="badge b-gray" style="margin-right: 3px">{{ s.type }}</span>
              </td>
              <td class="num nowrap">{{ t.blast }}</td>
              <td><LevelBadge :level="t.level" /></td>
              <td><span class="badge" :class="'b-' + RISK[t.risk].c">{{ RISK[t.risk].t }}</span></td>
              <td><span class="badge" :class="'b-' + ST[t.status].c">{{ ST[t.status].t }}</span></td>
              <td class="num nowrap">{{ t.createdAt }}</td>
              <td class="nowrap" style="font-size: 12px; color: var(--text-2)">{{ signText(t) }}</td>
            </tr>
            <tr v-if="!list.length">
              <td colspan="11" class="loading-cell">没有符合条件的工单</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="pager">共 {{ list.length }} 条 · 每页 20 条 · 服务端记录全生命周期，不可篡改</div>
    </div>
  </section>
</template>
