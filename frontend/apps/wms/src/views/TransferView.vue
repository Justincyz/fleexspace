<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  MOCK_ADJUSTABLE_ROWS,
  adjustableRowFromLocationStock,
  cancelWmsTransfer,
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
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
import { confirmBox } from '../confirm'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealSeq = useRequestSeq()

/**
 * WMS 移库（菜单 wms.internal.transfer /internal/transfer；D-49-01 修复
 * 2026-12-12，QA 第 49 轮 S2：菜单在册而页面缺失落占位页）。两段式
 * 内核（TC-WP03-006/007）：创建即离源行进在途、完成落目标库位行，目标
 * 质量由目标库区类型定死（正品区↔次品区移库即属性转换），不收费。
 * 页面同次操作串联创建 + 完成两段 REST；完成段失败保留移库单 id 与
 * 「重试完成」入口。backend §142（WMS v1.0.29）起台账改走按仓列表
 * GET /inventory/transfers（status 筛选走服务端），在途单可经台账
 * 找回完成，在途量不悬空无落点。backend §143（WMS v1.0.30）起在途行
 * 可取消（POST /{id}/cancel 在途量全量退回源行、终态 CANCELLED，
 * 确认框二次确认；盘点冻结拒绝落错误区原文），台账状态筛选扩已取消、
 * 滞留筛选 olderThanHours 走服务端（mock 本地同语义按创建时间过滤）。
 * 目标库位选择器只列启用库位且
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
/** 深挖二十二轮：客户/产品目录失败独立收集落既有错误区，刷新失败保留旧目录 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}

const resultText = ref('')
const submitting = ref(false)
/** 创建成功但完成段失败的在途移库单（重试完成落点） */
const pendingOrder = ref<TransferOrderRecord | null>(null)
/** 移库单台账（real 走按仓列表面；mock 本地同语义） */
const realOrders = ref<TransferOrderRecord[]>([])
const mockOrders = ref<TransferOrderRecord[]>([])
const statusFilter = ref<'' | 'IN_TRANSIT' | 'COMPLETED' | 'CANCELLED'>('')
/** 在途滞留筛选（小时；空 = 不筛，real 走 olderThanHours 服务端查询） */
const staleHours = ref<number | undefined>(undefined)
const orders = computed(() => {
  const all = realMode ? realOrders.value : mockOrders.value
  let list = statusFilter.value ? all.filter((o) => o.status === statusFilter.value) : all
  if (!realMode && staleHours.value !== undefined) {
    const cutoff = Date.now() - staleHours.value * 3600_000
    list = list.filter(
      (o) => o.status === 'IN_TRANSIT' && o.createdAt && Date.parse(o.createdAt) <= cutoff,
    )
  }
  return list
})
const TRANSFER_STATUS_LABELS: Record<string, string> = {
  IN_TRANSIT: '在途',
  COMPLETED: '已完成',
  CANCELLED: '已取消',
}
let mockOrderSeq = 0

function errorText(error: unknown): string {
  return pageErrorText(error)
}

function sourceLabel(row: AdjustableInventoryRow): string {
  const batch = row.batchNo ? ` · 批次 ${row.batchNo}` : ''
  return `${row.sku} · ${row.locationCode}${batch} · ${QUALITY_LABELS[row.quality] ?? row.quality} · 可用 ${row.qtyAvailable}`
}

