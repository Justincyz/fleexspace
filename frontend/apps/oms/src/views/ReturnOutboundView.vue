<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  ApiError,
  dispositionStateNameOf,
  formatDateTimeInTimeZone,
  getApiClient,
  getOmsReturnOrder,
  getOmsReturnOrderLocal,
  isRealApiMode,
  listOmsBusinessWarehouses,
  listOmsDispositionStates,
  listOmsProducts,
  listOmsReturnLines,
  listOmsReturnOrders,
  MOCK_OMS_RETURN_DISPOSITION_STATES,
  MOCK_OMS_RETURN_ORDERS,
  omsReturnOrderSummaryToRecord,
  omsReturnOrderToRecord,
  pageOmsReturnOrdersLocal,
  requestOmsReturnOutbound,
  requestOmsReturnOutboundLocal,
  type OmsBusinessWarehouseDto,
  type OmsDispositionStateDto,
  type ReturnOrderPageRecord,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadDispositionStatesSeq = useRequestSeq()
const loadBusinessWarehousesSeq = useRequestSeq()
const ensureProductDirectorySeq = useRequestSeq()
const loadListSeq = useRequestSeq()
const openDetailByRowSeq = useRequestSeq()

/**
 * 退货出库（OMS · FBA 退货）：客户对 **FBA 退件单**向仓库发起出库申请
 * （OMS 退货出库页接线包 2026-12-10；退货出库页 real 列表接线小包同日续，
 * 契约 OMS v1.0.20，后端 OmsReturnController / ReturnService /
 * ReturnQueryService）：
 * - 列表 GET /api/oms/return-orders 客户维度服务端分页（后端退件列表补面
 *   包 backend/README §64 新增）：范围由 account 归属客户在服务端定死
 *   （不自报 customerId），筛选（状态/申请状态/仓库/关键词/创建时间窗）
 *   参数与契约逐项对齐、服务端执行，只回单头；§40 登记的 real 列表缺口
 *   自此销项，列表为主面、退件单 ID 直查保留为辅助入口；
 * - 详情 GET /{id} + 明细行 GET /{id}/lines：v1.0.19 定界收口（account
 *   必填下发）——他人单据 404 NOT_FOUND 原文不泄露存在性；行次品处置名称
 *   经处置状态配置集解析（real 回读 GET /api/oms/disposition-states
 *   ?scope=RETURN_LINE、§37 同路；未命中回落代码原文，不臆造名称）；
 * - 申请动作 POST /{id}/request-return-outbound：定界先于守卫（他人单
 *   404、本⼈非 FBA 仍 400）；服务端仅置 returnOutboundRequested 标记、
 *   无状态守卫；非 FBA 回 400 VALIDATION_FAILED「退货出库仅适用于 FBA
 *   退件」原文（TC-WP04-012），页面透传不吞；已申请单呈已申请态、不重复
 *   发起；申请成功后回读列表当前页（状态以服务端回读为准）。
 * - 领星式退货出库单独立建单/费用试算链（收件信息/装箱/试算）在本系统
 *   后端无服务层/REST 实装，本页不臆造：本页的退货出库即上述申请动作，
 *   申请后仓库跟进处理、进度以退件单回读为准（注记明示）。
 * mock 模式同语义保形：本地规则与后端逐项同源（客户定界、同筛选/分页
 * 口径、申请定界先于 FBA 守卫原文、无状态守卫仅置标记）。
 */
const realMode = isRealApiMode()
const apiContext = computed(() => sessionContext())
const account = computed(() => session.result?.profile.account ?? '')
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const warehouseTz =
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone || 'UTC'
const fmtTime = (iso: string) => (iso ? formatDateTimeInTimeZone(iso, warehouseTz) : '—')

function errText(error: unknown): string {
  return pageErrorText(error)
}

// ---------------------------------------------------------------------------
// 呈现口径（状态/类型保留后端枚举名原文，标签未登记值回落原文）
// ---------------------------------------------------------------------------

