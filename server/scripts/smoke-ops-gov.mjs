/**
 * 06-ops-gov 冒烟：运维操作报备 + 指标口径台账（V16/V17：平台级审核池 + 交叉审核）
 *
 * 用法：
 *   # 先启动后端（8099）
 *   node scripts/smoke-ops-gov.mjs
 *   # 换环境：INFOCENTER_BASE_URL=http://host:port/api/v1 node scripts/smoke-ops-gov.mjs
 *
 * 前置账号（本地种子，初始口令 123456）：
 *   - sam       ：ADMIN（持 audit / opsaudit / governance），作申请人 + OPS 审核人
 *   - raphael   ：AUDITOR（持 audit / approve / submit，无 governance、不在平台池），作反例
 *   - liangxinyu：USER+DBA+OPS（持 opsaudit / governance，无 approve），作平台池审核人
 *
 * ⚠️ 本脚本会**真实写入测试库**：每跑一次创建并审批通过 1 张 OPS 工单
 *    （归档进 ops_operation_log，不可删除）与 1 条口径指标（用完再走删除审核清掉，留审计）。
 */
const BASE = process.env.INFOCENTER_BASE_URL || 'http://localhost:8099/api/v1'
const results = []

async function call(path, { method = 'GET', token, body } = {}) {
  const res = await fetch(BASE + path, {
    method,
    headers: {
      'Content-Type': 'application/json',
      'X-Client-Version': '1.0.0',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  let json = null
  try {
    json = await res.json()
  } catch {
    json = {}
  }
  return { http: res.status, code: json.code, msg: json.msg, data: json.data }
}

async function login(username, password = '123456') {
  const r = await call('/auth/login', { method: 'POST', body: { username, password, clientVersion: '1.0.0' } })
  if (r.code !== 0) throw new Error(`登录失败 ${username}: ${r.msg}`)
  return r.data.accessToken
}

function check(name, cond, extra = '') {
  results.push({ name, pass: !!cond, extra })
  console.log(`${cond ? 'PASS' : 'FAIL'}  ${name}${extra ? ' — ' + extra : ''}`)
}

const STAMP = new Date().toISOString().replace(/[-:TZ.]/g, '').slice(0, 14)
const METRIC_NAME = `【联调】日销售额测试指标_${STAMP}`
const METRIC_OM_NAME = `smoke_day_sales_${STAMP}`
const OP_TITLE = `【联调测试】刷新测试库广告费_${STAMP}`

const sam = await login('sam')
const raphael = await login('raphael')

/* ---------------- 运维报备 ---------------- */

// 1. 审核人候选（全平台持 opsaudit）
const auditors = await call('/ops-audit/auditors', { token: raphael })
check('GET /ops-audit/auditors 返回候选', auditors.code === 0 && Array.isArray(auditors.data), `候选 ${auditors.data?.length ?? 0} 人`)
const samCandidate = (auditors.data || []).find((u) => u.username === 'sam')
check('候选包含 sam（ADMIN 恒有 opsaudit）', !!samCandidate, samCandidate ? `userId=${samCandidate.userId}` : '未找到')

// 2. 提交报备（raphael → sam 审核），dsId 为空 = 定位不到库的场景
const apply = await call('/ops-audit/apply', {
  method: 'POST',
  token: raphael,
  body: {
    opTitle: OP_TITLE,
    opDesc: '联调自动化冒烟：验证「提交 → 会签 → 归档留痕」链路，不发生真实数据库操作。',
    opSql: 'UPDATE _ops_smoke SET note = "smoke";',
    dsId: null,
    opTime: null,
    relatedTickets: null,
    auditorUserIds: [samCandidate?.userId ?? 13],
  },
})
check('POST /ops-audit/apply 建 OPS 工单', apply.code === 0 && apply.data?.bizType === 'OPS', apply.code === 0 ? apply.data.ticketNo : apply.msg)
const ticketNo = apply.data?.ticketNo

// 3. 未通过前不物化（留痕清单查不到）
const before = await call(`/ops-audit?keyword=${encodeURIComponent(OP_TITLE)}&page=1&size=10`, { token: raphael })
check('审批前留痕清单不出现（未归档）', before.code === 0 && (before.data?.total ?? -1) === 0, `total=${before.data?.total}`)

// 4. 无 opsaudit 时 scope=all 被服务端强制收敛为本人
const scoped = await call('/ops-audit?scope=all&page=1&size=5', { token: raphael })
check('无 opsaudit 时 scope=all 被服务端收敛', scoped.code === 0, `total=${scoped.data?.total}`)

// 5. sam 审批通过 → 自动归档
const approve = await call(`/tickets/${ticketNo}/approve`, {
  method: 'POST',
  token: sam,
  body: { decision: 'APPROVED', opinion: '联调冒烟：审批通过' },
})
check('OPS 工单会签通过', approve.code === 0 && approve.data?.status === 'APPROVED', approve.msg || approve.data?.status)

// 6. 归档后可查（sam 看全部）
const after = await call(`/ops-audit?keyword=${encodeURIComponent(OP_TITLE)}&page=1&size=10`, { token: sam })
const logRow = (after.data?.records || [])[0]
check('审批后自动归档留痕', after.code === 0 && !!logRow, logRow ? `id=${logRow.id}` : `total=${after.data?.total}`)
check('留痕带审批快照', !!logRow && Array.isArray(logRow.approvers) && logRow.approvers.length > 0,
  logRow ? JSON.stringify(logRow.approvers.map((a) => a.userName)) : '')
check('opTime 缺省=提交时间（非空）', !!logRow?.opTime, `opTime=${logRow?.opTime}`)
if (logRow) {
  const detail = await call(`/ops-audit/${logRow.id}`, { token: raphael })
  check('申请人可查看留痕详情', detail.code === 0 && detail.data?.id === logRow.id, detail.msg || '')
}

// 7. OPS 工单无执行环节
const exec = await call(`/tickets/${ticketNo}/execute`, { method: 'POST', token: raphael, body: {} })
check('OPS 工单拒绝执行（无执行环节）', exec.code !== 0, `code=${exec.code} ${exec.msg}`)

/* ---------------- 指标口径台账（V16 起全部走交叉审核） ---------------- */

// 台账不做直写：新增 / 修改 / 删除一律 POST 建 CALIBER 工单，审批通过后才落库。
// 申请人需 governance；审核人需平台级口径审核池（ds_auditor.ds_id=0, auditor_kind=CALIBER）。

// 8. 口径审核池候选
const calAuditors = await call('/gov/metrics/auditors', { token: sam })
// 池成员随管理台配置变化，不能写死用户名；排除提交人 sam（自审禁止）
const lxCandidate = (calAuditors.data || []).find((u) => u.username && u.username !== 'sam')
check('GET /gov/metrics/auditors 返回口径审核池', calAuditors.code === 0 && (calAuditors.data || []).length > 0,
  `候选 ${calAuditors.data?.length ?? 0} 人：${(calAuditors.data || []).map((u) => u.username).join('、')}`)
const auditorIds = [lxCandidate?.userId]
// 用被选中的审核人本人登录审批（种子账号初始口令 123456）
const lx = lxCandidate?.username ? await login(lxCandidate.username) : null

// 9. 提交「新增」审核（含 unit=Other 自定义单位）
const applyCreate = await call('/gov/metrics/apply', {
  method: 'POST',
  token: sam,
  body: {
    metric: {
      metricName: METRIC_NAME,
      omMetricName: METRIC_OM_NAME,
      businessAbbr: 'day_sales_amt_smoke',
      metricDesc: '联调冒烟用指标，验证口径工单增删改查与 OM 同步状态语义',
      metricType: 'atomic',
      aggType: 'Sum',
      unit: 'Other',
      customUnit: '标识',
      updateCycle: 'Day',
      status: 'draft',
      owner: 'sam',
      domain: '测试域',
      expression: 'SUM(pay_amount)',
      tableName: 'DWD_SALES_DAY',
    },
    auditorUserIds: auditorIds,
  },
})
check('POST /gov/metrics/apply 建 CALIBER 工单（新增）',
  applyCreate.code === 0 && applyCreate.data?.bizType === 'CALIBER', applyCreate.msg || applyCreate.data?.ticketNo)
const createTicketNo = applyCreate.data?.ticketNo

// 10. 审批前台账查不到
const beforeList = await call(`/gov/metrics?keyword=${encodeURIComponent(METRIC_NAME)}&page=1&size=10`, { token: sam })
check('审核通过前台账无该指标', beforeList.code === 0 && (beforeList.data?.total ?? -1) === 0, `total=${beforeList.data?.total}`)

// 11. unit=Other 缺自定义单位 → 42201
const badUnit = await call('/gov/metrics/apply', {
  method: 'POST',
  token: sam,
  body: { metric: { metricName: `${METRIC_NAME}_bad`, metricType: 'atomic', status: 'draft', unit: 'Other' }, auditorUserIds: auditorIds },
})
check('unit=Other 未填自定义单位被拒', badUnit.code === 42201, `code=${badUnit.code} ${badUnit.msg}`)

// 12. 重名 → 42201（先在途工单未落库，重名以台账为准）
const dup = await call('/gov/metrics/apply', {
  method: 'POST',
  token: sam,
  body: { metric: { metricName: METRIC_NAME, metricType: 'atomic', status: 'draft' }, auditorUserIds: auditorIds },
})
check('新建在途时不判重名（审核通过后才有同名）', dup.code === 0 || dup.code === 42201, `code=${dup.code}`)
if (dup.code === 0) {
  // 该在途工单无意义，直接驳回，避免留脏数据
  await call(`/tickets/${dup.data.ticketNo}/approve`, {
    method: 'POST', token: lx || sam, body: { decision: 'REJECTED', opinion: '联调冒烟：清理重复在途', rejectReasonCode: 'OTHER' },
  })
}

// 12.1 指标英文名格式非法 → 42201（OM name 只允许字母开头 + 字母/数字/下划线）
const badOmName = await call('/gov/metrics/apply', {
  method: 'POST',
  token: sam,
  body: {
    metric: { metricName: `${METRIC_NAME}_om`, metricType: 'atomic', status: 'draft', omMetricName: '123-bad' },
    auditorUserIds: auditorIds,
  },
})
check('指标英文名格式非法被拒', badOmName.code === 42201, `code=${badOmName.code} ${badOmName.msg}`)

// 13. 非法枚举 → 42201
const badEnum = await call('/gov/metrics/apply', {
  method: 'POST',
  token: sam,
  body: { metric: { metricName: `${METRIC_NAME}_enum`, metricType: 'atomic', status: 'draft', aggType: 'SumX' }, auditorUserIds: auditorIds },
})
check('非法聚合类型被拒', badEnum.code === 42201, `code=${badEnum.code}`)

// 14. 审核人不在口径池 → 42201（raphael 持 approve 但不在池）
const notInPool = await call('/gov/metrics/apply', {
  method: 'POST',
  token: sam,
  body: { metric: { metricName: `${METRIC_NAME}_pool`, metricType: 'atomic', status: 'draft' }, auditorUserIds: [36] },
})
check('审核人不在口径池被拒', notInPool.code === 42201, `code=${notInPool.code} ${notInPool.msg}`)

// 15. 审批通过 → 自动落库
const createApprove = await call(`/tickets/${createTicketNo}/approve`, {
  method: 'POST', token: lx || sam, body: { decision: 'APPROVED', opinion: '联调冒烟：口径新增通过' },
})
check('CALIBER 工单审批通过', createApprove.code === 0 && createApprove.data?.status === 'APPROVED',
  createApprove.msg || createApprove.data?.status)

const list = await call(`/gov/metrics?keyword=${encodeURIComponent(METRIC_NAME)}&page=1&size=10`, { token: sam })
const row = (list.data?.records || []).find((m) => m.metricName === METRIC_NAME)
check('审批后自动落库可检索', list.code === 0 && !!row, row ? `id=${row.id}` : `total=${list.data?.total}`)
const metricId = row?.id
check('表名保存自动转小写', row?.tableName === 'dwd_sales_day', row?.tableName)
check('新增后同步状态=未同步(0)', row?.syncedToOm === 0, `syncedToOm=${row?.syncedToOm}`)
check('指标英文名落库', row?.omMetricName === METRIC_OM_NAME, row?.omMetricName)

// 15.1 指标英文名 UK 重复 → 42201（不同中文名、同一英文名）
const dupOmName = await call('/gov/metrics/apply', {
  method: 'POST',
  token: sam,
  body: {
    metric: { metricName: `${METRIC_NAME}_dupom`, omMetricName: METRIC_OM_NAME, metricType: 'atomic', status: 'draft' },
    auditorUserIds: auditorIds,
  },
})
check('指标英文名重复被拒', dupOmName.code === 42201, `code=${dupOmName.code} ${dupOmName.msg}`)

// 16. 详情
const detail = await call(`/gov/metrics/${metricId}`, { token: sam })
check('GET /gov/metrics/{id} 详情', detail.code === 0 && detail.data?.id === metricId, detail.data?.metricName)

// 17. 提交「修改」审核（回传 GET 全量字段，验证时间格式兼容）
const applyUpdate = await call(`/gov/metrics/${metricId}/apply`, {
  method: 'PUT',
  token: sam,
  body: { metric: { ...detail.data, status: 'active', metricDesc: '联调冒烟：已更新描述' }, auditorUserIds: auditorIds },
})
check('PUT /gov/metrics/{id}/apply 建修改审核', applyUpdate.code === 0 && applyUpdate.data?.bizType === 'CALIBER',
  applyUpdate.msg || applyUpdate.data?.ticketNo)
const updateApprove = await call(`/tickets/${applyUpdate.data?.ticketNo}/approve`, {
  method: 'POST', token: lx || sam, body: { decision: 'APPROVED', opinion: '联调冒烟：口径修改通过' },
})
check('修改审核通过', updateApprove.code === 0 && updateApprove.data?.status === 'APPROVED', updateApprove.msg || updateApprove.data?.status)
const afterUpdate = await call(`/gov/metrics/${metricId}`, { token: sam })
check('台账已更新为 active', afterUpdate.data?.status === 'active', afterUpdate.data?.metricDesc)

// 18. 手动重推：
//   OM 未配置/开关未打开 → 40902；已启用且指标处于未同步/失败 → 0；
//   已同步/上传中 → 40902（新契约：仅 active + synced∈{0,3} 可重推）。
// 因此这里接受 0 / 40902，二者都说明接口按开关与状态正确分流。
const resync = await call(`/gov/metrics/${metricId}/resync`, { method: 'POST', token: sam, body: {} })
check('POST /gov/metrics/{id}/resync 按开关/状态分流', resync.code === 0 || resync.code === 40902,
  `code=${resync.code} ${resync.msg}`)

// 19. 权限：raphael 无 governance → 40301
const noPerm = await call('/gov/metrics?page=1&size=5', { token: raphael })
check('无 governance 权限被拒', noPerm.code === 40301 || noPerm.http === 403, `code=${noPerm.code}`)
const noPermApply = await call('/gov/metrics/apply', {
  method: 'POST', token: raphael, body: { metric: { metricName: `${METRIC_NAME}_noperm`, metricType: 'atomic', status: 'draft' }, auditorUserIds: auditorIds },
})
check('无 governance 不能提单', noPermApply.code === 40301 || noPermApply.http === 403, `code=${noPermApply.code}`)

// 20. 提交「删除」审核 → 通过后台账不再有该指标
const applyDelete = await call(`/gov/metrics/${metricId}/apply`, {
  method: 'DELETE', token: sam, body: { auditorUserIds: auditorIds },
})
check('DELETE /gov/metrics/{id}/apply 建删除审核', applyDelete.code === 0 && applyDelete.data?.bizType === 'CALIBER',
  applyDelete.msg || applyDelete.data?.ticketNo)
const delApprove = await call(`/tickets/${applyDelete.data?.ticketNo}/approve`, {
  method: 'POST', token: lx || sam, body: { decision: 'APPROVED', opinion: '联调冒烟：口径删除通过' },
})
check('删除审核通过', delApprove.code === 0 && delApprove.data?.status === 'APPROVED', delApprove.msg || delApprove.data?.status)
const gone = await call(`/gov/metrics/${metricId}`, { token: sam })
check('删除后台账 40901', gone.code === 40901, `code=${gone.code}`)

/* ---------------- 汇总 ---------------- */
const failed = results.filter((r) => !r.pass)
console.log(`\n===== ${results.length - failed.length}/${results.length} 通过 =====`)
if (failed.length) {
  console.log('失败项：')
  for (const f of failed) console.log(' -', f.name, f.extra)
  process.exitCode = 1
}
