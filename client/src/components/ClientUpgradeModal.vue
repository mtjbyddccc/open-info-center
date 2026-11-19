<script setup lang="ts">
/**
 * ClientUpgradeModal · 强制升级闸门
 *
 * <p>服务端返回 `40304` 时弹出，**不可关闭** —— 版本不够时所有接口都会被拒，
 * 关掉只会回到「点哪都报错」的状态。唯一出口是「下载最新安装包」或「退出」。
 *
 * <p>下载动作：Electron 内走 `window.infocenter.openExternal`（交给系统浏览器下载，
 * 同时避免客户端自己加载安装包）；浏览器环境退回 `window.open`。
 *
 * <p>服务端未配置 `infocenter.client-download-url` 时不显示下载按钮，改为
 * 「复制版本信息」+ 提示联系管理员 —— 不要给出一个点了没反应的按钮。
 */
import { computed, ref } from 'vue'
import { CLIENT_VERSION } from '@/api/config'
import type { ClientVersionPolicy } from '@/types'

const props = defineProps<{
  show: boolean
  /** 服务端下发的版本策略（`data` 字段），可能为空 */
  policy: ClientVersionPolicy | null
  /** 服务端原始提示，作为兜底文案 */
  message?: string
}>()

const emit = defineEmits<{
  (e: 'exit'): void
}>()

const copied = ref(false)
const downloadFailed = ref(false)

const minVersion = computed(() => props.policy?.minVersion || '—')
const currentVersion = computed(() => props.policy?.currentVersion || CLIENT_VERSION)
const downloadUrl = computed(() => (props.policy?.downloadUrl || '').trim())
const releaseNote = computed(() => (props.policy?.releaseNote || '').trim())

/** 安装包地址是否是可点开的 http(s) 链接 */
const hasDownload = computed(() => /^https?:\/\//i.test(downloadUrl.value))

async function onDownload() {
  downloadFailed.value = false
  const url = downloadUrl.value
  if (!url) return
  try {
    const bridge = window.infocenter
    if (bridge?.openExternal) {
      await bridge.openExternal(url)
    } else {
      const w = window.open(url, '_blank', 'noopener')
      // 浏览器可能拦截弹窗；不阻断，但给用户一个可点的链接兜底
      if (!w) downloadFailed.value = true
    }
  } catch {
    downloadFailed.value = true
  }
}

/** 地址配置了但不合法 / 打不开时，让用户能手工复制 */
async function copyInfo() {
  const lines = [
    `当前版本：${currentVersion.value}`,
    `最低要求：${minVersion.value}`,
    downloadUrl.value ? `下载地址：${downloadUrl.value}` : '',
  ].filter(Boolean)
  const text = lines.join('\n')
  try {
    await navigator.clipboard.writeText(text)
    copied.value = true
    window.setTimeout(() => (copied.value = false), 2200)
  } catch {
    copied.value = false
  }
}
</script>

<template>
  <div class="modal-mask" :class="{ show }">
    <div class="modal upgrade-modal">
      <div class="modal-h" style="color: var(--amber)">⚠ 需要升级客户端</div>
      <div class="modal-b">
        <p class="lead">
          {{ message || '当前客户端版本低于平台要求，无法继续使用。' }}
        </p>

        <div class="ver-row">
          <div class="ver-box bad">
            <span class="k">当前版本</span>
            <b>{{ currentVersion }}</b>
          </div>
          <div class="arrow">→</div>
          <div class="ver-box good">
            <span class="k">最低要求</span>
            <b>{{ minVersion }}</b>
          </div>
        </div>

        <div v-if="releaseNote" class="note">
          <span class="note-k">更新说明</span>
          <span>{{ releaseNote }}</span>
        </div>

        <div v-if="downloadFailed" class="warn-tip">
          自动打开下载失败，请<a :href="downloadUrl" target="_blank" rel="noopener">点此下载</a>，
          或复制下方地址在浏览器打开。
        </div>
        <div v-else-if="!hasDownload" class="warn-tip">
          服务端未配置安装包下载地址，请联系管理员获取
          <b>v{{ minVersion }}</b> 及以上的安装包。
        </div>

        <p class="hint">
          升级会覆盖安装，本机无需卸载；安装完成后重新打开客户端即可。
          客户端不保存登录凭据，升级不会影响账号安全。
        </p>

        <div v-if="downloadUrl" class="url-row">
          <code class="url">{{ downloadUrl }}</code>
          <button class="btn btn-sm" @click="copyInfo">
            {{ copied ? '已复制 ✓' : '复制信息' }}
          </button>
        </div>
      </div>
      <div class="modal-f">
        <button class="btn btn-sm" @click="emit('exit')">退出客户端</button>
        <button v-if="hasDownload" class="btn btn-primary" @click="onDownload">
          ⭳ 下载最新安装包
        </button>
        <button v-else class="btn btn-primary" @click="copyInfo">
          {{ copied ? '已复制 ✓' : '复制版本信息' }}
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.upgrade-modal {
  width: 470px;
}
.lead {
  font-size: 13px;
  color: var(--text-2);
  line-height: 1.7;
  margin-bottom: 14px;
}

.ver-row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 14px;
}
.ver-box {
  flex: 1;
  padding: 9px 12px;
  border-radius: var(--radius);
  border: 1px solid var(--border);
  background: #fafbfc;
}
.ver-box .k {
  display: block;
  font-size: 11.5px;
  color: var(--text-3);
  margin-bottom: 2px;
}
.ver-box b {
  font: 600 15px var(--mono);
}
.ver-box.bad b {
  color: var(--red);
}
.ver-box.good {
  background: var(--green-bg);
  border-color: #bfe3d1;
}
.ver-box.good b {
  color: var(--green);
}
.arrow {
  color: var(--text-3);
  font-size: 16px;
  flex: none;
}

.note {
  font-size: 12.5px;
  color: var(--text-2);
  background: var(--amber-bg);
  border-radius: var(--radius);
  padding: 8px 11px;
  margin-bottom: 12px;
  line-height: 1.6;
}
.note-k {
  color: var(--amber);
  font-weight: 600;
  margin-right: 6px;
}

.warn-tip {
  font-size: 12.5px;
  color: var(--text-2);
  background: var(--red-bg);
  border-radius: var(--radius);
  padding: 8px 11px;
  margin-bottom: 12px;
  line-height: 1.6;
}
.warn-tip a {
  color: var(--primary);
  text-decoration: underline;
}

.hint {
  font-size: 11.5px;
  color: var(--text-3);
  line-height: 1.7;
  margin-bottom: 10px;
}

.url-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.url {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font: 11.5px var(--mono);
  color: var(--text-2);
  background: #f7f8fa;
  border: 1px solid var(--border);
  border-radius: 4px;
  padding: 5px 8px;
}
</style>
