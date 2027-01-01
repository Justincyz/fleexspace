<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  customerCodeDirectory,
  feeDocState,
  finishWmsInboundReceiving,
  getApiClient,
  getMachine,
  getWmsInboundOrderDetail,
  getWmsInboundSettings,
  inboundDetailToOrder,
  inboundDiscrepanciesFromDetail,
  inboundOrderFromDto,
  INBOUND_STATUS_TO_API,
  isRealApiMode,
  listWmsCustomers,
  listWmsInboundOrders,
  listWmsProducts,
  MOCK_DISCREPANCIES,
  MOCK_INBOUND_ORDERS,
  orderForecastQty,
  orderPutawayQty,
  orderReceivedQty,
  productSkuDirectory,
  receiveWmsInboundOrder,
  receivingBlockers,
  submitReceiving,
  type DiscrepancyRecord,
  type InboundLine,
  type InboundOrderRecord,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadOrdersSeq = useRequestSeq()
const loadDetailSeq = useRequestSeq()

/**
 * 收货页（第 3 波 #19）：按入库单收货，实收/预报预填。
 * - 新品未维护 → 收货拦截，显式提示去向（新品维护门，不静默卡单）；
 * - 少收 → 差异记录 + 补收队列（与 OMS 入库单详情同源双端可见），按实收计费；
 * - 超收 → 双闸：仓库超收开关（默认关）+ 收货员二次确认。
 *
 * 联调轮（real 模式）：列表走 GET /api/wms/inbound-orders?warehouseId=&status=
 * （契约 WMS v1.0.2），客户代码经 GET /api/wms/customers 目录回填；状态筛选
 * 映射为后端枚举名作为 status 参数下发，mock 模式为本地过滤。
 *
 * 行级数据接线（§16.8 前端侧销项）：选中单据时改取入库详情端点
 * GET /api/wms/inbound-orders/{id}?warehouseId=（WMS v1.0.4）——明细行三量
 * （预报/实收/已上架）回填列表行与收货录入区，差异/补收记录行同源呈现；
 * 详情加载失败落页内错误区（wms-receiving-detail-error）明示。入库行 DTO 只有
 * productId、无 SKU：SKU 列经产品目录 GET /api/wms/products 回填呈现，目录
 * 未命中时才如实回落数值 ID。
 *
 * 收货写接线（深挖二十二轮，契约 WMS v1.0.30）：两步式——「提交收货」只调
 * POST /api/wms/inbound-orders/receive（qty 为增量），「完成收货」单独调
 * POST /api/wms/inbound-orders/{id}/finish-receiving（无 body，仅 RECEIVING，
 * 生成差异/上架单转 RECEIVED）。页面输入为**累计实收**，提交时逐行换算
 * delta=输入−receivedQty：>0 入 lines、=0 省略、<0 本地拦截明示（无调减
 * 端点）；全零增量不发请求。超收开关 real 只读回读
 * GET /api/wms/inbound-settings（维护归设置页），confirmOverReceipt=
 * 二次确认下发、双闸服务端复检；新品门 real 不再用 mock 产品判定，靠后端
 * 错误原文（提交错误区）+ 单头 blockedReason 映射呈现。receive 无幂等键，
 * submitting 守卫禁用提交/完成/输入防双击双倍增量。receive-box / topup
 * 不在本包。mock 模式行为不变（submitReceiving 本地口径）。
 *
 * 仓库上下文统一（WMS 各页 real 模式仓库上下文统一包）：当前仓数字 ID 以
 * 会话装配下发的 WarehouseOption.id 为真源（§48 换标页同口径推广），装配
 * 缺失则落「会话上下文缺失」错误区、不回落本地表（A23）；壳层切仓即以
 * 新仓 ID 重载列表。mock 语义不变。
 */
const realMode = isRealApiMode()

