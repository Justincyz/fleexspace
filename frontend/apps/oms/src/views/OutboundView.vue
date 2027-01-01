<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  cancelOmsOutboundOrder,
  cancelOutboundOrder,
  channelName,
  confirmOutboundTruncation,
  createOutboundOrder,
  formatMoney,
  getApiClient,
  getOmsOutboundOrderDetail,
  isRealApiMode,
  listOmsOutboundOrders,
  listSelectableProducts,
  maskRecipientAddress,
  maskRecipientName,
  MOCK_CHANNELS,
  MOCK_CUSTOMERS,
  MOCK_OUTBOUND_EXCEPTIONS,
  MOCK_OUTBOUND_ORDERS,
  OMS_STATUS_TO_API,
  omsOrderListViewToRecord,
  omsOutboundDetailToRecord,
  outboundOrderFromDto,
  outboundSelectableProducts,
  requestInterception,
  requestOmsInterception,
  statusLabel,
  submitOutbound,
  submitOutboundOrder,
  trialForDraft,
  type AddressType,
  type ChannelTypeCode,
  type OmsOrderListViewDto,
  type OutboundExceptionRecord,
  type OutboundOrderRecord,
  type SelectableProductDto,
  pageErrorText,
  createDirtyTracker,
} from '@fleex/shared'
import { useDirtyDialogClose, useDirtyLeaveGuard, useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
import { useMenuGate } from '../menu-gate'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealOrdersSeq = useRequestSeq()
const loadRealCountsSeq = useRequestSeq()
const loadDetailSeq = useRequestSeq()
const loadRealProductsSeq = useRequestSeq()

/**
 * 一件代发出库（第 4 波 #24 新建 + #25 列表/详情）：
 * - 新建：渠道下拉、产品选择器（只列有可用库存）、addressType 录入（区分型附加费触发源）、
 *   费用试算区（本地试算、未接通服务端试算、无包材行）、超量实时提示（不静默截断）；
 * - 提交：截断确认双值明示 → 校验失败落异常（不锁定）→ D0007 两错误码文案透传；
 * - 详情：状态时间线、费用详情页签、收件信息脱敏、包裹维度。
 *
 * 联调轮（real 模式）：建单走 POST /api/oms/outbound-orders、提交走 POST /{id}/submit
 * （account 查询参数由会话账号提供；customerId/warehouseId 数值上下文来自 API 配置，
 * 数值 ID 取会话装配真源（A23，sessionContext））。
 * 提交被 D0007 门槛拦截时，后端错误码与明示文案（含试算金额与可下单/限额数字）经
 * ApiError 透传，在页内错误区（oms-outbound-submit-error）与消息条双通道明示，不笼统化。
 * 列表走 GET /api/oms/outbound-orders（OMS 契约 v1.0.2，联调缺口②销项）：客户范围由
 * 账号归属在服务端定；页签即状态筛选——切页签按 OMS 状态枚举名作为 status 参数重新
 * 拉取，页签计数另取不带 status 的全量；账号不存在（404 ACCOUNT_NOT_FOUND）等加载
 * 失败落页内错误区（oms-outbound-list-error）明示。mock 模式行为不变。
 * 波次列（OMS v1.0.20）：列表响应行改视图行 {order, waveCode}（OmsOrderListView），
 * waveCode（波次单号 docNo）经 omsOrderListViewToRecord 透传到记录，列表呈波次列——
 * 未入波次（waveCode 为 null）呈「—」，不以 waveId 数值冒充；mock 记录同带 waveCode
 * 语义、同列呈现。
 *
 * 行级数据接线（§16.8 前端侧销项）：选中单据时改取详情端点
 * GET /api/oms/outbound-orders/{id}?account=（OMS v1.0.3，account 必填范围守卫）——
 * 明细行（数量/已锁定）与包裹行回填详情区两张表；详情 403 FORBIDDEN（单据属他人
 * 客户）等加载失败落页内错误区（oms-outbound-detail-error），错误码 + 后端文案明示。
 *
 * 多行建单（多行建单包，契约 OMS v1.0.23）：新建表单为多行编辑——加行/删行、
 * 逐行产品选择与数量；同 SKU 在其他行已选时选项禁用（源头防重复），提交前再逐行
 * 校验并把错误定位到行（行下红字 + 首条错误消息含行号）；行数上限 100 与重复行
 * 拦截口径与服务端同文案（服务端为权威，400 原文透传）。试算按全部有效行合计。
 */
const realMode = isRealApiMode()
/** 页面呈现门（D-48-01 收口）：无「小包出库单」菜单节点整页收起（见 menu-gate.ts 口径） */
const canAccess = useMenuGate('oms.warehouse-service.outbound')
const apiContext = computed(() => sessionContext())
const account = computed(() => session.result?.profile.account ?? '')
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const customer = computed(() => MOCK_CUSTOMERS.find((c) => c.code === customerCode.value))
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
const exceptions = ref<OutboundExceptionRecord[]>(
  realMode ? [] : MOCK_OUTBOUND_EXCEPTIONS.map((e) => ({ ...e })),
)
/** real 模式提交门槛错误明示区（D0007 两错误码 + 金额文案原文） */
const submitError = ref('')
const myOrders = computed(() => orders.value.filter((o) => o.customerCode === customerCode.value))

const tab = ref('all')
const TABS = [
  { key: 'all', label: '全部' },
  { key: 'draft', label: '草稿' },
  { key: 'pending_submit', label: '待提交' },
  { key: 'warehouse_processing', label: '仓库处理中' },
  { key: 'exception', label: '异常' },
  { key: 'shipped', label: '已出库' },
  { key: 'cancelled', label: '已取消' },
] as const
/** real 模式页签计数源：不带 status 拉到的全量（展示列表按页签服务端筛选，计数不随之缩水） */
const countOrders = ref<OutboundOrderRecord[]>([])
const countSource = computed(() =>
  (realMode ? countOrders.value : orders.value).filter(
    (o) => o.customerCode === customerCode.value,
  ),
)
const tabCounts = computed(() => {
  const counts: Record<string, number> = { all: countSource.value.length }
  for (const t of TABS.slice(1)) {
    counts[t.key] = countSource.value.filter((o) => o.omsStatus === t.key).length
  }
  return counts
})

/** real 模式列表加载失败明示区（404 ACCOUNT_NOT_FOUND 等错误码 + 后端文案原文） */
const listError = ref('')
function mapListDto(dto: OmsOrderListViewDto): OutboundOrderRecord {
  return omsOrderListViewToRecord(dto, {
    customerCode: customerCode.value,
    warehouseCode: warehouseCode.value,
  })
}

async function loadRealOrders() {
  const isCurrentLoadRealOrders = loadRealOrdersSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!account.value) return
  try {
    const status = tab.value === 'all' ? undefined : OMS_STATUS_TO_API[tab.value]
    const dtos = await listOmsOutboundOrders(getApiClient(), account.value, status)
    if (!isCurrentLoadRealOrders()) return
    orders.value = dtos.map(mapListDto)
    listError.value = ''
  } catch (error) {
    if (!isCurrentLoadRealOrders()) return
    const text = pageErrorText(error)
    listError.value = `出库单列表加载失败：${text}`
  }
}