const TYPE_LABELS: Record<string, string> = {
  BUYER: '买家退件',
  PLATFORM: '平台退件',
  PROVIDER: '服务商退件',
}
const STATUS_LABELS: Record<string, string> = {
  FORECAST: '预报',
  RECEIVED: '已收货',
  COUNTING: '清点中',
  COUNTED: '已清点',
  PROCESSED: '处理完成',
}
const ARRIVAL_LABELS: Record<string, string> = { NOT_ARRIVED: '未到仓', ARRIVED: '已到仓' }
const STATUS_OPTIONS = ['FORECAST', 'RECEIVED', 'COUNTING', 'COUNTED', 'PROCESSED']

// ---------------------------------------------------------------------------
// 处置状态名称解析集（RETURN_LINE 面；real 回读、mock 本地集，§37 同路）
// ---------------------------------------------------------------------------

/** 深挖二十二轮：处置状态集/业务仓库/产品目录失败独立收集并入 list-error，
 * 刷新失败保留旧目录，不吞成空集退化标签 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}
const dispositionStates = ref<OmsDispositionStateDto[]>(
  realMode ? [] : [...MOCK_OMS_RETURN_DISPOSITION_STATES],
)

async function loadDispositionStates() {
  const isCurrentLoadDispositionStates = loadDispositionStatesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    dispositionStates.value = await listOmsDispositionStates(getApiClient(), 'RETURN_LINE')
    if (!isCurrentLoadDispositionStates()) return
    setDirectoryError('dispositionStates', null)
  } catch (error) {
    if (!isCurrentLoadDispositionStates()) return
    setDirectoryError('dispositionStates', `处置状态集目录加载失败：${errText(error)}`)
  }
}

function dispositionText(code: string | null): string {
  if (!code) return '—'
  const name = dispositionStateNameOf(dispositionStates.value, code)
  return name ? `${name}（${code}）` : code
}

// ---------------------------------------------------------------------------
// 筛选与分页（与契约逐项对齐；页码页面 1 起、下发 0 起）
// ---------------------------------------------------------------------------

const filterStatus = ref('')
const filterRequested = ref('')
const filterWarehouseId = ref<number | undefined>(undefined)
const filterWarehouseCode = ref('')
const filterKeyword = ref('')
const filterCreatedRange = ref<[string, string] | null>(null)
const page = ref(1)
const pageSize = ref(20)

/** 业务仓库目录（数值 ID ↔ 代码）：real 仓库筛选参数解析与列表行仓库代码回填 */
const businessWarehouses = ref<OmsBusinessWarehouseDto[]>([])
const warehouseCodeById = computed(
  () => new Map(businessWarehouses.value.map((w) => [w.id, w.code])),
)
/** mock 仓库筛选选项（会话仓库代码集，本地定界同语义） */
const mockWarehouses = computed(() => session.result?.warehouses ?? [])

async function loadBusinessWarehouses() {
  const isCurrentLoadBusinessWarehouses = loadBusinessWarehousesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    businessWarehouses.value = await listOmsBusinessWarehouses(getApiClient())
    if (!isCurrentLoadBusinessWarehouses()) return
    setDirectoryError('businessWarehouses', null)
  } catch (error) {
    if (!isCurrentLoadBusinessWarehouses()) return
    setDirectoryError('businessWarehouses', `业务仓库目录加载失败：${errText(error)}`)
  }
}

/** 产品目录（productId → SKU）：详情明细行 SKU 回填，未命中回落数值 ID */
const skuByProductId = ref(new Map<number, string>())
let productDirectoryLoaded = false
async function ensureProductDirectory() {
  const isCurrentEnsureProductDirectory = ensureProductDirectorySeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (productDirectoryLoaded) return
  const { customerId } = apiContext.value
  if (customerId === undefined) return
  try {
    const products = await listOmsProducts(getApiClient(), customerId)
    if (!isCurrentEnsureProductDirectory()) return
    skuByProductId.value = new Map(products.map((p) => [p.id, p.sku]))
    // 深挖十九轮：成功后才置已加载（此前失败永久缓存空目录、SKU 恒 #id）
    productDirectoryLoaded = true
    setDirectoryError('products', null)
  } catch (error) {
    if (!isCurrentEnsureProductDirectory()) return
    setDirectoryError('products', `产品目录加载失败：${errText(error)}`)
  }
}

function createdWindow(): { createdFrom?: string; createdTo?: string } {
  const range = filterCreatedRange.value
  if (!range) return {}
  return {
    createdFrom: `${range[0]}T00:00:00.000Z`,
    createdTo: `${range[1]}T23:59:59.999Z`,
  }
}

