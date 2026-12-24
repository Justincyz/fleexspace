<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  MOCK_ADJUSTABLE_ROWS,
  adjustableRowFromLocationStock,
  completeWmsTransfer,
  createWmsTransfer,
  customerCodeDirectory,
  getApiClient,
  isRealApiMode,
  isTransferTargetLocation,
  listLocations,
  listWmsCustomers,
  listWmsLocationStock,
  listWmsLocations,
  listWmsTransfers,
  listWmsProducts,
  listZones,
  locationCodeDirectory,
  locationStockFromDto,
  productSkuDirectory,
  transferInventoryLocal,
  transferOrderFromDto,
  type AdjustableInventoryRow,
  type LocationDirectoryEntryDto,
  type TransferOrderRecord,
  pageErrorText,
} from '@fleex/shared'
import { session, sessionContext } from '../session'

/**
 * WMS 移库（菜单 wms.internal.transfer /internal/transfer；D-49-01 修复
 * 2026-12-12，QA 第 49 轮 S2：菜单在册而页面缺失落占位页）。两段式
 * 内核（TC-WP03-006/007）：创建即离源行进在途、完成落目标库位行，目标
 * 质量由目标库区类型定死（正品区↔次品区移库即属性转换），不收费。
 * 页面同次操作串联创建 + 完成两段 REST；完成段失败保留移库单 id 与
 * 「重试完成」入口。backend §142（WMS v1.0.29）起台账改走按仓列表
 * GET /inventory/transfers（status 筛选走服务端），在途单可经台账
 * 找回完成，在途量不悬空无落点。目标库位选择器只列启用库位且
 * 排除系统虚拟位（Virtual_Location）。仓库上下文随壳选择器（§49 口径：
 * 装配仓 ID 为真源、切仓重载）。mock 本地规则与后端守卫同序同文案。
 */
const realMode = isRealApiMode()
const currentWarehouseId = computed<number | undefined>(() => sessionContext().warehouseId)

const QUALITY_LABELS: Record<string, string> = { POSITIVE: '正品', DEFECTIVE: '次品' }
const ZONE_TYPE_LABELS: Record<string, string> = { POSITIVE: '正品区', DEFECTIVE: '次品区' }

const mockRows = ref<AdjustableInventoryRow[]>(MOCK_ADJUSTABLE_ROWS.map((r) => ({ ...r })))
const realRows = ref<AdjustableInventoryRow[]>([])
const rows = computed(() => (realMode ? realRows.value : mockRows.value))
const locationEntries = ref<LocationDirectoryEntryDto[]>([])
const customerDirectory = ref<Map<number, string>>(new Map())
const skuDirectory = ref<Map<number, string>>(new Map())

interface TargetOption {
  /** real = 库位数值 ID；mock = 库位代码 */
  value: number | string
  label: string
  code: string
  zoneType: string
}

const targetOptions = computed<TargetOption[]>(() => {
  if (realMode) {
    return locationEntries.value.filter(isTransferTargetLocation).map((l) => ({
      value: l.id,
      label: `${l.code}（${ZONE_TYPE_LABELS[l.zoneType] ?? l.zoneType}）`,
      code: l.code,
      zoneType: l.zoneType,
    }))
  }
  const zones = listZones(session.currentWarehouseCode)
  return listLocations(session.currentWarehouseCode)
    .filter(isTransferTargetLocation)
    .map((l) => {
      const zoneType = zones.find((z) => z.code === l.zoneCode)?.type ?? '正品区'
      return { value: l.code, label: `${l.code}（${zoneType}）`, code: l.code, zoneType }
    })
})

const form = reactive({
  fromInventoryId: undefined as number | undefined,
  toLocation: undefined as number | string | undefined,
  qty: 1,
  docNo: '',
})
const pageError = ref('')
const resultText = ref('')
const submitting = ref(false)
/** 创建成功但完成段失败的在途移库单（重试完成落点） */
const pendingOrder = ref<TransferOrderRecord | null>(null)
/** 移库单台账（real 走按仓列表面；mock 本地同语义） */
const realOrders = ref<TransferOrderRecord[]>([])
const mockOrders = ref<TransferOrderRecord[]>([])
const statusFilter = ref<'' | 'IN_TRANSIT' | 'COMPLETED'>('')
const orders = computed(() => {
  const all = realMode ? realOrders.value : mockOrders.value
  return statusFilter.value ? all.filter((o) => o.status === statusFilter.value) : all
})
const TRANSFER_STATUS_LABELS: Record<string, string> = { IN_TRANSIT: '在途', COMPLETED: '已完成' }
let mockOrderSeq = 0

function errorText(error: unknown): string {
  return pageErrorText(error)
}

function sourceLabel(row: AdjustableInventoryRow): string {
  const batch = row.batchNo ? ` · 批次 ${row.batchNo}` : ''
  return `${row.sku} · ${row.locationCode}${batch} · ${QUALITY_LABELS[row.quality] ?? row.quality} · 可用 ${row.qtyAvailable}`
}

