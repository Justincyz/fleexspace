<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  formatDateTimeInTimeZone,
  MOCK_LOCATION_STOCK,
  MOCK_STOCK,
  MOCK_STOCK_FLOWS,
} from '@fleex/shared'
import { session } from '../session'

/**
 * 库存查询（第 3 波 #22）：产品库存 / 库位库存 / 库存流水三视图。
 * 总库存 = 可用 + 锁定（不含在途）；次品单列。
 */
const activeTab = ref('products')
const warehouseTz = computed(
  () =>
    session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone ??
    'UTC',
)
const stock = computed(() =>
  MOCK_STOCK.filter((s) => s.warehouseCode === session.currentWarehouseCode),
)
const locationStock = computed(() =>
  MOCK_LOCATION_STOCK.map((r) => {
    const zone = r.locationCode === 'MUSEKW02' ? 'MUSEAQ02（次品区）' : 'MUSEAQ01（正品区）'
    return { ...r, zone }
  }),
)
</script>

<template>
  <div>
    <h2 class="page-title">库存查询（{{ session.currentWarehouseCode }}）</h2>
    <el-tabs v-model="activeTab" data-testid="wms-stock-tabs">
      <el-tab-pane label="产品库存" name="products" data-testid="wms-stock-tab-products">
        <el-table :data="stock" border data-testid="wms-stock-products-table">
          <el-table-column prop="sku" label="SKU" min-width="200" />
          <el-table-column prop="customerCode" label="客户" width="110" />
          <el-table-column prop="availableQty" label="可用" width="90" />
          <el-table-column prop="lockedQty" label="锁定" width="90" />
          <el-table-column label="总库存" width="100">
            <template #default="{ row }">{{ row.availableQty + row.lockedQty }}</template>
          </el-table-column>
          <el-table-column prop="defectiveQty" label="次品" width="90" />
          <el-table-column prop="locationCode" label="主库位" width="130" />
        </el-table>
        <p class="note">总库存 = 可用 + 锁定，不含在途（在途 = Σ(预报−实收) + Σ(实收−已上架)）。</p>
      </el-tab-pane>
      <el-tab-pane label="库位库存" name="locations" data-testid="wms-stock-tab-locations">
        <el-table :data="locationStock" border data-testid="wms-stock-locations-table">
          <el-table-column prop="locationCode" label="库位" width="150" />
          <el-table-column prop="zone" label="库区" width="180" />
          <el-table-column prop="sku" label="SKU" min-width="200" />
          <el-table-column prop="qty" label="数量" width="90" />
        </el-table>
      </el-tab-pane>
      <el-tab-pane label="库存流水" name="flows" data-testid="wms-stock-tab-flows">
        <el-table :data="MOCK_STOCK_FLOWS" border data-testid="wms-stock-flows-table">
          <el-table-column prop="id" label="流水号" width="100" />
          <el-table-column prop="sku" label="SKU" min-width="190" />
          <el-table-column prop="type" label="类型" width="90" />
          <el-table-column prop="qtyDelta" label="变动" width="90" />
          <el-table-column prop="locationCode" label="库位" width="120" />
          <el-table-column label="时间（仓库时区）" width="180">
            <template #default="{ row }">{{
              formatDateTimeInTimeZone(row.atIso, warehouseTz)
            }}</template>
          </el-table-column>
          <el-table-column prop="operator" label="操作人" width="120" />
          <el-table-column prop="refCode" label="关联单据" width="150" />
        </el-table>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
</style>
