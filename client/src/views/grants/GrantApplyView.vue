<script setup lang="ts">
/**
 * GrantApplyView · 申请授权
 *
 * 申请的不是「一条 SQL」，而是「一个可写集合」。
 * 提交时服务端重新 AST 解析重新定级；人工只能上调等级，不能下调。
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import SqlEditor from '@/components/SqlEditor.vue'
import LevelBadge from '@/components/LevelBadge.vue'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/composables/useToast'
import api from '@/mock/api'
import { assess } from '@/core/assess'
import { addDaysISO, todayISO } from '@/core/sql'
import { TABLES, type DataSource } from '@/mock/seed'
import type { Assessment, ScopeKind } from '@/types'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

const dsList = ref<DataSource[]>([])
const ds = ref('prod-order-db')
const table = ref('t_order')
const op = ref('UPDATE')
const sql = ref('')
const scopeKind = ref<ScopeKind>('VIEW')
const scopeName = ref('')
const scopeDesc = ref('')
const maxRows = ref<number | string>(1)
const level = ref<'L1' | 'L2' | 'L3'>('L3')
const from = ref(todayISO())
const to = ref(addDaysISO(7))
const autoApprove = ref(true)
const reason = ref('')

const result = ref<Assessment | null>(null)
const evaluating = ref(false)
const submitting = ref(false)

const tables = computed<[string, string][]>(() => TABLES[ds.value] || [])

/** 建议：根据评估结果自动给出等级与规模上限 */
function applySuggestion() {
  if (!result.value) return
  const lv = result.value.level
  if (lv !== 'RO') level.value = lv
  maxRows.value = result.value.est ?? 1
  if (lv === 'L3') {
    scopeKind.value = 'TEMPLATE'
    scopeDesc.value = '唯一键等值（语句模板，参数化）'
    to.value = addDaysISO(7)
  } else if (lv === 'L2') {
    scopeKind.value = 'VIEW'
    scopeDesc.value = '谓词限定的行集合（视图代理，WITH CHECK OPTION 强制）'
    to.value = addDaysISO(30)
  } else {
    scopeKind.value = 'TABLE'
    scopeDesc.value = '整表 —— 可写集合 = 全表'
    to.value = addDaysISO(1)
    autoApprove.value = false
  }
}

async function runEvaluate() {
  if (!sql.value.trim()) return toast('请先填写变更 SQL', 'warn')
  evaluating.value = true
  await new Promise((r) => setTimeout(r, 340))
  result.value = assess(sql.value)
  applySuggestion()
  evaluating.value = false
  toast('可写集合评估完成')
}

async function submit() {
  if (!sql.value.trim()) return toast('请填写变更 SQL', 'warn')
  if (!reason.value.trim()) return toast('请填写业务理由', 'warn')
  if (!result.value) return toast('请先运行评估', 'warn')

  submitting.value = true
  try {
    const req = await api.grant.submit(
      {
        ds: ds.value,
        table: table.value,
        op: op.value,
        sql: sql.value,
        scopeKind: scopeKind.value,
        scopeName: scopeName.value || `${table.value}_scope`,
        scopeDesc: scopeDesc.value || '未填写范围说明',
        maxRows: Number(maxRows.value) || 1,
        level: level.value,
        from: from.value,
        to: to.value,
        autoApprove: autoApprove.value,
        reason: reason.value,
      },
      auth.currentUser!,
    )
    toast(req.status === 'APPROVED' ? 'L3 单行级已自动通过并生效' : '授权申请已提交，已通知审核人')
    router.push({ name: 'my-grants' })
  } catch (e: any) {
    toast(e.message || '提交失败', 'warn')
  } finally {
    submitting.value = false
  }
}

onMounted(async () => {
  dsList.value = await api.ds.listForUser(auth.currentUser!.key)
  const qSql = route.query.sql as string | undefined
  const qDs = route.query.ds as string | undefined
  if (qDs && dsList.value.find((d) => d.name === qDs)) ds.value = qDs
  if (qSql) sql.value = qSql
})
</script>

