<script setup lang="ts">
/**
 * ResubmitTicketModal · 重新提审弹窗（执行失败后修正再走一轮会签）
 *
 * <p><b>为什么不能沿用旧审核人名单</b>：改了 SQL 之后，服务端会重跑判定 ——
 * 新语句可能从「1 人」变成「2 人 + Owner」。沿用旧名单会得到一单永远满足不了
 * 审批要求的工单，谁也审不过去。所以这里强制按<b>新预检结论</b>重新勾选。
 *
 * <p><b>为什么预检后才允许提交</b>：提交时服务端会重跑判定，若两处入参不一致
 * （改了 SQL / 分隔符），看到的结论就代表不了将要执行的东西。
 * 因此预检之后任何内容变更都会让结论失效，必须重新预检。
 */
import { computed, ref, watch } from 'vue'
import AppModal from '@/components/AppModal.vue'
import SqlEditor from '@/components/SqlEditor.vue'
import DsTierBadge from '@/components/DsTierBadge.vue'
import MultiSelect, { type MultiSelectOption } from '@/components/MultiSelect.vue'
import MultiStmtOption from '@/components/MultiStmtOption.vue'
import SecLevelBadge from '@/components/SecLevelBadge.vue'
import { pyOf } from '@/core/pinyin'
import { toast } from '@/composables/useToast'
import { useColumnHints } from '@/composables/useColumnHints'
import dsApi from '@/api/ds'
import ticketApi, {
  RULE_LABEL,
  STMT_CLASS,
  isUnparsableStmts,
  type Assessment,
  type AuditorPool,
  type ResubmitPayload,
  type TicketView,
} from '@/api/ticket'
import { validateDelimiter } from '@/core/multistmt'

const props = defineProps<{
  show: boolean
  ticket: TicketView | null
}>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'done', t: TicketView): void
}>()

const sql = ref('')
const title = ref('')
const reason = ref('')
const multiStatement = ref(false)
const delimiter = ref(';')

const pool = ref<AuditorPool | null>(null)
const pickedAuditors = ref<number[]>([])
const precheck = ref<Assessment | null>(null)
const precheckKey = ref('')
const checking = ref(false)
const submitting = ref(false)

const sqlEditorRef = ref<InstanceType<typeof SqlEditor> | null>(null)
const { columns: hintColumns, ensure: ensureHintColumns } = useColumnHints()
const tableNames = ref<string[]>([])

const dsId = computed(() => props.ticket?.dsId ?? null)
const dialect = computed<'mysql' | 'sqlserver'>(() =>
  (props.ticket?.dbType || '').toUpperCase() === 'SQLSERVER' ? 'sqlserver' : 'mysql',
)

const auditorOptions = computed<MultiSelectOption[]>(() =>
  (pool.value?.auditors || []).map((a) => {
    const py = pyOf(a.name)
    return {
      value: a.userId,
      label: a.name,
      py: `${py.ini} ${py.full}`,
      badge: a.auditorKind === 'OWNER' ? 'Owner' : undefined,
    }
  }),
)

const pickedAuditorPick = computed<(string | number)[]>({
  get: () => pickedAuditors.value,
  set: (v) => {
    pickedAuditors.value = v.map(Number)
  },
})

const exempt = computed(
  () => !!precheck.value && (precheck.value.minApprovers === 0 || precheck.value.whitelistHit),
)
const unparsable = computed(() => isUnparsableStmts(precheck.value))
const classOf = (s?: string | null) => (s && STMT_CLASS[s]) || { t: s || '—', c: 'gray' }
const ruleText = (code: string) => RULE_LABEL[code] || code

/** 判定入参快照：预检后改过任何一项，结论即失效 */
function currentKey() {
  return JSON.stringify({
    sql: sql.value,
    multi: multiStatement.value,
    delim: multiStatement.value ? delimiter.value : null,
  })
}
const stale = computed(() => !!precheck.value && precheckKey.value !== '' && precheckKey.value !== currentKey())

function onTablesDetected(names: string[]) {
  void ensureHintColumns(dsId.value, names)
}

