<script setup lang="ts">
/**
 * TicketDetailView · 工单详情（接真实服务端 /api/v1/tickets/{ticketNo}）
 *
 * 关键语义：
 *  - APPROVED = 审核已全部通过，**等待提交人点击执行**（不是已执行）
 *  - FAILED = 执行失败，提交人可直接重试（无需重新审批）；重新提审作为可选路径保留
 *  - 只有提交人能点「立即执行 / 重新执行」，执行由服务端变更账号完成
 *  - 会签：任一驳回即终态，其余审核人转 SKIPPED
 *  - 驳回时「意见」与「归因」都必填（服务端二次校验，不只靠前端禁用按钮）
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppModal from '@/components/AppModal.vue'
import CaliberDiffTable, { CALIBER_OP_TEXT } from '@/components/CaliberDiffTable.vue'
import DsTierBadge from '@/components/DsTierBadge.vue'
import NiceSelect, { type NiceOption } from '@/components/NiceSelect.vue'
import ResubmitTicketModal from '@/components/ResubmitTicketModal.vue'
import SecLevelBadge from '@/components/SecLevelBadge.vue'
import SqlBlock from '@/components/SqlBlock.vue'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/composables/useToast'
import { secLevelRank } from '@/api/admin'
import ticketApi, {
  APPROVER_STATUS,
  EXEC_STATUS,
  FLOW_ACTION,
  REJECT_REASONS,
  RULE_LABEL,
  STMT_CLASS,
  TICKET_STATUS,
  type FlowItem,
  type TicketView,
} from '@/api/ticket'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const t = ref<TicketView | null>(null)
const flow = ref<FlowItem[]>([])
const loading = ref(true)

/** 重新提审弹窗（V1.4：可改语句 / 换审核人 / 先看新判定） */
const resubmitShow = ref(false)
const busy = ref(false)

const ticketNo = computed(() => String(route.params.no || ''))

async function load() {
  loading.value = true
  try {
    const [view, fl] = await Promise.all([ticketApi.detail(ticketNo.value), ticketApi.flow(ticketNo.value)])
    t.value = view
    flow.value = fl
  } catch (e) {
    t.value = null
    flow.value = []
    toast(e instanceof Error ? e.message : '工单加载失败', 'warn')
  } finally {
    loading.value = false
  }
}
onMounted(load)

/* ---------------- 派生状态 ---------------- */

/** 服务端返回的 submitter.userId 与我的 userId 比较；登录态里没有 userId，用姓名 + 审批行反推 */
const isSubmitter = computed(() => {
  if (!t.value || !auth.currentUser) return false
  return t.value.submitter.name === auth.currentUser.name
})

/** 我在本单的审批行（后端已按 userId 精确匹配，这里靠姓名定位展示用） */
const myApprover = computed(() => {
  if (!t.value || !auth.currentUser) return null
  return t.value.approvers.find((a) => a.name === auth.currentUser!.name) || null
})

const canApprove = computed(
  () => !!t.value && t.value.status === 'PENDING' && myApprover.value?.status === 'PENDING',
)
/**
 * 运维报备（OPS）/ 口径审核（CALIBER）/ 计算参数审核（CALC_PARAM）没有执行环节：
 * 审批通过即完成，不能再点「立即执行」。
 */
const isOps = computed(() => t.value?.bizType === 'OPS')
const isCaliber = computed(() => t.value?.bizType === 'CALIBER')
const isCalcParam = computed(() => t.value?.bizType === 'CALC_PARAM')
const isAuditOnly = computed(() => isOps.value || isCaliber.value || isCalcParam.value)
/**
 * 口径审核（CALIBER）申请内容：来自 `ticket.ops_payload` 快照。
 *
 * <p>该工单没有 `ticket_sql` 行，审核人要判断「改得对不对」必须先看到口径内容，
 * 所以详情页直接展示字段级「变更前 → 变更后」（与审计页共用 `CaliberDiffTable`）。
 */
