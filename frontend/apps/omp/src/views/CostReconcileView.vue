<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  sharedMockBillingState,
  feeDocumentCostTotal,
  feeDocumentFromDto,
  feeDocumentReceivableTotal,
  formatMoney,
  getApiClient,
  isRealApiMode,
  listOmpCustomers,
  listOmpFeeDocuments,
  pageErrorText,
  profitOf,
  profitRateOf,
  sumMoney,
  type CustomerDto,
  type FeeDocumentRecord,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealDocsSeq = useRequestSeq()

/**
 * 成本对账：费用单双面（应收/成本）对照。
 * 未计成本单据恒标「未计成本」、利润不可用——不学领星以收入充利润（批次 M3 修正）；
 * 汇总利润只统计已计成本单据并注明口径。
 * mock-only 页接线（§102 登记）：real 按客户走契约 GET /fee-documents
 * 回读（customerId 必填为契约口径），不再呈演示单据；mock 本地同语义。
 */
const realMode = isRealApiMode()
// mock 同账单例（深挖三十轮）：与费用页/账单页同读一本账
const docs = ref<FeeDocumentRecord[]>(realMode ? [] : sharedMockBillingState().feeDocuments)
const realCustomers = ref<CustomerDto[]>([])
const selectedCustomerId = ref<number | undefined>(undefined)
const loadError = ref('')

async function loadRealDocs() {
  const isCurrentLoadRealDocs = loadRealDocsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const customer = realCustomers.value.find((c) => c.id === selectedCustomerId.value)
  if (!customer) {
    docs.value = []
    return
  }
  try {
    const dtos = await listOmpFeeDocuments(getApiClient(), customer.id)
    if (!isCurrentLoadRealDocs()) return
    const warehouseCodeById = new Map(
      (session.result?.warehouses ?? [])
        .filter((w) => w.id !== undefined)
        .map((w) => [w.id as number, w.code] as const),
    )
    docs.value = dtos.map((dto) =>
      feeDocumentFromDto(dto, {
        customerCode: customer.code,
        warehouseCode:
          dto.warehouseId === null
            ? ''
            : (warehouseCodeById.get(dto.warehouseId) ?? String(dto.warehouseId)),
      }),
    )
    loadError.value = ''
  } catch (error) {
    if (!isCurrentLoadRealDocs()) return
    loadError.value = `费用单加载失败：${pageErrorText(error)}`
  }
}

onMounted(async () => {
  if (!realMode) return
  try {
    realCustomers.value = await listOmpCustomers(getApiClient())
    selectedCustomerId.value = realCustomers.value[0]?.id
    await loadRealDocs()
  } catch (error) {
    loadError.value = `客户目录加载失败：${pageErrorText(error)}`
  }
})

const calculated = computed(() => docs.value.filter((d) => d.costStatus === 'CALCULATED'))
const totals = computed(() => ({
  receivable: sumMoney(calculated.value.map((d) => feeDocumentReceivableTotal(d))),
  cost: sumMoney(calculated.value.map((d) => feeDocumentCostTotal(d))),
  profit: sumMoney(calculated.value.map((d) => profitOf(d) ?? '0')),
}))
</script>

<template>
  <div>
    <h2>成本对账</h2>
    <div v-if="realMode" class="toolbar">
      <span class="muted">客户</span>
      <el-select
        v-model="selectedCustomerId"
        style="width: 260px"
        data-testid="omp-cost-reconcile-customer-select"
        @change="loadRealDocs"
      >
        <el-option
          v-for="c in realCustomers"
          :key="c.id"
          :label="`${c.code} ${c.name}`"
          :value="c.id"
        />
      </el-select>
    </div>
    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      :title="loadError"
      data-testid="omp-cost-reconcile-error"
    />
    <el-alert
      type="info"
      :closable="false"
      style="margin-bottom: 12px"
      :title="`汇总仅含已计成本单据 ${calculated.length} 张：应收 ${formatMoney(totals.receivable)} / 成本 ${formatMoney(totals.cost)} / 利润 ${formatMoney(totals.profit)}；未计成本单据不入利润汇总`"
    />
    <el-table :data="docs" border data-testid="omp-cost-reconcile-table" empty-text="暂无符合条件的数据">
      <el-table-column prop="docNo" label="费用单号" min-width="170" / empty-text="暂无符合条件的数据">
      <el-table-column prop="customerCode" label="客户" width="100" / empty-text="暂无符合条件的数据">
      <el-table-column label="应收" width="120" align="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ formatMoney(feeDocumentReceivableTotal(row)) }}</template>
      </el-table-column>
      <el-table-column label="成本" width="120" align="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <el-tag v-if="row.costStatus === 'NOT_CALCULATED'" type="warning" class="fs-early-warning">未计成本</el-tag>
          <span v-else>{{ formatMoney(feeDocumentCostTotal(row)) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="利润" width="120" align="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <span v-if="profitOf(row) !== null">{{ formatMoney(profitOf(row) ?? '0') }}</span>
          <span v-else class="na">—（利润口径不可用）</span>
        </template>
      </el-table-column>
      <el-table-column label="利润率" width="110" align="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ profitRateOf(row) ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="备注" min-width="240" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ row.costNote ?? '' }}</template>
      </el-table-column>
    </el-table>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}
.muted {
  color: var(--fs-text-secondary);
  font-size: 13px;
}
.na {
  color: var(--el-text-color-secondary);
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
