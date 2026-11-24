<script setup lang="ts">
/**
 * AppTour · 新手引导层（高亮 + 气泡解说）
 *
 * <p>为什么自己写而不引 driver.js / intro.js：
 * 客户端是打包分发的 Electron 程序，多一个运行时依赖就多一份体积与供应链面；
 * 这里只需要「挖孔高亮 + 定位气泡 + 上一步/下一步」，一两百行足够，
 * 行为完全可控 —— 也不用担心第三方库的样式和本项目主题打架。
 *
 * <p>两个刻意的设计取舍：
 * <ol>
 *   <li><b>遮罩挡住点击</b>：引导过程中不允许点真实控件。这个应用连的是生产库，
 *       「边看引导边手滑点了一下执行」的代价太大。</li>
 *   <li><b>目标找不到不报错</b>：气泡居中显示、内容照常可读。
 *       用户可能还没执行过查询（``.res-filter`` 不存在），
 *       因为这种情况中断演示，体验比不演示还差。</li>
 * </ol>
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type { TourStep } from '@/core/tour'

const props = defineProps<{
  show: boolean
  steps: TourStep[]
}>()

const emit = defineEmits<{ (e: 'close'): void }>()

const idx = ref(0)

const cur = computed<TourStep | null>(() => props.steps[idx.value] || null)

/** 高亮框（视口坐标）；null = 没有目标，走居中卡片 */
const hole = ref<{ left: number; top: number; width: number; height: number } | null>(null)
const bubble = ref({ left: 0, top: 0 })

/** 气泡固定宽度，与 CSS 里 .tour-bubble 的 width 保持一致 */
const BUBBLE_W = 344
/** 气泡高度估算值：只用于判断「放下方还是放上方」，真实高度由内容决定 */
const BUBBLE_H_GUESS = 210
const GAP = 12

/** 按当前步骤重新测量目标位置（滚动/resize 后要重算） */
function measure() {
  const step = cur.value
  if (!step || !props.show) return
  const vw = window.innerWidth
  const vh = window.innerHeight

  const selectors = step.el ? (Array.isArray(step.el) ? step.el : [step.el]) : []
  let el: HTMLElement | null = null
  for (const sel of selectors) {
    const found = document.querySelector(sel)
    if (found instanceof HTMLElement && found.getClientRects().length) {
      el = found
      break
    }
  }

  if (!el) {
    hole.value = null
    // 居中：用估算高度的一半做偏移，视觉上大致居中即可
    bubble.value = { left: Math.max(12, vw / 2 - BUBBLE_W / 2), top: Math.max(12, vh / 2 - BUBBLE_H_GUESS / 2) }
    return
  }

  const r = el.getBoundingClientRect()
  const pad = 6
  hole.value = {
    left: Math.round(r.left - pad),
    top: Math.round(r.top - pad),
    width: Math.round(r.width + pad * 2),
    height: Math.round(r.height + pad * 2),
  }

  /*
   * 目标本身很高（整列/整块，如对象树 .wb-left、结果区 .wb-result）时，
   * 上下都放不下气泡 —— 放进去就会压住正在解说的那块内容本身。
   * 这种情况贴到目标的右侧：用户看左边、读右边，互不遮挡。
   */
  if (r.height > vh * 0.55) {
    const rightSpace = vw - r.right
    if (rightSpace >= BUBBLE_W + GAP * 2) {
      bubble.value = {
        left: Math.round(r.right + GAP),
        top: Math.round(Math.min(Math.max(GAP, r.top + 16), vh - BUBBLE_H_GUESS - GAP)),
      }
      return
    }
  }

  // 水平居中于目标，并夹在视口内（贴边的高亮不能让气泡跑出屏幕）
  let left = r.left + r.width / 2 - BUBBLE_W / 2
  left = Math.min(Math.max(GAP, left), vw - BUBBLE_W - GAP)

  // 优先放在目标下方；下方放不下且上方有空间时翻到上方
  let top = r.bottom + GAP
  if (top + BUBBLE_H_GUESS > vh) {
    const above = r.top - GAP - BUBBLE_H_GUESS
    top = above >= GAP ? above : Math.max(GAP, vh - BUBBLE_H_GUESS - GAP)
  }
  bubble.value = { left, top }
}

/** 切到某一步：先把目标滚进视野，再测量 */
async function goto(i: number) {
  idx.value = Math.min(Math.max(0, i), props.steps.length - 1)
  await nextTick()
  const step = cur.value
  const selectors = step?.el ? (Array.isArray(step.el) ? step.el : [step.el]) : []
  for (const sel of selectors) {
    const el = document.querySelector(sel)
    if (el instanceof HTMLElement && el.getClientRects().length) {
      // block:'center' 比 'nearest' 稳：贴边元素用 nearest 时气泡常被推出视口
      el.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'smooth' })
      break
    }
  }
  measure()
  // 平滑滚动还没结束时量到的是旧位置，滚完再量一次
  window.setTimeout(measure, 320)
}

function next() {
  if (idx.value >= props.steps.length - 1) close()
  else void goto(idx.value + 1)
}

function prev() {
  void goto(idx.value - 1)
}

function close() {
  emit('close')
}

