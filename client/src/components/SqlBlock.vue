<script setup lang="ts">
/**
 * SqlBlock · 长 SQL 的折叠展示 + 点击弹窗看全文
 *
 * <p><b>为什么需要</b>：工单详情 / 审计日志里的语句动辄几十行（INSERT…SELECT、批量 UPDATE），
 * 直接 `<pre>` 渲染会把卡片撑到几屏高，把后面的「变更原因」「会签进度」挤到看不见；
 * 若改成单行省略号，又完全看不全 —— 审计场景恰恰需要看全。
 *
 * <p>做法：折叠区限制最大高度，内容真的超高时才出现「查看完整 SQL（N 行）」按钮
 * （短 SQL 不加多余按钮），点击后弹窗展示全文，并可一键复制。
 *
 * <p>复制走 `core/clipboard.ts`：内网 http 下 `navigator.clipboard` 不可用时降级
 * textarea + execCommand，不静默失败。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import AppModal from './AppModal.vue'
import { copyText } from '@/core/clipboard'
import { toast } from '@/composables/useToast'

const props = withDefaults(
  defineProps<{
    sql: string
    /** 折叠区最大高度（px）；表格单元格里传小值（如 54），详情卡片传 260 */
    maxHeight?: number
    /** 弹窗标题 */
    title?: string
    /** 弹窗顶部附加信息（工单号 / 语句序号 / 影响行数 / 操作人 …） */
    meta?: string
    /** false = 不渲染折叠预览，只渲染一个「查看完整 SQL」按钮（表格单元格 / 单行列表用） */
    preview?: boolean
    /**
     * true = 直接展示全文，内容区自身滚动（弹窗里用，避免「弹窗里再点开一层弹窗」）。
     * 优先级高于 preview：scroll 为 true 时忽略折叠与按钮。
     */
    scroll?: boolean
    /** preview=false 时按钮文案 */
    label?: string
  }>(),
  { maxHeight: 260, title: '完整 SQL', meta: '', preview: true, scroll: false, label: '查看完整 SQL' },
)

const show = ref(false)
const wrapRef = ref<HTMLElement | null>(null)
const overflowing = ref(false)
let ro: ResizeObserver | null = null

/** 内容高度超过折叠区可视高度才算「长 SQL」（差 1px 容忍像素取整误差） */
function measure() {
  const el = wrapRef.value
  if (!el) return
  overflowing.value = el.scrollHeight - el.clientHeight > 1
}

onMounted(() => {
  measure()
  // 侧栏收起 / 窗口缩放都会改变宽度，进而改变换行数与高度
  if (typeof ResizeObserver !== 'undefined') {
    ro = new ResizeObserver(measure)
    if (wrapRef.value) ro.observe(wrapRef.value)
  }
})
onBeforeUnmount(() => ro?.disconnect())

// 内容或折叠高度变化时重新量（ResizeObserver 只在尺寸变化时触发，内容变长但高度被 max 限制时不会触发）
watch(() => [props.sql, props.maxHeight, props.preview], () => nextTick(measure))

const lineCount = computed(() => (props.sql ? props.sql.split('\n').length : 0))

async function doCopy() {
  const ok = await copyText(props.sql)
  toast(ok ? '已复制完整 SQL' : '复制失败，请手动选中复制', ok ? 'ok' : 'warn')
}
</script>

<template>
  <div class="sqlblock">
    <!-- 全文模式：弹窗里直接用，内容区自身滚动，不再套一层弹窗 -->
    <pre v-if="scroll" class="sb-pre sb-scroll" :style="{ maxHeight: maxHeight + 'px' }">{{ sql }}</pre>

    <!-- 只渲染触发按钮：用在表格单元格或单行列表里 -->
    <button v-else-if="!preview" class="sb-trigger" :title="sql" @click="show = true">{{ label }}</button>

    <!-- 折叠预览：短 SQL 原样显示，长 SQL 才出现展开按钮 -->
    <template v-else>
      <div ref="wrapRef" class="sb-wrap" :style="{ maxHeight: maxHeight + 'px' }">
        <pre class="sb-pre">{{ sql }}</pre>
      </div>
      <button v-if="overflowing" class="sb-more" @click="show = true">
        查看完整 SQL（{{ lineCount }} 行，共 {{ sql.length }} 字符）↓
      </button>
    </template>

    <!-- 完整 SQL 弹窗：可滚动，不撑破弹窗 -->
    <!--
      Teleport 到 body：本组件常被放进表格单元格（审计 / 工单列表），
      表格的 overflow / sticky / 行重渲染都会让「就地渲染的 fixed 弹窗」出问题
      （被裁剪、或行重渲染时被一起卸载）。
    -->
    <Teleport to="body">
      <AppModal :show="show" wide :title="title" @close="show = false">
        <div v-if="meta" class="sb-meta">{{ meta }}</div>
        <div class="sb-stat">{{ lineCount }} 行 · {{ sql.length }} 字符</div>
        <pre class="sb-full">{{ sql }}</pre>
        <template #footer>
          <button class="btn" @click="doCopy">复制 SQL</button>
          <button class="btn btn-primary" @click="show = false">关闭</button>
        </template>
      </AppModal>
    </Teleport>
  </div>
</template>

<style scoped>
.sqlblock {
  min-width: 0;
}

/* 折叠区：超出部分裁掉，不出现横向滚动条（自动换行更易扫读） */
.sb-wrap {
  overflow: hidden;
  background: #fff;
}

.sb-pre {
  margin: 0;
  padding: 10px 12px;
  font: 12px/1.7 var(--mono);
  white-space: pre-wrap;
  word-break: break-word;
  color: var(--text);
}

/* 全文自身滚动（scroll 模式）：长语句不撑高容器，滚动条只出现在这块 */
.sb-scroll {
  overflow: auto;
  background: #f7f8fa;
  border: 1px solid var(--border);
  border-radius: 5px;
}

/* 展开按钮：整行浅色条，一眼能看出「下面还有」 */
.sb-more {
  display: block;
  width: 100%;
  padding: 5px 12px;
  border: 0;
  border-top: 1px dashed var(--border);
  background: #fafbfc;
  color: var(--primary);
  font-size: 11.5px;
  text-align: left;
  cursor: pointer;
}

.sb-more:hover {
  background: #f3f6fb;
}

/* 只有按钮的模式：小号链接样式，不抢表格内容 */
.sb-trigger {
  padding: 1px 8px;
  border: 1px solid var(--border);
  border-radius: 4px;
  background: #fff;
  color: var(--primary);
  font-size: 11.5px;
  line-height: 18px;
  white-space: nowrap;
  cursor: pointer;
}

.sb-trigger:hover {
  background: #f3f6fb;
  border-color: var(--primary);
}

.sb-meta {
  margin-bottom: 6px;
  font-size: 12.5px;
  color: var(--text-2);
}

.sb-stat {
  margin-bottom: 6px;
  font-size: 11.5px;
  color: var(--text-3);
}

/* 弹窗正文单独滚动：长 SQL 也只滚这一块，按钮始终可见 */
.sb-full {
  margin: 0;
  padding: 12px 14px;
  max-height: 56vh;
  overflow: auto;
  background: #f7f8fa;
  border: 1px solid var(--border);
  border-radius: 6px;
  font: 12.5px/1.75 var(--mono);
  white-space: pre-wrap;
  word-break: break-word;
  color: var(--text);
}
</style>
