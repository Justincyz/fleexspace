<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  buildPickLines,
  completePicking,
  completeWmsPicking,
  customerCodeDirectory,
  getApiClient,
  listWmsWaves,
  listWmsCustomers,
  listWmsLocations,
  listWmsOutboundOrders,
  listWmsPickList,
  locationCodeDirectory,
  MOCK_OUTBOUND_ORDERS,
  MOCK_WAVES,
  pageErrorText,
  pickLineFromDto,
  waveFromDto,
  wmsQueueRowFromDto,
  type OutboundOrderRecord,
  type PickLine,
  type WaveRecord,
  isRealApiMode,
  settleFaces,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'

/** §109 真列表：real 波次走 GET /api/wms/waves（含空波次），清单/完成走服务端 */
const realMode = isRealApiMode()

/**
 * WMS 拣货工作站（第 4 波 #30）：按波次出拣货单（库位与数量预填）、逐行勾选确认、
 * 底部固定操作栏完成拣货；截单处理中订单不被推进。
 */
type WaveRow = WaveRecord & { id?: number }
const orders = ref<OutboundOrderRecord[]>(
  realMode
    ? []
    : MOCK_OUTBOUND_ORDERS.map((o) => ({ ...o, lines: o.lines.map((l) => ({ ...l })) })),
)
const waves = ref<WaveRow[]>(
  realMode ? [] : MOCK_WAVES.map((w) => ({ ...w, orderCodes: [...w.orderCodes] })),
)
const loadError = ref('')
const loadSeq = useRequestSeq()
const realLines = ref<PickLine[]>([])
const locationDirectory = ref<Map<number, string>>(new Map())
/**
 * 深挖二十八轮：切波次/切模式/加载开始即清旧行与勾选（旧波次行不得在新波次
 * 名下被勾选完成）；loadRealLines seq 校验丢弃迟到响应；加载中/加载失败
 * 禁用完成拣货。
 */
const checked = ref<boolean[]>([])
const linesLoading = ref(false)
const linesLoadFailed = ref(false)
let linesSeq = 0

async function loadRealLines() {
  const seq = ++linesSeq
  realLines.value = []
  checked.value = []
  linesLoadFailed.value = false
  const current = wave.value
  if (!current || current.id === undefined) {
    linesLoading.value = false
    return
  }
  linesLoading.value = true
  try {
    const rows = await listWmsPickList(getApiClient(), current.id, mode.value)
    if (seq !== linesSeq) return
    const orderCodeById = new Map(orders.value.map((o) => [o.id, o.code]))
    realLines.value = rows.map((r) =>
      pickLineFromDto(r, {
        orderCodeById,
        locationCodeById: locationDirectory.value,
        waveOrderCodes: current.orderCodes,
      }),
    )
    checked.value = []
  } catch (error) {
    if (seq !== linesSeq) return
    linesLoadFailed.value = true
    loadError.value = `拣货清单加载失败：${pageErrorText(error)}`
  } finally {
    if (seq === linesSeq) linesLoading.value = false
  }
}

