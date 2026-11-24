<script setup lang="ts">
/**
 * SecLevelBadge · 表级安全分级徽章（L1 公开 / L2 内部 / L3 秘密 / L4 机密）
 *
 * <p><b>和 DsTierBadge 不是一回事</b>：那个是库的运维分级（L1 开发测试 / L2 一般业务 /
 * L3 核心生产），这个是<b>表的数据敏感度</b>。同一个库里不同表可以敏感度差很多，
 * 所以两者必须分别展示，不能互相代替。
 *
 * <p>默认只显示短码（L1~L4）+ 颜色，中文名放 `title`。
 * 传 `full` 时显示「L4 机密级」，用于整单结论这类需要明确语义的地方。
 */
import { computed } from 'vue'
import { SEC_LEVEL_CLASS, SEC_LEVEL_LABEL } from '@/api/admin'

const props = withDefaults(
  defineProps<{
    level?: string | null
    /** 显示「L4 机密级」而不是只有「L4」 */
    full?: boolean
  }>(),
  { level: null, full: false },
)

const cls = computed(() => (props.level && SEC_LEVEL_CLASS[props.level]) || '')
const desc = computed(() => (props.level ? SEC_LEVEL_LABEL[props.level] || props.level : ''))
</script>

<template>
  <!-- 未命中敏感表时什么都不渲染：多一个「—」徽章只会让人以为查到了分级 -->
  <span v-if="level && cls" class="badge sec-lv" :class="cls" :title="`表级安全分级：${level} ${desc}`">
    {{ full ? `${level} ${desc}` : level }}
  </span>
</template>

<style scoped>
.sec-lv {
  /* 与 DsTierBadge 区分：表级用虚线下边框，扫视时不会与库分级混淆 */
  border-bottom: 1px dashed currentColor;
  cursor: help;
}
</style>
