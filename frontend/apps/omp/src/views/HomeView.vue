<script setup lang="ts">
import { computed } from 'vue'
import { formatDateTimeInTimeZone } from '@fleex/shared'
import { session } from '../session'

const warehouse = computed(() =>
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode),
)
const customer = computed(() =>
  session.result?.customers.find((c) => c.code === session.currentCustomerCode),
)
const nowInWarehouseTz = computed(() =>
  warehouse.value
    ? formatDateTimeInTimeZone(new Date().toISOString(), warehouse.value.timeZone)
    : '-',
)
</script>

<template>
  <div>
    <h2 class="page-title">首页看板</h2>
    <el-row :gutter="16">
      <el-col :span="8">
        <el-card>
          <template #header>当前仓库</template>
          <p>{{ warehouse?.name }}（{{ warehouse?.code }}）</p>
          <p class="muted">结算币种 {{ warehouse?.currency }} · 时区 {{ warehouse?.timeZone }}</p>
          <p class="muted">仓库当地时间 {{ nowInWarehouseTz }}</p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card>
          <template #header>当前客户</template>
          <p>{{ customer?.name }}（{{ customer?.code }}）</p>
          <p class="muted">OMP 监管视角切换位（Mock）</p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card>
          <template #header>建设进度</template>
          <p>第 0 波：登录 + 应用壳 + Mock 接口层</p>
          <p class="muted">经营概览与监控指标待后续波次接入真实接口</p>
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
.muted {
  color: #8492a6;
  font-size: 13px;
}
</style>