async function loadReal() {
  const warehouseId = sessionContext().warehouseId
  if (warehouseId === undefined) {
    loadError.value = '会话上下文缺失：无当前仓 warehouseId，无法加载拣货波次'
    return
  }
  const isCurrent = loadSeq.begin(() => sessionContext().warehouseId === warehouseId)
  const client = getApiClient()
  // 深挖三十一轮：出库单/波次/客户/库位四面分面，目录失败不灭拣货队列
  const {
    values: [rows, waveRows, customers, locations],
    errors,
  } = await settleFaces(
    [
      listWmsOutboundOrders(client, warehouseId),
      listWmsWaves(client, warehouseId),
      listWmsCustomers(client),
      listWmsLocations(client, warehouseId),
    ],
    [null, null, null, null],
  )
  if (!isCurrent()) return
  try {
    if (locations) locationDirectory.value = locationCodeDirectory(locations)
    const directory = customerCodeDirectory(customers ?? [])
    orders.value = (rows ?? []).map((r) =>
      wmsQueueRowFromDto(r, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: directory,
      }),
    )
    // §109 真列表面：台账含空波次、orderCount 服务端如实；订单代码由出库单回填
    const orderCodesByWave = new Map<number, string[]>()
    for (const row of rows ?? []) {
      if (row.order.waveId === null) continue
      orderCodesByWave.set(row.order.waveId, [
        ...(orderCodesByWave.get(row.order.waveId) ?? []),
        row.order.docNo,
      ])
    }
    waves.value = (waveRows ?? []).map((r) =>
      waveFromDto(r.wave, {
        warehouseCode: session.currentWarehouseCode,
        orderCodes: orderCodesByWave.get(r.wave.id) ?? [],
        orderCount: r.orderCount,
      }),
    )
    if (!waves.value.some((w) => w.code === waveCode.value)) {
      waveCode.value = waves.value[0]?.code ?? ''
    }
    loadError.value = errors.length
      ? `拣货波次加载失败：${errors.map((e) => pageErrorText(e)).join('；')}`
      : ''
    if (errors.length) linesLoadFailed.value = true
    await loadRealLines()
  } catch (error) {
    linesLoadFailed.value = true
    loadError.value = `拣货波次加载失败：${pageErrorText(error)}`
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
const waveCode = ref(waves.value[0]?.code ?? '')
const wave = computed(() => waves.value.find((w) => w.code === waveCode.value))
const mode = ref<'SUMMARY' | 'PER_ORDER'>('SUMMARY')
const lines = computed(() =>
  realMode
    ? realLines.value
    : wave.value
      ? buildPickLines(wave.value, orders.value, mode.value)
      : [],
)
watch([waveCode, mode], () => {
  // 切波次/切模式即清勾选（mock 同口径）；real 另清旧行并重拉
  checked.value = []
  if (realMode) {
    realLines.value = []
    void loadRealLines()
  }
})
const allChecked = computed(
  () => lines.value.length > 0 && lines.value.every((_, i) => checked.value[i]),
)

function toggle(i: number, v: boolean) {
  checked.value[i] = v
}

async function doComplete() {
  if (realMode && (linesLoading.value || linesLoadFailed.value)) return
  if (!wave.value) return
  if (!allChecked.value) return ElMessage.error('请先逐行勾选确认全部拣货行')
  if (realMode) {
    if (wave.value.id === undefined) return ElMessage.error('波次缺服务端 id，无法完成拣货')
    try {
      await completeWmsPicking(getApiClient(), wave.value.id)
      ElMessage.success('拣货完成：非截单订单已转待复核（截单中订单不推进）')
      await loadReal()
    } catch (error) {
      loadError.value = `完成拣货失败：${pageErrorText(error)}`
      ElMessage.error(loadError.value)
    }
    return
  }
  const res = completePicking(wave.value, orders.value)
  const idx = waves.value.findIndex((w) => w.code === res.wave.code)
  if (idx >= 0) waves.value[idx] = res.wave
  orders.value = res.orders
  ElMessage.success('拣货完成：非截单订单已转待复核（截单中订单不推进）')
}
</script>

<template>
  <div class="picking">
    <h2 class="page-title">拣货</h2>
    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      data-testid="wms-picking-error"
      :title="loadError"
    />
    <el-select v-model="waveCode" style="width: 220px" data-testid="wms-picking-wave-select">
      <el-option v-for="w in waves" :key="w.code" :label="w.code" :value="w.code" />
    </el-select>
    <el-radio-group v-model="mode" style="margin-left: 12px" data-testid="wms-picking-mode">
      <el-radio-button value="SUMMARY">汇总单</el-radio-button>
      <el-radio-button value="PER_ORDER">按单</el-radio-button>
    </el-radio-group>
    <el-table :data="lines" border class="tbl" data-testid="wms-picking-table">
      <el-table-column label="确认" width="70">
        <template #default="{ row, $index }">
          <el-checkbox
            :data-testid="`wms-picking-row-confirm-${row.orderCodes[0]}-${row.sku}-${row.locationCode}`"
            :model-value="checked[$index] ?? false"
            @change="(v: boolean) => toggle($index, v)"
          />
        </template>
      </el-table-column>
      <el-table-column label="订单" width="190">
        <template #default="{ row }">{{ row.orderCodes.join('、') }}</template>
      </el-table-column>
      <el-table-column prop="sku" label="SKU" min-width="190" />
      <el-table-column prop="locationCode" label="拣货库位（预填）" width="160" />
      <el-table-column prop="qty" label="应拣数量（预填）" width="140" />
    </el-table>
    <div class="bottom-bar">
      <span class="note">逐行勾选确认后方可完成拣货；截单处理中订单不被推进至待复核</span>
      <el-button
        type="primary"
        size="large"
        data-testid="wms-picking-complete"
        :loading="realMode && linesLoading"
        :disabled="realMode && (linesLoading || linesLoadFailed)"
        @click="doComplete"
        >完成拣货</el-button
      >
    </div>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 12px;
  font-size: 20px;
}
.tbl {
  margin-top: 12px;
}
.bottom-bar {
  position: sticky;
  bottom: 0;
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 12px 4px;
  background: var(--el-bg-color);
  border-top: 1px solid var(--el-border-color);
  margin-top: 12px;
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
