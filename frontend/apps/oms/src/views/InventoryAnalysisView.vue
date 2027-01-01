<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  buildMockReportDataset,
  getApiClient,
  getOmsInventoryAnalysis,
  isRealApiMode,
  listOmsBusinessWarehouses,
  listOmsProducts,
  MOCK_REPORT_CUSTOMERS,
  MOCK_REPORT_PRODUCTS,
  MOCK_REPORT_WAREHOUSES,
  periodAnalysisLocal,
  type OmsBusinessWarehouseDto,
  type PeriodAnalysisDto,
  type PeriodRowDto,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadDirectoriesSeq = useRequestSeq()
const loadAnalysisSeq = useRequestSeq()

/**
 * 库存分析·期间统计（OMS 客户面；统计分析两页接线包 2026-12-10，契约
 * OMS v1.0.18，后端 backend/README §63，服务 InventoryReportService）：
 * - GET /api/oms/report/inventory-analysis：窗口 [from, to]（occurredAt
 *   UTC，含两端）必填，warehouseId / productId 可选；客户范围由 account
 *   归属客户在服务端定界（不自报 customerId）；子账号无「统计分析/
 *   库存流水分析」菜单权限回 403，页面透传原文呈现。与 OMP 同名报表
 *   同服务同口径。
 * - F4 口径呈现：明细按 仓 × 产品 × 质量 分行（次品单独列行）；合计行
 *   同表呈现，数值以后端 totals 回读为准、页面不自算；统计值（期初/
 *   期末）为负的行高亮标记 + 原因原文，数值照实不修正，并有异常清单
 *   提示。
 * - 窗口倒置由后端回 400「统计窗口非法：from / to 必填且 to 不得早于
 *   from」，页面以 [code] message 原样呈现。
 * mock 模式同语义保形：本地规则 periodAnalysisLocal 按当前演示客户定界
 * （他人客户行不出现），演示数据为报表页专属种子
 * （buildMockReportDataset，含次品行；负值 anomaly 脏账行属他客户、
 * 本面定界不可见，运营面 OMP 页可见）。
 * 窗口以日期范围选择（按日下发双闭，与异常件页创建时间窗同口径）；
 * 默认近 30 天。
 */
const realMode = isRealApiMode()
const apiContext = computed(() => sessionContext())
const account = computed(() => session.result?.profile.account ?? '')
const customerCode = computed(() => session.result?.profile.customerCode ?? '')

function errorText(error: unknown): string {
  return pageErrorText(error)
}

// ---------------------------------------------------------------------------
// 筛选（仓库/产品可选 + 期间窗口必填；客户范围由账号定界、无客户筛选）
// ---------------------------------------------------------------------------

function todayDateString(): string {
  return new Date().toISOString().slice(0, 10)
}

function dateStringDaysAgo(days: number): string {
  const d = new Date()
  d.setUTCDate(d.getUTCDate() - days)
  return d.toISOString().slice(0, 10)
}

const filterWarehouseId = ref<number | undefined>(undefined)
const filterWarehouseCode = ref('')
const filterProductId = ref<number | undefined>(undefined)
const filterRange = ref<[string, string] | null>([dateStringDaysAgo(29), todayDateString()])

/** 业务仓库目录（数值 ID ↔ 代码）：real 仓库筛选参数与列表行仓库代码回填 */
const businessWarehouses = ref<OmsBusinessWarehouseDto[]>([])
const warehouseCodeById = computed(
  () => new Map(businessWarehouses.value.map((w) => [w.id, w.code])),
)
/** mock 仓库筛选选项（会话仓库代码集） */
const mockWarehouses = computed(() => session.result?.warehouses ?? [])
/** mock 定界客户（会话客户代码 → 报表演示目录数值 ID） */
const mockCustomerId = computed(
  () => MOCK_REPORT_CUSTOMERS.find((c) => c.code === customerCode.value)?.id,
)
const mockWarehouseId = computed(
  () => MOCK_REPORT_WAREHOUSES.find((w) => w.code === filterWarehouseCode.value)?.id,
)

