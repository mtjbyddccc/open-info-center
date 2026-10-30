<script setup lang="ts">
/**
 * TicketDetailView · 工单详情（含会签进度、执行结果、备份与回滚）
 *
 * 关键语义（V1.1）：
 *  - APPROVED = 审核已全部通过，**等待提交人点击执行**（不是已执行）
 *  - 只有提交人能点「立即执行」，执行仍由服务端变更账号完成
 *  - 会签：任一驳回即终态，其余审核人不再需要审
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppModal from '@/components/AppModal.vue'
import LevelBadge from '@/components/LevelBadge.vue'
import { useAuthStore } from '@/stores/auth'
import { useCounterStore } from '@/stores/counter'
import { toast } from '@/composables/useToast'
import api from '@/mock/api'
import { RISK, ST } from '@/mock/seed'
import type { Ticket } from '@/types'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const counter = useCounterStore()

const t = ref<Ticket | null>(null)
const loading = ref(true)

async function load() {
  loading.value = true
  t.value = await api.ticket.get(route.params.no as string)
  loading.value = false
}
onMounted(load)

/* ---------------- 派生状态 ---------------- */
const me = computed(() => auth.currentUser?.name || '')
const canApprove = computed(
  () => !!t.value && t.value.status === 'PENDING' && t.value.auditors.includes(me.value) && !t.value.approvals[me.value],
)
const canExecute = computed(() => !!t.value && t.value.status === 'APPROVED' && t.value.submitter === me.value)
const canCancel = computed(
  () => !!t.value && ['PENDING', 'APPROVED'].includes(t.value.status) && t.value.submitter === me.value,
)
const canResubmit = computed(() => !!t.value && t.value.status === 'FAILED' && t.value.submitter === me.value)
const canRollback = computed(() => !!t.value && t.value.status === 'SUCCESS' && !!t.value.backup)

const signProgress = computed(() => {
  if (!t.value) return []
  return t.value.auditors.map((a) => ({
    name: a,
    state: t.value!.approvals[a]?.r === 'ok' ? 'ok' : t.value!.approvals[a]?.r === 'no' ? 'no' : 'wait',
    note: t.value!.approvals[a]?.note || '',
    at: t.value!.approvals[a]?.at || '',
  }))
})

/* ---------------- 审批 ---------------- */
const approveShow = ref(false)
const opinion = ref('')

function openApprove() {
  opinion.value = ''
  approveShow.value = true
}

async function doApprove(decision: 'APPROVED' | 'REJECTED') {
  if (!opinion.value.trim()) return toast('审批意见必填', 'warn')
  try {
    t.value = await api.ticket.approve(t.value!.no, me.value, decision, opinion.value.trim())
    approveShow.value = false
    await counter.refresh()
    toast(decision === 'APPROVED' ? '已通过' : '已驳回（会签终止）')
  } catch (e: any) {
    toast(e.message, 'warn')
  }
}

/* ---------------- 执行 / 取消 / 重提 ---------------- */
async function doExecute() {
  try {
    t.value = await api.ticket.execute(t.value!.no, auth.currentUser!)
    toast('执行成功 · 已通知提交人与审核人')
  } catch (e: any) {
    toast(e.message, 'warn')
  }
}

async function doCancel() {
  try {
    t.value = await api.ticket.cancel(t.value!.no, auth.currentUser!)
    await counter.refresh()
    toast('工单已取消')
  } catch (e: any) {
    toast(e.message, 'warn')
  }
}

async function doResubmit() {
  try {
    t.value = await api.ticket.resubmit(t.value!.no, auth.currentUser!)
    await counter.refresh()
    toast('已重新提审，会签进度已重置')
  } catch (e: any) {
    toast(e.message, 'warn')
  }
}

