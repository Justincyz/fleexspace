<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import {
  getApiClient,
  getOmpStockSummary,
  isRealApiMode,
  listOmpCustomers,
  listOmpProducts,
  MOCK_STOCK,
  stockSummaryFromDto,
  stockSummaryFromStockRecord,
  type ProductDirectoryEntryDto,
  type StockSummaryRecord,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadProductsSeq = useRequestSeq()
const loadCustomersSeq = useRequestSeq()
const queryStockSeq = useRequestSeq()

/**
 * 全局库存 · 产品库存（菜单 omp.global-inventory.products → 目录 OMP-12.1
 * 既有挂载；库存分质量对齐 + WP-04 新端点接线包 2026-12-08，契约
 * OMP v1.0.8，后端 backend/README §33.2；目录端点接线包 2026-12-08 升
 * 契约 OMP v1.0.9，后端 §35）：此前为路由兜底占位，§19 落真页。
 * 分质量呈现与 WMS 库存页同口径：可出库可用以正品可用为准、次品单列，
 * 全量三列为全质量汇总并标注。real 模式走 GET /api/omp/inventory/stock
 * （客户 × 仓 × 产品汇总查询；客户经客户目录选择，产品改经产品目录
 * GET /api/omp/products 选择——按所选客户筛选，结果以 SKU 呈现，§19 的
 * 数值 ID 输入过渡形态退役）；mock 模式按顶栏当前客户/仓库上下文以
 * 派生口径呈现 MOCK_STOCK。箱库存 / 退货库存两页签不在本轮范围（仍为
 * 占位），不拿本页数据冒充。
 */
const realMode = isRealApiMode()

const mockSummaries = computed<StockSummaryRecord[]>(() =>
  MOCK_STOCK.filter(
    (s) =>
      s.warehouseCode === session.currentWarehouseCode &&
      s.customerCode === session.currentCustomerCode,
  ).map(stockSummaryFromStockRecord),
)
const realSummaries = ref<StockSummaryRecord[]>([])
const summaries = computed(() => (realMode ? realSummaries.value : mockSummaries.value))

interface CustomerOption {
  id: number
  code: string
  name: string
}
const customerOptions = ref<CustomerOption[]>([])
const productOptions = ref<ProductDirectoryEntryDto[]>([])
const stockQuery = reactive({
  customerId: undefined as number | undefined,
  productId: undefined as number | undefined,
})
const stockError = ref('')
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
    productOptions.value = await listOmpProducts(getApiClient(), stockQuery.customerId)
    if (!isCurrentLoadProducts()) return
    setDirectoryError('products', null)
  } catch (error) {
    if (!isCurrentLoadProducts()) return
    setDirectoryError('products', `产品目录加载失败：${pageErrorText(error)}`)
  }
}

async function loadCustomers() {
  const isCurrentLoadCustomers = loadCustomersSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    const customers = await listOmpCustomers(getApiClient())
    if (!isCurrentLoadCustomers()) return
    customerOptions.value = customers.map((c) => ({ id: c.id, code: c.code, name: c.name }))
    const current = customerOptions.value.find((c) => c.code === session.currentCustomerCode)
    stockQuery.customerId = (current ?? customerOptions.value[0])?.id
    setDirectoryError('customers', null)
  } catch (error) {
    if (!isCurrentLoadCustomers()) return
    setDirectoryError('customers', `客户目录加载失败：${pageErrorText(error)}`)
  }
  await loadProducts()
  if (!isCurrentLoadCustomers()) return
}

/** 客户切换后产品目录按客户重拉，已选产品失效即清空 */
async function onCustomerChange() {
  stockQuery.productId = undefined
  await loadProducts()
}

