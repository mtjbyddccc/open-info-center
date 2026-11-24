<script setup lang="ts">
/**
 * DsTierBadge · 数据源分级徽章（L1 开发测试 / L2 一般业务 / L3 核心生产）
 *
 * <p>编号越大越敏感（与表级 SecLevelBadge 的 L1 公开 → L4 机密 同向）。
 *
 * 为什么单独做一个组件：分级是**安全语义**（决定审批人数、是否允许直连写），
 * 不能只在「数据源管理」页出现 —— 授权、工单、审计里看到库名时，用户必须能立刻
 * 判断这个库有多敏感。散落各页各写一份 badge 必然会漏（本项目就漏过）。
 *
 * 用法：`<DsTierBadge :tier="g.ds.tier" />`；tier 缺失时渲染 `—`，不猜。
 */
import { computed } from 'vue'
import { TIER_CLASS, TIER_LABEL } from '@/api/ds'

const props = withDefaults(
  defineProps<{
    tier?: string | null
    /** 只显示 L1/L2/L3 短码，不带中文名（表格列窄时用） */
    short?: boolean
  }>(),
  { tier: null, short: false },
)

const t = computed(() => (props.tier || '').trim().toUpperCase())
const cls = computed(() => TIER_CLASS[t.value] || 'b-gray')
/**
 * 分级缺失时**不渲染任何东西**：
 * 「全部数据源」这类伪选项、或库已被删除的历史记录都没有分级，
 * 渲染一个 `—` 徽章反而像是个真实分级，还会把下拉框撑歪。
 */
const text = computed(() => (props.short ? t.value : `${t.value} ${TIER_LABEL[t.value] || ''}`.trim()))
</script>

<template>
  <span v-if="t" class="badge" :class="cls" :title="TIER_LABEL[t] || '未知分级'">{{ text }}</span>
</template>