async function loadReal() {
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    pageError.value = '会话上下文缺失：会话装配无当前仓 warehouseId（请重新登录），无法加载移库数据'
    return
  }
  const client = getApiClient()
  try {
    const [customers, products, locations, page, transfers] = await Promise.all([
      listWmsCustomers(client).catch(() => []),
      listWmsProducts(client, warehouseId).catch(() => []),
      listWmsLocations(client, warehouseId),
      listWmsLocationStock(client, { warehouseId, page: 0, size: 200 }),
      listWmsTransfers(client, warehouseId, statusFilter.value || undefined),
    ])
    customerDirectory.value = customerCodeDirectory(customers)
    skuDirectory.value = productSkuDirectory(products)
    locationEntries.value = locations
    const locationById = new Map(locations.map((l) => [l.id, l]))
    realRows.value = page.items.map((dto) =>
      adjustableRowFromLocationStock(
        locationStockFromDto(dto, {
          customerCodeById: customerDirectory.value,
          skuByProductId: skuDirectory.value,
          locationById,
        }),
      ),
    )
    realOrders.value = (Array.isArray(transfers) ? transfers : []).map((dto) =>
      transferOrderFromDto(dto, {
        customerCodeById: customerDirectory.value,
        skuByProductId: skuDirectory.value,
        locationCodeById: locationCodeDirectory(locations),
      }),
    )
    pageError.value = ''
  } catch (error) {
    pageError.value = `移库数据加载失败：${errorText(error)}`
  }
}

onMounted(() => {
  if (realMode) void loadReal()
})

watch(statusFilter, () => {
  if (realMode) void loadReal()
})

watch(
  () => session.currentWarehouseCode,
  () => {
    form.fromInventoryId = undefined
    form.toLocation = undefined
    pendingOrder.value = null
    resultText.value = ''
    if (realMode) void loadReal()
  },
)

function showResult(order: TransferOrderRecord) {
  resultText.value =
    `移库完成：${order.sku} × ${order.qty} → ${order.toLocationCode}` +
    `（${QUALITY_LABELS[order.fromQuality] ?? order.fromQuality} → ` +
    `${QUALITY_LABELS[order.toQuality] ?? order.toQuality}，状态 ${order.status}）`
  ElMessage.success(resultText.value)
}

async function completeOrder(order: TransferOrderRecord) {
  pendingOrder.value = order
  await completePending()
}

async function completePending() {
  const pending = pendingOrder.value
  if (!pending || submitting.value) return
  submitting.value = true
  try {
    const dto = await completeWmsTransfer(getApiClient(), pending.id)
    const order = transferOrderFromDto(dto, {
      customerCodeById: customerDirectory.value,
      skuByProductId: skuDirectory.value,
      locationCodeById: locationCodeDirectory(locationEntries.value),
    })
    pendingOrder.value = null
    pageError.value = ''
    showResult(order)
    await loadReal()
  } catch (error) {
    pageError.value = `移库完成失败（移库单 #${pending.id} 在途，可重试完成）：${errorText(error)}`
  } finally {
    submitting.value = false
  }
}

async function submitTransfer() {
  if (submitting.value) return
  pageError.value = ''
  resultText.value = ''
  if (form.fromInventoryId === undefined) {
    pageError.value = '请选择源库存行'
    return
  }
  if (form.toLocation === undefined) {
    pageError.value = '请选择目标库位'
    return
  }
  const target = targetOptions.value.find((o) => o.value === form.toLocation)
  if (!target) {
    pageError.value = '目标库位不在可选清单（须为启用库位且非系统虚拟位）'
    return
  }
  if (!realMode) {
    mockOrderSeq += 1
    const res = transferInventoryLocal(
      mockRows.value,
      {
        fromInventoryId: form.fromInventoryId,
        toLocationCode: target.code,
        toZoneType: target.zoneType,
        qty: form.qty,
        docNo: form.docNo.trim() || null,
      },
      {
        nextOrderId: mockOrderSeq,
        nextRowId: Math.max(0, ...mockRows.value.map((r) => r.id)) + 1,
        nowMs: Date.now(),
      },
    )
    if (!res.ok || !res.rows || !res.order) {
      pageError.value = `${pageErrorText(res)}`
      return
    }
    mockRows.value = res.rows
    mockOrders.value = [res.order, ...mockOrders.value]
    showResult(res.order)
    return
  }
  submitting.value = true
  try {
    const client = getApiClient()
    const created = await createWmsTransfer(client, {
      fromInventoryId: form.fromInventoryId,
      toLocationId: Number(form.toLocation),
      qty: form.qty,
      docNo: form.docNo.trim() || null,
    })
    pendingOrder.value = transferOrderFromDto(created, {
      customerCodeById: customerDirectory.value,
      skuByProductId: skuDirectory.value,
      locationCodeById: locationCodeDirectory(locationEntries.value),
    })
    submitting.value = false
    await completePending()
  } catch (error) {
    pageError.value = `移库创建失败：${errorText(error)}`
    submitting.value = false
  }
}
</script>

