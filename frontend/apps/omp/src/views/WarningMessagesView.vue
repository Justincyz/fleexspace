<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  MOCK_WARNING_MESSAGES,
  markWarningHandled,
  unhandledWarningCount,
  type WarningMessageRecord,
} from '@fleex/shared'

/**
 * 预警消息：余额预警/方案到期等事件的真实落点（领星该列表恒 0 为套餐机器人缺陷，
 * 复刻按 WP-07 口径落 OMP 预警消息，TC-WP07-023）。
 * 注：contracts v1.0.1 暂无预警消息端点，字段按后端 WarningEvent 实体对齐，
 * 端点缺口已在 README §12 登记，待 Backend 升版补齐。
 */
const warnings = ref<WarningMessageRecord[]>(structuredClone(MOCK_WARNING_MESSAGES))
const unhandled = computed(() => unhandledWarningCount(warnings.value))

function handle(id: number) {
  warnings.value = markWarningHandled(warnings.value, id)
}
</script>

<template>
  <div>
    <h2>
      预警消息
      <el-badge :value="unhandled" :hidden="unhandled === 0" type="danger" />
    </h2>
    <el-table :data="warnings" border data-testid="omp-warnings-table">
      <el-table-column prop="warningType" label="类型" width="140" />
      <el-table-column prop="customerCode" label="客户" width="110">
        <template #default="{ row }">{{ row.customerCode ?? '—' }}</template>
      </el-table-column>
      <el-table-column prop="message" label="消息" min-width="380" />
      <el-table-column prop="createdAtIso" label="时间" min-width="180" />
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag :type="row.handled ? 'info' : 'danger'">
            {{ row.handled ? '已处理' : '未处理' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="110">
        <template #default="{ row }">
          <el-button
            size="small"
            :disabled="row.handled"
            :data-testid="`omp-warnings-row-handle-${row.id}`"
            @click="handle(row.id)"
            >标记处理</el-button
          >
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>
