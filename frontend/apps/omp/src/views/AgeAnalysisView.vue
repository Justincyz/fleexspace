<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  ageAnalysisLocal,
  buildMockReportDataset,
  customerCodeDirectory,
  getApiClient,
  getOmpAgeAnalysis,
  isRealApiMode,
  listOmpCustomers,
  listOmpProducts,
  listOmpWarehouses,
  MOCK_REPORT_CUSTOMERS,
  MOCK_REPORT_PRODUCTS,
  MOCK_REPORT_WAREHOUSES,
  productSkuDirectory,
  warehouseCodeDirectory,
  type AgeAnalysisDto,
  type AgeRowDto,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadDirectoriesSeq = useRequestSeq()
const loadProductsSeq = useRequestSeq()
const loadAnalysisSeq = useRequestSeq()

/**
 * 库龄分析（OMP 运营面；统计分析两页接线包 2026-12-10，契约 OMP
 * v1.0.21，后端 backend/README §63，服务 InventoryReportService）：
 * - GET /api/omp/report/age-analysis：asOf 统计日期（缺省当日 UTC），
 *   customerId / warehouseId / productId 均可选（缺省 = 全租户范围）；
 *   与 OMS 同名报表同服务同口径。
 * - 口径：库龄 = asOf − 上架日期 + 1（上架日为第 1 天），五段 0~30 /
 *   31~60 / 61~90 / 91~180 / >180；明细按 客户 × 仓 × 产品 × 质量 分行
 *   （次品单独列行）；重量/体积/申报价值按产品计量汇总，平均库龄为件数
 *   加权；合计行同表呈现，数值以后端 totals 回读为准、页面不自算
 *   （合计平均库龄为合计口径加权值，同样回读呈现）。
 * - 段量/在库件数为负的行带 anomaly 标记（脏账场景），高亮 + 原因原文
 *   呈现、数值照实不修正。
 * mock 模式同语义保形：本地规则 ageAnalysisLocal 与后端逐项同源（分段/
 * 计量/加权/舍入 scale 一致），演示数据为报表页专属种子
 * （buildMockReportDataset 的批次行，与期间统计期末勾稽）。
 */
const realMode = isRealApiMode()

function errorText(error: unknown): string {
  return pageErrorText(error)
}

// ---------------------------------------------------------------------------
// 筛选（客户/仓/产品三件可选 + 统计日期）
// ---------------------------------------------------------------------------

function todayDateString(): string {
  return new Date().toISOString().slice(0, 10)
}

const filterCustomerId = ref<number | undefined>(undefined)
const filterWarehouseId = ref<number | undefined>(undefined)
const filterProductId = ref<number | undefined>(undefined)
const filterAsOf = ref<string>(todayDateString())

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
// 报表回读（合计以后端 totals 为准，页面不自算）
// ---------------------------------------------------------------------------

const mockDataset = realMode ? null : buildMockReportDataset()
const analysis = ref<AgeAnalysisDto | null>(null)
const pageError = ref('')

const rows = computed<AgeRowDto[]>(() => analysis.value?.rows ?? [])
const totals = computed(() => analysis.value?.totals ?? null)
const anomalyCount = computed(() => rows.value.filter((r) => r.anomaly).length)