/** 壳层当前仓（与顶栏仓库切换器同状态） */
/** 当前仓数字 ID：会话装配真源（A23 sessionContext），缺失 undefined */
const currentWarehouseId = computed<number | undefined>(() => sessionContext().warehouseId)
const orders = ref<InboundOrderRecord[]>(
  realMode ? [] : MOCK_INBOUND_ORDERS.map((o) => ({ ...o, lines: o.lines.map((l) => ({ ...l })) })),
)
const discrepancies = ref<DiscrepancyRecord[]>(
  realMode ? [] : MOCK_DISCREPANCIES.map((d) => ({ ...d })),
)
/** real 模式详情端点回的差异行（按选中单据整单替换，与本地作业产生的差异行分开保管） */
const detailDiscrepancies = ref<DiscrepancyRecord[]>([])
/** real 模式列表 DTO 的数值 ID 索引（单号 → id，详情/收货端点寻址用） */
const idByCode = ref<Map<string, number>>(new Map())
/** real 模式客户目录（列表加载时留存，详情映射回填客户代码用；刷新失败保留旧目录） */
const customerDirectory = ref<Map<number, string>>(new Map())
/** real 模式产品目录（productId → SKU，详情行与差异行 SKU 回填用；刷新失败保留旧目录） */
const skuDirectory = ref<Map<number, string>>(new Map())

const statusFilter = ref('')
const STATUS_FILTER_OPTIONS = getMachine('inboundOrder').states.map((s) => ({
  code: s.code,
  label: s.label,
}))
/** mock 模式本地过滤；real 模式列表已由服务端按 status 参数筛选，直供呈现 */
const visibleOrders = computed<InboundOrderRecord[]>(() =>
  realMode
    ? orders.value
    : orders.value.filter((o) => !statusFilter.value || o.status === statusFilter.value),
)

/** 状态机内取标签；状态机外状态（后端待审核/驳回/取消等）回落原文码呈现，不硬套 */
function inboundStatusText(status: string): string {
  return getMachine('inboundOrder').states.find((s) => s.code === status)?.label ?? status
}

const loadError = ref('')
async function loadOrders() {
  const isCurrentLoadOrders = loadOrdersSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    loadError.value =
      '会话上下文缺失：会话装配无当前仓 warehouseId（请重新登录），无法加载入库单列表'
    return
  }
  const client = getApiClient()
  // 目录/设置失败不再吞空（深挖二十二轮）：逐项落 wms-receiving-error 原文，
  // 刷新失败保留旧目录/旧开关值；主加载与目录错误收尾合并落值，避免主加载
  // 成功清错把目录失败吞掉。
  const [listResult, customersResult, productsResult, settingsResult] = await Promise.allSettled([
    listWmsInboundOrders(
      client,
      warehouseId,
      statusFilter.value ? INBOUND_STATUS_TO_API[statusFilter.value] : undefined,
    ),
    listWmsCustomers(client),
    listWmsProducts(client, warehouseId),
    getWmsInboundSettings(client, warehouseId),
  ])
  if (!isCurrentLoadOrders()) return
  const errors: string[] = []
  if (customersResult.status === 'fulfilled') {
    customerDirectory.value = customerCodeDirectory(customersResult.value)
  } else {
    errors.push(`客户目录加载失败：${pageErrorText(customersResult.reason)}`)
  }
  if (productsResult.status === 'fulfilled') {
    skuDirectory.value = productSkuDirectory(productsResult.value)
  } else {
    errors.push(`产品目录加载失败：${pageErrorText(productsResult.reason)}`)
  }
  if (settingsResult.status === 'fulfilled') {
    // 超收开关 real 只读回读（维护归设置页，本页不写）
    overageAllowed.value = settingsResult.value.allowOverReceipt
  } else {
    errors.push(`入库设置（超收开关）加载失败：${pageErrorText(settingsResult.reason)}`)
  }
  if (listResult.status === 'fulfilled') {
    const dtos = listResult.value
    idByCode.value = new Map(dtos.map((dto) => [dto.docNo, dto.id]))
    orders.value = dtos.map((dto) =>
      inboundOrderFromDto(dto, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: customerDirectory.value,
      }),
    )
  } else {
    errors.unshift(`入库单列表加载失败：${pageErrorText(listResult.reason)}`)
  }
  loadError.value = errors.join('；')
}

