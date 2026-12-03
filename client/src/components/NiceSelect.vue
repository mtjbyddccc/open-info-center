<script lang="ts">
/**
 * NiceSelect · 通用单选下拉（替代原生 `<select>`）
 *
 * <p><b>为什么不用原生 `<select>`</b>：原生下拉的选项列表由操作系统绘制，
 * CSS 对 `<option>` 的 `padding` / `line-height` 基本无效 —— 在 Windows Chrome 上
 * 一拉就是一串「贴在一起的行」，只能靠 `optgroup` 分隔，又挤又糊。截图反馈过「太丑又很挤」。
 * 这里自绘浮层：每项 32px 高、左右留白、选中项打勾，分组用小标题而不是缩进。
 *
 * <p>面板用 `Teleport` + `position:fixed`：筛选栏 / 弹窗正文常有 `overflow:hidden`，
 * 绝对定位会被裁掉（同 DsSelect / MultiSelect 的结论）。
 */
export interface NiceOption {
  value: string | number | boolean
  /** 主文案 */
  label: string
  /** 分组名：连续同组的项上方渲染一个小标题 */
  group?: string
  /** 禁用项（如「0 人」只在 L3 普通变更下可选） */
  disabled?: boolean
  /** 右侧灰色补充说明 */
  hint?: string
}
</script>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'

const props = withDefaults(
  defineProps<{
    modelValue: string | number | boolean | null
    options: NiceOption[]
    placeholder?: string
    disabled?: boolean
    /** 无选项时的文案 */
    emptyText?: string
    /** sm = 表格内 / 紧凑筛选栏用的矮版 */
    size?: 'normal' | 'sm'
  }>(),
  {
    placeholder: '请选择',
    disabled: false,
    emptyText: '（无可选项）',
    size: 'normal',
  },
)

const emit = defineEmits<{
  (e: 'update:modelValue', v: string | number | boolean | null): void
  (e: 'change', v: string | number | boolean | null): void
}>()

const root = ref<HTMLElement | null>(null)
const panel = ref<HTMLElement | null>(null)
const open = ref(false)
const activeIdx = ref(-1)
const panelStyle = ref<Record<string, string>>({})

const current = computed(() => props.options.find((o) => o.value === props.modelValue) || null)

/** 分组小标题只在「组名变化处」渲染一次，连续同名即同组 */
function groupAt(i: number): string {
  const g = props.options[i]?.group || ''
  if (!g) return ''
  return i === 0 || props.options[i - 1]?.group !== g ? g : ''
}

