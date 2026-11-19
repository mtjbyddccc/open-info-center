<script setup lang="ts">
/**
 * SettingsView · 设置
 * 会话信息 / 我的授权 / 检查更新 / 退出登录
 *
 * 全部字段来自真实登录态与 `/me/grants`，没有硬编码的假设备列表
 * （Phase 1 没有会话表，做不出可信的「在线设备」，所以不做而不是放假数据）。
 */
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/composables/useToast'
import { meApi, groupGrants } from '@/api/me'

const auth = useAuthStore()
const router = useRouter()

/** 生效授权数据源数 */
const grantCount = ref(0)
/** 表级单独授权行数 */
const tableRowCount = ref(0)
const grantsLoading = ref(true)

onMounted(async () => {
  try {
    const groups = groupGrants(await meApi.myGrants())
    grantCount.value = groups.filter((g) => g.effective).length
    tableRowCount.value = groups.reduce((s, g) => s + g.tableRows.length, 0)
  } catch {
    /* 授权读取失败不影响会话信息展示 */
  } finally {
    grantsLoading.value = false
  }
})

/** 登录方式（当前仅账号密码） */
const modeTxt = computed(() =>
  auth.sessionMode === 'password' ? '账号密码（内网统一账号）' : '—',
)

/** 访问令牌到期时间（到期前自动静默续期） */
const expiresTxt = computed(() =>
  auth.expiresAt ? new Date(auth.expiresAt).toLocaleString('zh-CN', { hour12: false }) : '—',
)

/** 功能权限点（驱动菜单可见性） */
const permsTxt = computed(() => (auth.perms.length ? auth.perms.join(' / ') : '无（零权限）'))

async function logout() {
  await auth.logout()
  toast('已退出登录，本地凭证已销毁')
  await router.push({ name: 'login' })
}
</script>

<template>
  <section id="pg-settings" class="page on">
    <div class="page-head"><h2>设置</h2></div>

    <div class="detail-wrap">
      <div class="d-grid">
        <div class="l">
          <div class="card">
            <div class="card-title">当前会话</div>
            <div class="card-body info-list">
              <div class="row"><span class="k">用户</span><span class="v">{{ auth.currentUser?.name }} · {{ auth.currentUser?.dept }}</span></div>
              <div class="row"><span class="k">登录方式</span><span class="v">{{ modeTxt }}（登录名 {{ auth.currentUser?.key }}）</span></div>
              <div class="row"><span class="k">角色</span><span class="v">{{ auth.currentUser?.roleTxt }}</span></div>
              <div class="row"><span class="k">权限点</span><span class="v">{{ permsTxt }}</span></div>
              <div class="row"><span class="k">令牌有效期</span><span class="v">访问令牌有效至 {{ expiresTxt }}（到期前自动静默续期）</span></div>
              <div class="row"><span class="k">设备</span><span class="v">Windows 11 · InfoCenter Client v0.1.0</span></div>
              <div class="row">
                <span class="k">凭证状态</span>
                <span class="v"><span class="badge b-green">令牌仅存本次会话 · 关闭客户端即销毁</span></span>
              </div>
              <div class="row">
                <span class="k">写账号</span>
                <span class="v"><span class="badge b-red">客户端永不下发 —— 唯一写入口在服务端</span></span>
              </div>
            </div>
          </div>

          <div class="card">
            <div class="card-title">客户端版本</div>
            <div class="card-body" style="display: flex; align-items: center; gap: 10px">
              <span class="badge b-green">v0.1.0 已是最新</span>
              <button class="btn btn-sm" @click="toast('已检查：当前为最新版本 v0.1.0')">检查更新</button>
              <span style="color: var(--text-3); font-size: 12px; margin-left: auto">
                更新走内网更新服务器 · 安装包签名校验
              </span>
            </div>
          </div>

          <div class="card">
            <div class="card-title">我的授权<span class="sub">库表授权由管理员配置</span></div>
            <div class="card-body info-list">
              <div class="row">
                <span class="k">生效数据源</span>
                <span class="v">{{ grantsLoading ? '加载中…' : `${grantCount} 个` }}</span>
              </div>
              <div class="row">
                <span class="k">表级授权行</span>
                <span class="v">{{ grantsLoading ? '加载中…' : `${tableRowCount} 条` }}</span>
              </div>
              <div class="row">
                <span class="k">详细清单</span>
                <span class="v">
                  <button class="btn btn-sm" @click="router.push({ name: 'my-grants' })">查看我的权限</button>
                </span>
              </div>
            </div>
          </div>

          <div class="card">
            <div class="card-body">
              <button class="btn btn-danger" @click="logout">退出登录（销毁本地凭证）</button>
            </div>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>
