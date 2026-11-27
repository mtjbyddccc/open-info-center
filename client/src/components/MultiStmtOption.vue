<script setup lang="ts">
/**
 * MultiStmtOption · 「多语句」开关 + 分隔符输入
 *
 * <p><b>为什么不勾选就等于「整段一条语句」</b>：服务端 V1.4 口径里 `multiStatement=false`
 * 时，文本中的分号<b>不作为分隔符</b> —— 整段按一条语句判定。这与"多条语句用 ; 分隔"
 * 的直觉相反，所以必须在界面上明确区分，否则用户写了三条 UPDATE 却只被当成一条，
 * 判定结论与预期完全对不上。
 *
 * <p>新建工单与「重新提审」弹窗共用本组件，保证两处口径一致。
 */
import { computed } from 'vue'
import { validateDelimiter } from '@/core/multistmt'

const props = withDefaults(
  defineProps<{
    /** 多语句开关 */
    multi: boolean
    /** 分隔符（multi=true 时生效） */
    delimiter: string
    /** 只读（例如预检进行中、或提交中） */
    disabled?: boolean
  }>(),
  { disabled: false },
)

const emit = defineEmits<{
  (e: 'update:multi', v: boolean): void
  (e: 'update:delimiter', v: string): void
}>()

const delimiterError = computed(() => validateDelimiter(props.multi, props.delimiter))

/** 预设分隔符：`$$` 用于 SQL 里大量出现分号的场景（存储过程体、字符串常量） */
const PRESETS = [';', '$$', ';;', '//']

function toggleMulti() {
  if (props.disabled) return
  emit('update:multi', !props.multi)
}
</script>

<template>
  <div class="ms-wrap" :class="{ on: multi, disabled }">
    <label class="ms-check" :title="multi ? '当前：按分隔符切分成多条语句' : '当前：整段按一条语句判定（分号不切分）'">
      <input
        type="checkbox"
        :checked="multi"
        :disabled="disabled"
        @change="toggleMulti"
        @click.stop
      />
      <span>多语句</span>
    </label>

    <template v-if="multi">
      <span class="ms-label">分隔符</span>
      <input
        class="ms-input"
        :class="{ err: !!delimiterError }"
        :value="delimiter"
        :disabled="disabled"
        maxlength="8"
        placeholder="如 ; 或 $$"
        title="1~8 个可见 ASCII 字符，不能含引号 / 反斜杠 / 注释符"
        @input="emit('update:delimiter', ($event.target as HTMLInputElement).value)"
      />
      <span class="ms-presets">
        <a
          v-for="p in PRESETS"
          :key="p"
          class="ms-preset"
          :class="{ on: delimiter === p }"
          :title="`使用 ${p} 作为分隔符`"
          @click="!disabled && emit('update:delimiter', p)"
          >{{ p }}</a
        >
      </span>
    </template>
    <span v-else class="ms-hint">整段按一条语句判定，分号不切分</span>

    <span v-if="delimiterError" class="ms-err">{{ delimiterError }}</span>
  </div>
</template>

<style scoped>
.ms-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 12px;
  color: var(--text-2);
}
.ms-check {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
  user-select: none;
  font-weight: 400;
}
.ms-check input {
  cursor: pointer;
  accent-color: var(--primary);
}
.ms-wrap.on .ms-check {
  color: var(--primary);
  font-weight: 600;
}
.ms-label {
  color: var(--text-3);
}
.ms-input {
  width: 68px;
  padding: 2px 6px;
  font: 12px var(--mono);
  border: 1px solid var(--border-2);
  border-radius: 4px;
  background: #fff;
  color: var(--text);
  outline: none;
}
.ms-input:focus {
  border-color: var(--primary);
  box-shadow: 0 0 0 2px rgba(43, 95, 217, 0.12);
}
.ms-input.err {
  border-color: var(--red);
}
.ms-input:disabled {
  background: #f7f8fa;
  color: var(--text-3);
}
.ms-presets {
  display: inline-flex;
  gap: 4px;
}
.ms-preset {
  padding: 0 5px;
  border: 1px solid var(--border);
  border-radius: 3px;
  background: #fff;
  color: var(--text-3);
  font: 11px var(--mono);
  cursor: pointer;
  line-height: 16px;
}
.ms-preset:hover {
  color: var(--primary);
  border-color: var(--primary);
}
.ms-preset.on {
  color: #fff;
  background: var(--primary);
  border-color: var(--primary);
}
.ms-hint {
  color: var(--text-3);
}
.ms-err {
  color: var(--red);
}
.ms-wrap.disabled {
  opacity: 0.65;
}
.ms-wrap.disabled .ms-check,
.ms-wrap.disabled .ms-preset {
  cursor: not-allowed;
}
</style>
