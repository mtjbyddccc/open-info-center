/**
 * assess.ts · 判定内核（可写集合评估 + 授权匹配）
 *
 * 这是全系统唯一的「风险度量」实现：所有等级评定、审批强度、备份要求
 * 都由「平台能保证的最大可写集合（blast radius）」推导而来。
 *
 * ⚠️ 当前实现是**演示级近似**（正则形态识别），用于客户端壳子与原型对齐。
 * 正式服务端必须换成真正的 AST 解析：
 *   MySQL → pingcap/tidb/parser
 *   PG    → pg_query_go
 * 但本文件的**函数签名与返回结构**即服务端契约，替换实现时保持不变。
 */
import type { Assessment, Grant, Hit, Level, ScopeJudgement, StmtAssessment } from '@/types'
import { classify } from './sql'

/* ============================================================
   0. 字典与配置
============================================================ */

export const LEVEL: Record<Level, { t: string; c: string; desc: string }> = {
  L1: { t: 'L1 表级', c: 'red', desc: '可写集合 = 全表，或不可逆结构变更' },
  L2: { t: 'L2 行集级', c: 'amber', desc: '可写集合 = 谓词限定的行集合' },
  L3: { t: 'L3 单行级', c: 'green', desc: '可写集合 ≤ 1 行（唯一键等值）' },
  RO: { t: '只读', c: 'blue', desc: 'SELECT 查询，无可写集合' },
}

export const LEVEL_RANK: Record<Level, number> = { RO: 0, L3: 1, L2: 2, L1: 3 }

export const LEVEL_HELP: Record<string, string> = {
  L1: '全表可写 —— 等价于把整张表的写权限交出去，必须二级审批 + 强制备份',
  L2: '行集可写 —— 受谓词/视图/RLS 限制，可自动审批，命中即执行',
  L3: '单行可写 —— 唯一键等值，最小可写集合，可免审命中',
}

export const SCOPE: Record<string, { t: string; c: string; desc: string }> = {
  VIEW: { t: '视图代理', c: 'blue', desc: 'MySQL 可更新视图 + WITH CHECK OPTION，数据库层强制行范围' },
  RLS: { t: 'PG RLS', c: 'purple', desc: 'PostgreSQL 行级安全策略 + FORCE ROW LEVEL SECURITY' },
  TEMPLATE: { t: '语句模板', c: 'green', desc: '参数化语句模板，命中模板即视为该语句被授权' },
  TABLE: { t: '整表', c: 'red', desc: '无行范围限制，可写集合 = 全表' },
}

/** 等级阈值（管理员可配，需求默认 L3=1 行、L2=10000 行） */
export const GRANT_CFG = {
  l3MaxRows: 1,
  l2MaxRows: 10000,
  exportRowThreshold: 10000,
  exportReviewRows: 10000,
}

/** 表元数据（用于影响行数预估；正式环境由 EXPLAIN 提供） */
export const TBL_META: Record<string, { rows: number; uniq: string[]; idx: string[] }> = {
  t_order: { rows: 3560000, uniq: ['order_no'], idx: ['status', 'created_at', 'user_id', 'dept_id'] },
  t_order_item: { rows: 8920000, uniq: [], idx: ['order_id', 'sku_id', 'created_at'] },
  t_payment: { rows: 3540000, uniq: ['pay_no'], idx: ['status', 'created_at', 'dept_id'] },
  t_activity_cfg: { rows: 128, uniq: ['name'], idx: [] },
  t_stock: { rows: 21000, uniq: ['sku_id'], idx: [] },
  t_user: { rows: 352000, uniq: ['mobile'], idx: ['dept_id', 'email', 'created_at'] },
  t_user_login_log: { rows: 12040000, uniq: [], idx: ['user_id', 'created_at'] },
  t_operation_log: { rows: 89300000, uniq: [], idx: ['created_at', 'user_id'] },
}

/* ============================================================
   1. 谓词解析：顶层拆分 / 恒真识别 / 范围判定
============================================================ */

