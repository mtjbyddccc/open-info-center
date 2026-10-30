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
