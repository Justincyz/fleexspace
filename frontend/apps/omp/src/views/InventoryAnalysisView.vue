<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  buildMockReportDataset,
  customerCodeDirectory,
  getApiClient,
  getOmpInventoryAnalysis,
  isRealApiMode,
  listOmpCustomers,
  listOmpProducts,
  listOmpWarehouses,
  MOCK_REPORT_CUSTOMERS,
  MOCK_REPORT_PRODUCTS,
  MOCK_REPORT_WAREHOUSES,
  periodAnalysisLocal,
  productSkuDirectory,
  warehouseCodeDirectory,
  type PeriodAnalysisDto,
  type PeriodRowDto,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadDirectoriesSeq = useRequestSeq()
const loadProductsSeq = useRequestSeq()
const loadAnalysisSeq = useRequestSeq()

/**
 * 库存分析·期间统计（OMP 运营面；统计分析两页接线包 2026-12-10，契约
 * OMP v1.0.21，后端 backend/README §63，服务 InventoryReportService）：
 * - GET /api/omp/report/inventory-analysis：窗口 [from, to]（occurredAt
 *   UTC，含两端）必填，customerId / warehouseId / productId 均可选
 *   （缺省 = 全租户范围）；与 OMS 同名报表同服务同口径。
 * - F4 口径呈现：明细行按 客户 × 仓 × 产品 × 质量 分行（次品单独列行）；
 *   合计行同表呈现（el-table 合计行），数值以后端 totals 回读为准、页面
 *   不自算；统计值（期初/期末）为负的行高亮标记 + 原因原文呈现，数值
 *   照实不修正，并有异常清单提示（anomalies 与后端回读一致）。
 * - 窗口倒置由后端回 400「统计窗口非法：from / to 必填且 to 不得早于
 *   from」，页面以 [code] message 原样呈现（不预拦截改写）。
 * mock 模式同语义保形：本地规则 periodAnalysisLocal 与后端逐项同源
 * （分类映射/合计生成/异常判据与文案一致），演示数据为报表页专属种子
 * （buildMockReportDataset，含次品行与一条负值 anomaly 脏账行）。
 * 窗口以日期范围选择（按日下发 [当日 00:00:00.000Z, 当日 23:59:59.999Z]
 * 双闭，与 OMS 异常件页创建时间窗同口径）；默认近 30 天。
 */
const realMode = isRealApiMode()

function errorText(error: unknown): string {
  return pageErrorText(error)
}

// ---------------------------------------------------------------------------
// 筛选（客户/仓/产品三件可选 + 期间窗口必填）
// ---------------------------------------------------------------------------

function todayDateString(): string {
  return new Date().toISOString().slice(0, 10)
}

function dateStringDaysAgo(days: number): string {
  const d = new Date()
  d.setUTCDate(d.getUTCDate() - days)
  return d.toISOString().slice(0, 10)
}

const filterCustomerId = ref<number | undefined>(undefined)
const filterWarehouseId = ref<number | undefined>(undefined)
const filterProductId = ref<number | undefined>(undefined)
const filterRange = ref<[string, string] | null>([dateStringDaysAgo(29), todayDateString()])

/** 目录选项（real：服务端目录回读；mock：报表演示目录） */
const customerOptions = ref<{ id: number; label: string }[]>(
  realMode ? [] : MOCK_REPORT_CUSTOMERS.map((c) => ({ id: c.id, label: c.code })),
)
const warehouseOptions = ref<{ id: number; label: string }[]>(
  realMode ? [] : MOCK_REPORT_WAREHOUSES.map((w) => ({ id: w.id, label: w.code })),
)
const productOptions = ref<{ id: number; label: string }[]>([])

