<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  channelName,
  createManualWave,
  customerCodeDirectory,
  getApiClient,
  getWmsOutboundOrderDetail,
  isRealApiMode,
  listWmsCustomers,
  listWmsOutboundOrders,
  listWmsProcessingQueue,
  MOCK_OUTBOUND_ORDERS,
  statusLabel,
  WMS_STATUS_TO_API,
  wmsOutboundDetailToRow,
  wmsProcessingQueue,
  wmsQueueRowFromDto,
  type OutboundOrderRecord,
  type WmsQueueRow,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadListsSeq = useRequestSeq()

/**
 * WMS 一件代发待处理列表（第 4 波 #28）+ 已出库列表（#33，initialTab=shipped）：
 * 状态页签计数、多维筛选、批量手工建波（截单中硬排除）、停用客户标记列；
 * 已出库：分区在出库完成时定格呈现。
 *
 * 联调轮（real 模式）：处理队列走真实端点 GET /api/wms/outbound-orders/processing-queue
 * （warehouseId 当前仓数字 ID 口径见下方仓库上下文统一注），客户代码经 GET /api/wms/customers 目录回填，
 * 停用标记与提示原文由服务端 WmsOrderView 透传。已出库页签走 GET /api/wms/outbound-orders
 * ?status=SHIPPED（WMS 契约 v1.0.3，联调缺口③销项）：响应与队列同构、共用同一映射，
 * 停用标记透传口径与队列页一致。列表加载失败落页内错误区（wms-outbound-pending-error）
 * 明示；批量建波等作业动作本轮不接（按钮禁用）。mock 模式行为不变。
 *
 * 行级数据接线（§16.8 前端侧销项）：real 模式列表行可展开，展开时取详情端点
 * GET /api/wms/outbound-orders/{id}?warehouseId=（WMS v1.0.4，响应 WmsOrderDetailView）——
 * 明细行（数量/已锁定）与包裹行（重量/尺寸/状态）在展开区真实呈现，停用标记随详情
 * 同源透传；详情加载失败落同一错误区明示并在展开区留痕。
 */
const props = defineProps<{ initialTab?: 'processing' | 'shipped' }>()
const realMode = isRealApiMode()
const warehouseCode = computed(() => session.currentWarehouseCode)
/**
 * 当前仓数字 ID（仓库上下文统一包，§48 换标页同口径推广）：会话装配下发的
 * WarehouseOption.id 为真源，装配缺失时回落会话上下文（既有壳层口径），
 * 皆无则 undefined（real 落既有「会话上下文缺失」口径、不回落本地表）；
 * 壳层切仓即以新仓 ID 重载队列与已出库列表。mock 语义不变。
 */
const currentWarehouseId = computed<number | undefined>(() => sessionContext().warehouseId)
const orders = ref<OutboundOrderRecord[]>(
  realMode
    ? []
    : MOCK_OUTBOUND_ORDERS.map((o) => ({ ...o, lines: o.lines.map((l) => ({ ...l })) })),
)
const queue = computed(() => wmsProcessingQueue(orders.value, warehouseCode.value))
/** real 模式队列行（服务端 WmsOrderView 映射后） */
const realRows = ref<WmsQueueRow[]>([])
/** real 模式已出库行（GET /api/wms/outbound-orders?status=SHIPPED 映射后） */
const realShippedRows = ref<WmsQueueRow[]>([])
/** real 模式列表加载失败明示区（错误码 + 后端文案原文） */
const loadError = ref('')
/** 深挖二十二轮：客户目录失败独立收集落既有错误区，刷新失败保留旧目录 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}

/** real 模式客户目录（挂载时留存，详情映射回填客户代码用） */
const customerDirectory = ref<Map<number, string>>(new Map())
/** real 模式行级详情缓存（单号 → 详情映射行，展开时按需拉取、拉过不重复拉） */
const detailRows = ref<Record<string, WmsQueueRow>>({})
/** real 模式详情加载失败留痕（单号 → 错误文案，展开区内呈现） */
const detailFailed = ref<Record<string, string>>({})

