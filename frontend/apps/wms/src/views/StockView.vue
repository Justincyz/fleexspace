<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  adjustableRowFromLocationStock,
  adjustInventoryLocal,
  boxFrameFromDto,
  boxInventoryFromDto,
  convertBoxInventoryLocal,
  convertWmsBoxInventory,
  customerCodeDirectory,
  formatDateTimeInTimeZone,
  getApiClient,
  getWmsBoxFrame,
  getWmsStockSummary,
  getWmsStocktakeDetail,
  isRealApiMode,
  listStocktakesLocal,
  listWmsBoxInventory,
  listWmsCustomers,
  listWmsInventoryAdjustments,
  listWmsLocations,
  listWmsLocationStock,
  listWmsProducts,
  listWmsStocktakes,
  listWmsStockTransactions,
  locationCodeDirectory,
  locationStockFromDto,
  cancelStocktakeLocal,
  cancelWmsStocktake,
  MOCK_ADJUSTABLE_ROWS,
  MOCK_BOX_INVENTORY,
  MOCK_INVENTORY_ADJUSTMENTS,
  MOCK_LOCATION_STOCK,
  MOCK_STOCK,
  MOCK_STOCK_FLOWS,
  MOCK_STOCKTAKES,
  productSkuDirectory,
  selectBoxFrameLocal,
  startStocktakeLocal,
  startWmsStocktake,
  stockSummaryFromDto,
  stockSummaryFromStockRecord,
  stocktakeDetailFromDto,
  stocktakeDetailLocal,
  stocktakeSummaryFromDto,
  stockTransactionFromDto,
  submitStocktakeLocal,
  submitWmsInventoryAdjustment,
  submitWmsStocktake,
  wmsBoxInventoryRows,
  type AdjustableInventoryRow,
  type BoxFrameGuideRecord,
  type BoxInventoryRecord,
  type LocationDirectoryEntryDto,
  type LocationStockRecord,
  type ProductDirectoryEntryDto,
  type StockSummaryRecord,
  type StocktakeDetailRecord,
  type StocktakeSummaryRecord,
  type StockTransactionRecord,
  createDirtyTracker,
  pageErrorText,
} from '@fleex/shared'
import { useDirtyLeaveGuard, useRequestSeq } from '@fleex/ui-shell'
import { confirmBox } from '../confirm'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadCustomersSeq = useRequestSeq()
const loadDirectoriesSeq = useRequestSeq()
const queryStockSeq = useRequestSeq()
const queryBoxesSeq = useRequestSeq()
const queryLocationStockSeq = useRequestSeq()
const queryFlowsSeq = useRequestSeq()
const loadAdjustableRowsSeq = useRequestSeq()
const queryAdjustmentsSeq = useRequestSeq()
const loadStocktakeListSeq = useRequestSeq()

/**
 * 库存查询（第 3 波 #22 + 库存分质量对齐 + WP-04 新端点接线包 2026-12-08，
 * 契约 WMS v1.0.11，后端 backend/README §33.2 / §34；目录端点接线包
 * 2026-12-08 升契约 WMS v1.0.12，后端 §35）：
 * - 产品库存：分质量呈现——可出库可用以正品可用（positiveAvailable）为准、
 *   次品单列，全量总量/可用/锁定为全质量汇总并标注口径（O-23-01 裁定）。
 *   real 模式走 GET /api/wms/inventory/stock（客户 × 仓 × 产品汇总查询；
 *   产品改经产品目录 GET /api/wms/products 选择、结果以 SKU 呈现）；
 *   mock 模式由 MOCK_STOCK 按派生口径（stockSummaryFromStockRecord）供数。
 * - 箱库存：GET /api/wms/inventory/boxes（只回尚有箱数行）+ 拆箱转产品
 *   POST /{id}/convert（越界/不存在原文落错误区）；选箱引导
 *   GET /api/wms/transshipment/box-frame 三态呈现（整箱/散件/无库存，
 *   每态带下一步路径，不留空框无路，TC-WP04-016/017）。产品维度同走
 *   产品目录选择，箱行 SKU / 库位与引导散件库位经目录回填代码。
 * - 库位库存 / 库存流水：real 模式接列表端点 GET /api/wms/inventory/
 *   location-stock 与 /transactions（§35.4 口径，两处 real-notice 缺口
 *   提示退役），行上产品 / 库位 / 库区经目录回填；mock 模式演示数据不变。
 * - 库存调整（waveCode 销项 + 库存调整/盘点详情接线包 2026-12-08，契约
 *   WMS v1.0.13，后端 §36）：POST /api/wms/inventory/adjustments 即时
 *   生效、流水留痕；三守卫（调整量不可为 0 / 无流水幽灵行 / 负调整击穿
 *   可用）与行不存在的后端原文落错误区；调整记录走 GET 同路径（流水
 *   ADJUST 子集）。调整行选择 real 由库位库存列表供行、mock 由样例行
 *   供行（本地规则与服务层逐条同源，含幽灵行样例）。
 * - 盘点单：GET /api/wms/inventory/stocktakes/{id} 详情（单头 + 行级
 *   账面 / 实盘 / 差异留痕）；不存在 / 跨租户 404 原文呈现，mock 以样例
 *   单本地查询同文案运行。盘点单列表（StockView real 列表接线小包
 *   2026-12-09，契约 WMS v1.0.19，后端 §59）：GET /api/wms/inventory/
 *   stocktakes 仓库维度服务端分页 + 状态 / 范围 / 客户 / 创建时间窗四件
 *   筛选（时间窗按日下发 [当日 00:00:00Z, 当日 23:59:59.999Z] 双闭，
 *   与 OMS 入库列表同口径），行「查看」进既有详情面；mock 由
 *   listStocktakesLocal 本地规则同语义供数（仓库维度 / 筛选 / 时间窗 /
 *   id 降序分页逐项同源）。
 * - 盘点发起 / 提交 / 取消（盘点链前端接线包 2026-12-09，契约 WMS
 *   v1.0.17，后端 InventoryService）：POST /api/wms/inventory/stocktakes
 *   发起（按产品 / 按库位，范围行即时冻结、账面快照落行）；POST
 *   /{id}/submit 提交（全行实盘必填，差异即时落账——提交即落账、无独立
 *   审核 / 过账环节；D0002 盘亏超可用量回后端原文「盘亏超过可用库存
 *   （部分被锁定占用），请先处理锁定单据」落错误区，不本地推演）；
 *   POST /{id}/cancel 取消（解冻不落账）。非进行中提交 / 取消回 409
 *   原文。mock 由 startStocktakeLocal / submitStocktakeLocal /
 *   cancelStocktakeLocal 本地规则同文案运行（守卫与服务层逐条同源）。
 */
const realMode = isRealApiMode()
const activeTab = ref('products')
const warehouseTz = computed(
  () =>
    session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone ??
    'UTC',
)

/**
 * 当前仓数字 ID（仓库上下文统一包，§48 换标页同口径推广）：会话装配下发的
 * WarehouseOption.id 为真源，装配缺失时回落会话上下文（既有壳层口径），
 * 皆无则 undefined（real 落既有「会话上下文缺失」错误区、不回落本地表）；
 * 壳层切仓即以新仓 ID 重载产品/库位目录与已懒加载的调整行/盘点列表。
 * mock 语义不变。
 */
const currentWarehouseId = computed<number | undefined>(() => sessionContext().warehouseId)

function warehouseIdOrError(setError: (text: string) => void): number | null {
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    setError('会话上下文缺失：会话装配无当前仓 warehouseId（请重新登录），无法加载库存数据')
    return null
  }
  return warehouseId
}

function errorText(error: unknown): string {
  return pageErrorText(error)
}

// ---------------------------------------------------------------------------
// 产品库存（分质量呈现）
// ---------------------------------------------------------------------------

const mockSummaries = computed<StockSummaryRecord[]>(() =>
  MOCK_STOCK.filter((s) => s.warehouseCode === session.currentWarehouseCode).map(
    stockSummaryFromStockRecord,
  ),
)
const realSummaries = ref<StockSummaryRecord[]>([])
const summaries = computed(() => (realMode ? realSummaries.value : mockSummaries.value))

interface CustomerOption {
  id: number
  code: string
  name: string
}
const customerOptions = ref<CustomerOption[]>([])
const stockQuery = reactive({
  customerId: undefined as number | undefined,
  productId: undefined as number | undefined,
})
const stockError = ref('')
/** 深挖二十二轮：辅助目录（客户/产品/库位/调整行）失败独立收集落页级错误区，
 * 不吞成空目录；刷新失败保留旧目录，主查询清错不带走目录错误 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}

/** real 模式产品 / 库位目录（各 tab 产品选择、SKU / 库位代码回填共用） */
const productEntries = ref<ProductDirectoryEntryDto[]>([])
const locationEntries = ref<LocationDirectoryEntryDto[]>([])
const skuDirectory = computed(() => productSkuDirectory(productEntries.value))
const locationDirectory = computed(() => locationCodeDirectory(locationEntries.value))
const locationById = computed(() => new Map(locationEntries.value.map((e) => [e.id, e] as const)))
const customerDirectory = computed(
  () => new Map(customerOptions.value.map((c) => [c.id, c.code] as const)),
)

async function loadCustomers() {
  const isCurrentLoadCustomers = loadCustomersSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    const customers = await listWmsCustomers(getApiClient())
    if (!isCurrentLoadCustomers()) return
    customerOptions.value = customers.map((c) => ({ id: c.id, code: c.code, name: c.name }))
    setDirectoryError('customers', null)
    if (stockQuery.customerId === undefined) {
      stockQuery.customerId = customerOptions.value[0]?.id
    }
    if (boxQuery.customerId === undefined) {
      boxQuery.customerId = customerOptions.value[0]?.id
    }
  } catch (error) {
    if (!isCurrentLoadCustomers()) return
    setDirectoryError('customers', `客户目录加载失败：${errorText(error)}`)
  }
}

