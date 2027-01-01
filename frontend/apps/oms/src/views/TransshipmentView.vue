<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  createOmsTransshipmentOrder,
  createTransshipmentLocal,
  formatDateTimeInTimeZone,
  getApiClient,
  getOmsTransshipmentOrderDetail,
  isRealApiMode,
  listOmsBusinessWarehouses,
  listOmsTransshipmentOrders,
  listSelectableProducts,
  MOCK_PRODUCTS,
  MOCK_TRANSSHIPMENT_ORDERS,
  transshipmentBoxProgress,
  transshipmentOrderFromDto,
  transshipmentViewToRecord,
  type OmsBusinessWarehouseDto,
  type SelectableProductDto,
  type TransshipmentOrderRecord,
  createDirtyTracker,
  pageErrorText,
} from '@fleex/shared'
import { useDirtyDialogClose, useDirtyLeaveGuard, useRequestSeq } from '@fleex/ui-shell'
import { confirmBox } from '../confirm'
import { session, sessionContext } from '../session'
import { useMenuGate } from '../menu-gate'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadOrdersSeq = useRequestSeq()
const openDetailSeq = useRequestSeq()

/**
 * 转运单（OMS 客户视图；转运页面接线包 2026-12-08，契约 OMS v1.0.8，
 * 后端 backend/README §30.3）：列表（客户范围由账号归属在服务端定，status 筛选）
 * + 详情（行/逐箱/计费留痕 feeTraceNote/全程留痕 traces，含 SHIP_BLOCKED 拦截）
 * + 建单（多行明细：产品 + 逐箱重量数组，数组长度即箱数）。
 * 建单守卫口径：目的地 FBA 须先有附件、无附件 400；destinationType 缺失 400
 * 明示——两者的后端文案经 ApiError 原文落弹窗错误区，不在前端预拦截改写；
 * 子账号建单另有 D0004 服务端角色断言（无「转运管理/转运单」节点 403），
 * 前端建单入口门同口径收起：real 模式读会话装配菜单集（后端 /auth/menus
 * 下发、与壳层同源），mock 模式按 /me 权限集 + 本地对应表判定（详见
 * canCreate 注记；呈现层收口，授权边界仍在服务端）。
 * 转运全程不生成费用单，计费基数只经详情 feeTraceNote 呈现（规格 §5.5）。
 * mock 模式由 shared 种子 + 与服务层逐条对齐的本地规则函数供数。
 */
const realMode = isRealApiMode()
const apiContext = computed(() => sessionContext())
const account = computed(() => session.result?.profile.account ?? '')
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const warehouseTz =
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone || 'UTC'
const fmtTime = (iso: string) => (iso ? formatDateTimeInTimeZone(iso, warehouseTz) : '—')

/**
 * 建单入口门（呈现层收口，授权边界仍在服务端 D0004 断言）：判定口径抽共用
 * useMenuGate（menu-gate.ts，D-48-01 修复时与出库/入库/认领页同源收口；
 * real 读装配菜单集、mock 按权限集 + 本地对应表，语义与抽取前逐字不变）。
 */
const canCreate = useMenuGate('oms.transshipment')

// ---------------------------------------------------------------------------
// 呈现口径（枚举原文经标签映射，未登记值回落原文）
// ---------------------------------------------------------------------------

const ORDER_STATUS_LABELS: Record<string, string> = {
  DRAFT: '草稿',
  PENDING_RECEIPT: '待收货',
  PARTIALLY_RECEIVED: '部分收货',
  RECEIVED: '已收齐',
  PARTIALLY_SHIPPED: '部分转运',
  SHIPPED: '已转运',
}
const LINE_STATUS_LABELS: Record<string, string> = {
  PENDING_RECEIPT: '待收货',
  RECEIVING: '收货中',
  RECEIVED: '已收齐',
  SHIPPED: '已出库',
}
const TRACE_ACTION_LABELS: Record<string, string> = {
  CREATE: '建单',
  RECEIVE: '收货',
  SHIP_LINE: '出库',
  SHIP_BLOCKED: '出库拦截',
}
const STATUS_OPTIONS = [
  'PENDING_RECEIPT',
  'PARTIALLY_RECEIVED',
  'RECEIVED',
  'PARTIALLY_SHIPPED',
  'SHIPPED',
]

