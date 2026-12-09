<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useTheme } from '@/composables/useTheme'
import { toast } from '@/composables/useToast'
import { API_BASE, CLIENT_VERSION } from '@/api/config'

const router = useRouter()
const auth = useAuthStore()
const { theme, toggleTheme } = useTheme()

/** 登录名（= 旧系统 sys_user.username，唯一登录键） */
const username = ref('')
/** 口令（只在内存，不写任何存储、不落日志） */
const password = ref('')

/**
 * 自测账号，仅用于点一下快速填登录名；口令统一 123456。
 *
 * 只用「信息管理中心」的人：
 *   sam       俞辉波 → ADMIN（提交人 + 撤销放行）
 *   raphael   汪枫   → AUDITOR（审核人）
 *   fuxiaobo  符小波 → AUDITOR（审核人 / 数据 Owner）
 *
 * 其余部门的账号虽然存在于共享的 sys_user 表里，但没有分配角色，
 * 登录后是零权限（所有接口 40301），不适合作为联调入口。
 */
const quickAccounts = ['sam', 'raphael', 'fuxiaobo']

/** 账号密码登录（唯一登录入口） */
async function doLogin() {
  const u = username.value.trim()
  const p = password.value
  if (!u || !p || auth.loading) return
  try {
    await auth.login(u, p)
    password.value = ''
    toast(`欢迎，${auth.currentUser?.name}（${auth.currentUser?.roleTxt || '未分配角色'}）`)
    router.push('/workbench')
  } catch {
    // 失败：清空口令，错误信息由卡片内 .auth-error 展示（不再额外弹 toast，避免重复）
    password.value = ''
  }
}

onMounted(() => {
  void auth.checkServer()
})
</script>

<template>
  <div id="pg-login">
    <div class="auth-card">
      <button
        class="auth-theme"
        type="button"
        :title="theme === 'dark' ? '切换到浅色主题' : '切换到深色主题'"
        :aria-label="theme === 'dark' ? '切换到浅色主题' : '切换到深色主题'"
        @click="toggleTheme"
      >
        <svg v-if="theme === 'dark'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <circle cx="12" cy="12" r="4.2" />
          <path d="M12 2.5v2M12 19.5v2M4.2 4.2l1.4 1.4M18.4 18.4l1.4 1.4M2.5 12h2M19.5 12h2M4.2 19.8l1.4-1.4M18.4 5.6l1.4-1.4" />
        </svg>
        <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <path d="M20.5 14.2A8.5 8.5 0 0 1 9.8 3.5 8.5 8.5 0 1 0 20.5 14.2Z" />
        </svg>
      </button>

      <!-- 品牌 -->
      <div class="auth-head">
        <div class="auth-logo">DB</div>
        <h1>InfoCenter</h1>
        <p class="auth-sub">数据库审计客户端</p>
      </div>

      <!-- 表单 -->
      <form class="auth-form" @submit.prevent="doLogin">
        <label class="auth-field">
          <span class="auth-label">用户名</span>
          <input
            v-model="username"
            type="text"
            placeholder="请输入用户名"
            autocomplete="username"
            :disabled="auth.loading"
          />
        </label>

        <label class="auth-field">
          <span class="auth-label">密码</span>
          <input
            v-model="password"
            type="password"
            placeholder="请输入密码"
            autocomplete="current-password"
            :disabled="auth.loading"
          />
        </label>

        <div v-if="auth.error" class="auth-error">{{ auth.error }}</div>

        <button
          class="auth-submit"
          type="submit"
          :disabled="auth.loading || !username.trim() || !password"
        >
          {{ auth.loading ? '登录中…' : '登 录' }}
        </button>
      </form>

      <!-- 页脚 -->
      <div class="auth-foot">
        <span class="auth-dot" :class="{ off: auth.online === false }"></span>
        <span>{{ auth.online === false ? '服务未连接' : '服务已连接' }}</span>
        <span class="auth-sep">·</span>
        <span>v{{ CLIENT_VERSION }}</span>
      </div>

      <div class="auth-hint" :title="API_BASE">
        测试账号
        <a v-for="a in quickAccounts" :key="a" @click="username = a">{{ a }}</a>
      </div>
    </div>
  </div>
