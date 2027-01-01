<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  customerCodeDirectory,
  getApiClient,
  getWmsOutboundOrderDetail,
  listWmsCustomers,
  listWmsOutboundOrders,
  MOCK_OUTBOUND_ORDERS,
  orderBillingWeightKg,
  packOrder,
  packWmsOutbound,
  pageErrorText,
  removeParcel,
  removeWmsParcel,
  weighOrder,
  weighWmsOutbound,
  wmsOutboundDetailToRow,
  wmsQueueRowFromDto,
  type OutboundOrderRecord,
  isRealApiMode,
  settleFaces,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealDetailSeq = useRequestSeq()

/** §108 接线二：real 待出库单/详情回读，称重·打包·移除包裹走服务端，mock 本地同语义 */
const realMode = isRealApiMode()

/**
 * WMS 称重打包（第 4 波称重打包呈现）：
 * mode='weigh' 称重（/outbound/weighing，计费重取称重值口径呈现）；
 * mode='split' 拆包打包（/outbound/split，多包裹、逐箱必填重与尺寸、包裹序号续排）。
 */
const props = defineProps<{ mode: 'weigh' | 'split' }>()
const warehouseCode = computed(() => session.currentWarehouseCode)
const orders = ref<OutboundOrderRecord[]>(
  realMode
    ? []
    : MOCK_OUTBOUND_ORDERS.map((o) => ({
        ...o,
        lines: o.lines.map((l) => ({ ...l })),
        parcels: o.parcels.map((p) => ({ ...p })),
      })),
)
const candidates = computed(() =>
  orders.value.filter(
    (o) =>
      o.warehouseCode === warehouseCode.value &&
      (o.wmsStatus === 'pending_review' || o.wmsStatus === 'pending_outbound'),
  ),
)
const selectedCode = ref('')
const selected = computed(() => orders.value.find((o) => o.code === selectedCode.value))
const weightInput = ref<number>(0.5)
const boxes = reactive<
  Array<{ weightKg: number; lengthCm: number; widthCm: number; heightCm: number }>
>([{ weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 }])
const loadError = ref('')
const loadSeq = useRequestSeq()
/** 深挖二十八轮：称重/打包/移除包裹 busy 守卫（防双击重复落服务端） */
const busy = ref(false)

async function loadRealDetail(code: string) {
  const isCurrentLoadRealDetail = loadRealDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const row = orders.value.find((o) => o.code === code)
  if (!row) return
  try {
    const warehouseId = sessionContext().warehouseId
    if (warehouseId === undefined) {
      loadError.value = '会话上下文缺失：无当前仓 warehouseId，无法加载订单详情'
      return
    }
    const detail = await getWmsOutboundOrderDetail(getApiClient(), row.id, warehouseId)
    if (!isCurrentLoadRealDetail()) return
    const idx = orders.value.findIndex((o) => o.id === row.id)
    if (idx >= 0) {
      orders.value[idx] = wmsOutboundDetailToRow(detail, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: new Map([[detail.order.customerId, row.customerCode]]),
      })
    }
  } catch (error) {
    if (!isCurrentLoadRealDetail()) return
    loadError.value = `订单详情加载失败：${pageErrorText(error)}`
  }
}

async function loadReal() {
  const warehouseId = sessionContext().warehouseId
  if (warehouseId === undefined) {
    loadError.value = '会话上下文缺失：无当前仓 warehouseId，无法加载出库单'
    return
  }
  const isCurrent = loadSeq.begin(() => sessionContext().warehouseId === warehouseId)
  const client = getApiClient()
  // 深挖三十一轮：出库单主队列/客户目录分面，目录失败主队列照常
  const {
    values: [rows, customers],
    errors,
  } = await settleFaces(
    [listWmsOutboundOrders(client, warehouseId), listWmsCustomers(client)],
    [null, null],
  )
  if (!isCurrent()) return
  try {
    const directory = customerCodeDirectory(customers ?? [])
    orders.value = (rows ?? []).map((r) =>
      wmsQueueRowFromDto(r, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: directory,
      }),
    )
    loadError.value = errors.length
      ? `出库单加载失败：${errors.map((e) => pageErrorText(e)).join('；')}`
      : ''
    if (selectedCode.value) await loadRealDetail(selectedCode.value)
  } catch (error) {
    loadError.value = `出库单加载失败：${pageErrorText(error)}`
  }
}
onMounted(() => {
  if (realMode) void loadReal()
})
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode) void loadReal()
  },
)
watch(selectedCode, (code) => {
  if (realMode && code) void loadRealDetail(code)
})

function replace(next: OutboundOrderRecord) {
  const idx = orders.value.findIndex((o) => o.code === next.code)
  if (idx >= 0) orders.value[idx] = next
}

async function doWeigh() {
  if (busy.value) return
  if (!selected.value) return ElMessage.error('请先选择订单')
  busy.value = true
  try {
    if (realMode) {
      try {
        await weighWmsOutbound(getApiClient(), selected.value.id, weightInput.value)
        ElMessage.success(`称重完成：${weightInput.value} kg`)
        await loadRealDetail(selected.value.code)
      } catch (error) {
        loadError.value = `称重失败：${pageErrorText(error)}`
        ElMessage.error(loadError.value)
      }
      return
    }
    const res = weighOrder(selected.value, weightInput.value)
    replace(res.order)
    if (res.ok) ElMessage.success(res.message)
    else ElMessage.error(res.message)
  } finally {
    busy.value = false
  }
}

