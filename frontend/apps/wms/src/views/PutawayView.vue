<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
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
  completeWmsPutawayLine,
  getApiClient,
  isRealApiMode,
  listWmsLocations,
  listWmsProducts,
  listWmsPutawayLines,
  listWmsPutawayOrdersByWarehouse,
  locationCodeDirectory,
  pageErrorText,
  productSkuDirectory,
  putawayLineFromDto,
  putawayOrderFromDto,
  type LocationDirectoryEntryDto,
} from '@fleex/shared'
import { session, sessionContext } from '../session'

/** §109 真列表：real 上架台账走 GET /api/wms/putaway-orders 按仓列表面，明细/完成行落服务端 */
const realMode = isRealApiMode()

/**
 * 上架页（第 3 波 #21）：上架单列表 → 明细。
 * 明细行可添加成行、选库位；目标库位已有其他 SKU → 混放确认弹窗；
 * 部分上架不生成费用单（提示口径在 shared feeDocState，页面只呈现）。
 */
const putaways = ref<PutawayOrderRecord[]>(
  realMode ? [] : MOCK_PUTAWAY_ORDERS.map((p) => ({ ...p, lines: p.lines.map((l) => ({ ...l })) })),
)
const loadError = ref('')
const realLocations = ref<LocationDirectoryEntryDto[]>([])
const skuDirectory = ref<Map<number, string>>(new Map())
async function loadPutaways() {
  const warehouseId = sessionContext().warehouseId
  if (warehouseId === undefined) {
    loadError.value = '会话上下文缺失：无当前仓 warehouseId，无法加载上架单'
    return
  }
  try {
    const client = getApiClient()
    const [rows, locations, products] = await Promise.all([
      listWmsPutawayOrdersByWarehouse(client, warehouseId),
      listWmsLocations(client, warehouseId),
      listWmsProducts(client, warehouseId),
    ])
    realLocations.value = locations.filter((l) => l.enabled && !l.systemVirtual)
    skuDirectory.value = productSkuDirectory(products)
    putaways.value = rows.map((r) =>
      putawayOrderFromDto(r.putawayOrder, {
        inboundOrderCode: r.inboundDocNo,
        warehouseCode: session.currentWarehouseCode,
        customerId: r.customerId,
      }),
    )
    loadError.value = ''
  } catch (error) {
    loadError.value = `上架单加载失败：${pageErrorText(error)}`
  }
}
onMounted(() => {
  if (realMode) void loadPutaways()
})
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode) {
      selectedCode.value = ''
      void loadPutaways()
    }
  },
)
const selectedCode = ref('')
const selected = computed(() => putaways.value.find((p) => p.code === selectedCode.value))
const locations = computed(() =>
  realMode
    ? realLocations.value.map((l) => ({ id: String(l.id), code: l.code }))
    : listLocations(session.currentWarehouseCode).filter((l) => !l.system),
)
const inputs = reactive<Record<string, number>>({})

/** 费用单口径按「上架单实时进度合并回入库单」计算，页面不散写口径 */
const inboundOrder = computed(() => {
  if (realMode) return undefined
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

async function pick(code: string) {
  selectedCode.value = code
  for (const k of Object.keys(inputs)) delete inputs[k]
  if (realMode && selected.value?.id !== undefined) {
    try {
      const lines = await listWmsPutawayLines(getApiClient(), selected.value.id)
      selected.value.lines = lines.map((dto) =>
        putawayLineFromDto(dto, {
          skuByProductId: skuDirectory.value,
          locationCodeById: locationCodeDirectory(realLocations.value),
        }),
      )
      // 服务端未预置库位时默认首个真实库位，提交前可改选
      for (const line of selected.value.lines) {
        if (!line.locationCode) line.locationCode = realLocations.value[0]?.code ?? ''
      }
      loadError.value = ''
    } catch (error) {
      loadError.value = `上架明细加载失败：${pageErrorText(error)}`
    }
  }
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
  if (realMode) {
    const location = realLocations.value.find((l) => l.code === line.locationCode)
    if (po.id === undefined || line.id === undefined || !location)
      return ElMessage.error('上架行或目标库位缺服务端 id，无法提交')
    try {
      await completeWmsPutawayLine(getApiClient(), po.id, {
        lineId: line.id,
        locationId: location.id,
        qty,
      })
      await pick(po.code)
      await loadPutaways()
      const refreshed = putaways.value.find((p) => p.code === po.code)
      if (refreshed) {
        selectedCode.value = refreshed.code
        await pick(refreshed.code)
      }
      loadError.value = ''
      ElMessage.success('上架已落服务端')
    } catch (error) {
      loadError.value = `上架提交失败：${pageErrorText(error)}`
    }
    return
  }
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
    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      data-testid="wms-putaway-error"
      :title="loadError"
    />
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
      <el-button
        v-if="!realMode"
        class="add-btn"
        data-testid="wms-putaway-add-line"
        @click="addLine"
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