async function loadDirectories() {
  const isCurrentLoadDirectories = loadDirectoriesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) return
  const client = getApiClient()
  const [products, locations] = await Promise.all([
    listWmsProducts(client, warehouseId).catch((error: unknown) => {
      setDirectoryError('products', `产品目录加载失败：${errorText(error)}`)
      return null
    }),
    listWmsLocations(client, warehouseId).catch((error: unknown) => {
      setDirectoryError('locations', `库位目录加载失败：${errorText(error)}`)
      return null
    }),
  ])
  if (!isCurrentLoadDirectories()) return
  if (products) {
    productEntries.value = products
    setDirectoryError('products', null)
  }
  if (locations) {
    locationEntries.value = locations
    setDirectoryError('locations', null)
  }
}

async function queryStock() {
  const isCurrentQueryStock = queryStockSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = warehouseIdOrError((t) => (stockError.value = t))
  if (warehouseId === null) return
  if (stockQuery.customerId === undefined || stockQuery.productId === undefined) {
    stockError.value = '请选择客户与产品后查询'
    return
  }
  try {
    const dto = await getWmsStockSummary(getApiClient(), {
      customerId: stockQuery.customerId,
      warehouseId,
      productId: stockQuery.productId,
    })
    if (!isCurrentQueryStock()) return
    const customer = customerOptions.value.find((c) => c.id === stockQuery.customerId)
    realSummaries.value = [
      stockSummaryFromDto(dto, {
        customerCode: customer?.code ?? String(stockQuery.customerId),
        sku: skuDirectory.value.get(stockQuery.productId) ?? String(stockQuery.productId),
        warehouseCode: session.currentWarehouseCode,
      }),
    ]
    stockError.value = ''
  } catch (error) {
    if (!isCurrentQueryStock()) return
    stockError.value = `库存汇总查询失败：${errorText(error)}`
  }
}

// ---------------------------------------------------------------------------
// 箱库存 + 拆箱转产品 + 选箱引导
// ---------------------------------------------------------------------------

const mockBoxRows = ref<BoxInventoryRecord[]>(MOCK_BOX_INVENTORY.map((r) => ({ ...r })))
const realBoxRows = ref<BoxInventoryRecord[]>([])
const boxGuide = ref<BoxFrameGuideRecord | null>(null)
const boxError = ref('')
const convertCounts = reactive<Record<number, number>>({})
/** 深挖三十轮：拆箱转产品 busy 守卫（按行）+成功清拆箱数 */
const convertBusyId = ref<number | null>(null)

/** mock 查询条件：客户（当前仓有箱/有库存的客户）× 产品 SKU；real 模式产品以数值 ID 输入 */
const mockBoxCustomers = computed(() =>
  [...new Set(MOCK_BOX_INVENTORY.map((r) => r.customerCode))].sort(),
)
/** 产品选项 = 当前客户的库存产品 ∪ 箱库存产品；默认落在有箱库存的产品上 */
const mockBoxSkus = computed(() => {
  const fromStock = MOCK_STOCK.filter(
    (s) =>
      s.customerCode === boxQuery.customerCode && s.warehouseCode === session.currentWarehouseCode,
  ).map((s) => s.sku)
  const fromBoxes = MOCK_BOX_INVENTORY.filter(
    (r) =>
      r.customerCode === boxQuery.customerCode && r.warehouseCode === session.currentWarehouseCode,
  ).map((r) => r.sku)
  return [...new Set([...fromBoxes, ...fromStock])].sort()
})
const boxQuery = reactive({
  customerCode: mockBoxCustomers.value[0] ?? '',
  sku: 'MUSETESTSKU01',
  customerId: undefined as number | undefined,
  productId: undefined as number | undefined,
})

const boxRows = computed(() => (realMode ? realBoxRows.value : mockBoxRows.value))

function mockGuideForCurrentQuery(): BoxFrameGuideRecord {
  const boxes = wmsBoxInventoryRows(mockBoxRows.value, {
    customerCode: boxQuery.customerCode,
    warehouseCode: session.currentWarehouseCode,
    sku: boxQuery.sku,
  })
  const stockRec = MOCK_STOCK.find(
    (s) =>
      s.customerCode === boxQuery.customerCode &&
      s.warehouseCode === session.currentWarehouseCode &&
      s.sku === boxQuery.sku,
  )
  return selectBoxFrameLocal({
    boxes,
    stock: stockRec ? stockSummaryFromStockRecord(stockRec) : null,
    stockLocationCode: stockRec?.locationCode,
    stockLocationId: stockRec
      ? (MOCK_BOX_INVENTORY.find((b) => b.sku === stockRec.sku)?.locationId ?? 101)
      : undefined,
  })
}

async function queryBoxes() {
  const isCurrentQueryBoxes = queryBoxesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) {
    boxGuide.value = mockGuideForCurrentQuery()
    boxError.value = ''
    return
  }
  const warehouseId = warehouseIdOrError((t) => (boxError.value = t))
  if (warehouseId === null) return
  if (boxQuery.customerId === undefined || boxQuery.productId === undefined) {
    boxError.value = '请选择客户与产品后查询'
    return
  }
  const query = { customerId: boxQuery.customerId, warehouseId, productId: boxQuery.productId }
  const client = getApiClient()
  // 深挖三十轮：箱库存主面与选箱引导分面——引导失败不灭箱库存行
  const facetErrors: string[] = []
  const [dtos, frame, customers] = await Promise.all([
    listWmsBoxInventory(client, query).catch((error: unknown) => {
      facetErrors.push(`箱库存查询失败：${errorText(error)}`)
      return null
    }),
    getWmsBoxFrame(client, query).catch((error: unknown) => {
      facetErrors.push(`选箱引导加载失败：${errorText(error)}`)
      return null
    }),
    listWmsCustomers(client).catch((error: unknown) => {
      setDirectoryError('customers', `客户目录加载失败：${errorText(error)}`)
      return null
    }),
  ])
  if (!isCurrentQueryBoxes()) return
  if (customers) setDirectoryError('customers', null)
  const directory = customers ? customerCodeDirectory(customers) : customerDirectory.value
  if (dtos) {
    realBoxRows.value = dtos.map((dto) =>
      boxInventoryFromDto(dto, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: directory,
        skuByProductId: skuDirectory.value,
        locationCodeById: locationDirectory.value,
      }),
    )
  }
  if (frame) boxGuide.value = boxFrameFromDto(frame, locationDirectory.value)
  boxError.value = facetErrors.join('；')
}

async function convertBox(row: BoxInventoryRecord) {
  if (convertBusyId.value !== null) return
  convertBusyId.value = row.id
  try {
    await convertBoxInner(row)
  } finally {
    convertBusyId.value = null
  }
}

async function convertBoxInner(row: BoxInventoryRecord) {
  const boxes = convertCounts[row.id] ?? 1
  boxError.value = ''
  if (realMode) {
    try {
      const dto = await convertWmsBoxInventory(getApiClient(), row.id, boxes)
      const next = boxInventoryFromDto(dto, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: new Map([[row.customerId, row.customerCode]]),
        skuByProductId: new Map([[row.productId, row.sku]]),
        locationCodeById: new Map([[row.locationId, row.locationCode]]),
      })
      realBoxRows.value = realBoxRows.value
        .map((r) => (r.id === next.id ? next : r))
        .filter((r) => r.qtyBoxes > 0)
      delete convertCounts[row.id]
      ElMessage.success(`已拆 ${boxes} 箱转产品库存（+${boxes * row.qtyPerBox} 件）`)
      await queryBoxes()
    } catch (error) {
      boxError.value = `拆箱转产品失败：${errorText(error)}`
    }
    return
  }
  const res = convertBoxInventoryLocal(mockBoxRows.value, row.id, boxes)
  if (!res.ok || !res.row) {
    boxError.value = `拆箱转产品失败：${pageErrorText({ code: 'VALIDATION_FAILED', message: res.message })}`
    return
  }
  mockBoxRows.value = mockBoxRows.value.map((r) =>
    r.id === res.row?.id ? (res.row as BoxInventoryRecord) : r,
  )
  delete convertCounts[row.id]
  ElMessage.success(`已拆 ${boxes} 箱转产品库存（+${res.convertedQty ?? 0} 件，同库位同批次入账）`)
  boxGuide.value = mockGuideForCurrentQuery()
}

const GUIDE_TITLES: Record<BoxFrameGuideRecord['kind'], string> = {
  BOX_FRAME: '整箱出库引导：该产品有整箱库存，优先整箱拣选出库',
  LOOSE_PRODUCT_GUIDANCE: '散件拣选引导：无整箱库存，按库位散件可用量拣选',
  NONE: '暂无可用库存：既无整箱库存，也无散件可用',
}
const GUIDE_NEXT_STEPS: Record<BoxFrameGuideRecord['kind'], string> = {
  BOX_FRAME: '下一步：在下方箱库存表中按箱作业（整箱拣选）；整箱不足时可拆箱转产品补散件。',
  LOOSE_PRODUCT_GUIDANCE: '下一步：按所列库位拣选散件；如需整箱出库，先收货上架形成箱库存。',
  NONE: '下一步：请先完成收货/上架形成库存，或核对客户与产品是否选错。',
}

// ---------------------------------------------------------------------------
// 库位库存 / 库存流水（real 接列表端点 §35；mock 演示数据不变）
// ---------------------------------------------------------------------------

const locationStock = computed(() =>
  MOCK_LOCATION_STOCK.map((r) => {
    const zone = r.locationCode === 'MUSEKW02' ? 'MUSEAQ02（次品区）' : 'MUSEAQ01（正品区）'
    return { ...r, zone }
  }),
)

const QUALITY_LABELS: Record<string, string> = {
  POSITIVE: '正品',
  DEFECTIVE: '次品',
}
const ZONE_TYPE_LABELS: Record<string, string> = {
  POSITIVE: '正品区',
  DEFECTIVE: '次品区',
}

const locQuery = reactive({
  customerId: undefined as number | undefined,
  productId: undefined as number | undefined,
  locationId: undefined as number | undefined,
})
const realLocationRows = ref<LocationStockRecord[]>([])
const locTotal = ref(0)
const locPage = ref(1)
const locError = ref('')

