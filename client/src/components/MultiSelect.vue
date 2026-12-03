<script lang="ts">
/**
 * 选项结构单独放在普通 `<script>` 块里 export：
 * `<script setup>` 块内的类型无法被外部 import（不会进入模块导出）。
 */
export interface MultiSelectOption {
  value: string | number
  /** 主文案（姓名） */
  label: string
  /** 次要文案（登录名 / 部门），显示在主文案右侧 */
  sub?: string
  /** 已在目标集合中：仍然展示（避免「这个人怎么搜不到」），但不可勾选 */
  disabled?: boolean
  /** 右侧小标记，如「已在池」 */
  badge?: string
  /** 拼音首字母串（如「梁信钰」→ lxy），面板搜索时一起参与模糊匹配 */
  py?: string
}
</script>

<script setup lang="ts">
/**
 * MultiSelect · 多选下拉
 *
 * 为什么不用原生 `<select multiple>`：原生多选要按住 Ctrl 点、触控板上几乎没法用，
 * 而且选完之后看不出「已经选了谁」—— 触发器里一片空白。
 *
 * 为什么面板要 Teleport 到 body：调用方常在弹窗里（`.modal-b` 是 `overflow:auto`），
 * 绝对定位的面板会被裁掉。这里统一 `position:fixed` + 挂 body，并跟着触发器定位。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'

const props = withDefaults(
  defineProps<{
    modelValue: (string | number)[]
    options: MultiSelectOption[]
    placeholder?: string
    /** 选项为空时的提示 */
    emptyText?: string
    disabled?: boolean
    /** 触发器里最多显示几个已选标签，超出显示 +N */
    maxTags?: number
    /**
     * 是否多选（默认 true）。
     *
     * <p>单选模式下点一项即选中并收起面板 —— 人员选择（如「授权给谁」）用它，
     * 比再多写一个 `SingleSelect` 组件更省事，交互与样式也能保持一致。
     */
    multiple?: boolean
    /**
     * 是否可在<b>选择框里直接输入</b>过滤（人员选择全部用它）。
     *
     * <p>搜索框就长在选择框里，不再在面板顶部多占一行 ——
     * 点一下选择框就能直接敲字，少一次「先点搜索框」的多余动作。
     */
    searchable?: boolean
    searchPlaceholder?: string
    /** remote = 过滤交给父组件（输入时 emit search，options 由父组件换）；否则本地过滤 */
    remote?: boolean
    /** 远程搜索中 / 全量加载中（显示提示，不挡输入） */
    loading?: boolean
    /** 面板最多渲染多少项（人员全量上千，一次渲染会卡；超出提示继续输入缩小范围） */
    maxRender?: number
  }>(),
  {
    placeholder: '请选择',
    emptyText: '（没有可选项）',
    disabled: false,
    maxTags: 2,
    multiple: true,
    searchable: false,
    searchPlaceholder: '输入姓名 / 拼音 / 首字母',
    remote: false,
    loading: false,
    maxRender: 60,
  },
)

const emit = defineEmits<{
  (e: 'update:modelValue', v: (string | number)[]): void
  (e: 'search', keyword: string): void
}>()

const root = ref<HTMLElement | null>(null)
const panel = ref<HTMLElement | null>(null)
const open = ref(false)
const panelStyle = ref<Record<string, string>>({})

/**
 * 内部选中华选状态。
 *
 * <p><b>为什么不用 props 直接算</b>：`emit('update:modelValue')` 之后父组件的
 * 回传是异步的（下一个 tick 才更新 props）。如果用户快速连点两项，
 * 第二次读到的 props 还是旧值 —— 结果第二次 emit 会把第一次覆盖掉，
 * 表现成「只能选中最后一个」。
 */
const localPicked = ref<(string | number)[]>([...(props.modelValue || [])])

watch(
  () => props.modelValue,
  (v) => {
    const next = v || []
    // 只在真的不一致时同步，避免父组件每次重渲染都覆盖本地状态
    if (JSON.stringify(next) !== JSON.stringify(localPicked.value)) {
      localPicked.value = [...next]
    }
  },
  { deep: true },
)

const picked = computed(() => localPicked.value)

const pickedOptions = computed(() =>
  picked.value.map((v) => props.options.find((o) => o.value === v)).filter(Boolean) as MultiSelectOption[],
)

const visibleTags = computed(() => pickedOptions.value.slice(0, props.maxTags))
const restCount = computed(() => Math.max(0, pickedOptions.value.length - props.maxTags))

/** 面板内搜索词（关闭面板时清空） */
const kw = ref('')
const searchInput = ref<HTMLInputElement | null>(null)

