<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  MOCK_TRANSSHIPMENTS,
  statusLabel,
  transshipmentCloseBlock,
  type TransshipmentRecord,
} from '@fleex/shared'
import { session } from '../session'

/**
 * 转运（第 3 波 · 转运链呈现）：收货 → 拣货 → 出库。
 * 关单闸（批次 D 缺陷修正）：多箱少收后不得关单，未收箱保留收货入口；
 * 领星「少收后出库即关单、未收箱再无收货入口」为新丢件风险，不复刻。
 * 转运全程不生成费用单（规格 §5.5）。
 */
const props = defineProps<{ tab?: 'receiving' | 'picking' | 'outbound' }>()
const activeTab = ref(props.tab ?? 'receiving')
const items = ref<TransshipmentRecord[]>(MOCK_TRANSSHIPMENTS.map((t) => ({ ...t })))

function receiveBox(row: TransshipmentRecord) {
  if (row.receivedBoxCount >= row.boxCount) return ElMessage.info('已收齐全部箱')
  row.receivedBoxCount += 1
  if (row.receivedBoxCount >= row.boxCount) row.status = 'received'
  ElMessage.success(`已收箱 ${row.receivedBoxCount}/${row.boxCount}`)
}

function pick(row: TransshipmentRecord) {
  row.status = 'picked'
  ElMessage.success('拣货完成')
}

function outbound(row: TransshipmentRecord) {
  const block = transshipmentCloseBlock(row)
  if (block) return ElMessage.error(block)
  row.status = 'completed'
  ElMessage.success('转运出库完成并关单（转运不生成费用单）')
}

function statusLabelOf(s: string): string {
  return statusLabel('transshipment', s)
}
</script>

<template>
  <div>
    <h2 class="page-title">转运（{{ session.currentWarehouseCode }}）</h2>
    <el-tabs v-model="activeTab" data-testid="wms-transshipment-tabs">
      <el-tab-pane label="收货" name="receiving" data-testid="wms-transshipment-tab-receiving">
        <el-table :data="items" border data-testid="wms-transshipment-receiving-table">
          <el-table-column prop="code" label="转运单号" width="160" />
          <el-table-column prop="trackingNo" label="跟踪号" min-width="170" />
          <el-table-column prop="customerCode" label="客户" width="100" />
          <el-table-column label="收箱进度" width="120">
            <template #default="{ row }">{{ row.receivedBoxCount }} / {{ row.boxCount }}</template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">{{ statusLabelOf(row.status) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="120">
            <template #default="{ row }">
              <el-button
                size="small"
                type="primary"
                :data-testid="`wms-transshipment-row-receive-${row.code}`"
                @click="receiveBox(row)"
                >收箱 +1</el-button
              >
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
      <el-tab-pane label="拣货" name="picking" data-testid="wms-transshipment-tab-picking">
        <el-table
          data-testid="wms-transshipment-picking-table"
          :data="items.filter((t) => t.status === 'received' || t.status === 'picked')"
          border
        >
          <el-table-column prop="code" label="转运单号" width="160" />
          <el-table-column prop="trackingNo" label="跟踪号" min-width="170" />
          <el-table-column label="箱数" width="90">
            <template #default="{ row }">{{ row.boxCount }}</template>
          </el-table-column>
          <el-table-column label="操作" width="110">
            <template #default="{ row }">
              <el-button
                v-if="row.status === 'received'"
                size="small"
                type="primary"
                :data-testid="`wms-transshipment-row-pick-${row.code}`"
                @click="pick(row)"
              >
                拣货
              </el-button>
              <span v-else>已拣货</span>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
      <el-tab-pane label="出库" name="outbound" data-testid="wms-transshipment-tab-outbound">
        <el-table :data="items" border data-testid="wms-transshipment-outbound-table">
          <el-table-column prop="code" label="转运单号" width="160" />
          <el-table-column prop="trackingNo" label="跟踪号" min-width="170" />
          <el-table-column label="收箱进度" width="120">
            <template #default="{ row }">{{ row.receivedBoxCount }} / {{ row.boxCount }}</template>
          </el-table-column>
          <el-table-column label="关单闸" min-width="240">
            <template #default="{ row }">
              {{ transshipmentCloseBlock(row) ?? '已收齐，可出库关单' }}
            </template>
          </el-table-column>
          <el-table-column label="操作" width="130">
            <template #default="{ row }">
              <el-button
                v-if="
                  row.status === 'picked' || row.status === 'created' || row.status === 'received'
                "
                size="small"
                type="primary"
                :data-testid="`wms-transshipment-row-outbound-${row.code}`"
                @click="outbound(row)"
              >
                出库关单
              </el-button>
              <span v-else-if="row.status === 'completed'">已关单</span>
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          未收齐不得关单：未收箱保留收货入口（批次 D 缺陷修正）；转运全程无费用记录。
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
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
</style>
