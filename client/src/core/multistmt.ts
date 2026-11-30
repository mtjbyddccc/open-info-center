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