const customerCodeById = ref(new Map<number, string>())
const warehouseCodeById = ref(new Map<number, string>())
const productSkuById = ref(new Map<number, string>())
/** 深挖二十二轮：客户/仓库/产品目录失败独立收集落既有错误区（主报表清错不带走），
 * 成对加载拆独立 catch 一处失败不丢另一份，刷新失败保留旧目录 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}

function refreshMockProductOptions() {
  productOptions.value = MOCK_REPORT_PRODUCTS.filter(
    (p) => filterCustomerId.value === undefined || p.customerId === filterCustomerId.value,
  ).map((p) => ({ id: p.id, label: p.sku }))
  customerCodeById.value = new Map(MOCK_REPORT_CUSTOMERS.map((c) => [c.id, c.code]))
  warehouseCodeById.value = new Map(MOCK_REPORT_WAREHOUSES.map((w) => [w.id, w.code]))
  productSkuById.value = new Map(MOCK_REPORT_PRODUCTS.map((p) => [p.id, p.sku]))
}

async function loadDirectories() {
  const isCurrentLoadDirectories = loadDirectoriesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) {
    refreshMockProductOptions()
    return
  }
  const [customers, warehouses] = await Promise.all([
    listOmpCustomers(getApiClient()).catch((error: unknown) => {
      setDirectoryError('customers', `客户目录加载失败：${errorText(error)}`)
      return null
    }),
    listOmpWarehouses(getApiClient()).catch((error: unknown) => {
      setDirectoryError('warehouses', `仓库目录加载失败：${errorText(error)}`)
      return null
    }),
  ])
  if (!isCurrentLoadDirectories()) return
  if (customers) {
    customerOptions.value = customers.map((c) => ({ id: c.id, label: c.code }))
    customerCodeById.value = customerCodeDirectory(customers)
    setDirectoryError('customers', null)
  }
  if (warehouses) {
    warehouseOptions.value = warehouses.map((w) => ({ id: w.id, label: w.code }))
    warehouseCodeById.value = warehouseCodeDirectory(warehouses)
    setDirectoryError('warehouses', null)
  }
  await loadProducts()
  if (!isCurrentLoadDirectories()) return
}

async function loadProducts() {
  const isCurrentLoadProducts = loadProductsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) {
    refreshMockProductOptions()
    return
  }
  try {
    const entries = await listOmpProducts(getApiClient(), filterCustomerId.value)
    if (!isCurrentLoadProducts()) return
    productOptions.value = entries.map((e) => ({ id: e.id, label: e.sku }))
    productSkuById.value = productSkuDirectory(entries)
    setDirectoryError('products', null)
  } catch (error) {
    if (!isCurrentLoadProducts()) return
    setDirectoryError('products', `产品目录加载失败：${errorText(error)}`)
  }
}

watch(filterCustomerId, () => {
  filterProductId.value = undefined
  void loadProducts()
})

// ---------------------------------------------------------------------------
// 报表回读（real：服务端统计；mock：本地规则同语义；合计以后端 totals 为准）
// ---------------------------------------------------------------------------

const mockDataset = realMode ? null : buildMockReportDataset()
const analysis = ref<PeriodAnalysisDto | null>(null)
const pageError = ref('')

const rows = computed<PeriodRowDto[]>(() => analysis.value?.rows ?? [])
const totals = computed(() => analysis.value?.totals ?? null)
const anomalies = computed<PeriodRowDto[]>(() => analysis.value?.anomalies ?? [])

function windowIso(): { from: string; to: string } | null {
  const range = filterRange.value
  if (!range) return null
  return { from: `${range[0]}T00:00:00.000Z`, to: `${range[1]}T23:59:59.999Z` }
}

async function loadAnalysis() {
  const isCurrentLoadAnalysis = loadAnalysisSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  pageError.value = ''
  const win = windowIso()
  if (!win) {
    pageError.value = '[VALIDATION_FAILED] 统计窗口非法：from / to 必填且 to 不得早于 from'
    analysis.value = null
    return
  }
  const filter = {
    customerId: filterCustomerId.value,
    warehouseId: filterWarehouseId.value,
    productId: filterProductId.value,
    ...win,
  }
  try {
    if (realMode) {
      analysis.value = await getOmpInventoryAnalysis(getApiClient(), filter)
    } else {
      const result = periodAnalysisLocal(mockDataset!.txs, {
        customerId: filter.customerId,
        warehouseId: filter.warehouseId,
        productId: filter.productId,
        fromIso: filter.from,
        toIso: filter.to,
      })
      if (!result.ok || !result.value) {
        pageError.value = `${pageErrorText(result)}`
        analysis.value = null
        return
      }
      analysis.value = result.value
    }
    if (!isCurrentLoadAnalysis()) return
  } catch (error) {
    if (!isCurrentLoadAnalysis()) return
    pageError.value = errorText(error)
    analysis.value = null
  }
}

function onQuery() {
  void loadAnalysis()
}

function onReset() {
  filterCustomerId.value = undefined
  filterWarehouseId.value = undefined
  filterProductId.value = undefined
  filterRange.value = [dateStringDaysAgo(29), todayDateString()]
  void loadAnalysis()
}

onMounted(async () => {
  await loadDirectories()
  await loadAnalysis()
})

// ---------------------------------------------------------------------------
// 呈现（质量标签 / 合计行 / 异常标记）
// ---------------------------------------------------------------------------

const QUALITY_LABELS: Record<string, string> = { POSITIVE: '正品', DEFECTIVE: '次品' }

const NUMERIC_COLUMNS: (keyof PeriodRowDto)[] = [
  'openingQty',
  'inboundQty',
  'returnQty',
  'transferQty',
  'outboundQty',
  'adjustQty',
  'stocktakeQty',
  'disposalQty',
  'closingQty',
]

/** 合计行：以后端 totals 回读逐列呈现（页面不自算），首列落「合计」 */
function summaryMethod({ columns }: { columns: { property?: string }[] }): string[] {
  const t = totals.value
  return columns.map((column, index) => {
    if (index === 0) return '合计'
    const property = column.property as keyof PeriodRowDto | undefined
    if (!t || !property || !NUMERIC_COLUMNS.includes(property)) return ''
    return String(t[property as keyof typeof t] ?? '')
  })
}