onMounted(() => {
  if (realMode) void loadOrders()
})

function clearSelection() {
  selectedCode.value = ''
  detailLoadedCode.value = null
  submitError.value = ''
  secondConfirmed.value = false
  finishConfirmPending.value = false
}

/** 壳层切仓 → 以新仓装配 ID 重载列表（real；mock 语义不变）；旧仓选中单作废防串仓提交 */
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode) {
      clearSelection()
      void loadOrders()
    }
  },
)

function onStatusFilterChange() {
  if (realMode) {
    // 筛选重载后列表行 lines 为空，旧选中/详情态作废，防空 lines 提交
    clearSelection()
    void loadOrders()
  }
}

const selectedCode = ref('')
const selected = computed(() => orders.value.find((o) => o.code === selectedCode.value))
/** 累计实收输入，键为服务端 lineId（mock 行无 id 时回落 SKU 键，本地口径不变） */
const inputs = reactive<Record<string, number>>({})
const overageAllowed = ref(false) // 仓库设置开关，默认关（WP-04 口径）；real 只读回读
const secondConfirmed = ref(false)
/** 提交/完成在途守卫：receive 无幂等键，双击即双倍增量，须禁用提交/完成/输入 */
const submitting = ref(false)
/** 提交错误区（wms-receiving-submit-error）：real 失败落 pageErrorText 原文，不假成功 */
const submitError = ref('')
/** 详情已成功加载的单号（real 提交门控：未加载/失败禁止提交） */
const detailLoadedCode = ref<string | null>(null)
/** 完成收货两步确认：首击只出确认提示（生成差异/上架单），再击才调 finish */
const finishConfirmPending = ref(false)

function inputKey(line: InboundLine): string {
  return line.id !== undefined ? String(line.id) : line.sku
}

/** 新品门：mock 用本地产品判定；real 停用 mock 判定，靠 blockedReason + 后端错误原文 */
const blockers = computed(() =>
  !realMode && selected.value ? receivingBlockers(selected.value) : [],
)
const fee = computed(() => (selected.value ? feeDocState(selected.value) : null))
const orderDiscrepancies = computed(() => [
  ...discrepancies.value.filter((d) => d.inboundOrderCode === selectedCode.value),
  ...detailDiscrepancies.value.filter((d) => d.inboundOrderCode === selectedCode.value),
])

/** 状态门控：submitted/receiving 可提交收货，仅 receiving 可完成收货 */
const receivable = computed(
  () => selected.value?.status === 'submitted' || selected.value?.status === 'receiving',
)
const detailReady = computed(
  () =>
    !realMode || (selected.value !== undefined && detailLoadedCode.value === selected.value.code),
)
const canSubmit = computed(
  () => !!selected.value && receivable.value && detailReady.value && !submitting.value,
)
const canFinish = computed(
  () =>
    !!selected.value &&
    selected.value.status === 'receiving' &&
    detailReady.value &&
    !submitting.value,
)
const submitTitle = computed(() => {
  if (!selected.value || canSubmit.value) return ''
  if (submitting.value) return '收货提交中，请勿重复点击'
  if (!receivable.value)
    return `当前状态「${inboundStatusText(selected.value.status)}」不可提交收货，仅已提交/收货中可收货`
  return '入库单详情未加载完成，禁止提交收货'
})
const finishTitle = computed(() => {
  if (!selected.value || canFinish.value) return '完成收货将生成差异/上架单并转已收货'
  if (submitting.value) return '收货提交中，请勿重复点击'
  if (selected.value.status !== 'receiving')
    return `当前状态「${inboundStatusText(selected.value.status)}」不可完成收货，仅收货中可完成`
  return '入库单详情未加载完成，禁止完成收货'
})

