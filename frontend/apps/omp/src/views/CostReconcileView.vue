<script setup lang="ts">
import { computed } from 'vue'
import {
  MOCK_FEE_DOCUMENTS,
  feeDocumentCostTotal,
  feeDocumentReceivableTotal,
  formatMoney,
  profitOf,
  profitRateOf,
  sumMoney,
} from '@fleex/shared'

/**
 * 成本对账：费用单双面（应收/成本）对照。
 * 未计成本单据恒标「未计成本」、利润不可用——不学领星以收入充利润（批次 M3 修正）；
 * 汇总利润只统计已计成本单据并注明口径。
 */
const docs = MOCK_FEE_DOCUMENTS
const calculated = computed(() => docs.filter((d) => d.costStatus === 'CALCULATED'))
const totals = computed(() => ({
  receivable: sumMoney(calculated.value.map((d) => feeDocumentReceivableTotal(d))),
  cost: sumMoney(calculated.value.map((d) => feeDocumentCostTotal(d))),
  profit: sumMoney(calculated.value.map((d) => profitOf(d) ?? '0')),
}))
</script>

<template>
  <div>
    <h2>成本对账</h2>
    <el-alert
      type="info"
      :closable="false"
      style="margin-bottom: 12px"
      :title="`汇总仅含已计成本单据 ${calculated.length} 张：应收 ${formatMoney(totals.receivable)} / 成本 ${formatMoney(totals.cost)} / 利润 ${formatMoney(totals.profit)}；未计成本单据不入利润汇总`"
    />
    <el-table :data="docs" border data-testid="omp-cost-reconcile-table">
      <el-table-column prop="docNo" label="费用单号" min-width="170" />
      <el-table-column prop="customerCode" label="客户" width="100" />
      <el-table-column label="应收" width="120" align="right">
        <template #default="{ row }">{{ formatMoney(feeDocumentReceivableTotal(row)) }}</template>
      </el-table-column>
      <el-table-column label="成本" width="120" align="right">
        <template #default="{ row }">
          <el-tag v-if="row.costStatus === 'NOT_CALCULATED'" type="warning">未计成本</el-tag>
          <span v-else>{{ formatMoney(feeDocumentCostTotal(row)) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="利润" width="120" align="right">
        <template #default="{ row }">
          <span v-if="profitOf(row) !== null">{{ formatMoney(profitOf(row) ?? '0') }}</span>
          <span v-else class="na">—（利润口径不可用）</span>
        </template>
      </el-table-column>
      <el-table-column label="利润率" width="110" align="right">
        <template #default="{ row }">{{ profitRateOf(row) ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="备注" min-width="240">
        <template #default="{ row }">{{ row.costNote ?? '' }}</template>
      </el-table-column>
    </el-table>
  </div>
</template>

<style scoped>
.na {
  color: var(--el-text-color-secondary);
}
</style>