// ---------------------------------------------------------------------------
// 列表（real：服务端分页回读；mock：本地定界规则同语义分页）
// ---------------------------------------------------------------------------

const mockOrders = ref<ReturnOrderPageRecord[]>(
  MOCK_OMS_RETURN_ORDERS.map((o) => ({ ...o, lines: o.lines.map((l) => ({ ...l })) })),
)
const rows = ref<ReturnOrderPageRecord[]>([])
const total = ref(0)
const listError = ref('')
const actionError = ref('')
const actionNote = ref('')

async function loadList() {
  const isCurrentLoadList = loadListSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (realMode) {
    try {
      const pageDto = await listOmsReturnOrders(getApiClient(), account.value, {
        status: filterStatus.value || undefined,
        requested: filterRequested.value === '' ? undefined : filterRequested.value === 'true',
        warehouseId: filterWarehouseId.value,
        keyword: filterKeyword.value || undefined,
        ...createdWindow(),
        page: page.value - 1,
        size: pageSize.value,
      })
      if (!pageDto || !Array.isArray(pageDto.items)) {
        throw new Error('列表回读形状异常：响应缺少 items 数组')
      }
      rows.value = pageDto.items.map((dto) =>
        omsReturnOrderSummaryToRecord(dto, {
          customerCode: customerCode.value,
          warehouseCode: warehouseCodeById.value.get(dto.warehouseId) ?? String(dto.warehouseId),
        }),
      )
      total.value = pageDto.total
      listError.value = ''
    } catch (error) {
      if (!isCurrentLoadList()) return
      listError.value = `列表回读失败：${errText(error)}`
    }
    return
  }
  if (!isCurrentLoadList()) return
  const local = pageOmsReturnOrdersLocal(mockOrders.value, {
    customerCode: customerCode.value,
    status: filterStatus.value || undefined,
    requested: filterRequested.value === '' ? undefined : filterRequested.value === 'true',
    warehouseCode: filterWarehouseCode.value || undefined,
    keyword: filterKeyword.value || undefined,
    ...createdWindow(),
    page: page.value - 1,
    size: pageSize.value,
  })
  rows.value = local.items
  total.value = local.total
  listError.value = ''
}

function onQuery() {
  page.value = 1
  void loadList()
}
function onReset() {
  filterStatus.value = ''
  filterRequested.value = ''
  filterWarehouseId.value = undefined
  filterWarehouseCode.value = ''
  filterKeyword.value = ''
  filterCreatedRange.value = null
  page.value = 1
  void loadList()
}
function onPageChange(next: number) {
  page.value = next
  void loadList()
}
function onSizeChange(next: number) {
  pageSize.value = next
  page.value = 1
  void loadList()
}

// ---------------------------------------------------------------------------
// 详情回读（real：详情 + 明细行 account 下发；mock：本地定界同 404 语义）
// ---------------------------------------------------------------------------

async function fetchDetailRecord(id: number): Promise<ReturnOrderPageRecord> {
  if (realMode) {
    await ensureProductDirectory()
    const client = getApiClient()
    const dto = await getOmsReturnOrder(client, account.value, id)
    const lines = await listOmsReturnLines(client, account.value, id)
    return omsReturnOrderToRecord(dto, lines, {
      customerCode: customerCode.value,
      warehouseCode: warehouseCodeById.value.get(dto.warehouseId) ?? String(dto.warehouseId),
      skuByProductId: skuByProductId.value,
    })
  }
  const found = getOmsReturnOrderLocal(mockOrders.value, customerCode.value, id)
  if (!found) throw new ApiError('NOT_FOUND', `退件单不存在: ${id}`, 404)
  return found
}

// ---------------------------------------------------------------------------
// ID 直查（辅助入口；回读成功开抽屉，失败原文落直查错误区）
// ---------------------------------------------------------------------------

const lookupId = ref('')
const lookupError = ref('')

