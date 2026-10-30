<script setup lang="ts">
/**
 * MyGrantsView · 我的权限
 * 授权 = 主体 · 操作 · 对象 · 可写集合 · 规模上限 · 时效 · 审批级别
 */
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import LevelBadge from '@/components/LevelBadge.vue'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/composables/useToast'
import api from '@/mock/api'
import { GST } from '@/mock/seed'
import { addDaysISO, todayISO } from '@/core/sql'
import type { Grant } from '@/types'

const auth = useAuthStore()
const router = useRouter()

const grants = ref<Grant[]>([])

async function load() {
  grants.value = await api.grant.listMine(auth.currentUser!.key)
}
onMounted(load)

/** 距离到期天数（演示按日期字符串比较） */
function daysLeft(to: string): number {
  const d = new Date(to + 'T00:00:00').getTime() - new Date(todayISO() + 'T00:00:00').getTime()
  return Math.round(d / 86400000)
}

const stats = computed(() => {
  const active = grants.value.filter((g) => g.status === 'APPROVED')
  return {
    active: active.length,
    hits: grants.value.reduce((s, g) => s + g.used, 0),
    expiring: active.filter((g) => daysLeft(g.to) <= 10 && daysLeft(g.to) >= 0).length,
    rows: active.reduce((s, g) => s + g.maxRows, 0),
  }
})

async function renew(g: Grant) {
  await api.grant.renew(g.id, addDaysISO(30))
  await load()
  toast(`授权 ${g.id} 已续期 30 天`)
}

async function abandon(g: Grant) {
  await api.grant.revoke(g.id, auth.currentUser!)
  await load()
  toast(`授权 ${g.id} 已放弃（主动降权）`)
}
</script>

<template>
  <section id="pg-mygrants" class="page on">
    <div class="page-head">
      <h2>我的权限</h2>
      <span class="desc">授权 = 主体 · 操作 · 对象 · 可写集合 · 规模上限 · 时效 · 审批级别</span>
      <div class="spacer"></div>
      <button class="btn btn-primary" @click="router.push({ name: 'grant-apply' })">＋ 申请授权</button>
    </div>

    <div class="lv-legend">
      <span><LevelBadge level="L1" /> 可写集合 = 全表 / 不可逆 DDL —— 二级审批</span>
      <span><LevelBadge level="L2" /> 谓词限定的行集合 —— 自动审批</span>
      <span><LevelBadge level="L3" /> ≤ 1 行 —— 命中免审</span>
      <span style="flex: 0 0 100%">
        <b>可写集合</b> = 平台执行时能保证触及的行集合上界，是唯一的风险度量 —— 所有等级判定、审批强度、备份要求都由它推导
      </span>
    </div>

    <div class="stat-row">
      <div class="stat-card c-green"><div class="v">{{ stats.active }}</div><div class="k">生效授权</div></div>
      <div class="stat-card c-blue"><div class="v">{{ stats.hits }}</div><div class="k">免审命中次数</div></div>
      <div class="stat-card c-amber"><div class="v">{{ stats.expiring }}</div><div class="k">10 天内到期</div></div>
      <div class="stat-card c-purple"><div class="v">{{ stats.rows.toLocaleString() }}</div><div class="k">规模上限合计（行）</div></div>
    </div>

    <div class="list-card">
      <div class="list-scroll">
        <table class="table">
          <thead>
            <tr>
              <th>授权编号</th>
              <th>等级</th>
              <th>数据源</th>
              <th>操作</th>
              <th>表</th>
              <th>可写集合</th>
              <th>规模上限</th>
              <th>有效期</th>
              <th>免审</th>
              <th>命中</th>
              <th>状态</th>
              <th></th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="g in grants" :key="g.id">
              <td class="nowrap"><span class="grant-id">{{ g.id }}</span></td>
              <td><LevelBadge :level="g.level" /></td>
              <td class="nowrap">{{ g.ds }}</td>
              <td><span class="badge b-gray">{{ g.op }}</span></td>
              <td class="nowrap">{{ g.table }}</td>
              <td class="scope-cell wrap">
                {{ g.scopeDesc }}
                <span v-if="g.tmpl" class="sq">{{ g.tmpl }}</span>
              </td>
              <td class="num nowrap">{{ g.maxRows >= 9999999 ? '不限' : g.maxRows.toLocaleString() }}</td>
              <td class="num nowrap">
                {{ g.from }} ~ {{ g.to }}
                <div v-if="g.status === 'APPROVED' && daysLeft(g.to) <= 10" class="expire-soon">
                  剩 {{ daysLeft(g.to) }} 天
                </div>
              </td>
              <td>
                <span class="badge" :class="g.autoApprove ? 'b-green' : 'b-gray'">{{ g.autoApprove ? '是' : '否' }}</span>
              </td>
              <td class="num nowrap">{{ g.used }} 次</td>
              <td><span class="badge" :class="'b-' + GST[g.status].c">{{ GST[g.status].t }}</span></td>
              <td class="nowrap">
                <button v-if="g.status === 'APPROVED'" class="btn btn-sm" style="margin-right: 4px" @click="renew(g)">
                  续期
                </button>
                <button v-if="g.status === 'APPROVED'" class="btn btn-sm" @click="abandon(g)">放弃</button>
              </td>
            </tr>
            <tr v-if="!grants.length">
              <td colspan="12" class="loading-cell">暂无授权 · 可在工作台被拦截时点「申请此范围权限」</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="pager">共 {{ grants.length }} 条 · 行范围由视图代理 / PG RLS 在数据库层强制，客户端绕不过</div>
    </div>
  </section>
</template>