function prefillInputs(order: InboundOrderRecord) {
  for (const k of Object.keys(inputs)) delete inputs[k]
  for (const line of order.lines) {
    // real 输入为累计实收，以已收 receivedQty 预填/重置；mock 本地口径不变
    inputs[inputKey(line)] = realMode ? line.receivedQty : line.receivedQty || line.forecastQty
  }
}

function pick(code: string) {
  if (submitting.value) return // 在途禁止切换单据，防重载竞态串单
  selectedCode.value = code
  secondConfirmed.value = false
  finishConfirmPending.value = false
  submitError.value = ''
  detailLoadedCode.value = realMode ? null : code
  if (selected.value) prefillInputs(selected.value)
  if (realMode) void loadDetail(code)
}

/** real 模式详情加载失败明示区（404 NOT_FOUND 等错误码 + 后端文案原文） */
const detailError = ref('')
async function loadDetail(code: string) {
  const isCurrentLoadDetail = loadDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = currentWarehouseId.value
  const id = idByCode.value.get(code)
  if (warehouseId === undefined || id === undefined) {
    if (selectedCode.value === code) {
      detailLoadedCode.value = null
      detailError.value = '入库单详情加载失败：缺少当前仓或单据 ID，禁止提交收货'
    }
    return
  }
  try {
    const detail = await getWmsInboundOrderDetail(getApiClient(), id, warehouseId)
    if (!isCurrentLoadDetail()) return
    // 竞态校验：切换单据后过期的详情响应整单丢弃，不覆盖当前选中单
    if (selectedCode.value !== code) return
    const idx = orders.value.findIndex((o) => o.code === code)
    if (idx >= 0) {
      const merged = inboundDetailToOrder(detail, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: customerDirectory.value,
        skuByProductId: skuDirectory.value,
      })
      orders.value[idx] = merged
      prefillInputs(merged)
    }
    detailDiscrepancies.value = inboundDiscrepanciesFromDetail(detail, {
      customerCode:
        customerDirectory.value.get(detail.order.customerId) ?? String(detail.order.customerId),
      skuByProductId: skuDirectory.value,
    })
    detailError.value = ''
    detailLoadedCode.value = code
  } catch (error) {
    if (!isCurrentLoadDetail()) return
    if (selectedCode.value !== code) return
    detailLoadedCode.value = null
    detailError.value = `入库单详情加载失败：${pageErrorText(error)}`
  }
}

/** 写成功后重载：先列表（lines 置空）再详情回填，顺序防空 lines 覆盖；期间禁提交 */
async function reloadAfterWrite(code: string) {
  detailLoadedCode.value = null
  await loadOrders()
  if (selectedCode.value === code && orders.value.some((o) => o.code === code)) {
    await loadDetail(code)
  }
}

function applyMockResult(res: ReturnType<typeof submitReceiving>) {
  const idx = orders.value.findIndex((o) => o.code === res.order.code)
  if (idx >= 0) orders.value[idx] = res.order
  discrepancies.value.push(...res.discrepancies)
  const shortage = res.discrepancies.filter((d) => d.kind === 'shortage').length
  const overage = res.discrepancies.filter((d) => d.kind === 'overage').length
  if (shortage) {
    ElMessage.warning(
      `收货完成，生成少收差异 ${shortage} 条并进入补收队列（OMS 客户侧同步可见），按实收计费`,
    )
  }
  if (overage) {
    ElMessage.warning(
      `超收已按双闸放行：生成 OVERAGE 差异记录 ${overage} 条入队（异常标记，OMS 客户侧同步可见）`,
    )
  }
  if (!res.discrepancies.length) {
    ElMessage.success('收货完成')
  }
}