const caliberOpText = computed(() => CALIBER_OP_TEXT[String(t.value?.opsPayload?.op || '')] || '口径审核')
const caliberMetricName = computed(() => String(t.value?.opsPayload?.metricName || ''))
/** 待执行（APPROVED）可执行；执行失败（FAILED）允许提交人直接重试，无需重新审批 */
const canExecute = computed(
  () => !!t.value && !isAuditOnly.value && ['APPROVED', 'FAILED'].includes(t.value.status) && isSubmitter.value,
)
const canCancel = computed(
  () => !!t.value && ['PENDING', 'APPROVED'].includes(t.value.status) && isSubmitter.value,
)
const canResubmit = computed(() => !!t.value && t.value.status === 'FAILED' && isSubmitter.value)
const canRevoke = computed(
  () => !!t.value && auth.hasPerm('cfg') && !t.value.revokedAt && t.value.status !== 'DRAFT',
)

const statusOf = (s?: string | null) => (s && TICKET_STATUS[s]) || { t: s || '—', c: 'gray' }
/**
 * 状态展示。
 *
 * <p>OPS 报备审批通过 = 已归档留痕；CALIBER / CALC_PARAM 审批通过 = 已自动落库生效——
 * 三者都没有「待执行」环节，沿用通用 APPROVED 文案会让人以为还需要点执行。
 */
const statusBadge = computed(() => {
  if (t.value?.status === 'APPROVED') {
    if (isOps.value) return { t: '已归档', c: 'green' }
    if (isCaliber.value || isCalcParam.value) return { t: '已生效', c: 'green' }
  }
  return statusOf(t.value?.status)
})
/** 流转记录里的状态文案：OPS / CALIBER / CALC_PARAM 审批通过就是终态，不能显示成「待执行」 */
const flowStatusOf = (s?: string | null) => {
  if (s === 'APPROVED') {
    if (isOps.value) return { t: '已归档', c: 'green' }
    if (isCaliber.value || isCalcParam.value) return { t: '已生效', c: 'green' }
  }
  return statusOf(s)
}
const classOf = (s?: string | null) => (s && STMT_CLASS[s]) || { t: s || '—', c: 'gray' }
const execOf = (s?: string | null) => (s && EXEC_STATUS[s]) || { t: s || '—', c: 'gray' }
const approverOf = (s?: string | null) => (s && APPROVER_STATUS[s]) || { t: s || '—', c: 'gray' }

const ruleText = (code: string) => RULE_LABEL[code] || code

/**
 * 整单命中最高表级敏感等级（L1~L4 / null）。
 *
 * 后端 TicketView 只下发逐条 sqls[].securityLevel（提交时快照），
 * 整单取最严在前端汇总，不再额外请求。
 */
const ticketSecLevel = computed(() => {
  let top: string | null = null
  for (const s of t.value?.sqls || []) {
    if (s.securityLevel && secLevelRank(s.securityLevel) > secLevelRank(top)) top = s.securityLevel
  }
  return top
})

/* ---------------- 审批 ---------------- */

const approveShow = ref(false)
const opinion = ref('')
const rejectReason = ref('')

/** 驳回归因选项（空值 = 未选，服务端要求驳回时必填） */
const rejectOptions = computed<NiceOption[]>(() => REJECT_REASONS.map((r) => ({ value: r.v, label: r.t })))

function openApprove() {
  opinion.value = ''
  rejectReason.value = ''
  approveShow.value = true
}

async function doApprove(decision: 'APPROVED' | 'REJECTED') {
  if (decision === 'REJECTED') {
    if (!opinion.value.trim()) return toast('驳回必须填写审批意见', 'warn')
    if (!rejectReason.value) return toast('驳回必须选择归因', 'warn')
  }
  busy.value = true
  try {
    await ticketApi.approve(ticketNo.value, decision, opinion.value.trim() || undefined, rejectReason.value || undefined)
    approveShow.value = false
    await load()
    toast(decision === 'APPROVED' ? '已通过' : '已驳回（会签终止）')
  } catch (e) {
    toast(e instanceof Error ? e.message : '审批失败', 'warn')
  } finally {
    busy.value = false
  }
}