/** 页签计数加载失败明示区（深挖十九轮：此前静默，徽标 0/旧值冒充真实分布） */
const countsError = ref('')
/** 计数全量刷新（建单/提交改变状态分布后调用；失败明示，计数保持上次值） */
async function loadRealCounts() {
  const isCurrentLoadRealCounts = loadRealCountsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!account.value) return
  try {
    const dtos = await listOmsOutboundOrders(getApiClient(), account.value)
    if (!isCurrentLoadRealCounts()) return
    countOrders.value = dtos.map(mapListDto)
    countsError.value = ''
  } catch (error) {
    if (!isCurrentLoadRealCounts()) return
    countsError.value = `页签计数加载失败（计数可能不准）：${pageErrorText(error)}`
  }
}

onMounted(() => {
  if (!realMode || !canAccess.value) return
  void loadRealOrders()
  void loadRealCounts()
})

watch(tab, () => {
  if (realMode) void loadRealOrders()
})
const visibleOrders = computed(() =>
  tab.value === 'all' ? myOrders.value : myOrders.value.filter((o) => o.omsStatus === tab.value),
)

const selectedCode = ref('')
const selected = computed(() => myOrders.value.find((o) => o.code === selectedCode.value))
/** 选中单的异常记录（页面异常状态按单号过滤；real 详情全量含已出清，mock 同源） */
const selectedExceptions = computed(() =>
  exceptions.value.filter((e) => e.outboundCode === selectedCode.value),
)

function replaceOrder(next: OutboundOrderRecord) {
  const idx = orders.value.findIndex((o) => o.code === next.code)
  if (idx >= 0) orders.value[idx] = next
}

/** real 模式详情加载失败明示区（403 FORBIDDEN 等错误码 + 后端文案原文） */
const detailError = ref('')
function onCurrentChange(row: OutboundOrderRecord | null) {
  selectedCode.value = row?.code ?? ''
  if (realMode && row) void loadDetail(row)
}

/** real 模式行级详情：选中即拉详情端点回填明细行/包裹行（account 守卫在服务端） */
async function loadDetail(row: OutboundOrderRecord) {
  const isCurrentLoadDetail = loadDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!account.value) return
  try {
    const dto = await getOmsOutboundOrderDetail(getApiClient(), account.value, row.id)
    if (!isCurrentLoadDetail()) return
    const mapped = omsOutboundDetailToRecord(dto, {
      customerCode: customerCode.value,
      warehouseCode: warehouseCode.value,
    })
    // 原地回填、不替换行对象：el-table 以行对象引用跟踪当前行，替换对象会触发
    // current-change(null) 清空选中、详情区随之消失——只覆写字段，保留行身份
    Object.assign(row, mapped)
    // 异常记录同步进页面异常状态（盘点 A18）：以详情全量（含已出清）替换该单
    // 旧记录，其余单据记录不动；详情区异常表与 mock 同源呈现
    exceptions.value = [
      ...exceptions.value.filter((e) => e.outboundCode !== row.code),
      ...(mapped.exceptions ?? []),
    ]
    detailError.value = ''
  } catch (error) {
    if (!isCurrentLoadDetail()) return
    const text = pageErrorText(error)
    detailError.value = `出库单详情加载失败：${text}`
  }
}

/** 详情失败重试（深挖二十八轮）：对当前选中单重新拉详情，成功清错误区 */
function retryDetail() {
  const row = selected.value
  if (row) void loadDetail(row)
}

