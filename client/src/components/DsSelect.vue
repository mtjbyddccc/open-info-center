<script setup lang="ts">
/**
 * DsSelect · 数据源下拉（分级用 L1/L2/L3 彩色标签，不再拖一长串中文说明）
 *
 * 为什么不用原生 `<select>`：原生下拉的 `<option>` 只能塞纯文本，
 * 分级只能写成「L3 核心生产库」这种长文案，既挤又不好扫读。
 * 这里用自绘浮层，分级渲染成红/黄/绿徽章，一眼分辨库有多敏感。
 *
 * 面板用 `Teleport` + `position:fixed`：父容器若有 `overflow:hidden`
 * （筛选栏、弹窗正文）原生绝对定位会被裁掉，浮层必须挂在 body 上。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import DsTierBadge from './DsTierBadge.vue'

export interface DsSelectOption {
  /** 选中值（数据源一般传 dsId 或 dsCode） */
  value: string | number
  /** 主文案（数据源名） */
  label: string
  /** 分级 L1/L2/L3，渲染成彩色小标签 */
  tier?: string | null
  /** 次要文案（库名 / 编码），显示在主文案下方 */
  sub?: string
}

const props = withDefaults(
  defineProps<{
    modelValue: string | number | null
    options: DsSelectOption[]
    placeholder?: string
    disabled?: boolean
    /** 没有匹配到选项时显示的文案（默认「（无已授权数据源）」） */
    emptyText?: string
  }>(),
  {
    placeholder: '请选择',
    disabled: false,
    emptyText: '（无已授权数据源）',
  },
)

const emit = defineEmits<{
  (e: 'update:modelValue', v: string | number | null): void
  (e: 'change', v: string | number | null): void
}>()

const root = ref<HTMLElement | null>(null)
const panel = ref<HTMLElement | null>(null)
const open = ref(false)
const activeIdx = ref(-1)
const panelStyle = ref<Record<string, string>>({})

const current = computed(() => props.options.find((o) => o.value === props.modelValue) || null)

/** 浮层贴住触发器，并夹住高度，避免掉到屏幕外 */
function layoutPanel() {
  const el = root.value
  if (!el) return
  const r = el.getBoundingClientRect()
  const spaceBelow = window.innerHeight - r.bottom - 12
  const maxH = Math.max(140, Math.min(300, spaceBelow))
  panelStyle.value = {
    left: `${Math.round(r.left)}px`,
    top: `${Math.round(r.bottom + 4)}px`,
    width: `${Math.round(Math.max(r.width, 180))}px`,
    maxHeight: `${Math.round(maxH)}px`,
  }
}

function openPanel() {
  if (props.disabled || !props.options.length) return
  open.value = true
  layoutPanel()
  activeIdx.value = props.options.findIndex((o) => o.value === props.modelValue)
  void nextTick(() => scrollActiveIntoView())
}

function closePanel() {
  open.value = false
}

function togglePanel() {
  if (open.value) closePanel()
  else openPanel()
}

function pick(o: DsSelectOption) {
  if (o.value !== props.modelValue) {
    emit('update:modelValue', o.value)
    emit('change', o.value)
  }
  closePanel()
  root.value?.focus()
}

/** 键盘上下移动时把当前项滚进可视区 */
function scrollActiveIntoView() {
  const box = panel.value
  if (!box || activeIdx.value < 0) return
  const item = box.querySelector<HTMLElement>(`[data-idx="${activeIdx.value}"]`)
  item?.scrollIntoView({ block: 'nearest' })
}

function onKeydown(e: KeyboardEvent) {
  if (props.disabled) return
  if (e.key === 'Escape') {
    if (open.value) {
      e.preventDefault()
      closePanel()
    }
    return
  }
  if (!open.value) {
    if (e.key === 'ArrowDown' || e.key === 'Enter' || e.key === ' ') {
      e.preventDefault()
      openPanel()
    }
    return
  }
  const n = props.options.length
  if (e.key === 'ArrowDown') {
    e.preventDefault()
    activeIdx.value = (activeIdx.value + 1 + n) % n
    scrollActiveIntoView()
  } else if (e.key === 'ArrowUp') {
    e.preventDefault()
    activeIdx.value = (activeIdx.value - 1 + n) % n
    scrollActiveIntoView()
  } else if (e.key === 'Enter' || e.key === ' ') {
    e.preventDefault()
    const o = props.options[activeIdx.value]
    if (o) pick(o)
  } else if (e.key === 'Tab') {
    closePanel()
  }
}

function onDocDown(e: MouseEvent) {
  if (!open.value) return
  const t = e.target as Node
  if (root.value?.contains(t) || panel.value?.contains(t)) return
  closePanel()
}

/**
 * 页面滚动 / 缩放时位置会失效，直接收起比错位浮着更不容易误点。
 *
 * <p><b>但必须放过「浮层自身的滚动」</b>：scroll 是捕获阶段挂在 window 上的，
 * 浮层内部滚动也会冒到这里 —— 不判断的话长列表一滚就收起（表现成不能滚动）。
 */