async function loadAnalysis() {
  const isCurrentLoadAnalysis = loadAnalysisSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  pageError.value = ''
  const filter = {
    customerId: filterCustomerId.value,
    warehouseId: filterWarehouseId.value,
    productId: filterProductId.value,
    asOf: filterAsOf.value || undefined,
  }
  try {
    if (realMode) {
      analysis.value = await getOmpAgeAnalysis(getApiClient(), filter)
    } else {
      analysis.value = ageAnalysisLocal(mockDataset!.batches, MOCK_REPORT_PRODUCTS, {
        customerId: filter.customerId,
        warehouseId: filter.warehouseId,
        productId: filter.productId,
        asOf: filter.asOf ?? todayDateString(),
      })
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
  filterAsOf.value = todayDateString()
  void loadAnalysis()
}

onMounted(async () => {
  await loadDirectories()
  await loadAnalysis()
})

// ---------------------------------------------------------------------------
// 呈现（质量标签 / 合计行 / 异常标记 / 数值格式）
// ---------------------------------------------------------------------------

const QUALITY_LABELS: Record<string, string> = { POSITIVE: '正品', DEFECTIVE: '次品' }

const NUMERIC_COLUMNS = [
  'bucket0To30',
  'bucket31To60',
  'bucket61To90',
  'bucket91To180',
  'bucketOver180',
  'totalQty',
  'totalWeightKg',
  'totalVolumeCbm',
  'totalDeclaredAmount',
  'averageAgeDays',
] as const

/** 合计行：以后端 totals 回读逐列呈现（平均库龄为合计加权值，同样回读） */
function summaryMethod({ columns }: { columns: { property?: string }[] }): string[] {
  const t = totals.value
  return columns.map((column, index) => {
    if (index === 0) return '合计'
    const property = column.property as (typeof NUMERIC_COLUMNS)[number] | undefined
    if (!t || !property || !NUMERIC_COLUMNS.includes(property)) return ''
    return String(t[property])
  })
}

function rowClassName({ row }: { row: AgeRowDto }): string {
  return row.anomaly ? 'anomaly-row' : ''
}

/** 小数呈现：去尾零（后端 scale 形如 10.0000 → 10、0.0080 → 0.008） */
function fmtNumber(value: number): string {
  return String(value)
}
</script>

<template>
  <section class="age-analysis">
    <header class="page-head">
      <div>
        <h2>库龄分析</h2>
        <p class="hint">
          在库批次按上架日期算库龄（统计日 − 上架日期 + 1），五段分行呈现（运营面，跨客户）： 明细按
          客户 × 仓 × 产品 × 质量 分行（次品单独列行），合计 = 明细逐列之和
          （后端生成、页面不自算）。
        </p>
      </div>
    </header>

    <div class="toolbar">
      <el-select
        v-model="filterCustomerId"
        clearable
        placeholder="客户（全部）"
        class="filter-item"
        data-testid="omp-statistics-aging-filter-customer"
      >
        <el-option v-for="c in customerOptions" :key="c.id" :value="c.id" :label="c.label" />
      </el-select>
      <el-select
        v-model="filterWarehouseId"
        clearable
        placeholder="仓库（全部）"
        class="filter-item"
        data-testid="omp-statistics-aging-filter-warehouse"
      >
        <el-option v-for="w in warehouseOptions" :key="w.id" :value="w.id" :label="w.label" />
      </el-select>
      <el-select
        v-model="filterProductId"
        clearable
        placeholder="产品（全部）"
        class="filter-item-lg"
        data-testid="omp-statistics-aging-filter-product"
      >
        <el-option v-for="p in productOptions" :key="p.id" :value="p.id" :label="p.label" />
      </el-select>
      <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
      <div data-testid="omp-statistics-aging-filter-asof">
        <el-date-picker
          v-model="filterAsOf"
          type="date"
          value-format="YYYY-MM-DD"
          placeholder="统计日期"
          class="filter-date"
        />
      </div>
      <el-button type="primary" data-testid="omp-statistics-aging-query" @click="onQuery">
        查询
      </el-button>
      <el-button data-testid="omp-statistics-aging-reset" @click="onReset">重置</el-button>
    </div>

    <el-alert
      v-if="pageError || directoryError"
      :title="[pageError, directoryError].filter(Boolean).join('；')"
      type="error"
      show-icon
      :closable="false"
      data-testid="omp-statistics-aging-error"
    />

    <el-alert
      v-if="anomalyCount > 0"
      type="warning"
      show-icon
      :closable="false"
      data-testid="omp-statistics-aging-anomalies"
      :title="`数据异常 ${anomalyCount} 行：库龄段量为负，已照实呈现并计入合计，请核查账本。`"
    />

    <el-table
      :data="rows"
      border
      show-summary
      :summary-method="summaryMethod"
      :row-class-name="rowClassName"
      data-testid="omp-statistics-aging-table" empty-text="暂无符合条件的数据">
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
      <el-table-column prop="bucket0To30" label="0~30天" width="90" align="right" / empty-text="暂无符合条件的数据">
      <el-table-column prop="bucket31To60" label="31~60天" width="90" align="right" / empty-text="暂无符合条件的数据">
      <el-table-column prop="bucket61To90" label="61~90天" width="90" align="right" / empty-text="暂无符合条件的数据">
      <el-table-column prop="bucket91To180" label="91~180天" width="100" align="right" / empty-text="暂无符合条件的数据">
      <el-table-column prop="bucketOver180" label=" empty-text="暂无符合条件的数据">180天" width="90" align="right" />
      <el-table-column prop="totalQty" label="合计件数" width="90" align="right" / empty-text="暂无符合条件的数据">
      <el-table-column prop="totalWeightKg" label="重量(kg)" width="100" align="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ fmtNumber(row.totalWeightKg) }}</template>
      </el-table-column>
      <el-table-column prop="totalVolumeCbm" label="体积(m³)" width="100" align="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ fmtNumber(row.totalVolumeCbm) }}</template>
      </el-table-column>
      <el-table-column prop="totalDeclaredAmount" label="申报价值" width="100" align="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ fmtNumber(row.totalDeclaredAmount) }}</template>
      </el-table-column>
      <el-table-column prop="averageAgeDays" label="平均库龄(天)" width="110" align="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ fmtNumber(row.averageAgeDays) }}</template>
      </el-table-column>
      <el-table-column label="异常" min-width="180" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <span v-if="row.anomaly" class="anomaly-text">
            {{ row.anomalyReasons.join('；') }}
          </span>
          <span v-else>—</span>
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="rows.length === 0 && !pageError" description="统计日无在库批次" />
    <p class="note">
      平均库龄为件数加权值；合计行平均库龄按合计口径重新加权（后端回读），非各行平均的平均。 asOf
      之后的未来批次不入统计。
    </p>
  </section>
</template>

<style scoped>
.age-analysis {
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
.filter-date {
  width: 160px;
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