/** 选择框里的占位文案：打开后提示可直接输入，未打开保留原语义 */
const inputPlaceholder = computed(() => {
  if (open.value) return props.searchPlaceholder
  if (pickedOptions.value.length) return ''
  return props.options.length ? props.placeholder : props.emptyText
})

/**
 * 实际展示的选项。
 *
 * <p>三种模式：
 * <ul>
 *   <li>不可搜索 → 原样展示；</li>
 *   <li>remote（人数多，如全公司在职 2k）→ 原样展示，由父组件拿关键词去后端查；</li>
 *   <li>本地过滤 → 姓名 / 登录名 / 拼音首字母任一包含即命中（{@code lxy}、{@code liang}、{@code 梁} 都能找到梁信钰）。</li>
 * </ul>
 */
const shownOptions = computed<MultiSelectOption[]>(() => {
  if (!props.searchable || props.remote) return props.options.slice(0, props.maxRender)
  const k = kw.value.trim().toLowerCase()
  if (!k) return props.options.slice(0, props.maxRender)
  const hits = props.options.filter((o) => `${o.label} ${o.sub || ''} ${o.py || ''}`.toLowerCase().includes(k))
  return hits.slice(0, props.maxRender)
})

/** 还有多少项没渲染（提示「继续输入缩小范围」，而不是让人以为只有这么多） */
const hiddenCount = computed(() => {
  if (!props.searchable || props.remote) return Math.max(0, props.options.length - props.maxRender)
  const k = kw.value.trim().toLowerCase()
  const total = k
    ? props.options.filter((o) => `${o.label} ${o.sub || ''} ${o.py || ''}`.toLowerCase().includes(k)).length
    : props.options.length
  return Math.max(0, total - props.maxRender)
})

function onSearchInput() {
  if (props.remote) emit('search', kw.value.trim())
}

function layoutPanel() {
  const el = root.value
  if (!el) return
  const r = el.getBoundingClientRect()
  const spaceBelow = window.innerHeight - r.bottom - 12
  const maxH = Math.max(160, Math.min(320, spaceBelow))

  /*
   * 面板宽度按「内容自然宽度」走（CSS `width:max-content`），不钉死成触发器宽度。
   *
   * 钉死宽度的后果：姓名稍长就被 ellipsis 截成「陈…」，而用户恰恰要靠名字认人 ——
   * 这种省略是有害的。这里只给一个下限（不比触发器窄）和上限（留出视口边距），
   * 中间交给内容决定。
   *
   * 右侧越界也要处理：内容撑宽后从触发器左边开始铺，可能顶出屏幕右沿，
   * 所以打开后再量一次实际宽度，把它整体往左挪。
   */
  panelStyle.value = {
    left: `${Math.round(r.left)}px`,
    top: `${Math.round(r.bottom + 4)}px`,
    minWidth: `${Math.round(Math.max(r.width, 260))}px`,
    maxWidth: `${Math.round(window.innerWidth - 24)}px`,
    maxHeight: `${Math.round(maxH)}px`,
  }
}

/** 面板渲染后测量真实宽度，右侧越界就往左平移（内容优先于「对齐触发器左沿」） */
function clampPanelToViewport() {
  const p = panel.value
  if (!p) return
  const rect = p.getBoundingClientRect()
  const margin = 12
  if (rect.right > window.innerWidth - margin) {
    const left = Math.max(margin, window.innerWidth - margin - rect.width)
    panelStyle.value = { ...panelStyle.value, left: `${Math.round(left)}px` }
  }
}

function openPanel() {
  if (props.disabled) return
  open.value = true
  layoutPanel()
  // 搜索框自动聚焦：打开就能直接输入，不用再点一下输入框
  if (props.searchable) {
    void nextTick(() => {
      clampPanelToViewport()
      searchInput.value?.focus()
    })
  } else {
    void nextTick(clampPanelToViewport)
  }
}

function closePanel() {
  open.value = false
  kw.value = ''
}

function toggle() {
  if (open.value) closePanel()
  else openPanel()
}

/**
 * 点击选择框（非箭头）：打开并聚焦输入框。
 *
 * <p>已打开时只聚焦、<b>不关闭</b> —— 否则用户想回到框里改关键词，
 * 一点就收起，得重新点开一次。关闭交给箭头 / 点外部。
 */
function onTriggerClick() {
  if (props.disabled) return
  if (!open.value) openPanel()
  else searchInput.value?.focus()
}

/** 输入框获得焦点就等于要选人：直接展开（不再要求先点一下箭头） */
function onInputFocus() {
  if (props.disabled) return
  if (!open.value) openPanel()
}

