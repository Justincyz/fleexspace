<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  ApiError,
  customerCodeDirectory,
  feeDocState,
  getApiClient,
  getMachine,
  getWmsInboundOrderDetail,
  inboundDetailToOrder,
  inboundDiscrepanciesFromDetail,
  inboundOrderFromDto,
  INBOUND_STATUS_TO_API,
  isRealApiMode,
  listWmsCustomers,
  listWmsInboundOrders,
  listWmsProducts,
  MOCK_DISCREPANCIES,
  MOCK_INBOUND_ORDERS,
  orderForecastQty,
  orderPutawayQty,
  orderReceivedQty,
  productSkuDirectory,
  receivingBlockers,
  resolveApiConfig,
  submitReceiving,
  type DiscrepancyRecord,
  type InboundOrderRecord,
} from '@fleex/shared'
import { session } from '../session'

/**
 * 收货页（第 3 波 #19）：按入库单收货，实收/预报预填。
 * - 新品未维护 → 收货拦截，显式提示去向（新品维护门，不静默卡单）；
 * - 少收 → 差异记录 + 补收队列（与 OMS 入库单详情同源双端可见），按实收计费；
 * - 超收 → 双闸：仓库超收开关（默认关）+ 收货员二次确认。
 *
 * 联调轮（real 模式）：本页上方入库单列表数据源走真实端点
 * GET /api/wms/inbound-orders?warehouseId=&status=（契约 WMS v1.0.2，联调缺口①销项），
 * 客户代码经 GET /api/wms/customers 目录回填；状态筛选在 real 模式映射为后端枚举名
 * 作为 status 参数下发，mock 模式为本地过滤。收货登记等作业动作本轮不接，仍走本地
 * 口径（submitReceiving）。mock 模式行为不变。
 *
 * 行级数据接线（§16.8 前端侧销项）：选中单据时改取入库详情端点
 * GET /api/wms/inbound-orders/{id}?warehouseId=（WMS v1.0.4）——明细行三量
 * （预报/实收/已上架）回填列表行与收货录入区，差异/补收记录行同源呈现；
 * 详情加载失败落页内错误区（wms-receiving-detail-error）明示。入库行 DTO 只有
 * productId、无 SKU：目录端点接线包（2026-12-08，契约 WMS v1.0.12，后端
 * §35）起 SKU 列经产品目录 GET /api/wms/products 回填呈现，目录未命中时
 * 才如实回落数值 ID。
 *
 * 仓库上下文统一（WMS 各页 real 模式仓库上下文统一包）：当前仓数字 ID 以
 * 会话装配下发的 WarehouseOption.id 为真源（§48 换标页同口径推广），装配
 * 缺失时回落联调静态上下文（既有壳层口径），皆无则落既有「联调上下文
 * 缺失」错误区、不回落本地表；壳层切仓即以新仓 ID 重载列表。mock 语义不变。
 */
const realMode = isRealApiMode()

/** 壳层当前仓（与顶栏仓库切换器同状态） */
const currentWarehouse = computed(() =>
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode),
)
/** 当前仓数字 ID：装配下发 id → 联调静态上下文（既有口径），皆无则 undefined */
const currentWarehouseId = computed<number | undefined>(
  () => currentWarehouse.value?.id ?? resolveApiConfig().context.warehouseId,
)
const orders = ref<InboundOrderRecord[]>(
  realMode ? [] : MOCK_INBOUND_ORDERS.map((o) => ({ ...o, lines: o.lines.map((l) => ({ ...l })) })),
)
const discrepancies = ref<DiscrepancyRecord[]>(
  realMode ? [] : MOCK_DISCREPANCIES.map((d) => ({ ...d })),
)
/** real 模式详情端点回的差异行（按选中单据整单替换，与本地作业产生的差异行分开保管） */
const detailDiscrepancies = ref<DiscrepancyRecord[]>([])
/** real 模式列表 DTO 的数值 ID 索引（单号 → id，详情端点寻址用；页面 Record 不带数值 ID） */
const idByCode = ref<Map<string, number>>(new Map())
/** real 模式客户目录（列表加载时留存，详情映射回填客户代码用） */
const customerDirectory = ref<Map<number, string>>(new Map())
/** real 模式产品目录（productId → SKU，详情行与差异行 SKU 回填用） */
const skuDirectory = ref<Map<number, string>>(new Map())

const statusFilter = ref('')
const STATUS_FILTER_OPTIONS = getMachine('inboundOrder').states.map((s) => ({
  code: s.code,
  label: s.label,
}))
/** mock 模式本地过滤；real 模式列表已由服务端按 status 参数筛选，直供呈现 */
const visibleOrders = computed<InboundOrderRecord[]>(() =>
  realMode
    ? orders.value
    : orders.value.filter((o) => !statusFilter.value || o.status === statusFilter.value),
)

