<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  ApiError,
  confirmOverageByCustomer,
  confirmShortageByCustomer,
  createOmsInboundOrder,
  feeDocState,
  getApiClient,
  isRealApiMode,
  listSelectableProducts,
  MOCK_DISCREPANCIES,
  MOCK_INBOUND_ORDERS,
  omsInboundSelectableProducts,
  orderInTransitQty,
  resolveApiConfig,
  statusLabel,
  type DiscrepancyRecord,
  type InboundOrderRecord,
  type SelectableProductDto,
} from '@fleex/shared'
import { session } from '../session'

/**
 * 入库预报（第 3 波 #17）：新建/列表/详情（常规入库）。
 * 详情同源呈现 WMS 收货生成的少收差异与补收队列（双端可见），客户可确认少收结案；
 * 产品选择只列已审核产品（驳回产品不得被入库单引用，TC-WP02-004）。
 * 计费设置面接线包（2026-12-08，契约 OMS v1.0.10，后端 §39①）：建单表单
 * 补装柜方式 loadingType——可空选择（打板 PALLETIZED / 地堆 FLOOR_LOADED），
 * 未录入即不选、提交形状为 null（无默认值，与 arrivalType 省略默认 CARTON
 * 有意不同；整柜卸货费 LOADING_TYPE 条件对 null 不命中）。real 模式提交走
 * POST /api/oms/inbound-orders（产品经可选品目录取 productId），失败原文
 * 落弹窗错误区；列表/详情仍为既有 mock 呈现口径（不在本包扩围，如实登记）。
 */
const realMode = isRealApiMode()
const apiContext = resolveApiConfig().context
const account = computed(() => session.result?.profile.account ?? '')
const customerCode = computed(() => session.result?.profile.customerCode ?? '')

/** 装柜方式选项（枚举名与契约 InboundCreate.loadingType 逐字对齐） */
const LOADING_TYPE_OPTIONS = [
  { value: 'PALLETIZED', label: '打板' },
  { value: 'FLOOR_LOADED', label: '地堆' },
] as const

function loadingTypeLabel(value: string | null): string {
  if (value === 'PALLETIZED') return '打板'
  if (value === 'FLOOR_LOADED') return '地堆'
  return '未录入'
}
const orders = ref<InboundOrderRecord[]>(
  MOCK_INBOUND_ORDERS.map((o) => ({ ...o, lines: o.lines.map((l) => ({ ...l })) })),
)
const discrepancies = ref<DiscrepancyRecord[]>(MOCK_DISCREPANCIES.map((d) => ({ ...d })))
const myOrders = computed(() => orders.value.filter((o) => o.customerCode === customerCode.value))
const selectableProducts = computed(() => omsInboundSelectableProducts(customerCode.value))

const selectedCode = ref('')
const selected = computed(() => myOrders.value.find((o) => o.code === selectedCode.value))
const selectedDiscrepancies = computed(() =>
  discrepancies.value.filter((d) => d.inboundOrderCode === selectedCode.value),
)
const selectedFee = computed(() => (selected.value ? feeDocState(selected.value) : null))

function confirmShortage(disc: DiscrepancyRecord) {
  const idx = discrepancies.value.findIndex((d) => d.id === disc.id)
  if (idx >= 0) discrepancies.value[idx] = confirmShortageByCustomer(disc)
  ElMessage.success('已确认少收结案：差异关闭，补收队列同步更新（WMS 侧可见）')
}

function confirmOverage(disc: DiscrepancyRecord) {
  const idx = discrepancies.value.findIndex((d) => d.id === disc.id)
  if (idx >= 0) discrepancies.value[idx] = confirmOverageByCustomer(disc)
  ElMessage.success('已确认超收结案：OVERAGE 差异记录关闭（WMS 侧可见）')
}

// --- 新建预报 -----------------------------------------------------------------
const dialogVisible = ref(false)
const createError = ref('')
const realProducts = ref<SelectableProductDto[]>([])
const form = reactive({
  trackingNo: '',
  boxMark: '',
  expectedArrivalDate: '',
  sku: '',
  qty: 1,
  /** 装柜方式：'' = 未录入（提交 null）；real 模式 productId 经可选品目录解析 */
  loadingType: '' as '' | 'PALLETIZED' | 'FLOOR_LOADED',
  productId: null as number | null,
})