function layoutPanel() {
  const el = root.value
  if (!el) return
  const r = el.getBoundingClientRect()
  const spaceBelow = window.innerHeight - r.bottom - 12
  const spaceAbove = r.top - 12
  // 下方空间不够就翻到上面，避免浮层被视口截断只能看到一两项
  const dropUp = spaceBelow < 160 && spaceAbove > spaceBelow
  const maxH = Math.max(140, Math.min(340, dropUp ? spaceAbove : spaceBelow))
  const style: Record<string, string> = {
    left: `${Math.round(Math.min(r.left, Math.max(8, window.innerWidth - 260)))}px`,
    width: 'max-content',
    minWidth: `${Math.round(r.width)}px`,
    maxWidth: `${Math.min(460, window.innerWidth - 24)}px`,
    maxHeight: `${Math.round(maxH)}px`,
  }
  if (dropUp) style.bottom = `${Math.round(window.innerHeight - r.top + 4)}px`
  else style.top = `${Math.round(r.bottom + 4)}px`
  panelStyle.value = style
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

function pick(o: NiceOption) {
  if (o.disabled) return
  if (o.value !== props.modelValue) {
    emit('update:modelValue', o.value)
    emit('change', o.value)
  }
  closePanel()
  root.value?.focus()
}

function scrollActiveIntoView() {
  const box = panel.value
  if (!box || activeIdx.value < 0) return
  box.querySelector<HTMLElement>(`[data-idx="${activeIdx.value}"]`)?.scrollIntoView({ block: 'nearest' })
}

/** 找下一个可用项（跳过 disabled），避免键盘停在灰项上按回车没反应 */
function stepActive(from: number, dir: 1 | -1): number {
  const n = props.options.length
  let i = from
  for (let k = 0; k < n; k++) {
    i = (i + dir + n) % n
    if (!props.options[i]?.disabled) return i
  }
  return from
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
  if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
    e.preventDefault()
    activeIdx.value = stepActive(activeIdx.value, e.key === 'ArrowDown' ? 1 : -1)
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
 * 页面滚动 / 缩放后浮层坐标会失效，直接收起比错位浮着更不容易误点。
 *
 * <p><b>但必须放过「浮层自身的滚动」</b>：`scroll` 是捕获阶段挂在 window 上的，
 * 浮层内部滚动也会冒到这里 —— 不判断的话，长列表（计量单位 / 审核人）
 * 一滚就收起，表现成「根本不能滚」。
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
    class="ns"
    :class="[size === 'sm' ? 'ns-sm' : '', { open, disabled }]"
    role="combobox"
    tabindex="0"
    :aria-expanded="open"
    :aria-disabled="disabled"
    @click="togglePanel"
    @keydown="onKeydown"
  >
    <span v-if="current" class="ns-val">{{ current.label }}</span>
    <span v-else class="ns-ph">{{ options.length ? placeholder : emptyText }}</span>
    <span class="ns-arrow" aria-hidden="true">
      <svg viewBox="0 0 12 12" width="10" height="10">
        <path
          d="M2 4.5 6 8.5 10 4.5"
          fill="none"
          stroke="currentColor"
          stroke-width="1.6"
          stroke-linecap="round"
          stroke-linejoin="round"
        />
      </svg>
    </span>

    <Teleport to="body">
      <div v-if="open" ref="panel" class="ns-panel" :style="panelStyle" role="listbox">
        <template v-for="(o, i) in options" :key="String(o.value)">
          <div v-if="groupAt(i)" class="ns-group">{{ groupAt(i) }}</div>
          <div
            :data-idx="i"
            class="ns-item"
            :class="{ on: o.value === modelValue, active: i === activeIdx, off: o.disabled }"
            role="option"
            :aria-selected="o.value === modelValue"
            :aria-disabled="o.disabled"
            @click.stop="pick(o)"
            @mouseenter="!o.disabled && (activeIdx = i)"
          >
            <span class="ns-check" aria-hidden="true">
              <svg viewBox="0 0 12 12" width="11" height="11">
                <path
                  d="M2 6.4 4.7 9 10 3.4"
                  fill="none"
                  stroke="currentColor"
                  stroke-width="1.8"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                />
              </svg>
            </span>
            <span class="ns-label">{{ o.label }}</span>
            <span v-if="o.hint" class="ns-hint">{{ o.hint }}</span>
          </div>
        </template>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.ns {
  position: relative;
  display: inline-flex;
  align-items: center;
  width: 100%;
  min-width: 0;
  padding: 0 26px 0 9px;
  height: 30px;
  border: 1px solid var(--border-2);
  border-radius: var(--radius);
  background: #fff;
  cursor: pointer;
  outline: none;
  transition: border-color 0.12s, box-shadow 0.12s;
  vertical-align: middle;
}
.ns-sm {
  height: 26px;
  padding: 0 22px 0 8px;
  font-size: 12.5px;
}
.ns:hover {
  border-color: #9db4e8;
}
.ns.open,
.ns:focus-visible {
  border-color: var(--primary);
  box-shadow: 0 0 0 2px rgba(43, 95, 217, 0.12);
}
.ns.disabled {
  background: #fafbfc;
  color: var(--text-3);
  cursor: not-allowed;
}
.ns.disabled:hover {
  border-color: var(--border-2);
}

.ns-val {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: inherit;
}
.ns-ph {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: inherit;
  color: var(--text-3);
}
.ns-arrow {
  position: absolute;
  right: 9px;
  top: 50%;
  display: inline-flex;
  color: var(--text-3);
  transform: translateY(-50%);
  transition: transform 0.15s;
}
.ns-sm .ns-arrow {
  right: 7px;
}
.ns.open .ns-arrow {
  transform: translateY(-50%) rotate(180deg);
  color: var(--primary);
}
</style>

<!-- 浮层被 Teleport 到 body，scoped 样式管不到，必须用全局样式（统一前缀 ns-panel/ns-item 避免误伤） -->
<style>
.ns-panel {
  position: fixed;
  z-index: 3000;
  overflow: auto;
  padding: 5px;
  background: #fff;
  border: 1px solid var(--border);
  border-radius: 9px;
  box-shadow: 0 12px 30px rgba(16, 24, 40, 0.16), 0 2px 6px rgba(16, 24, 40, 0.08);
}
.ns-group {
  padding: 8px 9px 4px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.3px;
  color: var(--text-3);
  white-space: nowrap;
}
.ns-group:first-child {
  padding-top: 4px;
}
.ns-item {
  display: flex;
  align-items: center;
  gap: 7px;
  min-height: 32px;
  padding: 6px 10px 6px 6px;
  border-radius: 6px;
  cursor: pointer;
  font-size: 13px;
  line-height: 1.5;
  white-space: nowrap;
}
.ns-item.active {
  background: #f2f6fe;
}
.ns-item.on {
  background: var(--primary-bg);
}
.ns-item.on .ns-label {
  color: var(--primary);
  font-weight: 600;
}
.ns-item.off {
  opacity: 0.42;
  cursor: not-allowed;
}
.ns-item.off.active {
  background: transparent;
}
.ns-check {
  flex: none;
  display: inline-flex;
  width: 13px;
  color: var(--primary);
  opacity: 0;
}
.ns-item.on .ns-check {
  opacity: 1;
}
.ns-label {
  flex: none;
}
.ns-hint {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  font-size: 11.5px;
  color: var(--text-3);
  font-family: var(--mono);
}
</style>
