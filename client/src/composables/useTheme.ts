/**
 * useTheme · 浅色 / 深色主题切换（本机偏好）
 *
 * <p>主题只影响视觉层：往 `<html>` 上写 `data-theme`，所有颜色由 CSS 变量决定。
 * 不参与任何业务逻辑，也不上传服务端。
 *
 * <p>为什么单独放在 composable 而不是 MainLayout：
 * 登录页没有 MainLayout，但同样需要跟随上次主题；`initTheme()` 在 main.ts 挂载前执行，
 * 避免先闪一下浅色再变深。
 */
import { readonly, ref } from 'vue'

export type ThemeMode = 'light' | 'dark'

const STORAGE_KEY = 'infocenter.theme'
const theme = ref<ThemeMode>('light')
let initialized = false

function apply(mode: ThemeMode) {
  const root = document.documentElement
  root.dataset.theme = mode
  // 让原生控件（滚动条 / 输入框 / 日期选择器）跟随主题
  root.style.colorScheme = mode
  const meta = document.querySelector('meta[name="theme-color"]')
  if (meta) meta.setAttribute('content', mode === 'dark' ? '#07080b' : '#f4f6fa')
}

/** 读取本机偏好并立即应用；localStorage 不可用（隐私模式）时退回浅色 */
export function initTheme() {
  if (initialized) return
  initialized = true
  let saved: string | null = null
  try {
    saved = localStorage.getItem(STORAGE_KEY)
  } catch {
    saved = null
  }
  theme.value = saved === 'dark' ? 'dark' : 'light'
  apply(theme.value)
}

export function useTheme() {
  initTheme()

  function setTheme(mode: ThemeMode) {
    theme.value = mode
    try {
      localStorage.setItem(STORAGE_KEY, mode)
    } catch {
      /* 存不了也不影响本次会话 */
    }
    apply(mode)
  }

  function toggleTheme() {
    setTheme(theme.value === 'dark' ? 'light' : 'dark')
  }

  return { theme: readonly(theme), setTheme, toggleTheme }
}