function mockSkuInputs(order: InboundOrderRecord): Record<string, number> {
  const skuInputs: Record<string, number> = {}
  for (const line of order.lines) {
    skuInputs[line.sku] = inputs[inputKey(line)] ?? line.receivedQty
  }
  return skuInputs
}

async function doSubmit() {
  if (submitting.value || !selected.value) return
  submitError.value = ''
  if (!realMode) {
    const res = submitReceiving(selected.value, mockSkuInputs(selected.value), {
      overageAllowed: overageAllowed.value,
      secondConfirmed: secondConfirmed.value,
    })
    if (!res.ok) {
      submitError.value = res.errors.join('；')
      for (const e of res.errors) ElMessage.error(e)
      return
    }
    secondConfirmed.value = false
    applyMockResult(res)
    return
  }
  const order = selected.value
  if (!receivable.value) {
    submitError.value = `当前状态「${inboundStatusText(order.status)}」不可提交收货，仅已提交/收货中可收货`
    return
  }
  if (detailLoadedCode.value !== order.code) {
    submitError.value = '入库单详情未加载完成（或加载失败），禁止提交收货'
    return
  }
  const orderId = idByCode.value.get(order.code)
  if (orderId === undefined) {
    submitError.value = '缺少服务端入库单 ID，禁止提交收货'
    return
  }
  // 累计实收 → 增量 delta 换算与本地拦截
  const lines: { lineId: number; qty: number }[] = []
  for (const line of order.lines) {
    if (line.id === undefined) {
      submitError.value = `${line.sku} 缺少服务端行 id（详情未完整加载），禁止提交收货`
      return
    }
    const cumulative = inputs[inputKey(line)]
    if (cumulative === undefined || !Number.isFinite(cumulative)) {
      submitError.value = `${line.sku} 累计实收数量未填写，禁止提交收货`
      return
    }
    const delta = cumulative - line.receivedQty
    if (delta < 0) {
      submitError.value = `${line.sku} 累计实收 ${cumulative} 小于已收 ${line.receivedQty}：无调减端点，不可调减已收数量`
      return
    }
    if (delta > 0) lines.push({ lineId: line.id, qty: delta })
  }
  if (!lines.length) {
    // 全零收货（整单未到）登记：契约无零收货关闭路径——receive 要求
    // qty>0 且 lines 非空、finish-receiving 仅 RECEIVING，SUBMITTED 整单
    // 未到无端点可关单；本地明示拦截、不假成功，待后端补契约后再接。
    if (order.lines.every((l) => l.receivedQty === 0)) {
      submitError.value =
        '整单未到（全零收货）：当前契约无零收货关闭路径（receive 须增量>0、完成收货仅收货中），未发请求'
    } else {
      submitError.value = '无新增量：累计实收与已收一致，未发请求'
    }
    return
  }
  submitting.value = true
  try {
    await receiveWmsInboundOrder(getApiClient(), {
      orderId,
      lines,
      confirmOverReceipt: secondConfirmed.value,
    })
    secondConfirmed.value = false
    finishConfirmPending.value = false
    ElMessage.success('收货已落服务端，可继续收货或完成收货')
    await reloadAfterWrite(order.code)
  } catch (error) {
    submitError.value = `收货提交失败：${pageErrorText(error)}`
  } finally {
    submitting.value = false
  }
}