async function loadPoolAndTables() {
  const id = dsId.value
  if (id == null) return
  try {
    pool.value = await ticketApi.auditors(id)
  } catch {
    // 候选池拿不到只影响选人，不影响改 SQL；提交时服务端会再校验
    pool.value = null
  }
  try {
    const list = await dsApi.listTables(id)
    tableNames.value = list.map((t) => {
      if (/[.[]/.test(t.table)) return t.table
      const sch = (t.schema || '').trim()
      return sch ? `${sch}.${t.table}` : t.table
    })
  } catch {
    tableNames.value = []
  }
}

/** 从工单还原初始内容（语句按 `;\n` 拼回去，与提交时一致） */
watch(
  () => [props.show, props.ticket?.ticketNo],
  async ([show]) => {
    if (!show || !props.ticket) return
    const t = props.ticket
    sql.value = (t.sqls || []).map((s) => s.sqlText).join(';\n')
    title.value = t.title
    reason.value = t.reason
    multiStatement.value = false
    delimiter.value = ';'
    precheck.value = null
    precheckKey.value = ''
    pickedAuditors.value = []
    await loadPoolAndTables()
    // 预填的是旧语句，先跑一次预检，让用户直接看到当前判定（少点一步）
    await runPrecheck()
  },
  { immediate: true },
)

async function runPrecheck() {
  if (dsId.value == null) return toast('工单缺少数据源信息', 'warn')
  if (!sql.value.trim()) return toast('请填写变更 SQL', 'warn')
  const dErr = validateDelimiter(multiStatement.value, delimiter.value)
  if (dErr) return toast(dErr, 'warn')
  checking.value = true
  const key = currentKey()
  try {
    precheck.value = await ticketApi.assess(
      dsId.value,
      sql.value,
      multiStatement.value,
      multiStatement.value ? delimiter.value : null,
    )
    precheckKey.value = key
    if (isUnparsableStmts(precheck.value)) {
      toast('SQL 无法解析：请补全成完整可执行的语句', 'warn')
    } else if (precheck.value.writeCount === 0) {
      toast('当前 SQL 全是只读语句，工单至少需要 1 条变更语句', 'warn')
    } else {
      toast(`预检完成 · 识别 ${precheck.value.stmtCount} 条语句，需 ${precheck.value.minApprovers} 人审批`)
    }
  } catch (e) {
    precheck.value = null
    precheckKey.value = ''
    toast(e instanceof Error ? e.message : '预检失败', 'warn')
  } finally {
    checking.value = false
  }
}

/** 内容是否真的改过（没改就走「仅重走会签」更省事，也避免无谓的判定重跑） */
const contentChanged = computed(() => {
  const t = props.ticket
  if (!t) return false
  const original = (t.sqls || []).map((s) => s.sqlText).join(';\n')
  return (
    sql.value.trim() !== original.trim() ||
    title.value.trim() !== t.title ||
    reason.value.trim() !== t.reason
  )
})

async function doSubmit() {
  const t = props.ticket
  if (!t) return
  if (!precheck.value) return toast('请先运行预检', 'warn')
  if (stale.value) return toast('预检后内容已变更，结论失效 —— 请重新预检', 'warn')
  if (unparsable.value) return toast('SQL 无法解析，请补全后再提交', 'warn')
  if (precheck.value.writeCount === 0) return toast('工单内至少需要 1 条变更语句', 'warn')

  if (!exempt.value) {
    const need = precheck.value.minApprovers
    if (pickedAuditors.value.length < need) {
      return toast(`新判定需要 ${need} 名审核人，当前已选 ${pickedAuditors.value.length} 人`, 'warn')
    }
    if (precheck.value.requireOwner) {
      const owners = (pool.value?.auditors || []).filter(
        (a) => pickedAuditors.value.includes(a.userId) && a.auditorKind === 'OWNER',
      )
      if (!owners.length) return toast('新判定要求必须含 1 名数据 Owner 审核', 'warn')
    }
  }

  const payload: ResubmitPayload = {
    sql: sql.value,
    multiStatement: multiStatement.value,
    delimiter: multiStatement.value ? delimiter.value : null,
    title: title.value.trim() || undefined,
    reason: reason.value.trim() || undefined,
    auditorUserIds: exempt.value ? [] : pickedAuditors.value,
  }
  submitting.value = true
  try {
    const fresh = await ticketApi.resubmit(t.ticketNo, payload)
    toast('已重新提审，会签进度已重置')
    emit('done', fresh)
  } catch (e) {
    const err = e as { code?: number; message?: string }
    // 契约列出的失败语义：给出比原始 message 更明确的下一步
    if (err.code === 42901) toast('操作过于频繁（30 秒防重），请稍后再试', 'warn')
    else if (err.code === 40902) toast('工单状态已变更，请关闭弹窗刷新页面后重试', 'warn')
    else toast(err.message || '重新提审失败', 'warn')
  } finally {
    submitting.value = false
  }
}

/** 不改内容，只重走一轮会签（传空对象 = 旧行为） */
async function doResubmitLegacy() {
  const t = props.ticket
  if (!t) return
  submitting.value = true
  try {
    const fresh = await ticketApi.resubmit(t.ticketNo, {})
    toast('已重新提审（语句未改动），会签进度已重置')
    emit('done', fresh)
  } catch (e) {
    const err = e as { code?: number; message?: string }
    if (err.code === 42901) toast('操作过于频繁（30 秒防重），请稍后再试', 'warn')
    else if (err.code === 40902) toast('工单状态已变更，请刷新后重试', 'warn')
    else toast(err.message || '重新提审失败', 'warn')
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <AppModal :show="show" wide title="重新提审" @close="emit('close')">
    <div v-if="ticket" class="rs">
      <div class="rs-head">
        <b>{{ ticket.ticketNo }}</b>
        <DsTierBadge :tier="ticket.dsTier" short />
        <span class="rs-ds">{{ ticket.dsName }}</span>
        <span v-if="ticket.errorMsg" class="rs-err" :title="ticket.errorMsg">
          上次失败：{{ ticket.errorMsg }}
        </span>
      </div>

      <div class="rs-grid">
        <div class="field">
          <label>标题</label>
          <input v-model="title" class="input" placeholder="工单标题" />
        </div>
        <div class="field">
          <label>变更原因</label>
          <input v-model="reason" class="input" placeholder="变更背景 / 影响范围 / 回滚方案" />
        </div>
      </div>

      <div class="field">
        <label>
          变更 SQL
          <span style="color: var(--text-3); font-weight: 400">（可直接修正上次失败的语句）</span>
        </label>
        <div class="rs-editor">
          <SqlEditor
            ref="sqlEditorRef"
            v-model="sql"
            :dialect="dialect"
            :tables="tableNames"
            :columns="hintColumns"
            hint="修正语句后按 Ctrl+Enter 预检"
            @run="runPrecheck"
            @tables-detected="onTablesDetected"
          />
        </div>
        <div style="margin-top: 7px">
          <MultiStmtOption
            v-model:multi="multiStatement"
            v-model:delimiter="delimiter"
            :disabled="checking || submitting"
          />
        </div>
      </div>

      <!-- 预检结论 -->
      <div class="rs-card">
        <div class="rs-card-h">
          服务端预检
          <button class="btn btn-sm" type="button" :disabled="checking" @click="runPrecheck">
            {{ checking ? '预检中…' : '重新预检' }}
          </button>
        </div>

        <div v-if="!precheck" style="color: var(--text-3); font-size: 12.5px; padding: 8px 0">
          尚未预检
        </div>
        <template v-else>
          <div v-if="stale" class="hit-strip miss" style="margin-bottom: 8px">
            <span class="ic">!</span>
            <div><b>预检结论已过期</b>：内容改过了，请先重新预检再提交</div>
          </div>

          <div v-if="unparsable" class="hit-strip miss" style="margin-bottom: 8px">
            <span class="ic">!</span>
            <div><b>SQL 无法解析</b>，请补全成完整可执行的语句</div>
          </div>

          <div class="rs-verdict">
            <span class="badge" :class="'b-' + classOf(precheck.stmtClass).c">{{ classOf(precheck.stmtClass).t }}</span>
            <span class="num">{{ precheck.stmtCount }} 条语句</span>
            <span class="rs-sep">·</span>
            <span>{{ precheck.writeCount }} 条变更 / {{ precheck.stmtCount - precheck.writeCount }} 条只读</span>
            <span class="rs-sep">·</span>
            <span>
              审批
              <b>{{ precheck.minApprovers === 0 ? '免审批' : precheck.minApprovers + ' 人' }}</b>
              <template v-if="precheck.requireOwner"> + Owner</template>
            </span>
            <template v-if="precheck.securityLevel">
              <span class="rs-sep">·</span>
              涉敏感表 <SecLevelBadge :level="precheck.securityLevel" full />
            </template>
          </div>

          <div v-for="r in precheck.dangerRuleCodes" :key="r" class="rs-rule">
            <b>{{ r }}</b> {{ ruleText(r) }}
          </div>

          <!-- 审核人：必须按新判定重选，旧名单可能不满足人数/Owner 要求 -->
          <div class="field" style="margin-bottom: 0">
            <label>
              审核人 <span v-if="!exempt" class="req">*</span>
              <span style="color: var(--text-3); font-weight: 400">
                　按<b>新判定</b>重新勾选（不能沿用旧名单：新语句的审批要求可能已变）
              </span>
            </label>
            <div v-if="exempt" class="hit-strip hit" style="margin: 0">
              <span class="ic">✓</span>
              <div><b>新判定免审批</b> → 提交后直接进入「待执行」</div>
            </div>
            <template v-else>
              <MultiSelect
                v-model="pickedAuditorPick"
                :options="auditorOptions"
                :searchable="true"
                search-placeholder="输入姓名 / 拼音 / 首字母"
                placeholder="从该数据源的候选审核人中选择（可多选 = 会签）"
                empty-text="该数据源未配置审核人，请联系管理员"
              />
              <div style="margin-top: 4px; font-size: 11.5px; color: var(--text-2)">
                需 {{ precheck.minApprovers }} 人{{ precheck.requireOwner ? '（须含 1 名 Owner）' : '' }} ·
                已选 {{ pickedAuditors.length }} 人
              </div>
            </template>
          </div>
        </template>
      </div>
    </div>

    <template #footer>
      <a
        v-if="!contentChanged"
        class="rs-legacy"
        title="不改语句与内容，只把会签进度重置后重新走审批"
        @click="!submitting && doResubmitLegacy()"
      >
        仅重走会签（不改内容）
      </a>
      <span style="flex: 1"></span>
      <button class="btn" :disabled="submitting" @click="emit('close')">取消</button>
      <button
        class="btn btn-primary"
        :disabled="submitting || checking || !precheck || stale || unparsable"
        :title="
          !precheck
            ? '请先运行预检'
            : stale
              ? '预检结论已过期，请重新预检'
              : unparsable
                ? 'SQL 无法解析'
                : ''
        "
        @click="doSubmit"
      >
        {{ submitting ? '提交中…' : '确认重新提审' }}
      </button>
    </template>
  </AppModal>
</template>

<style scoped>
.rs {
  max-height: min(70vh, 640px);
  overflow: auto;
  padding-right: 4px;
}
.rs-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
  color: var(--text-2);
  margin-bottom: 10px;
  flex-wrap: wrap;
}
.rs-ds {
  color: var(--text-3);
}
.rs-err {
  flex: 1 1 100%;
  font-size: 11.5px;
  color: var(--red);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.rs-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}
.rs-editor {
  height: 168px;
  border: 1px solid var(--border-2);
  border-radius: var(--radius);
  overflow: hidden;
  background: #1e1e1e;
}
.rs-card {
  margin-top: 10px;
  border: 1px solid var(--border);
  border-radius: var(--radius);
  padding: 10px 12px;
  background: #fcfdfe;
}
.rs-card-h {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-weight: 600;
  font-size: 13px;
  margin-bottom: 8px;
}
.rs-verdict {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
  font-size: 12.5px;
  color: var(--text-2);
  margin-bottom: 8px;
}
.rs-sep {
  color: var(--border-2);
}
.rs-rule {
  font-size: 12px;
  color: var(--amber);
  margin-bottom: 4px;
}
.rs-legacy {
  font-size: 12px;
  color: var(--text-3);
  cursor: pointer;
  align-self: center;
}
.rs-legacy:hover {
  color: var(--primary);
  text-decoration: underline;
}
</style>
