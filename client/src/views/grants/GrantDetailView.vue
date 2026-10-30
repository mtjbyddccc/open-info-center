<script setup lang="ts">
/**
 * GrantDetailView · 授权申请详情
 * 展示 AST 判定链 + 授权匹配链 + 「比直接给表权限少什么/多什么」对比
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import LevelBadge from '@/components/LevelBadge.vue'
import AppModal from '@/components/AppModal.vue'
import { useAuthStore } from '@/stores/auth'
import { useCounterStore } from '@/stores/counter'
import { toast } from '@/composables/useToast'
import api from '@/mock/api'
import { GST } from '@/mock/seed'
import { SCOPE } from '@/core/assess'
import type { GrantRequest } from '@/types'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const counter = useCounterStore()

const r = ref<GrantRequest | null>(null)
const opinion = ref('')
const decideShow = ref(false)
const deciding = ref(false)

async function load() {
  r.value = await api.grant.getRequest(route.params.id as string)
}
onMounted(load)

const canDecide = computed(() => r.value?.status === 'PENDING' && auth.isAuditor)

function openDecide() {
  opinion.value = ''
  decideShow.value = true
}

async function decide(to: 'APPROVED' | 'REJECTED') {
  if (!opinion.value.trim()) return toast('请填写审批意见', 'warn')
  deciding.value = true
  try {
    r.value = await api.grant.decide(r.value!.id, to, opinion.value.trim(), auth.currentUser!.name)
    decideShow.value = false
    await counter.refresh()
    toast(to === 'APPROVED' ? '授权已通过并生效' : '已驳回')
  } catch (e: any) {
    toast(e.message, 'warn')
  } finally {
    deciding.value = false
  }
}
</script>

<template>
  <section id="pg-grantdetail" class="page on">
    <div class="detail-wrap">
      <div v-if="!r" class="loading-cell"><span class="spinner"></span>加载中…</div>

      <template v-else>
        <div class="d-head">
          <div>
            <div class="no">{{ r.id }}</div>
            <h3>{{ r.subject }} 申请 {{ r.op }} {{ r.table }}</h3>
            <div class="meta">
              <span><span class="badge" :class="'b-' + GST[r.status].c">{{ GST[r.status].t }}</span></span>
              <span>数据源：<b>{{ r.ds }}</b></span>
              <span>提交：{{ r.submittedAt }}</span>
              <span>等级：<LevelBadge :level="r.level" /></span>
            </div>
          </div>
          <div class="actions">
            <button v-if="canDecide" class="btn btn-primary" @click="openDecide">审批</button>
            <button class="btn" @click="router.push({ name: 'grant-approvals' })">返回列表</button>
          </div>
        </div>

        <div class="d-grid">
          <div class="l">
            <div class="card">
              <div class="card-title">授权详情</div>
              <div class="card-body info-list">
                <div class="row"><span class="k">申请人</span><span class="v">{{ r.subject }} · {{ r.dept }}</span></div>
                <div class="row"><span class="k">数据源</span><span class="v">{{ r.ds }}</span></div>
                <div class="row"><span class="k">对象</span><span class="v">{{ r.op }} · {{ r.table }}</span></div>
                <div class="row"><span class="k">可写集合</span><span class="v">{{ r.scopeDesc }}</span></div>
                <div class="row"><span class="k">实现方式</span><span class="v">{{ SCOPE[r.scopeKind].t }} —— {{ SCOPE[r.scopeKind].desc }}</span></div>
                <div v-if="r.tmpl" class="row">
                  <span class="k">语句模板</span><span class="v" style="font: 11.5px var(--mono)">{{ r.tmpl }}</span>
                </div>
                <div class="row"><span class="k">规模上限</span><span class="v">{{ r.maxRows.toLocaleString() }} 行</span></div>
                <div class="row"><span class="k">有效期</span><span class="v">{{ r.from }} ~ {{ r.to }}</span></div>
                <div class="row"><span class="k">免审</span><span class="v">{{ r.autoApprove ? '是（命中即自动审批）' : '否' }}</span></div>
                <div class="row"><span class="k">业务理由</span><span class="v">{{ r.reason }}</span></div>
              </div>
            </div>

            <div class="card">
              <div class="card-title">审批流转</div>
              <div class="card-body">
                <div class="timeline">
                  <div v-for="(f, i) in r.flow" :key="i" class="tl-item" :class="f.cls">
                    <div class="tl-dot"></div>
                    <div class="tl-body">
                      <b>{{ f.a }}</b><span class="t">　{{ f.t }} · {{ f.u }}</span>
                      <div v-if="f.note" class="note">{{ f.note }}</div>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <div class="r">
            <div class="card">
              <div class="card-title">服务端可写集合评估</div>
              <div class="card-body">
                <div class="blast" :class="r.level">
                  <div class="bh">可写集合（上界）</div>
                  <div class="bm">
                    <LevelBadge :level="r.level" />
                    <span class="num">{{ r.scopeDesc.slice(0, 22) }}</span>
                  </div>
                  <div class="bw">实现方式：<b>{{ SCOPE[r.scopeKind].t }}</b></div>
                </div>
                <div class="scope-box">
                  <div class="t">申请语句（平台重新 AST 解析）</div>
                  <code>{{ r.sql }}</code>
                </div>
                <div class="cmp">
                  <div class="bad">
                    <div class="h">✕ 直接给表权限</div>
                    <ul>
                      <li>可写集合 = 全表</li>
                      <li>长期有效，无时效</li>
                      <li>无法审计"依据哪条授权放行"</li>
                    </ul>
                  </div>
                  <div class="good">
                    <div class="h">✓ 本次授权</div>
                    <ul>
                      <li>可写集合 = {{ r.scopeDesc.slice(0, 18) }}</li>
                      <li>有效期 {{ r.from }} ~ {{ r.to }}</li>
                      <li>命中即记录 matched_grant_id</li>
                    </ul>
                  </div>
                </div>
              </div>
            </div>

            <div class="card">
              <div class="card-title">审批路径</div>
              <div class="card-body info-list">
                <div class="row"><span class="k">一级</span><span class="v">{{ r.approver }}</span></div>
                <div class="row"><span class="k">二级</span><span class="v">{{ r.level2 }}</span></div>
                <div class="row">
                  <span class="k">策略</span>
                  <span class="v">{{ r.level === 'L3' ? '自动通过' : r.level === 'L2' ? '一级人工审批' : '二级人工审批（超时升级，严禁自动通过）' }}</span>
                </div>
              </div>
            </div>
          </div>
        </div>
      </template>
    </div>

    <!-- 审批弹窗 -->
    <AppModal :show="decideShow" title="审批授权申请" @close="decideShow = false">
      <div v-if="r" style="margin-bottom: 10px; font-size: 12.5px">
        {{ r.id }} · {{ r.subject }} 申请 {{ r.op }} {{ r.table }}　<LevelBadge :level="r.level" />
      </div>
      <div class="field" style="margin-bottom: 8px">
        <label>审批意见 <span class="req">*</span></label>
        <textarea v-model="opinion" class="textarea" rows="3" placeholder="通过请说明范围与时效能覆盖的业务需要；驳回请给出改进建议"></textarea>
      </div>
      <div style="color: var(--text-3); font-size: 12px">
        审批超时策略：超时<b>自动升级</b>（转下一级审批人 / 值班 DBA），<b>严禁超时自动通过</b>。
      </div>
      <template #footer>
        <button class="btn" @click="decideShow = false">取消</button>
        <button class="btn btn-danger" :disabled="deciding" @click="decide('REJECTED')">驳回</button>
        <button class="btn btn-primary" :disabled="deciding" @click="decide('APPROVED')">通过</button>
      </template>
    </AppModal>
  </section>
</template>