<template>
  <section id="pg-grantapply" class="page on">
    <div class="page-head">
      <span class="back-link" @click="router.push({ name: 'my-grants' })">← 返回我的权限</span>
      <h2 style="margin-left: 6px">申请授权</h2>
      <span class="desc">
        申请的是「一个可写集合」，不是「一条 SQL」 · L3 单行级自动通过 · L2 一级审批 · L1 二级审批
      </span>
    </div>

    <div class="detail-wrap">
      <div class="d-grid">
        <div class="l">
          <div class="card">
            <div class="card-title">授权定义</div>
            <div class="card-body">
              <div style="display: flex; gap: 12px">
                <div class="field" style="flex: 1">
                  <label>目标数据源 <span class="req">*</span></label>
                  <select v-model="ds" class="select">
                    <option v-for="d in dsList" :key="d.name" :value="d.name">{{ d.name }}</option>
                  </select>
                </div>
                <div class="field" style="flex: 1">
                  <label>目标表 <span class="req">*</span></label>
                  <select v-model="table" class="select">
                    <option v-for="[t] in tables" :key="t" :value="t">{{ t }}</option>
                  </select>
                </div>
                <div class="field" style="flex: 1">
                  <label>操作类型 <span class="req">*</span></label>
                  <select v-model="op" class="select">
                    <option>UPDATE</option>
                    <option>DELETE</option>
                    <option>INSERT</option>
                    <option>SELECT</option>
                  </select>
                </div>
              </div>

              <div class="field">
                <label>
                  变更 SQL <span class="req">*</span>
                  <span style="color: var(--text-3); font-weight: 400">　用于计算可写集合，平台按 AST 解析（不按文本匹配）</span>
                </label>
                <div class="editor" style="flex: none; height: 150px">
                  <SqlEditor v-model="sql" @run="runEvaluate" />
                </div>
              </div>

              <div style="display: flex; gap: 12px">
                <div class="field" style="flex: 1">
                  <label>可写集合实现方式 <span class="req">*</span></label>
                  <select v-model="scopeKind" class="select">
                    <option value="VIEW">视图代理（MySQL · WITH CHECK OPTION）</option>
                    <option value="RLS">PG RLS 行级安全策略</option>
                    <option value="TEMPLATE">语句模板（参数化）</option>
                    <option value="TABLE">整表（不限制行范围）</option>
                  </select>
                </div>
                <div class="field" style="flex: 1">
                  <label>行范围 / 视图名 / 策略键</label>
                  <input v-model="scopeName" class="input" placeholder="如 v_t_order_dept7 或 rls:dept=7" />
                </div>
              </div>

              <div class="field">
                <label>可写集合说明</label>
                <input v-model="scopeDesc" class="input" placeholder="如：dept_id = 7 的行" />
              </div>

              <div style="display: flex; gap: 12px">
                <div class="field" style="flex: 1">
                  <label>规模上限（行）</label>
                  <input v-model="maxRows" class="input" />
                </div>
                <div class="field" style="flex: 1">
                  <label>预估授权等级（可上调不可下调）</label>
                  <select v-model="level" class="select">
                    <option value="L3">L3 单行级</option>
                    <option value="L2">L2 行集级</option>
                    <option value="L1">L1 表级</option>
                  </select>
                </div>
              </div>

              <div style="display: flex; gap: 12px">
                <div class="field" style="flex: 1">
                  <label>生效日期</label>
                  <input v-model="from" class="input" type="date" />
                </div>
                <div class="field" style="flex: 1">
                  <label>失效日期</label>
                  <input v-model="to" class="input" type="date" />
                </div>
              </div>

              <div class="field">
                <label>业务理由 <span class="req">*</span></label>
                <textarea
                  v-model="reason"
                  class="textarea"
                  rows="3"
                  placeholder="说明为什么需要这个范围与时效，审批人据此判断"
                ></textarea>
              </div>

              <label style="display: flex; align-items: center; gap: 8px; font-size: 12.5px; color: var(--text-2); cursor: pointer">
                <span class="switch" :class="{ on: autoApprove }" @click="autoApprove = !autoApprove"></span>
                命中该授权的变更免人工审批（服务端执行 + 自动审批，保留唯一写入口与审计）
              </label>
            </div>
          </div>
        </div>

        <div class="r">
          <div class="card precheck">
            <div class="card-title">
              服务端可写集合评估
              <button class="btn btn-sm sql-text-btn" :disabled="evaluating" @click="runEvaluate">
                {{ evaluating ? '评估中…' : '运行评估' }}
              </button>
            </div>
            <div class="card-body">
              <div v-if="!result" style="color: var(--text-3); padding: 20px 0; text-align: center">
                填写 SQL 后点击「运行评估」<br /><span style="font-size: 12px">服务端将重新解析 SQL（不信任客户端结论）</span>
              </div>
              <template v-else>
                <div class="blast" :class="result.level">
                  <div class="bh">实际可写集合（上界）</div>
                  <div class="bm">
                    <LevelBadge :level="result.level" />
                    <span class="num">{{ result.blast }}</span>
                    <span class="spacer"></span>
                    <span v-if="result.est != null" class="sub">预估 <b>{{ result.est.toLocaleString() }}</b> 行</span>
                  </div>
                  <div class="bw">判定依据：<b>{{ result.scope?.label || '—' }}</b></div>
                </div>

                <div
                  v-for="(h, i) in result.hits"
                  :key="i"
                  class="item"
                  :class="h.sev === 'err' ? 'err' : h.sev === 'warn' ? 'warn' : 'ok'"
                >
                  <b style="flex: none">{{ h.code }}</b><span>{{ h.text }}</span>
                </div>

                <div class="cmp">
                  <div class="bad">
                    <div class="h">✕ 直接给表权限</div>
                    <ul>
                      <li>可写集合 = 全表 {{ result.est?.toLocaleString() ?? '—' }} 行</li>
                      <li>含结构变更可能</li>
                      <li>无时效，长期有效</li>
                    </ul>
                  </div>
                  <div class="good">
                    <div class="h">✓ 本次申请</div>
                    <ul>
                      <li>可写集合 = {{ result.blast }}</li>
                      <li>仅 {{ op }} · {{ table }}</li>
                      <li>有效期 {{ from }} ~ {{ to }}</li>
                    </ul>
                  </div>
                </div>

                <div class="hit-strip" :class="result.level === 'L3' ? 'hit' : 'miss'">
                  <span class="ic">{{ result.level === 'L3' ? '✓' : '○' }}</span>
                  <div v-if="result.level === 'L3'">L3 单行级：<b>提交即自动通过</b>并落授权台账</div>
                  <div v-else-if="result.level === 'L2'">L2 行集级：需<b>一级人工审批</b></div>
                  <div v-else>L1 表级：需<b>二级人工审批</b>（授权审核人 + 安全合规）</div>
                </div>
              </template>
            </div>
          </div>

          <div class="card">
            <div class="card-body" style="display: flex; gap: 8px; justify-content: flex-end">
              <button class="btn" @click="router.push({ name: 'my-grants' })">取消</button>
              <button class="btn btn-primary" :disabled="submitting" @click="submit">
                {{ submitting ? '提交中…' : '提交授权申请' }}
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>