// D-124-01：模板多语句 @click 的分号会被 prettier（semi:false）删除致 Vue 解析失败，
// 查询入口一律抽方法，模板只绑单方法名。
function queryLocationStockFromFirstPage() {
  locPage.value = 1
  void queryLocationStock()
}

async function queryLocationStock() {
  const isCurrentQueryLocationStock = queryLocationStockSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = warehouseIdOrError((t) => (locError.value = t))
  if (warehouseId === null) return
  try {
    const page = await listWmsLocationStock(getApiClient(), {
      warehouseId,
      customerId: locQuery.customerId,
      productId: locQuery.productId,
      locationId: locQuery.locationId,
      page: locPage.value - 1,
      size: 50,
    })
    if (!isCurrentQueryLocationStock()) return
    realLocationRows.value = page.items.map((dto) =>
      locationStockFromDto(dto, {
        customerCodeById: customerDirectory.value,
        skuByProductId: skuDirectory.value,
        locationById: locationById.value,
      }),
    )
    locTotal.value = page.total
    locError.value = ''
  } catch (error) {
    if (!isCurrentQueryLocationStock()) return
    locError.value = `库位库存查询失败：${errorText(error)}`
  }
}

/** 流水类型标签（后端 TxType 枚举名 → 中文；未登记值回落原文，不硬套） */
const TX_TYPE_LABELS: Record<string, string> = {
  PUTAWAY_IN: '上架入库',
  DEFECTIVE_IN: '次品生成',
  LOCK: '锁定',
  RELEASE: '释放锁定',
  DEDUCT_OUT: '出库扣减',
  TRANSFER_OUT: '移库出',
  TRANSFER_IN: '移库入',
  ADJUST: '库存调整',
  STOCKTAKE_LOSS: '盘亏出库',
  STOCKTAKE_GAIN: '盘盈入库',
  DEFECTIVE_DESTROY: '次品销毁',
  DEFECTIVE_DISPOSE: '次品处置',
}
const TX_TYPE_OPTIONS = Object.entries(TX_TYPE_LABELS).map(([value, label]) => ({ value, label }))

const flowQuery = reactive({
  productId: undefined as number | undefined,
  docNo: '',
  type: '',
})
const realFlowRows = ref<StockTransactionRecord[]>([])
const flowTotal = ref(0)
const flowPage = ref(1)
const flowError = ref('')

function queryFlowsFromFirstPage() {
  flowPage.value = 1
  void queryFlows()
}

async function queryFlows() {
  const isCurrentQueryFlows = queryFlowsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = warehouseIdOrError((t) => (flowError.value = t))
  if (warehouseId === null) return
  try {
    const page = await listWmsStockTransactions(getApiClient(), {
      warehouseId,
      productId: flowQuery.productId,
      docNo: flowQuery.docNo.trim() || undefined,
      type: flowQuery.type || undefined,
      page: flowPage.value - 1,
      size: 50,
    })
    if (!isCurrentQueryFlows()) return
    realFlowRows.value = page.items.map((dto) =>
      stockTransactionFromDto(dto, {
        customerCodeById: customerDirectory.value,
        skuByProductId: skuDirectory.value,
      }),
    )
    flowTotal.value = page.total
    flowError.value = ''
  } catch (error) {
    if (!isCurrentQueryFlows()) return
    flowError.value = `库存流水查询失败：${errorText(error)}`
  }
}

function signed(value: number): string {
  return value > 0 ? `+${value}` : String(value)
}

// ---------------------------------------------------------------------------
// 库存调整（real 接 POST/GET /api/wms/inventory/adjustments；mock 本地规则）
// ---------------------------------------------------------------------------

const mockAdjustRows = ref<AdjustableInventoryRow[]>(MOCK_ADJUSTABLE_ROWS.map((r) => ({ ...r })))
const mockAdjustRecords = ref<StockTransactionRecord[]>(
  MOCK_INVENTORY_ADJUSTMENTS.map((r) => ({ ...r })),
)
const realAdjustRows = ref<AdjustableInventoryRow[]>([])
const realAdjustRecords = ref<StockTransactionRecord[]>([])
const adjustRows = computed(() => (realMode ? realAdjustRows.value : mockAdjustRows.value))
const adjustForm = reactive({
  inventoryId: undefined as number | undefined,
  delta: undefined as number | undefined,
  docNo: '',
})
const adjustError = ref('')
const adjustResult = ref('')
const adjustQuery = reactive({
  productId: undefined as number | undefined,
  docNo: '',
})
const adjustTotal = ref(0)
const adjustPage = ref(1)
const adjustListError = ref('')

function adjustRowLabel(row: AdjustableInventoryRow): string {
  const batch = row.batchNo ? ` · 批次 ${row.batchNo}` : ''
  return `${row.sku} · ${row.locationCode}${batch} · ${QUALITY_LABELS[row.quality] ?? row.quality} · 可用 ${row.qtyAvailable}`
}

async function loadAdjustableRows() {
  const isCurrentLoadAdjustableRows = loadAdjustableRowsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) return
  try {
    // 深挖三十轮：库存行选择器逐页拉全（固定 200 丢 total 会误判无行）
    const items: Awaited<ReturnType<typeof listWmsLocationStock>>['items'] = []
    let total = Number.POSITIVE_INFINITY
    for (let pageNo = 0; items.length < total; pageNo += 1) {
      const page = await listWmsLocationStock(getApiClient(), {
        warehouseId,
        page: pageNo,
        size: 200,
      })
      total = page.total
      items.push(...page.items)
      if (page.items.length === 0) break
    }
    if (!isCurrentLoadAdjustableRows()) return
    realAdjustRows.value = items.map((dto) =>
      adjustableRowFromLocationStock(
        locationStockFromDto(dto, {
          customerCodeById: customerDirectory.value,
          skuByProductId: skuDirectory.value,
          locationById: locationById.value,
        }),
      ),
    )
    setDirectoryError('adjustableRows', null)
  } catch (error) {
    if (!isCurrentLoadAdjustableRows()) return
    setDirectoryError('adjustableRows', `可调整库存行加载失败：${errorText(error)}`)
  }
}

function queryAdjustmentsFromFirstPage() {
  adjustPage.value = 1
  void queryAdjustments()
}

async function queryAdjustments() {
  const isCurrentQueryAdjustments = queryAdjustmentsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) {
    adjustListError.value = ''
    return
  }
  const warehouseId = warehouseIdOrError((t) => (adjustListError.value = t))
  if (warehouseId === null) return
  try {
    const page = await listWmsInventoryAdjustments(getApiClient(), {
      warehouseId,
      productId: adjustQuery.productId,
      docNo: adjustQuery.docNo.trim() || undefined,
      page: adjustPage.value - 1,
      size: 50,
    })
    if (!isCurrentQueryAdjustments()) return
    realAdjustRecords.value = page.items.map((dto) =>
      stockTransactionFromDto(dto, {
        customerCodeById: customerDirectory.value,
        skuByProductId: skuDirectory.value,
      }),
    )
    adjustTotal.value = page.total
    adjustListError.value = ''
  } catch (error) {
    if (!isCurrentQueryAdjustments()) return
    adjustListError.value = `调整记录查询失败：${errorText(error)}`
  }
}

const mockAdjustRecordsView = computed(() => {
  const docNo = adjustQuery.docNo.trim()
  return mockAdjustRecords.value.filter((r) => !docNo || r.docNo?.includes(docNo))
})

async function submitAdjustment() {
  adjustError.value = ''
  adjustResult.value = ''
  if (adjustForm.inventoryId === undefined) {
    adjustError.value = '请选择库存行后调整'
    return
  }
  if (adjustForm.delta === undefined || adjustForm.delta === null) {
    adjustError.value = '请输入调整量（可正可负，不可为 0）'
    return
  }
  const row = adjustRows.value.find((r) => r.id === adjustForm.inventoryId)
  if (realMode) {
    try {
      const dto = await submitWmsInventoryAdjustment(getApiClient(), {
        inventoryId: adjustForm.inventoryId,
        delta: adjustForm.delta,
        docNo: adjustForm.docNo.trim() || undefined,
      })
      adjustResult.value =
        `调整完成：${row?.sku ?? dto.productId} · ${row?.locationCode ?? dto.locationId} ` +
        `总量 ${row?.qtyTotal ?? '—'} → ${dto.qtyTotal}，可用 ${row?.qtyAvailable ?? '—'} → ${dto.qtyAvailable}，` +
        `锁定 ${dto.qtyLocked}（单据号 ${adjustForm.docNo.trim() || '由服务端生成，见调整记录'}）`
      ElMessage.success('库存调整完成')
      adjustForm.delta = undefined
      adjustForm.docNo = ''
      await loadAdjustableRows()
      await queryAdjustments()
    } catch (error) {
      adjustError.value = `库存调整失败：${errorText(error)}`
    }
    return
  }
  if (!row) {
    adjustError.value = `[NOT_FOUND] 库存行不存在: ${adjustForm.inventoryId}`
    return
  }
  const res = adjustInventoryLocal(
    mockAdjustRows.value,
    {
      inventoryId: adjustForm.inventoryId,
      delta: adjustForm.delta,
      docNo: adjustForm.docNo.trim() || undefined,
    },
    {
      operator: '仓库主管',
      nowMs: Date.now(),
      nextRecordId: Math.max(0, ...mockAdjustRecords.value.map((r) => r.id)) + 1,
    },
  )
  if (!res.ok || !res.row || !res.record) {
    adjustError.value = pageErrorText({
      code: res.code ?? 'VALIDATION_FAILED',
      message: res.message,
    })
    return
  }
  mockAdjustRows.value = mockAdjustRows.value.map((r) => (r.id === res.row?.id ? res.row : r))
  mockAdjustRecords.value = [res.record, ...mockAdjustRecords.value]
  adjustResult.value =
    `调整完成：${res.row.sku} · ${res.row.locationCode} 总量 ${row.qtyTotal} → ${res.row.qtyTotal}，` +
    `可用 ${row.qtyAvailable} → ${res.row.qtyAvailable}，锁定 ${res.row.qtyLocked}（单据号 ${res.record.docNo}）`
  ElMessage.success('库存调整完成')
  adjustForm.delta = undefined
  adjustForm.docNo = ''
}

