<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  formatDateTimeInTimeZone,
  MOCK_RETURNS,
  statusLabel,
  type ReturnRecord,
} from '@fleex/shared'
import { session } from '../session'

/**
 * 退件处理（第 3 波 · 退件链呈现）：收货登记 → 清点（正品/次品分流落点）→ 上架。
 * 到仓状态定于收货登记时点（复核 F3）；未清点退件与正品出库隔离（批次 H 实测口径）。
 */
const props = defineProps<{ tab?: 'receiving' | 'counting' | 'putaway' }>()
const activeTab = ref(props.tab ?? 'receiving')
const returns = ref<ReturnRecord[]>(
  MOCK_RETURNS.map((r) => ({ ...r, lines: r.lines.map((l) => ({ ...l })) })),
)
const warehouseTz = computed(
  () =>
    session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone ??
    'UTC',
)

function registerReceipt(row: ReturnRecord) {
  row.status = 'received'
  row.arrivedAtIso = new Date().toISOString()
  ElMessage.success('退件已登记到仓：到仓状态以登记时点为准（F3）')
}

function count(row: ReturnRecord) {
  for (const line of row.lines) {
    if (line.goodQty + line.defectiveQty !== line.qty) {
      return ElMessage.error(`${line.sku} 清点数（正品+次品）须等于到仓数`)
    }
    line.locationCode = line.defectiveQty > 0 ? 'MUSEKW01 / MUSEKW02' : 'MUSEKW01'
  }
  row.status = 'counted'
  ElMessage.success('清点完成：正品落 MUSEKW01、次品落 MUSEKW02（异常必有落点）')
}

function putaway(row: ReturnRecord) {
  row.status = 'putaway'
  ElMessage.success('退件已上架：正品回可用库存，次品隔离存放、不可出库')
}
</script>

<template>
  <div>
    <h2 class="page-title">退件处理（{{ session.currentWarehouseCode }}）</h2>
    <el-tabs v-model="activeTab" data-testid="wms-returns-tabs">
      <el-tab-pane label="收货登记" name="receiving" data-testid="wms-returns-tab-receiving">
        <el-table :data="returns" border data-testid="wms-returns-receiving-table">
          <el-table-column prop="code" label="退件单号" width="160" />
          <el-table-column prop="trackingNo" label="退件跟踪号" min-width="170" />
          <el-table-column prop="customerCode" label="客户" width="100" />
          <el-table-column label="到仓时间（登记时点）" width="190">
            <template #default="{ row }">
              {{
                row.arrivedAtIso
                  ? formatDateTimeInTimeZone(row.arrivedAtIso, warehouseTz)
                  : '未登记'
              }}
            </template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">{{ statusLabel('returnOrder', row.status) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="120">
            <template #default="{ row }">
              <el-button
                v-if="row.status === 'forecast'"
                size="small"
                type="primary"
                :data-testid="`wms-returns-row-register-${row.code}`"
                @click="registerReceipt(row)"
              >
                登记到仓
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
      <el-tab-pane label="清点" name="counting" data-testid="wms-returns-tab-counting">
        <el-table :data="returns" border data-testid="wms-returns-counting-table">
          <el-table-column prop="code" label="退件单号" width="160" />
          <el-table-column label="SKU" min-width="180">
            <template #default="{ row }">{{ row.lines[0]?.sku }}</template>
          </el-table-column>
          <el-table-column label="到仓数" width="90">
            <template #default="{ row }">{{ row.lines[0]?.qty }}</template>
          </el-table-column>
          <el-table-column label="正品" width="150">
            <template #default="{ row }">
              <el-input-number
                v-model="row.lines[0].goodQty"
                :min="0"
                size="small"
                :data-testid="`wms-returns-row-good-qty-input-${row.code}`"
              />
            </template>
          </el-table-column>
          <el-table-column label="次品" width="150">
            <template #default="{ row }">
              <el-input-number
                v-model="row.lines[0].defectiveQty"
                :min="0"
                size="small"
                :data-testid="`wms-returns-row-defective-qty-input-${row.code}`"
              />
            </template>
          </el-table-column>
          <el-table-column label="落点" width="190">
            <template #default="{ row }">{{ row.lines[0]?.locationCode || '清点后分配' }}</template>
          </el-table-column>
          <el-table-column label="操作" width="110">
            <template #default="{ row }">
              <el-button
                v-if="row.status === 'received'"
                size="small"
                type="primary"
                :data-testid="`wms-returns-row-count-${row.code}`"
                @click="count(row)"
              >
                提交清点
              </el-button>
            </template>
          </el-table-column>
        </el-table>
        <p class="note">未清点退件与正品出库隔离；次品落次品区、不可出库（批次 H 实测口径）。</p>
      </el-tab-pane>
      <el-tab-pane label="上架" name="putaway" data-testid="wms-returns-tab-putaway">
        <el-table
          data-testid="wms-returns-putaway-table"
          :data="returns.filter((r) => r.status === 'counted' || r.status === 'putaway')"
          border
        >
          <el-table-column prop="code" label="退件单号" width="160" />
          <el-table-column label="SKU" min-width="180">
            <template #default="{ row }">{{ row.lines[0]?.sku }}</template>
          </el-table-column>
          <el-table-column label="正品/次品" width="120">
            <template #default="{ row }">
              {{ row.lines[0]?.goodQty }} / {{ row.lines[0]?.defectiveQty }}
            </template>
          </el-table-column>
          <el-table-column label="落点" width="190">
            <template #default="{ row }">{{ row.lines[0]?.locationCode }}</template>
          </el-table-column>
          <el-table-column label="操作" width="110">
            <template #default="{ row }">
              <el-button
                v-if="row.status === 'counted'"
                size="small"
                type="primary"
                :data-testid="`wms-returns-row-putaway-${row.code}`"
                @click="putaway(row)"
              >
                上架
              </el-button>
              <span v-else>已上架</span>
            </template>
          </el-table-column>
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