/** 根容器键盘：只在焦点不在输入框时生效（否则会吞掉空格 / 回车） */
function onRootKey(e: KeyboardEvent) {
  if (e.target instanceof HTMLInputElement) return
  e.preventDefault()
  toggle()
}

/** 输入框里空着按退格：删掉最后一个已选标签（常规多选交互） */
function onInputBackspace() {
  if (kw.value || !localPicked.value.length) return
  const next = localPicked.value.slice(0, -1)
  localPicked.value = next
  emit('update:modelValue', next)
}

function toggleOption(o: MultiSelectOption) {
  if (o.disabled) return

  // 单选：选中即替换并收起，重复点同一项 = 取消
  if (!props.multiple) {
    const already = localPicked.value.includes(o.value)
    const next = already ? [] : [o.value]
    localPicked.value = next
    emit('update:modelValue', next)
    closePanel()
    return
  }

  const cur = localPicked.value
  const next = cur.includes(o.value) ? cur.filter((v) => v !== o.value) : [...cur, o.value]
  localPicked.value = next
  emit('update:modelValue', next)
}

/** 单个已选标签上的 ✕：删掉它（配合 maxTags 收起的部分只能进面板取消） */
function removeTag(v: string | number, e: Event) {
  e.stopPropagation()
  const next = localPicked.value.filter((x) => x !== v)
  localPicked.value = next
  emit('update:modelValue', next)
}

function onDocDown(e: MouseEvent) {
  if (!open.value) return
  const t = e.target as Node
  if (root.value?.contains(t) || panel.value?.contains(t)) return
  closePanel()
}

/**
 * 页面滚动 / 缩放时浮层会错位，直接收起比错位浮着更不容易误点。
 *
 * <p><b>但必须放过「浮层自身的滚动」</b>：scroll 是捕获阶段挂在 window 上的，
 * 浮层内部滚动也会冒到这里 —— 不判断的话 60 条候选一滚就收起（表现成不能滚动）。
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
  () => props.disabled,
  (d) => {
    if (d) closePanel()
  },
)
</script>

<template>
  <div
    ref="root"
    class="ms"
    :class="{ open, disabled }"
    role="combobox"
    tabindex="0"
    :aria-expanded="open"
    :aria-disabled="disabled"
    @keydown.enter="onRootKey"
    @keydown.space="onRootKey"
    @keydown.esc="closePanel"
  >
    <div class="ms-trigger" @click.stop="searchable ? onTriggerClick() : toggle()">
      <template v-if="pickedOptions.length">
        <span v-for="o in visibleTags" :key="o.value" class="ms-tag" :title="o.label">
          {{ o.label }}
          <i class="ms-x" title="移除" @click="removeTag(o.value, $event)">✕</i>
        </span>
        <span v-if="restCount" class="ms-more" :title="`还有 ${restCount} 人已选`">+{{ restCount }}</span>
      </template>
      <!-- 搜索框就长在选择框里：点开就能直接输，不再到面板里另找一个输入框 -->
      <input
        v-if="searchable && !disabled"
        ref="searchInput"
        v-model="kw"
        class="ms-input"
        :placeholder="inputPlaceholder"
        @focus="onInputFocus"
        @click.stop="onTriggerClick"
        @input="onSearchInput"
        @keydown.enter.prevent.stop
        @keydown.esc.stop="closePanel"
        @keydown.backspace="onInputBackspace"
      />
      <span v-else-if="!pickedOptions.length" class="ms-ph">
        {{ options.length ? placeholder : emptyText }}
      </span>
      <span class="ms-arrow" aria-hidden="true" @click.stop="toggle">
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
    </div>

    <Teleport to="body">
      <div v-if="open" ref="panel" class="ms-panel" :style="panelStyle" role="listbox" aria-multiselectable="true">
        <div v-if="loading" class="ms-empty">加载中…</div>
        <div
          v-for="o in shownOptions"
          :key="o.value"
          class="ms-item"
          :class="{ on: picked.includes(o.value), disabled: o.disabled }"
          role="option"
          :aria-selected="picked.includes(o.value)"
          :aria-disabled="o.disabled"
          @click.stop="toggleOption(o)"
        >
          <input
            type="checkbox"
            :checked="picked.includes(o.value)"
            :disabled="o.disabled"
            tabindex="-1"
            @click.stop="toggleOption(o)"
          />
          <div class="ms-item-main">
            <span class="ms-label">{{ o.label }}</span>
            <span v-if="o.sub" class="ms-sub">{{ o.sub }}</span>
          </div>
          <span v-if="o.badge" class="ms-badge">{{ o.badge }}</span>
        </div>
        <div v-if="!loading && !shownOptions.length" class="ms-empty">
          {{ kw.trim() ? `没有匹配「${kw.trim()}」的人（可试汉字 / 全拼 / 首字母）` : emptyText }}
        </div>
        <div v-if="hiddenCount > 0" class="ms-more-hint">
          还有 {{ hiddenCount }} 项，继续输入姓名 / 拼音 / 首字母缩小范围
        </div>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.ms {
  position: relative;
  display: block;
  width: 100%;
  min-width: 0;
  outline: none;
}
.ms.disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.ms-trigger {
  display: flex;
  align-items: center;
  gap: 5px;
  min-height: 30px;
  padding: 3px 26px 3px 8px;
  border: 1px solid var(--border-2);
  border-radius: var(--radius);
  background: #fff;
  cursor: pointer;
  transition: border-color 0.12s, box-shadow 0.12s;
  flex-wrap: wrap;
}
.ms-trigger:hover {
  border-color: #9db4e8;
}
.ms.open .ms-trigger,
.ms:focus-visible .ms-trigger {
  border-color: var(--primary);
  box-shadow: 0 0 0 2px rgba(43, 95, 217, 0.12);
}
.ms.disabled .ms-trigger {
  cursor: not-allowed;
  background: #fafbfc;
}

.ms-tag {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  max-width: 130px;
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--primary-bg);
  color: var(--primary);
  font-size: 12px;
  line-height: 18px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.ms-x {
  font-style: normal;
  font-size: 10px;
  opacity: 0.6;
  cursor: pointer;
}
.ms-x:hover {
  opacity: 1;
  color: var(--red);
}
.ms-more {
  flex: none;
  font-size: 12px;
  color: var(--text-2);
  font-family: var(--mono);
}
.ms-ph {
  flex: 1;
  color: var(--text-3);
  font-size: 13px;
  white-space: nowrap;
}
/* 选择框内的搜索输入：作为触发器的一部分，不单独画边框 */
.ms-input {
  flex: 1 1 80px;
  min-width: 80px;
  height: 20px;
  padding: 0;
  border: 0;
  outline: none;
  background: transparent;
  font-size: 13px;
  line-height: 20px;
  color: var(--text);
  cursor: text;
}
.ms-input::placeholder {
  color: var(--text-3);
  opacity: 1;
}
.ms-arrow {
  position: absolute;
  right: 9px;
  top: 50%;
  transform: translateY(-50%);
  display: inline-flex;
  color: var(--text-3);
  transition: transform 0.15s;
}
.ms.open .ms-arrow {
  transform: translateY(-50%) rotate(180deg);
  color: var(--primary);
}