async function loadReal() {
  const isCurrentLoadReal = loadRealSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    pageError.value = '会话上下文缺失：会话装配无当前仓 warehouseId（请重新登录），无法加载移库数据'
    return
  }
  const client = getApiClient()
  // 深挖三十轮：目录/库存行/台账分面，库存行选择器逐页拉全（固定 200 丢 total）
  const mainErrors: string[] = []
  const fetchAllStock = async () => {
    const items: Awaited<ReturnType<typeof listWmsLocationStock>>['items'] = []
    let total = Number.POSITIVE_INFINITY
    for (let pageNo = 0; items.length < total; pageNo += 1) {
      const page = await listWmsLocationStock(client, {
        warehouseId,
        page: pageNo,
        size: 200,
      })
      total = page.total
      items.push(...page.items)
      if (page.items.length === 0) break
    }
    return items
  }
  const [customers, products, locations, stockItems, transfers] = await Promise.all([
    listWmsCustomers(client).catch((error: unknown) => {
      setDirectoryError('customers', `客户目录加载失败：${errorText(error)}`)
      return null
    }),
    listWmsProducts(client, warehouseId).catch((error: unknown) => {
      setDirectoryError('products', `产品目录加载失败：${errorText(error)}`)
      return null
    }),
    listWmsLocations(client, warehouseId).catch((error: unknown) => {
      setDirectoryError('locations', `库位目录加载失败：${errorText(error)}`)
      return null
    }),
    fetchAllStock().catch((error: unknown) => {
      mainErrors.push(`库存行加载失败：${errorText(error)}`)
      return null
    }),
    listWmsTransfers(client, warehouseId, statusFilter.value || undefined, staleHours.value).catch(
      (error: unknown) => {
        mainErrors.push(`移库台账加载失败：${errorText(error)}`)
        return null
      },
    ),
  ])
  if (!isCurrentLoadReal()) return
  if (customers) {
    customerDirectory.value = customerCodeDirectory(customers)
    setDirectoryError('customers', null)
  }
  if (products) {
    skuDirectory.value = productSkuDirectory(products)
    setDirectoryError('products', null)
  }
  if (locations) {
    locationEntries.value = locations
    setDirectoryError('locations', null)
  }
  const locationById = new Map(locationEntries.value.map((l) => [l.id, l]))
  if (stockItems) {
    realRows.value = stockItems.map((dto) =>
      adjustableRowFromLocationStock(
        locationStockFromDto(dto, {
          customerCodeById: customerDirectory.value,
          skuByProductId: skuDirectory.value,
          locationById,
        }),
      ),
    )
  }
  if (transfers) {
    realOrders.value = (Array.isArray(transfers) ? transfers : []).map((dto) =>
      transferOrderFromDto(dto, {
        customerCodeById: customerDirectory.value,
        skuByProductId: skuDirectory.value,
        locationCodeById: locationCodeDirectory(locationEntries.value),
      }),
    )
  }
  pageError.value = mainErrors.length ? `移库数据加载失败：${mainErrors.join('；')}` : ''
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

async function cancelOrder(order: TransferOrderRecord) {
  if (submitting.value) return
  try {
    await confirmBox(
      `确认取消移库单 ${order.docNo ?? `#${order.id}`}？在途量 ${order.qty} 将全量退回源库存行。`,
      '取消移库确认',
      {
        testId: 'wms-transfer-cancel-dialog',
        confirmButtonText: '确定取消',
        cancelButtonText: '返回',
      },
    )
  } catch {
    return
  }
  submitting.value = true
  try {
    const dto = await cancelWmsTransfer(getApiClient(), order.id)
    const cancelled = transferOrderFromDto(dto, {
      customerCodeById: customerDirectory.value,
      skuByProductId: skuDirectory.value,
      locationCodeById: locationCodeDirectory(locationEntries.value),
    })
    if (pendingOrder.value?.id === order.id) pendingOrder.value = null
    pageError.value = ''
    resultText.value = `移库单 ${cancelled.docNo ?? `#${cancelled.id}`} 已取消，在途量已退回源库存行`
    ElMessage.success(resultText.value)
    await loadReal()
  } catch (error) {
    pageError.value = `移库取消失败（移库单 #${order.id} 仍在途）：${errorText(error)}`
  } finally {
    submitting.value = false
  }
}

