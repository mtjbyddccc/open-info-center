<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/composables/useToast'

const router = useRouter()
const auth = useAuthStore()

const roleKey = ref('USER')
const qrCanvas = ref<HTMLCanvasElement | null>(null)

/** 画一个演示用二维码（随机方块，仅视觉占位） */
function drawQr() {
  const cv = qrCanvas.value
  if (!cv) return
  const ctx = cv.getContext('2d')
  if (!ctx) return
  const N = 25
  const cell = cv.width / N
  ctx.fillStyle = '#fff'
  ctx.fillRect(0, 0, cv.width, cv.height)
  ctx.fillStyle = '#1b2531'
  for (let y = 0; y < N; y++) {
    for (let x = 0; x < N; x++) {
      // 三个定位角保持稳定，其余随机
      const isCorner =
        (x < 7 && y < 7) || (x >= N - 7 && y < 7) || (x < 7 && y >= N - 7)
      if (isCorner) continue
      if (Math.random() > 0.52) ctx.fillRect(x * cell, y * cell, cell, cell)
    }
  }
  // 三个定位角
  const finder = (ox: number, oy: number) => {
    ctx.fillStyle = '#1b2531'
    ctx.fillRect(ox * cell, oy * cell, 7 * cell, 7 * cell)
    ctx.fillStyle = '#fff'
    ctx.fillRect((ox + 1) * cell, (oy + 1) * cell, 5 * cell, 5 * cell)
    ctx.fillStyle = '#1b2531'
    ctx.fillRect((ox + 2) * cell, (oy + 2) * cell, 3 * cell, 3 * cell)
  }
  finder(0, 0)
  finder(N - 7, 0)
  finder(0, N - 7)
}

async function doLogin() {
  await auth.login(roleKey.value)
  toast(`欢迎，${auth.currentUser?.name} · 已通过企业微信扫码登录`)
  router.push('/workbench')
}

onMounted(drawQr)
</script>

<template>
  <div id="pg-login">
    <div class="login-wrap">
      <div class="login-brand">
        <div style="display: flex; align-items: center; gap: 8px">
          <div class="avatar" style="border-radius: 8px">DB</div>
          <span style="font-weight: 700">InfoCenter</span>
        </div>
        <h1>数据库审计客户端</h1>
        <div class="slogan">查询自由 · 变更受控 · 全程留痕</div>
        <ul>
          <li>SELECT 等只读语句直连目标库，秒级响应</li>
          <li>UPDATE / DELETE / DDL 一律提交工单审核</li>
          <li>一个库可配多个审核人，提单时选择；多人会签须全部通过</li>
          <li>审核通过后由<b>提交人</b>点击执行，服务端统一变更</li>
          <li>L3 开发测试库写操作可直连执行，仅记录操作日志</li>
          <li>权限按「可写集合」分级授予：单行免审 · 行集自动 · 全表二级审批</li>
          <li>变更仅由服务端执行，高权限账号绝不下发（L3 库除外）</li>
          <li>登录、查询、导出、工单、授权全生命周期集中审计</li>
          <li>企业微信扫码登录 + 审批消息通知</li>
        </ul>
        <div class="ver">本地客户端 v0.1.0 · 前端壳子（Mock 数据）</div>
      </div>

      <div class="login-panel">
        <h2>企业微信扫码登录</h2>
        <div class="tip">平台不设独立密码，账号体系完全挂在企微上</div>
        <div class="qr-box"><canvas ref="qrCanvas" width="190" height="190"></canvas></div>
        <div class="login-status"><span class="dot"></span>等待扫码 · 请使用企业微信「扫一扫」</div>
        <div class="login-actions">
          <button class="btn btn-primary" style="justify-content: center" :disabled="auth.loading" @click="doLogin">
            {{ auth.loading ? '登录中…' : '模拟扫码成功，进入客户端' }}
          </button>
        </div>
        <div class="role-pick">
          <select v-model="roleKey">
            <option value="USER">演示身份：张三（普通用户 · 开发部）</option>
            <option value="AUDITOR">演示身份：李四（审核人 · DBA 组）</option>
            <option value="ADMIN">演示身份：王五（管理员 · 平台组）</option>
          </select>
        </div>
      </div>
    </div>
  </div>
</template>
