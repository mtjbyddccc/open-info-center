<script setup lang="ts">
/**
 * GrantApprovalsView · 授权审批列表
 * 分级审批：L3 自动通过 · L2 一级审批 · L1 人工二级审批
 */
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import LevelBadge from '@/components/LevelBadge.vue'
import api from '@/mock/api'
import { GST } from '@/mock/seed'
import type { GrantRequest } from '@/types'

const router = useRouter()
const requests = ref<GrantRequest[]>([])

async function load() {
  requests.value = await api.grant.listRequests()
}
onMounted(load)

const stats = computed(() => ({
  pending: requests.value.filter((r) => r.status === 'PENDING').length,
  l1: requests.value.filter((r) => r.level === 'L1' && r.status === 'PENDING').length,
  approved: requests.value.filter((r) => r.status === 'APPROVED').length,
  rejected: requests.value.filter((r) => r.status === 'REJECTED').length,
}))

function pathOf(r: GrantRequest) {
  if (r.auto) return '系统自动通过'
  if (r.level === 'L1') return '授权审核人 + 安全合规（二级）'
  return '授权审核人（一级）'
}

function open(id: string) {
  router.push({ name: 'grant-detail', params: { id } })
}
</script>

<template>
  <section id="pg-grantapprovals" class="page on">
    <div class="page-head">
      <h2>授权审批</h2>
      <span class="desc">分级审批：L3 自动通过 · L2 一级审批 · L1 人工二级审批（授权审核人 + 安全合规）</span>
    </div>

    <div class="stat-row">
      <div class="stat-card c-amber"><div class="v">{{ stats.pending }}</div><div class="k">待审批</div></div>
      <div class="stat-card c-red"><div class="v">{{ stats.l1 }}</div><div class="k">其中 L1 需二级</div></div>
      <div class="stat-card c-green"><div class="v">{{ stats.approved }}</div><div class="k">已生效</div></div>
      <div class="stat-card c-purple"><div class="v">{{ stats.rejected }}</div><div class="k">已驳回</div></div>
    </div>

    <div class="list-card">
      <div class="list-scroll">
        <table class="table">
          <thead>
            <tr>
              <th>申请单号</th>
              <th>申请人</th>
              <th>数据源</th>
              <th>操作</th>
              <th>表</th>
              <th>等级</th>
              <th>申请的可写集合</th>
              <th>实际可写集合</th>
              <th>有效期</th>
              <th>状态</th>
              <th>审批路径</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in requests" :key="r.id" class="clickable" @click="open(r.id)">
              <td class="nowrap"><span class="grant-id">{{ r.id }}</span></td>
              <td class="nowrap">{{ r.subject }}<div style="color: var(--text-3); font-size: 11.5px">{{ r.dept }}</div></td>
              <td class="nowrap">{{ r.ds }}</td>
              <td><span class="badge b-gray">{{ r.op }}</span></td>
              <td class="nowrap">{{ r.table }}</td>
              <td><LevelBadge :level="r.level" /></td>
              <td class="scope-cell wrap">{{ r.scopeDesc }}</td>
              <td class="scope-cell wrap">{{ r.sql }}</td>
              <td class="num nowrap">{{ r.from }} ~ {{ r.to }}</td>
              <td><span class="badge" :class="'b-' + GST[r.status].c">{{ GST[r.status].t }}</span></td>
              <td style="font-size: 12px; color: var(--text-2)">
                {{ pathOf(r) }}
                <div v-if="r.level2 && r.level2 !== '—'" style="color: var(--amber); font-size: 11.5px">{{ r.level2 }}</div>
              </td>
            </tr>
            <tr v-if="!requests.length">
              <td colspan="11" class="loading-cell">暂无授权申请</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="pager">授权审批与工单审批分离 · 授权变更全程写审计，保留期与变更日志一致</div>
    </div>
  </section>
</template>
