<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  ApiError,
  getApiClient,
  getWmsInboundSettings,
  isRealApiMode,
  resolveApiConfig,
  setWmsOverReceipt,
} from '@fleex/shared'
import { session } from '../session'

/**
 * 设置（顶栏入口 wms.settings → 目录 WMS-12 全局设置；库存分质量对齐 +
 * WP-04 新端点接线包 2026-12-08，契约 WMS v1.0.11，后端 backend/README
 * §34①）：本轮落入库设置一节——超收开关读写。超收开关实测只存在于 WMS
 * 设置（批次 K/L）：关闭时超收直接校验失败；开启后收货超收仍须收货员
 * 二次确认（双闸不变，TC-WP04-002）。real 模式走 GET /api/wms/inbound-
 * settings（无设置行默认关）+ POST /over-receipt 写回；mock 模式为页面
 * 本地状态（默认关，与服务端默认口径一致）。全局设置其余目录节点
 * （全局搜索/预警中心/用户配置）不在本轮接线范围，如实标注。
 */
const realMode = isRealApiMode()
const allowOverReceipt = ref(false)
const pageError = ref('')
const saving = ref(false)

/**
 * 当前仓数字 ID（仓库上下文统一包，§48 换标页同口径推广）：会话装配下发的
 * WarehouseOption.id 为真源，装配缺失时回落联调静态上下文（既有壳层口径），
 * 皆无则 undefined（real 落既有「联调上下文缺失」错误区、不回落本地表）；
 * 壳层切仓即以新仓 ID 重载本仓设置。mock 语义不变。
 */
const currentWarehouse = computed(() =>
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode),
)
const currentWarehouseId = computed<number | undefined>(
  () => currentWarehouse.value?.id ?? resolveApiConfig().context.warehouseId,
)

async function loadSettings() {
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    pageError.value = '联调上下文缺失：未配置 warehouseId（VITE_WAREHOUSE_ID），无法加载入库设置'
    return
  }
  try {
    const view = await getWmsInboundSettings(getApiClient(), warehouseId)
    allowOverReceipt.value = view.allowOverReceipt
    pageError.value = ''
  } catch (error) {
    const text = error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
    pageError.value = `入库设置加载失败：${text}`
  }
}

async function onToggleOverReceipt(next: boolean) {
  if (!realMode) {
    allowOverReceipt.value = next
    ElMessage.success(`超收开关已${next ? '开启' : '关闭'}（本地演示状态）`)
    return
  }
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    pageError.value = '联调上下文缺失：未配置 warehouseId（VITE_WAREHOUSE_ID），无法保存入库设置'
    return
  }
  saving.value = true
  try {
    const saved = await setWmsOverReceipt(getApiClient(), warehouseId, next)
    allowOverReceipt.value = saved.allowOverReceipt
    pageError.value = ''
    ElMessage.success(`超收开关已${saved.allowOverReceipt ? '开启' : '关闭'}`)
  } catch (error) {
    const text = error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
    pageError.value = `超收开关保存失败：${text}`
  } finally {
    saving.value = false
  }
}

onMounted(() => {
  if (realMode) void loadSettings()
})

/** 壳层切仓 → 以新仓装配 ID 重载本仓设置（real；mock 语义不变） */
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode) void loadSettings()
  },
)
</script>

<template>
  <div>
    <h2 class="page-title">设置（{{ session.currentWarehouseCode }}）</h2>
    <el-alert
      v-if="pageError"
      type="error"
      :closable="false"
      :title="pageError"
      data-testid="wms-settings-error"
      class="load-error"
    />
    <el-card shadow="never" class="settings-card">
      <template #header>入库设置</template>
      <el-form label-width="140px">
        <el-form-item label="允许超收">
          <el-switch
            :model-value="allowOverReceipt"
            data-testid="wms-settings-over-receipt-switch"
            :loading="saving"
            @change="onToggleOverReceipt"
          />
          <span class="state-text" data-testid="wms-settings-over-receipt-state">
            {{ allowOverReceipt ? '已开启' : '已关闭（默认）' }}
          </span>
        </el-form-item>
      </el-form>
      <p class="note">
        超收开关为仓库级设置：关闭时收货超收直接校验失败；开启后超收仍须收货员二次确认
        （双闸不变）。开关状态按当前仓保存，切换仓库后请重新确认本仓状态。
      </p>
    </el-card>
    <p class="note">
      全局设置其余目录节点（全局搜索 / 预警中心 / 用户配置）不在本轮接线范围，后续按契约补齐。
    </p>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.settings-card {
  max-width: 720px;
}
.state-text {
  margin-left: 12px;
  color: #606266;
  font-size: 13px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
.load-error {
  margin-bottom: 12px;
  max-width: 720px;
}
</style>
