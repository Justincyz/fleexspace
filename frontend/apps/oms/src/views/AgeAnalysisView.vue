<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  ageAnalysisLocal,
  buildMockReportDataset,
  getApiClient,
  getOmsAgeAnalysis,
  isRealApiMode,
  listOmsBusinessWarehouses,
  listOmsProducts,
  MOCK_REPORT_CUSTOMERS,
  MOCK_REPORT_PRODUCTS,
  MOCK_REPORT_WAREHOUSES,
  type AgeAnalysisDto,
  type AgeRowDto,
  type OmsBusinessWarehouseDto,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadDirectoriesSeq = useRequestSeq()
const loadAnalysisSeq = useRequestSeq()

/**
 * 库龄分析（OMS 客户面；统计分析两页接线包 2026-12-10，契约 OMS
 * v1.0.18，后端 backend/README §63，服务 InventoryReportService）：
 * - GET /api/oms/report/age-analysis：asOf 统计日期（缺省当日 UTC），
 *   warehouseId / productId 可选；客户范围由 account 归属客户在服务端
 *   定界（不自报 customerId）；子账号无「统计分析/库龄分析」菜单权限
 *   回 403，页面透传原文呈现。与 OMP 同名报表同服务同口径。
 * - 口径：库龄 = asOf − 上架日期 + 1（上架日为第 1 天），五段 0~30 /
 *   31~60 / 61~90 / 91~180 / >180；明细按 仓 × 产品 × 质量 分行（次品
 *   单独列行）；重量/体积/申报价值按产品计量汇总，平均库龄为件数
 *   加权；合计行同表呈现，数值以后端 totals 回读为准、页面不自算。
 * - 段量/在库件数为负的行带 anomaly 标记（脏账场景），高亮 + 原因原文
 *   呈现、数值照实不修正。
 * mock 模式同语义保形：本地规则 ageAnalysisLocal 按当前演示客户定界，
 * 演示数据为报表页专属种子（buildMockReportDataset 的批次行，与期间
 * 统计期末勾稽）。
 */
const realMode = isRealApiMode()
const apiContext = computed(() => sessionContext())
const account = computed(() => session.result?.profile.account ?? '')
const customerCode = computed(() => session.result?.profile.customerCode ?? '')

function errorText(error: unknown): string {
  return pageErrorText(error)
}

// ---------------------------------------------------------------------------
// 筛选（仓库/产品可选 + 统计日期；客户范围由账号定界、无客户筛选）
// ---------------------------------------------------------------------------

function todayDateString(): string {
  return new Date().toISOString().slice(0, 10)
}

const filterWarehouseId = ref<number | undefined>(undefined)
const filterWarehouseCode = ref('')
const filterProductId = ref<number | undefined>(undefined)
const filterAsOf = ref<string>(todayDateString())

const businessWarehouses = ref<OmsBusinessWarehouseDto[]>([])
const warehouseCodeById = computed(
  () => new Map(businessWarehouses.value.map((w) => [w.id, w.code])),
)
const mockWarehouses = computed(() => session.result?.warehouses ?? [])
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
const analysis = ref<AgeAnalysisDto | null>(null)
const pageError = ref('')

const rows = computed<AgeRowDto[]>(() => analysis.value?.rows ?? [])
const totals = computed(() => analysis.value?.totals ?? null)
const anomalyCount = computed(() => rows.value.filter((r) => r.anomaly).length)

