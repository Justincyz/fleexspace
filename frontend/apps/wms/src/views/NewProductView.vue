<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  MOCK_PRODUCTS,
  type ProductRecord,
  customerCodeDirectory,
  getApiClient,
  isRealApiMode,
  listWmsCustomers,
  listWmsPendingNewProducts,
  maintainWmsNewProduct,
  newProductFromDto,
  pageErrorText,
  settleFaces,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'

/** §107 接线一：real 待维护列表/维护提交走服务端 */
const realMode = isRealApiMode()

/**
 * 新品维护页（第 3 波 #20）：首入仓产品实测尺寸/重量录入。
 * 仅一次：提交后锁定不可改（后端 WP-04 口径）；未维护的产品在收货页被拦截。
 */
const products = ref<ProductRecord[]>(realMode ? [] : MOCK_PRODUCTS.map((p) => ({ ...p })))
const loadError = ref('')
const loadSeq = useRequestSeq()
async function loadPending() {
  const warehouseId = sessionContext().warehouseId
  if (warehouseId === undefined) {
    loadError.value = '会话上下文缺失：无当前仓 warehouseId，无法加载新品'
    return
  }
  const isCurrent = loadSeq.begin(() => sessionContext().warehouseId === warehouseId)
  const client = getApiClient()
  // 深挖三十一轮：新品主队列/客户目录分面，目录失败主队列照常（代码回落 #id）
  const {
    values: [dtos, customers],
    errors,
  } = await settleFaces(
    [listWmsPendingNewProducts(client, warehouseId), listWmsCustomers(client)],
    [null, null],
  )
  if (!isCurrent()) return
  if (dtos) {
    const directory = customerCodeDirectory(customers ?? [])
    products.value = dtos.map((dto) => newProductFromDto(dto, { customerCodeById: directory }))
  }
  loadError.value = errors.length
    ? `新品列表加载失败：${errors.map((e) => pageErrorText(e)).join('；')}`
    : ''
}
onMounted(() => {
  if (realMode) void loadPending()
})
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode) void loadPending()
  },
)
const pending = computed(() => products.value.filter((p) => p.isNewPending))
const maintained = ref<Set<string>>(new Set())

const form = reactive({ productId: '', lengthCm: 0, widthCm: 0, heightCm: 0, weightKg: 0 })

function pick(p: ProductRecord) {
  form.productId = p.id
  form.lengthCm = p.lengthCm
  form.widthCm = p.widthCm
  form.heightCm = p.heightCm
  form.weightKg = p.weightKg
}

async function submit() {
  const target = products.value.find((p) => p.id === form.productId)
  if (!target) return ElMessage.error('请先选择待维护产品')
  if (form.lengthCm <= 0 || form.widthCm <= 0 || form.heightCm <= 0 || form.weightKg <= 0) {
    return ElMessage.error('实测尺寸/重量必须全部大于 0')
  }
  if (realMode) {
    try {
      await maintainWmsNewProduct(getApiClient(), Number(target.id), {
        lengthCm: form.lengthCm,
        widthCm: form.widthCm,
        heightCm: form.heightCm,
        weightKg: form.weightKg,
      })
      form.productId = ''
      await loadPending()
      ElMessage.success(`${target.sku} 新品维护完成并落服务端，实测值已锁定`)
    } catch (error) {
      loadError.value = `新品维护失败：${pageErrorText(error)}`
    }
    return
  }
  target.lengthCm = form.lengthCm
  target.widthCm = form.widthCm
  target.heightCm = form.heightCm
  target.weightKg = form.weightKg
  target.isNewPending = false
  maintained.value.add(target.id)
  ElMessage.success(`${target.sku} 新品维护完成，收货拦截解除；实测值已锁定，提交后不可改`)
}
</script>

<template>
  <div>
    <h2 class="page-title">新品维护</h2>
    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      data-testid="wms-new-product-error"
      :title="loadError"
    />
    <el-alert
      type="info"
      :closable="false"
      title="首入仓产品须在此录入实测尺寸/重量，仅一次、提交后不可改；未维护的产品在收货时被拦截，入库单停在已提交并显式排队提示。"
    />
    <el-table
      data-testid="wms-new-product-table"
      :data="pending"
      border
      class="tbl"
      highlight-current-row
      @current-change="(r: ProductRecord) => r && pick(r)"
    >
      <el-table-column prop="sku" label="SKU" min-width="200" />
      <el-table-column prop="customerCode" label="客户" width="110" />
      <el-table-column prop="name" label="产品名" min-width="160" />
      <el-table-column label="申报尺寸/重量（cm/kg）" width="200">
        <template #default="{ row }">
          {{ row.lengthCm }}×{{ row.widthCm }}×{{ row.heightCm }}cm / {{ row.weightKg }}kg
        </template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default>
          <el-tag type="warning">待维护</el-tag>
        </template>
      </el-table-column>
    </el-table>
    <p v-if="!pending.length" class="note">当前无待维护新品。</p>

    <el-form :model="form" label-width="110px" class="maintain-form">
      <el-form-item label="实测长 (cm)"
        ><el-input-number
          v-model="form.lengthCm"
          :min="0"
          data-testid="wms-new-product-length-input"
      /></el-form-item>
      <el-form-item label="实测宽 (cm)"
        ><el-input-number v-model="form.widthCm" :min="0" data-testid="wms-new-product-width-input"
      /></el-form-item>
      <el-form-item label="实测高 (cm)"
        ><el-input-number
          v-model="form.heightCm"
          :min="0"
          data-testid="wms-new-product-height-input"
      /></el-form-item>
      <el-form-item label="实测重量 (kg)"
        ><el-input-number
          v-model="form.weightKg"
          :min="0"
          :step="0.1"
          data-testid="wms-new-product-weight-input"
      /></el-form-item>
      <el-form-item>
        <el-button type="primary" data-testid="wms-new-product-submit" @click="submit"
          >提交维护（锁定不可改）</el-button
        >
      </el-form-item>
    </el-form>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.tbl {
  margin-top: 14px;
}
.maintain-form {
  max-width: 420px;
  margin-top: 18px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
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