// ---------------------------------------------------------------------------
// 列表（real：端点拉取；mock：本地种子按客户 + 状态过滤）
// ---------------------------------------------------------------------------

const mockOrders = ref<TransshipmentOrderRecord[]>(
  MOCK_TRANSSHIPMENT_ORDERS.map((o) => ({
    ...o,
    lines: o.lines.map((l) => ({ ...l, boxes: l.boxes.map((b) => ({ ...b })) })),
    traces: o.traces.map((t) => ({ ...t })),
  })),
)
const realOrders = ref<TransshipmentOrderRecord[]>([])
const statusFilter = ref('')
const pageError = ref('')

const orders = computed(() =>
  realMode
    ? realOrders.value
    : mockOrders.value.filter(
        (o) =>
          o.customerCode === customerCode.value &&
          (statusFilter.value === '' || o.status === statusFilter.value),
      ),
)

async function loadOrders() {
  const isCurrentLoadOrders = loadOrdersSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!account.value) return
  try {
    const dtos = await listOmsTransshipmentOrders(
      getApiClient(),
      account.value,
      statusFilter.value || undefined,
    )
    if (!isCurrentLoadOrders()) return
    realOrders.value = dtos.map((dto) =>
      transshipmentOrderFromDto(dto, {
        customerCode: customerCode.value,
        warehouseCode: session.currentWarehouseCode,
      }),
    )
    pageError.value = ''
  } catch (error) {
    if (!isCurrentLoadOrders()) return
    const text = pageErrorText(error)
    pageError.value = `转运单列表加载失败：${text}`
  }
}

onMounted(() => {
  if (realMode) void loadOrders()
})

function onFilterChange() {
  if (realMode) void loadOrders()
}

// ---------------------------------------------------------------------------
// 详情抽屉（单头 + 行/逐箱 + 计费留痕 + 全程留痕）
// ---------------------------------------------------------------------------

const detailDrawer = reactive({ visible: false })
const detailOrder = ref<TransshipmentOrderRecord | null>(null)
const detailError = ref('')
const detailProgress = computed(() =>
  detailOrder.value ? transshipmentBoxProgress(detailOrder.value) : { received: 0, total: 0 },
)
const detailBoxes = computed(() =>
  (detailOrder.value?.lines ?? []).flatMap((line) =>
    line.boxes.map((box) => ({ sku: line.sku, ...box })),
  ),
)

async function openDetail(row: TransshipmentOrderRecord) {
  const isCurrentOpenDetail = openDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  detailError.value = ''
  detailOrder.value = null
  detailDrawer.visible = true
  if (realMode) {
    try {
      const view = await getOmsTransshipmentOrderDetail(getApiClient(), account.value, row.id)
      detailOrder.value = transshipmentViewToRecord(view, {
        customerCode: customerCode.value,
        warehouseCode: session.currentWarehouseCode,
      })
    } catch (error) {
      if (!isCurrentOpenDetail()) return
      const text = pageErrorText(error)
      detailError.value = `转运单详情加载失败：${text}`
    }
    return
  }
  if (!isCurrentOpenDetail()) return
  detailOrder.value = mockOrders.value.find((o) => o.id === row.id) ?? row
}

// ---------------------------------------------------------------------------
// 建单（多行明细；守卫文案原文落弹窗错误区）
// ---------------------------------------------------------------------------

interface CreateLineForm {
  productId: number | undefined
  weightsText: string
}

