<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  buildPickLines,
  completePicking,
  generateRuleWave,
  markWaveOrderAbnormal,
  MOCK_OUTBOUND_ORDERS,
  MOCK_WAVES,
  type OutboundOrderRecord,
  type WaveRecord,
} from '@fleex/shared'
import { session } from '../session'

/**
 * WMS 波次管理（第 4 波 #29）：波次列表 + 生成波次弹窗（规则：容量/部分锁定/拣货员分配）+
 * 波次详情（两种拣货单、完成拣货、标记异常两处置）；截单中订单在候选集硬排除。
 */
const warehouseCode = computed(() => session.currentWarehouseCode)
const orders = ref<OutboundOrderRecord[]>(
  MOCK_OUTBOUND_ORDERS.map((o) => ({ ...o, lines: o.lines.map((l) => ({ ...l })) })),
)
const waves = ref<WaveRecord[]>(MOCK_WAVES.map((w) => ({ ...w, orderCodes: [...w.orderCodes] })))
const myWaves = computed(() => waves.value.filter((w) => w.warehouseCode === warehouseCode.value))

const dialog = reactive({
  visible: false,
  capacity: 20,
  allowPartial: false,
  picker: '仓库操作员A',
})
function openGenerate() {
  dialog.visible = true
}
function submitGenerate() {
  const res = generateRuleWave(
    orders.value,
    {
      name: `规则波次-${dialog.capacity}单`,
      capacity: dialog.capacity,
      allowPartial: dialog.allowPartial,
    },
    warehouseCode.value,
    `W${Date.now().toString().slice(-9)}`,
    dialog.picker,
  )
  if (!res.ok || !res.wave) {
    dialog.visible = false
    return ElMessage.error(res.message)
  }
  waves.value.push(res.wave)
  orders.value = res.orders
  dialog.visible = false
  ElMessage.success(res.message)
}

const selectedWaveCode = ref('')
const selectedWave = computed(() => waves.value.find((w) => w.code === selectedWaveCode.value))
const pickMode = ref<'SUMMARY' | 'PER_ORDER'>('SUMMARY')
const pickLines = computed(() =>
  selectedWave.value ? buildPickLines(selectedWave.value, orders.value, pickMode.value) : [],
)
const waveOrders = computed(() =>
  selectedWave.value
    ? orders.value.filter((o) => selectedWave.value!.orderCodes.includes(o.code))
    : [],
)

function doCompletePicking() {
  if (!selectedWave.value) return
  const res = completePicking(selectedWave.value, orders.value)
  const idx = waves.value.findIndex((w) => w.code === res.wave.code)
  if (idx >= 0) waves.value[idx] = res.wave
  orders.value = res.orders
  ElMessage.success('拣货完成：非截单订单已转待复核（截单中订单不推进）')
}

const abnormal = reactive({ orderCode: '', action: 'remove' as 'remove' | 'confirm', reason: '' })
function doMarkAbnormal() {
  if (!selectedWave.value || !abnormal.orderCode) return ElMessage.error('请选择订单')
  const res = markWaveOrderAbnormal(
    selectedWave.value,
    orders.value,
    abnormal.orderCode,
    abnormal.action,
    abnormal.reason,
  )
  if (!res.ok) return ElMessage.error(res.message)
  const idx = waves.value.findIndex((w) => w.code === res.wave.code)
  if (idx >= 0) waves.value[idx] = res.wave
  orders.value = res.orders
  ElMessage.success(res.message)
}
</script>