function queryStale() {
  if (staleHours.value !== undefined && staleHours.value < 0) {
    pageError.value = '滞留小时数不能为负'
    return
  }
  if (realMode) void loadReal()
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
  // 深挖三十轮：两段式 pending 存在时禁用新建入口，只留重试完成/取消在途单
  if (pendingOrder.value) {
    pageError.value = `移库单 #${pendingOrder.value.id} 在途未完成：请先重试完成或取消该单，再新建移库`
    return
  }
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
      v-if="pageError || directoryError"
      :title="[pageError, directoryError].filter(Boolean).join('；')"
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
          :disabled="pendingOrder !== null"
          data-testid="wms-transfer-submit"
          @click="submitTransfer"
        >
          执行移库
        </el-button>
        <span v-if="pendingOrder" class="note" data-testid="wms-transfer-pending-note">
          在途移库单 #{{ pendingOrder.id }} 未完成：新建已禁用，请重试完成或取消该单
        </span>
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
      <div
        style="display: flex; gap: 12px; flex-wrap: wrap; align-items: center; margin-bottom: 12px"
      >
        <el-select
          v-model="statusFilter"
          placeholder="全部状态"
          clearable
          style="width: 180px"
          data-testid="wms-transfer-status-filter"
        >
          <el-option label="在途" value="IN_TRANSIT" />
          <el-option label="已完成" value="COMPLETED" />
          <el-option label="已取消" value="CANCELLED" />
        </el-select>
        <el-input-number
          v-model="staleHours"
          :min="0"
          placeholder="滞留超过（小时）"
          style="width: 200px"
          data-testid="wms-transfer-stale-hours-input"
        />
        <el-button data-testid="wms-transfer-stale-query" @click="queryStale">滞留筛选</el-button>
      </div>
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
        <el-table-column label="处置" width="220">
          <template #default="{ row }">
            <template v-if="row.status === 'IN_TRANSIT'">
              <el-button
                size="small"
                type="warning"
                :loading="submitting"
                :data-testid="`wms-transfer-row-complete-${row.id}`"
                @click="completeOrder(row)"
                >完成移库</el-button
              >
              <el-button
                v-if="realMode"
                size="small"
                type="danger"
                plain
                :loading="submitting"
                :data-testid="`wms-transfer-row-cancel-${row.id}`"
                @click="cancelOrder(row)"
                >取消移库</el-button
              >
            </template>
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

<style scoped>
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
}

/* ui/redesign 全页收敛（2026-12-31，按 Kite 设计+设计语言，只改样式）：
   页标题深蓝加粗、次级文字统一、工具栏/筛选行距、错误与空状态呈现、
   表格数字等宽；全局元素层见 styles/tokens.css。 */
.page-title{color:var(--fs-navy-900);font-weight:800;letter-spacing:.01em}
.section-title,.guide-title,.expand-title,.cat-title{color:var(--fs-navy-900);font-weight:700}
.note,.hint,.muted,.form-note,.field-note,.formula-note,.scope-note,.fee-note,.page-note{color:var(--fs-text-secondary)}
.toolbar,.filter-row,.filter-form,.page-head{row-gap:8px}
.load-error,.dialog-error,.list-error,.submit-error,.dialog-alert,.page-alert,.warning,.notice{border-radius:var(--fs-radius-panel)}
.stat-card,.dashboard-card,.result-panel,.guide-panel,.destroy-panel{border-radius:var(--fs-radius-card)}
.tbl,.detail{font-variant-numeric:tabular-nums}
.pager{margin-top:14px}
.tag-gap{margin-left:6px}

/* WMS 扫码站（设计语言：大输入/大点击目标/结果大字，行高52） */
.station,.scan-row,.gate-form{font-size:15px}
.station .el-input__wrapper,.scan-row .el-input__wrapper,.gate-form .el-input__wrapper{min-height:52px;border-radius:14px!important}
.station .el-input__inner,.scan-row .el-input__inner{font-size:18px;font-weight:600;letter-spacing:.02em}
.station .el-button,.scan-row .el-button,.bottom-bar .el-button{min-height:48px;padding:0 24px;font-size:15px}
.progress{font-size:17px;font-weight:700;color:var(--fs-navy-900);font-variant-numeric:tabular-nums}
.result-panel{background:#e6f4ec;border:1px solid #bfe3cf;color:var(--fs-success);padding:14px 18px;font-weight:600}
.blocker{color:var(--fs-exception);font-weight:700}
.bottom-bar{position:sticky;bottom:0;background:rgb(255 255 255/92%);backdrop-filter:blur(var(--fs-glass-blur));padding:12px 0;z-index:5}
.line-location{font-weight:700;color:var(--fs-navy-900)}
</style>