// --- 提交（含截断确认协议与两错误码透传） --------------------------------------
/** real 模式提交：服务端 D0007 门槛校验，错误码与金额文案经 ApiError 明示 */
async function doSubmitReal(order: OutboundOrderRecord) {
  submitError.value = ''
  const client = getApiClient()
  try {
    const res = await submitOutboundOrder(client, account.value, order.id)
    if (res.outcome === 'TRUNCATION_CONFIRMATION_REQUIRED') {
      const details = res.truncations
        .map((t) => `${t.sku}：请求 ${t.requestedQty}，可用 ${t.availableQty}`)
        .join('；')
      try {
        await confirmBox(
          `${res.message}${details ? `（${details}）` : ''}。确认后按可用量成单，是否继续？`,
          '超量截断确认（双值明示）',
          {
            testId: 'oms-outbound-truncation-dialog',
            confirmButtonText: '确认截断并提交',
            cancelButtonText: '取消',
          },
        )
      } catch {
        return // 取消：不成单、不锁定
      }
      const confirmed = await confirmOutboundTruncation(client, account.value, order.id)
      replaceOrder(
        outboundOrderFromDto(confirmed, {
          customerCode: order.customerCode,
          warehouseCode: order.warehouseCode,
          lines: order.lines,
        }),
      )
      ElMessage.success('已按可用量截断并提交')
      void loadRealCounts()
      return
    }
    if (res.outcome === 'VALIDATION_FAILED_ABNORMAL') {
      order.omsStatus = 'exception'
      ElMessage.warning(res.message)
      void loadRealCounts()
      return
    }
    order.omsStatus = 'warehouse_processing'
    order.wmsStatus = 'pending'
    ElMessage.success(res.message)
    void loadRealCounts()
  } catch (error) {
    // D0007：ORDERABLE_INSUFFICIENT / ORDER_LIMIT_EXCEEDED 等业务错误——
    // 错误码 + 后端明示文案（含试算金额与可下单/限额数字）双通道呈现，不收敛为笼统失败
    const text = pageErrorText(error)
    submitError.value = text
    ElMessage.error(text)
  }
}

async function doSubmit(order: OutboundOrderRecord, confirmTruncation = false) {
  if (realMode) return doSubmitReal(order)
  if (!customer.value) return
  const trial = trialForDraft({
    channelCode: order.channelCode,
    country: order.recipientCountry,
    zip: order.recipientZip,
    state: order.recipientState,
    lines: order.lines,
    customerCode: order.customerCode,
    date: '2026-12-06',
  })
  const res = submitOutbound(order, {
    customer: customer.value,
    trialAmount: trial.total,
    confirmTruncation,
  })
  if (res.outcome === 'TRUNCATION_CONFIRMATION_REQUIRED') {
    try {
      await confirmBox(
        `${res.message}。确认后按可用量成单，是否继续？`,
        '超量截断确认（双值明示）',
        {
          testId: 'oms-outbound-truncation-dialog',
          confirmButtonText: '确认截断并提交',
          cancelButtonText: '取消',
        },
      )
    } catch {
      return // 取消：不成单、不锁定
    }
    return doSubmit(order, true)
  }
  if (res.outcome === 'ERROR') {
    // D0007 两错误码明示文案透传（ORDERABLE_INSUFFICIENT / ORDER_LIMIT_EXCEEDED）
    ElMessage.error(`[${res.errorCode}] ${res.message}`)
    return
  }
  replaceOrder(res.order)
  if (res.outcome === 'VALIDATION_FAILED_ABNORMAL') {
    if (res.exception) exceptions.value.push(res.exception)
    ElMessage.warning(res.message)
    return
  }
  ElMessage.success(res.message)
}

async function doCancel(order: OutboundOrderRecord) {
  // 深挖十九轮：real 取消接契约端点（此前纯本地假成功，刷新即回滚）
  if (realMode) {
    try {
      await cancelOmsOutboundOrder(getApiClient(), account.value, order.id)
      ElMessage.success(`出库单 ${order.code} 已取消`)
      await loadRealOrders()
      await loadRealCounts()
    } catch (error) {
      submitError.value = `取消失败：${pageErrorText(error)}`
      ElMessage.error(submitError.value)
    }
    return
  }
  const res = cancelOutboundOrder(order)
  if (!res.ok) return ElMessage.error(res.message)
  replaceOrder(res.order)
  ElMessage.success(res.message)
}

async function doRequestInterception(order: OutboundOrderRecord) {
  // backend §145：OMS 发起截单端点已落，real 走服务端落 WMS 截单队列
  if (realMode) {
    try {
      await requestOmsInterception(getApiClient(), account.value, order.id)
      ElMessage.success(`出库单 ${order.code} 已发起截单，等待仓库处置`)
      await loadRealOrders()
      await loadRealCounts()
    } catch (error) {
      submitError.value = `发起截单失败：${pageErrorText(error)}`
      ElMessage.error(submitError.value)
    }
    return
  }
  const res = requestInterception(order, `INT-${Date.now().toString().slice(-6)}`)
  if (!res.ok) return ElMessage.error(res.message)
  replaceOrder(res.order)
  ElMessage.success(`${res.message}（单号 ${res.request?.id}，阶段 ${res.request?.stage}）`)
}

