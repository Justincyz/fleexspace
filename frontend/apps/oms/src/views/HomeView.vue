<script setup lang="ts">
import { computed } from 'vue'
import { formatDateTimeInTimeZone, formatMoney } from '@fleex/shared'
import { session } from '../session'

const warehouse = computed(() =>
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode),
)
const nowInWarehouseTz = computed(() =>
  warehouse.value
    ? formatDateTimeInTimeZone(new Date().toISOString(), warehouse.value.timeZone)
    : '-',
)
// 第 0 波占位指标（Mock 常量，待第 1 波接真实接口）；金额按存 6 显 4 口径渲染
const mockAssets = formatMoney('12.600000')
</script>

<template>
  <div>
    <h2 class="page-title">首页</h2>
    <el-row :gutter="16">
      <el-col :span="8">
        <el-card>
          <template #header>账户资产（Mock）</template>
          <p class="big">{{ mockAssets }} USD</p>
          <p class="muted">金额按「存 6 位、显 4 位」口径渲染（规格 §2.3）</p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card>
          <template #header>当前仓库</template>
          <p>{{ warehouse?.name }}（{{ warehouse?.code }}）</p>
          <p class="muted">时区 {{ warehouse?.timeZone }} · 当地时间 {{ nowInWarehouseTz }}</p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card>
          <template #header>建设进度</template>
          <p>第 0 波：登录 + 应用壳 + Mock 接口层</p>
          <p class="muted">可用 SKU、在库总数、异常订单卡片待后续波次接入</p>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.big {
  font-size: 22px;
  font-weight: 600;
  margin: 4px 0;
}
.muted {
  color: #8492a6;
  font-size: 13px;
}
</style>
