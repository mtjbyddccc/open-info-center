/**
 * api.ts · Mock API 层（纯内存，刷新即重置）
 *
 * ⭐ 这是将来接真实服务端时**唯一需要替换的文件**。
 * 所有方法签名按服务端契约设计：异步、失败抛错、返回纯数据。
 * 组件只依赖本文件导出的 `api` 对象，不直接碰 mock 数据。
 *
 * 已内置的服务端语义（不要挪到组件里）：
 *  - 工单提交时**重新 AST 解析**重新计算等级与可写集合（不信任客户端结论）
 *  - 会签：须全部通过才转「待执行」，任一驳回即终态
 *  - 执行：只有提交人本人、且工单处于 APPROVED 才可触发
 *  - 每次业务动作写审计日志
 */
import type {
  Assessment,
  AuditLog,
  CurrentUser,
  Grant,
  GrantRequest,
  Ticket,
} from '@/types'
import { assess, matchGrant } from '@/core/assess'
import { nowStamp } from '@/core/sql'
import {
  ORDER_COLS,
  ORDER_ROWS,
  SEED_GRANT_REQUESTS,
  SEED_GRANTS,
  SEED_QUERY_HIST,
  SEED_RECONCILE,
  SEED_ROLES,
  SEED_TICKETS,
  SEED_USER_DS_GRANTS,
  USERS,
  seedAuditLogs,
  type DataSource,
  type Role,
  type UserDsGrant,
  DS_LIST,
} from './seed'

/* ============================================================
   内存状态
============================================================ */

interface State {
  tickets: Ticket[]
  grants: Grant[]
  grantRequests: GrantRequest[]
  auditLogs: AuditLog[]
  queryHist: [string, string, string, string][]
  roles: Role[]
  userDsGrants: UserDsGrant
  dsList: DataSource[]
}

function deepClone<T>(v: T): T {
  return JSON.parse(JSON.stringify(v)) as T
}

function freshState(): State {
  return {
    tickets: deepClone(SEED_TICKETS),
    grants: deepClone(SEED_GRANTS),
    grantRequests: deepClone(SEED_GRANT_REQUESTS),
    auditLogs: seedAuditLogs(),
    queryHist: deepClone(SEED_QUERY_HIST),
    roles: deepClone(SEED_ROLES),
    userDsGrants: deepClone(SEED_USER_DS_GRANTS),
    dsList: deepClone(DS_LIST),
  }
}

const state: State = freshState()

/** 重置全部 mock 数据（仅开发调试用） */
export function resetMock(): void {
  Object.assign(state, freshState())
}

/** 模拟网络延迟 */
function delay(ms = 160): Promise<void> {
  return new Promise((r) => setTimeout(r, ms))
}

/** 写审计（服务端记录） */
function pushAudit(
  user: string,
  dept: string,
  action: string,
  ds: string,
  detail: string,
  source: 'CLIENT' | 'DB' | 'SERVER' = 'SERVER',
): void {
  state.auditLogs.unshift({
    ts: nowStamp(),
    user,
    dept,
    action,
    ds,
    detail,
    ip: '192.168.3.21',
    source,
  })
  if (state.auditLogs.length > 200) state.auditLogs.pop()
}

/** 工单号生成：T + yyyyMMdd + 4 位序号 */
function nextTicketNo(): string {
  const d = new Date()
  const p = (v: number) => String(v).padStart(2, '0')
  const prefix = `T${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}`
  const used = state.tickets.filter((t) => t.no.startsWith(prefix)).length
  return prefix + String(used + 1).padStart(4, '0')
}

/** 授权申请单号生成 */
function nextGrantReqNo(): string {
  const d = new Date()
  const p = (v: number) => String(v).padStart(2, '0')
  const prefix = `GR${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}`
  const used = state.grantRequests.filter((r) => r.id.startsWith(prefix)).length
  return prefix + String(used + 1).padStart(3, '0')
}

/** 授权编号生成（生效后） */
function nextGrantId(): string {
  const d = new Date()
  const p = (v: number) => String(v).padStart(2, '0')
  return `G${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}${String(state.grants.length + 1).padStart(2, '0')}`
}

