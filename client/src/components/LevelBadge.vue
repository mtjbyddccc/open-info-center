<script setup lang="ts">
/**
 * LevelBadge · 授权等级徽章（L1 表级 / L2 行集级 / L3 单行级 / RO 只读）
 */
import { computed } from 'vue'
import type { Level } from '@/types'

const props = defineProps<{ level: Level; sub?: string }>()

const SUB: Record<Level, string> = { L1: '表级', L2: '行集级', L3: '单行级', RO: '只读' }

const subText = computed(() => props.sub ?? SUB[props.level])
</script>

<template>
  <span class="g-lv" :class="level">{{ level }}<i>{{ subText }}</i></span>
</template>
