<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import {
  boxInventoryFromDto,
  getApiClient,
  isRealApiMode,
  listOmpBoxInventory,
  listOmpCustomers,
  listOmpProducts,
  listOmpReturnStock,
  MOCK_BOX_INVENTORY,
  MOCK_STOCK,
  wmsBoxInventoryRows,
  type BoxInventoryRecord,
  type ProductDirectoryEntryDto,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadProductsSeq = useRequestSeq()
const loadCustomersSeq = useRequestSeq()

/**
 * 全局库存 · 箱库存（OMP-12.2）/ 退货库存（OMP-12.3）（盘点 A19，
 * 契约 OMP v1.0.35）：此前两菜单落路由占位，本包落真页（只读监管，
 * 拆箱/处置作业在 WMS）。箱库存与 WMS 箱查询同源（只回尚有箱数行）；
 * 退货库存为次品账本行（尚有存量），与产品库存汇总 defective* 三列
 * 同源、不可出库。real 走客户/产品目录选择 + 联调仓上下文查询；
 * mock 按顶栏当前客户/仓上下文呈现样例（箱样例同 WMS、退货由
 * MOCK_STOCK 次品量派生）。
 */
const props = defineProps<{ tab: 'boxes' | 'returns' }>()
const isBoxes = computed(() => props.tab === 'boxes')
const title = computed(() => (isBoxes.value ? '箱库存' : '退货库存'))
const realMode = isRealApiMode()

interface ReturnRow {
  id: number
  sku: string
  customerCode: string
  warehouseCode: string
  locationCode: string
  batchNo: string
  qtyTotal: number
  qtyAvailable: number
  qtyLocked: number
}

const mockBoxes = computed<BoxInventoryRecord[]>(() =>
  wmsBoxInventoryRows(MOCK_BOX_INVENTORY, {
    customerCode: session.currentCustomerCode,
    warehouseCode: session.currentWarehouseCode,
  }),
)
const mockReturns = computed<ReturnRow[]>(() =>
  MOCK_STOCK.filter(
    (s) =>
      s.warehouseCode === session.currentWarehouseCode &&
      s.customerCode === session.currentCustomerCode &&
      s.defectiveQty > 0,
  ).map((s, i) => ({
    id: i + 1,
    sku: s.sku,
    customerCode: s.customerCode,
    warehouseCode: s.warehouseCode,
    locationCode: s.locationCode,
    batchNo: '—',
    qtyTotal: s.defectiveQty,
    qtyAvailable: s.defectiveQty,
    qtyLocked: 0,
  })),
)

const realBoxes = ref<BoxInventoryRecord[]>([])
const realReturns = ref<ReturnRow[]>([])
const boxes = computed(() => (realMode ? realBoxes.value : mockBoxes.value))
const returns = computed(() => (realMode ? realReturns.value : mockReturns.value))

interface CustomerOption {
  id: number
  code: string
  name: string
}
const customerOptions = ref<CustomerOption[]>([])
const productOptions = ref<ProductDirectoryEntryDto[]>([])
const query = reactive({
  customerId: undefined as number | undefined,
  productId: undefined as number | undefined,
})
const error = ref('')
/** 深挖二十二轮：客户/产品目录失败独立收集落既有错误区，刷新失败保留旧目录 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}

async function loadProducts() {
  const isCurrentLoadProducts = loadProductsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    productOptions.value = await listOmpProducts(getApiClient(), query.customerId)
    if (!isCurrentLoadProducts()) return
    setDirectoryError('products', null)
  } catch (e) {
    if (!isCurrentLoadProducts()) return
    setDirectoryError('products', `产品目录加载失败：${pageErrorText(e)}`)
  }
}

async function loadCustomers() {
  const isCurrentLoadCustomers = loadCustomersSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    const customers = await listOmpCustomers(getApiClient())
    if (!isCurrentLoadCustomers()) return
    customerOptions.value = customers.map((c) => ({ id: c.id, code: c.code, name: c.name }))
    const current = customerOptions.value.find((c) => c.code === session.currentCustomerCode)
    query.customerId = (current ?? customerOptions.value[0])?.id
    setDirectoryError('customers', null)
  } catch (e) {
    if (!isCurrentLoadCustomers()) return
    setDirectoryError('customers', `客户目录加载失败：${pageErrorText(e)}`)
  }
  await loadProducts()
  if (!isCurrentLoadCustomers()) return
}

async function onCustomerChange() {
  query.productId = undefined
  await loadProducts()
}

async function runQuery() {
  const warehouseId = sessionContext().warehouseId
  if (warehouseId === undefined) {
    error.value = '会话上下文缺失：会话装配无当前仓 warehouseId（请重新登录），无法查询'
    return
  }
  if (query.customerId === undefined || query.productId === undefined) {
    error.value = '请选择客户与产品后查询'
    return
  }
  const customer = customerOptions.value.find((c) => c.id === query.customerId)
  const product = productOptions.value.find((p) => p.id === query.productId)
  const params = { customerId: query.customerId, warehouseId, productId: query.productId }
  try {
    if (isBoxes.value) {
      const dtos = await listOmpBoxInventory(getApiClient(), params)
      realBoxes.value = dtos.map((dto) =>
        boxInventoryFromDto(dto, {
          warehouseCode: session.currentWarehouseCode,
          customerCodeById: new Map([[dto.customerId, customer?.code ?? String(dto.customerId)]]),
          skuByProductId: new Map([[dto.productId, product?.sku ?? String(dto.productId)]]),
        }),
      )
    } else {
      const dtos = await listOmpReturnStock(getApiClient(), params)
      realReturns.value = dtos.map((dto) => ({
        id: dto.id,
        sku: product?.sku ?? String(dto.productId),
        customerCode: customer?.code ?? String(dto.customerId),
        warehouseCode: session.currentWarehouseCode,
        locationCode: String(dto.locationId),
        batchNo: dto.batchNo,
        qtyTotal: dto.qtyTotal,
        qtyAvailable: dto.qtyAvailable,
        qtyLocked: dto.qtyLocked,
      }))
    }
    error.value = ''
  } catch (e) {
    const text = pageErrorText(e)
    error.value = `${title.value}查询失败：${text}`
  }
}

onMounted(() => {
  if (realMode) void loadCustomers()
})
</script>

<template>
  <div>
    <h2 class="page-title">
      全局库存 · {{ title }}（{{ session.currentCustomerCode }} ·
      {{ session.currentWarehouseCode }}）
    </h2>
    <el-form v-if="realMode" inline class="filter-form">
      <el-form-item label="客户">
        <el-select
          v-model="query.customerId"
          :data-testid="`omp-inventory-${tab}-customer-select`"
          placeholder="选择客户"
          style="width: 200px"
          @change="onCustomerChange"
        >
          <el-option
            v-for="c in customerOptions"
            :key="c.id"
            :label="`${c.name}（${c.code}）`"
            :value="c.id"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="产品">
        <el-select
          v-model="query.productId"
          :data-testid="`omp-inventory-${tab}-product-select`"
          placeholder="选择产品"
          style="width: 240px"
        >
          <el-option
            v-for="p in productOptions"
            :key="p.id"
            :label="`${p.sku}（${p.name}）`"
            :value="p.id"
          />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" :data-testid="`omp-inventory-${tab}-query`" @click="runQuery"
          >查询</el-button
        >
      </el-form-item>
    </el-form>
    <el-alert
      v-if="realMode && (error || directoryError)"
      type="error"
      :closable="false"
      :title="[error, directoryError].filter(Boolean).join('；')"
      :data-testid="`omp-inventory-${tab}-error`"
      class="load-error"
    />

    <template v-if="isBoxes">
      <el-table :data="boxes" border data-testid="omp-inventory-boxes-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="sku" label="SKU / 产品" min-width="170" / empty-text="暂无符合条件的数据">
        <el-table-column prop="boxBarcode" label="箱条码" min-width="160" / empty-text="暂无符合条件的数据">
        <el-table-column prop="locationCode" label="库位" width="120" / empty-text="暂无符合条件的数据">
        <el-table-column prop="batchNo" label="批次" width="120" / empty-text="暂无符合条件的数据">
        <el-table-column prop="qtyBoxes" label="箱数" width="80" / empty-text="暂无符合条件的数据">
        <el-table-column prop="qtyPerBox" label="每箱件数" width="100" / empty-text="暂无符合条件的数据">
        <el-table-column label="折合件数" width="100" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ row.qtyBoxes * row.qtyPerBox }}</template>
        </el-table-column>
        <el-table-column prop="customerCode" label="客户" width="100" / empty-text="暂无符合条件的数据">
        <el-table-column prop="warehouseCode" label="仓库" width="120" / empty-text="暂无符合条件的数据">
      </el-table>
      <el-empty v-if="boxes.length === 0" description="暂无箱库存（请选择客户与产品查询）" />
      <p class="note">
        只回尚有箱数的行（与 WMS 箱库存查询同源）；OMP 只读监管，拆箱转产品在 WMS 库存页作业。
      </p>
    </template>

    <template v-else>
      <el-table :data="returns" border data-testid="omp-inventory-returns-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="sku" label="SKU / 产品" min-width="170" / empty-text="暂无符合条件的数据">
        <el-table-column prop="locationCode" label="库位" width="120" / empty-text="暂无符合条件的数据">
        <el-table-column prop="batchNo" label="批次" width="120" / empty-text="暂无符合条件的数据">
        <el-table-column prop="qtyTotal" label="次品总量" width="100" / empty-text="暂无符合条件的数据">
        <el-table-column prop="qtyAvailable" label="次品可用" width="100" / empty-text="暂无符合条件的数据">
        <el-table-column prop="qtyLocked" label="次品锁定" width="100" / empty-text="暂无符合条件的数据">
        <el-table-column prop="customerCode" label="客户" width="100" / empty-text="暂无符合条件的数据">
        <el-table-column prop="warehouseCode" label="仓库" width="120" / empty-text="暂无符合条件的数据">
      </el-table>
      <el-empty v-if="returns.length === 0" description="暂无退货库存（请选择客户与产品查询）" />
      <p class="note">
        退货库存为次品账本行（尚有存量），与产品库存汇总次品三列同源；次品不可出库，处置在 WMS
        次品处置页作业。
      </p>
    </template>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
}
.filter-form {
  margin-bottom: 4px;
}
.load-error {
  margin-bottom: 12px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