.ms-panel {
  position: fixed;
  z-index: 3000;
  /* 宽度交给内容：写死宽度会把「何潇然」这类名字截成「何…」，
     而认人恰恰只能靠名字，省略是有害的。上下限由 layoutPanel 的
     minWidth / maxWidth 控制。 */
  width: max-content;
  overflow: auto;
  padding: 4px;
  background: #fff;
  border: 1px solid var(--border);
  border-radius: 8px;
  box-shadow: 0 10px 28px rgba(16, 24, 40, 0.16), 0 2px 6px rgba(16, 24, 40, 0.08);
}
/* 搜索框吸在面板顶部：列表滚动时仍能改关键词 */
.ms-more-hint {
  padding: 6px 8px;
  font-size: 11.5px;
  color: var(--text-3);
  border-top: 1px dashed var(--border);
}
.ms-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 8px;
  border-radius: 5px;
  cursor: pointer;
  font-size: 13px;
}
.ms-item:hover {
  background: #f2f6fe;
}
.ms-item.on {
  background: var(--primary-bg);
}
.ms-item.disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
.ms-item.disabled:hover {
  background: transparent;
}
.ms-item input[type='checkbox'] {
  flex: none;
  width: 14px;
  height: 14px;
  accent-color: var(--primary);
  cursor: inherit;
  pointer-events: none;
}
.ms-item-main {
  flex: 1;
  display: flex;
  align-items: baseline;
  gap: 6px;
  white-space: nowrap;
}
.ms-label {
  white-space: nowrap;
}
.ms-item.on .ms-label {
  color: var(--primary);
  font-weight: 600;
}
.ms-sub {
  flex: none;
  font-size: 11.5px;
  color: var(--text-3);
  font-family: var(--mono);
  white-space: nowrap;
}
.ms-badge {
  flex: none;
  padding: 0 6px;
  border-radius: 4px;
  background: var(--gray-bg);
  color: var(--text-2);
  font-size: 11px;
  line-height: 18px;
}
.ms-empty {
  padding: 14px 10px;
  text-align: center;
  color: var(--text-3);
  font-size: 12.5px;
}
</style>
