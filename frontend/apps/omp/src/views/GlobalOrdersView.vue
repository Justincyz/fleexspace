<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  MOCK_CLAIMS,
  MOCK_RETURNS,
  globalOrderRows,
  statusLabel,
  type GlobalOrderRow,
} from '@fleex/shared'

/**
 * #35 全局订单监管：跨客户只读列表 + 详情时间线列（无任何写操作入口）。
 * 到货通知单/一件代发出库走 shared 全局聚合；退件/入库认领用各自种子映射同一行结构；
 * 备货中转出库/工单本期无种子数据，如实空态呈现、不编造。
 */
const props = defineProps<{
  tab: 'arrival' | 'outbound' | 'stocking' | 'returns' | 'claims' | 'workorders'
}>()

const TITLES: Record<typeof props.tab, string> = {
  arrival: '到货通知单',
  outbound: '一件代发出库',
  stocking: '备货中转出库',
  returns: '退件',
  claims: '入库认领',
  workorders: '工单',
}

const rows = computed<GlobalOrderRow[]>(() => {
  const all = globalOrderRows()
  switch (props.tab) {
    case 'arrival':
      return all.filter((r) => r.kind === 'INBOUND')
    case 'outbound':
      return all.filter((r) => r.kind === 'OUTBOUND')
    case 'returns':
      return MOCK_RETURNS.map((r) => ({
        kind: 'INBOUND' as const,
        code: r.code,
        customerCode: r.customerCode,
        warehouseCode: r.warehouseCode,
        statusLabel: statusLabel('returnOrder', r.status),
        createdAtIso: r.arrivedAtIso ?? '',
      }))
    case 'claims':
      return MOCK_CLAIMS.map((c) => ({
        kind: 'INBOUND' as const,
        code: c.code,
        customerCode: c.customerCode ?? '（未认领）',
        warehouseCode: c.warehouseCode,
        // 认领状态含「已转单」（converted，不在状态机字典内），与第 3 波双端页同款本地映射
        statusLabel:
          { pending: '待认领', claimed: '已认领', converted: '已转单' }[c.status] ?? c.status,
        createdAtIso: c.createdDate,
      }))
    default:
      return []
  }
})

const detail = ref<GlobalOrderRow | null>(null)
const detailVisible = ref(false)
function openDetail(row: GlobalOrderRow) {
  detail.value = row
  detailVisible.value = true
}
</script>

<template>
  <div>
    <h2>全局订单 · {{ TITLES[props.tab] }}（只读监管）</h2>
    <el-table :data="rows" border data-testid="omp-global-orders-table">
      <el-table-column prop="code" label="单号" min-width="180" />
      <el-table-column prop="customerCode" label="客户" width="130" />
      <el-table-column prop="warehouseCode" label="仓库" width="140" />
      <el-table-column prop="statusLabel" label="状态" width="130" />
      <el-table-column prop="createdAtIso" label="创建时间" min-width="180" />
      <el-table-column label="操作" width="100">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`omp-global-orders-row-view-${row.code}`"
            @click="openDetail(row)"
            >详情</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="rows.length === 0" description="暂无数据（本期无种子单据）" />

    <el-dialog
      v-model="detailVisible"
      title="单据详情（只读）"
      width="560px"
      data-testid="omp-global-orders-dialog"
    >
      <template v-if="detail">
        <p>{{ detail.code }} · {{ detail.customerCode }} · {{ detail.warehouseCode }}</p>
        <el-timeline>
          <el-timeline-item :timestamp="detail.createdAtIso">创建</el-timeline-item>
          <el-timeline-item timestamp="当前">当前状态：{{ detail.statusLabel }}</el-timeline-item>
        </el-timeline>
      </template>
    </el-dialog>
  </div>
</template>