/* ---------------- 执行 / 取消 / 重提 / 撤销放行 ---------------- */

async function doExecute() {
  busy.value = true
  try {
    const r = await ticketApi.execute(ticketNo.value)
    await load()
    if (r.status === 'SUCCESS') toast('执行成功')
    else if (r.status === 'FAILED') toast('执行失败：' + (r.errorMsg || '未知原因'), 'warn')
    else toast('已提交执行，状态：' + (TICKET_STATUS[r.status]?.t || r.status))
  } catch (e) {
    toast(e instanceof Error ? e.message : '执行失败', 'warn')
  } finally {
    busy.value = false
  }
}

async function doCancel() {
  busy.value = true
  try {
    await ticketApi.cancel(ticketNo.value)
    await load()
    toast('工单已取消')
  } catch (e) {
    toast(e instanceof Error ? e.message : '取消失败', 'warn')
  } finally {
    busy.value = false
  }
}

async function doResubmit() {
  // 重新提审改为弹窗（可修正语句 / 换审核人 / 先看新判定），
  // 弹窗提交成功后会回调 onResubmitted 刷新详情。
  resubmitShow.value = true
}

/** 弹窗内提交完成：关窗 + 用返回值直接刷新（省一次往返） */
function onResubmitted(fresh: TicketView) {
  resubmitShow.value = false
  if (fresh) t.value = fresh
  toast('已重新提审，会签进度已重置')
}

const revokeShow = ref(false)
const revokeReason = ref('')