async function onLookup() {
  lookupError.value = ''
  const id = Number(lookupId.value)
  if (!lookupId.value.trim() || !Number.isInteger(id) || id <= 0) {
    lookupError.value = '直查失败：请输入有效的退件单 ID'
    return
  }
  try {
    const record = await fetchDetailRecord(id)
    openDetail(record)
  } catch (error) {
    lookupError.value = `直查失败：${errText(error)}`
  }
}

// ---------------------------------------------------------------------------
// 详情抽屉（单头 + 明细行处置留痕；申请动作在抽屉内与列表行内同路）
// ---------------------------------------------------------------------------

const detailDrawer = ref(false)
const detailRecord = ref<ReturnOrderPageRecord | null>(null)
const detailError = ref('')

function openDetail(record: ReturnOrderPageRecord) {
  detailRecord.value = record
  detailError.value = ''
  detailDrawer.value = true
}

async function openDetailByRow(row: ReturnOrderPageRecord) {
  const isCurrentOpenDetailByRow = openDetailByRowSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  detailDrawer.value = true
  detailRecord.value = null
  detailError.value = ''
  try {
    detailRecord.value = await fetchDetailRecord(row.id)
    if (!isCurrentOpenDetailByRow()) return
  } catch (error) {
    if (!isCurrentOpenDetailByRow()) return
    detailError.value = `详情回读失败：${errText(error)}`
  }
}

/** 申请成功后同步本地集与抽屉（mock）；real 以列表回读为准（loadList 另行） */
function applyRequested(record: ReturnOrderPageRecord) {
  const idx = mockOrders.value.findIndex((o) => o.id === record.id)
  if (idx >= 0) mockOrders.value[idx] = record
  if (detailRecord.value?.id === record.id) detailRecord.value = record
}

async function onRequestOutbound(record: ReturnOrderPageRecord) {
  actionError.value = ''
  actionNote.value = ''
  if (realMode) {
    try {
      const dto = await requestOmsReturnOutbound(getApiClient(), record.id, account.value)
      if (detailRecord.value?.id === record.id) {
        detailRecord.value = {
          ...detailRecord.value,
          returnOutboundRequested: dto.returnOutboundRequested,
        }
      }
      actionNote.value = `退件单 ${record.docNo} 已申请退货出库`
      await loadList()
    } catch (error) {
      actionError.value = `申请失败：${errText(error)}`
    }
    return
  }
  const result = requestOmsReturnOutboundLocal(mockOrders.value, customerCode.value, record.id)
  if (!result.ok || !result.order) {
    actionError.value = `申请失败：${pageErrorText(result)}`
    return
  }
  applyRequested(result.order)
  actionNote.value = result.message
  void loadList()
}

onMounted(async () => {
  if (realMode) {
    await Promise.all([loadBusinessWarehouses(), loadDispositionStates()])
  }
  void loadList()
})
</script>