/** 键盘操作：Esc 退出、方向键翻步（与工作台的 F5 监听互不冲突） */
function onKeydown(e: KeyboardEvent) {
  if (!props.show) return
  if (e.key === 'Escape') {
    e.preventDefault()
    close()
  } else if (e.key === 'ArrowRight' || e.key === 'Enter') {
    e.preventDefault()
    next()
  } else if (e.key === 'ArrowLeft') {
    e.preventDefault()
    prev()
  }
}

/** 滚动与窗口变化都要重算，否则高亮框会漂到错误的位置 */
function onReflow() {
  if (props.show) measure()
}

watch(
  () => props.show,
  (v) => {
    if (v) {
      idx.value = 0
      void goto(0)
    } else {
      hole.value = null
    }
  },
  // immediate：组件挂载时 show 可能已经是 true（热更新、或调用方先置位再渲染），
  // 不立即跑一次就会停在「第 1 步但没有高亮框、气泡在 0,0」的状态
  { immediate: true },
)

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  window.addEventListener('resize', onReflow)
  // capture: true —— 目标可能在内部滚动容器里，冒泡阶段收不到
  window.addEventListener('scroll', onReflow, true)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  window.removeEventListener('resize', onReflow)
  window.removeEventListener('scroll', onReflow, true)
})

const holeStyle = computed(() => {
  const h = hole.value
  if (!h) return undefined
  return { left: `${h.left}px`, top: `${h.top}px`, width: `${h.width}px`, height: `${h.height}px` }
})

const bubbleStyle = computed(() => ({
  left: `${bubble.value.left}px`,
  top: `${bubble.value.top}px`,
}))

const isLast = computed(() => idx.value >= props.steps.length - 1)
</script>

<template>
  <Teleport to="body">
    <div v-if="show && cur" class="tour-mask" :class="{ solid: !hole }">
      <!-- 挖孔高亮：靠超大 box-shadow 铺满整屏，孔内保持通透 -->
      <div v-if="hole" class="tour-hole" :style="holeStyle"></div>

      <div class="tour-bubble" :style="bubbleStyle" @click.stop>
        <div class="tour-hd">
          <span class="tour-step">{{ idx + 1 }} / {{ steps.length }}</span>
          <span class="tour-x" title="关闭演示（Esc）" @click="close">✕</span>
        </div>
        <div class="tour-title">{{ cur.title }}</div>
        <div class="tour-desc">{{ cur.desc }}</div>
        <div class="tour-ft">
          <a class="tour-skip" @click="close">跳过演示</a>
          <span class="tour-dots">
            <i v-for="(s, i) in steps" :key="i" :class="{ on: i === idx }"></i>
          </span>
          <button class="btn btn-sm" type="button" :disabled="idx === 0" @click="prev">上一步</button>
          <button class="btn btn-primary btn-sm" type="button" @click="next">
            {{ isLast ? '开始使用' : '下一步' }}
          </button>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
/* 遮罩本身挡住全部点击（安全：引导期间不允许操作真实控件） */
.tour-mask {
  position: fixed;
  inset: 0;
  z-index: 9000;
  background: transparent;
}
/* 没有目标可高亮时，遮罩退化成整屏半透明，卡片居中 */
.tour-mask.solid {
  background: rgba(15, 23, 36, 0.55);
}

/* 高亮框：自身透明，用巨大的 box-shadow 把四周涂暗，形成「挖孔」效果 */
.tour-hole {
  position: fixed;
  border-radius: 7px;
  box-shadow:
    0 0 0 9999px rgba(15, 23, 36, 0.6),
    0 0 0 2px rgba(96, 165, 250, 0.95),
    0 0 18px 2px rgba(96, 165, 250, 0.35);
  pointer-events: none;
  transition:
    left 0.2s ease,
    top 0.2s ease,
    width 0.2s ease,
    height 0.2s ease;
}

.tour-bubble {
  position: fixed;
  width: 344px;
  background: #fff;
  border-radius: 9px;
  padding: 12px 14px 10px;
  box-shadow: 0 14px 40px rgba(8, 18, 38, 0.28);
  z-index: 9001;
}
.tour-hd {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 5px;
}
.tour-step {
  font: 600 11px var(--mono);
  color: var(--primary);
  background: var(--primary-bg);
  border-radius: 9px;
  padding: 1px 7px;
}
.tour-x {
  cursor: pointer;
  color: var(--text-3);
  font-size: 13px;
  padding: 0 3px;
}
.tour-x:hover {
  color: var(--red);
}
.tour-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--text);
  margin-bottom: 5px;
  line-height: 1.5;
}
.tour-desc {
  font-size: 12.5px;
  line-height: 1.72;
  color: var(--text-2);
}
.tour-ft {
  display: flex;
  align-items: center;
  gap: 7px;
  margin-top: 11px;
  padding-top: 9px;
  border-top: 1px solid var(--border);
}
.tour-skip {
  font-size: 12px;
  color: var(--text-3);
  cursor: pointer;
}
.tour-skip:hover {
  color: var(--text-2);
  text-decoration: underline;
}
.tour-dots {
  display: flex;
  gap: 3px;
  margin: 0 auto;
}
.tour-dots i {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--border-2);
}
.tour-dots i.on {
  background: var(--primary);
  width: 12px;
  border-radius: 3px;
}
</style>
