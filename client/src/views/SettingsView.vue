<script setup lang="ts">
/**
 * SettingsView · 设置
 * 会话信息 / 凭证状态 / 在线设备 / 检查更新 / 退出登录
 */
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/composables/useToast'
import api from '@/mock/api'

const auth = useAuthStore()
const router = useRouter()

const grantCount = ref(0)
const hitCount = ref(0)
const devices = ref([
  { name: '本机 · Windows 11', ip: '192.168.3.21', at: '10-22 09:12', self: true },
  { name: '办公笔记本 · Win10', ip: '192.168.3.45', at: '10-21 16:40', self: false },
])

onMounted(async () => {
  const key = auth.currentUser?.key
  if (!key) return
  try {
    const gs = await api.grant.listMine(key)
    grantCount.value = gs.filter((g) => g.status === 'APPROVED').length
    hitCount.value = gs.reduce((s, g) => s + g.used, 0)
  } catch {
    /* 授权域尚未接入服务端，失败不影响会话展示 */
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

function revokeDevice(i: number) {
  devices.value.splice(i, 1)
  toast('该设备会话已吊销')
}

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
                <span class="v"><span class="badge b-green">令牌仅存内存 · 关闭客户端即销毁</span></span>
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
            <div class="card-title">我的授权<span class="sub">可写集合与命中统计</span></div>
            <div class="card-body info-list">
              <div class="row"><span class="k">生效授权</span><span class="v">{{ grantCount }} 条</span></div>
              <div class="row"><span class="k">免审命中</span><span class="v">{{ hitCount }} 次</span></div>
              <div class="row">
                <span class="k">行范围强制</span>
                <span class="v">视图代理（MySQL）· PG RLS —— 数据库层强制，客户端绕不过</span>
              </div>
            </div>
          </div>

          <div class="card">
            <div class="card-body">
              <button class="btn btn-danger" @click="logout">退出登录（吊销会话并销毁内存凭证）</button>
            </div>
          </div>
        </div>

        <div class="r">
          <div class="card">
            <div class="card-title">在线设备<span class="sub">凭证随会话下发，可远程吊销</span></div>
            <table class="table">
              <thead>
                <tr><th>设备</th><th>IP</th><th>登录时间</th><th></th></tr>
              </thead>
              <tbody>
                <tr v-for="(d, i) in devices" :key="d.ip">
                  <td>{{ d.name }}</td>
                  <td class="num">{{ d.ip }}</td>
                  <td class="num">{{ d.at }}</td>
                  <td>
                    <span v-if="d.self" class="badge b-green">当前会话</span>
                    <button v-else class="btn btn-sm" @click="revokeDevice(i)">下线</button>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>
