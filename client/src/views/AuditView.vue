<script setup lang="ts">
/**
 * AuditView · 审计日志（接真实服务端 /api/v1/audit/*）
 *
 * 三个视图分别对应三张 append-only 表：
 *  - 查询日志   → audit_query_log（谁在什么时候查了哪张表）
 *  - 变更与授权 → audit_change_log（兼工单流转日志）
 *  - 导出事件   → audit_export_log（被拒绝的导出同样有记录）
 *
 * 过滤与分页都在服务端完成，不在前端全量加载 —— 审计表会持续增长。
 */
import { computed, onMounted, ref, watch } from 'vue'
import DsTierBadge from '@/components/DsTierBadge.vue'
import auditApi, { type ChangeLogItem, type ExportLogItem, type QueryLogItem } from '@/api/audit'
import { toast } from '@/composables/useToast'

type TabKey = 'query' | 'change' | 'export'
const tab = ref<TabKey>('change')

const TABS: { key: TabKey; label: string }[] = [
  { key: 'query', label: '查询日志' },
  { key: 'change', label: '变更与授权' },
  { key: 'export', label: '导出事件' },
]

const CATEGORY_OPTIONS = [
  { v: 'LOGIN', t: '登录会话' },
  { v: 'TICKET', t: '工单流转' },
  { v: 'PERMISSION', t: '角色权限' },
  { v: 'GRANT', t: '库表授权' },
  { v: 'DATASOURCE', t: '数据源配置' },
  { v: 'POLICY', t: '审批策略' },
  { v: 'AUDITOR', t: '审核人配置' },
]

/* ---------------- 检索条件 ---------------- */
const fUserId = ref('')
const fCategory = ref('')
const fKeyword = ref('')
const timeFrom = ref('')
const timeTo = ref('')

/* ---------------- 数据 ---------------- */
const loading = ref(false)
const error = ref('')

const queryRows = ref<QueryLogItem[]>([])
const changeRows = ref<ChangeLogItem[]>([])
const exportRows = ref<ExportLogItem[]>([])

const total = ref(0)
const page = ref(1)
const size = ref(20)
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / size.value)))

function numOrUndef(v: string): number | undefined {
  const t = v.trim()
  if (!t) return undefined
  const n = Number(t)
  return Number.isFinite(n) ? n : undefined
}

/** datetime-local（2026-11-12T15:30）→ 契约要求的 yyyy-MM-dd HH:mm:ss */
function toApiTime(v: string): string | undefined {
  if (!v) return undefined
  return v.replace('T', ' ') + (v.length === 16 ? ':00' : '')
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const common = {
      userId: numOrUndef(fUserId.value),
      timeFrom: toApiTime(timeFrom.value),
      timeTo: toApiTime(timeTo.value),
      page: page.value,
      size: size.value,
    }
    if (tab.value === 'query') {
      const r = await auditApi.queryLogs({ ...common, sqlKeyword: fKeyword.value.trim() || undefined })
      queryRows.value = r.records
      total.value = r.total
    } else if (tab.value === 'change') {
      const r = await auditApi.changeLogs({
        ...common,
        category: fCategory.value || undefined,
        bizNo: fKeyword.value.trim() || undefined,
      })
      changeRows.value = r.records
      total.value = r.total
    } else {
      const r = await auditApi.exportLogs({ ...common, tableName: fKeyword.value.trim() || undefined })
      exportRows.value = r.records
      total.value = r.total
    }
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载失败'
    toast(error.value, 'warn')
  } finally {
    loading.value = false
  }
}

onMounted(load)

watch(tab, () => {
  page.value = 1
  fCategory.value = ''
  fKeyword.value = ''
  void load()
})

function search() {
  page.value = 1
  void load()
}

function reset() {
  fUserId.value = ''
  fCategory.value = ''
  fKeyword.value = ''
  timeFrom.value = ''
  timeTo.value = ''
  page.value = 1
  void load()
}

function goPage(delta: number) {
  const next = page.value + delta
  if (next < 1 || next > pageCount.value) return
  page.value = next
  void load()
}

/** 数据来源标记（三表共用口径） */
const SRC_TXT: Record<string, { t: string; c: string }> = {
  CLIENT: { t: '客户端上报', c: 'blue' },
  DB: { t: 'DB 侧采集', c: 'green' },
  SERVER: { t: '服务端记录', c: 'purple' },
  RECONCILED: { t: '对账补录', c: 'amber' },
}
const srcOf = (s?: string | null) => (s && SRC_TXT[s]) || { t: s || '—', c: 'gray' }

