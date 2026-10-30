/**
 * useToast · 全局轻提示
 */
import { reactive } from 'vue'

export interface ToastItem {
  id: number
  msg: string
  type: 'ok' | 'warn'
}

const toasts = reactive<ToastItem[]>([])
let seq = 0

export function toast(msg: string, type: 'ok' | 'warn' = 'ok'): void {
  const id = ++seq
  toasts.push({ id, msg, type })
  setTimeout(() => {
    const i = toasts.findIndex((t) => t.id === id)
    if (i >= 0) toasts.splice(i, 1)
  }, 2600)
}

export function useToastState() {
  return toasts
}