function detailLines(code: string) {
  return detailRows.value[code]?.lines ?? []
}
function detailParcels(code: string) {
  return detailRows.value[code]?.parcels ?? []
}

/** 展开行时按需拉详情端点（处理中与已出库行同口径，warehouseId 仓库维度守卫在服务端） */
async function onExpandChange(row: WmsQueueRow, expandedRows: WmsQueueRow[]) {
  if (!realMode) return
  if (!expandedRows.some((r) => r.code === row.code)) return
  if (detailRows.value[row.code] || detailFailed.value[row.code]) return
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) return
  try {
    const dto = await getWmsOutboundOrderDetail(getApiClient(), row.id, warehouseId)
    detailRows.value = {
      ...detailRows.value,
      [row.code]: wmsOutboundDetailToRow(dto, {
        warehouseCode: warehouseCode.value,
        customerCodeById: customerDirectory.value,
      }),
    }
  } catch (error) {
    const text = pageErrorText(error)
    detailFailed.value = { ...detailFailed.value, [row.code]: text }
    loadError.value = `出库单详情加载失败：${text}`
  }
}

/** real 模式队列 + 已出库双列表回读（挂载与壳层切仓共用；切仓先清行级详情缓存防跨仓串面） */
async function loadLists() {
  const isCurrentLoadLists = loadListsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) return
  detailRows.value = {}
  detailFailed.value = {}
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    ElMessage.error('会话上下文缺失：会话装配无当前仓 warehouseId（请重新登录），无法加载处理队列')
    return
  }
  const client = getApiClient()
  const customers = await listWmsCustomers(client).catch((error: unknown) => {
    setDirectoryError('customers', `客户目录加载失败：${pageErrorText(error)}`)
    return null
  })
  if (!isCurrentLoadLists()) return
  if (customers) {
    customerDirectory.value = customerCodeDirectory(customers)
    setDirectoryError('customers', null)
  }
  const directory = customerDirectory.value
  try {
    const dtos = await listWmsProcessingQueue(client, warehouseId)
    if (!isCurrentLoadLists()) return
    realRows.value = dtos.map((dto) =>
      wmsQueueRowFromDto(dto, { warehouseCode: warehouseCode.value, customerCodeById: directory }),
    )
  } catch (error) {
    if (!isCurrentLoadLists()) return
    const text = pageErrorText(error)
    loadError.value = `处理队列加载失败：${text}`
    ElMessage.error(loadError.value)
  }
  try {
    const shippedDtos = await listWmsOutboundOrders(client, warehouseId, WMS_STATUS_TO_API.shipped)
    if (!isCurrentLoadLists()) return
    realShippedRows.value = shippedDtos.map((dto) =>
      wmsQueueRowFromDto(dto, { warehouseCode: warehouseCode.value, customerCodeById: directory }),
    )
  } catch (error) {
    if (!isCurrentLoadLists()) return
    const text = pageErrorText(error)
    loadError.value = `已出库列表加载失败：${text}`
    ElMessage.error(loadError.value)
  }
}

onMounted(() => {
  void loadLists()
})

/** 壳层切仓 → 以新仓装配 ID 重载双列表（real；mock 语义不变） */
watch(warehouseCode, () => {
  void loadLists()
})

const tab = ref(props.initialTab === 'shipped' ? 'shipped' : 'all')
const TABS = [
  { key: 'all', label: '全部处理中' },
  { key: 'pending', label: '待处理' },
  { key: 'picking', label: '拣货中' },
  { key: 'pending_review', label: '待复核' },
  { key: 'pending_outbound', label: '待出库' },
  { key: 'shipped', label: '已出库' },
] as const
const shippedRows = computed<WmsQueueRow[]>(() =>
  realMode
    ? realShippedRows.value
    : orders.value
        .filter((o) => o.warehouseCode === warehouseCode.value && o.wmsStatus === 'shipped')
        .map((o) => ({ ...o, customerDisabled: false, customerDisabledNotice: null })),
)
/** 当前模式下的处理中行集（mock 由本地单据推导，real 由服务端队列直供） */
const activeRows = computed<WmsQueueRow[]>(() => (realMode ? realRows.value : queue.value))
const counts = computed(() => {
  const c: Record<string, number> = {
    all: activeRows.value.length,
    shipped: shippedRows.value.length,
  }
  for (const t of TABS.slice(1, 5)) {
    c[t.key] = activeRows.value.filter((r) => r.wmsStatus === t.key).length
  }
  return c
})
const filterCustomer = ref('')
const filterChannel = ref('')
/**
 * 深挖三十轮：real 渠道筛选选项由当前行集 distinct 渠道码派生，
 * 不再呈 mock 渠道码静默筛空表；mock 保持演示渠道集。
 */
