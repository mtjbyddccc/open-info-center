<script setup lang="ts">
/**
 * SqlEditor · 轻量 SQL 编辑器（高亮 + 行号 + 滚动同步）
 *
 * 当前是纯 DOM 实现（够用且零依赖）；正式版会换成 Monaco Editor，
 * 但保持同样的 props / emits 契约，页面无需改动。
 */
import { computed, nextTick, ref, watch } from 'vue'
import { highlightSQL } from '@/core/sql'

const props = withDefaults(
  defineProps<{
    modelValue: string
    readonly?: boolean
  }>(),
  { readonly: false },
)

const emit = defineEmits<{
  (e: 'update:modelValue', v: string): void
  (e: 'run'): void
}>()

const ta = ref<HTMLTextAreaElement | null>(null)
const pre = ref<HTMLElement | null>(null)
const gutter = ref<HTMLElement | null>(null)

const html = computed(() => highlightSQL(props.modelValue) + '\n')
const lineCount = computed(() => props.modelValue.split('\n').length)

function onInput(e: Event) {
  emit('update:modelValue', (e.target as HTMLTextAreaElement).value)
}

function onScroll() {
  if (!ta.value) return
  if (pre.value) {
    pre.value.scrollTop = ta.value.scrollTop
    pre.value.scrollLeft = ta.value.scrollLeft
  }
  if (gutter.value) gutter.value.scrollTop = ta.value.scrollTop
}

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
    e.preventDefault()
    emit('run')
  }
  // Tab 插入两个空格
  if (e.key === 'Tab') {
    e.preventDefault()
    const el = e.target as HTMLTextAreaElement
    const s = el.selectionStart
    const val = props.modelValue.slice(0, s) + '  ' + props.modelValue.slice(el.selectionEnd)
    emit('update:modelValue', val)
    nextTick(() => {
      el.selectionStart = el.selectionEnd = s + 2
    })
  }
}

/** 供父组件聚焦/滚动到顶部 */
function resetScroll() {
  if (ta.value) ta.value.scrollTop = 0
  onScroll()
}

/**
 * 在光标处插入文本（供对象树「单击表名」调用）。
 *
 * <p><b>为什么不直接替换整段 SQL</b>：用户正在写的语句会被清空，
 * 这是最容易被骂的交互。插入语义保证「点表名只是补一个名字」。
 *
 * <p>若当前有选中内容则替换选中部分（与编辑器通用习惯一致）。
 * 插入后把光标停在插入文本之后，并让编辑器获得焦点，方便继续输入。
 */
function insertText(text: string) {
  const el = ta.value
  if (!el) {
    emit('update:modelValue', props.modelValue + text)
    return
  }
  const start = el.selectionStart ?? props.modelValue.length
  const end = el.selectionEnd ?? start
  const next = props.modelValue.slice(0, start) + text + props.modelValue.slice(end)
  emit('update:modelValue', next)
  nextTick(() => {
    el.focus()
    const pos = start + text.length
    el.selectionStart = el.selectionEnd = pos
    onScroll()
  })
}

/**
 * 整体替换内容（供「点击表名生成查询模板」调用）。
 *
 * @param text     新的 SQL 全文
 * @param selStart 替换后选区的起点（默认末尾）；传了就把光标/选区落到这里
 * @param selEnd   替换后选区的终点（默认与 selStart 相同 = 光标）
 *
 * <p>生成模板时会传入 `*` 的位置，让用户敲第一个字符就能替换掉占位符 ——
 * 「点一下表名 → 直接改列名 → 执行」不用再手动找位置。
 */
function replaceAll(text: string, selStart?: number, selEnd?: number) {
  emit('update:modelValue', text)
  nextTick(() => {
    const el = ta.value
    if (!el) return
    el.focus()
    const s = selStart == null ? text.length : Math.min(Math.max(0, selStart), text.length)
    const e = selEnd == null ? s : Math.min(Math.max(s, selEnd), text.length)
    el.selectionStart = s
    el.selectionEnd = e
    el.scrollTop = 0
    onScroll()
  })
}

defineExpose({ resetScroll, insertText, replaceAll })

watch(
  () => props.modelValue,
  () => nextTick(onScroll),
)
</script>

<template>
  <div class="ed-body">
    <div ref="gutter" class="gutter">
      <template v-for="n in lineCount" :key="n">{{ n }}<br /></template>
    </div>
    <div class="ed-scroll">
      <pre ref="pre" v-html="html"></pre>
      <textarea
        ref="ta"
        :value="modelValue"
        spellcheck="false"
        wrap="off"
        :readonly="readonly"
        @input="onInput"
        @scroll="onScroll"
        @keydown="onKeydown"
      ></textarea>
    </div>
  </div>
</template>
