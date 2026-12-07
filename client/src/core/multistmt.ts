/**
 * 多语句分隔符校验（与服务端 `TicketRequests.normalizeDelimiter` 同口径）。
 *
 * <p>单独放在 core 而不是组件里，是为了让「新建工单」和「重新提审弹窗」
 * 共用同一份规则 —— 两处校验口径一旦分叉，就会出现「这边能过、那边 42201」。
 *
 * <p>服务端规则：`multiStatement=true` 时必填，1~8 个可见 ASCII 字符，
 * 不得含引号 / 反斜杠 / 注释符（违反返回 42201）。最终裁决仍在服务端，
 * 这里只是让用户边输边看到原因。
 */
export function validateDelimiter(multi: boolean, d: string): string | null {
  if (!multi) return null
  const v = (d || '').trim()
  if (!v) return '多语句模式下分隔符必填'
  if (v.length > 8) return '分隔符最多 8 个字符'
  for (const ch of v) {
    const code = ch.charCodeAt(0)
    if (code <= 0x20 || code > 0x7e) return '分隔符只能是可见 ASCII 字符（不能有空格/中文）'
  }
  if (v.includes("'") || v.includes('"') || v.includes('\\') || v.includes('--') || v.includes('/*')) {
    return '分隔符不能包含引号、反斜杠或注释符'
  }
  return null
}

/**
 * 粗略判断一段 SQL 是不是多条语句：**分隔符后面还有非空白内容**。
 *
 * <p>只看分隔符、不做完整语法分析（那是服务端的职责）；即使误判，
 * 用户也能手动关掉多语句，代价很小 —— 反之漏判就会把多条语句当一条，
 * 服务端直接判「无法解析」，工作台里连工单都提不了。
 *
 * <p>注释先剔掉：`-- 说明\n;` 这种不算多条。
 */
export function looksMultiStatement(s: string): boolean {
  const body = s.replace(/--[^\n]*/g, ' ').replace(/\/\*[\s\S]*?\*\//g, ' ')
  return /;\s*[^\s;]/.test(body)
}

/**
 * 「写了多行语句，但没有分隔符」——典型是每行一条 SQL 直接换行。
 *
 * <p>这种内容服务端只能当成一条语句 → 解析失败。光提示「无法解析」用户会一头雾水，
 * 必须直接告诉他「缺分隔符」——这是唯一能自己修好的动作。
 */
export function looksUnseparatedStatements(s: string): boolean {
  if (looksMultiStatement(s)) return false
  const kw = /^(insert|update|delete|select|merge|replace|alter|create|drop|truncate)\b/i
  const heads = s
    .split('\n')
    .map((l) => l.replace(/--.*$/, '').trim())
    .filter((l) => l.length > 0)
    .filter((l) => kw.test(l))
  return heads.length > 1
}