<template>
  <div>
    <h2>移库</h2>
    <el-alert
      v-if="pageError"
      :title="pageError"
      type="error"
      show-icon
      style="margin-bottom: 12px"
      data-testid="wms-transfer-error"
    />
    <el-alert
      v-if="resultText"
      :title="resultText"
      type="success"
      show-icon
      style="margin-bottom: 12px"
      data-testid="wms-transfer-result"
    />

    <el-card shadow="never" style="margin-bottom: 16px">
      <template #header
        >移库执行（创建进在途 → 完成落目标库位；跨质量区即属性转换，不收费）</template
      >
      <div style="display: flex; gap: 12px; flex-wrap: wrap; align-items: center">
        <el-select
          v-model="form.fromInventoryId"
          placeholder="源库存行"
          style="width: 380px"
          data-testid="wms-transfer-source-select"
        >
          <el-option
            v-for="row in rows"
            :key="row.id"
            :label="sourceLabel(row)"
            :value="row.id"
            :disabled="row.qtyAvailable <= 0"
          />
        </el-select>
        <el-select
          v-model="form.toLocation"
          placeholder="目标库位（仅启用库位）"
          style="width: 260px"
          data-testid="wms-transfer-target-location-select"
        >
          <el-option
            v-for="opt in targetOptions"
            :key="String(opt.value)"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
        <el-input-number
          v-model="form.qty"
          :min="1"
          style="width: 140px"
          data-testid="wms-transfer-qty-input"
        />
        <el-input
          v-model="form.docNo"
          placeholder="移库单号（可选）"
          style="width: 200px"
          data-testid="wms-transfer-docno-input"
        />
        <el-button
          type="primary"
          :loading="submitting"
          data-testid="wms-transfer-submit"
          @click="submitTransfer"
        >
          执行移库
        </el-button>
        <el-button
          v-if="pendingOrder"
          type="warning"
          :loading="submitting"
          data-testid="wms-transfer-retry-complete"
          @click="completePending"
        >
          重试完成移库单 #{{ pendingOrder.id }}
        </el-button>
      </div>
    </el-card>

    <el-card shadow="never" style="margin-bottom: 16px">
      <template #header>移库单台账（在途单可找回完成）</template>
      <el-select
        v-model="statusFilter"
        placeholder="全部状态"
        clearable
        style="width: 180px; margin-bottom: 12px"
        data-testid="wms-transfer-status-filter"
      >
        <el-option label="在途" value="IN_TRANSIT" />
        <el-option label="已完成" value="COMPLETED" />
      </el-select>
      <el-table :data="orders" border data-testid="wms-transfer-orders-table">
        <el-table-column prop="docNo" label="移库单号" width="150" />
        <el-table-column prop="sku" label="SKU" min-width="150" />
        <el-table-column prop="customerCode" label="客户" width="110" />
        <el-table-column prop="toLocationCode" label="目标库位" width="170" />
        <el-table-column prop="qty" label="数量" width="80" align="right" />
        <el-table-column label="质量转换" width="140">
          <template #default="{ row }">
            {{ QUALITY_LABELS[row.fromQuality] ?? row.fromQuality }} →
            {{ QUALITY_LABELS[row.toQuality] ?? row.toQuality }}
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">{{
            TRANSFER_STATUS_LABELS[row.status] ?? row.status
          }}</template>
        </el-table-column>
        <el-table-column label="处置" width="130">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 'IN_TRANSIT'"
              size="small"
              type="warning"
              :loading="submitting"
              :data-testid="`wms-transfer-row-complete-${row.id}`"
              @click="completeOrder(row)"
              >完成移库</el-button
            >
            <span v-else>-</span>
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-if="orders.length === 0" description="暂无移库单" />
    </el-card>

    <el-table :data="rows" border data-testid="wms-transfer-stock-table">
      <el-table-column prop="sku" label="SKU" min-width="170" />
      <el-table-column prop="customerCode" label="客户" width="110" />
      <el-table-column prop="locationCode" label="库位" width="170" />
      <el-table-column prop="batchNo" label="批次" width="120" />
      <el-table-column label="质量" width="90">
        <template #default="{ row }">{{ QUALITY_LABELS[row.quality] ?? row.quality }}</template>
      </el-table-column>
      <el-table-column prop="qtyTotal" label="总量" width="90" align="right" />
      <el-table-column prop="qtyAvailable" label="可用" width="90" align="right" />
      <el-table-column prop="qtyLocked" label="锁定" width="90" align="right" />
    </el-table>
  </div>
</template>