const createDialog = reactive({
  visible: false,
  warehouseCode: '',
  destinationType: '',
  attachmentCount: 0,
  lines: [] as CreateLineForm[],
  error: '',
})
// 深挖二十四轮：建单弹窗脏守卫——快照排除 visible/error/选项源并归一
// （destinationType 空串、attachmentCount 缺省 0、productId 缺省 null、
// weightsText 原文），tracker 初值 null、openCreate 重置后 markClean
const createDialogDirtyTracker = createDirtyTracker<unknown>(null)
function createSnapshot() {
  return {
    warehouseCode: createDialog.warehouseCode,
    destinationType: createDialog.destinationType || '',
    attachmentCount: createDialog.attachmentCount ?? 0,
    lines: createDialog.lines.map((line) => ({
      productId: line.productId ?? null,
      weightsText: line.weightsText,
    })),
  }
}
const isCreateDirty = () => createDialogDirtyTracker.isDirty(createSnapshot())
useDirtyLeaveGuard(
  () => createDialog.visible && isCreateDirty(),
  'oms-transshipment-create-dirty-leave-dialog',
)
// 关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定；保存成功程序化关窗不走此路
const {
  beforeClose: createBeforeClose,
  saving: createSaving,
  runSaving: runCreateSaving,
  requestClose: requestCloseCreate,
} = useDirtyDialogClose(isCreateDirty, 'oms-transshipment-create-dirty-close-dialog')
// 切仓确认取消时 model-value 未变、el-select 标签已被点选清掉：bump key 强制回滚呈现
const warehouseSelectKey = ref(0)

const realProducts = ref<SelectableProductDto[]>([])
const mockProductOptions = computed(() =>
  MOCK_PRODUCTS.filter((p) => p.customerCode === customerCode.value && p.status === '已审核').map(
    (p) => ({ productId: Number(p.id.replace(/\D/g, '')) || 0, sku: p.sku }),
  ),
)
const productOptions = computed<{ productId: number; sku: string }[]>(() =>
  realMode
    ? realProducts.value.map((p) => ({ productId: p.productId, sku: p.sku }))
    : mockProductOptions.value,
)

/**
 * 建单仓库选择器（主数据簇接线包 2026-12-09）：real 模式选项源切至仓库业务
 * 端点 GET /api/oms/warehouses/business——只回启用仓，停用仓不进下拉（选择面
 * 明示不可选）；提交以所选仓的数值 ID 寻址（不再用构建期固定仓）。仓在
 * 加载后被停用的竞态由后端 WAREHOUSE_DISABLED 守卫兜底，原文经弹窗错误区
 * 呈现。mock 模式选项 = 会话可用仓（种子仓均为启用态，同语义）。
 */
const businessWarehouses = ref<OmsBusinessWarehouseDto[]>([])
const warehouseOptions = computed<{ code: string; name: string }[]>(() =>
  realMode
    ? businessWarehouses.value.map((w) => ({ code: w.code, name: w.name }))
    : (session.result?.warehouses ?? []).map((w) => ({ code: w.code, name: w.name })),
)

function selectedWarehouseId(): number | undefined {
  return businessWarehouses.value.find((w) => w.code === createDialog.warehouseCode)?.id
}

// 产品加载序号：切仓连点/慢响应时过期响应不覆盖当前仓选项与错误区
let productLoadSeq = 0
async function loadRealProductsForSelectedWarehouse() {
  const seq = ++productLoadSeq
  const warehouseCode = createDialog.warehouseCode
  const { customerId } = apiContext.value
  const warehouseId = selectedWarehouseId()
  if (customerId === undefined || warehouseId === undefined) {
    createDialog.error = '会话上下文缺失：会话装配无 customerId 或未选业务仓，无法加载可选产品'
    return
  }
  try {
    const products = await listSelectableProducts(getApiClient(), customerId, warehouseId)
    if (seq !== productLoadSeq || createDialog.warehouseCode !== warehouseCode) return
    realProducts.value = products
  } catch (error) {
    if (seq !== productLoadSeq || createDialog.warehouseCode !== warehouseCode) return
    const text = pageErrorText(error)
    createDialog.error = `可选产品加载失败：${text}`
  }
}

/**
 * 切仓（深挖二十四轮）：仓选择手工赋值——已有行选了产品时先确认，
 * 取消不赋值即回滚旧仓且不重载；确认清各行 productId（逐箱重量保留）
 * 后切仓重载产品。无已选产品直接切。
 */
