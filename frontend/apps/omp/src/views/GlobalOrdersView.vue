<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import {
  claimFromDto,
  claimStatusLabel,
  GLOBAL_ORDER_STATUS_OPTIONS,
  getApiClient,
  getOmpGlobalOrder,
  globalOrderRowFromDto,
  getOmpClaim,
  globalOrderRows,
  isRealApiMode,
  listOmpClaims,
  listOmpGlobalOrders,
  listOmpCustomers,
  listOmpWarehouses,
  MOCK_CLAIMS,
  MOCK_RETURNS,
  MOCK_WORK_TICKETS,
  workTicketCategoryLabel,
  workTicketStatusLabel,
  queryMockClaims,
  statusLabel,
  type ClaimRecord,
  type GlobalOrderKind,
  type GlobalOrderRow,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadClaimDirectoriesSeq = useRequestSeq()
const loadClaimsSeq = useRequestSeq()
const openClaimDetailSeq = useRequestSeq()
const loadClaimsPageSeq = useRequestSeq()
const loadGlobalSeq = useRequestSeq()
const openGlobalDetailSeq = useRequestSeq()

/**
 * #35 全局订单监管：跨客户只读列表 + 详情时间线列（无任何写操作入口）。
 * 到货通知单/一件代发出库走 shared 全局聚合；退件用种子映射同一行结构；
 * 深挖三十六轮工单实体立项（backend §156）后工单页签接 kind=TICKET
 * 真实行（状态/类别/关联单号/标题），空态销项，工作面在工单监管页。
 *
 * 入库认领监管页（盘点 A25，契约 OMP v1.0.38，后端 §95）：此前认领页签
 * 只有 mock 种子映射（OMP 无认领读面，TC-WP10-001 残腿黑盒不可达）。
 * 本包接租户维度认领读面——状态/客户/仓库/单号或跟踪号筛选 + 服务端
 * 分页（page 0 起、size 1~200）+ 详情（暂存落点/失效日期/转单号/图片）；
 * real 客户/仓库筛选经目录选择下发数值 ID、行代码目录回填；mock 本地
 * 集合执行同筛选/分页语义（queryMockClaims）。只读监管，认领/转单作业
 * 在 WMS/OMS。
 */
const props = defineProps<{
  tab: 'arrival' | 'outbound' | 'stocking' | 'returns' | 'claims' | 'workorders'
}>()

const TITLES: Record<typeof props.tab, string> = {
  arrival: '到货通知单',
  outbound: '一件代发出库',
  stocking: '备货中转出库',
  returns: '退件',
  claims: '入库认领',
  workorders: '工单',
}

const mockRows = computed<GlobalOrderRow[]>(() => {
  const all = globalOrderRows()
  switch (props.tab) {
    case 'arrival':
      return all.filter((r) => r.kind === 'INBOUND')
    case 'outbound':
      return all.filter((r) => r.kind === 'OUTBOUND')
    case 'returns':
      return MOCK_RETURNS.map((r) => ({
        kind: 'INBOUND' as const,
        code: r.code,
        customerCode: r.customerCode,
        warehouseCode: r.warehouseCode,
        statusLabel: statusLabel('returnOrder', r.status),
        createdAtIso: r.arrivedAtIso ?? '',
      }))
    case 'workorders':
      return MOCK_WORK_TICKETS.map((t) => ({
        kind: 'INBOUND' as const,
        id: t.id,
        code: t.docNo,
        customerCode: t.customerCode,
        warehouseCode: t.warehouseCode ?? '—',
        statusLabel: workTicketStatusLabel(t.status),
        secondaryStatusLabel: workTicketCategoryLabel(t.category),
        trackingNo: t.relatedDocNo,
        routingTrace: t.title,
        createdAtIso: t.createdAt ?? '',
      }))
    default:
      return []
  }
})

const detail = ref<GlobalOrderRow | null>(null)
const detailVisible = ref(false)
async function openDetail(row: GlobalOrderRow) {
  const isCurrent = openGlobalDetailSeq.begin()
  detail.value = row
  detailVisible.value = true
  const kind = TAB_KIND[props.tab]
  if (!isRealApiMode() || !kind || row.id === undefined) return
  try {
    const dto = await getOmpGlobalOrder(getApiClient(), kind, row.id)
    if (!isCurrent()) return
    detail.value = globalOrderRowFromDto(dto)
    globalError.value = ''
  } catch (error) {
    if (!isCurrent()) return
    globalError.value = `单据详情回读失败：${pageErrorText(error)}`
  }
}

// --- 全局订单五页签（深挖三十五轮四页签 + 三十六轮工单，契约 OMP
// v1.0.60/v1.0.61，backend §155/§156）------------------------------------
// 到货/一件代发/备货中转/退件/工单 real 走统一监管面（筛选+服务端分页+
// 详情回读），演示数据不再呈现；mock 本地集合执行同筛选/分页语义。
const TAB_KIND: Partial<Record<typeof props.tab, GlobalOrderKind>> = {
  arrival: 'ARRIVAL',
  outbound: 'OUTBOUND',
  stocking: 'STOCKING',
  returns: 'RETURNS',
  workorders: 'TICKET',
}
const globalFilter = reactive({ status: '', customer: '', warehouse: '', keyword: '' })
const globalPage = ref(1)
const globalPageSize = ref(10)
const globalTotal = ref(0)
const globalRows = ref<GlobalOrderRow[]>([])
const globalError = ref('')
const globalStatusOptions = computed(() => {
  const kind = TAB_KIND[props.tab]
  if (!kind) return []
  if (isRealApiMode()) return GLOBAL_ORDER_STATUS_OPTIONS[kind]
  return [...new Set(mockRows.value.map((r) => r.statusLabel))].map((label) => ({
    value: label,
    label,
  }))
})
const rows = computed<GlobalOrderRow[]>(() => {
  if (isRealApiMode()) return globalRows.value
  const kw = globalFilter.keyword.trim().toLowerCase()
  const filtered = mockRows.value.filter(
    (r) =>
      (!globalFilter.status || r.statusLabel === globalFilter.status) &&
      (!globalFilter.customer || r.customerCode === globalFilter.customer) &&
      (!globalFilter.warehouse || r.warehouseCode === globalFilter.warehouse) &&
      (!kw || r.code.toLowerCase().includes(kw)),
  )
  const start = (globalPage.value - 1) * globalPageSize.value
  return filtered.slice(start, start + globalPageSize.value)
})
const displayTotal = computed(() => {
  if (isRealApiMode()) return globalTotal.value
  const kw = globalFilter.keyword.trim().toLowerCase()
  return mockRows.value.filter(
    (r) =>
      (!globalFilter.status || r.statusLabel === globalFilter.status) &&
      (!globalFilter.customer || r.customerCode === globalFilter.customer) &&
      (!globalFilter.warehouse || r.warehouseCode === globalFilter.warehouse) &&
      (!kw || r.code.toLowerCase().includes(kw)),
  ).length
})

async function loadGlobal() {
  const isCurrent = loadGlobalSeq.begin()
  const kind = TAB_KIND[props.tab]
  if (!kind || !isRealApiMode()) return
  try {
    const pageDto = await listOmpGlobalOrders(getApiClient(), {
      kind,
      status: globalFilter.status || undefined,
      customerId: globalFilter.customer ? Number(globalFilter.customer) : undefined,
      warehouseId: globalFilter.warehouse ? Number(globalFilter.warehouse) : undefined,
      keyword: globalFilter.keyword.trim() || undefined,
      page: globalPage.value - 1,
      size: globalPageSize.value,
    })
    if (!isCurrent()) return
    globalRows.value = pageDto.items.map(globalOrderRowFromDto)
    globalTotal.value = pageDto.total
    globalError.value = ''
  } catch (error) {
    if (!isCurrent()) return
    globalError.value = `全局订单列表回读失败：${pageErrorText(error)}`
  }
}
function queryGlobal() {
  globalPage.value = 1
  void loadGlobal()
}
function resetGlobalFilter() {
  globalFilter.status = ''
  globalFilter.customer = ''
  globalFilter.warehouse = ''
  globalFilter.keyword = ''
  queryGlobal()
}
async function loadGlobalPage() {
  await loadClaimDirectories()
  await loadGlobal()
}

// --- 入库认领监管（A25） ------------------------------------------------------
const realMode = isRealApiMode()
const isClaims = computed(() => props.tab === 'claims')

const CLAIM_STATUS_OPTIONS = [
  { value: 'PENDING_CLAIM', label: '待认领' },
  { value: 'CLAIMED', label: '已认领' },
  { value: 'CONVERTED', label: '已转单' },
  { value: 'EXPIRED', label: '已到期' },
]

interface DirectoryOption {
  /** real = 数值 ID 串；mock = 代码（筛选值与数据源同口径） */
  value: string
  label: string
}
const customerOptions = ref<DirectoryOption[]>([])
const warehouseOptions = ref<DirectoryOption[]>([])
const customerCodeById = ref(new Map<number, string>())
const warehouseCodeById = ref(new Map<number, string>())

const claimFilter = reactive({ status: '', customer: '', warehouse: '', keyword: '' })
const claimPage = ref(1)
const claimPageSize = ref(10)
const claimTotal = ref(0)
const claimRows = ref<ClaimRecord[]>([])
const claimError = ref('')
/** 深挖二十二轮：客户/仓库目录失败独立收集落认领错误区，成对拆独立 catch、刷新保留旧目录 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}

const claimDetail = ref<ClaimRecord | null>(null)
const claimDetailVisible = ref(false)

function errText(error: unknown): string {
  return pageErrorText(error)
}

async function loadClaimDirectories() {
  const isCurrentLoadClaimDirectories = loadClaimDirectoriesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) {
    const codes = isClaims.value
      ? MOCK_CLAIMS.map((c) => ({ customer: c.customerCode, warehouse: c.warehouseCode }))
      : mockRows.value.map((r) => ({ customer: r.customerCode, warehouse: r.warehouseCode }))
    customerOptions.value = [...new Set(codes.map((c) => c.customer).filter(Boolean))].map(
      (code) => ({ value: code as string, label: code as string }),
    )
    warehouseOptions.value = [...new Set(codes.map((c) => c.warehouse))].map((code) => ({
      value: code,
      label: code,
    }))
    return
  }
  const [customers, warehouses] = await Promise.all([
    listOmpCustomers(getApiClient()).catch((error: unknown) => {
      setDirectoryError('customers', `客户目录加载失败：${errText(error)}`)
      return null
    }),
    listOmpWarehouses(getApiClient()).catch((error: unknown) => {
      setDirectoryError('warehouses', `仓库目录加载失败：${errText(error)}`)
      return null
    }),
  ])
  if (!isCurrentLoadClaimDirectories()) return
  if (customers) {
    customerCodeById.value = new Map(customers.map((c) => [c.id, c.code]))
    customerOptions.value = customers.map((c) => ({
      value: String(c.id),
      label: `${c.name}（${c.code}）`,
    }))
    setDirectoryError('customers', null)
  }
  if (warehouses) {
    warehouseCodeById.value = new Map(warehouses.map((w) => [w.id, w.code]))
    warehouseOptions.value = warehouses.map((w) => ({
      value: String(w.id),
      label: `${w.name}（${w.code}）`,
    }))
    setDirectoryError('warehouses', null)
  }
}

async function loadClaims() {
  const isCurrentLoadClaims = loadClaimsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) {
    const pageDto = queryMockClaims(
      MOCK_CLAIMS,
      {
        status: claimFilter.status || undefined,
        customerCode: claimFilter.customer || undefined,
        warehouseCode: claimFilter.warehouse || undefined,
        keyword: claimFilter.keyword.trim() || undefined,
      },
      claimPage.value - 1,
      claimPageSize.value,
    )
    claimRows.value = pageDto.items
    claimTotal.value = pageDto.total
    claimError.value = ''
    return
  }
  try {
    const pageDto = await listOmpClaims(getApiClient(), {
      status: claimFilter.status || undefined,
      customerId: claimFilter.customer ? Number(claimFilter.customer) : undefined,
      warehouseId: claimFilter.warehouse ? Number(claimFilter.warehouse) : undefined,
      keyword: claimFilter.keyword.trim() || undefined,
      page: claimPage.value - 1,
      size: claimPageSize.value,
    })
    if (!isCurrentLoadClaims()) return
    claimRows.value = pageDto.items.map((dto) =>
      claimFromDto(dto, {
        customerCodeById: customerCodeById.value,
        warehouseCodeById: warehouseCodeById.value,
      }),
    )
    claimTotal.value = pageDto.total
    claimError.value = ''
  } catch (error) {
    if (!isCurrentLoadClaims()) return
    claimError.value = `认领单列表回读失败：${errText(error)}`
  }
}

function queryClaims() {
  claimPage.value = 1
  void loadClaims()
}

function resetClaimFilter() {
  claimFilter.status = ''
  claimFilter.customer = ''
  claimFilter.warehouse = ''
  claimFilter.keyword = ''
  queryClaims()
}

async function openClaimDetail(row: ClaimRecord) {
  const isCurrentOpenClaimDetail = openClaimDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  claimDetail.value = row
  claimDetailVisible.value = true
  if (!realMode || row.id === undefined) return
  try {
    const dto = await getOmpClaim(getApiClient(), row.id)
    if (!isCurrentOpenClaimDetail()) return
    claimDetail.value = claimFromDto(dto, {
      customerCodeById: customerCodeById.value,
      warehouseCodeById: warehouseCodeById.value,
    })
    claimError.value = ''
  } catch (error) {
    if (!isCurrentOpenClaimDetail()) return
    claimError.value = `认领单详情回读失败：${errText(error)}`
  }
}

async function loadClaimsPage() {
  const isCurrentLoadClaimsPage = loadClaimsPageSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  await loadClaimDirectories()
  if (!isCurrentLoadClaimsPage()) return
  await loadClaims()
  if (!isCurrentLoadClaimsPage()) return
}
onMounted(() => {
  if (isClaims.value) void loadClaimsPage()
  else void loadGlobalPage()
})
// 深挖二十八轮：父级切到认领页签时加载（此前仅 onMounted，切换后空白）
watch(
  () => props.tab,
  (tab) => {
    globalFilter.status = ''
    globalFilter.customer = ''
    globalFilter.warehouse = ''
    globalFilter.keyword = ''
    globalPage.value = 1
    if (tab === 'claims') void loadClaimsPage()
    else void loadGlobalPage()
  },
)
</script>

<template>
  <div>
    <h2>全局订单 · {{ TITLES[props.tab] }}（只读监管）</h2>

    <!-- 入库认领监管（A25）：筛选/分页/详情，real 服务端分页、mock 同语义 -->
    <template v-if="isClaims">
      <el-form inline class="filter-form">
        <el-form-item label="状态">
          <el-select
            v-model="claimFilter.status"
            clearable
            placeholder="全部状态"
            data-testid="omp-claims-filter-status"
            style="width: 150px"
          >
            <el-option
              v-for="option in CLAIM_STATUS_OPTIONS"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="客户">
          <el-select
            v-model="claimFilter.customer"
            clearable
            placeholder="全部客户"
            data-testid="omp-claims-filter-customer"
            style="width: 200px"
          >
            <el-option
              v-for="option in customerOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="仓库">
          <el-select
            v-model="claimFilter.warehouse"
            clearable
            placeholder="全部仓库"
            data-testid="omp-claims-filter-warehouse"
            style="width: 200px"
          >
            <el-option
              v-for="option in warehouseOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="单号/跟踪号">
          <el-input
            v-model="claimFilter.keyword"
            clearable
            placeholder="子串搜索"
            data-testid="omp-claims-filter-keyword"
            style="width: 190px"
          />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" data-testid="omp-claims-query" @click="queryClaims"
            >查询</el-button
          >
          <el-button data-testid="omp-claims-reset" @click="resetClaimFilter">重置</el-button>
        </el-form-item>
      </el-form>
      <el-alert
        v-if="claimError || directoryError"
        type="error"
        :closable="false"
        :title="[claimError, directoryError].filter(Boolean).join('；')"
        data-testid="omp-claims-error"
        class="load-error"
      />
      <el-table :data="claimRows" border data-testid="omp-claims-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="code" label="认领单号" min-width="160" / empty-text="暂无符合条件的数据">
        <el-table-column prop="trackingNo" label="跟踪号" min-width="180" / empty-text="暂无符合条件的数据">
        <el-table-column prop="opType" label="操作类型" width="100" / empty-text="暂无符合条件的数据">
        <el-table-column label="客户" width="120" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ row.customerCode ?? '（未认领）' }}</template>
        </el-table-column>
        <el-table-column prop="warehouseCode" label="仓库" width="130" / empty-text="暂无符合条件的数据">
        <el-table-column prop="stagingLocationCode" label="暂存库位" width="140" / empty-text="暂无符合条件的数据">
        <el-table-column prop="expiryDate" label="失效日期" width="120" / empty-text="暂无符合条件的数据">
        <el-table-column label="状态" width="100" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ claimStatusLabel(row.status) }}</template>
        </el-table-column>
        <el-table-column prop="createdDate" label="创建日期" width="120" / empty-text="暂无符合条件的数据">
        <el-table-column label="操作" width="100" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            <el-button
              size="small"
              :data-testid="`omp-claims-row-view-${row.code}`"
              @click="openClaimDetail(row)"
              >详情</el-button
            >
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-if="claimRows.length === 0" description="暂无认领单（筛选无命中）" />
      <el-pagination
        v-model:current-page="claimPage"
        v-model:page-size="claimPageSize"
        :total="claimTotal"
        :page-sizes="[10, 20, 50]"
        layout="total, sizes, prev, pager, next"
        data-testid="omp-claims-pagination"
        class="pagination"
        @current-change="loadClaims"
        @size-change="queryClaims"
      />
      <p class="note">
        只读监管：失效日期为建单日 +30 天单字段（三端同显）；到期件落异常区虚拟库位。认领/转单作业在
        WMS/OMS。
      </p>

      <el-dialog
        v-model="claimDetailVisible"
        title="认领单详情（只读）"
        width="620px"
        data-testid="omp-claims-detail-dialog"
      >
        <el-descriptions v-if="claimDetail" :column="2" border>
          <el-descriptions-item label="认领单号">{{ claimDetail.code }}</el-descriptions-item>
          <el-descriptions-item label="状态">{{
            claimStatusLabel(claimDetail.status)
          }}</el-descriptions-item>
          <el-descriptions-item label="跟踪号">{{ claimDetail.trackingNo }}</el-descriptions-item>
          <el-descriptions-item label="操作类型">{{ claimDetail.opType }}</el-descriptions-item>
          <el-descriptions-item label="客户">{{
            claimDetail.customerCode ?? '（未认领）'
          }}</el-descriptions-item>
          <el-descriptions-item label="仓库">{{ claimDetail.warehouseCode }}</el-descriptions-item>
          <el-descriptions-item label="暂存库位">{{
            claimDetail.stagingLocationCode
          }}</el-descriptions-item>
          <el-descriptions-item label="失效日期">{{ claimDetail.expiryDate }}</el-descriptions-item>
          <el-descriptions-item label="创建日期">{{
            claimDetail.createdDate
          }}</el-descriptions-item>
          <el-descriptions-item label="图片">{{ claimDetail.imageCount }} 张</el-descriptions-item>
          <el-descriptions-item v-if="claimDetail.convertedDocNo" label="转入库单号">{{
            claimDetail.convertedDocNo
          }}</el-descriptions-item>
          <el-descriptions-item v-if="claimDetail.abnormalLocationCode" label="异常区落点">{{
            claimDetail.abnormalLocationCode
          }}</el-descriptions-item>
          <el-descriptions-item v-if="claimDetail.expiredAtIso" label="到期时刻">{{
            claimDetail.expiredAtIso
          }}</el-descriptions-item>
          <el-descriptions-item label="备注" :span="2">{{
            claimDetail.remark || '—'
          }}</el-descriptions-item>
        </el-descriptions>
      </el-dialog>
    </template>

    <template v-else>
      <el-alert
        v-if="realMode"
        type="info"
        :closable="false"
        style="margin-bottom: 12px"
        title="本页签已接通真实服务：跨客户只读监管，筛选与分页以服务端为准。"
        data-testid="omp-global-orders-real-note"
      />
      <el-alert
        v-if="props.tab === 'workorders'"
        type="info"
        :closable="false"
        style="margin-bottom: 12px"
        title="工单已接通真实服务：本页签只读监管（状态/类别/关联单号/标题），代建/分派/回复/流转在工单监管页。"
        data-testid="omp-global-orders-workorders-note"
      />
      <el-button
        v-if="props.tab === 'workorders'"
        type="primary"
        style="margin-bottom: 12px"
        data-testid="omp-global-orders-tickets-manage"
        @click="$router.push('/orders/tickets')"
      >
        工单监管（代建/分派/回复）
      </el-button>
      <el-form inline class="filter-form">
        <el-form-item label="状态">
          <el-select
            v-model="globalFilter.status"
            clearable
            placeholder="全部状态"
            data-testid="omp-global-orders-filter-status"
            style="width: 170px"
          >
            <el-option
              v-for="option in globalStatusOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="客户">
          <el-select
            v-model="globalFilter.customer"
            clearable
            placeholder="全部客户"
            data-testid="omp-global-orders-filter-customer"
            style="width: 200px"
          >
            <el-option
              v-for="option in customerOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="仓库">
          <el-select
            v-model="globalFilter.warehouse"
            clearable
            placeholder="全部仓库"
            data-testid="omp-global-orders-filter-warehouse"
            style="width: 200px"
          >
            <el-option
              v-for="option in warehouseOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item :label="props.tab === 'workorders' ? '单号/标题' : '单号/跟踪号'">
          <el-input
            v-model="globalFilter.keyword"
            clearable
            placeholder="子串搜索"
            data-testid="omp-global-orders-filter-keyword"
            style="width: 190px"
          />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" data-testid="omp-global-orders-query" @click="queryGlobal"
            >查询</el-button
          >
          <el-button data-testid="omp-global-orders-reset" @click="resetGlobalFilter"
            >重置</el-button
          >
        </el-form-item>
      </el-form>
      <el-alert
        v-if="globalError || directoryError"
        type="error"
        :closable="false"
        :title="[globalError, directoryError].filter(Boolean).join('；')"
        data-testid="omp-global-orders-error"
        class="load-error"
      />
      <el-table :data="rows" border data-testid="omp-global-orders-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="code" label="单号" min-width="180" / empty-text="暂无符合条件的数据">
        <el-table-column
          :label="props.tab === 'workorders' ? '关联单号' : '跟踪号'"
          min-width="160" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ row.trackingNo || '—' }}</template>
        </el-table-column>
        <el-table-column prop="customerCode" label="客户" width="130" / empty-text="暂无符合条件的数据">
        <el-table-column prop="warehouseCode" label="仓库" width="140" / empty-text="暂无符合条件的数据">
        <el-table-column label="状态" width="190" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            {{ row.statusLabel
            }}<span v-if="row.secondaryStatusLabel"
              >（{{ props.tab === 'workorders' ? '类别' : '仓内' }}：{{
                row.secondaryStatusLabel
              }}）</span
            >
          </template>
        </el-table-column>
        <el-table-column prop="createdAtIso" label="创建时间" min-width="180" / empty-text="暂无符合条件的数据">
        <el-table-column label="操作" width="100" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            <el-button
              size="small"
              :data-testid="`omp-global-orders-row-view-${row.code}`"
              @click="openDetail(row)"
              >详情</el-button
            >
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-if="rows.length === 0" description="暂无数据（筛选无命中）" />
      <el-pagination
        v-model:current-page="globalPage"
        v-model:page-size="globalPageSize"
        :total="displayTotal"
        :page-sizes="[10, 20, 50]"
        layout="total, sizes, prev, pager, next"
        data-testid="omp-global-orders-pagination"
        class="pagination"
        @current-change="loadGlobal"
        @size-change="queryGlobal"
      />

      <el-dialog
        v-model="detailVisible"
        title="单据详情（只读）"
        width="560px"
        data-testid="omp-global-orders-dialog"
      >
        <template v-if="detail">
          <p>{{ detail.code }} · {{ detail.customerCode }} · {{ detail.warehouseCode }}</p>
          <p v-if="detail.trackingNo">
            {{ props.tab === 'workorders' ? '关联单号' : '跟踪号' }}：{{ detail.trackingNo }}
          </p>
          <p v-if="detail.routingTrace" data-testid="omp-global-orders-routing-trace">
            <template v-if="props.tab === 'workorders'"
              >工单标题：{{ detail.routingTrace }}</template
            >
            <template v-else>
              选仓留痕：{{ detail.routingCarrier }} zone {{ detail.routingZone }} ·
              {{ detail.routingTrace }}
            </template>
          </p>
          <el-timeline>
            <el-timeline-item :timestamp="detail.createdAtIso">创建</el-timeline-item>
            <el-timeline-item timestamp="当前">
              当前状态：{{ detail.statusLabel
              }}<span v-if="detail.secondaryStatusLabel">
                （{{ props.tab === 'workorders' ? '类别' : '仓内' }}：{{
                  detail.secondaryStatusLabel
                }}）</span
              >
            </el-timeline-item>
          </el-timeline>
        </template>
      </el-dialog>
    </template>
  </div>
</template>

<style scoped>
.filter-form {
  margin-bottom: 4px;
}
.load-error {
  margin-bottom: 12px;
}
.pagination {
  margin-top: 12px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
