<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  customerStockRows,
  getApiClient,
  getOmsStockSummary,
  isRealApiMode,
  listOmsProductStockRows,
  listSelectableProducts,
  omsSelectableStockProducts,
  pageErrorText,
  type OmsStockSummary,
  type OmsProductStockRowDto,
  type SelectableProductDto,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealRowsSeq = useRequestSeq()
const loadRealSelectableSeq = useRequestSeq()

/**
 * 产品库存列表（第 3 波 #23，客户视图）：
 * 总库存 = 可用 + 锁定（不含在途，在途单列）；
 * 产品选择器口径：只列可用库存 > 0 的产品（下方选择器演示同一口径）。
 */
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
/**
 * 契约缺口三面前端接线（backend §135）：real 走库存汇总
 * GET /report/stock + 逐产品全量行 GET /report/stock/products
 * （锁定/在途/次品/主库位，仓可切换）+ 可下单产品
 * GET /outbound-orders/selectable-products（可用 > 0 口径）。
 * mock 本地同语义不变。
 */
const realMode = isRealApiMode()
const rows = computed(() => (realMode ? [] : customerStockRows(customerCode.value)))
const selectable = computed(() => (realMode ? [] : omsSelectableStockProducts(customerCode.value)))
const summary = ref<OmsStockSummary | null>(null)
const realSelectable = ref<SelectableProductDto[]>([])
const realRows = ref<OmsProductStockRowDto[]>([])
const realWarehouseId = ref<number | undefined>(undefined)
/**
 * 分源错误（深挖二十八轮）：三路加载各自记账，任一路成功只清自己
 * 那条、不掩盖其他路失败；全清后错误区消失（此前成功不清、旧错常驻）。
 */
const loadErrors = ref<Record<string, string>>({})
const loadError = computed(() => Object.values(loadErrors.value).join('；'))
const realWarehouses = computed(() => session.result?.warehouses ?? [])

async function loadRealRows() {
  const isCurrentLoadRealRows = loadRealRowsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    const rows = await listOmsProductStockRows(
      getApiClient(),
      session.result?.profile.account ?? '',
      realWarehouseId.value,
    )
    if (!isCurrentLoadRealRows()) return
    realRows.value = Array.isArray(rows) ? rows : []
    delete loadErrors.value.rows
  } catch (error) {
    if (!isCurrentLoadRealRows()) return
    loadErrors.value = {
      ...loadErrors.value,
      rows: `产品库存全量行加载失败：${pageErrorText(error)}`,
    }
  }
}

async function loadRealSelectable() {
  const isCurrentLoadRealSelectable = loadRealSelectableSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const customerId = sessionContext().customerId
  if (customerId === undefined || realWarehouseId.value === undefined) return
  try {
    realSelectable.value = await listSelectableProducts(
      getApiClient(),
      customerId,
      realWarehouseId.value,
    )
    if (!isCurrentLoadRealSelectable()) return
    delete loadErrors.value.selectable
  } catch (error) {
    if (!isCurrentLoadRealSelectable()) return
    loadErrors.value = {
      ...loadErrors.value,
      selectable: `可下单产品加载失败：${pageErrorText(error)}`,
    }
  }
}

onMounted(async () => {
  if (!realMode) return
  realWarehouseId.value = realWarehouses.value[0]?.id
  try {
    summary.value = await getOmsStockSummary(getApiClient(), session.result?.profile.account ?? '')
    delete loadErrors.value.summary
  } catch (error) {
    loadErrors.value = { ...loadErrors.value, summary: `库存汇总加载失败：${pageErrorText(error)}` }
  }
  await loadRealRows()
  await loadRealSelectable()
})

async function onWarehouseChange() {
  await loadRealRows()
  await loadRealSelectable()
}
</script>

