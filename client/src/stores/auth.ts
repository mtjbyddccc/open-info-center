/**
 * useAuthStore · 登录态与角色
 *
 * 角色只决定「能用哪些功能」（菜单可见性），是体验层。
 * 真正的权限校验在服务端逐接口进行（将来由 api 层 401/403 驱动）。
 */
import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import type { CurrentUser } from '@/types'
import api from '@/mock/api'
import { USERS } from '@/mock/seed'

export const useAuthStore = defineStore('auth', () => {
  const currentUser = ref<CurrentUser | null>(null)
  const loading = ref(false)

  const isLoggedIn = computed(() => currentUser.value !== null)
  const role = computed(() => currentUser.value?.role || '')
  const isAuditor = computed(() => ['AUDITOR', 'ADMIN'].includes(role.value))
  const isAdmin = computed(() => role.value === 'ADMIN')
  const canQuery = computed(() => !!currentUser.value)
  const canAudit = computed(() => isAuditor.value)

  async function login(roleKey: string) {
    loading.value = true
    try {
      currentUser.value = await api.auth.login(roleKey)
    } finally {
      loading.value = false
    }
    return currentUser.value
  }

  /** 演示用：切换身份（重新登录） */
  async function switchRole(roleKey: string) {
    currentUser.value = await api.auth.login(roleKey)
    return currentUser.value
  }

  function logout() {
    currentUser.value = null
  }

  return {
    currentUser,
    loading,
    isLoggedIn,
    role,
    isAuditor,
    isAdmin,
    canQuery,
    canAudit,
    login,
    switchRole,
    logout,
    USERS,
  }
})