<template>
  <div>
    <h2 class="page-title">退货出库</h2>
    <p class="note page-note">
      对 FBA 退件单向仓库发起退货出库申请：申请提交后由仓库跟进处理，进度以退件单状态回读为准； 非
      FBA 退件不适用退货出库。退货出库单的独立建单/费用试算链未纳入本系统现行实现，本页不提供建单。
    </p>

    <div class="filter-row">
      <el-select
        v-model="filterStatus"
        clearable
        placeholder="退件状态"
        class="filter-item"
        data-testid="oms-return-outbound-filter-status"
      >
        <el-option v-for="s in STATUS_OPTIONS" :key="s" :value="s" :label="STATUS_LABELS[s] ?? s" />
      </el-select>
      <el-select
        v-model="filterRequested"
        clearable
        placeholder="申请状态"
        class="filter-item"
        data-testid="oms-return-outbound-filter-requested"
      >
        <el-option value="false" label="未申请" />
        <el-option value="true" label="已申请" />
      </el-select>
      <el-select
        v-if="realMode"
        v-model="filterWarehouseId"
        clearable
        placeholder="仓库"
        class="filter-item"
        data-testid="oms-return-outbound-filter-warehouse"
      >
        <el-option v-for="w in businessWarehouses" :key="w.id" :value="w.id" :label="w.code" />
      </el-select>
      <el-select
        v-else
        v-model="filterWarehouseCode"
        clearable
        placeholder="仓库"
        class="filter-item"
        data-testid="oms-return-outbound-filter-warehouse"
      >
        <el-option v-for="w in mockWarehouses" :key="w.code" :value="w.code" :label="w.code" />
      </el-select>
      <el-input
        v-model="filterKeyword"
        clearable
        placeholder="单号 / 跟踪号"
        class="filter-item keyword"
        data-testid="oms-return-outbound-keyword-input"
        @keyup.enter="onQuery"
      />
      <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
      <div data-testid="oms-return-outbound-filter-created-range">
        <el-date-picker
          v-model="filterCreatedRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          start-placeholder="创建开始"
          end-placeholder="创建结束"
          class="filter-range"
        />
      </div>
      <el-button type="primary" data-testid="oms-return-outbound-query" @click="onQuery">
        查询
      </el-button>
      <el-button data-testid="oms-return-outbound-reset" @click="onReset">重置</el-button>
    </div>

    <el-alert
      v-if="listError || directoryError"
      type="error"
      :closable="false"
      :title="[listError, directoryError].filter(Boolean).join('；')"
      data-testid="oms-return-outbound-list-error"
      class="list-error"
    />

    <el-table :data="rows" border data-testid="oms-return-outbound-table">
      <el-table-column prop="docNo" label="退件单号" width="150" />
      <el-table-column label="类型" width="100">
        <template #default="{ row }">{{ TYPE_LABELS[row.type] ?? row.type }}</template>
      </el-table-column>
      <el-table-column prop="trackingNo" label="跟踪号" min-width="170">
        <template #default="{ row }">{{ row.trackingNo ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="FBA" width="70">
        <template #default="{ row }">{{ row.fba ? '是' : '否' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag :type="row.status === 'PROCESSED' ? 'success' : 'warning'">
            {{ STATUS_LABELS[row.status] ?? row.status }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="到仓" width="90">
        <template #default="{ row }">
          {{ ARRIVAL_LABELS[row.arrivalStatus] ?? row.arrivalStatus }}
        </template>
      </el-table-column>
      <el-table-column label="退货出库申请" width="120">
        <template #default="{ row }">
          <el-tag v-if="row.returnOutboundRequested" type="success">已申请</el-tag>
          <span v-else>未申请</span>
        </template>
      </el-table-column>
      <el-table-column label="仓库" width="130">
        <template #default="{ row }">{{ row.warehouseCode }}</template>
      </el-table-column>
      <el-table-column label="创建时间" width="170">
        <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="190">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`oms-return-outbound-row-detail-${row.docNo}`"
            @click="openDetailByRow(row)"
          >
            详情
          </el-button>
          <el-button
            v-if="!row.returnOutboundRequested"
            size="small"
            type="primary"
            :data-testid="`oms-return-outbound-row-request-${row.docNo}`"
            @click="onRequestOutbound(row)"
          >
            申请退货出库
          </el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="rows.length === 0" description="暂无退件单" />

    <el-pagination
      class="pager"
      :current-page="page"
      :page-size="pageSize"
      :page-sizes="[10, 20, 50]"
      :total="total"
      layout="total, sizes, prev, pager, next"
      data-testid="oms-return-outbound-pagination"
      @current-change="onPageChange"
      @size-change="onSizeChange"
    />

    <el-alert
      v-if="actionError"
      type="error"
      :closable="false"
      :title="actionError"
      data-testid="oms-return-outbound-action-error"
      class="list-error"
    />
    <el-alert
      v-if="actionNote"
      type="success"
      :closable="false"
      :title="actionNote"
      data-testid="oms-return-outbound-action-note"
      class="list-error"
    />

    <!-- ID 直查（辅助入口：列表之外按单号定位单据） -->
    <div class="filter-row lookup-row">
      <el-input
        v-model="lookupId"
        placeholder="退件单 ID 直查"
        class="filter-item"
        data-testid="oms-return-outbound-lookup-input"
        @keyup.enter="onLookup"
      />
      <el-button data-testid="oms-return-outbound-lookup" @click="onLookup">直查</el-button>
    </div>
    <el-alert
      v-if="lookupError"
      type="error"
      :closable="false"
      :title="lookupError"
      data-testid="oms-return-outbound-lookup-error"
      class="list-error"
    />

    <!-- 详情抽屉：单头 + 明细行（含次品处置留痕与名称解析） -->
    <el-drawer
      v-model="detailDrawer"
      title="退件单详情"
      size="640px"
      data-testid="oms-return-outbound-detail-drawer"
    >
      <el-alert
        v-if="detailError || actionError"
        type="error"
        :closable="false"
        :title="detailError || actionError"
        data-testid="oms-return-outbound-detail-error"
        class="dialog-error"
      />
      <template v-if="detailRecord">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="退件单号">{{ detailRecord.docNo }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            {{ STATUS_LABELS[detailRecord.status] ?? detailRecord.status }}
          </el-descriptions-item>
          <el-descriptions-item label="类型">
            {{ TYPE_LABELS[detailRecord.type] ?? detailRecord.type }}
          </el-descriptions-item>
          <el-descriptions-item label="FBA">{{
            detailRecord.fba ? '是' : '否'
          }}</el-descriptions-item>
          <el-descriptions-item label="到仓状态">
            {{ ARRIVAL_LABELS[detailRecord.arrivalStatus] ?? detailRecord.arrivalStatus }}
          </el-descriptions-item>
          <el-descriptions-item label="退货出库申请">
            {{ detailRecord.returnOutboundRequested ? '已申请' : '未申请' }}
          </el-descriptions-item>
          <el-descriptions-item label="仓库">{{ detailRecord.warehouseCode }}</el-descriptions-item>
          <el-descriptions-item label="客户">{{ detailRecord.customerCode }}</el-descriptions-item>
          <el-descriptions-item label="跟踪号">
            {{ detailRecord.trackingNo ?? '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="移除单号">
            {{ detailRecord.removalOrderNo ?? '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">
            {{ fmtTime(detailRecord.createdAtIso) }}
          </el-descriptions-item>
        </el-descriptions>

        <h3 class="section-title">明细行</h3>
        <el-table
          :data="detailRecord.lines"
          border
          data-testid="oms-return-outbound-detail-lines-table"
        >
          <el-table-column prop="sku" label="SKU" min-width="140" />
          <el-table-column prop="forecastQty" label="预报" width="70" />
          <el-table-column prop="countedGoodQty" label="清点正品" width="90" />
          <el-table-column prop="countedDefectiveQty" label="清点次品" width="90" />
          <el-table-column label="正品处置" width="90">
            <template #default="{ row }">{{ row.goodProcessed ? '已处置' : '未处置' }}</template>
          </el-table-column>
          <el-table-column label="次品处置" min-width="190">
            <template #default="{ row }">
              <template v-if="row.defectiveDispositionCode">
                {{ dispositionText(row.defectiveDispositionCode) }}
                <span v-if="row.dispositionDocNo"> · 单号 {{ row.dispositionDocNo }}</span>
                <span v-if="row.dispositionDestination">
                  · 去向 {{ row.dispositionDestination }}</span
                >
              </template>
              <span v-else>{{ row.defectiveProcessed ? '已处置' : '未处置' }}</span>
            </template>
          </el-table-column>
        </el-table>

        <div class="drawer-actions">
          <el-button
            v-if="!detailRecord.returnOutboundRequested"
            type="primary"
            data-testid="oms-return-outbound-detail-request"
            @click="onRequestOutbound(detailRecord)"
          >
            申请退货出库
          </el-button>
          <el-tag v-else type="success">已申请退货出库，仓库跟进处理中</el-tag>
        </div>
        <p class="note">
          申请退货出库仅适用于 FBA 退件；清点与处置由仓库在 WMS 退件面执行，本页跟进状态与处置留痕。
        </p>
      </template>
    </el-drawer>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 8px;
  font-size: 20px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
}
.page-note {
  margin: 0 0 14px;
}
.filter-row {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  margin-bottom: 12px;
}
.filter-item {
  width: 160px;
}
.filter-item.keyword {
  width: 200px;
}
.filter-range {
  max-width: 260px;
}
.lookup-row {
  margin-top: 16px;
}
.list-error {
  margin: 12px 0;
}
.pager {
  margin-top: 12px;
  justify-content: flex-end;
}
.section-title {
  margin: 18px 0 10px;
  font-size: 15px;
}
.dialog-error {
  margin-bottom: 12px;
}
.drawer-actions {
  margin-top: 16px;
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
