<script setup lang="ts">
import { computed } from 'vue'
import type { BillingWeightParams, VolumetricTriggerMode } from '@fleex/shared'

/**
 * 计费重管线参数表单（规格 §7.4 P0005）：物流费与运费模板共用同一组字段
 * （契约 FreightCreate / FreightTemplateSave 同名六参数）。
 * 阈值输入按触发模式显隐；非「总是」模式未配对应阈值时明示回落口径
 * （后端不静默按 0：未配阈值 = 回落总是取大，表单必填约束在此兜底呈现）。
 */
const props = defineProps<{
  modelValue: BillingWeightParams
  /** 重量/体积单位（阈值单位随物流费单位：kg → cm³/kg，lb → in³/lb） */
  unit: 'kg' | 'lb'
  /** data-testid 前缀（端-页面-元素约定，见 frontend README §13） */
  testidPrefix: string
}>()
const emit = defineEmits<{ 'update:modelValue': [value: BillingWeightParams] }>()

const mode = computed(() => props.modelValue.volumetricTriggerMode ?? '总是')
const volumeUnit = computed(() => (props.unit === 'kg' ? 'cm³' : 'in³'))

function patch(part: Partial<BillingWeightParams>) {
  emit('update:modelValue', { ...props.modelValue, ...part })
}

function setMode(value: VolumetricTriggerMode) {
  patch({ volumetricTriggerMode: value === '总是' ? null : value })
}

/** 当前模式所需阈值是否缺失（回落提示的显隐条件） */
const thresholdMissing = computed(() => {
  switch (mode.value) {
    case '体积阈值':
      return props.modelValue.volumetricVolumeThreshold == null
    case '倍数阈值':
      return props.modelValue.volumetricMultipleThreshold == null
    case '实重阈值':
      return props.modelValue.volumetricActualThreshold == null
    default:
      return false
  }
})

/** 进位步长以字符串代理（'' = 沿用二值开关），避免 el-select 的 null 值问题 */
const carryStepText = computed({
  get: () => (props.modelValue.carryStep == null ? '' : String(props.modelValue.carryStep)),
  set: (v: string) => patch({ carryStep: v === '' ? null : Number(v) }),
})
</script>

<template>
  <el-form-item label="体积重触发">
    <el-select
      :model-value="mode"
      :data-testid="`${testidPrefix}-trigger-mode-select`"
      @update:model-value="setMode"
    >
      <el-option label="总是（体积重与实重取大）" value="总是" />
      <el-option label="体积阈值（体积超阈值才取大）" value="体积阈值" />
      <el-option label="倍数阈值（体积重达实重倍数才取大）" value="倍数阈值" />
      <el-option label="实重阈值（实重超阈值才取大）" value="实重阈值" />
    </el-select>
  </el-form-item>
  <el-form-item v-if="mode === '体积阈值'" label="体积阈值">
    <el-input-number
      :model-value="modelValue.volumetricVolumeThreshold ?? undefined"
      :min="0"
      :data-testid="`${testidPrefix}-volume-threshold-input`"
      @update:model-value="
        (v: number | undefined) => patch({ volumetricVolumeThreshold: v ?? null })
      "
    />
    <span class="unit-note">{{ volumeUnit }}（包裹体积 > 阈值才计算体积重）</span>
  </el-form-item>
  <el-form-item v-if="mode === '倍数阈值'" label="倍数阈值">
    <el-input-number
      :model-value="modelValue.volumetricMultipleThreshold ?? undefined"
      :min="0"
      :step="0.1"
      :data-testid="`${testidPrefix}-multiple-threshold-input`"
      @update:model-value="
        (v: number | undefined) => patch({ volumetricMultipleThreshold: v ?? null })
      "
    />
    <span class="unit-note">倍（体积重 ≥ 实重 × 倍数才按体积重，临界含等号）</span>
  </el-form-item>
  <el-form-item v-if="mode === '实重阈值'" label="实重阈值">
    <el-input-number
      :model-value="modelValue.volumetricActualThreshold ?? undefined"
      :min="0"
      :step="0.1"
      :data-testid="`${testidPrefix}-actual-threshold-input`"
      @update:model-value="
        (v: number | undefined) => patch({ volumetricActualThreshold: v ?? null })
      "
    />
    <span class="unit-note">{{ unit }}（实重 > 阈值才与体积重取大）</span>
  </el-form-item>
  <el-alert
    v-if="thresholdMissing"
    type="warning" class="fs-early-warning"
    :closable="false"
    :data-testid="`${testidPrefix}-fallback-hint`"
    title="未配阈值：当前模式缺少对应阈值，计费时将回落「总是取大」，请补配阈值"
    class="fallback-hint"
  />
  <el-form-item label="进位步长">
    <el-select v-model="carryStepText" :data-testid="`${testidPrefix}-carry-step-select`">
      <el-option label="沿用二值开关（进位=步长 1 / 不进位）" value="" />
      <el-option label="1（整单位）" value="1" />
      <el-option label="0.5" value="0.5" />
      <el-option label="0.1" value="0.1" />
      <el-option label="0.001（克级）" value="0.001" />
    </el-select>
    <span class="unit-note">设置步长后覆盖二值开关</span>
  </el-form-item>
  <el-form-item label="最低计费重">
    <el-input-number
      :model-value="modelValue.minBillingWeight ?? undefined"
      :min="0"
      :step="0.1"
      :placeholder="'不设'"
      :data-testid="`${testidPrefix}-min-weight-input`"
      @update:model-value="(v: number | undefined) => patch({ minBillingWeight: v ?? null })"
    />
    <span class="unit-note">{{ unit }}（物流费级下限，管线②生效；可空 = 不设）</span>
  </el-form-item>
</template>

<style scoped>
.unit-note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-left: 8px;
}
.fallback-hint {
  margin: 0 0 12px 100px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