function onViewportChange(e: Event) {
  if (!open.value) return
  const t = e.target
  if (t instanceof Node && panel.value?.contains(t)) return
  closePanel()
}

onMounted(() => {
  document.addEventListener('mousedown', onDocDown, true)
  window.addEventListener('resize', onViewportChange)
  window.addEventListener('scroll', onViewportChange, true)
})

onBeforeUnmount(() => {
  document.removeEventListener('mousedown', onDocDown, true)
  window.removeEventListener('resize', onViewportChange)
  window.removeEventListener('scroll', onViewportChange, true)
})

// 外部改了值（切数据源、表单重置）→ 关掉浮层，不要停在旧位置
watch(
  () => props.modelValue,
  () => {
    if (open.value) closePanel()
  },
)

defineExpose({ open: openPanel, close: closePanel })
</script>

<template>
  <div
    ref="root"
    class="dss"
    :class="{ open, disabled }"
    role="combobox"
    tabindex="0"
    :aria-expanded="open"
    :aria-disabled="disabled"
    @click="togglePanel"
    @keydown="onKeydown"
  >
    <div class="dss-trigger">
      <template v-if="current">
        <DsTierBadge :tier="current.tier" short class="dss-tier" />
        <span class="dss-label">{{ current.label }}</span>
        <span v-if="current.sub" class="dss-sub">{{ current.sub }}</span>
      </template>
      <span v-else class="dss-ph">{{ options.length ? placeholder : emptyText }}</span>
      <span class="dss-arrow" aria-hidden="true">
        <svg viewBox="0 0 12 12" width="10" height="10"><path d="M2 4.5 6 8.5 10 4.5" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"/></svg>
      </span>
    </div>

    <Teleport to="body">
      <div v-if="open" ref="panel" class="dss-panel" :style="panelStyle" role="listbox">
        <div
          v-for="(o, i) in options"
          :key="o.value"
          :data-idx="i"
          class="dss-item"
          :class="{ on: o.value === modelValue, active: i === activeIdx }"
          role="option"
          :aria-selected="o.value === modelValue"
          @click.stop="pick(o)"
          @mouseenter="activeIdx = i"
        >
          <DsTierBadge :tier="o.tier" short class="dss-tier" />
          <div class="dss-item-main">
            <span class="dss-label">{{ o.label }}</span>
            <span v-if="o.sub" class="dss-sub">{{ o.sub }}</span>
          </div>
          <span class="dss-check" aria-hidden="true">
            <svg viewBox="0 0 12 12" width="11" height="11"><path d="M2 6.4 4.7 9 10 3.4" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"/></svg>
          </span>
        </div>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.dss {
  position: relative;
  display: inline-flex;
  width: 100%;
  min-width: 0;
  outline: none;
}
.dss.disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.dss-trigger {
  display: flex;
  align-items: center;
  gap: 7px;
  width: 100%;
  min-width: 0;
  padding: 5px 9px;
  border: 1px solid var(--border-2);
  border-radius: var(--radius);
  background: #fff;
  cursor: pointer;
  transition: border-color 0.12s, box-shadow 0.12s;
}
.dss-trigger:hover {
  border-color: #9db4e8;
}
.dss.open .dss-trigger,
.dss:focus-visible .dss-trigger {
  border-color: var(--primary);
  box-shadow: 0 0 0 2px rgba(43, 95, 217, 0.12);
}
.dss.disabled .dss-trigger {
  cursor: not-allowed;
  background: #fafbfc;
}

.dss-label {
  flex: none;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
}
.dss-sub {
  flex: 1 1 auto;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 11.5px;
  color: var(--text-3);
  font-family: var(--mono);
}
.dss-ph {
  flex: 1;
  color: var(--text-3);
  font-size: 13px;
}
.dss-tier {
  flex: none;
  font-family: var(--mono);
  font-weight: 600;
  letter-spacing: 0.3px;
}
.dss-arrow {
  flex: none;
  margin-left: auto;
  display: inline-flex;
  color: var(--text-3);
  transition: transform 0.15s;
}
.dss.open .dss-arrow {
  transform: rotate(180deg);
  color: var(--primary);
}

.dss-panel {
  position: fixed;
  z-index: 3000;
  overflow: auto;
  padding: 4px;
  background: #fff;
  border: 1px solid var(--border);
  border-radius: 8px;
  box-shadow: 0 10px 28px rgba(16, 24, 40, 0.16), 0 2px 6px rgba(16, 24, 40, 0.08);
}
.dss-item {
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 6px 8px;
  border-radius: 5px;
  cursor: pointer;
  font-size: 13px;
}
.dss-item.active {
  background: #f2f6fe;
}
.dss-item.on {
  background: var(--primary-bg);
}
.dss-item.on .dss-label {
  color: var(--primary);
  font-weight: 600;
}
.dss-item-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  line-height: 1.35;
}
.dss-check {
  flex: none;
  display: inline-flex;
  color: var(--primary);
  opacity: 0;
}
.dss-item.on .dss-check {
  opacity: 1;
}
</style>