/** 状态机内取标签；状态机外状态（后端待审核/驳回/取消等）回落原文码呈现，不硬套 */
function inboundStatusText(status: string): string {
  return getMachine('inboundOrder').states.find((s) => s.code === status)?.label ?? status
}

const loadError = ref('')
async function loadOrders() {
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    loadError.value = '联调上下文缺失：未配置 warehouseId（VITE_WAREHOUSE_ID），无法加载入库单列表'
    return
  }
  const client = getApiClient()
  try {
    const [dtos, customers, products] = await Promise.all([
      listWmsInboundOrders(
        client,
        warehouseId,
        statusFilter.value ? INBOUND_STATUS_TO_API[statusFilter.value] : undefined,
      ),
      listWmsCustomers(client).catch(() => []),
      listWmsProducts(client, warehouseId).catch(() => []),
    ])
    const directory = customerCodeDirectory(customers)
    customerDirectory.value = directory
    skuDirectory.value = productSkuDirectory(products)
    idByCode.value = new Map(dtos.map((dto) => [dto.docNo, dto.id]))
    orders.value = dtos.map((dto) =>
      inboundOrderFromDto(dto, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: directory,
      }),
    )
    loadError.value = ''
  } catch (error) {
    const text = error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
    loadError.value = `入库单列表加载失败：${text}`
  }
}

onMounted(() => {
  if (realMode) void loadOrders()
})

/** 壳层切仓 → 以新仓装配 ID 重载列表（real；mock 语义不变） */
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode) void loadOrders()
  },
)

function onStatusFilterChange() {
  if (realMode) void loadOrders()
}

const selectedCode = ref('')
const selected = computed(() => orders.value.find((o) => o.code === selectedCode.value))
const inputs = reactive<Record<string, number>>({})
const overageAllowed = ref(false) // 仓库设置开关，默认关（WP-04 口径）
const secondConfirmed = ref(false)

const blockers = computed(() => (selected.value ? receivingBlockers(selected.value) : []))
const fee = computed(() => (selected.value ? feeDocState(selected.value) : null))
const orderDiscrepancies = computed(() => [
  ...discrepancies.value.filter((d) => d.inboundOrderCode === selectedCode.value),
  ...detailDiscrepancies.value.filter((d) => d.inboundOrderCode === selectedCode.value),
])

function prefillInputs(order: InboundOrderRecord) {
  for (const k of Object.keys(inputs)) delete inputs[k]
  for (const line of order.lines) inputs[line.sku] = line.receivedQty || line.forecastQty
}

function pick(code: string) {
  selectedCode.value = code
  secondConfirmed.value = false
  if (selected.value) prefillInputs(selected.value)
  if (realMode) void loadDetail(code)
}

/** real 模式详情加载失败明示区（404 NOT_FOUND 等错误码 + 后端文案原文） */
const detailError = ref('')
async function loadDetail(code: string) {
  const warehouseId = currentWarehouseId.value
  const id = idByCode.value.get(code)
  if (warehouseId === undefined || id === undefined) return
  try {
    const detail = await getWmsInboundOrderDetail(getApiClient(), id, warehouseId)
    const idx = orders.value.findIndex((o) => o.code === code)
    if (idx >= 0) {
      const merged = inboundDetailToOrder(detail, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: customerDirectory.value,
        skuByProductId: skuDirectory.value,
      })
      orders.value[idx] = merged
      if (selectedCode.value === code) prefillInputs(merged)
    }
    detailDiscrepancies.value = inboundDiscrepanciesFromDetail(detail, {
      customerCode:
        customerDirectory.value.get(detail.order.customerId) ?? String(detail.order.customerId),
      skuByProductId: skuDirectory.value,
    })
    detailError.value = ''
  } catch (error) {
    const text = error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
    detailError.value = `入库单详情加载失败：${text}`
  }
}

function doSubmit() {
  if (!selected.value) return
  const res = submitReceiving(selected.value, inputs, {
    overageAllowed: overageAllowed.value,
    secondConfirmed: secondConfirmed.value,
  })
  if (!res.ok) {
    for (const e of res.errors) ElMessage.error(e)
    return
  }
  const idx = orders.value.findIndex((o) => o.code === res.order.code)
  if (idx >= 0) orders.value[idx] = res.order
  discrepancies.value.push(...res.discrepancies)
  const shortage = res.discrepancies.filter((d) => d.kind === 'shortage').length
  const overage = res.discrepancies.filter((d) => d.kind === 'overage').length
  if (shortage) {
    ElMessage.warning(
      `收货完成，生成少收差异 ${shortage} 条并进入补收队列（OMS 客户侧同步可见），按实收计费`,
    )
  }
  if (overage) {
    ElMessage.warning(
      `超收已按双闸放行：生成 OVERAGE 差异记录 ${overage} 条入队（异常标记，OMS 客户侧同步可见）`,
    )
  }
  if (!res.discrepancies.length) {
    ElMessage.success('收货完成')
  }
}
</script>

