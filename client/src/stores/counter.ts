/**
 * useCounterStore · 导航角标计数（待我审核 / 待审授权）
 * 各页面在业务动作后调用 refresh() 保持角标实时。
 */
import { defineStore } from 'pinia'
import { ref } from 'vue'
import api from '@/mock/api'
import { useAuthStore } from './auth'

export const useCounterStore = defineStore('counter', () => {
  const pendingTickets = ref(0)
  const pendingGrants = ref(0)

  async function refresh() {
    const auth = useAuthStore()
    const [tickets, requests] = await Promise.all([api.ticket.list(), api.grant.listRequests()])
    if (!auth.isAuditor) {
      pendingTickets.value = 0
      pendingGrants.value = 0
      return
    }
    const me = auth.currentUser?.name
    pendingTickets.value = tickets.filter(
      (t) => t.status === 'PENDING' && t.auditors.includes(me || '') && !t.approvals[me || ''],
    ).length
    pendingGrants.value = requests.filter((r) => r.status === 'PENDING').length
  }

  return { pendingTickets, pendingGrants, refresh }
})