async function doFinish() {
  if (submitting.value || !selected.value) return
  const order = selected.value
  if (order.status !== 'receiving') {
    submitError.value = `当前状态「${inboundStatusText(order.status)}」不可完成收货，仅收货中可完成`
    return
  }
  if (!finishConfirmPending.value) {
    finishConfirmPending.value = true
    ElMessage.warning('确认完成收货将生成差异/上架单并转已收货，请再次点击确认')
    return
  }
  submitError.value = ''
  if (!realMode) {
    const res = submitReceiving(order, mockSkuInputs(order), {
      overageAllowed: overageAllowed.value,
      secondConfirmed: secondConfirmed.value,
    })
    finishConfirmPending.value = false
    if (!res.ok) {
      submitError.value = res.errors.join('；')
      for (const e of res.errors) ElMessage.error(e)
      return
    }
    secondConfirmed.value = false
    applyMockResult(res)
    return
  }
  if (detailLoadedCode.value !== order.code) {
    finishConfirmPending.value = false
    submitError.value = '入库单详情未加载完成（或加载失败），禁止完成收货'
    return
  }
  const orderId = idByCode.value.get(order.code)
  if (orderId === undefined) {
    finishConfirmPending.value = false
    submitError.value = '缺少服务端入库单 ID，禁止完成收货'
    return
  }
  submitting.value = true
  try {
    await finishWmsInboundReceiving(getApiClient(), orderId)
    secondConfirmed.value = false
    finishConfirmPending.value = false
    ElMessage.success('完成收货已落服务端：差异/上架单已生成，单据转已收货')
    await reloadAfterWrite(order.code)
  } catch (error) {
    finishConfirmPending.value = false
    submitError.value = `完成收货失败：${pageErrorText(error)}`
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div>
    <h2 class="page-title">收货（{{ session.currentWarehouseCode }}）</h2>
    <el-form inline class="filter-form">
      <el-form-item label="状态筛选">
        <el-select
          v-model="statusFilter"
          data-testid="wms-receiving-status-filter"
          placeholder="全部状态"
          clearable
          style="width: 200px"
          @change="onStatusFilterChange"
        >
          <el-option
            v-for="opt in STATUS_FILTER_OPTIONS"
            :key="opt.code"
            :label="opt.label"
            :value="opt.code"
          />
        </el-select>
      </el-form-item>
    </el-form>
    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      :title="loadError"
      data-testid="wms-receiving-error"
      class="load-error"
    />
    <el-alert
      v-if="detailError"
      type="error"
      :closable="false"
      :title="detailError"
      data-testid="wms-receiving-detail-error"
      class="load-error"
    />
    <el-alert
      v-if="submitError"
      type="error"
      :closable="false"
      :title="submitError"
      data-testid="wms-receiving-submit-error"
      class="load-error"
    />
    <el-table
      data-testid="wms-receiving-table"
      :data="visibleOrders"
      border
      highlight-current-row
      @current-change="(r: InboundOrderRecord) => r && pick(r.code)"
    >
      <el-table-column prop="code" label="入库单号" width="150" />
      <el-table-column prop="customerCode" label="客户" width="100" />
      <el-table-column prop="trackingNo" label="跟踪号" min-width="160" />
      <!-- 预计到达：服务端字段三端同源（WMS v1.0.25），未申报呈现 — -->
      <el-table-column label="预计到达" width="110">
        <template #default="{ row }">{{ row.expectedArrivalDate || '—' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="130">
        <template #default="{ row }">{{ inboundStatusText(row.status) }}</template>
      </el-table-column>
      <el-table-column label="预报/实收/已上架" width="170">
        <template #default="{ row }">
          {{ orderForecastQty(row) }} / {{ orderReceivedQty(row) }} / {{ orderPutawayQty(row) }}
        </template>
      </el-table-column>
    </el-table>

    <div v-if="selected" class="detail">
      <h3 class="section-title">收货录入 · {{ selected.code }}</h3>
      <el-alert
        v-if="blockers.length"
        type="error"
        :closable="false"
        :title="`新品维护门：${blockers.join('、')} 首入仓未做新品维护，收货拦截（单据停在已提交）。请先到「新品维护」页录入实测尺寸/重量`"
      />
      <el-alert
        v-else-if="realMode && selected.blockedReason"
        type="error"
        :closable="false"
        :title="`收货阻塞：${selected.blockedReason}`"
      />
      <el-table :data="selected.lines" border data-testid="wms-receiving-lines-table">
        <el-table-column prop="sku" label="SKU" min-width="200" />
        <el-table-column prop="forecastQty" label="预报数量" width="100" />
        <el-table-column prop="receivedQty" label="已收数量" width="100" />
        <el-table-column label="累计实收数量" width="180">
          <template #default="{ row }">
            <el-input-number
              v-model="inputs[inputKey(row)]"
              :min="0"
              :disabled="submitting"
              :data-testid="`wms-receiving-row-qty-input-${inputKey(row)}`"
              @change="finishConfirmPending = false"
            />
          </template>
        </el-table-column>
      </el-table>
      <p class="note">
        输入为累计实收数量：提交时按「累计实收 −
        已收」换算增量落服务端，等于已收的行不重复收货，不可调减已收。
      </p>
      <el-form inline class="gate-form">
        <el-form-item label="仓库超收开关">
          <el-switch
            v-model="overageAllowed"
            :disabled="realMode || submitting"
            data-testid="wms-receiving-overage-switch"
          />
          <span class="note">{{
            realMode
              ? '只读回读仓库设置，维护归设置页；超收须开关开启 + 二次确认（双闸）'
              : '默认关；超收须开关开启 + 二次确认（双闸）'
          }}</span>
        </el-form-item>
        <el-form-item label="超收二次确认">
          <el-checkbox
            v-model="secondConfirmed"
            :disabled="submitting"
            data-testid="wms-receiving-overage-confirm"
            >已核对超收数量</el-checkbox
          >
        </el-form-item>
        <el-form-item>
          <el-button
            type="primary"
            :disabled="!canSubmit"
            :title="submitTitle"
            data-testid="wms-receiving-submit"
            @click="doSubmit"
            >提交收货</el-button
          >
          <el-button
            :disabled="!canFinish"
            :title="finishTitle"
            data-testid="wms-receiving-finish"
            @click="doFinish"
            >{{ finishConfirmPending ? '确认完成收货（生成差异/上架单）' : '完成收货' }}</el-button
          >
        </el-form-item>
      </el-form>
      <p v-if="!receivable" class="note">
        当前状态「{{
          inboundStatusText(selected.status)
        }}」不可提交收货、不可完成收货：仅已提交/收货中可收货，仅收货中可完成收货。
      </p>
      <p v-else-if="realMode && !detailReady" class="note">
        入库单详情未加载完成（或加载失败），禁止提交收货与完成收货。
      </p>
      <el-alert v-if="fee" type="info" :closable="false" :title="fee.note" />
      <div v-if="orderDiscrepancies.length" class="disc">
        <h4 class="section-title">
          差异记录与队列（少收差异与补收队列 / 超收 OVERAGE 记录，与 OMS 同源双端可见）
        </h4>
        <el-table :data="orderDiscrepancies" border data-testid="wms-receiving-discrepancy-table">
          <el-table-column prop="id" label="差异编号" width="180" />
          <el-table-column prop="sku" label="SKU" min-width="180" />
          <el-table-column label="类型" width="80">
            <template #default="{ row }">{{ row.kind === 'overage' ? '超收' : '少收' }}</template>
          </el-table-column>
          <el-table-column prop="forecastQty" label="预报" width="80" />
          <el-table-column prop="receivedQty" label="实收" width="80" />
          <el-table-column prop="diffQty" label="差异量" width="90" />
          <el-table-column label="状态" width="170">
            <template #default="{ row }">
              {{
                row.status === 'pending_topup'
                  ? '待补收（队列中）'
                  : row.status === 'overage_pending'
                    ? '超收待确认（队列中）'
                    : row.status === 'closed_topup'
                      ? '已关闭（补收完成）'
                      : '已关闭（客户确认）'
              }}
            </template>
          </el-table-column>
        </el-table>
      </div>
    </div>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.section-title {
  font-size: 15px;
  margin: 18px 0 10px;
}
.detail {
  margin-top: 8px;
}
.filter-form {
  margin-bottom: 4px;
}
.load-error {
  margin-bottom: 12px;
}
.gate-form {
  margin-top: 14px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-left: 8px;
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