async function openCreate() {
  Object.assign(form, {
    trackingNo: '',
    boxMark: '',
    expectedArrivalDate: '',
    sku: '',
    qty: 1,
    loadingType: '' as '' | 'PALLETIZED' | 'FLOOR_LOADED',
    productId: null,
  })
  createError.value = ''
  dialogVisible.value = true
  if (realMode) {
    const { customerId, warehouseId } = apiContext
    if (customerId === undefined || warehouseId === undefined) {
      createError.value =
        '联调上下文缺失：未配置 customerId / warehouseId（VITE_CUSTOMER_ID / VITE_WAREHOUSE_ID），无法加载可选产品'
      return
    }
    try {
      realProducts.value = await listSelectableProducts(getApiClient(), customerId, warehouseId)
    } catch (error) {
      const text = error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
      createError.value = `可选产品加载失败：${text}`
    }
  }
}

async function submitCreate() {
  createError.value = ''
  if (!form.trackingNo.trim()) return ElMessage.error('跟踪号必填')
  if (form.qty <= 0) return ElMessage.error('预报数量必须大于 0')
  if (realMode) {
    const { customerId, warehouseId } = apiContext
    if (customerId === undefined || warehouseId === undefined) {
      createError.value =
        '联调上下文缺失：未配置 customerId / warehouseId（VITE_CUSTOMER_ID / VITE_WAREHOUSE_ID），无法建单'
      return
    }
    if (form.productId === null) {
      createError.value = '请选择产品（仅已审核产品可被入库单引用）'
      return
    }
    try {
      const dto = await createOmsInboundOrder(getApiClient(), account.value, {
        customerId,
        warehouseId,
        loadingType: form.loadingType === '' ? null : form.loadingType,
        trackingNo: form.trackingNo.trim(),
        lines: [{ productId: form.productId, forecastQty: form.qty }],
      })
      const product = realProducts.value.find((p) => p.productId === form.productId)
      orders.value.unshift({
        code: dto.docNo,
        customerCode: customerCode.value,
        warehouseCode: session.result?.warehouses[0]?.code ?? '',
        trackingNo: dto.trackingNo ?? form.trackingNo.trim(),
        boxMark: form.boxMark,
        expectedArrivalDate: form.expectedArrivalDate,
        status: 'submitted',
        lines: [{ sku: product?.sku ?? '', forecastQty: form.qty, receivedQty: 0, putawayQty: 0 }],
        createdAtIso: dto.createdAt ?? new Date().toISOString(),
        preCharge: false,
        loadingType: dto.loadingType,
      })
      dialogVisible.value = false
      ElMessage.success('入库预报已提交，等待仓库收货')
    } catch (error) {
      const text = error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
      createError.value = `建单失败：${text}`
    }
    return
  }
  if (!form.sku) return ElMessage.error('请选择产品（仅已审核产品可被入库单引用）')
  orders.value.unshift({
    code: `IB${Date.now().toString().slice(-10)}`,
    customerCode: customerCode.value,
    warehouseCode: session.result?.warehouses[0]?.code ?? 'MUSEZIYING',
    trackingNo: form.trackingNo.trim(),
    boxMark: form.boxMark,
    expectedArrivalDate: form.expectedArrivalDate,
    status: 'submitted',
    lines: [{ sku: form.sku, forecastQty: form.qty, receivedQty: 0, putawayQty: 0 }],
    createdAtIso: new Date().toISOString(),
    preCharge: false,
    loadingType: form.loadingType === '' ? null : form.loadingType,
  })
  dialogVisible.value = false
  ElMessage.success('入库预报已提交，等待仓库收货')
}
</script>

