<script setup lang="ts">
import { computed } from 'vue'
import { formatDateTimeInTimeZone, resolveDisplayTimeZone } from '@fleex/shared'
import { session } from '../session'

const warehouse = computed(() =>
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode),
)
const warehouseTz = computed(() => resolveDisplayTimeZone(warehouse.value?.timeZone))
const nowInWarehouseTz = computed(() =>
  warehouse.value
    ? formatDateTimeInTimeZone(new Date().toISOString(), warehouseTz.value.timeZone)
    : '-',
)
</script>

<template>
  <div>
    <h2 class="page-title">首页 · 本仓作业概览</h2>
    <el-row :gutter="16">
      <el-col :span="8">
        <el-card data-testid="wms-home-warehouse-card">
          <template #header>当前仓库</template>
          <p>{{ warehouse?.name }}（{{ warehouse?.code }}）</p>
          <p class="muted">
            作业时间按仓库时区记录展示（规格 §2.3）：{{ nowInWarehouseTz }}（{{
              warehouseTz.configured ? warehouseTz.timeZone : '时区未配置，按 UTC 显示'
            }}）
          </p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card data-testid="wms-home-queue-card">
          <template #header>待处理队列</template>
          <p>待收货 / 待上架 / 待出库队列</p>
          <p class="muted">第 0 波为骨架，队列数据待入库/出库波次接入</p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card data-testid="wms-home-progress-card">
          <template #header>建设进度</template>
          <p>第 0 波：登录 + 应用壳 + Mock 接口层</p>
          <p class="muted">扫码工作站页面在入库/出库波次实现（含人工录入兜底）</p>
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