<template>
  <div>
    <h2 class="page-title">波次管理</h2>
    <el-button type="primary" data-testid="wms-wave-create" @click="openGenerate"
      >生成波次（规则）</el-button
    >
    <el-table
      data-testid="wms-wave-table"
      :data="myWaves"
      border
      highlight-current-row
      class="tbl"
      @current-change="(r: WaveRecord) => (selectedWaveCode = r?.code ?? '')"
    >
      <el-table-column prop="code" label="波次号" width="150" />
      <el-table-column prop="ruleName" label="来源规则" min-width="160">
        <template #default="{ row }">{{ row.ruleName ?? '手工波次' }}</template>
      </el-table-column>
      <el-table-column label="订单数" width="90">
        <template #default="{ row }">{{ row.orderCodes.length }}</template>
      </el-table-column>
      <el-table-column prop="picker" label="拣货员" width="130" />
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          {{
            row.status === 'picking'
              ? '拣货中'
              : row.status === 'picking_done'
                ? '已拣货'
                : '已解散'
          }}
        </template>
      </el-table-column>
    </el-table>

    <div v-if="selectedWave" class="detail">
      <h3 class="section-title">波次详情 · {{ selectedWave.code }}</h3>
      <el-radio-group v-model="pickMode" data-testid="wms-wave-pick-mode">
        <el-radio-button value="SUMMARY">汇总拣货单</el-radio-button>
        <el-radio-button value="PER_ORDER">按单拣货单</el-radio-button>
      </el-radio-group>
      <el-table :data="pickLines" border class="tbl" data-testid="wms-wave-lines-table">
        <el-table-column label="订单" width="180">
          <template #default="{ row }">{{ row.orderCodes.join('、') }}</template>
        </el-table-column>
        <el-table-column prop="sku" label="SKU" min-width="180" />
        <el-table-column prop="locationCode" label="拣货库位（预填）" width="150" />
        <el-table-column prop="qty" label="应拣数量（预填）" width="130" />
      </el-table>
      <div class="actions">
        <el-button type="primary" data-testid="wms-wave-complete-picking" @click="doCompletePicking"
          >完成拣货</el-button
        >
        <span class="note">截单处理中订单不被推进（completePicking 硬排除）</span>
      </div>
      <h4 class="section-title">标记异常订单</h4>
      <el-select
        v-model="abnormal.orderCode"
        placeholder="选择波内订单"
        style="width: 220px"
        data-testid="wms-wave-abnormal-order-select"
      >
        <el-option v-for="o in waveOrders" :key="o.code" :label="o.code" :value="o.code" />
      </el-select>
      <el-select
        v-model="abnormal.action"
        style="width: 170px; margin-left: 8px"
        data-testid="wms-wave-abnormal-action-select"
      >
        <el-option label="移除异常（回待处理）" value="remove" />
        <el-option label="确认异常（冻结待处置）" value="confirm" />
      </el-select>
      <el-input
        v-model="abnormal.reason"
        data-testid="wms-wave-abnormal-reason-input"
        placeholder="确认异常时原因必填（落 OMS 异常队列）"
        style="width: 300px; margin-left: 8px"
      />
      <el-button
        style="margin-left: 8px"
        data-testid="wms-wave-abnormal-submit"
        @click="doMarkAbnormal"
        >提交标记</el-button
      >
    </div>

    <el-dialog
      v-model="dialog.visible"
      title="生成波次"
      width="440px"
      data-testid="wms-wave-create-dialog"
    >
      <el-form label-width="110px">
        <el-form-item label="容量（单）">
          <el-input-number
            v-model="dialog.capacity"
            :min="1"
            data-testid="wms-wave-create-capacity-input"
          />
        </el-form-item>
        <el-form-item label="允许部分锁定">
          <el-switch
            v-model="dialog.allowPartial"
            data-testid="wms-wave-create-allow-partial-switch"
          />
          <span class="note">关闭时：锁定量不足整波失败并报真实可拣数</span>
        </el-form-item>
        <el-form-item label="分配拣货员">
          <el-select v-model="dialog.picker" data-testid="wms-wave-create-picker-select">
            <el-option label="仓库操作员A" value="仓库操作员A" />
            <el-option label="仓库操作员B" value="仓库操作员B" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button data-testid="wms-wave-create-cancel" @click="dialog.visible = false"
          >取消</el-button
        >
        <el-button type="primary" data-testid="wms-wave-create-confirm" @click="submitGenerate"
          >生成</el-button
        >
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 12px;
  font-size: 20px;
}
.section-title {
  font-size: 15px;
  margin: 18px 0 10px;
}
.tbl {
  margin-top: 12px;
}
.actions {
  margin-top: 12px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-left: 8px;
}
</style>
