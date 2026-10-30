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

defineExpose({ resetScroll })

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