const productOptions = ref<{ id: number; label: string }[]>([])
const productSkuById = ref(new Map<number, string>())
/** 深挖二十二轮：业务仓库/产品目录失败独立收集落既有错误区，刷新失败保留旧目录 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}

async function loadDirectories() {
  const isCurrentLoadDirectories = loadDirectoriesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) {
    productOptions.value = MOCK_REPORT_PRODUCTS.filter(
      (p) => p.customerId === mockCustomerId.value,
    ).map((p) => ({ id: p.id, label: p.sku }))
    productSkuById.value = new Map(MOCK_REPORT_PRODUCTS.map((p) => [p.id, p.sku]))
    return
  }
  try {
    businessWarehouses.value = await listOmsBusinessWarehouses(getApiClient())
    if (!isCurrentLoadDirectories()) return
    setDirectoryError('businessWarehouses', null)
  } catch (error) {
    if (!isCurrentLoadDirectories()) return
    setDirectoryError('businessWarehouses', `业务仓库目录加载失败：${errorText(error)}`)
  }
  const { customerId } = apiContext.value
  if (customerId === undefined) return
  try {
    const products = await listOmsProducts(getApiClient(), customerId)
    if (!isCurrentLoadDirectories()) return
    productOptions.value = products.map((p) => ({ id: p.id, label: p.sku }))
    productSkuById.value = new Map(products.map((p) => [p.id, p.sku]))
    setDirectoryError('products', null)
  } catch (error) {
    if (!isCurrentLoadDirectories()) return
    setDirectoryError('products', `产品目录加载失败：${errorText(error)}`)
  }
}

// ---------------------------------------------------------------------------
// 报表回读（合计以后端 totals 为准，页面不自算）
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
  try {
    if (realMode) {
      analysis.value = await getOmsInventoryAnalysis(getApiClient(), account.value, {
        ...win,
        warehouseId: filterWarehouseId.value,
        productId: filterProductId.value,
      })
    } else {
      const result = periodAnalysisLocal(mockDataset!.txs, {
        customerId: mockCustomerId.value,
        warehouseId: mockWarehouseId.value,
        productId: filterProductId.value,
        fromIso: win.from,
        toIso: win.to,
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
  filterWarehouseId.value = undefined
  filterWarehouseCode.value = ''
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

function warehouseText(row: PeriodRowDto): string {
  if (realMode) return warehouseCodeById.value.get(row.warehouseId) ?? String(row.warehouseId)
  return (
    MOCK_REPORT_WAREHOUSES.find((w) => w.id === row.warehouseId)?.code ?? String(row.warehouseId)
  )
}
</script>

<template>
  <section class="inventory-analysis">
    <header class="page-head">
      <div>
        <h2>库存分析</h2>
        <p class="hint">
          期间统计（本客户范围由账号定界）：明细按 仓 × 产品 × 质量 分行（次品单独列行）， 合计 =
          明细逐列之和（后端生成、页面不自算）；期初/期末为负的行即数据异常， 高亮标记并照实呈现。
        </p>
      </div>
    </header>

    <div class="toolbar">
      <el-select
        v-if="realMode"
        v-model="filterWarehouseId"
        clearable
        placeholder="仓库（全部）"
        class="filter-item"
        data-testid="oms-statistics-inventory-filter-warehouse"
      >
        <el-option v-for="w in businessWarehouses" :key="w.id" :value="w.id" :label="w.code" />
      </el-select>
      <el-select
        v-else
        v-model="filterWarehouseCode"
        clearable
        placeholder="仓库（全部）"
        class="filter-item"
        data-testid="oms-statistics-inventory-filter-warehouse"
      >
        <el-option v-for="w in mockWarehouses" :key="w.code" :value="w.code" :label="w.code" />
      </el-select>
      <el-select
        v-model="filterProductId"
        clearable
        placeholder="产品（全部）"
        class="filter-item-lg"
        data-testid="oms-statistics-inventory-filter-product"
      >
        <el-option v-for="p in productOptions" :key="p.id" :value="p.id" :label="p.label" />
      </el-select>
      <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
      <div data-testid="oms-statistics-inventory-filter-range">
        <el-date-picker
          v-model="filterRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          start-placeholder="统计开始"
          end-placeholder="统计结束"
          class="filter-range"
        />
      </div>
      <el-button type="primary" data-testid="oms-statistics-inventory-query" @click="onQuery">
        查询
      </el-button>
      <el-button data-testid="oms-statistics-inventory-reset" @click="onReset">重置</el-button>
    </div>

    <el-alert
      v-if="pageError || directoryError"
      :title="[pageError, directoryError].filter(Boolean).join('；')"
      type="error"
      show-icon
      :closable="false"
      data-testid="oms-statistics-inventory-error"
    />

    <el-alert
      v-if="anomalies.length > 0"
      type="warning"
      show-icon
      :closable="false"
      data-testid="oms-statistics-inventory-anomalies"
      :title="`数据异常 ${anomalies.length} 行：统计值为负，已照实呈现并计入合计，请联系仓库核查账本流水。`"
    />

    <el-table
      :data="rows"
      border
      show-summary
      :summary-method="summaryMethod"
      :row-class-name="rowClassName"
      data-testid="oms-statistics-inventory-table"
    >
      <el-table-column label="仓库" min-width="120">
        <template #default="{ row }">{{ warehouseText(row) }}</template>
      </el-table-column>
      <el-table-column label="产品（SKU）" min-width="170">
        <template #default="{ row }">
          {{ productSkuById.get(row.productId) ?? String(row.productId) }}
        </template>
      </el-table-column>
      <el-table-column label="质量" width="80">
        <template #default="{ row }">
          <el-tag :type="row.quality === 'DEFECTIVE' ? 'danger' : 'success'" size="small">
            {{ QUALITY_LABELS[row.quality] ?? row.quality }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="openingQty" label="期初" width="80" align="right" />
      <el-table-column prop="inboundQty" label="入库" width="80" align="right" />
      <el-table-column prop="returnQty" label="退件" width="80" align="right" />
      <el-table-column prop="transferQty" label="移库" width="80" align="right" />
      <el-table-column prop="outboundQty" label="出库" width="80" align="right" />
      <el-table-column prop="adjustQty" label="调整" width="80" align="right" />
      <el-table-column prop="stocktakeQty" label="盘点" width="80" align="right" />
      <el-table-column prop="disposalQty" label="处置" width="80" align="right" />
      <el-table-column prop="closingQty" label="期末" width="80" align="right" />
      <el-table-column label="异常" min-width="200">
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

/* OMS 客户自助：费用/余额数字等宽、时间线与状态呈现 */
.tl-step{font-weight:600;color:var(--fs-navy-900)}
.tl-arrow{color:var(--fs-navy-300)}
.anomaly-text{color:var(--fs-exception);font-weight:700}
.secret{font-variant-numeric:tabular-nums;word-break:break-all}
.codes{font-variant-numeric:tabular-nums}
.full-width{width:100%}
</style>
