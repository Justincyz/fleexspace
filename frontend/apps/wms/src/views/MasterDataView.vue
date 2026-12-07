<script setup lang="ts">
import { computed, ref } from 'vue'
import { listLocations, listZones, MOCK_PRODUCTS, productVolumetricWeightKg } from '@fleex/shared'
import { session } from '../session'

const props = defineProps<{ tab?: 'zones' | 'locations' | 'products' }>()
const activeTab = ref(props.tab ?? 'zones')

/** WMS 只见员工可见仓（§8.2 数据范围）；当前仓来自壳上下文 */
const warehouseCode = computed(() => session.currentWarehouseCode ?? '')

const zones = computed(() => listZones(warehouseCode.value))
const locations = computed(() => listLocations(warehouseCode.value))
/** 产品只读：本仓有货/可作业的产品口径以主数据为准，维护在 OMS/OMP 侧 */
const products = computed(() =>
  MOCK_PRODUCTS.filter((p) => p.status === '已审核').map((p) => ({ ...p })),
)

function zoneName(zoneCode: string): string {
  return zones.value.find((z) => z.code === zoneCode)?.name ?? zoneCode
}
</script>

<template>
  <div>
    <h2 class="page-title">基础数据（{{ warehouseCode }}）</h2>
    <el-tabs v-model="activeTab" data-testid="wms-master-data-tabs">
      <el-tab-pane label="库区" name="zones" data-testid="wms-master-data-tab-zones">
        <el-table :data="zones" border data-testid="wms-master-data-zones-table">
          <el-table-column prop="code" label="库区编码" width="170" />
          <el-table-column prop="name" label="库区名称" min-width="160" />
          <el-table-column label="类型" width="110">
            <template #default="{ row }">
              <el-tag
                :type="
                  row.zoneType === '正品区'
                    ? 'success'
                    : row.zoneType === '次品区'
                      ? 'warning'
                      : 'info'
                "
              >
                {{ row.zoneType }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag :type="row.enabled ? 'success' : 'info'">{{
                row.enabled ? '启用' : '停用'
              }}</el-tag>
              <el-tag v-if="row.system" type="info" class="tag-gap">系统</el-tag>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="库位" name="locations" data-testid="wms-master-data-tab-locations">
        <el-table :data="locations" border data-testid="wms-master-data-locations-table">
          <el-table-column prop="code" label="库位编码" width="190" />
          <el-table-column label="所属库区" min-width="180">
            <template #default="{ row }"
              >{{ zoneName(row.zoneCode) }}（{{ row.zoneCode }}）</template
            >
          </el-table-column>
          <el-table-column label="状态" width="140">
            <template #default="{ row }">
              <el-tag :type="row.enabled ? 'success' : 'info'">{{
                row.enabled ? '启用' : '停用'
              }}</el-tag>
              <el-tag v-if="row.system" type="info" class="tag-gap">系统虚拟库位</el-tag>
            </template>
          </el-table-column>
        </el-table>
        <p class="note">系统虚拟库位（Virtual_Location）不可删除、不可停用（TC-WP02-009）。</p>
      </el-tab-pane>

      <el-tab-pane label="产品（只读）" name="products" data-testid="wms-master-data-tab-products">
        <el-table :data="products" border data-testid="wms-master-data-products-table">
          <el-table-column prop="sku" label="SKU" min-width="170" />
          <el-table-column prop="barcode" label="条码" min-width="170" />
          <el-table-column prop="name" label="产品名称" min-width="150" />
          <el-table-column label="尺寸（cm）" width="150">
            <template #default="{ row }"
              >{{ row.lengthCm }}×{{ row.widthCm }}×{{ row.heightCm }}</template
            >
          </el-table-column>
          <el-table-column label="重量（kg）" width="100">
            <template #default="{ row }">{{ row.weightKg }}</template>
          </el-table-column>
          <el-table-column label="体积重（kg）" width="110">
            <template #default="{ row }">{{ productVolumetricWeightKg(row).toFixed(2) }}</template>
          </el-table-column>
          <el-table-column label="新品维护" width="120">
            <template #default="{ row }">
              <el-tag v-if="row.isNewPending" type="warning">待维护</el-tag>
              <span v-else>已维护</span>
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          产品主数据在 OMS 维护、OMP 审核；WMS
          侧只读，首入仓时经「新品维护」核对尺寸重量后方可上架。
        </p>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.tag-gap {
  margin-left: 4px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
</style>