const channelOptions = computed(() => {
  if (!realMode) {
    return [
      { label: '辰狮 USPS', value: 'ch-chenshi-usps' },
      { label: '鲸达通 GOFO', value: 'ch-jdt-gofo' },
      { label: '无需物流服务', value: 'ch-no-service' },
    ]
  }
  const codes = [
    ...new Set(
      [...realRows.value, ...realShippedRows.value].map((r) => r.channelCode).filter((c) => c),
    ),
  ].sort()
  return codes.map((code) => ({ label: channelName(code), value: code }))
})
watch(channelOptions, (options) => {
  if (
    realMode &&
    filterChannel.value &&
    options.length > 0 &&
    !options.some((o) => o.value === filterChannel.value)
  ) {
    filterChannel.value = ''
  }
})
const visible = computed<WmsQueueRow[]>(() => {
  if (tab.value === 'shipped') return shippedRows.value
  return activeRows.value.filter(
    (r) =>
      (tab.value === 'all' || r.wmsStatus === tab.value) &&
      (!filterCustomer.value || r.customerCode.includes(filterCustomer.value)) &&
      (!filterChannel.value || r.channelCode === filterChannel.value),
  )
})

const selectedCodes = ref<string[]>([])
function onSelectionChange(rows: WmsQueueRow[]) {
  selectedCodes.value = rows.map((r) => r.code)
}

function batchManualWave() {
  if (selectedCodes.value.length === 0) return ElMessage.error('请先勾选订单')
  const res = createManualWave(
    orders.value,
    selectedCodes.value,
    `W${Date.now().toString().slice(-9)}`,
    null,
  )
  if (!res.ok || !res.wave) return ElMessage.error(res.message)
  orders.value = res.orders
  ElMessage.success(res.message)
}
</script>