<template>
  <div>
    <h2 class="page-title">入库预报</h2>
    <el-button type="primary" data-testid="oms-inbound-create" @click="openCreate"
      >新建入库预报</el-button
    >
    <el-table
      :data="myOrders"
      border
      class="tbl"
      data-testid="oms-inbound-table"
      highlight-current-row
      @current-change="(r: InboundOrderRecord) => (selectedCode = r?.code ?? '')"
    >
      <el-table-column prop="code" label="入库单号" width="150" />
      <el-table-column prop="trackingNo" label="跟踪号" min-width="160" />
      <el-table-column prop="boxMark" label="箱唛" width="130" />
      <el-table-column prop="expectedArrivalDate" label="预计到达" width="110" />
      <el-table-column label="状态" width="140">
        <template #default="{ row }">{{ statusLabel('inboundOrder', row.status) }}</template>
      </el-table-column>
      <el-table-column label="在途量" width="90">
        <template #default="{ row }">{{ orderInTransitQty(row) }}</template>
      </el-table-column>
    </el-table>

    <div v-if="selected" class="detail">
      <h3 class="section-title">入库单详情 · {{ selected.code }}</h3>
      <p class="note">
        装柜方式：<span data-testid="oms-inbound-detail-loading-type">{{
          loadingTypeLabel(selected.loadingType)
        }}</span
        >（未录入时整柜卸货费条件不命中）
      </p>
      <el-table :data="selected.lines" border data-testid="oms-inbound-detail-table">
        <el-table-column prop="sku" label="SKU" min-width="200" />
        <el-table-column prop="forecastQty" label="预报" width="90" />
        <el-table-column prop="receivedQty" label="实收" width="90" />
        <el-table-column prop="putawayQty" label="已上架" width="90" />
      </el-table>
      <el-alert
        v-if="selectedFee"
        class="fee-note"
        type="info"
        :closable="false"
        :title="selectedFee.note"
      />
      <div v-if="selectedDiscrepancies.length" class="disc">
        <h4 class="section-title">
          差异记录与队列（少收差异与补收队列 / 超收确认，与 WMS 同源双端可见）
        </h4>
        <el-table :data="selectedDiscrepancies" border data-testid="oms-inbound-discrepancy-table">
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
              <span v-if="row.closeReason" class="note">{{ row.closeReason }}</span>
            </template>
          </el-table-column>
          <el-table-column label="客户确认" width="130">
            <template #default="{ row }">
              <el-button
                v-if="row.status === 'pending_topup'"
                size="small"
                type="primary"
                :data-testid="`oms-inbound-row-confirm-shortage-${row.id}`"
                @click="confirmShortage(row)"
              >
                确认少收结案
              </el-button>
              <el-button
                v-if="row.status === 'overage_pending'"
                size="small"
                type="primary"
                :data-testid="`oms-inbound-row-confirm-overage-${row.id}`"
                @click="confirmOverage(row)"
              >
                确认超收结案
              </el-button>
            </template>
          </el-table-column>
        </el-table>
        <p class="note">少收按实收计费；补收达预报量后差异自动关闭（TOPUP_RECEIVED）。</p>
      </div>
    </div>

    <el-dialog
      v-model="dialogVisible"
      title="新建入库预报（常规入库）"
      width="520px"
      data-testid="oms-inbound-dialog"
    >
      <el-form :model="form" label-width="100px">
        <el-form-item label="跟踪号"
          ><el-input v-model="form.trackingNo" data-testid="oms-inbound-tracking-input"
        /></el-form-item>
        <el-form-item label="箱唛"
          ><el-input v-model="form.boxMark" data-testid="oms-inbound-box-mark-input"
        /></el-form-item>
        <el-form-item label="预计到达">
          <el-date-picker
            v-model="form.expectedArrivalDate"
            type="date"
            value-format="YYYY-MM-DD"
            data-testid="oms-inbound-expected-arrival-picker"
          />
        </el-form-item>
        <el-form-item label="产品">
          <el-select
            v-if="realMode"
            v-model="form.productId"
            placeholder="仅已审核产品"
            data-testid="oms-inbound-product-select"
          >
            <el-option
              v-for="p in realProducts"
              :key="p.productId"
              :label="p.sku"
              :value="p.productId"
            />
          </el-select>
          <el-select
            v-else
            v-model="form.sku"
            placeholder="仅已审核产品"
            data-testid="oms-inbound-product-select"
          >
            <el-option
              v-for="p in selectableProducts"
              :key="p.id"
              :label="`${p.sku}（${p.name}）`"
              :value="p.sku"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="预报数量"
          ><el-input-number v-model="form.qty" :min="1" data-testid="oms-inbound-qty-input"
        /></el-form-item>
        <el-form-item label="装柜方式">
          <el-select
            v-model="form.loadingType"
            clearable
            placeholder="未录入（可不选）"
            data-testid="oms-inbound-loading-type-select"
          >
            <el-option
              v-for="option in LOADING_TYPE_OPTIONS"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
          <span class="note">整柜到仓时录入；未录入不影响其余计费条件</span>
        </el-form-item>
      </el-form>
      <el-alert
        v-if="createError"
        :title="createError"
        type="error"
        show-icon
        data-testid="oms-inbound-create-error"
        @close="createError = ''"
      />
      <template #footer>
        <el-button data-testid="oms-inbound-dialog-cancel" @click="dialogVisible = false"
          >取消</el-button
        >
        <el-button type="primary" data-testid="oms-inbound-dialog-confirm" @click="submitCreate"
          >提交预报</el-button
        >
      </template>
    </el-dialog>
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
.tbl {
  margin-top: 14px;
}
.detail {
  margin-top: 8px;
}
.fee-note {
  margin-top: 14px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-left: 8px;
}
</style>
