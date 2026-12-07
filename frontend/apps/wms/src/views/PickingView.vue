<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  buildPickLines,
  completePicking,
  MOCK_OUTBOUND_ORDERS,
  MOCK_WAVES,
  type OutboundOrderRecord,
  type WaveRecord,
} from '@fleex/shared'

/**
 * WMS 拣货工作站（第 4 波 #30）：按波次出拣货单（库位与数量预填）、逐行勾选确认、
 * 底部固定操作栏完成拣货；截单处理中订单不被推进。
 */
const orders = ref<OutboundOrderRecord[]>(
  MOCK_OUTBOUND_ORDERS.map((o) => ({ ...o, lines: o.lines.map((l) => ({ ...l })) })),
)
const waves = ref<WaveRecord[]>(MOCK_WAVES.map((w) => ({ ...w, orderCodes: [...w.orderCodes] })))
const waveCode = ref(waves.value[0]?.code ?? '')
const wave = computed(() => waves.value.find((w) => w.code === waveCode.value))
const mode = ref<'SUMMARY' | 'PER_ORDER'>('SUMMARY')
const lines = computed(() =>
  wave.value ? buildPickLines(wave.value, orders.value, mode.value) : [],
)
const checked = ref<boolean[]>([])
const allChecked = computed(
  () => lines.value.length > 0 && lines.value.every((_, i) => checked.value[i]),
)

function toggle(i: number, v: boolean) {
  checked.value[i] = v
}

function doComplete() {
  if (!wave.value) return
  if (!allChecked.value) return ElMessage.error('请先逐行勾选确认全部拣货行')
  const res = completePicking(wave.value, orders.value)
  const idx = waves.value.findIndex((w) => w.code === res.wave.code)
  if (idx >= 0) waves.value[idx] = res.wave
  orders.value = res.orders
  ElMessage.success('拣货完成：非截单订单已转待复核（截单中订单不推进）')
}
</script>

<template>
  <div class="picking">
    <h2 class="page-title">拣货</h2>
    <el-select v-model="waveCode" style="width: 220px" data-testid="wms-picking-wave-select">
      <el-option v-for="w in waves" :key="w.code" :label="w.code" :value="w.code" />
    </el-select>
    <el-radio-group v-model="mode" style="margin-left: 12px" data-testid="wms-picking-mode">
      <el-radio-button value="SUMMARY">汇总单</el-radio-button>
      <el-radio-button value="PER_ORDER">按单</el-radio-button>
    </el-radio-group>
    <el-table :data="lines" border class="tbl" data-testid="wms-picking-table">
      <el-table-column label="确认" width="70">
        <template #default="{ row, $index }">
          <el-checkbox
            :data-testid="`wms-picking-row-confirm-${row.orderCodes[0]}-${row.sku}-${row.locationCode}`"
            :model-value="checked[$index] ?? false"
            @change="(v: boolean) => toggle($index, v)"
          />
        </template>
      </el-table-column>
      <el-table-column label="订单" width="190">
        <template #default="{ row }">{{ row.orderCodes.join('、') }}</template>
      </el-table-column>
      <el-table-column prop="sku" label="SKU" min-width="190" />
      <el-table-column prop="locationCode" label="拣货库位（预填）" width="160" />
      <el-table-column prop="qty" label="应拣数量（预填）" width="140" />
    </el-table>
    <div class="bottom-bar">
      <span class="note">逐行勾选确认后方可完成拣货；截单处理中订单不被推进至待复核</span>
      <el-button type="primary" size="large" data-testid="wms-picking-complete" @click="doComplete"
        >完成拣货</el-button
      >
    </div>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 12px;
  font-size: 20px;
}
.tbl {
  margin-top: 12px;
}
.bottom-bar {
  position: sticky;
  bottom: 0;
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 12px 4px;
  background: var(--el-bg-color);
  border-top: 1px solid var(--el-border-color);
  margin-top: 12px;
}
.note {
  color: #8492a6;
  font-size: 13px;
}
</style>
