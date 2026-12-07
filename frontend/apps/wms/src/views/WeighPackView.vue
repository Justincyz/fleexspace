<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  MOCK_OUTBOUND_ORDERS,
  orderBillingWeightKg,
  packOrder,
  removeParcel,
  weighOrder,
  type OutboundOrderRecord,
} from '@fleex/shared'
import { session } from '../session'

/**
 * WMS 称重打包（第 4 波称重打包呈现）：
 * mode='weigh' 称重（/outbound/weighing，计费重取称重值口径呈现）；
 * mode='split' 拆包打包（/outbound/split，多包裹、逐箱必填重与尺寸、包裹序号续排）。
 */
const props = defineProps<{ mode: 'weigh' | 'split' }>()
const warehouseCode = computed(() => session.currentWarehouseCode)
const orders = ref<OutboundOrderRecord[]>(
  MOCK_OUTBOUND_ORDERS.map((o) => ({
    ...o,
    lines: o.lines.map((l) => ({ ...l })),
    parcels: o.parcels.map((p) => ({ ...p })),
  })),
)
const candidates = computed(() =>
  orders.value.filter(
    (o) =>
      o.warehouseCode === warehouseCode.value &&
      (o.wmsStatus === 'pending_review' || o.wmsStatus === 'pending_outbound'),
  ),
)
const selectedCode = ref('')
const selected = computed(() => orders.value.find((o) => o.code === selectedCode.value))
const weightInput = ref<number>(0.5)
const boxes = reactive<
  Array<{ weightKg: number; lengthCm: number; widthCm: number; heightCm: number }>
>([{ weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 }])

function replace(next: OutboundOrderRecord) {
  const idx = orders.value.findIndex((o) => o.code === next.code)
  if (idx >= 0) orders.value[idx] = next
}

function doWeigh() {
  if (!selected.value) return ElMessage.error('请先选择订单')
  const res = weighOrder(selected.value, weightInput.value)
  replace(res.order)
  if (res.ok) ElMessage.success(res.message)
  else ElMessage.error(res.message)
}

function doPack() {
  if (!selected.value) return ElMessage.error('请先选择订单')
  const res = packOrder(selected.value, boxes)
  replace(res.order)
  if (res.ok) ElMessage.success(res.message)
  else ElMessage.error(res.message)
}

function doRemoveParcel(parcelNo: number) {
  if (!selected.value) return
  const res = removeParcel(selected.value, parcelNo)
  replace(res.order)
  if (res.ok) ElMessage.success(res.message)
  else ElMessage.error(res.message)
}
</script>

<template>
  <div>
    <h2 class="page-title">{{ props.mode === 'split' ? '拆包打包' : '称重打包' }}</h2>
    <el-select
      v-model="selectedCode"
      placeholder="选择待称重/打包订单"
      style="width: 260px"
      data-testid="wms-weigh-pack-order-select"
    >
      <el-option v-for="o in candidates" :key="o.code" :label="o.code" :value="o.code" />
    </el-select>
    <div v-if="selected" class="station">
      <p>
        当前计费重（呈现）：{{ orderBillingWeightKg(selected) }} kg
        <span v-if="selected.weighedWeightKg"
          >（已称重 {{ selected.weighedWeightKg }} kg，出库计费重取称重值）</span
        >
      </p>
      <div v-if="props.mode === 'weigh'" class="row">
        <el-input-number
          v-model="weightInput"
          :min="0.001"
          :max="9999.999"
          :precision="3"
          data-testid="wms-weigh-pack-weight-input"
        />
        <el-button type="primary" data-testid="wms-weigh-pack-submit" @click="doWeigh"
          >提交称重</el-button
        >
        <span class="note">称重值域 0.001–9999.999（后端校验同口径）</span>
      </div>
      <div v-else class="row">
        <div v-for="(b, i) in boxes" :key="i" class="box-row">
          <span>箱 {{ i + 1 }}</span>
          <el-input-number
            v-model="b.weightKg"
            :min="0.001"
            :precision="3"
            :data-testid="`wms-weigh-pack-box-weight-input-${i}`"
          />
          <el-input-number
            v-model="b.lengthCm"
            :min="0.1"
            :data-testid="`wms-weigh-pack-box-length-input-${i}`"
          />
          <el-input-number
            v-model="b.widthCm"
            :min="0.1"
            :data-testid="`wms-weigh-pack-box-width-input-${i}`"
          />
          <el-input-number
            v-model="b.heightCm"
            :min="0.1"
            :data-testid="`wms-weigh-pack-box-height-input-${i}`"
          />
        </div>
        <el-button
          data-testid="wms-weigh-pack-add-box"
          @click="boxes.push({ weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 })"
        >
          增加一箱
        </el-button>
        <el-button type="primary" data-testid="wms-weigh-pack-pack-submit" @click="doPack"
          >拆包提交</el-button
        >
        <span class="note">逐箱重量与尺寸必填；包裹序号在既有包裹后续排</span>
      </div>
      <h4 class="section-title">包裹</h4>
      <el-table :data="selected.parcels" border data-testid="wms-weigh-pack-table">
        <el-table-column prop="parcelNo" label="序号" width="70" />
        <el-table-column prop="weightKg" label="重量(kg)" width="110" />
        <el-table-column label="尺寸(cm)" width="170">
          <template #default="{ row }"
            >{{ row.lengthCm }}×{{ row.widthCm }}×{{ row.heightCm }}</template
          >
        </el-table-column>
        <el-table-column label="状态" width="120">
          <template #default="{ row }">
            {{
              row.status === 'shipped' ? '已出库' : row.status === 'removed' ? '已回架' : '待出库'
            }}
          </template>
        </el-table-column>
        <el-table-column label="操作" width="110">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 'packed'"
              :data-testid="`wms-weigh-pack-row-remove-${row.parcelNo}`"
              size="small"
              type="danger"
              @click="doRemoveParcel(row.parcelNo)"
            >
              移除包裹
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>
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
.station {
  margin-top: 14px;
}
.row {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
}
.box-row {
  display: flex;
  gap: 8px;
  align-items: center;
  width: 100%;
}
.note {
  color: #8492a6;
  font-size: 13px;
}
</style>
