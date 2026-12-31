<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  dispositionStateNameOf,
  exceptionQueueItemFromDto,
  formatDateTimeInTimeZone,
  getApiClient,
  getOmsExceptionParcelDetail,
  getOmsExceptionParcelLocal,
  isRealApiMode,
  listOmsBusinessWarehouses,
  listOmsDispositionStates,
  listOmsExceptionParcels,
  listOmsExceptionParcelsLocal,
  listOmsProducts,
  MOCK_EXCEPTION_PARCELS,
  MOCK_OMS_DISPOSITION_STATES,
  omsExceptionDetailToRecord,
  type ExceptionParcelRecord,
  type ExceptionQueueRow,
  type OmsBusinessWarehouseDto,
  type OmsDispositionStateDto,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadDispositionStatesSeq = useRequestSeq()
const loadBusinessWarehousesSeq = useRequestSeq()
const ensureProductDirectorySeq = useRequestSeq()
const loadListSeq = useRequestSeq()
const openDetailSeq = useRequestSeq()

/**
 * 异常件（OMS 客户只读视图）：规格 §10.1「异常件（破损/缺货）」行——WMS
 * 异常件队列 + OMS 可见。现场登记异常件此前只有 WMS 面，OMS 异常件只读页
 * 接线包（2026-12-10，契约 OMS v1.0.16，后端 backend/README §60）补客户腿：
 * - 列表 GET /api/oms/exception-parcels 客户维度服务端分页：范围由 account
 *   归属客户在服务端定死（不自报 customerId），只回现场登记件
 *   （source=SITE_PARCEL；认领/收货差异走各自既有面、不在此重复汇集），
 *   无主件不对任何客户可见；筛选四件（状态/类型/仓库/创建时间窗）参数与
 *   契约逐项对齐、服务端执行；
 * - 详情 GET /api/oms/exception-parcels/{id}：单据本体 + 物理落点
 *   （locationCode / defectiveLocationCode）+ 全部处置留痕时间线，他人/
 *   无主/不存在回 404 不泄露存在性；
 * - 本页纯只读、无任何写动作：处置确认/转认领/销毁审批由仓库在 WMS
 *   异常件队列处理，页面以注记如实指引去向、不放假按钮。
 * mock 模式同语义保形：本地规则按当前演示客户定界（他人件/无主件不
 * 出现）、同筛选/分页口径、详情定界未命中同 404 文案。
 * 关闭去向（dispositionCode）名称解析（OMS 异常件页状态名解析接线包
 * 2026-12-10，契约 OMS v1.0.17，后端 §61）：real 模式回读 OMS 处置状态
 * 配置只读面 GET /api/oms/disposition-states?scope=EXCEPTION_PARCEL 按
 * code 解析名称，内置四态与自定义态统一路径（§36 的内置种子名呈现辅助
 * 自此退役）；mock 模式由本地配置集 MOCK_OMS_DISPOSITION_STATES 同形供数
 * （含演示自定义态）。回读失败或代码不在集内时回落代码原文呈现，不空白、
 * 不臆造名称；停用态照常入集解析（历史单据去向不断链）。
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
// 呈现口径（标签映射与 WMS 异常件页同源；状态原文不硬套，未登记值回落原文）
// ---------------------------------------------------------------------------

const TYPE_LABELS: Record<string, string> = { DAMAGED: '破损', SHORTAGE: '缺货' }
const STATUS_LABELS: Record<string, string> = {
  PENDING: '待处理',
  DESTRUCTION_PENDING: '销毁待审批',
  CLOSED: '已关闭',
}
const ACTION_LABELS: Record<string, string> = {
  REGISTER: '登记',
  MOVE_TO_ABNORMAL_ZONE: '移入异常区',
  CONVERT_TO_CLAIM: '转认领',
  CONFIRM_DISPOSITION: '确认处置',
  REQUEST_DESTRUCTION: '申请销毁',
  APPROVE_DESTRUCTION: '销毁审批通过',
  REJECT_DESTRUCTION: '销毁审批驳回',
}
const STATUS_OPTIONS = ['PENDING', 'DESTRUCTION_PENDING', 'CLOSED']
const TYPE_OPTIONS = ['DAMAGED', 'SHORTAGE']

/**
 * 关闭去向名称解析集：real 模式挂载时回读 OMS 配置只读面
 * （?scope=EXCEPTION_PARCEL）填充；mock 模式以本地配置集同形供数。
 * 内置态与自定义态统一经 dispositionStateNameOf 解析；回读失败置空集、
 * 代码不在集内同样回落代码原文（dispositionText），不空白、不臆造。
 */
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
  realMode ? [] : [...MOCK_OMS_DISPOSITION_STATES],
)