<template>
  <div>
    <h2 class="page-title">收货（{{ session.currentWarehouseCode }}）</h2>
    <el-form inline class="filter-form">
      <el-form-item label="状态筛选">
        <el-select
          v-model="statusFilter"
          data-testid="wms-receiving-status-filter"
          placeholder="全部状态"
          clearable
          style="width: 200px"
          @change="onStatusFilterChange"
        >
          <el-option
            v-for="opt in STATUS_FILTER_OPTIONS"
            :key="opt.code"
            :label="opt.label"
            :value="opt.code"
          />
        </el-select>
      </el-form-item>
    </el-form>
    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      :title="loadError"
      data-testid="wms-receiving-error"
      class="load-error"
    />
    <el-alert
      v-if="detailError"
      type="error"
      :closable="false"
      :title="detailError"
      data-testid="wms-receiving-detail-error"
      class="load-error"
    />
    <el-table
      data-testid="wms-receiving-table"
      :data="visibleOrders"
      border
      highlight-current-row
      @current-change="(r: InboundOrderRecord) => r && pick(r.code)"
    >
      <el-table-column prop="code" label="入库单号" width="150" />
      <el-table-column prop="customerCode" label="客户" width="100" />
      <el-table-column prop="trackingNo" label="跟踪号" min-width="160" />
      <!-- 预计到达：服务端字段三端同源（WMS v1.0.25），未申报呈现 — -->
      <el-table-column label="预计到达" width="110">
        <template #default="{ row }">{{ row.expectedArrivalDate || '—' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="130">
        <template #default="{ row }">{{ inboundStatusText(row.status) }}</template>
      </el-table-column>
      <el-table-column label="预报/实收/已上架" width="170">
        <template #default="{ row }">
          {{ orderForecastQty(row) }} / {{ orderReceivedQty(row) }} / {{ orderPutawayQty(row) }}
        </template>
      </el-table-column>
    </el-table>

    <div v-if="selected" class="detail">
      <h3 class="section-title">收货录入 · {{ selected.code }}</h3>
      <el-alert
        v-if="blockers.length"
        type="error"
        :closable="false"
        :title="`新品维护门：${blockers.join('、')} 首入仓未做新品维护，收货拦截（单据停在已提交）。请先到「新品维护」页录入实测尺寸/重量`"
      />
      <el-table :data="selected.lines" border data-testid="wms-receiving-lines-table">
        <el-table-column prop="sku" label="SKU" min-width="200" />
        <el-table-column prop="forecastQty" label="预报数量" width="100" />
        <el-table-column label="实收数量" width="180">
          <template #default="{ row }">
            <el-input-number
              v-model="inputs[row.sku]"
              :min="0"
              :data-testid="`wms-receiving-row-qty-input-${row.sku}`"
            />
          </template>
        </el-table-column>
      </el-table>
      <el-form inline class="gate-form">
        <el-form-item label="仓库超收开关">
          <el-switch v-model="overageAllowed" data-testid="wms-receiving-overage-switch" />
          <span class="note">默认关；超收须开关开启 + 二次确认（双闸）</span>
        </el-form-item>
        <el-form-item label="超收二次确认">
          <el-checkbox v-model="secondConfirmed" data-testid="wms-receiving-overage-confirm"
            >已核对超收数量</el-checkbox
          >
        </el-form-item>
        <el-form-item>
          <el-button type="primary" data-testid="wms-receiving-submit" @click="doSubmit"
            >提交收货</el-button
          >
        </el-form-item>
      </el-form>
      <el-alert v-if="fee" type="info" :closable="false" :title="fee.note" />
      <div v-if="orderDiscrepancies.length" class="disc">
        <h4 class="section-title">
          差异记录与队列（少收差异与补收队列 / 超收 OVERAGE 记录，与 OMS 同源双端可见）
        </h4>
        <el-table :data="orderDiscrepancies" border data-testid="wms-receiving-discrepancy-table">
          <el-table-column prop="id" label="差异编号" width="180" />
          <el-table-column prop="sku" label="SKU" min-width="180" />
          <el-table-column label="类型" width="80">
            <template #default="{ row }">{{ row.kind === 'overage' ? '超收' : '少收' }}</template>
          </el-table-column>
          <el-table-column prop="forecastQty" label="预报" width="80" />
          <el-table-column prop="receivedQty" label="实收" width="80" />
          <el-table-column prop="diffQty" label="差异量" width="90" />
          <el-table-column label="状态" width="170">
            <template #default="{ row }">
              {{
                row.status === 'pending_topup'
                  ? '待补收（队列中）'
                  : row.status === 'overage_pending'
                    ? '超收待确认（队列中）'
                    : row.status === 'closed_topup'
                      ? '已关闭（补收完成）'
                      : '已关闭（客户确认）'
              }}
            </template>
          </el-table-column>
        </el-table>
      </div>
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
.filter-form {
  margin-bottom: 4px;
}
.load-error {
  margin-bottom: 12px;
}
.gate-form {
  margin-top: 14px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-left: 8px;
}
</style>