// ---------------------------------------------------------------------------
// 盘点单详情（real 接 GET /api/wms/inventory/stocktakes/{id}；mock 本地查询）
// ---------------------------------------------------------------------------

const STOCKTAKE_STATUS_LABELS: Record<string, string> = {
  IN_PROGRESS: '进行中',
  COMPLETED: '已完成',
  CANCELLED: '已取消',
}
const STOCKTAKE_SCOPE_LABELS: Record<string, string> = {
  PRODUCT: '按产品',
  LOCATION: '按库位',
}

const stocktakeIdInput = ref<number | undefined>(undefined)
const stocktakeDetail = ref<StocktakeDetailRecord | null>(null)
const stocktakeError = ref('')
const stocktakeActionResult = ref('')
/** 进行中盘点单的实盘录入（inventoryId → 实盘数；详情切换时按行重灌） */
const countedInputs = reactive<Record<number, number | undefined>>({})

// 深挖二十四轮：实盘录入脏 tracker——详情非进行中快照为 null（终态不拦）；
// 只收非 null/undefined 行（清空归一，改回空恢复干净）
const countedDirtyTracker = createDirtyTracker<unknown>(null)
function countedSnapshot() {
  const detail = stocktakeDetail.value
  if (!detail || detail.status !== 'IN_PROGRESS') return null
  const counted: Record<number, number> = {}
  for (const [inventoryId, value] of Object.entries(countedInputs)) {
    if (value !== null && value !== undefined) counted[Number(inventoryId)] = value
  }
  return { stocktakeId: detail.id, counted }
}
const isCountedDirty = () => countedDirtyTracker.isDirty(countedSnapshot())

/** 页内切换（查询/列表查看/发起）前实盘脏确认：仅实盘脏弹，取消保留录入 */
async function confirmCountedDiscard(): Promise<boolean> {
  if (!isCountedDirty()) return true
  try {
    await confirmBox('切换/重新查询/发起盘点将丢弃未提交的实盘录入，继续？', '未保存修改', {
      type: 'warning',
      testId: 'wms-stocktake-switch-dirty-dialog',
    })
    return true
  } catch {
    return false
  }
}

watch(stocktakeDetail, (detail) => {
  for (const key of Object.keys(countedInputs)) delete countedInputs[Number(key)]
  if (detail) {
    for (const line of detail.lines) {
      countedInputs[line.inventoryId] = line.countedQty ?? undefined
    }
  }
  // 灌入末尾重设基线：一处覆盖查询/发起/提交/取消后的详情切换
  countedDirtyTracker.markClean(countedSnapshot())
})

// 查询序号：慢响应过期不覆盖后发查询的详情/错误区
let stocktakeQuerySeq = 0
/**
 * 查询盘点单（深挖二十四轮）：ID 校验先行、实盘脏先确认（内部回读传
 * skipDirtyConfirm 绕过）；新详情加载成功才替换旧详情，失败保留旧详情
 * 与实盘录入只报错。
 */
async function queryStocktake(skipDirtyConfirm = false) {
  if (stocktakeIdInput.value === undefined || stocktakeIdInput.value === null) {
    stocktakeError.value = '请输入盘点单 ID 后查询'
    return
  }
  if (!skipDirtyConfirm && !(await confirmCountedDiscard())) return
  const seq = ++stocktakeQuerySeq
  const id = stocktakeIdInput.value
  stocktakeError.value = ''
  stocktakeActionResult.value = ''
  if (!realMode) {
    const found = stocktakeDetailLocal(mockStocktakes.value, id)
    if (!found) {
      stocktakeError.value = `[NOT_FOUND] 盘点单不存在: ${id}`
      return
    }
    stocktakeDetail.value = found
    return
  }
  try {
    const dto = await getWmsStocktakeDetail(getApiClient(), id)
    if (seq !== stocktakeQuerySeq) return
    stocktakeDetail.value = stocktakeDetailFromDto(dto, {
      customerCodeById: customerDirectory.value,
      warehouseCode: session.currentWarehouseCode,
      skuByProductId: skuDirectory.value,
      locationCodeById: locationDirectory.value,
    })
  } catch (error) {
    if (seq !== stocktakeQuerySeq) return
    stocktakeError.value = `盘点单详情查询失败：${errorText(error)}`
  }
}

// ---------------------------------------------------------------------------
// 盘点发起 / 提交 / 取消（盘点链前端接线包 2026-12-09；real 接 POST
// /api/wms/inventory/stocktakes 与 /{id}/submit、/{id}/cancel；mock 本地
// 规则与 InventoryService 逐条同源，见 shared startStocktakeLocal 等）
// ---------------------------------------------------------------------------

/** mock 盘点状态（样例单 + 本地库存行副本；发起 / 提交 / 取消在本地集上演进） */
const mockStocktakes = ref<StocktakeDetailRecord[]>(
  MOCK_STOCKTAKES.map((s) => ({ ...s, lines: s.lines.map((l) => ({ ...l })) })),
)
const mockStocktakeRows = ref<AdjustableInventoryRow[]>(MOCK_ADJUSTABLE_ROWS.map((r) => ({ ...r })))
const mockNextStocktakeId = ref(3)
const mockNextStocktakeLineId = ref(4)

const startForm = reactive({
  customerId: undefined as number | undefined,
  scopeType: 'PRODUCT' as string,
  productId: undefined as number | undefined,
  locationId: undefined as number | undefined,
})
const startError = ref('')
const startResult = ref('')

// 深挖二十四轮：发起表单脏 tracker——setup 建基线；非当前范围的
// productId/locationId 归一为 null（切范围残留值不假脏）；发起成功
// markClean（不重置表单），失败不 markClean。与实盘 tracker 双路
// 合一离开守卫，不门控 activeTab、不纳库存调整 tab
function startSnapshot() {
  return {
    customerId: startForm.customerId ?? null,
    scopeType: startForm.scopeType,
    productId: startForm.scopeType === 'PRODUCT' ? (startForm.productId ?? null) : null,
    locationId: startForm.scopeType === 'LOCATION' ? (startForm.locationId ?? null) : null,
  }
}
const startDirtyTracker = createDirtyTracker(startSnapshot())
const isStartDirty = () => startDirtyTracker.isDirty(startSnapshot())
useDirtyLeaveGuard(() => isStartDirty() || isCountedDirty(), 'wms-stocktake-dirty-leave-dialog')

/** 发起表单选项：real 经客户 / 产品 / 库位目录，mock 由本地行集派生（双模式同形） */
const startCustomerOptions = computed<CustomerOption[]>(() => {
  if (realMode) return customerOptions.value
  const seen = new Map<number, string>()
  for (const r of mockStocktakeRows.value) {
    if (!seen.has(r.customerId)) seen.set(r.customerId, r.customerCode)
  }
  return [...seen.entries()].map(([id, code]) => ({ id, code, name: code }))
})
const startProductOptions = computed(() => {
  if (realMode) {
    return productEntries.value
      .filter((p) => startForm.customerId === undefined || p.customerId === startForm.customerId)
      .map((p) => ({ id: p.id, label: p.sku }))
  }
  const seen = new Map<number, string>()
  for (const r of mockStocktakeRows.value) {
    if (startForm.customerId !== undefined && r.customerId !== startForm.customerId) continue
    if (!seen.has(r.productId)) seen.set(r.productId, r.sku)
  }
  return [...seen.entries()].map(([id, label]) => ({ id, label }))
})
const startLocationOptions = computed(() => {
  if (realMode) return locationEntries.value.map((l) => ({ id: l.id, label: l.code }))
  const seen = new Map<number, string>()
  for (const r of mockStocktakeRows.value) {
    if (!seen.has(r.locationId)) seen.set(r.locationId, r.locationCode)
  }
  return [...seen.entries()].map(([id, label]) => ({ id, label }))
})

async function submitStartStocktake() {
  startError.value = ''
  startResult.value = ''
  if (startForm.customerId === undefined) {
    startError.value = '[VALIDATION_FAILED] 客户不能为空'
    return
  }
  if (startForm.scopeType === 'PRODUCT' && startForm.productId === undefined) {
    startError.value = '[VALIDATION_FAILED] 按产品盘点必须给 productId'
    return
  }
  if (startForm.scopeType === 'LOCATION' && startForm.locationId === undefined) {
    startError.value = '[VALIDATION_FAILED] 按库位盘点必须给 locationId'
    return
  }
  // 实盘脏先确认丢弃，取消不发起
  if (!(await confirmCountedDiscard())) return
  if (!realMode) {
    const warehouseId = mockStocktakeRows.value[0]?.warehouseId ?? 0
    const res = startStocktakeLocal(
      mockStocktakeRows.value,
      mockStocktakes.value,
      {
        customerId: startForm.customerId,
        warehouseId,
        scopeType: startForm.scopeType,
        productId: startForm.scopeType === 'PRODUCT' ? startForm.productId : null,
        locationId: startForm.scopeType === 'LOCATION' ? startForm.locationId : null,
      },
      {
        nextId: mockNextStocktakeId.value,
        nextLineId: mockNextStocktakeLineId.value,
        customerCode:
          startCustomerOptions.value.find((c) => c.id === startForm.customerId)?.code ??
          String(startForm.customerId),
        warehouseCode: session.currentWarehouseCode,
        sku: startProductOptions.value.find((p) => p.id === startForm.productId)?.label ?? null,
        locationCode:
          startLocationOptions.value.find((l) => l.id === startForm.locationId)?.label ?? null,
        nowIso: new Date().toISOString(),
      },
    )
    if (!res.ok || !res.order) {
      startError.value = pageErrorText({
        code: res.code ?? 'VALIDATION_FAILED',
        message: res.message,
      })
      return
    }
    mockStocktakes.value = [...mockStocktakes.value, res.order]
    mockNextStocktakeId.value += 1
    mockNextStocktakeLineId.value += res.order.lines.length
    startResult.value = `盘点单 #${res.order.id} 已发起（进行中），范围内 ${res.order.lines.length} 行已冻结、账面数已快照`
    startDirtyTracker.markClean(startSnapshot())
    stocktakeIdInput.value = res.order.id
    stocktakeDetail.value = res.order
    stocktakeListPage.value = 1
    void loadStocktakeList()
    return
  }
  const warehouseId = warehouseIdOrError((t) => (startError.value = t))
  if (warehouseId === null) return
  try {
    const dto = await startWmsStocktake(getApiClient(), {
      customerId: startForm.customerId,
      warehouseId,
      scopeType: startForm.scopeType,
      productId: startForm.scopeType === 'PRODUCT' ? startForm.productId : null,
      locationId: startForm.scopeType === 'LOCATION' ? startForm.locationId : null,
    })
    startResult.value = `盘点单 #${dto.id} 已发起（进行中），范围内库存行已冻结、账面数已快照`
    startDirtyTracker.markClean(startSnapshot())
    stocktakeIdInput.value = dto.id
    await queryStocktake(true)
    stocktakeListPage.value = 1
    await loadStocktakeList()
  } catch (error) {
    startError.value = `盘点发起失败：${errorText(error)}`
  }
}

