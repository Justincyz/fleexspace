<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  getApiClient,
  getWmsInboundSettings,
  isRealApiMode,
  setWmsOverReceipt,
  pageErrorText,
} from '@fleex/shared'
import { session, sessionContext } from '../session'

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
/** 深挖三十轮：real 未回读成功前状态未知、开关禁用（防默认关误拨）；mock 本地态即真源 */
const loaded = ref(!realMode)
/** 切仓序号：旧仓迟到响应不写新仓 */
let loadSeq = 0

/**
 * 当前仓数字 ID（仓库上下文统一包，§48 换标页同口径推广）：会话装配下发的
 * WarehouseOption.id 为真源，装配缺失时回落会话上下文（既有壳层口径），
 * 皆无则 undefined（real 落既有「会话上下文缺失」错误区、不回落本地表）；
 * 壳层切仓即以新仓 ID 重载本仓设置。mock 语义不变。
 */
const currentWarehouseId = computed<number | undefined>(() => sessionContext().warehouseId)

async function loadSettings() {
  const warehouseId = currentWarehouseId.value
  const seq = ++loadSeq
  loaded.value = false
  if (warehouseId === undefined) {
    pageError.value = '会话上下文缺失：会话装配无当前仓 warehouseId（请重新登录），无法加载入库设置'
    return
  }
  try {
    const view = await getWmsInboundSettings(getApiClient(), warehouseId)
    if (seq !== loadSeq || currentWarehouseId.value !== warehouseId) return
    allowOverReceipt.value = view.allowOverReceipt
    loaded.value = true
    pageError.value = ''
  } catch (error) {
    if (seq !== loadSeq || currentWarehouseId.value !== warehouseId) return
    const text = pageErrorText(error)
    pageError.value = `入库设置加载失败：${text}`
  }
}

async function onToggleOverReceipt(next: boolean) {
  if (!realMode) {
    allowOverReceipt.value = next
    ElMessage.success(`超收开关已${next ? '开启' : '关闭'}（本地演示状态）`)
    return
  }
  if (!loaded.value) {
    pageError.value = '入库设置尚未回读成功，状态未知，已拦截拨动（请刷新后重试）'
    return
  }
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    pageError.value = '会话上下文缺失：会话装配无当前仓 warehouseId（请重新登录），无法保存入库设置'
    return
  }
  saving.value = true
  try {
    const saved = await setWmsOverReceipt(getApiClient(), warehouseId, next)
    if (currentWarehouseId.value !== warehouseId) return
    allowOverReceipt.value = saved.allowOverReceipt
    pageError.value = ''
    ElMessage.success(`超收开关已${saved.allowOverReceipt ? '开启' : '关闭'}`)
  } catch (error) {
    const text = pageErrorText(error)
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
            :disabled="!loaded || saving"
            @change="onToggleOverReceipt"
          />
          <span class="state-text" data-testid="wms-settings-over-receipt-state">
            {{ !loaded ? '状态未知（未回读成功）' : allowOverReceipt ? '已开启' : '已关闭（默认）' }}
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
  color: var(--fs-text-secondary);
  font-size: 13px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
}
.load-error {
  margin-bottom: 12px;
  max-width: 720px;
}

/* ui/redesign 全页收敛（2026-12-31，按 Kite 设计+设计语言，只改样式）：
   页标题深蓝加粗、次级文字统一、工具栏/筛选行距、错误与空状态呈现、
   表格数字等宽；全局元素层见 styles/tokens.css。 */
.page-title{color:var(--fs-navy-900);font-weight:800;letter-spacing:.01em}
.section-title,.guide-title,.expand-title,.cat-title{color:var(--fs-navy-900);font-weight:700}
.note,.hint,.muted,.form-note,.field-note,.formula-note,.scope-note,.fee-note,.page-note{color:var(--fs-text-secondary)}
.toolbar,.filter-row,.filter-form,.page-head{row-gap:8px}
.load-error,.dialog-error,.list-error,.submit-error,.dialog-alert,.page-alert,.warning,.notice{border-radius:var(--fs-radius-panel)}
.stat-card,.dashboard-card,.result-panel,.guide-panel,.destroy-panel{border-radius:var(--fs-radius-card)}
.tbl,.detail{font-variant-numeric:tabular-nums}
.pager{margin-top:14px}
.tag-gap{margin-left:6px}

/* WMS 扫码站（设计语言：大输入/大点击目标/结果大字，行高52） */
.station,.scan-row,.gate-form{font-size:15px}
.station .el-input__wrapper,.scan-row .el-input__wrapper,.gate-form .el-input__wrapper{min-height:52px;border-radius:14px!important}
.station .el-input__inner,.scan-row .el-input__inner{font-size:18px;font-weight:600;letter-spacing:.02em}
.station .el-button,.scan-row .el-button,.bottom-bar .el-button{min-height:48px;padding:0 24px;font-size:15px}
.progress{font-size:17px;font-weight:700;color:var(--fs-navy-900);font-variant-numeric:tabular-nums}
.result-panel{background:#e6f4ec;border:1px solid #bfe3cf;color:var(--fs-success);padding:14px 18px;font-weight:600}
.blocker{color:var(--fs-exception);font-weight:700}
.bottom-bar{position:sticky;bottom:0;background:rgb(255 255 255/92%);backdrop-filter:blur(var(--fs-glass-blur));padding:12px 0;z-index:5}
.line-location{font-weight:700;color:var(--fs-navy-900)}
</style>