/* ============================================================
   1. 认证
============================================================ */

export const authApi = {
  /** 模拟企微扫码登录：按演示角色返回用户 */
  login(roleKey: string): Promise<CurrentUser> {
    const u = USERS[roleKey]
    if (!u) return Promise.reject(new Error('未知演示身份'))
    pushAudit(u.name, u.dept, 'LOGIN', '—', '企微扫码登录 · Win11 · InfoCenter v1.0.0')
    return delay().then(() => deepClone(u))
  },
}

/* ============================================================
   2. 数据源
============================================================ */

export const dsApi = {
  /** 全部数据源（管理员用） */
  listAll(): Promise<DataSource[]> {
    return delay().then(() => deepClone(state.dsList))
  },

  /** 当前用户可见数据源（须有可查询授权，未授权不下发） */
  listForUser(userKey: string): Promise<DataSource[]> {
    const grants = state.userDsGrants[userKey] || {}
    return delay().then(() => deepClone(state.dsList.filter((d) => grants[d.name]?.q === 1)))
  },

  /** 某数据源可选审核人 */
  auditorsOf(dsName: string): Promise<string[]> {
    const ds = state.dsList.find((d) => d.name === dsName)
    return delay(60).then(() => deepClone(ds ? ds.auditors : []))
  },

  /** 新增数据源 */
  create(payload: DataSource): Promise<void> {
    return delay().then(() => {
      state.dsList.push(deepClone(payload))
    })
  },
}

/* ============================================================
   3. 工作台（查询执行）
============================================================ */

export interface QueryResult {
  cols: string[]
  rows: (string | number)[][]
  ms: number
  rowsAffected: number
}

export const queryApi = {
  /** 执行只读查询（真实实现为主进程直连只读账号） */
  run(sql: string, ds: string, user: CurrentUser): Promise<QueryResult> {
    const started = Date.now()
    return delay(220).then(() => {
      state.queryHist.unshift([nowStamp(), ds, sql.slice(0, 60), '成功'])
      if (state.queryHist.length > 30) state.queryHist.pop()
      pushAudit(user.name, user.dept, 'QUERY', ds, `${sql.slice(0, 120)}（10 行 · 0.22s）`, 'CLIENT')
      return {
        cols: deepClone(ORDER_COLS),
        rows: deepClone(ORDER_ROWS),
        ms: Date.now() - started,
        rowsAffected: ORDER_ROWS.length,
      }
    })
  },

  /** L3 开发测试库直连写（不过工单、不经服务端，仅记录操作日志） */
  directWrite(sql: string, ds: string, user: CurrentUser): Promise<{ rows: number; ms: number }> {
    const started = Date.now()
    return delay(180).then(() => {
      pushAudit(
        user.name,
        user.dept,
        'DIRECT',
        ds,
        `${sql.replace(/\s+/g, ' ').slice(0, 110)}（L3 库直连执行 · 影响 1 行）`,
        'CLIENT',
      )
      return { rows: 1, ms: Date.now() - started }
    })
  },

  history(): Promise<[string, string, string, string][]> {
    return delay(50).then(() => deepClone(state.queryHist))
  },
}

/* ============================================================
   4. 工单
============================================================ */

export interface CreateTicketPayload {
  title: string
  ds: string
  sql: string
  reason: string
  auditors: string[]
  expect: string
}