async function doRevoke() {
  busy.value = true
  try {
    await ticketApi.revokeWhitelist(ticketNo.value, revokeReason.value.trim() || undefined)
    revokeShow.value = false
    revokeReason.value = ''
    await load()
    toast('已撤销该工单的语句放行资格（工单状态不变）')
  } catch (e) {
    toast(e instanceof Error ? e.message : '撤销失败', 'warn')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <section id="pg-detail" class="page on">
    <div class="detail-wrap">
      <div v-if="loading" class="loading-cell"><span class="spinner"></span>加载中…</div>

      <template v-else-if="t">
        <!-- 头部 -->
        <div class="d-head">
          <div style="min-width: 0">
            <div class="no">{{ t.ticketNo }}</div>
            <h3>{{ t.title }}</h3>
            <div class="meta">
              <span><span class="badge" :class="'b-' + statusBadge.c">{{ statusBadge.t }}</span></span>
              <span>数据源：<b>{{ t.dsName || '未指定数据源' }}</b> <DsTierBadge :tier="t.dsTier" short style="margin-left: 4px" /></span>
              <span>提交人：<b>{{ t.submitter.name || '—' }}</b></span>
              <span>创建：{{ t.createdAt }}</span>
              <span>
                语句等级：<span class="badge" :class="'b-' + classOf(t.stmtClass).c">{{ classOf(t.stmtClass).t }}</span>
              </span>
              <span v-if="t.isFullTable"><span class="badge b-red">全表变更</span></span>
              <span v-if="t.revokedAt"><span class="badge b-gray">放行已撤销</span></span>
            </div>
          </div>
          <div class="actions">
            <button v-if="canApprove" class="btn btn-primary" :disabled="busy" @click="openApprove">审批</button>
            <button v-if="canExecute" class="btn btn-primary" :disabled="busy" @click="doExecute">
              {{ t.status === 'FAILED' ? '▶ 重新执行' : '▶ 立即执行' }}
            </button>
            <button v-if="canResubmit" class="btn" :disabled="busy" @click="doResubmit">重新提审</button>
            <button v-if="canRevoke" class="btn" :disabled="busy" @click="revokeShow = true">撤销放行</button>
            <button v-if="canCancel" class="btn" :disabled="busy" @click="doCancel">取消工单</button>
            <button class="btn" @click="router.push({ name: 'tickets' })">返回列表</button>
          </div>
        </div>

        <!-- 待执行横幅 -->
        <div v-if="t.status === 'APPROVED' && isOps" class="hit-strip hit" style="margin-bottom: 0">
          <span class="ic">✓</span>
          <div>
            审核已全部通过，本次运维操作报备已归档至「运维审计 → 运维留痕」。
            运维报备工单<b>没有执行环节</b>，无需点击执行。
          </div>
        </div>
        <div v-else-if="t.status === 'APPROVED' && isCaliber" class="hit-strip hit" style="margin-bottom: 0">
          <span class="ic">✓</span>
          <div>
            审核已全部通过，本次指标口径已<b>自动落库生效</b>，并正在异步推送 OpenMetadata。
            口径审核工单<b>没有执行环节</b>，无需点击执行。
          </div>
        </div>
        <div v-else-if="t.status === 'APPROVED' && isCalcParam" class="hit-strip hit" style="margin-bottom: 0">
          <span class="ic">✓</span>
          <div>
            审核已全部通过，本次计算参数已<b>自动落库生效</b>（新增 / 修改 / 删除已作用于台账）。
            计算参数审核工单<b>没有执行环节</b>，无需点击执行。
          </div>
        </div>
        <div v-else-if="t.status === 'APPROVED'" class="hit-strip hit" style="margin-bottom: 0">
          <span class="ic">✓</span>
          <div>
            审核已全部通过，等待提交人点击执行。
            <template v-if="isSubmitter">
              你是提交人，请确认变更窗口后点击「▶ 立即执行」（执行由服务端变更账号完成）。
            </template>
            <template v-else> 等待 {{ t.submitter.name || '提交人' }} 在客户端点击执行。 </template>
          </div>
        </div>

        <!-- 执行失败横幅 -->
        <div v-if="t.status === 'FAILED'" class="hit-strip miss" style="margin-bottom: 0">
          <span class="ic">!</span>
          <div>
            执行失败：{{ t.errorMsg || '未知原因' }}
            <template v-if="isSubmitter">
              　执行失败后可直接重试，无需重新审批；如需重新走会签，可点「重新提审」（会签进度将重置）。
            </template>
          </div>
        </div>

        <div class="d-grid">
          <!-- 左列 -->
          <div class="l">
            <!-- 运维报备（OPS）：内容主体是自然语言描述，没有可执行语句 -->
            <div v-if="isOps" class="card">
              <div class="card-title">运维操作报备 <span class="sub">审批通过即归档留痕，无执行环节</span></div>
              <div class="card-body" style="font-size: 12.5px; line-height: 1.7; color: var(--text-2)">
                本条为运维操作报备工单，操作内容见下方「变更原因」。
                审批通过后自动归档到「运维审计」模块；如需查看操作留痕，请前往该模块检索本工单号。
              </div>
            </div>
            <!-- 口径审核（CALIBER）：无 ticket_sql 行，内容全在 ops_payload 快照里（审批前必须可见） -->
            <div v-else-if="isCaliber" class="card cal-card">
              <div class="card-title">
                指标口径内容
                <span class="sub">审批通过后自动落库并推 OM，无执行环节</span>
              </div>
              <div class="card-body">
                <div class="cal-meta">
                  <span>操作类型：<b>{{ caliberOpText }}</b></span>
                  <span v-if="caliberMetricName">指标：<b>{{ caliberMetricName }}</b></span>
                </div>
                <CaliberDiffTable :payload="t.opsPayload" fill />
                <div class="cal-foot">
                  快照取自提交时的申请内容；口径台账在会签全部通过后才落库，驳回则数据不变。
                  <template v-if="t.opsPayload?.op === 'UPDATE'">
                    「变更前」为「—」的字段表示当时未纳入快照（历史工单）。
                  </template>
                </div>
              </div>
            </div>
            <!-- 计算参数审核（CALC_PARAM，V22）：与指标口径同构，但不推 OM -->
            <div v-else-if="isCalcParam" class="card">
              <div class="card-title">计算参数交叉审核 <span class="sub">通过后自动落库，无执行环节</span></div>
              <div class="card-body" style="font-size: 12.5px; line-height: 1.7; color: var(--text-2)">
                本条为计算参数审核工单（新增 / 修改 / 删除）。审批通过后服务端自动写入计算参数台账
                并写字段级审计（不推 OpenMetadata）；驳回则数据不变。
                变更明细：{{ t.reason || '—' }}
              </div>
            </div>
            <div v-else class="card">
              <div class="card-title">
                变更 SQL
                <span class="sub">共 {{ t.sqls.length }} 条 · 服务端逐条执行并回填影响行数</span>
              </div>
              <div class="card-body">
                <div
                  v-for="s in t.sqls"
                  :key="s.seqNo"
                  class="sql-item"
                  :class="{ failed: s.execStatus === 'FAILED', skipped: s.execStatus === 'SKIPPED' }"
                >
                  <div class="hd">
                    <span class="badge b-blue">{{ s.statementType }}</span>
                    <span class="badge" :class="'b-' + classOf(s.stmtClass).c">{{ classOf(s.stmtClass).t }}</span>
                    <span style="color: var(--text-3)">表 <code>{{ s.targetTable }}</code></span>
                    <span v-if="!s.hasWhere && !s.whereNotApplicable" class="badge b-red">无 WHERE</span>
                    <span v-if="s.whereNotApplicable" class="badge b-gray">无需 WHERE</span>
                    <span v-if="s.isTautology" class="badge b-red">恒真谓词</span>
                    <!-- 表级敏感等级（提交时快照）：命中敏感表时会抬高审批要求 -->
                    <SecLevelBadge :level="s.securityLevel" />
                    <span v-for="r in s.dangerRuleCodes" :key="r" class="badge b-amber" :title="ruleText(r)">{{ r }}</span>
                    <span class="badge" :class="'b-' + execOf(s.execStatus).c">
                      {{ execOf(s.execStatus).t }}
                      <template v-if="s.execStatus === 'SUCCESS'"> · 影响 {{ s.affectedRows ?? 0 }} 行</template>
                      <template v-if="s.durationMs != null"> · {{ s.durationMs }}ms</template>
                    </span>
                  </div>
                  <!-- 长 SQL 折叠到 260px，超高时出现「查看完整 SQL（N 行）」按钮，点击弹窗看全文 -->
                  <SqlBlock
                    :sql="s.sqlText"
                    :max-height="260"
                    :title="`完整 SQL · 第 ${s.seqNo} 条`"
                    :meta="`${s.statementType} · 表 ${s.targetTable || '—'} · ${execOf(s.execStatus).t}`"
                  />
                  <!-- 执行失败 / 未执行：错误码与全文单独成块；语句模板不再展示（对使用者无意义） -->
                  <div v-if="s.errorMsg" class="sql-error" :class="{ skipped: s.execStatus === 'SKIPPED' }">
                    <div class="sql-error-hd">
                      <span class="ic">!</span>
                      <span>{{ s.execStatus === 'SKIPPED' ? '未执行' : '执行失败' }}</span>
                      <code v-if="s.errorCode">{{ s.errorCode }}</code>
                    </div>
                    <div class="sql-error-msg">{{ s.errorMsg }}</div>
                  </div>
                </div>
              </div>
            </div>

            <div class="card">
              <div class="card-title">变更原因</div>
              <div class="card-body" style="font-size: 12.5px; line-height: 1.7; color: var(--text-2)">
                {{ t.reason }}
                <div v-if="t.expectExecAt" style="margin-top: 8px; color: var(--text-3); font-size: 12px">
                  期望执行时间：{{ t.expectExecAt }}
                </div>
              </div>
            </div>

            <div class="card">
              <div class="card-title">流转记录 <span class="sub">数据源为审计变更日志，不可篡改</span></div>
              <div class="card-body">
                <div v-if="!flow.length" style="color: var(--text-3); font-size: 12.5px">暂无记录</div>
                <div class="timeline">
                  <div
                    v-for="f in flow"
                    :key="f.seqNo + '-' + f.eventTime"
                    class="tl-item"
                    :class="f.action === 'REJECT' || f.action === 'EXEC_FAIL' ? 'err' : 'ok'"
                  >
                    <div class="tl-dot"></div>
                    <div class="tl-body">
                      <b>{{ FLOW_ACTION[f.action] || f.action }}</b>
                      <span class="t">
                        　{{ f.eventTime }}
                        <template v-if="f.operatorName"> · {{ f.operatorName }}</template>
                        <template v-else> · 系统</template>
                        <template v-if="f.fromValue || f.toValue">
                          　{{ flowStatusOf(f.fromValue).t }} → {{ flowStatusOf(f.toValue).t }}
                        </template>
                      </span>
                      <div v-if="f.detail" class="note">{{ f.detail }}</div>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <!-- 右列 -->
          <div class="r">
            <div class="card">
              <div class="card-title">判定快照 <span class="sub">提交时写入，之后不重算</span></div>
              <div class="card-body info-list">
                <div class="row">
                  <span class="k">语句等级</span>
                  <span class="v">
                    <span class="badge" :class="'b-' + classOf(t.stmtClass).c">{{ classOf(t.stmtClass).t }}</span>
                  </span>
                </div>
                <div class="row">
                  <span class="k">审批要求</span>
                  <span class="v">
                    {{ t.minApprovers === 0 ? '免审批（直接待执行）' : t.minApprovers + ' 人' }}
                    <template v-if="t.requireOwner">· 须含数据 Owner</template>
                  </span>
                </div>
                <div class="row">
                  <span class="k">全表变更</span>
                  <span class="v">{{ t.isFullTable ? '是' : '否' }}</span>
                </div>
                <div v-if="ticketSecLevel" class="row">
                  <span class="k">涉敏感表</span>
                  <span class="v">
                    <SecLevelBadge :level="ticketSecLevel" full />
                    <span style="color: var(--text-3); font-size: 11.5px; margin-left: 6px">
                      审批要求按表级就严
                    </span>
                  </span>
                </div>
                <div class="row">
                  <span class="k">执行批次</span>
                  <span class="v">{{ t.execBatchNo }}</span>
                </div>
                <div v-if="t.submittedAt" class="row">
                  <span class="k">提交</span><span class="v">{{ t.submittedAt }}</span>
                </div>
                <!--
                  只展示与当前状态相符的时间：重新提审后 approvedAt/executedAt 会被清空，
                  但修复前产生的历史工单仍有旧值，前端按状态兜底，避免「待审核」旁边挂着「已通过」误导审批人。
                -->
                <div v-if="t.approvedAt && t.status !== 'PENDING'" class="row">
                  <span class="k">通过</span><span class="v">{{ t.approvedAt }}</span>
                </div>
                <div v-if="t.executedAt && ['SUCCESS', 'FAILED'].includes(t.status)" class="row">
                  <span class="k">执行</span><span class="v">{{ t.executedAt }}</span>
                </div>
                <div v-if="t.revokedAt" class="row">
                  <span class="k">撤销放行</span><span class="v">{{ t.revokedAt }}</span>
                </div>
              </div>
            </div>

            <div class="card">
              <div class="card-title">
                会签进度
                <span class="sub">{{ t.approvers.length ? t.approvers.length + ' 位审核人' : '免审批 / 无审核人' }}</span>
              </div>
              <div class="card-body">
                <div v-if="!t.approvers.length" style="color: var(--text-3); font-size: 12.5px">
                  {{ t.minApprovers === 0 ? '该工单免审批，无人工审核人' : '—' }}
                </div>
                <div v-for="a in t.approvers" :key="a.userId" class="info-list" style="margin-bottom: 6px">
                  <div class="row" style="border-bottom: 0">
                    <span class="k" style="width: 84px">{{ a.name || a.userId }}</span>
                    <span class="v">
                      <span class="badge" :class="'b-' + approverOf(a.status).c">{{ approverOf(a.status).t }}</span>
                      <span
                        v-if="a.auditorKind === 'OWNER'"
                        class="badge b-purple"
                        style="margin-left: 4px"
                      >Owner</span>
                      <span v-if="a.actedAt" style="color: var(--text-3); font-size: 11.5px">　{{ a.actedAt }}</span>
                      <div v-if="a.opinion" style="color: var(--text-2); font-size: 12px; margin-top: 2px">
                        {{ a.opinion }}
                        <span v-if="a.rejectReasonCode" style="color: var(--text-3)">
                          （{{ REJECT_REASONS.find((r) => r.v === a.rejectReasonCode)?.t || a.rejectReasonCode }}）
                        </span>
                      </div>
                    </span>
                  </div>
                </div>
                <div style="color: var(--text-3); font-size: 11.5px; margin-top: 6px">
                  <template v-if="isOps">
                    会签规则：须全部通过才归档留痕；任一驳回即终态，其余审核人转为已跳过。
                  </template>
                  <template v-else-if="isCaliber">
                    会签规则：须全部通过才自动落库；任一驳回即终态，其余审核人转为已跳过。
                  </template>
                  <template v-else-if="isCalcParam">
                    会签规则：须全部通过才自动落库；任一驳回即终态，其余审核人转为已跳过。
                  </template>
                  <template v-else>
                    会签规则：须全部通过才进入「待执行」；任一驳回即终态，其余审核人转为已跳过。
                  </template>
                </div>
              </div>
            </div>
          </div>
        </div>
      </template>

      <div v-else class="loading-cell">工单不存在或无权限查看</div>
    </div>

    <!-- 审批弹窗 -->
    <AppModal :show="approveShow" title="审批工单" @close="approveShow = false">
      <div v-if="t" style="margin-bottom: 10px; font-size: 12.5px">
        {{ t.ticketNo }} · {{ t.title }}　
        <span class="badge" :class="'b-' + classOf(t.stmtClass).c">{{ classOf(t.stmtClass).t }}</span>
        <template v-if="isOps">运维操作报备 · 审批通过即归档留痕</template>
        <template v-else-if="isCaliber">指标口径审核 · 通过后自动落库并推 OM</template>
        <template v-else-if="isCalcParam">计算参数审核 · 通过后自动落库（不推 OM）</template>
        <template v-else>共 {{ t.sqls.length }} 条语句</template>
      </div>
      <div class="field" style="margin-bottom: 8px">
        <label>审批意见 <span class="req">*</span>（驳回时必填）</label>
        <textarea v-model="opinion" class="textarea" rows="3" placeholder="填写审批意见，会随工单流转记录留存"></textarea>
      </div>
      <div class="field" style="margin-bottom: 8px">
        <label>驳回归因 <span class="req">*</span>（仅驳回时必填）</label>
        <NiceSelect
          v-model="rejectReason"
          :options="rejectOptions"
          placeholder="请选择"
          empty-text="（无可选归因）"
        />
      </div>
      <div style="color: var(--text-3); font-size: 12px">
        会签模式：须<b>全部</b>审核人通过；<b>任一驳回即终态</b>。
        <template v-if="isOps">审批通过后自动归档到运维留痕，<b>无执行环节</b>。</template>
        <template v-else-if="isCaliber">审批通过后自动落库并推送 OpenMetadata，<b>无执行环节</b>。</template>
        <template v-else-if="isCalcParam">审批通过后自动落库到计算参数台账，<b>无执行环节</b>。</template>
        <template v-else>全部通过后工单进入「待执行」，由提交人在客户端点击执行。</template>
      </div>
      <template #footer>
        <button class="btn" :disabled="busy" @click="approveShow = false">取消</button>
        <button class="btn btn-danger" :disabled="busy" @click="doApprove('REJECTED')">驳回</button>
        <button class="btn btn-primary" :disabled="busy" @click="doApprove('APPROVED')">通过</button>
      </template>
    </AppModal>

    <!-- 撤销放行弹窗 -->
    <AppModal :show="revokeShow" title="撤销语句放行" title-color="var(--amber)" @close="revokeShow = false">
      <div class="scope-box">
        <div class="t">撤销后该工单带来的「同模板免审」资格失效</div>
        <div>
          影响：提交人 <b>{{ t?.submitter.name || '—' }}</b> 再次提交相同模板语句时需重新走审批。
          <br /><b>工单状态不变</b> —— 撤销的是放行资格，不是工单本身。
        </div>
      </div>
      <div class="field" style="margin-top: 10px">
        <label>撤销原因</label>
        <input v-model="revokeReason" class="input" placeholder="写入审计日志，如：该语句已不再需要免审" />
      </div>
      <template #footer>
        <button class="btn" :disabled="busy" @click="revokeShow = false">取消</button>
        <button class="btn btn-primary" :disabled="busy" @click="doRevoke">确认撤销</button>
      </template>
    </AppModal>

    <!-- 重新提审弹窗（V1.4：可改语句 / 换审核人 / 先看新判定） -->
    <ResubmitTicketModal
      :show="resubmitShow"
      :ticket="t"
      @close="resubmitShow = false"
      @done="onResubmitted"
    />
  </section>
</template>

<style scoped>
/* ---------- 一屏显示：详情页外层不再滚动 ----------
   全局 .detail-wrap 是 overflow:auto，窗口矮于内容时整页出现滚动条。
   这里改为固定高度布局：页头 / 横幅固定，.d-grid 吃掉剩余高度，
   溢出只发生在列内（左列 / 右列各自滚动），口径表格再在卡片内滚动。 */
.detail-wrap {
  overflow: hidden;
}
.detail-wrap > * {
  flex: none;
}
.d-grid {
  flex: 1;
  min-height: 0;
  align-items: stretch;
}
.d-grid .l,
.d-grid .r {
  min-height: 0;
  overflow: auto;
}

/* 口径审核卡片：撑满左列剩余高度，内容表格自己滚（.cal-scroll.fill） */
.cal-card {
  flex: 1 1 auto;
  min-height: 240px;
  display: flex;
  flex-direction: column;
}
.cal-card > .card-title {
  flex: none;
}
.cal-card > .card-body {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

/* 口径审核内容：操作类型 / 指标名 / 变更明细与下方 diff 表之间留出呼吸感 */
.cal-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 16px;
  margin-bottom: 8px;
  font-size: 12.5px;
  color: var(--text-2);
  flex: none;
}
.cal-foot {
  margin-top: 6px;
  font-size: 11.5px;
  color: var(--text-3);
  flex: none;
}

/* 失败语句：红色边线 + 浅红表头，和正常语句拉开区分 */
.sql-item.failed {
  border-color: #f0bcbc;
}
.sql-item.failed .hd {
  background: #fdf4f4;
  border-bottom-color: #f0c8c8;
}
/* 因前序失败被跳过：中性灰，不跟着标红 */
.sql-item.skipped {
  border-color: #e2e5e9;
}
.sql-item.skipped .hd {
  background: #fafbfc;
}

/* 执行失败：错误码 + 错误全文单独成块（替换原来与模板混排的一行文本） */
.sql-error {
  margin: 8px 10px 10px;
  padding: 8px 10px;
  border: 1px solid #f0c8c8;
  border-radius: 6px;
  background: var(--red-bg);
}
.sql-error-hd {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  font-weight: 600;
  color: var(--red);
}
.sql-error-hd .ic {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  border-radius: 50%;
  background: var(--red);
  color: #fff;
  font-size: 11px;
  font-weight: 700;
  flex: none;
}
.sql-error-hd code {
  padding: 0 5px;
  border: 1px solid #f0c8c8;
  border-radius: 4px;
  background: #fff;
  font: 11.5px var(--mono);
  color: var(--red);
}
.sql-error-msg {
  margin-top: 4px;
  font-size: 12.5px;
  line-height: 1.65;
  color: #992c2c;
  word-break: break-word;
  white-space: pre-wrap;
}
/* 未执行（SKIPPED）：中性灰，避免与真正的执行错误混淆 */
.sql-error.skipped {
  border-color: #e2e5e9;
  background: #f9fafb;
}
.sql-error.skipped .sql-error-hd {
  color: var(--text-2);
}
.sql-error.skipped .sql-error-hd .ic {
  background: #9aa4b2;
}
.sql-error.skipped .sql-error-hd code {
  border-color: #e2e5e9;
  color: var(--text-2);
}
.sql-error.skipped .sql-error-msg {
  color: var(--text-2);
}
</style>