/* ---------------- 一键回滚 ---------------- */
const rollbackShow = ref(false)
async function confirmRollback() {
  rollbackShow.value = false
  await api.audit.reportExport(auth.currentUser!, t.value!.ds, 'rollback', 0, 0)
  toast('回滚工单已创建（走单人快速审批通道）')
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
            <div class="no">{{ t.no }}</div>
            <h3>{{ t.title }}</h3>
            <div class="meta">
              <span><span class="badge" :class="'b-' + ST[t.status].c">{{ ST[t.status].t }}</span></span>
              <span>数据源：<b>{{ t.ds }}</b></span>
              <span>提交人：<b>{{ t.submitter }}</b></span>
              <span>创建：{{ t.createdAt }}</span>
              <span><span class="badge" :class="'b-' + RISK[t.risk].c">{{ RISK[t.risk].t }}</span></span>
              <span>等级：<LevelBadge :level="t.level" /></span>
            </div>
          </div>
          <div class="actions">
            <button v-if="canApprove" class="btn btn-primary" @click="openApprove">审批</button>
            <button v-if="canExecute" class="btn btn-primary" @click="doExecute">▶ 立即执行</button>
            <button v-if="canResubmit" class="btn" @click="doResubmit">重新提审</button>
            <button v-if="canRollback" class="btn btn-danger" @click="rollbackShow = true">↩ 一键回滚</button>
            <button v-if="canCancel" class="btn" @click="doCancel">取消工单</button>
            <button class="btn" @click="router.push({ name: 'tickets' })">返回列表</button>
          </div>
        </div>

        <!-- 待执行横幅：仅提交人可见可操作 -->
        <div v-if="t.status === 'APPROVED'" class="hit-strip hit" style="margin-bottom: 0">
          <span class="ic">✓</span>
          <div>
            审核已全部通过，等待提交人点击执行。
            <template v-if="t.submitter === me">
              你是提交人，请确认变更窗口后点击「▶ 立即执行」（执行仍由服务端变更账号完成）。
            </template>
            <template v-else> 等待 {{ t.submitter }} 在客户端点击执行。 </template>
          </div>
        </div>

        <div class="d-grid">
          <!-- 左列 -->
          <div class="l">
            <div class="card">
              <div class="card-title">变更 SQL <span class="sub">共 {{ t.sqls.length }} 条 · 服务端逐条执行并回填影响行数</span></div>
              <div class="card-body">
                <div v-for="(s, i) in t.sqls" :key="i" class="sql-item">
                  <div class="hd">
                    <span class="badge b-blue">{{ s.type }}</span>
                    <span>预估 {{ s.est }}</span>
                    <span v-if="s.exec" class="badge" :class="s.exec.status === 'SUCCESS' ? 'b-green' : s.exec.status === 'FAILED' ? 'b-red' : 'b-amber'">
                      {{
                        s.exec.status === 'SUCCESS'
                          ? `成功 · 影响 ${s.exec.rows ?? 0} 行 · ${s.exec.dur || ''}`
                          : s.exec.status === 'FAILED'
                            ? `失败 · ${s.exec.err || ''}`
                            : s.exec.status === 'RUN'
                              ? '执行中'
                              : '等待执行'
                      }}
                    </span>
                  </div>
                  <pre>{{ s.text }}</pre>
                </div>
              </div>
            </div>

            <div class="card">
              <div class="card-title">变更原因</div>
              <div class="card-body" style="font-size: 12.5px; line-height: 1.7; color: var(--text-2)">
                {{ t.reason }}
                <div style="margin-top: 8px; color: var(--text-3); font-size: 12px">期望执行时间：{{ t.expect }}</div>
              </div>
            </div>

            <div class="card">
              <div class="card-title">流转记录 <span class="sub">全生命周期，服务端记录不可篡改</span></div>
              <div class="card-body">
                <div class="timeline">
                  <div v-for="(f, i) in t.flow" :key="i" class="tl-item" :class="f.cls">
                    <div class="tl-dot"></div>
                    <div class="tl-body">
                      <b>{{ f.a }}</b>
                      <span class="t">　{{ f.t }} · {{ f.u }}</span>
                      <div v-if="f.note" class="note">{{ f.note }}</div>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <!-- 右列 -->
          <div class="r">
            <div class="card">
              <div class="card-title">可写集合</div>
              <div class="card-body">
                <div class="blast" :class="t.level">
                  <div class="bm" style="padding: 0">
                    <LevelBadge :level="t.level" />
                    <span class="num">{{ t.blast }}</span>
                  </div>
                </div>
                <div v-if="t.autoApproved" style="font-size: 12px; color: var(--green)">
                  命中授权 {{ t.grantId }} → 自动审批
                </div>
                <div v-if="t.risks.length" style="margin-top: 6px">
                  <span v-for="r in t.risks" :key="r" class="badge b-red" style="margin-right: 4px">{{ r }}</span>
                </div>
              </div>
            </div>

            <div class="card">
              <div class="card-title">
                会签进度
                <span class="sub">{{ signProgress.length ? `${signProgress.length} 位审核人` : '免审 / 无审核人' }}</span>
              </div>
              <div class="card-body">
                <div v-if="!signProgress.length" style="color: var(--text-3); font-size: 12.5px">
                  {{ t.autoApproved ? '命中授权自动审批，无人工审核人' : '—' }}
                </div>
                <div v-for="p in signProgress" :key="p.name" class="info-list" style="margin-bottom: 6px">
                  <div class="row" style="border-bottom: 0">
                    <span class="k" style="width: 60px">{{ p.name }}</span>
                    <span class="v">
                      <span
                        class="badge"
                        :class="p.state === 'ok' ? 'b-green' : p.state === 'no' ? 'b-red' : 'b-gray'"
                      >
                        {{ p.state === 'ok' ? '已通过' : p.state === 'no' ? '已驳回' : '待审批' }}
                      </span>
                      <span v-if="p.at" style="color: var(--text-3); font-size: 11.5px">　{{ p.at }}</span>
                      <div v-if="p.note" style="color: var(--text-2); font-size: 12px; margin-top: 2px">{{ p.note }}</div>
                    </span>
                  </div>
                </div>
                <div style="color: var(--text-3); font-size: 11.5px; margin-top: 6px">
                  会签规则：须全部通过才进入「待执行」；任一驳回即终态，其余审核人无需再审。
                </div>
              </div>
            </div>

            <!-- 备份与回滚卡 -->
            <div v-if="t.backup" class="card">
              <div class="card-title">备份与回滚 <span class="sub">执行前已自动备份</span></div>
              <div class="card-body info-list">
                <div class="row"><span class="k">备份方式</span><span class="v">{{ t.backup.method }}</span></div>
                <div class="row"><span class="k">快照 ID</span><span class="v num">{{ t.backup.snapshotId }}</span></div>
                <div class="row"><span class="k">备份行数</span><span class="v">{{ t.backup.rows.toLocaleString() }} 行</span></div>
                <div class="row"><span class="k">保留截止</span><span class="v">{{ t.backup.expireAt }}</span></div>
                <div class="row">
                  <span class="k">回滚 SQL</span>
                  <span class="v" style="font: 11.5px var(--mono); color: var(--text-2)">{{ t.backup.rollbackSql }}</span>
                </div>
              </div>
            </div>
          </div>
        </div>
      </template>

      <div v-else class="loading-cell">工单不存在</div>
    </div>

    <!-- 审批弹窗 -->
    <AppModal :show="approveShow" title="审批工单" @close="approveShow = false">
      <div v-if="t" style="margin-bottom: 10px; font-size: 12.5px">
        {{ t.no }} · {{ t.title }}　<LevelBadge :level="t.level" /> 可写集合 <b>{{ t.blast }}</b>
      </div>
      <div class="field" style="margin-bottom: 8px">
        <label>审批意见 <span class="req">*</span>（通过 / 驳回均需填写）</label>
        <textarea v-model="opinion" class="textarea" rows="3" placeholder="填写审批意见，将随企微消息通知提交人"></textarea>
      </div>
      <div style="color: var(--text-3); font-size: 12px">
        会签模式：须<b>全部</b>审核人通过；<b>任一驳回即终态</b>。全部通过后工单进入「待执行」，由提交人在客户端点击执行。
      </div>
      <template #footer>
        <button class="btn" @click="approveShow = false">取消</button>
        <button class="btn btn-danger" @click="doApprove('REJECTED')">驳回</button>
        <button class="btn btn-primary" @click="doApprove('APPROVED')">通过</button>
      </template>
    </AppModal>

    <!-- 一键回滚弹窗 -->
    <AppModal :show="rollbackShow" wide title="↩ 一键回滚" title-color="var(--amber)" @close="rollbackShow = false">
      <template v-if="t?.backup">
        <div class="scope-box">
          <div class="t">基于执行前快照生成反向 SQL</div>
          <div>快照：<code>{{ t.backup.snapshotId }}</code> · {{ t.backup.rows.toLocaleString() }} 行 · 保留至 {{ t.backup.expireAt }}</div>
          <div style="margin-top: 6px">回滚 SQL：<code>{{ t.backup.rollbackSql }}</code></div>
        </div>
        <div class="risk-line risk-MID">
          <b style="flex: none">注意</b>
          <span>
            回滚不是界面上的「撤销按钮」，而是一张独立、可审计、可再次回滚的工单，走
            <b>单人快速审批</b>通道 —— 回滚越难发起，线上事故越难止损。
          </span>
        </div>
      </template>
      <template #footer>
        <button class="btn" @click="rollbackShow = false">取消</button>
        <button class="btn btn-primary" @click="confirmRollback">创建回滚工单</button>
      </template>
    </AppModal>
  </section>
</template>