export const ticketApi = {
  list(): Promise<Ticket[]> {
    return delay(100).then(() => deepClone(state.tickets))
  },

  get(no: string): Promise<Ticket | null> {
    const t = state.tickets.find((x) => x.no === no)
    return delay(60).then(() => (t ? deepClone(t) : null))
  },

  /** 提交工单：服务端重新 AST 解析，不信任客户端结论 */
  create(payload: CreateTicketPayload, user: CurrentUser): Promise<Ticket> {
    return delay(400).then(() => {
      const a: Assessment = assess(payload.sql)
      if (!a.writeCount) throw new Error('工单中未识别到变更语句')

      const hits = matchGrant(
        a.stmts.find((s) => !s.readonly) || a.stmts[0],
        user.name,
        payload.ds,
        state.grants,
      )

      const no = nextTicketNo()
      const risk = a.level === 'L1' ? 'HIGH' : a.level === 'L2' ? 'MID' : 'LOW'
      const stmts = a.stmts.filter((s) => !s.readonly)

      const ticket: Ticket = {
        no,
        title: payload.title,
        ds: payload.ds,
        submitter: user.name,
        risk,
        // 命中免审授权 → 直接进「待执行」，仍需提交人点击执行
        status: hits ? 'APPROVED' : 'PENDING',
        createdAt: nowStamp(),
        auditors: payload.auditors,
        approvals: {},
        autoApproved: !!hits,
        reason: payload.reason,
        expect: payload.expect,
        risks: a.hits.filter((h) => h.sev === 'err' || h.sev === 'warn').map((h) => h.code).filter((c) => c !== '—'),
        level: a.level,
        blast: a.blast,
        grantId: hits ? hits.id : '',
        sqls: stmts.map((s) => ({ type: s.type, est: s.est != null ? `~${s.est.toLocaleString()}` : s.blast, text: s.sql })),
        flow: [],
      }

      ticket.flow.push({
        t: ticket.createdAt,
        u: user.name,
        a: '提交工单',
        cls: '',
        note: `服务端预检通过 · 可写集合 ${a.blast}（${a.level}）· 已选 ${payload.auditors.length} 位审核人${
          payload.auditors.length > 1 ? '会签（任一驳回即终态）' : ''
        }`,
      })

      if (hits) {
        ticket.flow.push({
          t: nowStamp(),
          u: '系统',
          a: '命中授权自动审批',
          cls: 't-green',
          note: `命中生效授权 ${hits.id}（${hits.scopeDesc}），跳过人工审批，等待提交人执行`,
        })
        pushAudit(user.name, user.dept, 'G_HIT', payload.ds, `变更命中授权 ${hits.id} · 自动审批`, 'SERVER')
      }

      state.tickets.unshift(ticket)
      pushAudit(user.name, user.dept, 'SUBMIT', payload.ds, `提交工单 ${no}（${payload.title}）`, 'SERVER')
      return deepClone(ticket)
    })
  },

  /** 会签审批：全部通过才转「待执行」，任一驳回即终态 */
  approve(no: string, auditor: string, decision: 'APPROVED' | 'REJECTED', opinion: string): Promise<Ticket> {
    return delay(300).then(() => {
      const t = state.tickets.find((x) => x.no === no)
      if (!t) throw new Error('工单不存在')
      if (t.status !== 'PENDING') throw new Error('工单不在待审核状态，无法审批')
      if (!t.auditors.includes(auditor)) throw new Error('你不是本工单的审核人，无权审批')

      const at = nowStamp()
      t.approvals[auditor] = { r: decision === 'APPROVED' ? 'ok' : 'no', note: opinion, at }

      if (decision === 'REJECTED') {
        t.status = 'REJECTED'
        t.flow.push({
          t: at,
          u: auditor,
          a: '审批驳回（会签终止）',
          cls: 't-red',
          note: `${opinion} · 会签模式下任一驳回即终态，其余审核人无需再审`,
        })
        pushAudit(auditor, 'DBA 组', 'REJECT', t.ds, `审批驳回 ${no}（${opinion.slice(0, 40)}）`, 'SERVER')
        return deepClone(t)
      }

      const total = t.auditors.length
      const okCount = t.auditors.filter((a) => t.approvals[a]?.r === 'ok').length
      const allOk = okCount === total

      t.flow.push({
        t: at,
        u: auditor,
        a: allOk ? `审批通过（会签完成 ${okCount}/${total}）` : `审批通过（会签推进 ${okCount}/${total}）`,
        cls: 't-green',
        note: opinion,
      })

      if (allOk) {
        t.status = 'APPROVED'
        t.flow.push({
          t: at,
          u: '系统',
          a: '等待提交人执行',
          cls: 't-blue',
          note: `已企微通知提交人${t.submitter}：审核全部通过，请在客户端点击「立即执行」`,
        })
      }
      pushAudit(auditor, 'DBA 组', 'APPROVE', t.ds, `审批通过 ${no}`, 'SERVER')
      return deepClone(t)
    })
  },

  /** 提交人触发执行（唯一写入口仍为服务端） */
  execute(no: string, user: CurrentUser): Promise<Ticket> {
    return delay(600).then(() => {
      const t = state.tickets.find((x) => x.no === no)
      if (!t) throw new Error('工单不存在')
      if (t.status !== 'APPROVED') throw new Error('工单未处于待执行状态')
      if (t.submitter !== user.name) throw new Error('只有提交人本人可以触发执行')

      t.status = 'EXECUTING'
      t.flow.push({
        t: nowStamp(),
        u: user.name,
        a: '提交人触发执行',
        cls: 't-blue',
        note: '服务端 Executor 取出队列（变更账号），同数据源串行执行',
      })
      t.flow.push({ t: nowStamp(), u: '系统', a: `进入执行队列（${t.ds} 串行）`, cls: 't-gray', note: '' })

      // 模拟逐条执行
      t.sqls.forEach((s, i) => {
        const dur = (0.1 + i * 0.07).toFixed(2) + 's'
        s.exec = { status: 'SUCCESS', rows: i === 0 ? 1 : 1, dur }
      })
      t.status = 'SUCCESS'
      t.flow.push({
        t: nowStamp(),
        u: '系统',
        a: '执行成功',
        cls: 't-green',
        note: `已通知提交人与审核人（企微）· 执行前已生成备份快照`,
      })
      pushAudit(user.name, user.dept, 'EXEC', t.ds, `执行工单 ${no} · 成功`, 'SERVER')
      return deepClone(t)
    })
  },

  cancel(no: string, user: CurrentUser): Promise<Ticket> {
    return delay(200).then(() => {
      const t = state.tickets.find((x) => x.no === no)
      if (!t) throw new Error('工单不存在')
      if (!['DRAFT', 'PENDING', 'APPROVED'].includes(t.status))
        throw new Error('当前状态不可取消')
      if (t.submitter !== user.name) throw new Error('只有提交人可以取消')

      t.status = 'CANCELED'
      t.flow.push({ t: nowStamp(), u: user.name, a: '取消工单', cls: 't-gray', note: '' })
      pushAudit(user.name, user.dept, 'CANCEL', t.ds, `取消工单 ${no}`, 'SERVER')
      return deepClone(t)
    })
  },

  /** 执行失败后重新提审：会签进度重置 */
  resubmit(no: string, user: CurrentUser): Promise<Ticket> {
    return delay(250).then(() => {
      const t = state.tickets.find((x) => x.no === no)
      if (!t) throw new Error('工单不存在')
      if (t.status !== 'FAILED') throw new Error('只有执行失败的工单可重新提审')

      t.status = 'PENDING'
      t.approvals = {}
      t.sqls.forEach((s) => delete s.exec)
      t.flow.push({
        t: nowStamp(),
        u: user.name,
        a: '修正后重新提审',
        cls: 't-blue',
        note: '会签进度已重置，需全部审核人重新审批',
      })
      pushAudit(user.name, user.dept, 'SUBMIT', t.ds, `重新提审 ${no}`, 'SERVER')
      return deepClone(t)
    })
  },
}

