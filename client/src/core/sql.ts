/**
 * sql.ts · 语句分类 + 语法高亮
 *
 * ⚠️ 重要：这里的 classify() 只是**客户端本地预判（体验层）**。
 * 安全底线在服务端：服务端必须独立 AST 解析重新判定，不信任这里的结论
 * （见需求文档 §1.4 原则 2「服务端永远不信客户端」）。
 * 将来接入真实解析器时，把 classify 换成 node-sql-parser 即可，签名保持不变。
 */
import type { Statement } from '@/types'

const KEYWORDS = /^(SELECT|FROM|WHERE|UPDATE|DELETE|INSERT|INTO|VALUES|SET|AND|OR|ORDER|GROUP|BY|LIMIT|OFFSET|JOIN|LEFT|RIGHT|INNER|OUTER|ON|AS|CREATE|TABLE|ALTER|DROP|TRUNCATE|RENAME|INDEX|ADD|COLUMN|UNIQUE|KEY|PRIMARY|SHOW|EXPLAIN|DESC|DESCRIBE|USE|NOT|NULL|LIKE|IN|BETWEEN|IS|FOR|IF|EXISTS|DEFAULT|INTERVAL|DISTINCT|CASE|WHEN|THEN|END|BEGIN|COMMIT|ROLLBACK)$/i
const FUNCTIONS = /^(NOW|CURDATE|CONCAT|IFNULL|DATE_SUB|DATE_FORMAT|COUNT|SUM|AVG|MAX|MIN|SUBSTRING|UPPER|LOWER)$/

export function esc(s: string): string {
  return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
}

/**
 * 简易 SQL 语法高亮（逐字符扫描，不破坏 HTML）
 * 返回 HTML 字符串，由 v-html 渲染
 */
export function highlightSQL(sql: string): string {
  let out = ''
  let i = 0
  while (i < sql.length) {
    const ch = sql[i]
    // 行注释
    if (ch === '-' && sql[i + 1] === '-') {
      let j = sql.indexOf('\n', i)
      if (j < 0) j = sql.length
      out += `<span class="tok-cmt">${esc(sql.slice(i, j))}</span>`
      i = j
      continue
    }
    // 字符串
    if (ch === "'") {
      let j = i + 1
      while (j < sql.length && sql[j] !== "'") j++
      out += `<span class="tok-str">${esc(sql.slice(i, j + 1))}</span>`
      i = j + 1
      continue
    }
    // 数字
    if (/[0-9]/.test(ch) && !/\w/.test(sql[i - 1] || ' ')) {
      let j = i
      while (j < sql.length && /[0-9.]/.test(sql[j])) j++
      out += `<span class="tok-num">${esc(sql.slice(i, j))}</span>`
      i = j
      continue
    }
    // 标识符 / 关键字 / 函数
    if (/[A-Za-z_]/.test(ch)) {
      let j = i
      while (j < sql.length && /\w/.test(sql[j])) j++
      const w = sql.slice(i, j)
      out += KEYWORDS.test(w)
        ? `<span class="tok-kw">${w}</span>`
        : FUNCTIONS.test(w)
          ? `<span class="tok-fn">${w}</span>`
          : esc(w)
      i = j
      continue
    }
    out += esc(ch)
    i++
  }
  return out
}

const READONLY_TYPES = ['SELECT', 'SHOW', 'EXPLAIN', 'DESC', 'DESCRIBE', 'USE']
/**
 * 语句分类（本地 SqlGuard）
 * - 白名单只读：SELECT / SHOW / EXPLAIN / DESC / DESCRIBE / USE
 * - SELECT ... FOR UPDATE 按写处理（会加锁）
 * - 解析失败（UNKNOWN）按写处理 —— fail-safe
 */
export function classify(sql: string): Statement[] {
  return sql
    .split(/;\s*\n/)
    .map((s) => s.replace(/--[^\n]*/g, '').trim())
    .filter((s) => s.replace(/\s/g, ''))
    .map((s) => {
      const m = s.match(
        /^(SELECT|SHOW|EXPLAIN|DESC|DESCRIBE|USE|INSERT|UPDATE|DELETE|REPLACE|CREATE|ALTER|DROP|TRUNCATE|RENAME)\b/i,
      )
      const type = m ? m[1].toUpperCase() : 'UNKNOWN'
      let readonly = READONLY_TYPES.includes(type)
      if (/FOR\s+UPDATE/i.test(s)) readonly = false
      if (type === 'UNKNOWN') readonly = false
      return { sql: s, type, readonly }
    })
}

/* ---------------- 轻量格式化 ----------------
 *
 * 为什么自己写而不引 `sql-formatter`：
 *  - 客户端是 Electron 打包分发的，多一个运行时依赖就多一份体积与供应链面；
 *  - 这里只需要「关键字大写 + 主子句换行」，不是完整的排版引擎，
 *    几十行正则足够覆盖九成场景，且行为完全可预期。
 *
 * 铁律：<b>只改大小写和空白，绝不改语法结构</b>。
 * 因此字符串字面量、注释、带引号标识符必须整体跳过 ——
 * 否则 `'select'` 会被改成 `'SELECT'`，`[select]` 这种大小写敏感的列名会被改坏。
 */

/** 主子句：前面换行。长短语必须排在短词之前，否则 `LEFT JOIN` 会被 `JOIN` 抢走 */
const BREAK_CLAUSES = [
  'LEFT OUTER JOIN',
  'RIGHT OUTER JOIN',
  'FULL OUTER JOIN',
  'INNER JOIN',
  'CROSS JOIN',
  'LEFT JOIN',
  'RIGHT JOIN',
  'OUTER JOIN',
  'GROUP BY',
  'ORDER BY',
  'UNION ALL',
  'INSERT INTO',
  'SELECT',
  'FROM',
  'WHERE',
  'HAVING',
  'LIMIT',
  'OFFSET',
  'VALUES',
  'UPDATE',
  'DELETE',
  'SET',
  'JOIN',
  'UNION',
]

