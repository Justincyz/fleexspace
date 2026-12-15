<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  feeDocState,
  listLocations,
  mixedSkusAtLocation,
  MOCK_INBOUND_ORDERS,
  MOCK_PUTAWAY_ORDERS,
  putawayProgress,
  type PutawayOrderRecord,
} from '@fleex/shared'
import { session } from '../session'

/**
 * 上架页（第 3 波 #21）：上架单列表 → 明细。
 * 明细行可添加成行、选库位；目标库位已有其他 SKU → 混放确认弹窗；
 * 部分上架不生成费用单（提示口径在 shared feeDocState，页面只呈现）。
 */
const putaways = ref<PutawayOrderRecord[]>(
  MOCK_PUTAWAY_ORDERS.map((p) => ({ ...p, lines: p.lines.map((l) => ({ ...l })) })),
)
const selectedCode = ref('')
const selected = computed(() => putaways.value.find((p) => p.code === selectedCode.value))
const locations = computed(() =>
  listLocations(session.currentWarehouseCode).filter((l) => !l.system),
)
const inputs = reactive<Record<string, number>>({})

/** 费用单口径按「上架单实时进度合并回入库单」计算，页面不散写口径 */
const inboundOrder = computed(() => {
  const base = MOCK_INBOUND_ORDERS.find((o) => o.code === selected.value?.inboundOrderCode)
  if (!base || !selected.value) return base
  const po = selected.value
  return {
    ...base,
    lines: base.lines.map((l) => {
      const pl = po.lines.find((x) => x.sku === l.sku)
      return pl ? { ...l, putawayQty: pl.putawayQty } : l
    }),
  }
})
const fee = computed(() => (inboundOrder.value ? feeDocState(inboundOrder.value) : null))
const progress = computed(() => (selected.value ? putawayProgress(selected.value) : null))

function pick(code: string) {
  selectedCode.value = code
  for (const k of Object.keys(inputs)) delete inputs[k]
  for (const line of selected.value?.lines ?? []) inputs[line.sku] = line.qty - line.putawayQty
}

async function submitLine(sku: string) {
  const po = selected.value
  if (!po) return
  const line = po.lines.find((l) => l.sku === sku)
  if (!line) return
  const qty = inputs[sku] ?? 0
  if (qty <= 0) return ElMessage.error('上架数量必须大于 0')
  if (line.putawayQty + qty > line.qty) return ElMessage.error('上架数量超过待上架量')
  const mixed = mixedSkusAtLocation(line.locationCode, sku)
  if (mixed.length) {
    try {
      await confirmBox(
        `库位 ${line.locationCode} 已存放 ${mixed.join('、')}，本次上架 ${sku} 将混放，确认继续？`,
        '混放确认',
        {
          testId: 'wms-putaway-mixed-dialog',
          confirmButtonText: '确认混放',
          cancelButtonText: '取消',
        },
      )
    } catch {
      return // 取消混放：不上架、不改状态
    }
  }
  line.putawayQty += qty
  po.status = putawayProgress(po).complete ? 'done' : 'in_progress'
  ElMessage.success(
    putawayProgress(po).complete
      ? '全部上架完成：费用单按整单数量生成（见下方口径）'
      : '已上架（部分上架不生成费用单）',
  )
}

function addLine() {
  const po = selected.value
  if (!po) return
  const first = locations.value[0]
  po.lines.push({
    sku: '',
    qty: 0,
    putawayQty: 0,
    locationCode: first?.code ?? '',
  })
}
</script>

<template>
  <div>
    <h2 class="page-title">上架（{{ session.currentWarehouseCode }}）</h2>
    <el-table
      data-testid="wms-putaway-table"
      :data="putaways"
      border
      highlight-current-row
      @current-change="(r: PutawayOrderRecord) => r && pick(r.code)"
    >
      <el-table-column prop="code" label="上架单号" width="160" />
      <el-table-column prop="inboundOrderCode" label="入库单号" width="160" />
      <el-table-column label="进度" width="160">
        <template #default="{ row }">
          {{ putawayProgress(row).done }} / {{ putawayProgress(row).total }}
        </template>
      </el-table-column>
      <el-table-column label="状态" width="120">
        <template #default="{ row }">
          <el-tag
            :type="
              row.status === 'done' ? 'success' : row.status === 'in_progress' ? 'warning' : 'info'
            "
          >
            {{ { pending: '待上架', in_progress: '上架中', done: '已上架' }[row.status as string] }}
          </el-tag>
        </template>
      </el-table-column>
    </el-table>

    <div v-if="selected" class="detail">
      <h3 class="section-title">
        上架明细 · {{ selected.code }}（入库单 {{ selected.inboundOrderCode }}）
      </h3>
      <el-table :data="selected.lines" border data-testid="wms-putaway-lines-table">
        <el-table-column label="SKU" min-width="200">
          <template #default="{ row }">
            <el-input
              v-if="!row.sku"
              v-model="row.sku"
              placeholder="输入 SKU 添加成行"
              data-testid="wms-putaway-row-sku-input"
            />
            <span v-else>{{ row.sku }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="qty" label="待上架总量" width="110" />
        <el-table-column prop="putawayQty" label="已上架" width="90" />
        <el-table-column label="库位" width="200">
          <template #default="{ row }">
            <el-select
              v-model="row.locationCode"
              :data-testid="`wms-putaway-row-location-select-${row.sku}`"
            >
              <el-option v-for="l in locations" :key="l.id" :label="l.code" :value="l.code" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="本次上架" width="170">
          <template #default="{ row }">
            <el-input-number
              v-model="inputs[row.sku]"
              :min="0"
              :data-testid="`wms-putaway-row-qty-input-${row.sku}`"
            />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="110">
          <template #default="{ row }">
            <el-button
              type="primary"
              size="small"
              :data-testid="`wms-putaway-row-submit-${row.sku}`"
              @click="submitLine(row.sku)"
              >上架</el-button
            >
          </template>
        </el-table-column>
      </el-table>
      <el-button class="add-btn" data-testid="wms-putaway-add-line" @click="addLine"
        >添加一行</el-button
      >
      <el-alert
        v-if="fee"
        class="fee-note"
        :type="fee.generated ? 'success' : 'warning'"
        :closable="false"
        :title="fee.note"
      />
      <p v-if="progress" class="note">上架进度 {{ progress.done }} / {{ progress.total }}</p>
    </div>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.section-title {
  font-size: 15px;
  margin: 18px 0 10px;
}
.detail {
  margin-top: 8px;
}
.add-btn {
  margin-top: 12px;
}
.fee-note {
  margin-top: 14px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
</style>