/* ============================================================
   5. 授权
============================================================ */

export interface SubmitGrantPayload {
  ds: string
  table: string
  op: string
  sql: string
  scopeKind: Grant['scopeKind']
  scopeName: string
  scopeDesc: string
  maxRows: number
  level: Grant['level']
  from: string
  to: string
  autoApprove: boolean
  reason: string
}

export const grantApi = {
  /** 我的授权 */
  listMine(userKey: string): Promise<Grant[]> {
    const name = Object.values(USERS).find((u) => u.key === userKey)?.name
    return delay(100).then(() => deepClone(state.grants.filter((g) => g.subject === name)))
  },

  listAll(): Promise<Grant[]> {
    return delay(100).then(() => deepClone(state.grants))
  },

  listRequests(): Promise<GrantRequest[]> {
    return delay(100).then(() => deepClone(state.grantRequests))
  },

  getRequest(id: string): Promise<GrantRequest | null> {
    const r = state.grantRequests.find((x) => x.id === id)
    return delay(60).then(() => (r ? deepClone(r) : null))
  },

  /** 提交授权申请：服务端重新解析定级 */
  submit(payload: SubmitGrantPayload, user: CurrentUser): Promise<GrantRequest> {
    return delay(400).then(() => {
      const a = assess(payload.sql)
      const autoL3 = a.level === 'L3'

      const req: GrantRequest = {
        id: nextGrantReqNo(),
        subject: user.name,
        dept: user.dept,
        ds: payload.ds,
        op: payload.op,
        table: payload.table,
        scopeKind: payload.scopeKind,
        scopeName: payload.scopeName,
        scopeDesc: payload.scopeDesc,
        scopeCol: a.scope?.parts ? undefined : undefined,
        tmpl: payload.scopeKind === 'TEMPLATE' ? payload.sql : '',
        sql: payload.sql,
        maxRows: payload.maxRows,
        level: payload.level,
        from: payload.from,
        to: payload.to,
        autoApprove: payload.autoApprove,
        reason: payload.reason,
        status: autoL3 ? 'APPROVED' : 'PENDING',
        submittedAt: nowStamp(),
        approver: autoL3 ? '—' : '李四',
        level2: payload.level === 'L1' ? '待二级审批（安全）' : '—',
        auto: autoL3,
        flow: [
          {
            t: nowStamp(),
            u: user.name,
            a: '提交授权申请',
            cls: '',
            note: `服务端 AST 解析：可写集合 ${a.blast} · 预估等级 ${a.level}`,
          },
        ],
      }

      // L3 自动通过并落授权台账
      if (autoL3) {
        req.flow.push({
          t: nowStamp(),
          u: '系统',
          a: '自动通过并生效',
          cls: 't-green',
          note: 'L3 单行级：范围明确到唯一键等值，命中 L3 自动审批策略，无需人工审批',
        })
        state.grants.unshift({
          id: nextGrantId(),
          subject: user.name,
          dept: user.dept,
          ds: payload.ds,
          op: payload.op,
          table: payload.table,
          scopeKind: payload.scopeKind,
          scopeName: payload.scopeName,
          scopeDesc: payload.scopeDesc,
          tmpl: payload.scopeKind === 'TEMPLATE' ? payload.sql : '',
          maxRows: payload.maxRows,
          level: payload.level,
          from: payload.from,
          to: payload.to,
          autoApprove: payload.autoApprove,
          status: 'APPROVED',
          used: 0,
          lastUsed: '—',
          grantedBy: '系统自动审批',
          approvedAt: nowStamp(),
          reason: payload.reason,
        })
      }

      state.grantRequests.unshift(req)
      pushAudit(user.name, user.dept, 'G_REQ', payload.ds, `提交授权申请 ${req.id}（${payload.table} ${payload.op} · ${payload.level}）`, 'SERVER')
      return deepClone(req)
    })
  },

  /** 审批授权申请 */
  decide(id: string, decision: 'APPROVED' | 'REJECTED', opinion: string, auditor: string): Promise<GrantRequest> {
    return delay(300).then(() => {
      const r = state.grantRequests.find((x) => x.id === id)
      if (!r) throw new Error('申请单不存在')
      if (r.status !== 'PENDING') throw new Error('该申请单不在待审批状态')

      r.status = decision
      r.flow.push({
        t: nowStamp(),
        u: auditor,
        a: decision === 'APPROVED' ? '授权通过' : '授权驳回',
        cls: decision === 'APPROVED' ? 't-green' : 't-red',
        note: opinion,
      })

      if (decision === 'APPROVED') {
        state.grants.unshift({
          id: nextGrantId(),
          subject: r.subject,
          dept: r.dept,
          ds: r.ds,
          op: r.op,
          table: r.table,
          scopeKind: r.scopeKind,
          scopeName: r.scopeName,
          scopeDesc: r.scopeDesc,
          scopeCol: r.scopeCol,
          scopeVal: r.scopeVal,
          tmpl: r.tmpl,
          maxRows: r.maxRows,
          level: r.level,
          from: r.from,
          to: r.to,
          autoApprove: r.autoApprove,
          status: 'APPROVED',
          used: 0,
          lastUsed: '—',
          grantedBy: auditor,
          approvedAt: nowStamp(),
          reason: r.reason,
        })
      }

      pushAudit(
        auditor,
        'DBA 组',
        decision === 'APPROVED' ? 'G_OK' : 'G_NO',
        r.ds,
        `${decision === 'APPROVED' ? '授权通过并生效' : '授权驳回'} ${id}`,
        'SERVER',
      )
      return deepClone(r)
    })
  },

  /** 撤销授权（撤销后队列中未执行的工单一并作废） */
  revoke(id: string, user: CurrentUser): Promise<void> {
    return delay(200).then(() => {
      const g = state.grants.find((x) => x.id === id)
      if (!g) throw new Error('授权不存在')
      g.status = 'REVOKED'
      pushAudit(user.name, user.dept, 'G_REVOKE', g.ds, `撤销授权 ${id}`, 'SERVER')
    })
  },

  /** 续期 */
  renew(id: string, to: string): Promise<void> {
    return delay(200).then(() => {
      const g = state.grants.find((x) => x.id === id)
      if (!g) throw new Error('授权不存在')
      g.to = to
      if (g.status === 'EXPIRED') g.status = 'APPROVED'
    })
  },

  /** 授权使用统计 */
  usage(): Promise<{ id: string; used: number; lastUsed: string }[]> {
    return delay(60).then(() => state.grants.map((g) => ({ id: g.id, used: g.used, lastUsed: g.lastUsed })))
  },
}