async function onCreateWarehouseChange(nextCode: string) {
  if (nextCode === createDialog.warehouseCode) return
  if (createDialog.lines.some((line) => line.productId !== undefined && line.productId !== null)) {
    try {
      await confirmBox('切换仓库将清空已选产品（逐箱重量保留），继续？', '未保存修改', {
        type: 'warning',
        testId: 'oms-transshipment-create-warehouse-switch-dialog',
      })
    } catch {
      warehouseSelectKey.value += 1
      return
    }
    for (const line of createDialog.lines) line.productId = undefined
  }
  createDialog.warehouseCode = nextCode
  if (realMode) await loadRealProductsForSelectedWarehouse()
}

async function openCreate() {
  createDialog.warehouseCode = session.currentWarehouseCode
  createDialog.destinationType = ''
  createDialog.attachmentCount = 0
  createDialog.lines = [{ productId: undefined, weightsText: '' }]
  createDialog.error = ''
  createDialog.visible = true
  createDialogDirtyTracker.markClean(createSnapshot())
  if (realMode) {
    try {
      businessWarehouses.value = await listOmsBusinessWarehouses(getApiClient())
    } catch (error) {
      const text = pageErrorText(error)
      createDialog.error = `业务仓库加载失败：${text}`
      return
    }
    if (!businessWarehouses.value.some((w) => w.code === createDialog.warehouseCode)) {
      // 异步回落改仓：用户已编辑不覆盖其输入；未编辑才改写并重设基线
      if (!isCreateDirty()) {
        createDialog.warehouseCode = businessWarehouses.value[0]?.code ?? ''
        createDialogDirtyTracker.markClean(createSnapshot())
      }
    }
    await loadRealProductsForSelectedWarehouse()
  }
}

function addLine() {
  createDialog.lines.push({ productId: undefined, weightsText: '' })
}

function removeLine(index: number) {
  createDialog.lines.splice(index, 1)
}

/**
 * 逐箱重量解析（深挖二十八轮）：非法 token（非数字/非正数）逐项收集
 * 报错拦截，不静默丢弃——丢一箱即少收一箱。空 token（分隔符残留）忽略。
 */