<template>
  <div>
    <h2 class="page-title">{{ tab === 'shipped' ? '已出库列表' : '一件代发 · 待处理' }}</h2>
    <el-alert
      v-if="loadError || directoryError"
      :title="[loadError, directoryError].filter(Boolean).join('；')"
      type="error"
      show-icon
      class="load-error"
      data-testid="wms-outbound-pending-error"
      @close="loadError = ''"
    />
    <el-tabs v-model="tab" data-testid="wms-outbound-pending-tabs">
      <el-tab-pane
        v-for="t in TABS"
        :key="t.key"
        :data-testid="`wms-outbound-pending-tab-${t.key}`"
        :name="t.key"
        :label="`${t.label}（${counts[t.key] ?? 0}）`"
      />
    </el-tabs>
    <div v-if="tab !== 'shipped'" class="toolbar">
      <el-input
        v-model="filterCustomer"
        placeholder="按客户代码筛选"
        style="width: 180px"
        data-testid="wms-outbound-pending-customer-filter"
      />
      <el-select
        v-model="filterChannel"
        placeholder="按渠道筛选"
        clearable
        style="width: 220px"
        data-testid="wms-outbound-pending-channel-select"
      >
        <el-option
          v-for="opt in channelOptions"
          :key="opt.value"
          :label="opt.label"
          :value="opt.value"
        />
      </el-select>
      <el-button
        type="primary"
        :disabled="realMode"
        data-testid="wms-outbound-pending-batch-wave"
        @click="batchManualWave"
        >批量生成手工波次</el-button
      >
      <span class="note">{{
        realMode
          ? '真实模式：本轮仅接队列列表，建波等作业动作留下轮'
          : '截单处理中订单硬排除：不可入波（与后端四路排除一致）'
      }}</span>
    </div>
    <el-table
      :data="visible"
      border
      data-testid="wms-outbound-pending-table"
      @selection-change="onSelectionChange"
      @expand-change="onExpandChange"
    >
      <el-table-column v-if="realMode" type="expand" width="46">
        <template #default="{ row }">
          <div class="expand-detail" :data-testid="`wms-outbound-pending-expand-${row.code}`">
            <template v-if="detailRows[row.code]">
              <h4 class="expand-title">明细行</h4>
              <el-table
                :data="detailLines(row.code)"
                border
                size="small"
                :data-testid="`wms-outbound-pending-detail-lines-${row.code}`"
              >
                <el-table-column prop="sku" label="SKU" min-width="200" />
                <el-table-column prop="qty" label="数量" width="90" />
                <el-table-column prop="lockedQty" label="已锁定" width="90" />
              </el-table>
              <h4 class="expand-title">包裹行</h4>
              <el-table
                :data="detailParcels(row.code)"
                border
                size="small"
                :data-testid="`wms-outbound-pending-detail-parcels-${row.code}`"
              >
                <el-table-column prop="parcelNo" label="包裹序号" width="90" />
                <el-table-column prop="weightKg" label="重量(kg)" width="100" />
                <el-table-column label="尺寸(cm)" min-width="170">
                  <template #default="{ row: parcel }">
                    {{ parcel.lengthCm ?? '-' }} × {{ parcel.widthCm ?? '-' }} ×
                    {{ parcel.heightCm ?? '-' }}
                  </template>
                </el-table-column>
                <el-table-column prop="trackingNo" label="跟踪号" min-width="150">
                  <template #default="{ row: parcel }">{{ parcel.trackingNo ?? '-' }}</template>
                </el-table-column>
                <el-table-column label="状态" width="110">
                  <template #default="{ row: parcel }">
                    {{
                      parcel.status === 'shipped'
                        ? '已出库'
                        : parcel.status === 'removed'
                          ? '已回架（截单）'
                          : '待出库'
                    }}
                  </template>
                </el-table-column>
              </el-table>
            </template>
            <p v-else-if="detailFailed[row.code]" class="note">
              详情加载失败：{{ detailFailed[row.code] }}
            </p>
            <p v-else class="note">详情加载中…</p>
          </div>
        </template>
      </el-table-column>
      <el-table-column v-if="tab !== 'shipped'" type="selection" width="46" />
      <el-table-column prop="code" label="出库单号" width="160" />
      <el-table-column prop="customerCode" label="客户" width="110" />
      <el-table-column label="渠道" min-width="170">
        <template #default="{ row }">{{ channelName(row.channelCode) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          {{ row.wmsStatus ? statusLabel('outboundWms', row.wmsStatus) : '-' }}
        </template>
      </el-table-column>
      <el-table-column label="波次" width="130">
        <template #default="{ row }">{{ row.waveCode ?? '未入波次' }}</template>
      </el-table-column>
      <el-table-column v-if="tab === 'shipped'" label="分区（出库定格）" width="130">
        <template #default="{ row }">{{ row.zone ?? '-' }}</template>
      </el-table-column>
      <el-table-column label="标记" min-width="200">
        <template #default="{ row }">
          <el-tag v-if="row.interceptionStatus !== 'NONE'" type="warning">截单处理中</el-tag>
          <el-tag v-if="row.abnormalHold" type="danger">异常挂起</el-tag>
          <el-tag v-if="row.customerDisabled" type="danger">客户已停用</el-tag>
          <span v-if="row.customerDisabledNotice" class="note">{{
            row.customerDisabledNotice
          }}</span>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 12px;
  font-size: 20px;
}
.load-error {
  margin-bottom: 12px;
}
.toolbar {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-bottom: 12px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
}
.expand-detail {
  padding: 4px 16px 12px;
}
.expand-title {
  font-size: 13px;
  margin: 10px 0 6px;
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