/* ============================================================
   6. 审计
============================================================ */

export const auditApi = {
  list(): Promise<AuditLog[]> {
    return delay(100).then(() => deepClone(state.auditLogs))
  },

  reconcile(): Promise<typeof SEED_RECONCILE> {
    return delay(80).then(() => deepClone(SEED_RECONCILE))
  },

  /** 记录一次导出（导出为独立审计事件） */
  reportExport(user: CurrentUser, ds: string, table: string, rows: number, cols: number): Promise<void> {
    return delay(120).then(() => {
      pushAudit(user.name, user.dept, 'EXPORT', ds, `导出数据 ${table}（${rows.toLocaleString()} 行 · ${cols} 列）`, 'CLIENT')
    })
  },
}

/* ============================================================
   7. 管理
============================================================ */

export const adminApi = {
  roles(): Promise<Role[]> {
    return delay(80).then(() => deepClone(state.roles))
  },

  /** 切换角色权限点（系统角色核心权限锁定不可取消） */
  setRolePerms(code: string, perms: string[]): Promise<void> {
    return delay(120).then(() => {
      const r = state.roles.find((x) => x.code === code)
      if (!r) throw new Error('角色不存在')
      r.perms = perms
    })
  },

  /** 用户 × 数据源授权设置（开启可提单自动开启可查询；关闭可查询联动关闭可提单） */
  setUserDsGrant(userKey: string, dsName: string, patch: { q?: number; t?: number }): Promise<void> {
    return delay(120).then(() => {
      const m = (state.userDsGrants[userKey] ||= {})
      const cur = (m[dsName] ||= { q: 0, t: 0 })
      if (patch.q != null) cur.q = patch.q
      if (patch.t != null) cur.t = patch.t
      if (cur.t === 1) cur.q = 1
      if (cur.q === 0) cur.t = 0
    })
  },

  userDsGrants(): Promise<UserDsGrant> {
    return delay(80).then(() => deepClone(state.userDsGrants))
  },

  /** 用户列表（含角色，按演示身份推导） */
  users(): Promise<{ key: string; name: string; dept: string; roleTxt: string; lastLogin: string; status: 1 | 0 }[]> {
    const list = Object.values(USERS).map((u, i) => ({
      key: u.key,
      name: u.name,
      dept: u.dept,
      roleTxt: u.roleTxt,
      lastLogin: i === 0 ? '10-22 09:41' : i === 1 ? '10-22 10:05' : '10-21 18:12',
      status: 1 as const,
    }))
    return delay(60).then(() => list)
  },
}

/** 统一导出 */
export const api = {
  auth: authApi,
  ds: dsApi,
  query: queryApi,
  ticket: ticketApi,
  grant: grantApi,
  audit: auditApi,
  admin: adminApi,
}

export default api
