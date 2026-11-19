/**
 * useCounterStore · 导航角标计数
 *
 * 只统计**待我处理的变更工单**（`scope=pending`，服务端按 `ticket_approver` 算）。
 * 各页面在业务动作后调用 `refresh()` 保持角标实时。
 *
 * 为什么没有「待审授权」角标：授权不走申请单 —— 没有 `grant_request` 表，
 * 管理员用 `PUT /admin/grants` 直接配置并留审计，不存在「待我审批的授权申请」。
 */
import { defineStore } from 'pinia'
import { ref } from 'vue'
import ticketApi from '@/api/ticket'
import { useAuthStore } from './auth'

export const useCounterStore = defineStore('counter', () => {
  const pendingTickets = ref(0)

  async function refresh() {
    const auth = useAuthStore()
    if (!auth.isAuditor) {
      pendingTickets.value = 0
      return
    }
    try {
      const r = await ticketApi.list({ scope: 'pending', page: 1, size: 1 })
      pendingTickets.value = r.total
    } catch {
      // 角标拉取失败不影响主流程（比如无 approve 权限时服务端会拒）
      pendingTickets.value = 0
    }
  }

  return { pendingTickets, refresh }
})
