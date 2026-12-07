<script setup lang="ts">
import { computed } from 'vue'
import { customerStockRows, omsSelectableStockProducts } from '@fleex/shared'
import { session } from '../session'

/**
 * 产品库存列表（第 3 波 #23，客户视图）：
 * 总库存 = 可用 + 锁定（不含在途，在途单列）；
 * 产品选择器口径：只列可用库存 > 0 的产品（下方选择器演示同一口径）。
 */
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const rows = computed(() => customerStockRows(customerCode.value))
const selectable = computed(() => omsSelectableStockProducts(customerCode.value))
</script>

<template>
  <div>
    <h2 class="page-title">产品库存</h2>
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
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.section-title {
  font-size: 15px;
  margin: 20px 0 10px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
</style>