/** 只做大写、不换行的常用关键字（JOIN 系列已在 BREAK_CLAUSES，不要重复） */
const PLAIN_KEYWORDS = [
  'DISTINCT',
  'AS',
  'AND',
  'OR',
  'ON',
  'NOT',
  'NULL',
  'LIKE',
  'IN',
  'BETWEEN',
  'IS',
  'EXISTS',
  'CASE',
  'WHEN',
  'THEN',
  'ELSE',
  'END',
  'ASC',
  'DESC',
  'CREATE',
  'ALTER',
  'DROP',
  'TRUNCATE',
  'TABLE',
  'INTO',
  'COUNT',
  'SUM',
  'AVG',
  'MIN',
  'MAX',
]

/** 把 SQL 切成「参与格式化 / 原样保留」两类片段 */
function splitSqlSegments(input: string): { code: boolean; text: string }[] {
  const parts: { code: boolean; text: string }[] = []
  let buf = ''
  const flush = () => {
    if (buf) {
      parts.push({ code: true, text: buf })
      buf = ''
    }
  }
  let i = 0
  while (i < input.length) {
    const c = input[i]
    const n = input[i + 1]
    if (c === '-' && n === '-') {
      flush()
      let j = input.indexOf('\n', i)
      if (j < 0) j = input.length
      parts.push({ code: false, text: input.slice(i, j) })
      i = j
    } else if (c === '/' && n === '*') {
      flush()
      const j = input.indexOf('*/', i + 2)
      const end = j < 0 ? input.length : j + 2
      parts.push({ code: false, text: input.slice(i, end) })
      i = end
    } else if (c === "'" || c === '"' || c === '`') {
      flush()
      let j = i + 1
      while (j < input.length) {
        // 两个连续引号是转义（'' 表示一个单引号），不能当成结束
        if (input[j] === c && input[j + 1] === c) {
          j += 2
          continue
        }
        if (input[j] === c) {
          j++
          break
        }
        j++
      }
      parts.push({ code: false, text: input.slice(i, j) })
      i = j
    } else if (c === '[') {
      // SQL Server 方括号标识符：内容可能就是关键字，绝不能大写
      flush()
      const j = input.indexOf(']', i)
      const end = j < 0 ? input.length : j + 1
      parts.push({ code: false, text: input.slice(i, end) })
      i = end
    } else {
      buf += c
      i++
    }
  }
  flush()
  return parts
}

/** 只处理代码片段：关键字大写 + 主子句换行 */
function formatCodeSegment(seg: string): string {
  let s = seg
  for (const k of BREAK_CLAUSES) {
    s = s.replace(new RegExp(`\\b${k.replace(/ /g, '\\s+')}\\b`, 'gi'), k)
  }
  for (const k of PLAIN_KEYWORDS) {
    s = s.replace(new RegExp(`\\b${k}\\b`, 'gi'), k)
  }
  // 主子句前换行（连同它前面的空白一起去掉，避免留下尾随空格）
  for (const k of BREAK_CLAUSES) {
    s = s.replace(new RegExp(`[ \\t]*\\b${k.replace(/ /g, '\\s+')}\\b`, 'g'), `\n${k}`)
  }
  // AND / OR 另起一行并缩进两格：这是读 WHERE 条件最容易扫的排版
  s = s.replace(/[ \t]*\b(AND|OR)\b/g, '\n  $1')
  // 收拾上面制造出来的空行与行首空白；段首的换行丢掉（拼接处已有上下文）
  s = s.replace(/\n[ \t]*/g, '\n').replace(/\n{3,}/g, '\n\n').replace(/^\n+/, '')
  return s
}

/**
 * SQL 轻量格式化。
 *
 * <p>只做三件事：关键字大写、主子句换行、AND/OR 缩进换行。
 * <b>不重排括号内的嵌套、不动字符串/注释/引号标识符的原样内容</b>，
 * 保证格式化前后语义完全一致。
 */
export function formatSql(input: string): string {
  const parts = splitSqlSegments(input)
  let out = ''
  for (const p of parts) out += p.code ? formatCodeSegment(p.text) : p.text
  // 语句之间留一个空行（`;` 之后），多条 SQL 放在一起时可读性最好
  return out.replace(/;[ \t]*\n(?!\n)/g, ';\n\n').replace(/\n{3,}/g, '\n\n').trim()
}

/** 生成 mm-dd hh:mm 演示时间戳 */
export function nowStamp(): string {
  const n = new Date()
  const p = (v: number) => String(v).padStart(2, '0')
  return `${p(n.getMonth() + 1)}-${p(n.getDate())} ${p(n.getHours())}:${p(n.getMinutes())}`
}

/** 生成 yyyy-mm-dd */
export function todayISO(): string {
  const n = new Date()
  const p = (v: number) => String(v).padStart(2, '0')
  return `${n.getFullYear()}-${p(n.getMonth() + 1)}-${p(n.getDate())}`
}

/** 在 todayISO 基础上加 n 天 */
export function addDaysISO(days: number): string {
  const n = new Date()
  n.setDate(n.getDate() + days)
  const p = (v: number) => String(v).padStart(2, '0')
  return `${n.getFullYear()}-${p(n.getMonth() + 1)}-${p(n.getDate())}`
}