async function doPack() {
  if (busy.value) return
  if (!selected.value) return ElMessage.error('请先选择订单')
  busy.value = true
  try {
    if (realMode) {
      try {
        await packWmsOutbound(
          getApiClient(),
          selected.value.id,
          boxes.map((b) => ({ ...b })),
        )
        ElMessage.success(`打包完成：共 ${boxes.length} 箱`)
        await loadRealDetail(selected.value.code)
      } catch (error) {
        loadError.value = `打包失败：${pageErrorText(error)}`
        ElMessage.error(loadError.value)
      }
      return
    }
    const res = packOrder(selected.value, boxes)
    replace(res.order)
    if (res.ok) ElMessage.success(res.message)
    else ElMessage.error(res.message)
  } finally {
    busy.value = false
  }
}

async function doRemoveParcel(parcelNo: number) {
  if (busy.value) return
  if (!selected.value) return
  busy.value = true
  try {
    if (realMode) {
      try {
        await removeWmsParcel(getApiClient(), selected.value.id, parcelNo)
        ElMessage.success('包裹已移除')
        await loadRealDetail(selected.value.code)
      } catch (error) {
        loadError.value = `移除包裹失败：${pageErrorText(error)}`
        ElMessage.error(loadError.value)
      }
      return
    }
    const res = removeParcel(selected.value, parcelNo)
    replace(res.order)
    if (res.ok) ElMessage.success(res.message)
    else ElMessage.error(res.message)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div>
    <h2 class="page-title">{{ props.mode === 'split' ? '拆包打包' : '称重打包' }}</h2>
    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      data-testid="wms-weigh-pack-error"
      :title="loadError"
    />
    <el-select
      v-model="selectedCode"
      placeholder="选择待称重/打包订单"
      style="width: 260px"
      data-testid="wms-weigh-pack-order-select"
    >
      <el-option v-for="o in candidates" :key="o.code" :label="o.code" :value="o.code" />
    </el-select>
    <div v-if="selected" class="station">
      <p>
        当前计费重（呈现）：{{ orderBillingWeightKg(selected) }} kg
        <span v-if="selected.weighedWeightKg"
          >（已称重 {{ selected.weighedWeightKg }} kg，出库计费重取称重值）</span
        >
      </p>
      <div v-if="props.mode === 'weigh'" class="row">
        <el-input-number
          v-model="weightInput"
          :min="0.001"
          :max="9999.999"
          :precision="3"
          data-testid="wms-weigh-pack-weight-input"
        />
        <el-button
          type="primary"
          data-testid="wms-weigh-pack-submit"
          :loading="busy"
          :disabled="busy"
          @click="doWeigh"
          >提交称重</el-button
        >
        <span class="note">称重值域 0.001–9999.999（后端校验同口径）</span>
      </div>
      <div v-else class="row">
        <div v-for="(b, i) in boxes" :key="i" class="box-row">
          <span>箱 {{ i + 1 }}</span>
          <el-input-number
            v-model="b.weightKg"
            :min="0.001"
            :precision="3"
            :data-testid="`wms-weigh-pack-box-weight-input-${i}`"
          />
          <el-input-number
            v-model="b.lengthCm"
            :min="0.1"
            :data-testid="`wms-weigh-pack-box-length-input-${i}`"
          />
          <el-input-number
            v-model="b.widthCm"
            :min="0.1"
            :data-testid="`wms-weigh-pack-box-width-input-${i}`"
          />
          <el-input-number
            v-model="b.heightCm"
            :min="0.1"
            :data-testid="`wms-weigh-pack-box-height-input-${i}`"
          />
        </div>
        <el-button
          data-testid="wms-weigh-pack-add-box"
          :disabled="busy"
          @click="boxes.push({ weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 })"
        >
          增加一箱
        </el-button>
        <el-button
          type="primary"
          data-testid="wms-weigh-pack-pack-submit"
          :loading="busy"
          :disabled="busy"
          @click="doPack"
          >拆包提交</el-button
        >
        <span class="note">逐箱重量与尺寸必填；包裹序号在既有包裹后续排</span>
      </div>
      <h4 class="section-title">包裹</h4>
      <el-table :data="selected.parcels" border data-testid="wms-weigh-pack-table">
        <el-table-column prop="parcelNo" label="序号" width="70" />
        <el-table-column prop="weightKg" label="重量(kg)" width="110" />
        <el-table-column label="尺寸(cm)" width="170">
          <template #default="{ row }"
            >{{ row.lengthCm }}×{{ row.widthCm }}×{{ row.heightCm }}</template
          >
        </el-table-column>
        <el-table-column label="状态" width="120">
          <template #default="{ row }">
            {{
              row.status === 'shipped' ? '已出库' : row.status === 'removed' ? '已回架' : '待出库'
            }}
          </template>
        </el-table-column>
        <el-table-column label="操作" width="110">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 'pending'"
              :data-testid="`wms-weigh-pack-row-remove-${row.parcelNo}`"
              size="small"
              type="danger"
              :loading="busy"
              :disabled="busy"
              @click="doRemoveParcel(row.parcelNo)"
            >
              移除包裹
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 12px;
  font-size: 20px;
}
.section-title {
  font-size: 15px;
  margin: 18px 0 10px;
}
.station {
  margin-top: 14px;
}
.row {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
}
.box-row {
  display: flex;
  gap: 8px;
  align-items: center;
  width: 100%;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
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