function parseWeights(text: string): { weights: number[]; invalid: string[] } {
  const weights: number[] = []
  const invalid: string[] = []
  for (const part of text.split(/[，,\s]+/)) {
    if (part === '') continue
    const n = Number(part)
    if (Number.isFinite(n) && n > 0) weights.push(n)
    else invalid.push(part)
  }
  return { weights, invalid }
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitCreate() {
  await runCreateSaving(async () => {
    await submitCreateInner()
  })
}
async function submitCreateInner() {
  createDialog.error = ''
  // 行级编辑校验（目的地/附件两守卫不在此预拦截，交后端/本地规则原文呈现）
  const lines: { productId: number; sku: string; boxWeightsKg: number[] }[] = []
  for (const [lineIdx, line] of createDialog.lines.entries()) {
    const option = productOptions.value.find((p) => p.productId === line.productId)
    const { weights: boxWeightsKg, invalid } = parseWeights(line.weightsText)
    if (invalid.length > 0) {
      createDialog.error = `第 ${lineIdx + 1} 行逐箱重量含非法值：${invalid.join('、')}（须为大于 0 的数字，单位 kg，请修正后重试）`
      return
    }
    if (!option || boxWeightsKg.length === 0) {
      createDialog.error = '每行须选择产品并填写至少一箱重量（逐箱重量以逗号分隔，单位 kg）'
      return
    }
    lines.push({ productId: option.productId, sku: option.sku, boxWeightsKg })
  }
  if (lines.length === 0) {
    createDialog.error = '转运单至少需要一行'
    return
  }
  if (realMode) {
    const { customerId } = apiContext.value
    const warehouseId = selectedWarehouseId()
    if (customerId === undefined || warehouseId === undefined) {
      createDialog.error =
        '会话上下文缺失：会话装配无 customerId 或所选仓库不在业务下拉内（可能已停用），无法建单'
      return
    }
    try {
      const created = await createOmsTransshipmentOrder(getApiClient(), account.value, {
        customerId,
        warehouseId,
        destinationType: createDialog.destinationType || undefined,
        attachmentCount: createDialog.attachmentCount,
        lines: lines.map((l) => ({ productId: l.productId, boxWeightsKg: l.boxWeightsKg })),
      })
      createDialogDirtyTracker.markClean(createSnapshot())
      createDialog.visible = false
      ElMessage.success(`转运单已创建：${created.docNo}（转运全程不生成费用单）`)
      await loadOrders()
    } catch (error) {
      const text = pageErrorText(error)
      createDialog.error = `建单失败：${text}`
    }
    return
  }
  const seq = mockOrders.value.length + 1
  const res = createTransshipmentLocal(
    {
      customerId: apiContext.value.customerId ?? 0,
      customerCode: customerCode.value,
      warehouseId: apiContext.value.warehouseId ?? 0,
      warehouseCode: createDialog.warehouseCode,
      destinationType: createDialog.destinationType || null,
      attachmentCount: createDialog.attachmentCount,
      lines,
    },
    {
      id: Date.now(),
      code: `TOO261208${String(seq).padStart(4, '0')}`,
      operator: account.value,
      atIso: new Date().toISOString(),
      firstLineId: Date.now(),
    },
  )
  if (!res.ok || !res.order) {
    createDialog.error = `建单失败：${pageErrorText({ code: 'VALIDATION_FAILED', message: res.message })}`
    return
  }
  mockOrders.value.unshift(res.order)
  createDialogDirtyTracker.markClean(createSnapshot())
  createDialog.visible = false
  ElMessage.success(`转运单已创建：${res.order.code}（转运全程不生成费用单）`)
}
</script>

<template>
  <div v-if="!canCreate">
    <h2 class="page-title">转运</h2>
    <el-alert
      type="warning"
      show-icon
      :closable="false"
      data-testid="oms-transshipment-forbidden"
      title="当前账号角色无「转运单」权限：本页不可见（菜单未装配，直链同样收口，D0019 B16③）。"
    />
  </div>
  <div v-else>
    <h2 class="page-title">转运</h2>
    <p class="note">
      转运单由本页建单、仓库逐箱收货后按行出库关单；未收齐禁止出库关单（拦截留痕在详情可见）。转运全程不生成费用单，计费基数经详情「计费留痕」呈现。
    </p>
    <el-form inline class="filter-form">
      <el-form-item label="状态">
        <el-select
          v-model="statusFilter"
          data-testid="oms-transshipment-status-filter"
          placeholder="全部状态"
          clearable
          style="width: 150px"
          @change="onFilterChange"
        >
          <el-option
            v-for="s in STATUS_OPTIONS"
            :key="s"
            :label="ORDER_STATUS_LABELS[s]"
            :value="s"
          />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" data-testid="oms-transshipment-create" @click="openCreate"
          >新建转运单</el-button
        >
      </el-form-item>
    </el-form>
    <el-alert
      v-if="pageError"
      type="error"
      :closable="false"
      :title="pageError"
      data-testid="oms-transshipment-error"
      class="load-error"
    />
    <el-table :data="orders" border data-testid="oms-transshipment-table">
      <el-table-column prop="code" label="转运单号" width="160" />
      <el-table-column prop="warehouseCode" label="仓库" width="130" />
      <el-table-column label="目的地" width="100">
        <template #default="{ row }">{{ row.destinationType }}</template>
      </el-table-column>
      <el-table-column prop="attachmentCount" label="附件数" width="80" />
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag
            :type="
              row.status === 'SHIPPED'
                ? 'success'
                : row.status === 'PARTIALLY_RECEIVED' || row.status === 'PARTIALLY_SHIPPED'
                  ? 'warning'
                  : 'info'
            "
          >
            {{ ORDER_STATUS_LABELS[row.status] ?? row.status }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="创建时间" width="170">
        <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="100">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`oms-transshipment-row-detail-${row.code}`"
            @click="openDetail(row)"
            >详情</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="orders.length === 0" description="暂无符合条件的转运单" />

    <!-- 详情抽屉：单头 + 行/逐箱 + 计费留痕 + 全程留痕 -->
    <el-drawer
      v-model="detailDrawer.visible"
      title="转运单详情"
      size="620px"
      data-testid="oms-transshipment-detail-drawer"
    >
      <el-alert
        v-if="detailError"
        type="error"
        :closable="false"
        :title="detailError"
        data-testid="oms-transshipment-detail-error"
        class="dialog-error"
      />
      <template v-if="detailOrder">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="转运单号">{{ detailOrder.code }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            {{ ORDER_STATUS_LABELS[detailOrder.status] ?? detailOrder.status }}
          </el-descriptions-item>
          <el-descriptions-item label="客户">{{ detailOrder.customerCode }}</el-descriptions-item>
          <el-descriptions-item label="仓库">{{ detailOrder.warehouseCode }}</el-descriptions-item>
          <el-descriptions-item label="目的地">{{
            detailOrder.destinationType
          }}</el-descriptions-item>
          <el-descriptions-item label="附件数">{{
            detailOrder.attachmentCount
          }}</el-descriptions-item>
          <el-descriptions-item label="收箱进度">
            {{ detailProgress.received }} / {{ detailProgress.total }} 箱
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">
            {{ fmtTime(detailOrder.createdAtIso) }}
          </el-descriptions-item>
        </el-descriptions>
        <h3 class="section-title">明细行（计费留痕随行呈现）</h3>
        <el-table
          :data="detailOrder.lines"
          border
          data-testid="oms-transshipment-detail-lines-table"
        >
          <el-table-column prop="sku" label="SKU" min-width="140" />
          <el-table-column label="收箱" width="90">
            <template #default="{ row }">{{ row.receivedBoxCount }} / {{ row.boxCount }}</template>
          </el-table-column>
          <el-table-column prop="relabelQty" label="换标件数" width="90" />
          <el-table-column label="行状态" width="90">
            <template #default="{ row }">
              {{ LINE_STATUS_LABELS[row.status] ?? row.status }}
            </template>
          </el-table-column>
          <el-table-column label="计费留痕" min-width="200">
            <template #default="{ row }">{{ row.feeTraceNote ?? '—' }}</template>
          </el-table-column>
        </el-table>
        <h3 class="section-title">逐箱明细</h3>
        <el-table :data="detailBoxes" border data-testid="oms-transshipment-detail-boxes-table">
          <el-table-column prop="sku" label="所属行 SKU" min-width="140" />
          <el-table-column prop="boxNo" label="箱号" width="70" />
          <el-table-column label="重量(kg)" width="100">
            <template #default="{ row }">{{ row.weightKg ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="已收" width="80">
            <template #default="{ row }">{{ row.received ? '是' : '否' }}</template>
          </el-table-column>
          <el-table-column label="已出库" width="80">
            <template #default="{ row }">{{ row.shipped ? '是' : '否' }}</template>
          </el-table-column>
        </el-table>
        <h3 class="section-title">全程留痕（含出库拦截 SHIP_BLOCKED）</h3>
        <el-table
          :data="detailOrder.traces"
          border
          data-testid="oms-transshipment-detail-traces-table"
        >
          <el-table-column label="动作" width="110">
            <template #default="{ row }">
              <el-tag v-if="row.action === 'SHIP_BLOCKED'" type="danger">出库拦截</el-tag>
              <span v-else>{{ TRACE_ACTION_LABELS[row.action] ?? row.action }}</span>
            </template>
          </el-table-column>
          <el-table-column label="状态迁移" width="190">
            <template #default="{ row }">
              {{ row.fromStatus ?? '—' }} → {{ row.toStatus ?? '—' }}
            </template>
          </el-table-column>
          <el-table-column label="备注" min-width="200">
            <template #default="{ row }">{{ row.remark ?? '—' }}</template>
          </el-table-column>
          <el-table-column prop="createdBy" label="操作人" width="110" />
          <el-table-column label="时间" width="170">
            <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
          </el-table-column>
        </el-table>
      </template>
    </el-drawer>

    <!-- 建单弹窗（多行明细：产品 + 逐箱重量） -->
    <el-dialog
      v-model="createDialog.visible"
      title="新建转运单"
      width="640px"
      data-testid="oms-transshipment-create-dialog"
      :before-close="createBeforeClose"
    >
      <el-alert
        v-if="createDialog.error"
        type="error"
        :closable="false"
        :title="createDialog.error"
        data-testid="oms-transshipment-create-error"
        class="dialog-error"
      />
      <el-form label-width="90px">
        <el-form-item label="仓库">
          <el-select
            :key="warehouseSelectKey"
            :model-value="createDialog.warehouseCode"
            data-testid="oms-transshipment-create-warehouse-select"
            style="width: 240px"
            @update:model-value="(code: string) => void onCreateWarehouseChange(code)"
          >
            <el-option
              v-for="w in warehouseOptions"
              :key="w.code"
              :label="`${w.code} ${w.name}`"
              :value="w.code"
            />
          </el-select>
          <div v-if="realMode" class="field-note">
            选项来自仓库业务下拉（仅启用仓）：停用仓不可选；提交时后端另有 WAREHOUSE_DISABLED
            守卫，拦截原文在本弹窗错误区呈现。
          </div>
        </el-form-item>
        <el-form-item label="目的地" required>
          <el-select
            v-model="createDialog.destinationType"
            data-testid="oms-transshipment-create-destination-select"
            placeholder="必选：FBA / OTHER"
            clearable
            style="width: 200px"
          >
            <el-option label="FBA" value="FBA" />
            <el-option label="OTHER 其他" value="OTHER" />
          </el-select>
        </el-form-item>
        <el-form-item label="附件数">
          <el-input-number
            v-model="createDialog.attachmentCount"
            :min="0"
            data-testid="oms-transshipment-create-attachment-input"
          />
          <span class="note inline-note"
            >目的地为 FBA 时须先有附件（装箱单/标签），无附件不可建单</span
          >
        </el-form-item>
        <el-form-item label="明细行" required>
          <div class="line-editor">
            <div v-for="(line, index) in createDialog.lines" :key="index" class="line-row">
              <el-select
                v-model="line.productId"
                :data-testid="`oms-transshipment-create-line-product-${index}`"
                placeholder="选择产品"
                style="width: 220px"
              >
                <el-option
                  v-for="p in productOptions"
                  :key="p.productId"
                  :label="p.sku"
                  :value="p.productId"
                />
              </el-select>
              <el-input
                v-model="line.weightsText"
                :data-testid="`oms-transshipment-create-line-weights-${index}`"
                placeholder="逐箱重量(kg)，逗号分隔，如 1.814, 27.216"
                style="width: 260px"
              />
              <el-button
                :data-testid="`oms-transshipment-create-line-remove-${index}`"
                :disabled="createDialog.lines.length <= 1"
                @click="removeLine(index)"
                >删除行</el-button
              >
            </div>
            <el-button data-testid="oms-transshipment-create-line-add" @click="addLine"
              >添加一行</el-button
            >
            <p class="note">每行箱数 = 所填逐箱重量个数；转运不占用库存，产品须属本客户。</p>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="oms-transshipment-create-cancel"
          @click="requestCloseCreate(() => (createDialog.visible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-transshipment-create-confirm"
          :loading="createSaving"
          :disabled="createSaving"
          @click="submitCreate"
          >创建转运单</el-button
        >
      </template>
    </el-dialog>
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
.field-note {
  color: var(--fs-text-secondary);
  font-size: 12px;
  margin-top: 4px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin: 0 0 12px;
}
.inline-note {
  margin: 0 0 0 10px;
}
.filter-form {
  margin-bottom: 4px;
}
.load-error {
  margin-bottom: 12px;
}
.dialog-error {
  margin-bottom: 12px;
}
.line-editor {
  width: 100%;
}
.line-row {
  display: flex;
  gap: 8px;
  margin-bottom: 8px;
  align-items: center;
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
