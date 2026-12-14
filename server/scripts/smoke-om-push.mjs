/**
 * smoke-om-push.mjs · 指标口径 → OpenMetadata 推送链路自测（V23）
 *
 * 前置：
 *   1) mock OpenMetadata 已启动：node scripts/mock-om.mjs
 *   2) 后端以「OM 推送已打开」启动（8098），关键环境变量：
 *        INFOCENTER_OM_HOST=http://127.0.0.1:19090
 *        INFOCENTER_OM_TOKEN=smoke-token
 *        INFOCENTER_OM_PUSH_ENABLED=true
 *      （同库的 8099 实例不受影响）
 *
 * 用法：
 *   node scripts/smoke-om-push.mjs
 *   INFOCENTER_BASE_URL=http://localhost:8098/api/v1 MOCK_OM_URL=http://127.0.0.1:19090 \
 *     node scripts/smoke-om-push.mjs
 *
 * 覆盖：
 *   - active + 英文名 → 推送成功（name=英文名 / displayName=中文名 / description 富口径 / FQN 回写）
 *   - 英文名 UK 重复 / 格式非法 → 42201
 *   - active 缺英文名 → 失败(3)，last_error 提示补填
 *   - 失败(3) → resync → 上传中(2) → 已同步(1)
 *   - 已同步(1) 再 resync → 40902；draft resync → 40902
 *   - 改 deprecated → OM 硬删 + 状态回 0 + lastError「已废弃，OM 侧已下线」
 *   - 清理：删除审核通过后台账 40901
 *
 * ⚠️ 会真实写入平台库并留下审计（脚本末尾走删除审核清理台账）；请只在测试库执行。
 */

const BASE = process.env.INFOCENTER_BASE_URL || 'http://localhost:8098/api/v1'
const MOCK = process.env.MOCK_OM_URL || 'http://127.0.0.1:19090'

const results = []
const check = (name, cond, extra = '') => {
  results.push({ name, pass: !!cond, extra })
  console.log(`${cond ? 'PASS' : 'FAIL'}  ${name}${extra ? ' — ' + extra : ''}`)
}