/** 顶层拆分（忽略括号内、字符串内的 AND / OR） */
export function splitTop(s: string, op: string): string[] {
  const parts: string[] = []
  let depth = 0
  let cur = ''
  let q: string | null = null
  const opRe = new RegExp('^\\s*' + op + '\\s+', 'i')
  for (let i = 0; i < s.length; i++) {
    const c = s[i]
    if (q) {
      cur += c
      if (c === q && s[i - 1] !== '\\') q = null
      continue
    }
    if (c === "'" || c === '"' || c === '`') {
      q = c
      cur += c
      continue
    }
    if (c === '(') {
      depth++
      cur += c
      continue
    }
    if (c === ')') {
      depth--
      cur += c
      continue
    }
    // 顶层 + 前一个字符是空白（避免把 FOR 里的 OR 误判）
    if (depth === 0 && (i === 0 || /\s/.test(s[i - 1]))) {
      const m = s.slice(i).match(opRe)
      if (m) {
        parts.push(cur)
        cur = ''
        i += m[0].length - 1
        continue
      }
    }
    cur += c
  }
  parts.push(cur)
  return parts.map((x) => x.trim()).filter(Boolean)
}

/** 完全恒真谓词 */
const RE_TRUE_EXACT = [/^1\s*=\s*1$/, /^true$/i, /^'([^']*)'\s*=\s*'\1'$/, /^"([^"]*)"\s*=\s*"\1"$/]

/** 近似恒真谓词：语义上高度可能覆盖全表（保守判定） */
const RE_APPROX = [/^\w+\s*>\s*-\d+$/, /^\w+\s*>=\s*0$/, /^\w+\s+is\s+not\s+null$/i, /^\w+\s+is\s+true$/i]

export function truthOf(branch: string): 'true' | 'approx' | 'normal' {
  const t = branch
    .trim()
    .replace(/^\(|\)$/g, '')
    .trim()
  if (RE_TRUE_EXACT.some((r) => r.test(t))) return 'true'
  if (RE_APPROX.some((r) => r.test(t))) return 'approx'
  return 'normal'
}

/**
 * 范围判定：返回可写集合语义
 * 这是防「安全剧场」的核心 —— 识别伪 WHERE（1=1 / TRUE / id>=0 / IS NOT NULL / 恒真析取）
 */
export function judgeScope(where: string): ScopeJudgement {
  if (!where || !where.trim()) return { kind: 'none', label: '无 WHERE 条件' }

  const orParts = splitTop(where, 'OR')
  if (orParts.length > 1) {
    for (const p of orParts) {
      const k = truthOf(p)
      if (k === 'true') return { kind: 'true', label: '恒真析取（OR 存在恒真分支）' }
      if (k === 'approx') return { kind: 'approx', label: '近似恒真析取' }
    }
    return { kind: 'or', label: `OR 组合（${orParts.length} 个分支）`, parts: orParts }
  }

  const andParts = splitTop(where, 'AND')
  const kinds = andParts.map(truthOf)
  if (kinds.length && kinds.every((k) => k === 'true')) return { kind: 'true', label: '恒真合取' }
  if (kinds.some((k) => k === 'true' || k === 'approx')) return { kind: 'approx', label: '含恒真 / 近似恒真分支' }
  return { kind: 'normal', label: '普通谓词', parts: andParts }
}

/**
 * 影响行数预估（演示：唯一键 → 1；索引列 → 小量；否则全表）
 * 注意：绑定参数（:param）同样视为「单值等值」—— 服务端执行前才知道实参，
 * 但唯一键等值的可写集合上界仍是 1 行。
 */