async function submitStocktakeAction() {
  const detail = stocktakeDetail.value
  if (!detail || detail.status !== 'IN_PROGRESS') return
  stocktakeError.value = ''
  stocktakeActionResult.value = ''
  // 全行实盘必填（与后端逐行校验同源）：缺填先本地拦截同文案，不下发半成品
  for (const line of detail.lines) {
    const counted = countedInputs[line.inventoryId]
    if (counted === undefined || counted === null || counted < 0) {
      stocktakeError.value = `[VALIDATION_FAILED] 缺合法实盘数（inventory=${line.inventoryId}）`
      return
    }
  }
  const countedMap: Record<number, number> = {}
  for (const line of detail.lines) countedMap[line.inventoryId] = countedInputs[line.inventoryId]!
  if (!realMode) {
    const res = submitStocktakeLocal(mockStocktakeRows.value, detail, countedMap)
    if (!res.ok || !res.order) {
      stocktakeError.value = pageErrorText({
        code: res.code ?? 'VALIDATION_FAILED',
        message: res.message,
      })
      return
    }
    if (res.rows) mockStocktakeRows.value = res.rows
    mockStocktakes.value = mockStocktakes.value.map((s) =>
      s.id === res.order!.id ? res.order! : s,
    )
    stocktakeDetail.value = res.order
    stocktakeActionResult.value = `盘点单 #${res.order.id} 已提交，差异即时落账（流水单据号 ST-${res.order.id}）`
    void loadStocktakeList()
    return
  }
  try {
    await submitWmsStocktake(getApiClient(), detail.id, countedMap)
    await queryStocktake(true)
    stocktakeActionResult.value = `盘点单 #${detail.id} 已提交，差异即时落账（流水单据号 ST-${detail.id}）`
    await loadStocktakeList()
  } catch (error) {
    stocktakeError.value = `盘点提交失败：${errorText(error)}`
  }
}

async function cancelStocktakeAction() {
  const detail = stocktakeDetail.value
  if (!detail || detail.status !== 'IN_PROGRESS') return
  // 实盘脏时取消盘点先确认丢弃录入；干净维持无确认
  if (isCountedDirty()) {
    try {
      await confirmBox('取消盘点将丢弃未提交的实盘录入，继续？', '未保存修改', {
        type: 'warning',
        testId: 'wms-stocktake-cancel-dirty-dialog',
      })
    } catch {
      return
    }
  }
  stocktakeError.value = ''
  stocktakeActionResult.value = ''
  if (!realMode) {
    const res = cancelStocktakeLocal(detail)
    if (!res.ok || !res.order) {
      stocktakeError.value = pageErrorText({
        code: res.code ?? 'ILLEGAL_STATE_TRANSITION',
        message: res.message,
      })
      return
    }
    mockStocktakes.value = mockStocktakes.value.map((s) =>
      s.id === res.order!.id ? res.order! : s,
    )
    stocktakeDetail.value = res.order
    stocktakeActionResult.value = `盘点单 #${res.order.id} 已取消，范围内库存行已解冻、不落账`
    void loadStocktakeList()
    return
  }
  try {
    await cancelWmsStocktake(getApiClient(), detail.id)
    await queryStocktake(true)
    stocktakeActionResult.value = `盘点单 #${detail.id} 已取消，范围内库存行已解冻、不落账`
    await loadStocktakeList()
  } catch (error) {
    stocktakeError.value = `盘点取消失败：${errorText(error)}`
  }
}

// ---------------------------------------------------------------------------
// 盘点单列表（StockView real 列表接线小包 2026-12-09；real 接 GET
// /api/wms/inventory/stocktakes，契约 WMS v1.0.19，后端 §59；mock 由
// listStocktakesLocal 同语义供数）：仓库维度服务端分页 + 状态 / 范围 /
// 客户 / 创建时间窗四件筛选；时间窗按日下发（[当日 00:00:00Z, 当日
// 23:59:59.999Z] 双闭，与 OMS 入库列表同口径，mock 按时刻同界比较）。
// 列表只呈单头，行「查看」进既有详情面（详情端点不变）。
// ---------------------------------------------------------------------------

const stocktakeListRows = ref<StocktakeSummaryRecord[]>([])
const stocktakeListTotal = ref(0)
const stocktakeListError = ref('')
const stocktakeListPage = ref(1)
const stocktakeListSize = ref(10)
const stocktakeListQuery = reactive({
  status: '',
  scopeType: '',
  customerId: undefined as number | undefined,
})
const stocktakeCreatedRange = ref<[string, string] | null>(null)

/** 创建时间窗（按日）→ UTC 时刻双闭边界；未选窗不下发 from / to */
function stocktakeCreatedBounds(): { from?: string; to?: string } {
  const range = stocktakeCreatedRange.value
  if (!range) return {}
  return { from: `${range[0]}T00:00:00.000Z`, to: `${range[1]}T23:59:59.999Z` }
}

/** mock 列表的仓库维度：取本地集当前会话仓的 warehouseId（与样例集保形） */
function mockStocktakeWarehouseId(): number {
  return (
    mockStocktakes.value.find((s) => s.warehouseCode === session.currentWarehouseCode)
      ?.warehouseId ??
    mockStocktakes.value[0]?.warehouseId ??
    0
  )
}

async function loadStocktakeList() {
  const isCurrentLoadStocktakeList = loadStocktakeListSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const bounds = stocktakeCreatedBounds()
  const filters = {
    status: stocktakeListQuery.status || undefined,
    scopeType: stocktakeListQuery.scopeType || undefined,
    customerId: stocktakeListQuery.customerId,
    from: bounds.from,
    to: bounds.to,
    page: stocktakeListPage.value - 1,
    size: stocktakeListSize.value,
  }
  if (!realMode) {
    const page = listStocktakesLocal(mockStocktakes.value, {
      ...filters,
      warehouseId: mockStocktakeWarehouseId(),
    })
    stocktakeListRows.value = page.items
    stocktakeListTotal.value = page.total
    stocktakeListError.value = ''
    return
  }
  const warehouseId = warehouseIdOrError((t) => (stocktakeListError.value = t))
  if (warehouseId === null) return
  try {
    const page = await listWmsStocktakes(getApiClient(), { ...filters, warehouseId })
    if (!isCurrentLoadStocktakeList()) return
    stocktakeListRows.value = page.items.map((dto) =>
      stocktakeSummaryFromDto(dto, {
        customerCodeById: customerDirectory.value,
        warehouseCode: session.currentWarehouseCode,
        skuByProductId: skuDirectory.value,
        locationCodeById: locationDirectory.value,
      }),
    )
    stocktakeListTotal.value = page.total
    stocktakeListError.value = ''
  } catch (error) {
    if (!isCurrentLoadStocktakeList()) return
    stocktakeListError.value = `盘点单列表查询失败：${errorText(error)}`
  }
}

function searchStocktakeList() {
  stocktakeListPage.value = 1
  void loadStocktakeList()
}

function onStocktakeListSizeChange() {
  stocktakeListPage.value = 1
  void loadStocktakeList()
}

/** 列表行「查看」：以行 ID 走既有详情面（与 ID 直查同路径） */
async function openStocktakeFromList(row: StocktakeSummaryRecord) {
  // 实盘脏先确认（取消连 ID 输入一并保留），确认后内部查询绕过二次确认
  if (!(await confirmCountedDiscard())) return
  stocktakeIdInput.value = row.id
  await queryStocktake(true)
}

/** 调整行清单懒加载：首次切到库存调整 tab 时才拉（不污染其他 tab 的端点调用序） */
const adjustRowsLoaded = ref(false)
/** 盘点单列表懒加载：首次切到盘点单 tab 时才拉（双模式同口径） */
const stocktakeListLoaded = ref(false)
watch(activeTab, (tab) => {
  if (realMode && tab === 'adjustments' && !adjustRowsLoaded.value) {
    adjustRowsLoaded.value = true
    void loadAdjustableRows()
  }
  if (tab === 'stocktakes' && !stocktakeListLoaded.value) {
    stocktakeListLoaded.value = true
    void loadStocktakeList()
  }
})

/** 壳层切仓 → 以新仓装配 ID 重载目录与已懒加载面（real；mock 语义不变） */
watch(
  () => session.currentWarehouseCode,
  () => {
    if (!realMode) return
    void loadDirectories()
    if (adjustRowsLoaded.value) void loadAdjustableRows()
    if (stocktakeListLoaded.value) void loadStocktakeList()
  },
)

onMounted(() => {
  if (realMode) {
    void loadCustomers()
    void loadDirectories()
  } else boxGuide.value = mockGuideForCurrentQuery()
})
</script>