</template>

<style scoped>
/* ============================================================
   登录页 · 单卡片居中布局
   （#pg-login 背景沿用 layout.css，卡片内全部走这里）
============================================================ */

.auth-card {
  width: 340px;
  padding: 40px 36px 28px;
  background: #fff;
  border-radius: 14px;
  box-shadow: 0 24px 64px rgba(4, 12, 26, 0.45), 0 2px 8px rgba(4, 12, 26, 0.12);
}

/* ---------- 品牌 ---------- */
.auth-head {
  text-align: center;
  margin-bottom: 30px;
}
.auth-logo {
  width: 46px;
  height: 46px;
  margin: 0 auto 14px;
  border-radius: 13px;
  background: linear-gradient(135deg, #4a7bec 0%, #2b5fd9 100%);
  color: #fff;
  font-size: 16px;
  font-weight: 700;
  letter-spacing: 0.5px;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 6px 16px rgba(43, 95, 217, 0.32);
}
.auth-head h1 {
  margin: 0;
  font-size: 19px;
  font-weight: 700;
  color: var(--text);
  letter-spacing: 0.3px;
}
.auth-sub {
  margin: 6px 0 0;
  font-size: 12.5px;
  color: var(--text-3);
}

/* ---------- 表单 ---------- */
.auth-form {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.auth-field {
  display: block;
}
.auth-label {
  display: block;
  margin-bottom: 6px;
  font-size: 12.5px;
  color: var(--text-2);
}
.auth-field input {
  width: 100%;
  height: 40px;
  padding: 0 12px;
  border: 1px solid var(--border-2);
  border-radius: 8px;
  font-size: 13.5px;
  color: var(--text);
  background: #fff;
  outline: none;
  box-sizing: border-box;
  transition: border-color 0.15s, box-shadow 0.15s;
}
.auth-field input::placeholder {
  color: #b6bfcc;
}
.auth-field input:hover:not(:disabled) {
  border-color: #c3cddb;
}
.auth-field input:focus {
  border-color: var(--primary);
  box-shadow: 0 0 0 3px rgba(43, 95, 217, 0.12);
}
.auth-field input:disabled {
  background: #f6f8fa;
  cursor: not-allowed;
}

.auth-submit {
  height: 40px;
  margin-top: 4px;
  border: none;
  border-radius: 8px;
  background: linear-gradient(135deg, #4a7bec 0%, #2b5fd9 100%);
  color: #fff;
  font-size: 14px;
  font-weight: 500;
  letter-spacing: 1px;
  cursor: pointer;
  transition: filter 0.15s, transform 0.08s;
}
.auth-submit:hover:not(:disabled) {
  filter: brightness(1.06);
}
.auth-submit:active:not(:disabled) {
  transform: translateY(1px);
}
.auth-submit:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

/* ---------- 错误提示 ---------- */
.auth-error {
  margin-top: -4px;
  padding: 7px 11px;
  border-radius: 7px;
  background: #fdeeee;
  color: #c0392b;
  font-size: 12px;
  line-height: 1.55;
  word-break: break-all;
}

/* ---------- 页脚 ---------- */
.auth-foot {
  margin-top: 22px;
  padding-top: 16px;
  border-top: 1px solid var(--border);
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  font-size: 11.5px;
  color: var(--text-3);
}
.auth-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--green);
  animation: pulse 2s infinite;
}
.auth-dot.off {
  background: var(--red);
  animation: none;
}
.auth-sep {
  color: var(--border-2);
}

/* ---------- 测试账号快捷填入 ---------- */
.auth-hint {
  margin-top: 10px;
  text-align: center;
  font-size: 11px;
  color: #aab4c2;
}
.auth-hint a {
  margin-left: 8px;
  color: #8b98a9;
  cursor: pointer;
  border-bottom: 1px dashed #ccd5e0;
  transition: color 0.15s, border-color 0.15s;
}
.auth-hint a:hover {
  color: var(--primary);
  border-color: var(--primary);
}
</style>
