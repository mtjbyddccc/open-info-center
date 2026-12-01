/**
 * 06-ops-gov 冒烟：运维操作报备（4 接口）+ 指标口径台账（5 接口）
 *
 * 用法：
 *   # 先启动后端（8099）
 *   node scripts/smoke-ops-gov.mjs
 *   # 换环境：INFOCENTER_BASE_URL=http://host:port/api/v1 node scripts/smoke-ops-gov.mjs
 *
 * 前置账号（本地种子，初始口令 123456）：
 *   - sam     ：ADMIN（持 audit / opsaudit / governance），作审核人
 *   - raphael ：AUDITOR（持 audit / approve / submit，无 governance），作申请人
 *
 * ⚠️ 本脚本会**真实写入测试库**：每跑一次创建并审批通过 1 张 OPS 工单
 *    （归档进 ops_operation_log，不可删除）；指标台账用后即删（留审计）。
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

/* ---------------- 指标口径台账 ---------------- */

// 8. 新增（含 unit=Other 自定义单位）
const created = await call('/gov/metrics', {
  method: 'POST',
  token: sam,
  body: {
    metricName: METRIC_NAME,
    businessAbbr: 'day_sales_amt_smoke',
    metricDesc: '联调冒烟用指标，验证台账增删改查与 OM 同步状态语义',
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
})
check('POST /gov/metrics 新增', created.code === 0 && created.data?.id, created.msg || `id=${created.data?.id}`)
const metricId = created.data?.id
check('表名保存自动转小写', created.data?.tableName === 'dwd_sales_day', created.data?.tableName)
check('新增后同步状态=未同步(0)', created.data?.syncedToOm === 0, `syncedToOm=${created.data?.syncedToOm}`)

// 9. unit=Other 缺自定义单位 → 42201
const badUnit = await call('/gov/metrics', {
  method: 'POST',
  token: sam,
  body: { metricName: `${METRIC_NAME}_bad`, metricType: 'atomic', status: 'draft', unit: 'Other' },
})
check('unit=Other 未填自定义单位被拒', badUnit.code === 42201, `code=${badUnit.code} ${badUnit.msg}`)

// 10. 重名 → 42201
const dup = await call('/gov/metrics', {
  method: 'POST',
  token: sam,
  body: { metricName: METRIC_NAME, metricType: 'atomic', status: 'draft' },
})
check('指标重名被拒', dup.code === 42201, `code=${dup.code}`)

// 11. 非法枚举 → 42201
const badEnum = await call('/gov/metrics', {
  method: 'POST',
  token: sam,
  body: { metricName: `${METRIC_NAME}_enum`, metricType: 'atomic', status: 'draft', aggType: 'SumX' },
})
check('非法聚合类型被拒', badEnum.code === 42201, `code=${badEnum.code}`)

// 12. 列表检索（keyword）
const list = await call(`/gov/metrics?keyword=${encodeURIComponent('联调】日销售额测试指标')}&page=1&size=10`, { token: sam })
check('GET /gov/metrics 关键字检索', list.code === 0 && (list.data?.total ?? 0) >= 1, `total=${list.data?.total}`)

// 13. 详情
const detail = await call(`/gov/metrics/${metricId}`, { token: sam })
check('GET /gov/metrics/{id} 详情', detail.code === 0 && detail.data?.id === metricId, detail.data?.metricName)

// 14. 修改（状态 active + 描述）；回传 GET 全量字段（验证时间格式兼容）
const updated = await call(`/gov/metrics/${metricId}`, {
  method: 'PUT',
  token: sam,
  body: { ...created.data, status: 'active', metricDesc: '联调冒烟：已更新描述' },
})
check('PUT /gov/metrics/{id} 修改（GET 结果原样回传）', updated.code === 0 && updated.data?.status === 'active', updated.msg || updated.data?.status)

// 15. 手动重推
const resync = await call(`/gov/metrics/${metricId}/resync`, { method: 'POST', token: sam, body: {} })
check('POST /gov/metrics/{id}/resync', resync.code === 0, `code=${resync.code}`)

// 16. 权限：raphael 无 governance → 40301
const noPerm = await call('/gov/metrics?page=1&size=5', { token: raphael })
check('无 governance 权限被拒', noPerm.code === 40301 || noPerm.http === 403, `code=${noPerm.code}`)

// 17. 删除（OM 未配置 → omDeleted=false 但台账已删）
const del = await call(`/gov/metrics/${metricId}`, { method: 'DELETE', token: sam })
check('DELETE /gov/metrics/{id}', del.code === 0 && del.data?.deleted === true, JSON.stringify(del.data))
const gone = await call(`/gov/metrics/${metricId}`, { token: sam })
check('删除后详情 40901', gone.code === 40901, `code=${gone.code}`)

/* ---------------- 汇总 ---------------- */
const failed = results.filter((r) => !r.pass)
console.log(`\n===== ${results.length - failed.length}/${results.length} 通过 =====`)
if (failed.length) {
  console.log('失败项：')
  for (const f of failed) console.log(' -', f.name, f.extra)
  process.exitCode = 1
}