async function queryStock() {
  const isCurrentQueryStock = queryStockSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = sessionContext().warehouseId
  if (warehouseId === undefined) {
    stockError.value =
      '会话上下文缺失：会话装配无当前仓 warehouseId（请重新登录），无法查询库存汇总'
    return
  }
  if (stockQuery.customerId === undefined || stockQuery.productId === undefined) {
    stockError.value = '请选择客户与产品后查询'
    return
  }
  try {
    const dto = await getOmpStockSummary(getApiClient(), {
      customerId: stockQuery.customerId,
      warehouseId,
      productId: stockQuery.productId,
    })
    if (!isCurrentQueryStock()) return
    const customer = customerOptions.value.find((c) => c.id === stockQuery.customerId)
    const product = productOptions.value.find((p) => p.id === stockQuery.productId)
    realSummaries.value = [
      stockSummaryFromDto(dto, {
        customerCode: customer?.code ?? String(stockQuery.customerId),
        sku: product?.sku ?? String(stockQuery.productId),
        warehouseCode: session.currentWarehouseCode,
      }),
    ]
    stockError.value = ''
  } catch (error) {
    if (!isCurrentQueryStock()) return
    const text = pageErrorText(error)
    stockError.value = `库存汇总查询失败：${text}`
  }
}

onMounted(() => {
  if (realMode) void loadCustomers()
})
</script>

<template>
  <div>
    <h2 class="page-title">
      全局库存 · 产品库存（{{ session.currentCustomerCode }} · {{ session.currentWarehouseCode }}）
    </h2>
    <el-form v-if="realMode" inline class="filter-form">
      <el-form-item label="客户">
        <el-select
          v-model="stockQuery.customerId"
          data-testid="omp-inventory-customer-select"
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
          v-model="stockQuery.productId"
          data-testid="omp-inventory-product-select"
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
        <el-button type="primary" data-testid="omp-inventory-query" @click="queryStock"
          >查询</el-button
        >
      </el-form-item>
      <span class="note">产品经产品目录（GET /api/omp/products）选择，结果以 SKU 呈现。</span>
    </el-form>
    <el-alert
      v-if="realMode && (stockError || directoryError)"
      type="error"
      :closable="false"
      :title="[stockError, directoryError].filter(Boolean).join('；')"
      data-testid="omp-inventory-error"
      class="load-error"
    />
    <el-table :data="summaries" border data-testid="omp-inventory-products-table" empty-text="暂无符合条件的数据">
      <el-table-column prop="sku" label="SKU / 产品" min-width="170" / empty-text="暂无符合条件的数据">
      <el-table-column prop="customerCode" label="客户" width="100" / empty-text="暂无符合条件的数据">
      <el-table-column prop="warehouseCode" label="仓库" width="120" / empty-text="暂无符合条件的数据">
      <el-table-column prop="positiveTotal" label="正品总量" width="90" / empty-text="暂无符合条件的数据">
      <el-table-column prop="positiveAvailable" label="正品可用（可出库）" width="140" / empty-text="暂无符合条件的数据">
      <el-table-column prop="positiveLocked" label="正品锁定" width="90" / empty-text="暂无符合条件的数据">
      <el-table-column prop="defectiveTotal" label="次品总量" width="90" / empty-text="暂无符合条件的数据">
      <el-table-column prop="defectiveAvailable" label="次品可用" width="90" / empty-text="暂无符合条件的数据">
      <el-table-column prop="defectiveLocked" label="次品锁定" width="90" / empty-text="暂无符合条件的数据">
      <el-table-column prop="total" label="全量总量" width="90" / empty-text="暂无符合条件的数据">
      <el-table-column prop="available" label="全量可用" width="90" / empty-text="暂无符合条件的数据">
      <el-table-column prop="locked" label="全量锁定" width="90" / empty-text="暂无符合条件的数据">
      <el-table-column prop="inTransit" label="在途" width="80" / empty-text="暂无符合条件的数据">
    </el-table>
    <el-empty v-if="summaries.length === 0" description="暂无库存汇总（请选择客户与产品查询）" />
    <p class="note">
      分质量口径：正品可用即出库链可用量（positiveAvailable），次品单列、不可出库；全量三列为
      全质量汇总（总量 = 正品总量 + 次品总量），不得以全量可用推断可出库量。
    </p>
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
.filter-form .note {
  margin-top: 0;
  line-height: 32px;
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
