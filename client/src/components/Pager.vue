<script lang="ts">
/** 每页条数可选值（三处列表统一，避免各页各写一套） */
export const PAGE_SIZES = [20, 50, 100]
</script>

<script setup lang="ts">
/**
 * Pager · 列表底部分页栏
 *
 * <p><b>为什么抽出来</b>：审计 / 工单 / 用户与角色 / 授权管理台原来各写一份，
 * 且「每页条数」「当前第几页」这些信息散在页面顶部统计卡或干脆没显示 ——
 * 用户要翻页时得先把视线从表格底部移到顶部去看自己在第几页。
 * 现在统一收在翻页按钮旁边：<b>看的和翻的是同一处</b>。
 *
 * <p>左侧说明文本由调用方通过默认插槽提供（各页口径不同，不强行统一文案）。
 */
import NiceSelect, { type NiceOption } from './NiceSelect.vue'

const props = withDefaults(
  defineProps<{
    total: number
    page: number
    pageCount: number
    /** 每页条数（v-model:size 的另一半，用 @size 通知父组件） */
    size: number
    loading?: boolean
    /** 允许调整每页条数（数据量小的列表可以关掉，避免点了没意义的请求） */
    sizeable?: boolean
  }>(),
  { loading: false, sizeable: true },
)

const emit = defineEmits<{
  /** 翻页：-1 上一页 / 1 下一页（与父组件既有的 goPage(delta) 对齐） */
  (e: 'go', delta: number): void
  /** 每页条数变更（父组件负责把 page 重置为 1 并重新拉取） */
  (e: 'size', v: number): void
  (e: 'update:size', v: number): void
}>()

const sizeOptions: NiceOption[] = PAGE_SIZES.map((n) => ({ value: n, label: `${n} 条/页` }))

function onSize(v: string | number | boolean | null) {
  const n = Number(v)
  if (!Number.isFinite(n) || n === props.size) return
  emit('update:size', n)
  emit('size', n)
}
</script>

<template>
  <div class="pager">
    <slot />
    <div class="spacer"></div>
    <NiceSelect
      v-if="sizeable"
      size="sm"
      :model-value="size"
      :options="sizeOptions"
      :disabled="loading"
      style="width: 104px; flex: none"
      @change="onSize"
    />
    <span v-else class="pg-size">每页 {{ size }} 条</span>
    <button class="btn btn-sm" :disabled="page <= 1 || loading" @click="emit('go', -1)">上一页</button>
    <span class="pg-cur">{{ page }} / {{ pageCount }}</span>
    <button class="btn btn-sm" :disabled="page >= pageCount || loading" @click="emit('go', 1)">
      下一页
    </button>
  </div>
</template>
