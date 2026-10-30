<script setup lang="ts">
/**
 * TicketNewView · 新建变更工单
 *
 * 审核人来自该数据源配置的可选审核人；多选 = 会签（须全部通过，任一驳回即终态）。
 * 预检在「服务端」重新解析 SQL —— 页面上的本地预判只用于即时反馈。
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import SqlEditor from '@/components/SqlEditor.vue'
import AppModal from '@/components/AppModal.vue'
import LevelBadge from '@/components/LevelBadge.vue'
import { useAuthStore } from '@/stores/auth'
import { useCounterStore } from '@/stores/counter'
import { toast } from '@/composables/useToast'
import api from '@/mock/api'
import { assess, matchGrant } from '@/core/assess'
import type { Assessment, Grant } from '@/types'
import type { DataSource } from '@/mock/seed'

const auth = useAuthStore()
const counter = useCounterStore()
const route = useRoute()
const router = useRouter()

const dsList = ref<DataSource[]>([])
const title = ref('订单超时状态批量修正')
const ds = ref('prod-order-db')
const expectWhen = ref('审核全部通过后，由我点击执行')
const auditors = ref<string[]>([])
const availableAuditors = ref<string[]>([])
const sql = ref('')
const reason = ref('近两日网关抖动导致 1200+ 笔订单支付回调丢失，需将超时未支付订单统一置为已取消并释放库存。')

const precheck = ref<Assessment | null>(null)
const checking = ref(false)
const submitting = ref(false)
const confirmShow = ref(false)

const dsMeta = computed(() => dsList.value.find((d) => d.name === ds.value))
const dsAuditors = computed(() => availableAuditors.value)

/** 命中授权（展示「该变更可免审自动执行」） */
const hitGrant = computed<Grant | null>(() => {
  if (!precheck.value) return null
  const first = precheck.value.stmts.find((s) => !s.readonly)
  if (!first) return null
  return matchGrant(first, auth.currentUser!.name, ds.value, grantsCache.value)
})
const grantsCache = ref<Grant[]>([])

async function onDsChange() {
  availableAuditors.value = await api.ds.auditorsOf(ds.value)
  auditors.value = availableAuditors.value.slice(0, 1)
  // 数据源变化后，期望执行时间与库名同步
  precheck.value = null
}

function toggleAuditor(name: string) {
  const i = auditors.value.indexOf(name)
  if (i >= 0) auditors.value.splice(i, 1)
  else auditors.value.push(name)
}

async function runPrecheck() {
  if (!sql.value.trim()) return toast('请先填写变更 SQL', 'warn')
  checking.value = true
  // 模拟服务端往返
  await new Promise((r) => setTimeout(r, 320))
  precheck.value = assess(sql.value)
  grantsCache.value = await api.grant.listMine(auth.currentUser!.key)
  checking.value = false
  toast('预检完成')
}

function submit() {
  if (!title.value.trim()) return toast('请填写标题', 'warn')
  if (!auditors.value.length && !hitGrant.value) return toast('请至少选择 1 位审核人', 'warn')
  if (!sql.value.trim()) return toast('请填写变更 SQL', 'warn')
  if (!reason.value.trim()) return toast('请填写变更原因', 'warn')
  if (!precheck.value) return toast('请先运行预检', 'warn')

  // 高危二次确认
  if (precheck.value.level === 'L1') {
    confirmShow.value = true
    return
  }
  doSubmit()
}

async function doSubmit() {
  confirmShow.value = false
  submitting.value = true
  try {
    const t = await api.ticket.create(
      {
        title: title.value,
        ds: ds.value,
        sql: sql.value,
        reason: reason.value,
        auditors: auditors.value,
        expect: expectWhen.value,
      },
      auth.currentUser!,
    )
    await counter.refresh()
    toast(t.autoApproved ? '已命中授权，工单进入待执行（请点击执行）' : '工单已提交，已企微通知审核人')
    router.push({ name: 'ticket-detail', params: { no: t.no } })
  } catch (e: any) {
    toast(e.message || '提交失败', 'warn')
  } finally {
    submitting.value = false
  }
}