<template>
  <div>
    <h2 class="page-title">库存查询（{{ session.currentWarehouseCode }}）</h2>
    <el-alert
      v-if="directoryError"
      type="error"
      :closable="false"
      :title="directoryError"
      data-testid="wms-stock-directory-error"
      class="load-error"
    />
    <el-tabs v-model="activeTab" data-testid="wms-stock-tabs">
      <el-tab-pane label="产品库存" name="products" data-testid="wms-stock-tab-products">
        <el-form v-if="realMode" inline class="filter-form">
          <el-form-item label="客户">
            <el-select
              v-model="stockQuery.customerId"
              data-testid="wms-stock-customer-select"
              placeholder="选择客户"
              style="width: 200px"
            >
              <el-option
                v-for="c in customerOptions"
                :key="c.id"
                :label="`${c.name}（${c.code}）`"
                :value="c.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="产品">
            <el-select
              v-model="stockQuery.productId"
              data-testid="wms-stock-product-select"
              placeholder="选择产品"
              style="width: 240px"
            >
              <el-option
                v-for="p in productEntries"
                :key="p.id"
                :label="`${p.sku}（${p.name}）`"
                :value="p.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button type="primary" data-testid="wms-stock-query" @click="queryStock"
              >查询</el-button
            >
          </el-form-item>
          <span class="note">产品经产品目录（GET /api/wms/products）选择，结果以 SKU 呈现。</span>
        </el-form>
        <el-alert
          v-if="realMode && stockError"
          type="error"
          :closable="false"
          :title="stockError"
          data-testid="wms-stock-error"
          class="load-error"
        />
        <el-table :data="summaries" border data-testid="wms-stock-products-table">
          <el-table-column prop="sku" label="SKU / 产品" min-width="170" />
          <el-table-column prop="customerCode" label="客户" width="100" />
          <el-table-column prop="positiveTotal" label="正品总量" width="90" />
          <el-table-column prop="positiveAvailable" label="正品可用（可出库）" width="140" />
          <el-table-column prop="positiveLocked" label="正品锁定" width="90" />
          <el-table-column prop="defectiveTotal" label="次品总量" width="90" />
          <el-table-column prop="defectiveAvailable" label="次品可用" width="90" />
          <el-table-column prop="defectiveLocked" label="次品锁定" width="90" />
          <el-table-column prop="total" label="全量总量" width="90" />
          <el-table-column prop="available" label="全量可用" width="90" />
          <el-table-column prop="locked" label="全量锁定" width="90" />
          <el-table-column prop="inTransit" label="在途" width="80" />
        </el-table>
        <p class="note">
          分质量口径：正品可用即出库链可用量（positiveAvailable），次品单列、不可出库；全量三列为
          全质量汇总（总量 = 正品总量 + 次品总量），不得以全量可用推断可出库量。在途不在汇总账面内
          （在途 = Σ(预报−实收) + Σ(实收−已上架)，见入库链）。
        </p>
      </el-tab-pane>
      <el-tab-pane label="箱库存" name="boxes" data-testid="wms-stock-tab-boxes">
        <el-form inline class="filter-form">
          <template v-if="realMode">
            <el-form-item label="客户">
              <el-select
                v-model="boxQuery.customerId"
                data-testid="wms-stock-boxes-customer-select"
                placeholder="选择客户"
                style="width: 200px"
              >
                <el-option
                  v-for="c in customerOptions"
                  :key="c.id"
                  :label="`${c.name}（${c.code}）`"
                  :value="c.id"
                />
              </el-select>
            </el-form-item>
            <el-form-item label="产品">
              <el-select
                v-model="boxQuery.productId"
                data-testid="wms-stock-boxes-product-select"
                placeholder="选择产品"
                style="width: 240px"
              >
                <el-option
                  v-for="p in productEntries"
                  :key="p.id"
                  :label="`${p.sku}（${p.name}）`"
                  :value="p.id"
                />
              </el-select>
            </el-form-item>
          </template>
          <template v-else>
            <el-form-item label="客户">
              <el-select
                v-model="boxQuery.customerCode"
                data-testid="wms-stock-boxes-customer-select"
                style="width: 160px"
              >
                <el-option v-for="c in mockBoxCustomers" :key="c" :label="c" :value="c" />
              </el-select>
            </el-form-item>
            <el-form-item label="产品">
              <el-select
                v-model="boxQuery.sku"
                data-testid="wms-stock-boxes-product-select"
                style="width: 220px"
              >
                <el-option v-for="s in mockBoxSkus" :key="s" :label="s" :value="s" />
              </el-select>
            </el-form-item>
          </template>
          <el-form-item>
            <el-button type="primary" data-testid="wms-stock-boxes-query" @click="queryBoxes"
              >查询</el-button
            >
          </el-form-item>
        </el-form>
        <el-alert
          v-if="boxError"
          type="error"
          :closable="false"
          :title="boxError"
          data-testid="wms-stock-boxes-error"
          class="load-error"
        />
        <div v-if="boxGuide" class="guide-panel" data-testid="wms-stock-box-frame-panel">
          <p class="guide-title">{{ GUIDE_TITLES[boxGuide.kind] }}</p>
          <p v-if="boxGuide.kind === 'BOX_FRAME'" class="guide-detail">
            可用箱库存行 ID：{{ boxGuide.boxInventoryIds.join('、') }}
          </p>
          <p v-if="boxGuide.kind === 'LOOSE_PRODUCT_GUIDANCE'" class="guide-detail">
            散件可用库位：{{
              boxGuide.productLocationCodes.length
                ? boxGuide.productLocationCodes.join('、')
                : boxGuide.productLocationIds.map((id) => `#${id}`).join('、')
            }}
          </p>
          <p class="guide-next">{{ GUIDE_NEXT_STEPS[boxGuide.kind] }}</p>
        </div>
        <el-table
          :data="
            realMode
              ? boxRows
              : wmsBoxInventoryRows(boxRows, {
                  customerCode: boxQuery.customerCode,
                  warehouseCode: session.currentWarehouseCode,
                  sku: boxQuery.sku,
                })
          "
          border
          data-testid="wms-stock-boxes-table"
        >
          <el-table-column prop="boxBarcode" label="箱条码" min-width="170" />
          <el-table-column prop="sku" label="SKU / 产品" min-width="150" />
          <el-table-column prop="customerCode" label="客户" width="100" />
          <el-table-column prop="locationCode" label="库位" width="110" />
          <el-table-column prop="batchNo" label="批次（上架日）" width="130" />
          <el-table-column prop="qtyBoxes" label="在箱数" width="80" />
          <el-table-column prop="qtyPerBox" label="每箱件数" width="90" />
          <el-table-column label="拆箱转产品" width="230">
            <template #default="{ row }">
              <el-input-number
                v-model="convertCounts[row.id]"
                :min="0"
                size="small"
                style="width: 100px"
                :data-testid="`wms-stock-boxes-row-convert-count-${row.id}`"
              />
              <el-button
                size="small"
                type="primary"
                :loading="convertBusyId === row.id"
                :disabled="convertBusyId !== null"
                :data-testid="`wms-stock-boxes-row-convert-${row.id}`"
                @click="convertBox(row)"
                >拆箱转产品</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          箱库存只回尚有箱数的行；拆箱转产品按整箱扣减、件数（箱数 × 每箱件数）入产品库存同库位
          同批次（正品口径），转换错误原文在上方错误区呈现。
        </p>
      </el-tab-pane>
      <el-tab-pane label="库位库存" name="locations" data-testid="wms-stock-tab-locations">
        <template v-if="realMode">
          <el-form inline class="filter-form">
            <el-form-item label="客户">
              <el-select
                v-model="locQuery.customerId"
                data-testid="wms-stock-locations-customer-select"
                placeholder="全部客户"
                clearable
                style="width: 180px"
              >
                <el-option
                  v-for="c in customerOptions"
                  :key="c.id"
                  :label="`${c.name}（${c.code}）`"
                  :value="c.id"
                />
              </el-select>
            </el-form-item>
            <el-form-item label="产品">
              <el-select
                v-model="locQuery.productId"
                data-testid="wms-stock-locations-product-select"
                placeholder="全部产品"
                clearable
                style="width: 220px"
              >
                <el-option
                  v-for="p in productEntries"
                  :key="p.id"
                  :label="`${p.sku}（${p.name}）`"
                  :value="p.id"
                />
              </el-select>
            </el-form-item>
            <el-form-item label="库位">
              <el-select
                v-model="locQuery.locationId"
                data-testid="wms-stock-locations-location-select"
                placeholder="全部库位"
                clearable
                style="width: 200px"
              >
                <el-option
                  v-for="l in locationEntries"
                  :key="l.id"
                  :label="`${l.code}（${l.zoneCode}）`"
                  :value="l.id"
                />
              </el-select>
            </el-form-item>
            <el-form-item>
              <el-button
                type="primary"
                data-testid="wms-stock-locations-query"
                @click="queryLocationStockFromFirstPage"
                >查询</el-button
              >
            </el-form-item>
          </el-form>
          <el-alert
            v-if="locError"
            type="error"
            :closable="false"
            :title="locError"
            data-testid="wms-stock-locations-error"
            class="load-error"
          />
          <el-table :data="realLocationRows" border data-testid="wms-stock-locations-table">
            <el-table-column prop="locationCode" label="库位" width="140" />
            <el-table-column label="库区" width="170">
              <template #default="{ row }">
                {{
                  row.zoneCode
                    ? `${row.zoneCode}（${ZONE_TYPE_LABELS[row.zoneType ?? ''] ?? row.zoneType ?? ''}）`
                    : '—'
                }}
              </template>
            </el-table-column>
            <el-table-column prop="customerCode" label="客户" width="100" />
            <el-table-column prop="sku" label="SKU" min-width="170" />
            <el-table-column prop="batchNo" label="批次" width="110" />
            <el-table-column label="质量" width="80">
              <template #default="{ row }">
                {{ QUALITY_LABELS[row.quality] ?? row.quality }}
              </template>
            </el-table-column>
            <el-table-column prop="qtyTotal" label="总量" width="80" />
            <el-table-column prop="qtyAvailable" label="可用" width="80" />
            <el-table-column prop="qtyLocked" label="锁定" width="80" />
            <el-table-column prop="qtyInTransit" label="在途" width="80" />
          </el-table>
          <p class="note" data-testid="wms-stock-locations-total">
            共 {{ locTotal }} 行（账本行粒度：客户 × 产品 × 库位 × 批次 × 质量；每页 50 行，当前第
            {{ locPage }} 页）。
          </p>
          <el-pagination
            v-model:current-page="locPage"
            :page-size="50"
            :total="locTotal"
            layout="total, prev, pager, next"
            style="margin-top: 12px"
            data-testid="wms-stock-locations-pagination"
            @current-change="queryLocationStock"
          />
        </template>
        <el-table v-else :data="locationStock" border data-testid="wms-stock-locations-table">
          <el-table-column prop="locationCode" label="库位" width="150" />
          <el-table-column prop="zone" label="库区" width="180" />
          <el-table-column prop="sku" label="SKU" min-width="200" />
          <el-table-column prop="qty" label="数量" width="90" />
        </el-table>
      </el-tab-pane>
      <el-tab-pane label="库存流水" name="flows" data-testid="wms-stock-tab-flows">
        <template v-if="realMode">
          <el-form inline class="filter-form">
            <el-form-item label="产品">
              <el-select
                v-model="flowQuery.productId"
                data-testid="wms-stock-flows-product-select"
                placeholder="全部产品"
                clearable
                style="width: 220px"
              >
                <el-option
                  v-for="p in productEntries"
                  :key="p.id"
                  :label="`${p.sku}（${p.name}）`"
                  :value="p.id"
                />
              </el-select>
            </el-form-item>
            <el-form-item label="单据号">
              <el-input
                v-model="flowQuery.docNo"
                data-testid="wms-stock-flows-docno-input"
                placeholder="关联单据号"
                clearable
                style="width: 180px"
              />
            </el-form-item>
            <el-form-item label="类型">
              <el-select
                v-model="flowQuery.type"
                data-testid="wms-stock-flows-type-select"
                placeholder="全部类型"
                clearable
                style="width: 160px"
              >
                <el-option
                  v-for="opt in TX_TYPE_OPTIONS"
                  :key="opt.value"
                  :label="opt.label"
                  :value="opt.value"
                />
              </el-select>
            </el-form-item>
            <el-form-item>
              <el-button
                type="primary"
                data-testid="wms-stock-flows-query"
                @click="queryFlowsFromFirstPage"
                >查询</el-button
              >
            </el-form-item>
          </el-form>
          <el-alert
            v-if="flowError"
            type="error"
            :closable="false"
            :title="flowError"
            data-testid="wms-stock-flows-error"
            class="load-error"
          />
          <el-table :data="realFlowRows" border data-testid="wms-stock-flows-table">
            <el-table-column prop="id" label="流水号" width="90" />
            <el-table-column prop="sku" label="SKU" min-width="170" />
            <el-table-column label="类型" width="100">
              <template #default="{ row }">{{ TX_TYPE_LABELS[row.type] ?? row.type }}</template>
            </el-table-column>
            <el-table-column prop="docNo" label="关联单据" width="150" />
            <el-table-column label="总量变动" width="90">
              <template #default="{ row }">{{ signed(row.deltaTotal) }}</template>
            </el-table-column>
            <el-table-column label="可用变动" width="90">
              <template #default="{ row }">{{ signed(row.deltaAvailable) }}</template>
            </el-table-column>
            <el-table-column label="锁定变动" width="90">
              <template #default="{ row }">{{ signed(row.deltaLocked) }}</template>
            </el-table-column>
            <el-table-column label="变动后（总/可用/锁定）" width="170">
              <template #default="{ row }">
                {{ row.afterTotal }} / {{ row.afterAvailable }} / {{ row.afterLocked }}
              </template>
            </el-table-column>
            <el-table-column prop="operator" label="操作人" width="120" />
            <el-table-column label="时间（仓库时区）" width="170">
              <template #default="{ row }">
                {{ row.warehouseLocalTime?.replace('T', ' ') ?? '—' }}
              </template>
            </el-table-column>
          </el-table>
          <p class="note" data-testid="wms-stock-flows-total">
            共 {{ flowTotal }} 条（按发生时刻倒序；每页 50 条，当前第 {{ flowPage }} 页）。
          </p>
          <el-pagination
            v-model:current-page="flowPage"
            :page-size="50"
            :total="flowTotal"
            layout="total, prev, pager, next"
            style="margin-top: 12px"
            data-testid="wms-stock-flows-pagination"
            @current-change="queryFlows"
          />
        </template>
        <el-table v-else :data="MOCK_STOCK_FLOWS" border data-testid="wms-stock-flows-table">
          <el-table-column prop="id" label="流水号" width="100" />
          <el-table-column prop="sku" label="SKU" min-width="190" />
          <el-table-column prop="type" label="类型" width="90" />
          <el-table-column prop="qtyDelta" label="变动" width="90" />
          <el-table-column prop="locationCode" label="库位" width="120" />
          <el-table-column label="时间（仓库时区）" width="180">
            <template #default="{ row }">{{
              formatDateTimeInTimeZone(row.atIso, warehouseTz)
            }}</template>
          </el-table-column>
          <el-table-column prop="operator" label="操作人" width="120" />
          <el-table-column prop="refCode" label="关联单据" width="150" />
        </el-table>
      </el-tab-pane>
      <el-tab-pane label="库存调整" name="adjustments" data-testid="wms-stock-tab-adjustments">
        <el-form inline class="filter-form">
          <el-form-item label="库存行">
            <el-select
              v-model="adjustForm.inventoryId"
              data-testid="wms-stock-adjust-row-select"
              placeholder="选择库存行"
              style="width: 340px"
            >
              <el-option
                v-for="row in adjustRows"
                :key="row.id"
                :label="adjustRowLabel(row)"
                :value="row.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="调整量">
            <el-input-number
              v-model="adjustForm.delta"
              data-testid="wms-stock-adjust-delta-input"
              :step="1"
              placeholder="可正可负"
              style="width: 150px"
            />
          </el-form-item>
          <el-form-item label="单据号">
            <el-input
              v-model="adjustForm.docNo"
              data-testid="wms-stock-adjust-docno-input"
              placeholder="可选，省略时服务端生成"
              clearable
              style="width: 200px"
            />
          </el-form-item>
          <el-form-item>
            <el-button
              type="primary"
              data-testid="wms-stock-adjust-submit"
              @click="submitAdjustment"
              >提交调整</el-button
            >
          </el-form-item>
        </el-form>
        <el-alert
          v-if="adjustError"
          type="error"
          :closable="false"
          :title="adjustError"
          data-testid="wms-stock-adjust-error"
          class="load-error"
        />
        <p v-if="adjustResult" class="guide-panel" data-testid="wms-stock-adjust-result">
          {{ adjustResult }}
        </p>
        <el-form inline class="filter-form">
          <el-form-item v-if="realMode" label="产品">
            <el-select
              v-model="adjustQuery.productId"
              data-testid="wms-stock-adjustments-product-select"
              placeholder="全部产品"
              clearable
              style="width: 220px"
            >
              <el-option
                v-for="p in productEntries"
                :key="p.id"
                :label="`${p.sku}（${p.name}）`"
                :value="p.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="单据号">
            <el-input
              v-model="adjustQuery.docNo"
              data-testid="wms-stock-adjustments-docno-input"
              placeholder="调整单据号"
              clearable
              style="width: 180px"
            />
          </el-form-item>
          <el-form-item>
            <el-button
              type="primary"
              data-testid="wms-stock-adjustments-query"
              @click="queryAdjustmentsFromFirstPage"
              >查询调整记录</el-button
            >
          </el-form-item>
        </el-form>
        <el-alert
          v-if="adjustListError"
          type="error"
          :closable="false"
          :title="adjustListError"
          data-testid="wms-stock-adjustments-error"
          class="load-error"
        />
        <el-table
          :data="realMode ? realAdjustRecords : mockAdjustRecordsView"
          border
          data-testid="wms-stock-adjustments-table"
        >
          <el-table-column prop="id" label="流水号" width="90" />
          <el-table-column prop="sku" label="SKU" min-width="170" />
          <el-table-column prop="docNo" label="关联单据" width="170" />
          <el-table-column label="总量变动" width="90">
            <template #default="{ row }">{{ signed(row.deltaTotal) }}</template>
          </el-table-column>
          <el-table-column label="可用变动" width="90">
            <template #default="{ row }">{{ signed(row.deltaAvailable) }}</template>
          </el-table-column>
          <el-table-column label="变动后（总/可用/锁定）" width="170">
            <template #default="{ row }">
              {{ row.afterTotal }} / {{ row.afterAvailable }} / {{ row.afterLocked }}
            </template>
          </el-table-column>
          <el-table-column prop="operator" label="操作人" width="120" />
          <el-table-column label="时间（仓库时区）" width="170">
            <template #default="{ row }">
              {{ row.warehouseLocalTime?.replace('T', ' ') ?? '—' }}
            </template>
          </el-table-column>
        </el-table>
        <p v-if="realMode" class="note" data-testid="wms-stock-adjustments-total">
          共 {{ adjustTotal }} 条（调整记录 = 库存流水 type=ADJUST 子集，按发生时刻倒序；每页 50
          条，当前第 {{ adjustPage }} 页）。
        </p>
        <el-pagination
          v-if="realMode"
          v-model:current-page="adjustPage"
          :page-size="50"
          :total="adjustTotal"
          layout="total, prev, pager, next"
          style="margin-top: 12px"
          data-testid="wms-stock-adjustments-pagination"
          @current-change="queryAdjustments"
        />
        <p class="note">
          库存调整即时生效、流水留痕、不收费：调整量不可为 0；无流水的库存行（幽灵行）拒绝调整；
          负调整不得击穿可用量（锁定量不动）。守卫原文在上方错误区呈现。
        </p>
      </el-tab-pane>
      <el-tab-pane label="盘点单" name="stocktakes" data-testid="wms-stock-tab-stocktakes">
        <el-form inline class="filter-form">
          <el-form-item label="客户">
            <el-select
              v-model="startForm.customerId"
              data-testid="wms-stocktake-start-customer-select"
              placeholder="选择客户"
              style="width: 180px"
            >
              <el-option
                v-for="c in startCustomerOptions"
                :key="c.id"
                :label="c.code"
                :value="c.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="盘点范围">
            <el-select
              v-model="startForm.scopeType"
              data-testid="wms-stocktake-start-scope-select"
              style="width: 130px"
            >
              <el-option label="按产品" value="PRODUCT" />
              <el-option label="按库位" value="LOCATION" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="startForm.scopeType === 'PRODUCT'" label="产品">
            <el-select
              v-model="startForm.productId"
              data-testid="wms-stocktake-start-product-select"
              placeholder="选择产品"
              style="width: 200px"
            >
              <el-option
                v-for="p in startProductOptions"
                :key="p.id"
                :label="p.label"
                :value="p.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item v-if="startForm.scopeType === 'LOCATION'" label="库位">
            <el-select
              v-model="startForm.locationId"
              data-testid="wms-stocktake-start-location-select"
              placeholder="选择库位"
              style="width: 180px"
            >
              <el-option
                v-for="l in startLocationOptions"
                :key="l.id"
                :label="l.label"
                :value="l.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button
              type="primary"
              data-testid="wms-stocktake-start-submit"
              @click="submitStartStocktake"
              >发起盘点</el-button
            >
          </el-form-item>
        </el-form>
        <el-alert
          v-if="startError"
          type="error"
          :closable="false"
          :title="startError"
          data-testid="wms-stocktake-start-error"
          class="load-error"
        />
        <p v-if="startResult" class="note" data-testid="wms-stocktake-start-result">
          {{ startResult }}
        </p>
        <el-form inline class="filter-form">
          <el-form-item label="状态">
            <el-select
              v-model="stocktakeListQuery.status"
              data-testid="wms-stocktake-list-status-select"
              placeholder="全部状态"
              clearable
              style="width: 140px"
            >
              <el-option label="进行中" value="IN_PROGRESS" />
              <el-option label="已完成" value="COMPLETED" />
              <el-option label="已取消" value="CANCELLED" />
            </el-select>
          </el-form-item>
          <el-form-item label="范围">
            <el-select
              v-model="stocktakeListQuery.scopeType"
              data-testid="wms-stocktake-list-scope-select"
              placeholder="全部范围"
              clearable
              style="width: 130px"
            >
              <el-option label="按产品" value="PRODUCT" />
              <el-option label="按库位" value="LOCATION" />
            </el-select>
          </el-form-item>
          <el-form-item label="客户">
            <el-select
              v-model="stocktakeListQuery.customerId"
              data-testid="wms-stocktake-list-customer-select"
              placeholder="全部客户"
              clearable
              style="width: 160px"
            >
              <el-option
                v-for="c in startCustomerOptions"
                :key="c.id"
                :label="c.code"
                :value="c.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="创建时间">
            <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
            <div data-testid="wms-stocktake-list-created-range">
              <el-date-picker
                v-model="stocktakeCreatedRange"
                type="daterange"
                value-format="YYYY-MM-DD"
                range-separator="至"
                start-placeholder="创建起"
                end-placeholder="创建止"
              />
            </div>
          </el-form-item>
          <el-form-item>
            <el-button
              type="primary"
              data-testid="wms-stocktake-list-query"
              @click="searchStocktakeList"
              >查询列表</el-button
            >
          </el-form-item>
        </el-form>
        <el-alert
          v-if="stocktakeListError"
          type="error"
          :closable="false"
          :title="stocktakeListError"
          data-testid="wms-stocktake-list-error"
          class="load-error"
        />
        <el-table
          :data="stocktakeListRows"
          border
          empty-text="暂无盘点单"
          data-testid="wms-stocktake-list-table"
        >
          <el-table-column label="盘点单" width="100">
            <template #default="{ row }">#{{ row.id }}</template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              {{ STOCKTAKE_STATUS_LABELS[row.status] ?? row.status }}
            </template>
          </el-table-column>
          <el-table-column label="范围" width="90">
            <template #default="{ row }">
              {{ STOCKTAKE_SCOPE_LABELS[row.scopeType] ?? row.scopeType }}
            </template>
          </el-table-column>
          <el-table-column prop="customerCode" label="客户" width="110" />
          <el-table-column label="产品" min-width="150">
            <template #default="{ row }">{{ row.sku ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="库位" width="120">
            <template #default="{ row }">{{ row.locationCode ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="创建时间" width="170">
            <template #default="{ row }">
              {{ row.createdAtIso.replace('T', ' ').slice(0, 19) }}
            </template>
          </el-table-column>
          <el-table-column label="操作" width="90">
            <template #default="{ row }">
              <el-button
                size="small"
                :data-testid="`wms-stocktake-list-row-detail-${row.id}`"
                @click="openStocktakeFromList(row)"
                >查看</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <el-pagination
          v-model:current-page="stocktakeListPage"
          v-model:page-size="stocktakeListSize"
          :total="stocktakeListTotal"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          data-testid="wms-stocktake-list-pagination"
          style="margin-top: 10px"
          @current-change="loadStocktakeList"
          @size-change="onStocktakeListSizeChange"
        />
        <el-form inline class="filter-form">
          <el-form-item label="盘点单 ID">
            <el-input-number
              v-model="stocktakeIdInput"
              data-testid="wms-stocktake-id-input"
              :min="1"
              :step="1"
              placeholder="盘点单 ID"
              style="width: 180px"
            />
          </el-form-item>
          <el-form-item>
            <el-button
              type="primary"
              data-testid="wms-stocktake-query"
              @click="() => queryStocktake()"
              >查询盘点单</el-button
            >
          </el-form-item>
          <span class="note"
            >也可按 ID 直查详情（单头 + 全部盘点行留痕）；上方列表行「查看」同达。</span
          >
        </el-form>
        <el-alert
          v-if="stocktakeError"
          type="error"
          :closable="false"
          :title="stocktakeError"
          data-testid="wms-stocktake-error"
          class="load-error"
        />
        <template v-if="stocktakeDetail">
          <el-descriptions :column="3" border data-testid="wms-stocktake-detail">
            <el-descriptions-item label="盘点单 ID">{{ stocktakeDetail.id }}</el-descriptions-item>
            <el-descriptions-item label="状态">
              {{ STOCKTAKE_STATUS_LABELS[stocktakeDetail.status] ?? stocktakeDetail.status }}
            </el-descriptions-item>
            <el-descriptions-item label="范围">
              {{ STOCKTAKE_SCOPE_LABELS[stocktakeDetail.scopeType] ?? stocktakeDetail.scopeType }}
            </el-descriptions-item>
            <el-descriptions-item label="客户">{{
              stocktakeDetail.customerCode
            }}</el-descriptions-item>
            <el-descriptions-item label="仓库">{{
              stocktakeDetail.warehouseCode
            }}</el-descriptions-item>
            <el-descriptions-item label="产品">{{
              stocktakeDetail.sku ?? '—'
            }}</el-descriptions-item>
            <el-descriptions-item label="库位">
              {{ stocktakeDetail.locationCode ?? '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="创建时间">
              {{ stocktakeDetail.createdAtIso.replace('T', ' ').slice(0, 19) }}
            </el-descriptions-item>
          </el-descriptions>
          <el-table
            :data="stocktakeDetail.lines"
            border
            data-testid="wms-stocktake-lines-table"
            style="margin-top: 12px"
          >
            <el-table-column prop="inventoryId" label="库存行 ID" width="110" />
            <el-table-column prop="bookQty" label="账面数" width="100" />
            <el-table-column label="实盘数" width="160">
              <template #default="{ row }">
                <el-input-number
                  v-if="stocktakeDetail.status === 'IN_PROGRESS'"
                  v-model="countedInputs[row.inventoryId]"
                  :data-testid="`wms-stocktake-counted-input-${row.inventoryId}`"
                  :min="0"
                  :step="1"
                  placeholder="实盘数"
                  style="width: 130px"
                />
                <template v-else>{{ row.countedQty ?? '—' }}</template>
              </template>
            </el-table-column>
            <el-table-column label="差异（实盘 − 账面）" width="150">
              <template #default="{ row }">
                {{ row.diffQty === null ? '—' : signed(row.diffQty) }}
              </template>
            </el-table-column>
          </el-table>
          <div v-if="stocktakeDetail.status === 'IN_PROGRESS'" style="margin-top: 12px">
            <el-button
              type="primary"
              data-testid="wms-stocktake-submit"
              @click="submitStocktakeAction"
              >提交盘点</el-button
            >
            <el-button data-testid="wms-stocktake-cancel" @click="cancelStocktakeAction"
              >取消盘点</el-button
            >
            <span class="note">
              提交即落账：全行实盘必填，差异即时落账（盘亏 / 盘盈流水，单据号 ST-{{
                stocktakeDetail.id
              }}）；取消则解冻不落账。
            </span>
          </div>
          <p v-if="stocktakeActionResult" class="note" data-testid="wms-stocktake-action-result">
            {{ stocktakeActionResult }}
          </p>
          <p class="note">
            盘点行留痕：账面数为盘点开始时点的总量快照；实盘数 / 差异在提交盘点时落账，
            进行中的盘点单提交前实盘与差异为空。提交即落账、无独立审核 / 过账环节；盘亏
            超过可用量（部分被锁定占用）时后端拒绝提交并提示先处理锁定单据，原文在上方
            错误区呈现，本页不另行推演。发起后以新单 ID 回读详情，上方列表同步刷新 （新单按 id
            降序居首）。
          </p>
        </template>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
}
.filter-form {
  margin-bottom: 4px;
}
.filter-form .note {
  margin-top: 0;
  line-height: 32px;
}
.load-error {
  margin-bottom: 12px;
}
.guide-panel {
  border: 1px solid var(--fs-border);
  border-left: 4px solid var(--fs-navy-600);
  background: var(--fs-surface-muted, #f5f7fa);
  padding: 10px 14px;
  margin-bottom: 12px;
}
.guide-title {
  margin: 0 0 4px;
  font-weight: 600;
}
.guide-detail {
  margin: 0 0 4px;
  color: var(--fs-text-secondary);
  font-size: 13px;
}
.guide-next {
  margin: 0;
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
