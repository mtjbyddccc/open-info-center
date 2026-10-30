<script setup lang="ts">
/**
 * AppModal · 通用弹窗（沿用 base.css 的 .modal-mask / .modal 样式）
 */
withDefaults(
  defineProps<{
    show: boolean
    title: string
    wide?: boolean
    /** 标题颜色，如 var(--red) */
    titleColor?: string
  }>(),
  { wide: false, titleColor: '' },
)

const emit = defineEmits<{ (e: 'close'): void }>()
</script>

<template>
  <div class="modal-mask" :class="{ show }">
    <div class="modal" :class="{ wide }">
      <div class="modal-h" :style="titleColor ? { color: titleColor } : undefined">
        {{ title }}
        <span class="x" @click="emit('close')">✕</span>
      </div>
      <div class="modal-b"><slot /></div>
      <div v-if="$slots.footer" class="modal-f"><slot name="footer" /></div>
    </div>
  </div>
</template>