export function estRows(table: string, where: string, scope: ScopeJudgement | null): number {
  const m = TBL_META[table] || { rows: 100000, uniq: [], idx: [] }
  if (scope && (scope.kind === 'none' || scope.kind === 'true' || scope.kind === 'approx')) return m.rows
  if (!where) return m.rows
  const w = where.toLowerCase()

  for (const u of m.uniq) {
    if (new RegExp("\\b" + u + "\\s*=\\s*[:'\"]?[\\w\\-]+").test(w)) return 1
    const inM = w.match(new RegExp('\\b' + u + '\\s+in\\s*\\(([^)]*)\\)'))
    if (inM) return Math.max(1, inM[1].split(',').filter((x) => x.trim()).length)
  }
  if (scope && scope.kind === 'or') {
    return Math.max(1, m.uniq.length ? 1 : Math.round(m.rows * 0.0006) * (scope.parts?.length || 1))
  }
  for (const ix of m.idx) {
    if (new RegExp('\\b' + ix + '\\b').test(w)) return Math.max(1, Math.round(m.rows * 0.0003))
  }
  return m.rows
}

/* ============================================================
   2. 单语句评估 → 可写集合 + 授权等级
============================================================ */

const DDL_TYPES = ['DROP', 'TRUNCATE', 'ALTER', 'CREATE', 'RENAME']