// --- 新建出库单（#24） ---------------------------------------------------------
const dialogVisible = ref(false)
const form = reactive({
  channelCode: 'ch-chenshi-usps',
  channelType: 'WAREHOUSE_LABEL' as ChannelTypeCode,
  labelFileRef: '',
  recipientName: '',
  recipientCountry: 'US',
  recipientState: '',
  recipientCity: '',
  recipientAddress: '',
  recipientZip: '',
  addressType: 'RESIDENTIAL' as AddressType,
})
/** 建单明细行（多行编辑）：每行一个产品 + 数量，同 SKU 不可重复（与服务端同口径） */
const formLines = reactive<{ sku: string; qty: number }[]>([{ sku: '', qty: 1 }])
// 深挖二十二轮：新建出库脏守卫——快照 {form, lines}（行序即录入序，
// 数组顺序敏感）；逐行校验错误 lineErrors 与派生试算 draftTrial 不入快照
const outboundCreateDirtyTracker = createDirtyTracker<unknown>(null)
function createSnapshot() {
  return { form, lines: formLines }
}
const isOutboundCreateDirty = () => outboundCreateDirtyTracker.isDirty(createSnapshot())
useDirtyLeaveGuard(
  () => dialogVisible.value && isOutboundCreateDirty(),
  'oms-outbound-create-dirty-leave-dialog',
)
// 深挖二十四轮：关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定
const {
  beforeClose: outboundCreateBeforeClose,
  saving: outboundCreateSaving,
  runSaving: runOutboundCreateSaving,
  requestClose: requestCloseOutboundCreate,
} = useDirtyDialogClose(isOutboundCreateDirty, 'oms-outbound-create-dirty-close-dialog')
/** 逐行校验错误（下标与 formLines 对齐，空串 = 该行无误）；提交时定位到行呈现 */
const lineErrors = ref<string[]>([])
const selectable = computed(() =>
  outboundSelectableProducts(customerCode.value, warehouseCode.value),
)
/** real 模式可选产品（GET selectable-products：只列有可用库存的正品，含数值 productId） */
const realProducts = ref<SelectableProductDto[]>([])
/** 两模式统一的产品选项源（real 为服务端可选清单，mock 为本地同口径清单） */
const productOptions = computed(() => (realMode ? realProducts.value : selectable.value))
function lineProduct(line: { sku: string }) {
  return productOptions.value.find((r) => r.sku === line.sku)
}
/** 该 SKU 是否已被其他行选中（选项禁用依据，源头防重复行） */
function isSkuTaken(sku: string, exceptIdx: number) {
  return formLines.some((l, i) => i !== exceptIdx && l.sku !== '' && l.sku === sku)
}
function addLine() {
  if (formLines.length >= 100) return ElMessage.error('出库单明细行数不能超过 100 行')
  formLines.push({ sku: '', qty: 1 })
}
function removeLine(idx: number) {
  if (formLines.length <= 1) return
  formLines.splice(idx, 1)
  lineErrors.value = []
}
/**
 * 提交前逐行校验：未选产品 / 数量小于 1 / 与其他行同 SKU 重复 / 超行数上限。
 * 返回首条错误（含行号，供消息条明示）；逐行错误同步落 lineErrors 定位到行。
 */
function validateCreateLines(): string | null {
  const errors = formLines.map((line, idx) => {
    if (!line.sku) return `第 ${idx + 1} 行：请选择产品（选择器只列有可用库存的 SKU）`
    if (!line.qty || line.qty < 1) return `第 ${idx + 1} 行：数量必须为正`
    const dupIdx = formLines.findIndex((l, i) => i !== idx && l.sku !== '' && l.sku === line.sku)
    if (dupIdx >= 0) {
      return `第 ${idx + 1} 行：与第 ${dupIdx + 1} 行产品重复（${line.sku}），同一产品只能出现一行，请合并数量`
    }
    return ''
  })
  lineErrors.value = errors
  const first = errors.find((e) => e !== '')
  if (first) return first
  if (formLines.length > 100) return '出库单明细行数不能超过 100 行'
  return null
}

async function loadRealProducts() {
  const isCurrentLoadRealProducts = loadRealProductsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (apiContext.value.customerId === undefined || apiContext.value.warehouseId === undefined)
    return
  try {
    realProducts.value = await listSelectableProducts(
      getApiClient(),
      apiContext.value.customerId,
      apiContext.value.warehouseId,
    )
    if (!isCurrentLoadRealProducts()) return
  } catch (error) {
    if (!isCurrentLoadRealProducts()) return
    const text = pageErrorText(error)
    ElMessage.error(`可选产品加载失败：${text}`)
  }
}

if (realMode && canAccess.value) void loadRealProducts()
const draftTrial = computed(() =>
  trialForDraft({
    channelCode: form.channelCode,
    country: form.recipientCountry,
    zip: form.recipientZip,
    state: form.recipientState,
    lines: formLines.filter((l) => l.sku).map((l) => ({ sku: l.sku, qty: l.qty })),
    customerCode: customerCode.value,
    date: '2026-12-06',
  }),
)
const channelsForWarehouse = computed(() =>
  MOCK_CHANNELS.filter((c) => c.enabled && c.warehouseCodes.includes(warehouseCode.value)),
)
/**
 * real 可用渠道判定（深挖二十八轮）：渠道清单恒为本地 mock（仅覆盖
 * MUSEZIYING 等演示仓），当前仓无可用渠道或所选渠道不在清单内时
 * 禁用建单提交并明示，不以默认渠道码静默提交服务端。
 */