onMounted(async () => {
  dsList.value = await api.ds.listForUser(auth.currentUser!.key)
  // 从工作台「转为工单」带入
  const qSql = route.query.sql as string | undefined
  const qDs = route.query.ds as string | undefined
  if (qDs && dsList.value.find((d) => d.name === qDs)) ds.value = qDs
  if (qSql) sql.value = qSql
  await onDsChange()
  if (sql.value) await runPrecheck()
})
</script>

<template>
  <section id="pg-newticket" class="page on">
    <div class="page-head">
      <span class="back-link" @click="router.push({ name: 'tickets' })">← 返回工单列表</span>
      <h2 style="margin-left: 6px">新建变更工单</h2>
    </div>

    <div class="detail-wrap">
      <div class="d-grid">
        <div class="l">
          <div class="card">
            <div class="card-title">工单信息</div>
            <div class="card-body">
              <div class="field">
                <label>标题 <span class="req">*</span></label>
                <input v-model="title" class="input" placeholder="一句话说明本次变更目的" />
              </div>

              <div style="display: flex; gap: 12px">
                <div class="field" style="flex: 1">
                  <label>目标数据源 / 库 <span class="req">*</span></label>
                  <select v-model="ds" class="select" @change="onDsChange">
                    <option v-for="d in dsList" :key="d.name" :value="d.name">
                      {{ d.name }} / {{ d.db }}（{{ d.tier }} {{ d.tierName }}）
                    </option>
                  </select>
                </div>
                <div class="field" style="flex: 1">
                  <label>期望执行时间</label>
                  <select v-model="expectWhen" class="select">
                    <option>审核全部通过后，由我点击执行</option>
                    <option>今日 22:00 低峰执行（P1）</option>
                  </select>
                </div>
              </div>

              <div class="field">
                <label>
                  审核人 <span class="req">*</span>
                  <span style="color: var(--text-3); font-weight: 400">
                    　来自该数据源配置的可选审核人 · 可多选：多人 = 会签，须全部通过后才可执行；任一驳回即终态
                  </span>
                </label>
                <div style="display: flex; flex-wrap: wrap; gap: 8px">
                  <label
                    v-for="a in dsAuditors"
                    :key="a"
                    style="display: flex; align-items: center; gap: 6px; padding: 4px 10px; border: 1px solid var(--border-2); border-radius: 5px; cursor: pointer; font-size: 12.5px"
                    :style="
                      auditors.includes(a)
                        ? { borderColor: 'var(--primary)', background: 'var(--primary-bg)', color: 'var(--primary)' }
                        : undefined
                    "
                  >
                    <input type="checkbox" :checked="auditors.includes(a)" @change="toggleAuditor(a)" />
                    {{ a }}
                  </label>
                  <span v-if="!dsAuditors.length" style="color: var(--text-3); font-size: 12.5px">
                    该数据源未配置审核人，请先联系管理员
                  </span>
                </div>
                <div v-if="auditors.length > 1" style="margin-top: 6px; font-size: 12px; color: var(--amber)">
                  已选 {{ auditors.length }} 人 = 会签模式，须全部通过
                </div>
              </div>

              <div class="field">
                <label>变更 SQL <span class="req">*</span>　<span style="color: var(--text-3); font-weight: 400">支持多条，以 ; 分隔</span></label>
                <div class="editor" style="flex: none; height: 190px">
                  <SqlEditor v-model="sql" @run="runPrecheck" />
                </div>
              </div>

              <div class="field">
                <label>变更原因 <span class="req">*</span></label>
                <textarea v-model="reason" class="textarea" rows="3"></textarea>
              </div>
            </div>
          </div>
        </div>

        <div class="r">
          <div class="card precheck">
            <div class="card-title">
              服务端预检
              <button class="btn btn-sm sql-text-btn" :disabled="checking" @click="runPrecheck">
                {{ checking ? '预检中…' : '运行预检' }}
              </button>
            </div>
            <div class="card-body">
              <div v-if="!precheck" style="color: var(--text-3); padding: 20px 0; text-align: center">
                填写 SQL 后点击「运行预检」<br /><span style="font-size: 12px">服务端将重新解析 SQL（不信任客户端结论）</span>
              </div>
              <template v-else>
                <div class="blast" :class="precheck.level">
                  <div class="bh">可写集合</div>
                  <div class="bm">
                    <LevelBadge :level="precheck.level" />
                    <span class="num">{{ precheck.blast }}</span>
                    <span class="spacer"></span>
                    <span v-if="precheck.est != null" class="sub">预估 <b>{{ precheck.est.toLocaleString() }}</b> 行</span>
                  </div>
                  <div class="bw">判定依据：<b>{{ precheck.scope?.label || '—' }}</b></div>
                </div>

                <div v-for="(s, i) in precheck.stmts" :key="i" class="item" :class="s.readonly ? 'ok' : 'warn'">
                  <span class="badge" :class="s.readonly ? 'b-green' : 'b-amber'">{{ s.readonly ? '只读' : '变更' }}</span>
                  <div>
                    <b>{{ s.type }}</b> · <code style="font: 11.5px var(--mono)">{{ s.table || '—' }}</code>
                    <div style="font-size: 11.5px; color: var(--text-3)">{{ s.blast }}</div>
                  </div>
                </div>

                <div v-for="(h, i) in precheck.hits" :key="'h' + i" class="item" :class="h.sev === 'err' ? 'err' : h.sev === 'warn' ? 'warn' : 'ok'">
                  <b style="flex: none">{{ h.code }}</b><span>{{ h.text }}</span>
                </div>

                <div class="hit-strip" :class="hitGrant ? 'hit' : 'miss'">
                  <span class="ic">{{ hitGrant ? '✓' : '○' }}</span>
                  <div v-if="hitGrant">
                    <b>命中授权 {{ hitGrant.id }}</b> → 可免人工审批，提交后进入待执行
                  </div>
                  <div v-else>
                    未命中生效授权，提交后需人工审批
                    <span v-if="precheck.level === 'L1'">（L1 须二级审批）</span>
                  </div>
                </div>
              </template>
            </div>
          </div>

          <div class="card">
            <div class="card-body" style="display: flex; gap: 8px; justify-content: flex-end">
              <button class="btn" @click="router.push({ name: 'tickets' })">取消</button>
              <button class="btn" @click="toast('已保存草稿到本地（演示）')">存草稿</button>
              <button class="btn btn-primary" :disabled="submitting" @click="submit">
                {{ submitting ? '提交中…' : '提交审核' }}
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- 高危二次确认 -->
    <AppModal :show="confirmShow" title="高危变更二次确认" title-color="var(--red)" @close="confirmShow = false">
      <div>
        本次变更被判定为 <LevelBadge :level="precheck?.level || 'L1'" />，可写集合 <b>{{ precheck?.blast }}</b>。
      </div>
      <div style="margin-top: 6px">提交后将通知以下审核人会签（须全部通过，任一驳回即终态）：</div>
      <div style="margin-top: 6px">
        <span v-for="a in auditors" :key="a" class="badge b-amber" style="margin-right: 6px">{{ a }}</span>
      </div>
      <div class="risk-line risk-HIGH" style="margin-top: 10px">
        <b style="flex: none">注意</b>
        <span>L1 工单执行前会强制备份；请确认可写集合范围与变更窗口已与审核人沟通一致。</span>
      </div>
      <template #footer>
        <button class="btn" @click="confirmShow = false">再检查一下</button>
        <button class="btn btn-danger" @click="doSubmit">确认提交</button>
      </template>
    </AppModal>
  </section>
</template>