<template>
  <div>
    <h2 class="page-title">产品库存</h2>
    <template v-if="realMode">
      <el-alert
        type="info"
        :closable="false"
        style="margin-bottom: 12px"
        data-testid="oms-product-stock-real-note"
        title="真实数据：库存汇总、逐产品全量库存行（锁定/在途/次品/主库位）与可下单产品（可用 > 0）均来自服务端。"
      />
      <el-alert
        v-if="loadError"
        type="error"
        :closable="false"
        style="margin-bottom: 12px"
        :title="loadError"
        data-testid="oms-product-stock-error"
      />
      <el-descriptions v-if="summary" :column="4" border data-testid="oms-product-stock-summary">
        <el-descriptions-item label="在库（含锁定）">{{
          summary.stockInWarehouse
        }}</el-descriptions-item>
        <el-descriptions-item label="在途">{{ summary.stockInTransit }}</el-descriptions-item>
        <el-descriptions-item label="合计（OMS 口径）">{{
          summary.stockTotalOmsCaliber
        }}</el-descriptions-item>
        <el-descriptions-item label="已审核在册产品">{{
          summary.approvedProductCount
        }}</el-descriptions-item>
      </el-descriptions>
      <div class="toolbar">
        <span class="muted">仓库</span>
        <el-select
          v-model="realWarehouseId"
          style="width: 260px"
          data-testid="oms-product-stock-warehouse-select"
          @change="onWarehouseChange"
        >
          <el-option
            v-for="w in realWarehouses"
            :key="w.id"
            :label="`${w.code} ${w.name}`"
            :value="w.id"
          />
        </el-select>
      </div>
      <el-table :data="realRows" border data-testid="oms-product-stock-table">
        <el-table-column prop="sku" label="SKU" min-width="200" />
        <el-table-column prop="productName" label="产品名" min-width="160" />
        <el-table-column prop="availableQty" label="可用" width="90" />
        <el-table-column prop="lockedQty" label="锁定" width="90" />
        <el-table-column prop="totalQty" label="总库存" width="100" />
        <el-table-column prop="inTransitQty" label="在途" width="90" />
        <el-table-column prop="defectiveQty" label="次品" width="90" />
        <el-table-column label="主库位" width="130">
          <template #default="{ row }">{{ row.locationCode ?? '—' }}</template>
        </el-table-column>
      </el-table>
      <p class="note">总库存 = 可用 + 锁定，不含在途（在途单列）；次品分列不入正品口径。</p>
      <h3 class="section-title">可下单产品（只列可用库存 &gt; 0）</h3>
      <el-table :data="realSelectable" border data-testid="oms-product-stock-selectable-table">
        <el-table-column prop="sku" label="SKU" min-width="200" />
        <el-table-column prop="availableQty" label="可用" width="90" />
      </el-table>
      <p class="note">可下单产品只列可用库存 &gt; 0（与下单选择器同口径）。</p>
    </template>
    <template v-else>
      <el-table :data="rows" border data-testid="oms-product-stock-table">
        <el-table-column prop="sku" label="SKU" min-width="200" />
        <el-table-column prop="productName" label="产品名" min-width="160" />
        <el-table-column prop="availableQty" label="可用" width="90" />
        <el-table-column prop="lockedQty" label="锁定" width="90" />
        <el-table-column prop="totalQty" label="总库存" width="100" />
        <el-table-column prop="inTransitQty" label="在途" width="90" />
        <el-table-column prop="defectiveQty" label="次品" width="90" />
        <el-table-column prop="locationCode" label="主库位" width="130" />
      </el-table>
      <p class="note">总库存 = 可用 + 锁定，不含在途；在途 = Σ(预报−实收) + Σ(实收−已上架)。</p>

      <h3 class="section-title">产品选择器（口径演示：只列可用库存 &gt; 0）</h3>
      <el-select
        placeholder="选择产品"
        style="width: 320px"
        data-testid="oms-product-stock-product-select"
      >
        <el-option
          v-for="r in selectable"
          :key="r.sku"
          :label="`${r.sku}（可用 ${r.availableQty}）`"
          :value="r.sku"
        />
      </el-select>
      <p class="note">可用库存为 0 的产品不出现在选择器中（与列表全量呈现区分）。</p>
    </template>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 12px 0;
}
.muted {
  color: var(--fs-text-secondary);
  font-size: 13px;
}
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.section-title {
  font-size: 15px;
  margin: 20px 0 10px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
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