const noUsableChannel = computed(
  () => realMode && !channelsForWarehouse.value.some((c) => c.code === form.channelCode),
)

function openCreate() {
  Object.assign(form, {
    channelCode: 'ch-chenshi-usps',
    channelType: 'WAREHOUSE_LABEL',
    labelFileRef: '',
    recipientName: '',
    recipientCountry: 'US',
    recipientState: '',
    recipientCity: '',
    recipientAddress: '',
    recipientZip: '',
    addressType: 'RESIDENTIAL',
  })
  formLines.splice(0, formLines.length, { sku: '', qty: 1 })
  lineErrors.value = []
  dialogVisible.value = true
  outboundCreateDirtyTracker.markClean(createSnapshot())
}

/** real 模式建单：POST /api/oms/outbound-orders（数值 ID 上下文 + account 归属校验在服务端） */
async function submitCreateReal() {
  if (noUsableChannel.value) {
    return ElMessage.error('当前仓无可用物流渠道（渠道清单未接通），无法新建出库单')
  }
  const lineError = validateCreateLines()
  if (lineError) return ElMessage.error(lineError)
  if (form.channelType === 'UPLOAD_LABEL' && !form.labelFileRef.trim()) {
    return ElMessage.error('上传物流面单渠道：面单文件必填')
  }
  if (!form.recipientZip.trim()) return ElMessage.error('收件邮编必填（分区校验依据）')
  if (formLines.some((l) => !realProducts.value.some((r) => r.sku === l.sku))) {
    return ElMessage.error('所选产品不在服务端可选清单内，请刷新后重选')
  }
  if (apiContext.value.customerId === undefined || apiContext.value.warehouseId === undefined) {
    return ElMessage.error(
      '会话上下文缺失：会话装配无 customerId / warehouseId（请重新登录），无法建单',
    )
  }
  try {
    const dto = await createOutboundOrder(getApiClient(), account.value, {
      customerId: apiContext.value.customerId,
      warehouseId: apiContext.value.warehouseId,
      channelCode: form.channelCode,
      channelType: form.channelType,
      recipientName: form.recipientName || undefined,
      recipientCountry: form.recipientCountry || undefined,
      recipientState: form.recipientState || undefined,
      recipientCity: form.recipientCity || undefined,
      recipientAddress: form.recipientAddress || undefined,
      recipientZip: form.recipientZip.trim(),
      currency: 'USD',
      labelFileRef: form.channelType === 'UPLOAD_LABEL' ? form.labelFileRef.trim() : undefined,
      addressType: form.addressType,
      lines: formLines.map((l) => ({
        productId: realProducts.value.find((r) => r.sku === l.sku)!.productId,
        qty: l.qty,
      })),
    })
    const created = outboundOrderFromDto(dto, {
      customerCode: customerCode.value,
      warehouseCode: warehouseCode.value,
      lines: formLines.map((l) => ({ sku: l.sku, qty: l.qty, lockedQty: 0 })),
    })
    orders.value.unshift(created)
    countOrders.value.unshift(created)
    dialogVisible.value = false
    ElMessage.success(`出库单 ${dto.docNo} 已创建（待提交），可在列表提交`)
  } catch (error) {
    const text = pageErrorText(error)
    ElMessage.error(text)
  }
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitCreate() {
  await runOutboundCreateSaving(async () => {
    await submitCreateInner()
  })
}
function submitCreateInner() {
  if (realMode) return submitCreateReal()
  const lineError = validateCreateLines()
  if (lineError) return ElMessage.error(lineError)
  if (form.channelType === 'UPLOAD_LABEL' && !form.labelFileRef.trim()) {
    return ElMessage.error('上传物流面单渠道：面单文件必填')
  }
  if (!form.recipientZip.trim()) return ElMessage.error('收件邮编必填（分区校验依据）')
  const order: OutboundOrderRecord = {
    id: Date.now(),
    code: `OBS${Date.now().toString().slice(-10)}`,
    customerCode: customerCode.value,
    warehouseCode: warehouseCode.value,
    channelCode: form.channelCode,
    channelType: form.channelType,
    recipientName: form.recipientName,
    recipientCountry: form.recipientCountry,
    recipientState: form.recipientState,
    recipientCity: form.recipientCity,
    recipientAddress: form.recipientAddress,
    recipientZip: form.recipientZip.trim(),
    addressType: form.addressType,
    currency: 'USD',
    labelFileRef: form.channelType === 'UPLOAD_LABEL' ? form.labelFileRef.trim() : null,
    lines: formLines.map((l) => ({ sku: l.sku, qty: l.qty, lockedQty: 0 })),
    omsStatus: 'pending_submit',
    wmsStatus: null,
    interceptionStatus: 'NONE',
    waveCode: null,
    parcels: [],
    reviewed: false,
    reviewedQty: 0,
    weighedWeightKg: null,
    zone: null,
    trialAmount: null,
    feeAmount: null,
    feeDocCode: null,
    abnormalHold: false,
    routingCarrier: null,
    routingZone: null,
    routingTrace: null,
    createdAtIso: new Date().toISOString(),
  }
  orders.value.unshift(order)
  dialogVisible.value = false
  ElMessage.success('出库单已创建（待提交），可在列表提交')
}
</script>

<template>
  <div>
    <h2 class="page-title">一件代发出库</h2>
    <!-- 无菜单节点直链处置（D-48-01）：整页收起 + 无权限提示（仿 AccountsView 管理面先例），
         列表/新建入口/下单表单均不渲染；授权边界仍在服务端 -->
    <template v-if="!canAccess">
      <el-alert
        type="warning"
        show-icon
        :closable="false"
        data-testid="oms-outbound-forbidden"
        title="当前账号角色无「小包出库单」权限：本页不可见（菜单未装配，直链同样收口）。"
      />
      <p class="note">
        如需下单，请联系本客户管理员账号为当前角色开通「仓储服务 / 小包出库单」权限。
      </p>
    </template>
    <template v-else>
      <el-button type="primary" data-testid="oms-outbound-create" @click="openCreate"
        >新建出库单</el-button
      >
      <el-alert
        v-if="submitError"
        :title="submitError"
        type="error"
        show-icon
        class="submit-error"
        data-testid="oms-outbound-submit-error"
        @close="submitError = ''"
      />
      <el-alert
        v-if="listError"
        :title="listError"
        type="error"
        show-icon
        class="submit-error"
        data-testid="oms-outbound-list-error"
        @close="listError = ''"
      />
      <el-alert
        v-if="countsError"
        :title="countsError"
        type="warning"
        show-icon
        class="submit-error"
        data-testid="oms-outbound-counts-error"
        @close="countsError = ''"
      />
      <el-alert
        v-if="detailError"
        :title="detailError"
        type="error"
        show-icon
        class="submit-error"
        data-testid="oms-outbound-detail-error"
        @close="detailError = ''"
      >
        <el-button size="small" data-testid="oms-outbound-detail-retry" @click="retryDetail">
          重试加载详情
        </el-button>
      </el-alert>
      <el-tabs v-model="tab" class="tabs" data-testid="oms-outbound-tabs">
        <el-tab-pane
          v-for="t in TABS"
          :key="t.key"
          :name="t.key"
          :label="`${t.label}（${tabCounts[t.key] ?? 0}）`"
          :data-testid="`oms-outbound-tab-${t.key}`"
        />
      </el-tabs>
      <el-table
        :data="visibleOrders"
        border
        data-testid="oms-outbound-table"
        highlight-current-row
        @current-change="onCurrentChange"
      >
        <el-table-column prop="code" label="出库单号" width="150" />
        <el-table-column label="物流渠道" min-width="170">
          <template #default="{ row }">{{ channelName(row.channelCode) }}</template>
        </el-table-column>
        <el-table-column label="收件地" width="150">
          <template #default="{ row }">{{ row.recipientCity }} {{ row.recipientZip }}</template>
        </el-table-column>
        <el-table-column label="状态" width="120">
          <template #default="{ row }">{{ statusLabel('outboundOms', row.omsStatus) }}</template>
        </el-table-column>
        <el-table-column label="波次" width="150">
          <template #default="{ row }">{{ row.waveCode ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="截单" width="100">
          <template #default="{ row }">
            <el-tag v-if="row.interceptionStatus !== 'NONE'" type="warning">截单处理中</el-tag>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column label="试算/费用" width="130">
          <template #default="{ row }">
            {{
              row.feeAmount
                ? formatMoney(row.feeAmount)
                : row.trialAmount
                  ? formatMoney(row.trialAmount)
                  : '-'
            }}
          </template>
        </el-table-column>
        <el-table-column label="操作" width="230">
          <template #default="{ row }">
            <el-button
              v-if="row.omsStatus === 'pending_submit'"
              size="small"
              type="primary"
              :data-testid="`oms-outbound-row-submit-${row.code}`"
              @click="doSubmit(row)"
            >
              提交
            </el-button>
            <el-button
              v-if="row.omsStatus === 'draft' || row.omsStatus === 'pending_submit'"
              size="small"
              :data-testid="`oms-outbound-row-cancel-${row.code}`"
              @click="doCancel(row)"
            >
              取消
            </el-button>
            <el-button
              v-if="row.omsStatus === 'warehouse_processing' && row.interceptionStatus === 'NONE'"
              size="small"
              type="warning"
              :data-testid="`oms-outbound-row-interception-${row.code}`"
              @click="doRequestInterception(row)"
            >
              发起截单
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="selected" class="detail">
        <h3 class="section-title">出库单详情 · {{ selected?.code }}</h3>
        <div class="timeline">
          <span class="tl-step done">草稿/待提交</span>
          <span class="tl-arrow">→</span>
          <span
            class="tl-step"
            :class="{
              done:
                selected?.omsStatus === 'warehouse_processing' || selected?.omsStatus === 'shipped',
            }"
            >仓库处理中</span
          >
          <span class="tl-arrow">→</span>
          <span class="tl-step" :class="{ done: selected?.omsStatus === 'shipped' }">已出库</span>
          <span v-if="selected?.omsStatus === 'exception'" class="tl-step warn"
            >异常（落 OMS 异常队列）</span
          >
          <span v-if="selected?.omsStatus === 'cancelled'" class="tl-step warn">已取消</span>
        </div>
        <el-descriptions :column="3" border class="desc">
          <el-descriptions-item label="收件人">
            {{ maskRecipientName(selected?.recipientName ?? '') }}（脱敏）
          </el-descriptions-item>
          <el-descriptions-item label="地址">
            {{ maskRecipientAddress(selected?.recipientAddress ?? '') }}（脱敏）
          </el-descriptions-item>
          <el-descriptions-item label="地址类型">
            {{ selected?.addressType === 'COMMERCIAL' ? '商业' : '住宅' }}
          </el-descriptions-item>
          <el-descriptions-item label="渠道">{{
            channelName(selected?.channelCode ?? '')
          }}</el-descriptions-item>
          <el-descriptions-item label="分区">{{
            selected?.zone ?? '出库时定格'
          }}</el-descriptions-item>
          <el-descriptions-item label="波次">{{
            selected?.waveCode ?? '未入波次'
          }}</el-descriptions-item>
        </el-descriptions>
        <el-table
          :data="selected?.lines ?? []"
          border
          class="tbl"
          data-testid="oms-outbound-detail-table"
        >
          <el-table-column prop="sku" label="SKU" min-width="200" />
          <el-table-column prop="qty" label="数量" width="90" />
          <el-table-column prop="lockedQty" label="已锁定" width="90" />
        </el-table>
        <template v-if="selectedExceptions.length">
          <h4 class="section-title">异常记录</h4>
          <el-table
            :data="selectedExceptions"
            border
            class="tbl"
            data-testid="oms-outbound-exceptions-table"
          >
            <el-table-column prop="type" label="异常类型" min-width="160" />
            <el-table-column prop="reason" label="原因" min-width="260" />
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                {{
                  row.status === 'OPEN' ? '待处理' : row.status === 'RESOLVED' ? '已出清' : '已取消'
                }}
              </template>
            </el-table-column>
          </el-table>
        </template>
        <h4 class="section-title">费用详情</h4>
        <p class="note">
          试算金额 {{ selected?.trialAmount ? formatMoney(selected.trialAmount) : '-' }}；实扣费用
          {{ selected?.feeAmount ? formatMoney(selected.feeAmount) : '未生成' }}；费用单
          {{ selected?.feeDocCode ?? '未生成' }}（费用以 OMP 费用单为唯一事实源，试算为本地估算）
        </p>
        <h4 class="section-title">包裹维度</h4>
        <el-table :data="selected?.parcels ?? []" border data-testid="oms-outbound-parcels-table">
          <el-table-column prop="parcelNo" label="包裹序号" width="90" />
          <el-table-column prop="weightKg" label="重量(kg)" width="100" />
          <el-table-column label="分区" width="90">
            <template #default="{ row }">{{ row.zone ?? '出库时定格' }}</template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              {{
                row.status === 'shipped'
                  ? '已出库'
                  : row.status === 'removed'
                    ? '已回架（截单）'
                    : '待出库'
              }}
            </template>
          </el-table-column>
        </el-table>
      </div>

      <el-dialog
        v-model="dialogVisible"
        title="新建出库单"
        width="640px"
        data-testid="oms-outbound-dialog"
        :before-close="outboundCreateBeforeClose"
      >
        <el-form :model="form" label-width="110px">
          <el-form-item label="物流渠道">
            <el-select v-model="form.channelCode" data-testid="oms-outbound-channel-select">
              <el-option
                v-for="c in channelsForWarehouse"
                :key="c.code"
                :label="c.name"
                :value="c.code"
              />
            </el-select>
          </el-form-item>
          <el-alert
            v-if="noUsableChannel"
            type="warning"
            :closable="false"
            style="margin-bottom: 12px"
            data-testid="oms-outbound-channel-real-note"
            title="当前仓无可用物流渠道（渠道清单未接通服务端），暂无法新建出库单，请切换仓库或联系运营配置渠道。"
          />
          <el-form-item label="渠道类型">
            <el-select v-model="form.channelType" data-testid="oms-outbound-channel-type-select">
              <el-option label="仓库面单" value="WAREHOUSE_LABEL" />
              <el-option label="上传物流面单" value="UPLOAD_LABEL" />
              <el-option label="无需物流服务" value="NO_SERVICE" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="form.channelType === 'UPLOAD_LABEL'" label="面单文件">
            <el-input
              v-model="form.labelFileRef"
              placeholder="面单文件必填（引用）"
              data-testid="oms-outbound-label-file-input"
            />
          </el-form-item>
          <el-form-item label="收件人"
            ><el-input v-model="form.recipientName" data-testid="oms-outbound-recipient-name-input"
          /></el-form-item>
          <el-form-item label="国家/州/城市">
            <el-input
              v-model="form.recipientCountry"
              style="width: 100px"
              data-testid="oms-outbound-recipient-country-input"
            />
            <el-input
              v-model="form.recipientState"
              style="width: 100px; margin-left: 8px"
              data-testid="oms-outbound-recipient-state-input"
            />
            <el-input
              v-model="form.recipientCity"
              style="width: 140px; margin-left: 8px"
              data-testid="oms-outbound-recipient-city-input"
            />
          </el-form-item>
          <el-form-item label="地址"
            ><el-input
              v-model="form.recipientAddress"
              data-testid="oms-outbound-recipient-address-input"
          /></el-form-item>
          <el-form-item label="邮编"
            ><el-input v-model="form.recipientZip" data-testid="oms-outbound-recipient-zip-input"
          /></el-form-item>
          <el-form-item label="地址类型">
            <el-select v-model="form.addressType" data-testid="oms-outbound-address-type-select">
              <el-option label="住宅" value="RESIDENTIAL" />
              <el-option label="商业" value="COMMERCIAL" />
            </el-select>
            <span class="note">区分商住附加费的计费依据（TC-WP08-024）</span>
          </el-form-item>
          <el-form-item label="产品明细">
            <div class="lines-editor">
              <div v-for="(line, idx) in formLines" :key="idx" class="line-block">
                <div class="line-row">
                  <el-select
                    v-model="line.sku"
                    placeholder="只列有可用库存的 SKU"
                    :data-testid="`oms-outbound-line-product-select-${idx}`"
                  >
                    <el-option
                      v-for="r in productOptions"
                      :key="r.sku"
                      :label="`${r.sku}（可用 ${r.availableQty}）`"
                      :value="r.sku"
                      :disabled="isSkuTaken(r.sku, idx)"
                    />
                  </el-select>
                  <el-input-number
                    v-model="line.qty"
                    :min="1"
                    :data-testid="`oms-outbound-line-qty-input-${idx}`"
                  />
                  <span v-if="lineProduct(line)" class="note"
                    >可用库存 {{ lineProduct(line)?.availableQty }}</span
                  >
                  <el-button
                    size="small"
                    :disabled="formLines.length <= 1"
                    :data-testid="`oms-outbound-line-remove-${idx}`"
                    @click="removeLine(idx)"
                    >删除行</el-button
                  >
                </div>
                <el-alert
                  v-if="lineProduct(line) && line.qty > (lineProduct(line)?.availableQty ?? 0)"
                  type="warning"
                  :closable="false"
                  :title="`第 ${idx + 1} 行数量 ${line.qty} 超过可用库存 ${lineProduct(line)?.availableQty}：提交时将双值明示并须确认截断（不静默截断）`"
                />
                <p
                  v-if="lineErrors[idx]"
                  class="line-error"
                  :data-testid="`oms-outbound-line-error-${idx}`"
                >
                  {{ lineErrors[idx] }}
                </p>
              </div>
              <el-button size="small" data-testid="oms-outbound-line-add" @click="addLine"
                >+ 添加一行</el-button
              >
              <span class="note">同一产品只能出现一行（重复请合并数量）；最多 100 行</span>
            </div>
          </el-form-item>
          <el-form-item label="费用试算">
            <div class="trial">
              <p v-for="l in draftTrial.trial?.lines ?? []" :key="l.label" class="trial-line">
                {{ l.label }}：{{ formatMoney(l.amount) }}
              </p>
              <p v-for="l in draftTrial.operationLines" :key="l.label" class="trial-line">
                {{ l.label }}：{{ formatMoney(l.amount) }}
              </p>
              <p class="trial-line total">试算总计：{{ formatMoney(draftTrial.total) }} USD</p>
              <el-alert
                v-if="draftTrial.trial?.warning"
                type="warning"
                :closable="false"
                :title="draftTrial.trial.warning"
              />
              <p v-if="realMode" class="note" data-testid="oms-outbound-trial-real-note">
                本地试算（未接通服务端试算），仅供参考、不代表实扣；不含包材行（包材费本版不计费，F2
                定案）
              </p>
              <p v-else class="note">本地试算；不含包材行（包材费本版不计费，F2 定案）</p>
            </div>
          </el-form-item>
        </el-form>
        <template #footer>
          <el-button
            data-testid="oms-outbound-dialog-cancel"
            @click="requestCloseOutboundCreate(() => (dialogVisible = false))"
            >取消</el-button
          >
          <el-button
            type="primary"
            data-testid="oms-outbound-dialog-confirm"
            :disabled="noUsableChannel || outboundCreateSaving"
            :loading="outboundCreateSaving"
            @click="submitCreate"
            >创建（待提交）</el-button
          >
        </template>
      </el-dialog>
    </template>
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
.tabs {
  margin-top: 12px;
}
.submit-error {
  margin-top: 12px;
}
.detail {
  margin-top: 8px;
}
.timeline {
  display: flex;
  gap: 8px;
  align-items: center;
  margin: 10px 0 16px;
}
.tl-step {
  padding: 4px 12px;
  border: 1px solid var(--el-border-color);
  border-radius: 12px;
  color: var(--fs-text-secondary);
  font-size: 13px;
}
.tl-step.done {
  color: var(--el-color-primary);
  border-color: var(--el-color-primary);
  font-weight: 600;
}
.tl-step.warn {
  color: var(--el-color-danger);
  border-color: var(--el-color-danger);
}
.tl-arrow {
  color: var(--fs-text-secondary);
}
.desc {
  margin-bottom: 12px;
}
.tbl {
  margin-top: 12px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-left: 8px;
}
.trial-line {
  margin: 2px 0;
}
.trial-line.total {
  font-weight: 600;
}
.lines-editor {
  width: 100%;
}
.line-block {
  margin-bottom: 8px;
}
.line-row {
  display: flex;
  gap: 8px;
  align-items: center;
}
.line-error {
  color: var(--el-color-danger);
  font-size: 13px;
  margin: 4px 0 0;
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

/* OMS 客户自助：费用/余额数字等宽、时间线与状态呈现 */
.tl-step{font-weight:600;color:var(--fs-navy-900)}
.tl-arrow{color:var(--fs-navy-300)}
.anomaly-text{color:var(--fs-exception);font-weight:700}
.secret{font-variant-numeric:tabular-nums;word-break:break-all}
.codes{font-variant-numeric:tabular-nums}
.full-width{width:100%}
</style>