async function loadDispositionStates() {
  const isCurrentLoadDispositionStates = loadDispositionStatesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    dispositionStates.value = await listOmsDispositionStates(getApiClient(), 'EXCEPTION_PARCEL')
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
// 筛选与分页（四件与契约逐项对齐；页码页面 1 起、下发 0 起）
// ---------------------------------------------------------------------------

const filterStatus = ref('')
const filterType = ref('')
const filterWarehouseId = ref<number | undefined>(undefined)
const filterWarehouseCode = ref('')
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

// ---------------------------------------------------------------------------
// 列表（real：服务端分页回读；mock：本地定界规则同语义）
// ---------------------------------------------------------------------------

const mockParcels = ref<ExceptionParcelRecord[]>(
  MOCK_EXCEPTION_PARCELS.map((p) => ({ ...p, actions: p.actions.map((a) => ({ ...a })) })),
)
const rows = ref<ExceptionQueueRow[]>([])
const total = ref(0)
const listError = ref('')

/** 产品目录（productId → SKU）：列表行/详情 SKU 回填，未命中回落数值 ID */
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

async function loadList() {
  const isCurrentLoadList = loadListSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (realMode) {
    try {
      await ensureProductDirectory()
      const pageDto = await listOmsExceptionParcels(getApiClient(), account.value, {
        status: filterStatus.value || undefined,
        type: filterType.value || undefined,
        warehouseId: filterWarehouseId.value,
        ...createdWindow(),
        page: page.value - 1,
        size: pageSize.value,
      })
      if (!pageDto || !Array.isArray(pageDto.items)) {
        throw new Error('列表回读形状异常：响应缺少 items 数组')
      }
      const customerCodeById = new Map<number, string>(
        pageDto.items
          .filter((i) => i.customerId !== null)
          .map((i) => [i.customerId as number, customerCode.value]),
      )
      rows.value = pageDto.items.map((dto) =>
        exceptionQueueItemFromDto(dto, {
          warehouseCode: warehouseCodeById.value.get(dto.warehouseId) ?? String(dto.warehouseId),
          customerCodeById,
          skuByProductId: skuByProductId.value,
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
  const local = listOmsExceptionParcelsLocal(mockParcels.value, {
    customerCode: customerCode.value,
    status: filterStatus.value || undefined,
    type: filterType.value || undefined,
    warehouseCode: filterWarehouseCode.value || undefined,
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
  filterType.value = ''
  filterWarehouseId.value = undefined
  filterWarehouseCode.value = ''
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

onMounted(() => {
  if (realMode) {
    void loadBusinessWarehouses()
    void loadDispositionStates()
  }
  void loadList()
})

// ---------------------------------------------------------------------------
// 详情抽屉（单据本体 + 物理落点 + 处置留痕时间线；只读、无写动作）
// ---------------------------------------------------------------------------

const detailDrawer = ref(false)
const detailRecord = ref<ExceptionParcelRecord | null>(null)
const detailError = ref('')

async function openDetail(row: ExceptionQueueRow) {
  const isCurrentOpenDetail = openDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  detailDrawer.value = true
  detailRecord.value = null
  detailError.value = ''
  if (realMode) {
    try {
      await ensureProductDirectory()
      const detail = await getOmsExceptionParcelDetail(
        getApiClient(),
        account.value,
        Number(row.sourceId),
      )
      detailRecord.value = omsExceptionDetailToRecord(detail, {
        warehouseCode: row.warehouseCode,
        customerCodeById: new Map([[detail.parcel.customerId ?? -1, customerCode.value]]),
        skuByProductId: skuByProductId.value,
      })
    } catch (error) {
      if (!isCurrentOpenDetail()) return
      detailError.value = `详情回读失败：${errText(error)}`
    }
    return
  }
  if (!isCurrentOpenDetail()) return
  const found = getOmsExceptionParcelLocal(mockParcels.value, customerCode.value, row.sourceId)
  if (!found) {
    detailError.value = '详情回读失败：[NOT_FOUND] 异常件不存在'
    return
  }
  detailRecord.value = found
}
</script>

<template>
  <div>
    <h2 class="page-title">异常件</h2>
    <p class="note page-note">
      仓库现场登记的破损/缺货异常件（只读）：处置由仓库在 WMS
      异常件队列处理（转次品/退回/销毁/移除异常恢复），处理进度与落点以本页回读为准；
      无主包裹请走「入库认领」，收货差异请在入库单详情确认。本页无任何写操作。
    </p>

    <div class="filter-row">
      <el-select
        v-model="filterStatus"
        clearable
        placeholder="状态"
        class="filter-item"
        data-testid="oms-exception-parcels-filter-status"
      >
        <el-option v-for="s in STATUS_OPTIONS" :key="s" :value="s" :label="STATUS_LABELS[s] ?? s" />
      </el-select>
      <el-select
        v-model="filterType"
        clearable
        placeholder="异常类型"
        class="filter-item"
        data-testid="oms-exception-parcels-filter-type"
      >
        <el-option v-for="t in TYPE_OPTIONS" :key="t" :value="t" :label="TYPE_LABELS[t] ?? t" />
      </el-select>
      <el-select
        v-if="realMode"
        v-model="filterWarehouseId"
        clearable
        placeholder="仓库"
        class="filter-item"
        data-testid="oms-exception-parcels-filter-warehouse"
      >
        <el-option v-for="w in businessWarehouses" :key="w.id" :value="w.id" :label="w.code" />
      </el-select>
      <el-select
        v-else
        v-model="filterWarehouseCode"
        clearable
        placeholder="仓库"
        class="filter-item"
        data-testid="oms-exception-parcels-filter-warehouse"
      >
        <el-option v-for="w in mockWarehouses" :key="w.code" :value="w.code" :label="w.code" />
      </el-select>
      <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
      <div data-testid="oms-exception-parcels-filter-created-range">
        <el-date-picker
          v-model="filterCreatedRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          start-placeholder="登记开始"
          end-placeholder="登记结束"
          class="filter-range"
        />
      </div>
      <el-button type="primary" data-testid="oms-exception-parcels-query" @click="onQuery">
        查询
      </el-button>
      <el-button data-testid="oms-exception-parcels-reset" @click="onReset">重置</el-button>
    </div>

    <el-alert
      v-if="listError || directoryError"
      type="error"
      :closable="false"
      :title="[listError, directoryError].filter(Boolean).join('；')"
      data-testid="oms-exception-parcels-list-error"
      class="list-error"
    />

    <el-table :data="rows" border data-testid="oms-exception-parcels-table">
      <el-table-column prop="docNo" label="异常件单号" width="150" />
      <el-table-column prop="trackingNo" label="跟踪号" min-width="160">
        <template #default="{ row }">{{ row.trackingNo ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="类型" width="90">
        <template #default="{ row }">{{ TYPE_LABELS[row.type] ?? row.type }}</template>
      </el-table-column>
      <el-table-column label="状态" width="120">
        <template #default="{ row }">
          <el-tag
            :type="
              row.status === 'CLOSED'
                ? 'success'
                : row.status === 'DESTRUCTION_PENDING'
                  ? 'danger'
                  : 'warning'
            "
          >
            {{ STATUS_LABELS[row.status] ?? row.status }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="qty" label="件数" width="70" />
      <el-table-column prop="warehouseCode" label="仓库" width="130" />
      <el-table-column label="物理落点" min-width="150">
        <template #default="{ row }">{{ row.locationCode ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="关联单号" min-width="140">
        <template #default="{ row }">{{ row.refDocNo ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="登记时间" width="170">
        <template #default="{ row }">{{ fmtTime(row.registeredAtIso) }}</template>
      </el-table-column>
      <el-table-column label="关闭去向" min-width="170">
        <template #default="{ row }">{{ dispositionText(row.dispositionCode) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="90">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`oms-exception-parcels-row-detail-${row.docNo}`"
            @click="openDetail(row)"
          >
            详情
          </el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="rows.length === 0" description="暂无异常件" />

    <el-pagination
      class="pager"
      :current-page="page"
      :page-size="pageSize"
      :page-sizes="[10, 20, 50]"
      :total="total"
      layout="total, sizes, prev, pager, next"
      data-testid="oms-exception-parcels-pagination"
      @current-change="onPageChange"
      @size-change="onSizeChange"
    />

    <!-- 详情抽屉：单据本体 + 物理落点 + 全部处置留痕（只读） -->
    <el-drawer
      v-model="detailDrawer"
      title="异常件详情"
      size="620px"
      data-testid="oms-exception-parcels-detail-drawer"
    >
      <el-alert
        v-if="detailError"
        type="error"
        :closable="false"
        :title="detailError"
        data-testid="oms-exception-parcels-detail-error"
        class="dialog-error"
      />
      <template v-if="detailRecord">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="异常件单号">{{ detailRecord.docNo }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            {{ STATUS_LABELS[detailRecord.status] ?? detailRecord.status }}
          </el-descriptions-item>
          <el-descriptions-item label="类型">
            {{ TYPE_LABELS[detailRecord.type] ?? detailRecord.type }}
          </el-descriptions-item>
          <el-descriptions-item label="件数">{{ detailRecord.qty }}</el-descriptions-item>
          <el-descriptions-item label="仓库">{{ detailRecord.warehouseCode }}</el-descriptions-item>
          <el-descriptions-item label="客户">{{ detailRecord.customerCode }}</el-descriptions-item>
          <el-descriptions-item label="跟踪号">
            {{ detailRecord.trackingNo ?? '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="SKU">{{ detailRecord.sku ?? '—' }}</el-descriptions-item>
          <el-descriptions-item label="来源单号">
            {{ detailRecord.sourceDocNo ?? '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="登记时间">
            {{ fmtTime(detailRecord.registeredAtIso) }}
          </el-descriptions-item>
          <el-descriptions-item label="当前物理落点">
            {{ detailRecord.locationCode }}
          </el-descriptions-item>
          <el-descriptions-item label="次品入账库位">
            {{ detailRecord.defectiveLocationCode ?? '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="关闭去向">
            {{ dispositionText(detailRecord.dispositionCode) }}
          </el-descriptions-item>
          <el-descriptions-item label="去向留痕">
            {{ detailRecord.dispositionDestination ?? '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="转认领单号">
            {{ detailRecord.convertedClaimDocNo ?? '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="关闭时间">
            {{ detailRecord.closedAtIso ? fmtTime(detailRecord.closedAtIso) : '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="备注" :span="2">
            {{ detailRecord.remark ?? '—' }}
          </el-descriptions-item>
        </el-descriptions>
        <h3 class="section-title">处置留痕</h3>
        <el-table
          :data="detailRecord.actions"
          border
          data-testid="oms-exception-parcels-detail-actions-table"
        >
          <el-table-column label="动作" width="130">
            <template #default="{ row }">{{ ACTION_LABELS[row.action] ?? row.action }}</template>
          </el-table-column>
          <el-table-column label="状态迁移" width="190">
            <template #default="{ row }">
              {{ row.fromStatus ?? '—' }} → {{ row.toStatus ?? '—' }}
            </template>
          </el-table-column>
          <el-table-column label="明细" min-width="180">
            <template #default="{ row }">{{ row.detail ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="备注" min-width="150">
            <template #default="{ row }">{{ row.remark ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="操作人" width="110">
            <template #default="{ row }">{{ row.createdBy ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="时间" width="170">
            <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
          </el-table-column>
        </el-table>
        <p class="note">
          处置（转次品/退回/销毁/移除异常恢复）由仓库在 WMS
          异常件队列执行，本页只读跟进进度；如需沟通处置意向，请联系仓库客服。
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
.filter-range {
  max-width: 260px;
}
.list-error {
  margin-bottom: 12px;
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
