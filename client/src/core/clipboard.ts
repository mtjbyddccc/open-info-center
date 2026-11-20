/**
 * clipboard.ts · 复制文本到剪贴板
 *
 * <p><b>为什么还要 fallback</b>：`navigator.clipboard` 只在安全上下文可用
 * （https 或 localhost）。Electron 里没问题，但用内网 IP 以 http 打开开发版时
 * 它是 `undefined`，直接调会抛异常 —— 用户点了「复制」却毫无反应，比不支持更糟。
 * 这里降级到隐藏 textarea + execCommand，覆盖那种场景。
 *
 * @returns 是否复制成功（调用方据此决定提示文案，不静默失败）
 */
export async function copyText(text: string): Promise<boolean> {
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
      return true
    }
  } catch {
    // 权限被拒 / 非安全上下文 → 走下面的降级
  }

  try {
    const ta = document.createElement('textarea')
    ta.value = text
    // 固定在视口外，避免插入时页面跳动或闪现一个输入框
    ta.setAttribute('readonly', '')
    ta.style.cssText = 'position:fixed;top:-9999px;left:-9999px;opacity:0'
    document.body.appendChild(ta)
    ta.select()
    const ok = document.execCommand('copy')
    document.body.removeChild(ta)
    return ok
  } catch {
    return false
  }
}