async function api(path, { method = 'GET', token, body } = {}) {
  const res = await fetch(BASE + path, {
    method,
    headers: {
      'Content-Type': 'application/json',
      'X-Client-Version': '1.0.0',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  let json = {}
  try {
    json = await res.json()
  } catch {
    /* ignore */
  }
  return { http: res.status, code: json.code, msg: json.msg, data: json.data }
}

async function om(path, body) {
  const res = await fetch(MOCK + path, {
    method: body === undefined ? 'GET' : 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  return res.json().catch(() => ({}))
}

async function login(username, password = '123456') {
  const r = await api('/auth/login', { method: 'POST', body: { username, password, clientVersion: '1.0.0' } })
  if (r.code !== 0) throw new Error(`登录失败 ${username}: ${r.msg}`)
  return r.data.accessToken
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

async function findMetric(keyword, token) {
  const r = await api(`/gov/metrics?keyword=${encodeURIComponent(keyword)}&page=1&size=20`, { token })
  return (r.data?.records || []).find((m) => m.metricName === keyword) || null
}

async function waitMetric(id, token, pred, timeoutMs = 20000) {
  const deadline = Date.now() + timeoutMs
  let last = null
  while (Date.now() < deadline) {
    const r = await api(`/gov/metrics/${id}`, { token })
    last = r.data
    if (last && pred(last)) return last
    await sleep(400)
  }
  return last
}

async function approve(ticketNo, token) {
  return api(`/tickets/${ticketNo}/approve`, {
    method: 'POST',
    token,
    body: { decision: 'APPROVED', opinion: 'OM 推送链路自测' },
  })
}

/** 提交新增审核并审批通过，返回落库行 */
async function createApproved(metric, sam, lx, auditorIds) {
  const apply = await api('/gov/metrics/apply', {
    method: 'POST',
    token: sam,
    body: { metric, auditorUserIds: auditorIds },
  })
  check(`建新增审核工单：${metric.metricName}`, apply.code === 0 && !!apply.data?.ticketNo, apply.msg || apply.data?.ticketNo)
  if (apply.code !== 0) return null
  const ap = await approve(apply.data.ticketNo, lx)
  check(`审批通过：${metric.metricName}`, ap.code === 0 && ap.data?.status === 'APPROVED', ap.msg || ap.data?.status)
  return findMetric(metric.metricName, sam)
}

/** 提交修改审核并审批通过 */
async function updateApproved(id, patch, sam, lx, auditorIds) {
  const detail = await api(`/gov/metrics/${id}`, { token: sam })
  const apply = await api(`/gov/metrics/${id}/apply`, {
    method: 'PUT',
    token: sam,
    body: { metric: { ...detail.data, ...patch }, auditorUserIds: auditorIds },
  })
  check(`建修改审核工单：id=${id}`, apply.code === 0 && !!apply.data?.ticketNo, apply.msg || apply.data?.ticketNo)
  if (apply.code !== 0) return false
  const ap = await approve(apply.data.ticketNo, lx)
  check(`修改审批通过：id=${id}`, ap.code === 0 && ap.data?.status === 'APPROVED', ap.msg || ap.data?.status)
  return ap.code === 0
}

/** 提交删除审核并审批通过 */
async function deleteApproved(id, sam, lx, auditorIds) {
  const apply = await api(`/gov/metrics/${id}/apply`, {
    method: 'DELETE',
    token: sam,
    body: { auditorUserIds: auditorIds },
  })
  check(`建删除审核工单：id=${id}`, apply.code === 0 && !!apply.data?.ticketNo, apply.msg || apply.data?.ticketNo)
  if (apply.code !== 0) return false
  const ap = await approve(apply.data.ticketNo, lx)
  check(`删除审批通过：id=${id}`, ap.code === 0 && ap.data?.status === 'APPROVED', ap.msg || ap.data?.status)
  return ap.code === 0
}

const STAMP = new Date().toISOString().replace(/[-:TZ.]/g, '').slice(0, 14)
const P = `【OM自测】${STAMP}`
const OM_A = `smoke_om_active_${STAMP}`
const OM_C = `smoke_om_retry_${STAMP}`
const OM_D = `smoke_om_draft_${STAMP}`

const sam = await login('sam')

// 审核人从口径审核池实时取（池成员随管理台配置变化，不能写死用户名）；
// 不能选提交人本人（自审禁止）。
const auditors = await api('/gov/metrics/auditors', { token: sam })
const lxUser = (auditors.data || []).find((u) => u.username && u.username !== 'sam')
const auditorIds = [lxUser?.userId]
check('口径审核池可用', auditors.code === 0 && !!lxUser, lxUser ? `reviewer=${lxUser.username}` : 'empty')
if (!lxUser) throw new Error('口径审核池无可用审核人，无法继续')

// 本地种子账号初始口令统一 123456
const lx = await login(lxUser.username, '123456')

// 清理上次中断/失败运行遗留的在途自测工单（只动标题带「【OM自测】」的 CALIBER 单）
const pending = await api('/tickets?scope=all&status=PENDING&bizType=CALIBER&page=1&size=100', { token: sam })
let cleaned = 0
for (const t of pending.data?.records || []) {
  if (String(t.title || '').includes('【OM自测】')) {
    const r = await api(`/tickets/${t.ticketNo}/approve`, {
      method: 'POST',
      token: lx,
      body: { decision: 'REJECTED', opinion: '自测脚本清理遗留工单', rejectReasonCode: 'OTHER' },
    })
    if (r.code === 0) cleaned += 1
  }
}
if (cleaned) console.log(`清理遗留在途自测工单 ${cleaned} 张`)

await om('/__reset', {})
const createdIds = []

try {
  /* ---------- 1. active + 英文名：推送成功 ---------- */
  const A_NAME = `${P}_活跃指标`
  const rowA = await createApproved(
    {
      metricName: A_NAME,
      omMetricName: OM_A,
      metricDesc: '自测：口径推送字段映射',
      bizDesc: '海运入库行为',
      metricType: 'atomic',
      aggType: 'Sum',
      unit: 'Count',
      updateCycle: 'Day',
      status: 'active',
      owner: 'sam',
      domain: '自测域',
      expression: 'SUM(pay_amount)',
      filterCondition: "order_status = 'PAID'",
      depFields: 'pay_amount, order_id',
      antiCaliber: '退款单不计入',
    },
    sam,
    lx,
    auditorIds,
  )
  const aId = rowA?.id
  if (aId) {
    createdIds.push(aId)
    const syncedA = await waitMetric(aId, sam, (m) => m.syncedToOm === 1)
    check('active 指标推送成功（synced=1）', syncedA?.syncedToOm === 1, `syncedToOm=${syncedA?.syncedToOm} err=${syncedA?.lastError || ''}`)
    check('FQN 回写=指标英文名', syncedA?.omMetricFqn === OM_A, `fqn=${syncedA?.omMetricFqn}`)
    check('回写 OM 实体 id', !!syncedA?.omMetricId, syncedA?.omMetricId)
    check('同步时间已回填', !!syncedA?.syncedAt, syncedA?.syncedAt)

    const state = await om('/__state')
    const postA = state.requests.find((r) => r.method === 'POST' && r.body?.name === OM_A)
    check('OM name=英文名', !!postA, postA ? postA.body.name : 'mock 未收到 POST')
    check('OM displayName=中文名', postA?.body?.displayName === A_NAME, postA?.body?.displayName)
    check('OM description 含富口径段', String(postA?.body?.description || '').includes('【指标描述】') &&
      String(postA?.body?.description || '').includes('【业务描述】'), 'description')
    check('OM metricExpression.code=公式', postA?.body?.metricExpression?.code === 'SUM(pay_amount)', postA?.body?.metricExpression?.code)
  }

  /* ---------- 2. 英文名 UK / 格式校验 ---------- */
  const dupOm = await api('/gov/metrics/apply', {
    method: 'POST',
    token: sam,
    body: {
      metric: { metricName: `${P}_英文名重复`, omMetricName: OM_A, metricType: 'atomic', status: 'draft' },
      auditorUserIds: auditorIds,
    },
  })
  check('英文名 UK 重复被拒（42201）', dupOm.code === 42201, `code=${dupOm.code} ${dupOm.msg}`)

  const badOm = await api('/gov/metrics/apply', {
    method: 'POST',
    token: sam,
    body: {
      metric: { metricName: `${P}_英文名非法`, omMetricName: '123-bad', metricType: 'atomic', status: 'draft' },
      auditorUserIds: auditorIds,
    },
  })
  check('英文名格式非法被拒（42201）', badOm.code === 42201, `code=${badOm.code} ${badOm.msg}`)

  /* ---------- 3. active 缺英文名：推送失败(3) + lastError ---------- */
  const B_NAME = `${P}_缺英文名`
  const rowB = await createApproved(
    { metricName: B_NAME, metricType: 'atomic', aggType: 'Count', unit: 'Count', updateCycle: 'Day', status: 'active', expression: 'COUNT(*)' },
    sam,
    lx,
    auditorIds,
  )
  const bId = rowB?.id
  if (bId) {
    createdIds.push(bId)
    const failedB = await waitMetric(bId, sam, (m) => m.syncedToOm === 3)
    check('缺英文名的 active 指标推送失败（synced=3）', failedB?.syncedToOm === 3, `syncedToOm=${failedB?.syncedToOm}`)
    check('lastError 提示补填英文名', String(failedB?.lastError || '').includes('指标英文名为空'), failedB?.lastError)
  }

  /* ---------- 4. 失败(3) → resync → 上传中(2) → 已同步(1) ---------- */
  await om('/__fail-next', { n: 1 })
  const C_NAME = `${P}_失败重推`
  const rowC = await createApproved(
    {
      metricName: C_NAME,
      omMetricName: OM_C,
      metricType: 'atomic',
      aggType: 'Sum',
      unit: 'Count',
      updateCycle: 'Day',
      status: 'active',
      expression: 'SUM(amount)',
    },
    sam,
    lx,
    auditorIds,
  )
  const cId = rowC?.id
  if (cId) {
    createdIds.push(cId)
    const failedC = await waitMetric(cId, sam, (m) => m.syncedToOm === 3)
    check('模拟 OM 500 → 推送失败(3)', failedC?.syncedToOm === 3, `syncedToOm=${failedC?.syncedToOm} err=${failedC?.lastError || ''}`)

    // 让 OM 响应慢一点，确保能观察「上传中(2)」中间态
    await om('/__delay', { ms: 800 })
    const resync = await api(`/gov/metrics/${cId}/resync`, { method: 'POST', token: sam, body: {} })
    check('失败态 resync 接口成功', resync.code === 0, `code=${resync.code} ${resync.msg}`)
    const pushing = await api(`/gov/metrics/${cId}`, { token: sam })
    check('resync 后状态立即回上传中(2)', pushing.data?.syncedToOm === 2, `syncedToOm=${pushing.data?.syncedToOm}`)
    const syncedC = await waitMetric(cId, sam, (m) => m.syncedToOm === 1)
    check('重推后最终已同步(1)', syncedC?.syncedToOm === 1, `syncedToOm=${syncedC?.syncedToOm} err=${syncedC?.lastError || ''}`)
    await om('/__delay', { ms: 0 })

    const resyncAgain = await api(`/gov/metrics/${cId}/resync`, { method: 'POST', token: sam, body: {} })
    check('已同步(1) 再 resync 被拒（40902）', resyncAgain.code === 40902, `code=${resyncAgain.code} ${resyncAgain.msg}`)
  }

  /* ---------- 5. draft 不推 + resync 40902 ---------- */
  const D_NAME = `${P}_草稿指标`
  const rowD = await createApproved(
    { metricName: D_NAME, omMetricName: OM_D, metricType: 'atomic', aggType: 'Count', unit: 'Count', updateCycle: 'Day', status: 'draft' },
    sam,
    lx,
    auditorIds,
  )
  const dId = rowD?.id
  if (dId) {
    createdIds.push(dId)
    await sleep(800)
    const draftD = await api(`/gov/metrics/${dId}`, { token: sam })
    check('draft 不推送（synced=0）', draftD.data?.syncedToOm === 0, `syncedToOm=${draftD.data?.syncedToOm}`)
    const resyncDraft = await api(`/gov/metrics/${dId}/resync`, { method: 'POST', token: sam, body: {} })
    check('draft resync 被拒（40902）', resyncDraft.code === 40902, `code=${resyncDraft.code} ${resyncDraft.msg}`)
  }

  /* ---------- 6. 改 deprecated → OM 硬删 ---------- */
  if (aId) {
    const updated = await updateApproved(aId, { status: 'deprecated' }, sam, lx, auditorIds)
    if (updated) {
      const deprecatedA = await waitMetric(aId, sam, (m) => m.status === 'deprecated' && m.syncedToOm === 0 && !!m.lastError)
      check('改成 deprecated 后状态回未同步(0)', deprecatedA?.syncedToOm === 0, `syncedToOm=${deprecatedA?.syncedToOm}`)
      check('lastError 标注「已废弃，OM 侧已下线」', String(deprecatedA?.lastError || '').includes('已废弃，OM 侧已下线'), deprecatedA?.lastError)
      const state = await om('/__state')
      check('OM 侧收到硬删', state.deleted.some((d) => d.name === OM_A), JSON.stringify(state.deleted))

      const resyncDeprecated = await api(`/gov/metrics/${aId}/resync`, { method: 'POST', token: sam, body: {} })
      check('deprecated resync 被拒（40902）', resyncDeprecated.code === 40902, `code=${resyncDeprecated.code} ${resyncDeprecated.msg}`)
    }
  }
} catch (e) {
  check('脚本异常', false, e instanceof Error ? e.message : String(e))
} finally {
  /* ---------- 7. 清理：删除审核 → 台账 40901 ---------- */
  for (const id of createdIds) {
    const ok = await deleteApproved(id, sam, lx, auditorIds)
    if (ok) {
      const gone = await api(`/gov/metrics/${id}`, { token: sam })
      check(`删除待清理指标 id=${id}（台账 40901）`, gone.code === 40901, `code=${gone.code}`)
    }
  }
}

const failed = results.filter((r) => !r.pass)
console.log(`\n===== OM 推送自测：${results.length - failed.length}/${results.length} 通过 =====`)
if (failed.length) {
  console.log('失败项：')
  for (const f of failed) console.log(' -', f.name, f.extra)
  process.exitCode = 1
}
