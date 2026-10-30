<script setup lang="ts">
/**
 * AuditView · 审计日志
 * 分表视图（查询 / 变更与授权 / 导出 / DB 侧采集 / 告警）+ 来源可信度 + 双源对账
 */
import { computed, onMounted, ref } from 'vue'
import api from '@/mock/api'
import { ACT, SRC } from '@/mock/seed'
import type { AuditLog } from '@/types'

const logs = ref<AuditLog[]>([])
const reconcile = ref<{ ds: string; client: number; db: number; diff: number }[]>([])

type TabKey = 'all' | 'query' | 'change' | 'export' | 'db' | 'alert' | 'recon'
const tab = ref<TabKey>('all')

const fUser = ref('')
const fAction = ref('')
const fDs = ref('')
const fSrc = ref('')

const CHANGE_ACTIONS = ['SUBMIT', 'APPROVE', 'REJECT', 'EXEC', 'DIRECT', 'CANCEL', 'G_REQ', 'G_OK', 'G_NO', 'G_REVOKE', 'G_HIT', 'BACKUP', 'ROLLBACK']

const TABS: { key: TabKey; label: string }[] = [
  { key: 'all', label: '全部' },
  { key: 'query', label: '查询日志' },
  { key: 'change', label: '变更与授权' },
  { key: 'export', label: '导出事件' },
  { key: 'db', label: 'DB 侧采集' },
  { key: 'alert', label: '告警' },
  { key: 'recon', label: '双源对账' },
]

async function load() {
  logs.value = await api.audit.list()
  reconcile.value = await api.audit.reconcile()
}
onMounted(load)

const users = computed(() => Array.from(new Set(logs.value.map((l) => l.user))))
const dsNames = computed(() => Array.from(new Set(logs.value.map((l) => l.ds))))

const list = computed(() => {
  let arr = logs.value
  if (tab.value === 'query') arr = arr.filter((l) => l.action === 'QUERY')
  else if (tab.value === 'change') arr = arr.filter((l) => CHANGE_ACTIONS.includes(l.action))
  else if (tab.value === 'export') arr = arr.filter((l) => l.action === 'EXPORT')
  else if (tab.value === 'db') arr = arr.filter((l) => l.source === 'DB')
  else if (tab.value === 'alert') arr = arr.filter((l) => l.action === 'VIOLATION')

  if (fUser.value) arr = arr.filter((l) => l.user === fUser.value)
  if (fAction.value) arr = arr.filter((l) => l.action === fAction.value)
  if (fDs.value) arr = arr.filter((l) => l.ds === fDs.value)
  if (fSrc.value) arr = arr.filter((l) => l.source === fSrc.value)
  return arr
})

const stats = computed(() => ({
  today: logs.value.filter((l) => l.action === 'QUERY').length,
  pendingTicket: 0,
  changes: logs.value.filter((l) => l.action === 'EXEC').length,
  diff: reconcile.value.reduce((s, r) => s + r.diff, 0),
}))

function reset() {
  fUser.value = ''
  fAction.value = ''
  fDs.value = ''
  fSrc.value = ''
}
</script>