async function loadAnalysis() {
  const isCurrentLoadAnalysis = loadAnalysisSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  pageError.value = ''
  try {
    if (realMode) {
      analysis.value = await getOmsAgeAnalysis(getApiClient(), account.value, {
        asOf: filterAsOf.value || undefined,
        warehouseId: filterWarehouseId.value,
        productId: filterProductId.value,
      })
    } else {
      analysis.value = ageAnalysisLocal(mockDataset!.batches, MOCK_REPORT_PRODUCTS, {
        customerId: mockCustomerId.value,
        warehouseId: mockWarehouseId.value,
        productId: filterProductId.value,
        asOf: filterAsOf.value || todayDateString(),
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
  filterWarehouseId.value = undefined
  filterWarehouseCode.value = ''
  filterProductId.value = undefined
  filterAsOf.value = todayDateString()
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

function warehouseText(row: AgeRowDto): string {
  if (realMode) return warehouseCodeById.value.get(row.warehouseId) ?? String(row.warehouseId)
  return (
    MOCK_REPORT_WAREHOUSES.find((w) => w.id === row.warehouseId)?.code ?? String(row.warehouseId)
  )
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
          在库批次按上架日期算库龄（统计日 − 上架日期 + 1），五段分行呈现（本客户范围由账号
          定界）：明细按 仓 × 产品 × 质量 分行（次品单独列行），合计 = 明细逐列之和
          （后端生成、页面不自算）。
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
        data-testid="oms-statistics-aging-filter-warehouse"
      >
        <el-option v-for="w in businessWarehouses" :key="w.id" :value="w.id" :label="w.code" />
      </el-select>
      <el-select
        v-else
        v-model="filterWarehouseCode"
        clearable
        placeholder="仓库（全部）"
        class="filter-item"
        data-testid="oms-statistics-aging-filter-warehouse"
      >
        <el-option v-for="w in mockWarehouses" :key="w.code" :value="w.code" :label="w.code" />
      </el-select>
      <el-select
        v-model="filterProductId"
        clearable
        placeholder="产品（全部）"
        class="filter-item-lg"
        data-testid="oms-statistics-aging-filter-product"
      >
        <el-option v-for="p in productOptions" :key="p.id" :value="p.id" :label="p.label" />
      </el-select>
      <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
      <div data-testid="oms-statistics-aging-filter-asof">
        <el-date-picker
          v-model="filterAsOf"
          type="date"
          value-format="YYYY-MM-DD"
          placeholder="统计日期"
          class="filter-date"
        />
      </div>
      <el-button type="primary" data-testid="oms-statistics-aging-query" @click="onQuery">
        查询
      </el-button>
      <el-button data-testid="oms-statistics-aging-reset" @click="onReset">重置</el-button>
    </div>

    <el-alert
      v-if="pageError || directoryError"
      :title="[pageError, directoryError].filter(Boolean).join('；')"
      type="error"
      show-icon
      :closable="false"
      data-testid="oms-statistics-aging-error"
    />

    <el-alert
      v-if="anomalyCount > 0"
      type="warning"
      show-icon
      :closable="false"
      data-testid="oms-statistics-aging-anomalies"
      :title="`数据异常 ${anomalyCount} 行：库龄段量为负，已照实呈现并计入合计，请联系仓库核查账本。`"
    />

    <el-table
      :data="rows"
      border
      show-summary
      :summary-method="summaryMethod"
      :row-class-name="rowClassName"
      data-testid="oms-statistics-aging-table"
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
      <el-table-column prop="bucket0To30" label="0~30天" width="90" align="right" />
      <el-table-column prop="bucket31To60" label="31~60天" width="90" align="right" />
      <el-table-column prop="bucket61To90" label="61~90天" width="90" align="right" />
      <el-table-column prop="bucket91To180" label="91~180天" width="100" align="right" />
      <el-table-column prop="bucketOver180" label=">180天" width="90" align="right" />
      <el-table-column prop="totalQty" label="合计件数" width="90" align="right" />
      <el-table-column prop="totalWeightKg" label="重量(kg)" width="100" align="right">
        <template #default="{ row }">{{ fmtNumber(row.totalWeightKg) }}</template>
      </el-table-column>
      <el-table-column prop="totalVolumeCbm" label="体积(m³)" width="100" align="right">
        <template #default="{ row }">{{ fmtNumber(row.totalVolumeCbm) }}</template>
      </el-table-column>
      <el-table-column prop="totalDeclaredAmount" label="申报价值" width="100" align="right">
        <template #default="{ row }">{{ fmtNumber(row.totalDeclaredAmount) }}</template>
      </el-table-column>
      <el-table-column prop="averageAgeDays" label="平均库龄(天)" width="110" align="right">
        <template #default="{ row }">{{ fmtNumber(row.averageAgeDays) }}</template>
      </el-table-column>
      <el-table-column label="异常" min-width="180">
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