/** 动作颜色：先看 category 再看 action（REVOKE 在 TICKET 与 PERMISSION 下含义不同） */
function actionClass(category?: string | null, action?: string): string {
  if (action === 'LOGIN' || action === 'LOGOUT') return 'b-green'
  if (action === 'LOGIN_FAIL') return 'b-red'
  if (category === 'PERMISSION' || category === 'GRANT') {
    return action === 'REVOKE' || action === 'DELETE' ? 'b-red' : 'b-blue'
  }
  if (category === 'TICKET') {
    return action === 'REJECT' || action === 'EXEC_FAIL' ? 'b-red' : 'b-purple'
  }
  return 'b-gray'
}

const categoryTxt = (c?: string | null) => (c ? (CATEGORY_OPTIONS.find((o) => o.v === c)?.t || c) : '—')
</script>

<template>
  <section id="pg-audit" class="page on">
    <div class="page-head">
      <h2>审计日志</h2>
      <span class="desc">客户端上报（体验层）+ 数据库侧采集（强制层）· 仅追加不可篡改</span>
      <div class="spacer"></div>
    </div>

    <div class="stat-row">
      <div class="stat-card c-blue">
        <div class="v">{{ tab === 'query' ? total : '—' }}</div>
        <div class="k">查询记录（符合条件）</div>
      </div>
      <div class="stat-card c-purple">
        <div class="v">{{ tab === 'change' ? total : '—' }}</div>
        <div class="k">变更与授权记录</div>
      </div>
      <div class="stat-card c-amber">
        <div class="v">{{ tab === 'export' ? total : '—' }}</div>
        <div class="k">导出事件</div>
      </div>
      <div class="stat-card c-green">
        <div class="v">{{ size }}</div>
        <div class="k">每页条数</div>
      </div>
      <div class="stat-card c-red">
        <div class="v">{{ page }} / {{ pageCount }}</div>
        <div class="k">当前页</div>
      </div>
    </div>

    <div class="tabs" style="background: #fff; border: 1px solid var(--border); border-radius: 6px 6px 0 0; margin-bottom: -1px">
      <div v-for="t in TABS" :key="t.key" class="tab" :class="{ on: tab === t.key }" @click="tab = t.key">
        {{ t.label }}
      </div>
    </div>

    <div class="filters">
      <input v-model="fUserId" class="input" style="width: 120px" placeholder="用户 ID" @keyup.enter="search" />
      <select v-if="tab === 'change'" v-model="fCategory">
        <option value="">全部分类</option>
        <option v-for="o in CATEGORY_OPTIONS" :key="o.v" :value="o.v">{{ o.t }}</option>
      </select>
      <input
        v-model="fKeyword"
        class="input"
        :placeholder="tab === 'query' ? 'SQL 关键词' : tab === 'change' ? '工单号' : '表名'"
        @keyup.enter="search"
      />
      <input v-model="timeFrom" class="input" type="datetime-local" style="width: 190px" />
      <span style="color: var(--text-2)">至</span>
      <input v-model="timeTo" class="input" type="datetime-local" style="width: 190px" />
      <button class="btn btn-sm btn-primary" :disabled="loading" @click="search">查询</button>
      <button class="btn btn-sm" @click="reset">重置</button>
      <span v-if="loading" style="color: var(--text-2); font-size: 12px">加载中…</span>
      <span v-else-if="error" style="color: var(--red); font-size: 12px">{{ error }}</span>
    </div>

    <div class="list-card">
      <div class="list-scroll">
        <!-- 查询日志 -->
        <table v-if="tab === 'query'" class="table">
          <thead>
            <tr>
              <th style="min-width: 140px">发生时间</th>
              <th>人员</th>
              <th>部门</th>
              <th>数据源</th>
              <th>表</th>
              <th>SQL</th>
              <th class="num">耗时</th>
              <th class="num">返回行</th>
              <th>标记</th>
              <th>来源</th>
              <th>IP</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="l in queryRows" :key="l.id">
              <td class="num nowrap">{{ l.eventTime }}</td>
              <td class="nowrap">{{ l.userName || '—' }}</td>
              <td class="nowrap">{{ l.deptName || '—' }}</td>
              <td class="nowrap">
                {{ l.dsName || '—' }}
                <DsTierBadge :tier="l.dsTier" short style="margin-left: 6px" />
              </td>
              <td class="nowrap">{{ l.tableName || '—' }}</td>
              <td class="wrap" style="font-size: 12px; color: var(--text-2); max-width: 420px">{{ l.sqlText }}</td>
              <td class="num nowrap">{{ l.durationMs != null ? l.durationMs + ' ms' : '—' }}</td>
              <td class="num nowrap">{{ l.rowCount ?? '—' }}</td>
              <td class="nowrap">
                <span v-if="l.isSlow" class="badge b-amber">慢查询</span>
                <span v-if="l.isTimeout" class="badge b-red" style="margin-left: 4px">超时</span>
                <span v-if="!l.isSlow && !l.isTimeout" style="color: var(--text-2)">—</span>
              </td>
              <td class="nowrap">
                <span class="badge" :class="'b-' + srcOf(l.source).c">{{ srcOf(l.source).t }}</span>
              </td>
              <td class="num nowrap">{{ l.ip || '—' }}</td>
            </tr>
            <tr v-if="!queryRows.length && !loading">
              <td colspan="11" class="loading-cell">没有符合条件的查询日志</td>
            </tr>
          </tbody>
        </table>

        <!-- 变更与授权日志 -->
        <table v-else-if="tab === 'change'" class="table">
          <thead>
            <tr>
              <th style="min-width: 140px">发生时间</th>
              <th>分类</th>
              <th>动作</th>
              <th>人员</th>
              <th>角色</th>
              <th>对象</th>
              <th>变更前 → 变更后</th>
              <th>详情</th>
              <th>IP</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="l in changeRows" :key="l.id">
              <td class="num nowrap">{{ l.eventTime }}</td>
              <td class="nowrap">{{ categoryTxt(l.category) }}</td>
              <td class="nowrap">
                <span class="badge" :class="actionClass(l.category, l.action)">{{ l.action }}</span>
              </td>
              <td class="nowrap">{{ l.userName || '—' }}</td>
              <td class="nowrap">{{ l.operatorRole || '—' }}</td>
              <td class="nowrap">
                <span v-if="l.bizNo" style="font-family: var(--mono); font-size: 12px">{{ l.bizNo }}</span>
                <span v-else>{{ l.bizType || '—' }}</span>
                <!-- 变更日志里凡是涉及某个库的动作，都要能看到该库的分级 -->
                <div v-if="l.dsName" style="font-size: 11px; color: var(--text-3)">
                  {{ l.dsName }}
                  <DsTierBadge :tier="l.dsTier" short style="margin-left: 4px" />
                </div>
              </td>
              <td class="wrap" style="font-size: 12px; max-width: 260px">
                <span style="color: var(--red)">{{ l.fromValue || '∅' }}</span>
                <span style="color: var(--text-2)"> → </span>
                <span style="color: var(--green)">{{ l.toValue || '∅' }}</span>
              </td>
              <td class="wrap" style="font-size: 12px; color: var(--text-2); max-width: 320px">{{ l.detail || '—' }}</td>
              <td class="num nowrap">{{ l.ip || '—' }}</td>
            </tr>
            <tr v-if="!changeRows.length && !loading">
              <td colspan="9" class="loading-cell">没有符合条件的变更日志</td>
            </tr>
          </tbody>
        </table>

        <!-- 导出日志 -->
        <table v-else class="table">
          <thead>
            <tr>
              <th style="min-width: 140px">发生时间</th>
              <th>人员</th>
              <th>部门</th>
              <th>数据源 / 表</th>
              <th class="num">行数</th>
              <th class="num">文件大小</th>
              <th>审批</th>
              <th>SHA256</th>
              <th>渠道</th>
              <th>IP</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="l in exportRows" :key="l.id">
              <td class="num nowrap">{{ l.eventTime }}</td>
              <td class="nowrap">{{ l.userName || '—' }}</td>
              <td class="nowrap">{{ l.deptName || '—' }}</td>
              <td class="nowrap">
                {{ l.dsName || '—' }} / {{ l.tableName || '—' }}
                <DsTierBadge :tier="l.dsTier" short style="margin-left: 6px" />
              </td>
              <td class="num nowrap">{{ l.rowCount ?? '—' }}</td>
              <td class="num nowrap">{{ l.fileSize != null ? (l.fileSize / 1024).toFixed(1) + ' KB' : '—' }}</td>
              <td class="nowrap">
                <span class="badge" :class="l.isApproved ? 'b-green' : 'b-red'">
                  {{ l.isApproved ? '已批准' : '已拒绝' }}
                </span>
                <span v-if="!l.isApproved && l.denyReason" style="font-size: 12px; color: var(--text-2); margin-left: 4px">
                  {{ l.denyReason }}
                </span>
              </td>
              <td class="nowrap" style="font-family: var(--mono); font-size: 11px">
                {{ l.fileSha256 ? l.fileSha256.slice(0, 12) + '…' : '—' }}
              </td>
              <td class="nowrap">{{ l.exportChannel || '—' }}</td>
              <td class="num nowrap">{{ l.ip || '—' }}</td>
            </tr>
            <tr v-if="!exportRows.length && !loading">
              <td colspan="10" class="loading-cell">没有符合条件的导出记录</td>
            </tr>
          </tbody>
        </table>
      </div>

      <div class="pager">
        <span>共 {{ total }} 条 · 审计日志 append-only（应用层 + DB 账号双重限制）</span>
        <div class="spacer"></div>
        <button class="btn btn-sm" :disabled="page <= 1 || loading" @click="goPage(-1)">上一页</button>
        <span style="margin: 0 8px">{{ page }} / {{ pageCount }}</span>
        <button class="btn btn-sm" :disabled="page >= pageCount || loading" @click="goPage(1)">下一页</button>
      </div>
    </div>
  </section>
</template>