<template>
  <section id="pg-audit" class="page on">
    <div class="page-head">
      <h2>审计日志</h2>
      <span class="desc">客户端上报（体验层）+ 数据库侧采集（强制层）双源对账 · 仅追加不可篡改</span>
      <div class="spacer"></div>
      <button class="btn" @click="() => {}">导出</button>
    </div>

    <div class="stat-row">
      <div class="stat-card c-blue"><div class="v">{{ stats.today }}</div><div class="k">查询记录（本次加载）</div></div>
      <div class="stat-card c-purple"><div class="v">{{ stats.changes }}</div><div class="k">变更执行</div></div>
      <div class="stat-card c-amber"><div class="v">{{ logs.filter((l) => l.source === 'CLIENT').length }}</div><div class="k">客户端上报（体验层）</div></div>
      <div class="stat-card c-green"><div class="v">{{ logs.filter((l) => l.source === 'DB').length }}</div><div class="k">DB 侧采集（强制层）</div></div>
      <div class="stat-card c-red"><div class="v">{{ stats.diff }}</div><div class="k">双源对账差异（条）</div></div>
    </div>

    <div class="tabs" style="background: #fff; border: 1px solid var(--border); border-radius: 6px 6px 0 0; margin-bottom: -1px">
      <div v-for="t in TABS" :key="t.key" class="tab" :class="{ on: tab === t.key }" @click="tab = t.key">
        {{ t.label }}
        <span v-if="t.key === 'all'" class="cnt">{{ logs.length }}</span>
      </div>
    </div>

    <div class="filters">
      <select v-model="fUser">
        <option value="">全部人员</option>
        <option v-for="u in users" :key="u" :value="u">{{ u }}</option>
      </select>
      <select v-model="fAction">
        <option value="">全部动作</option>
        <option v-for="(v, k) in ACT" :key="k" :value="k">{{ v.t }}</option>
      </select>
      <select v-model="fDs">
        <option value="">全部数据源</option>
        <option v-for="d in dsNames" :key="d" :value="d">{{ d }}</option>
      </select>
      <select v-model="fSrc">
        <option value="">全部来源</option>
        <option value="CLIENT">客户端上报</option>
        <option value="DB">DB 侧采集</option>
        <option value="SERVER">服务端记录</option>
      </select>
      <button class="btn btn-sm" @click="reset">重置</button>
    </div>

    <!-- 双源对账 -->
    <div v-if="tab === 'recon'" class="list-card">
      <div class="list-scroll">
        <table class="table">
          <thead>
            <tr><th>数据源</th><th>客户端上报条数</th><th>DB 侧采集条数</th><th>差值</th><th>判定</th></tr>
          </thead>
          <tbody>
            <tr v-for="r in reconcile" :key="r.ds">
              <td><b>{{ r.ds }}</b></td>
              <td class="num">{{ r.client.toLocaleString() }}</td>
              <td class="num">{{ r.db.toLocaleString() }}</td>
              <td class="num" :style="{ color: r.diff > 0 ? 'var(--red)' : 'var(--text-2)', fontWeight: r.diff > 0 ? 700 : 400 }">
                {{ r.diff }}
              </td>
              <td>
                <span class="badge" :class="r.diff > 0 ? 'b-red' : 'b-green'">
                  {{ r.diff > 0 ? '疑似绕过或丢报' : '一致' }}
                </span>
              </td>
            </tr>
          </tbody>
        </table>
        <div class="pager" style="border-top: 1px solid var(--border)">
          DB 侧条数多于客户端上报 ⇒ 存在绕过或丢失上报。这是"所有访问都记录"这句承诺的技术兑现方式。
        </div>
      </div>
    </div>

    <!-- 日志列表 -->
    <div v-else class="list-card">
      <div class="list-scroll">
        <table class="table">
          <thead>
            <tr><th>时间</th><th>人员</th><th>部门</th><th>动作</th><th>数据源</th><th>详情</th><th>来源</th><th>来源 IP</th></tr>
          </thead>
          <tbody>
            <tr v-for="(l, i) in list" :key="i">
              <td class="num nowrap">{{ l.ts }}</td>
              <td class="nowrap">{{ l.user }}</td>
              <td class="nowrap">{{ l.dept }}</td>
              <td class="nowrap">
                <span class="badge" :class="'b-' + (ACT[l.action]?.c || 'gray')">{{ ACT[l.action]?.t || l.action }}</span>
              </td>
              <td class="nowrap">{{ l.ds }}</td>
              <td class="wrap" style="font-size: 12px; color: var(--text-2); max-width: 460px">{{ l.detail }}</td>
              <td class="nowrap">
                <span class="badge" :class="'b-' + (SRC[l.source]?.c || 'gray')">{{ SRC[l.source]?.t || l.source }}</span>
              </td>
              <td class="num nowrap">{{ l.ip }}</td>
            </tr>
            <tr v-if="!list.length">
              <td colspan="8" class="loading-cell">没有符合条件的日志</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="pager">共 {{ list.length }} 条 · 审计日志 append-only（应用层 + DB 账号双重限制）</div>
    </div>
  </section>
</template>