export function assessOne(s: { type: string; sql: string; readonly: boolean }): StmtAssessment {
  const t = s.type
  const r: StmtAssessment = {
    type: t,
    sql: s.sql,
    table: '',
    where: '',
    scope: null,
    level: 'RO',
    blast: '—',
    est: null,
    hits: [],
    readonly: s.readonly,
  }

  const tm = s.sql.match(/\b(?:FROM|INTO|UPDATE|TABLE)\s+([`"\w.]+)/i)
  if (tm) r.table = tm[1].split('.').pop()!.replace(/[`"]/g, '')

  const wm = s.sql.match(/\bWHERE\b([\s\S]*)$/i)
  if (wm) r.where = wm[1].replace(/;[\s\S]*$/, '').trim()

  /* --- 只读 --- */
  if (s.readonly) {
    r.blast = '—（无写入）'
    return r
  }

  /* --- 结构变更（DDL）：区分「不可逆」与「可回退」 --- */
  if (DDL_TYPES.includes(t)) {
    const irreversible =
      t === 'DROP' || t === 'TRUNCATE' || /DROP\s+COLUMN|MODIFY\s+COLUMN|CHANGE\s+COLUMN|DROP\s+INDEX/i.test(s.sql)

    if (t === 'CREATE') {
      r.level = 'L2'
      r.blast = '新表（0 行存量）'
      r.est = 0
      r.hits.push({ code: '—', sev: 'ok', text: '新建表 —— 无存量行可写，可写集合 = 新表内容，可直接回退（DROP）' })
      return r
    }

    if (irreversible) {
      r.level = 'L1'
      r.blast = t === 'TRUNCATE' || t === 'DROP' ? '全表（不可逆）' : '表结构（不可逆）'
      r.est = TBL_META[r.table] ? TBL_META[r.table].rows : null
      r.hits.push({
        code: t === 'TRUNCATE' || t === 'DROP' ? 'R2' : 'R5',
        sev: 'err',
        text:
          t === 'TRUNCATE' || t === 'DROP'
            ? 'DROP / TRUNCATE —— 可写集合 = 全表且不可逆，无 WHERE 条件可言'
            : '破坏性 DDL —— 表结构变更无行级回退手段',
      })
      if (/DROP\s+COLUMN|MODIFY\s+COLUMN|CHANGE\s+COLUMN/i.test(s.sql))
        r.hits.push({ code: 'R5', sev: 'err', text: '破坏性 DDL：删列 / 改列类型' })
      return r
    }

    /* 可回退的结构变更：ADD COLUMN / ADD INDEX / RENAME */
    r.level = 'L2'
    r.blast = '表结构（可回退）'
    r.est = 0
    r.hits.push({
      code: '—',
      sev: 'ok',
      text: '可回退的结构变更 —— 不触及存量行，可写集合 = 0 行存量，可用反向 DDL 回退',
    })
    if (/ADD\s+COLUMN/i.test(s.sql))
      r.hits.push({ code: '—', sev: 'ok', text: '新增列 —— 对存量行无影响，NOT NULL 且无默认值时需先回填' })
    if (/ADD\s+(UNIQUE\s+)?(KEY|INDEX)/i.test(s.sql))
      r.hits.push({ code: '—', sev: 'ok', text: '新增索引 —— 大表上会持锁，需评估执行窗口' })
    return r
  }

  /* --- INSERT --- */
  if (t === 'INSERT' || t === 'REPLACE') {
    r.level = 'L2'
    r.blast = '0 行存量 + N 行新增'
    r.est = null
    r.hits.push({ code: '—', sev: 'warn', text: '新增写入不触及存量行，可写集合 = 新增行，反向操作为 DELETE' })
    return r
  }

  /* --- UPDATE / DELETE --- */
  const sc = judgeScope(r.where)
  r.scope = sc

  if (sc.kind === 'none') {
    r.level = 'L1'
    r.blast = '全表'
    r.est = TBL_META[r.table] ? TBL_META[r.table].rows : null
    r.hits.push({ code: 'R1', sev: 'err', text: '无 WHERE 条件 → 可写集合 = 全表，等价于把该表写权限整体交出' })
  } else if (sc.kind === 'true') {
    r.level = 'L1'
    r.blast = '全表'
    r.est = TBL_META[r.table] ? TBL_META[r.table].rows : null
    r.hits.push({ code: 'R1', sev: 'err', text: `恒真谓词（${sc.label}）→ 语义上等价于无 WHERE，判定为全表` })
  } else if (sc.kind === 'approx') {
    r.level = 'L1'
    r.blast = '全表'
    r.est = TBL_META[r.table] ? TBL_META[r.table].rows : null
    r.hits.push({ code: 'R1', sev: 'err', text: `近似恒真谓词（${sc.label}）→ 保守判定为全表` })
  } else {
    const n = estRows(r.table, r.where, sc)
    r.est = n
    if (n <= GRANT_CFG.l3MaxRows) {
      r.level = 'L3'
      r.blast = '≤ 1 行'
      r.hits.push({ code: '—', sev: 'ok', text: `唯一键等值 → 可写集合 ≤ ${GRANT_CFG.l3MaxRows} 行` })
    } else if (n <= GRANT_CFG.l2MaxRows) {
      r.level = 'L2'
      r.blast = `~ ${n.toLocaleString()} 行`
      r.hits.push({
        code: 'R3',
        sev: 'ok',
        text: `预估影响 ${n.toLocaleString()} 行，未超 L2 阈值 ${GRANT_CFG.l2MaxRows.toLocaleString()}`,
      })
    } else {
      r.level = 'L1'
      r.blast = `~ ${n.toLocaleString()} 行（超阈值）`
      r.hits.push({
        code: 'R3',
        sev: 'err',
        text: `预估影响 ${n.toLocaleString()} 行，超出 L2 阈值 ${GRANT_CFG.l2MaxRows.toLocaleString()}，需降级为 L1`,
      })
    }
  }
  return r
}

/** 多语句汇总评估（取最高等级 + 最大行数） */
export function assess(sql: string): Assessment {
  const st = classify(sql)
  const items = st.map(assessOne)

  let level: Level = 'RO'
  let est: number | null = null
  let table = ''
  items.forEach((a) => {
    if (LEVEL_RANK[a.level] > LEVEL_RANK[level]) level = a.level
    if (a.est != null && (est == null || a.est > est)) est = a.est
    if (!table && a.table) table = a.table
  })

  const hits: Hit[] = []
  items.forEach((a) => a.hits.forEach((h) => hits.push(h)))
  const main = items.find((a) => !a.readonly && a.scope) || items[0] || null

  return {
    stmts: items,
    level,
    est,
    table,
    hits,
    writeCount: items.filter((a) => !a.readonly).length,
    scope: main ? main.scope : null,
    blast: level === 'RO' ? '—（无写入）' : items.filter((a) => !a.readonly).map((a) => a.blast).join(' + '),
  }
}

/* ============================================================
   3. 授权匹配（命中免审）
============================================================ */

/** 骨架匹配：把 :param 视作通配 */
function skelMatch(t: string, s: string): boolean {
  if (t === s) return true
  const parts = t.split(/:\w+/).map((p) => p.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))
  try {
    return new RegExp('^' + parts.join('[^\\s,()]+') + '$', 'i').test(s)
  } catch {
    return false
  }
}

/** 取 SET 子句的列名（忽略括号内与字符串内的逗号） */
export function setCols(sql: string): string[] {
  const m = sql.match(/\bSET\b([\s\S]*?)(?:\bWHERE\b|$)/i)
  if (!m) return []
  const out: string[] = []
  let cur = ''
  let depth = 0
  let q: string | null = null
  for (const c of m[1]) {
    if (q) {
      cur += c
      if (c === q) q = null
      continue
    }
    if (c === "'" || c === '"' || c === '`') {
      q = c
      cur += c
      continue
    }
    if (c === '(') {
      depth++
      cur += c
      continue
    }
    if (c === ')') {
      depth--
      cur += c
      continue
    }
    if (c === ',' && depth === 0) {
      out.push(cur)
      cur = ''
      continue
    }
    cur += c
  }
  out.push(cur)
  return out
    .map((x) => x.trim().split(/\s*=/)[0].trim().replace(/[`"]/g, ''))
    .filter(Boolean)
}

/**
 * 语句模板匹配：模板约束两件事 —— ① 行范围（WHERE 骨架）② 被写列（SET 列集合）
 * 刻意不做「整句文本相等」：那样会把授权退化成「只能执行一模一样的 SQL」，
 * 既不实用，也违背「一次授权、多次合规执行」的设计目标。
 */
export function tmplMatches(tmpl: string, sql: string): boolean {
  if (!tmpl) return false
  const norm = (w: string) => w.replace(/\s+/g, ' ').trim().replace(/;$/, '')

  // ① 行范围
  const tw = (tmpl.match(/\bWHERE\b([\s\S]*)$/i) || [])[1]
  const sw = (sql.match(/\bWHERE\b([\s\S]*)$/i) || [])[1]
  if (tw === undefined || sw === undefined) {
    if (tw !== sw) return false
  } else if (!skelMatch(norm(tw), norm(sw))) return false

  // ② 被写列必须是模板 SET 列的子集（列级越权在模板授权下不成立）
  const tset = setCols(tmpl)
  if (tset.length) {
    const sset = setCols(sql)
    const extra = sset.filter((c) => tset.indexOf(c) < 0)
    if (extra.length) return false
  }
  return true
}

/** 从 WHERE 中提取行范围键（列 + 值），用于视图 / RLS 代理的二次校验 */
export function scopeKeyOf(where: string): { col: string; val: string } | null {
  if (!where) return null
  const m = where.match(/([`"\w]+)\s*(?:=|==|>=|<=|>|<)\s*([:'"`]?[\w.-]+)/i)
  if (!m) return null
  return { col: m[1].replace(/[`"]/g, ''), val: m[2].replace(/^[:'"`]+/, '') }
}

/** 判断语句是否落在授权的行范围内 */
export function withinScope(a: StmtAssessment, g: Grant): boolean {
  if (g.scopeKind === 'TABLE') return true
  if (g.scopeKind === 'TEMPLATE') return tmplMatches(g.tmpl || '', a.sql)
  if (g.scopeKind === 'VIEW' || g.scopeKind === 'RLS') {
    // 视图代理：客户端看不到基表，只能改视图；演示按表名一致 + 非恒真谓词判定
    if (a.table !== g.table) return false
    if (!a.scope || a.scope.kind === 'none' || a.scope.kind === 'true' || a.scope.kind === 'approx') return false
    // 行范围键必须与授权一致
    if (g.scopeCol) {
      const w = a.where || ''
      if (w.toLowerCase().indexOf(String(g.scopeCol).toLowerCase()) < 0) return false
      const k = scopeKeyOf(w)
      if (k && k.col.toLowerCase() === String(g.scopeCol).toLowerCase() && g.scopeVal != null && g.scopeVal !== '') {
        if (!/^[:@]/.test(k.val) && String(k.val) !== String(g.scopeVal)) return false
      }
    }
    return true
  }
  return false
}

/** 匹配生效授权（命中即免审） */
export function matchGrant(a: StmtAssessment, user: string, ds: string, grants: Grant[]): Grant | null {
  if (!a || a.level === 'RO') return null
  const cands = grants.filter(
    (g) => g.status === 'APPROVED' && g.subject === user && g.ds === ds && g.op === a.type && g.table === a.table,
  )
  for (const g of cands) {
    if (g.maxRows && a.est != null && a.est > g.maxRows) continue
    if (!withinScope(a, g)) continue
    if (LEVEL_RANK[a.level] > LEVEL_RANK[g.level]) continue // 语句等级超出授权等级
    return g
  }
  return null
}

/** 匹配过程可视化：逐步判定，用于展示「为什么命中 / 没命中」 */
export function matchChain(
  a: StmtAssessment,
  user: string,
  ds: string,
  grants: Grant[],
): { st: 'pass' | 'fail' | 'warn'; html: string }[] {
  const steps: { st: 'pass' | 'fail' | 'warn'; html: string }[] = []
  if (!a || a.level === 'RO') return steps

  steps.push({
    st: 'pass',
    html: `<b>语句等级评估</b> <span>：${LEVEL[a.level].t} · 可写集合 ${a.blast}</span>`,
  })

  const cands = grants.filter(
    (g) => g.status === 'APPROVED' && g.subject === user && g.ds === ds && g.op === a.type && g.table === a.table,
  )
  if (!cands.length) {
    steps.push({ st: 'fail', html: `<b>查找生效授权</b> <span>：${user} 在 ${ds} 上无 ${a.type} 授权</span>` })
    return steps
  }

  for (const g of cands) {
    steps.push({ st: 'pass', html: `<b>命中候选授权</b> <span>${g.id} · ${g.scopeDesc}</span>` })

    if (g.maxRows && a.est != null && a.est > g.maxRows) {
      steps.push({
        st: 'fail',
        html: `<b>规模上限校验</b> <span>：预估 ${a.est.toLocaleString()} 行 > 上限 ${g.maxRows.toLocaleString()} 行</span>`,
      })
      continue
    }
    steps.push({
      st: 'pass',
      html: `<b>规模上限校验</b> <span>：预估 ${a.est != null ? a.est.toLocaleString() : '—'} 行 ≤ 上限 ${g.maxRows.toLocaleString()} 行</span>`,
    })

    if (!withinScope(a, g)) {
      steps.push({ st: 'fail', html: `<b>可写集合比对</b> <span>：语句范围不在授权范围内</span>` })
      continue
    }
    steps.push({
      st: 'pass',
      html: `<b>可写集合比对</b> <span>：语句范围 ⊆ 授权范围（${SCOPE[g.scopeKind].t}${g.scopeCol ? ' · 行范围键 ' + g.scopeCol : ''}）</span>`,
    })

    if (LEVEL_RANK[a.level] > LEVEL_RANK[g.level]) {
      steps.push({
        st: 'fail',
        html: `<b>等级比对</b> <span>：语句 ${LEVEL[a.level].t} 超出授权 ${LEVEL[g.level].t}</span>`,
      })
      continue
    }
    steps.push({
      st: 'pass',
      html: `<b>等级比对</b> <span>：语句 ${LEVEL[a.level].t} ≤ 授权 ${LEVEL[g.level].t}</span>`,
    })

    if (g.autoApprove) {
      steps.push({
        st: 'pass',
        html: `<b>免审放行</b> <span>：该授权标记为命中免审 → 自动审批，服务端直接入执行队列</span>`,
      })
    } else {
      steps.push({ st: 'warn', html: `<b>转人工审批</b> <span>：该授权未标记命中免审 → 仍需审核人确认</span>` })
    }
    return steps
  }
  return steps
}