function rowClassName({ row }: { row: PeriodRowDto }): string {
  return row.anomaly ? 'anomaly-row' : ''
}
</script>

<template>
  <section class="inventory-analysis">
    <header class="page-head">
      <div>
        <h2>库存分析</h2>
        <p class="hint">
          期间统计（运营面，跨客户）：明细按 客户 × 仓 × 产品 × 质量 分行（次品单独列行）， 合计 =
          明细逐列之和（后端生成、页面不自算）；期初/期末为负的行即数据异常， 高亮标记并照实呈现。
        </p>
      </div>
    </header>

    <div class="toolbar">
      <el-select
        v-model="filterCustomerId"
        clearable
        placeholder="客户（全部）"
        class="filter-item"
        data-testid="omp-statistics-inventory-filter-customer"
      >
        <el-option v-for="c in customerOptions" :key="c.id" :value="c.id" :label="c.label" />
      </el-select>
      <el-select
        v-model="filterWarehouseId"
        clearable
        placeholder="仓库（全部）"
        class="filter-item"
        data-testid="omp-statistics-inventory-filter-warehouse"
      >
        <el-option v-for="w in warehouseOptions" :key="w.id" :value="w.id" :label="w.label" />
      </el-select>
      <el-select
        v-model="filterProductId"
        clearable
        placeholder="产品（全部）"
        class="filter-item-lg"
        data-testid="omp-statistics-inventory-filter-product"
      >
        <el-option v-for="p in productOptions" :key="p.id" :value="p.id" :label="p.label" />
      </el-select>
      <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
      <div data-testid="omp-statistics-inventory-filter-range">
        <el-date-picker
          v-model="filterRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          start-placeholder="统计开始"
          end-placeholder="统计结束"
          class="filter-range"
        />
      </div>
      <el-button type="primary" data-testid="omp-statistics-inventory-query" @click="onQuery">
        查询
      </el-button>
      <el-button data-testid="omp-statistics-inventory-reset" @click="onReset">重置</el-button>
    </div>

    <el-alert
      v-if="pageError || directoryError"
      :title="[pageError, directoryError].filter(Boolean).join('；')"
      type="error"
      show-icon
      :closable="false"
      data-testid="omp-statistics-inventory-error"
    />

    <el-alert
      v-if="anomalies.length > 0"
      type="warning"
      show-icon
      :closable="false"
      data-testid="omp-statistics-inventory-anomalies"
      :title="`数据异常 ${anomalies.length} 行：统计值为负，已照实呈现并计入合计，请核查账本流水。`"
    />

    <el-table
      :data="rows"
      border
      show-summary
      :summary-method="summaryMethod"
      :row-class-name="rowClassName"
      data-testid="omp-statistics-inventory-table" empty-text="暂无符合条件的数据">
      <el-table-column label="客户" min-width="110" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          {{ customerCodeById.get(row.customerId) ?? String(row.customerId) }}
        </template>
      </el-table-column>
      <el-table-column label="仓库" min-width="120" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          {{ warehouseCodeById.get(row.warehouseId) ?? String(row.warehouseId) }}
        </template>
      </el-table-column>
      <el-table-column label="产品（SKU）" min-width="170" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          {{ productSkuById.get(row.productId) ?? String(row.productId) }}
        </template>
      </el-table-column>
      <el-table-column label="质量" width="80" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <el-tag :type="row.quality === 'DEFECTIVE' ? 'danger' : 'success'" size="small">
            {{ QUALITY_LABELS[row.quality] ?? row.quality }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="openingQty" label="期初" width="80" align="right" / empty-text="暂无符合条件的数据">
      <el-table-column prop="inboundQty" label="入库" width="80" align="right" / empty-text="暂无符合条件的数据">
      <el-table-column prop="returnQty" label="退件" width="80" align="right" / empty-text="暂无符合条件的数据">
      <el-table-column prop="transferQty" label="移库" width="80" align="right" / empty-text="暂无符合条件的数据">
      <el-table-column prop="outboundQty" label="出库" width="80" align="right" / empty-text="暂无符合条件的数据">
      <el-table-column prop="adjustQty" label="调整" width="80" align="right" / empty-text="暂无符合条件的数据">
      <el-table-column prop="stocktakeQty" label="盘点" width="80" align="right" / empty-text="暂无符合条件的数据">
      <el-table-column prop="disposalQty" label="处置" width="80" align="right" / empty-text="暂无符合条件的数据">
      <el-table-column prop="closingQty" label="期末" width="80" align="right" / empty-text="暂无符合条件的数据">
      <el-table-column label="异常" min-width="200" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <span v-if="row.anomaly" class="anomaly-text">
            {{ row.anomalyReasons.join('；') }}
          </span>
          <span v-else>—</span>
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="rows.length === 0 && !pageError" description="窗口内无统计数据" />
    <p class="note">
      分类口径：入库 = 上架（非退件）；退件 = 退件上架；移库为带符号净额（跨正品/次品区移库即
      属性转换，两质量行分别呈现）；出库/处置为负属正常流量、不作异常判据。
    </p>
  </section>
</template>

<style scoped>
.inventory-analysis {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.page-head h2 {
  margin: 0 0 4px;
}
.hint {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}
.toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}
.filter-item {
  width: 180px;
}
.filter-item-lg {
  width: 220px;
}
.filter-range {
  max-width: 260px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin: 0;
}
.anomaly-text {
  color: var(--el-color-danger);
}
:deep(.el-table .anomaly-row) {
  background-color: var(--el-color-danger-light-9);
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
