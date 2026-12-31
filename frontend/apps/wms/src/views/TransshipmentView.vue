<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  customerCodeDirectory,
  formatDateTimeInTimeZone,
  getApiClient,
  getWmsTransshipmentOrderDetail,
  isRealApiMode,
  listWmsCustomers,
  listWmsTransshipmentOrders,
  MOCK_TRANSSHIPMENT_ORDERS,
  receiveTransshipmentBoxesLocal,
  receiveWmsTransshipmentBoxes,
  shipTransshipmentLineLocal,
  shipWmsTransshipmentLine,
  transshipmentBoxProgress,
  transshipmentOrderFromDto,
  transshipmentViewToRecord,
  type TransshipmentOrderRecord,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadOrdersSeq = useRequestSeq()
const loadDetailSeq = useRequestSeq()
const openDetailSeq = useRequestSeq()

/**
 * 转运作业（WMS；转运页面接线包 2026-12-08，契约 WMS v1.0.9，
 * 后端 backend/README §30.3）：仓库维度台账（status 筛选）+ 详情（行/逐箱/
 * 计费留痕 feeTraceNote/全程留痕 traces）+ 逐箱收货登记 + 按行出库。
 * ★未收齐禁止出库关单：任一行未收齐即 409 ILLEGAL_STATE_TRANSITION，服务层
 * 原文文案（含已收/应收箱数）落详情错误区直显，拦截事实经详情 traces 的
 * SHIP_BLOCKED 留痕复核（动作失败后重拉详情呈现）。转运链无独立拣货环节——
 * 收齐后按行出库（规格 §5.5）；全程不生成费用单。
 * real 模式数据源为转运端点组；mock 模式由 shared 种子 + 与服务层逐条对齐的
 * 本地规则函数供数（三条路由 tab 仅定标题视角，作业面同一页）。
 */
const props = defineProps<{ tab?: 'receiving' | 'picking' | 'outbound' }>()
const realMode = isRealApiMode()
const operator = session.result?.profile.displayName ?? '仓库操作员A'
const warehouseTz =
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone || 'UTC'
const fmtTime = (iso: string) => (iso ? formatDateTimeInTimeZone(iso, warehouseTz) : '—')
const TAB_TITLES = { receiving: '收货', picking: '拣货', outbound: '出库' } as const
const tabTitle = TAB_TITLES[props.tab ?? 'receiving']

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
// 列表（real：仓库维度端点；mock：本地种子按当前仓 + 状态过滤）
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
/** 深挖二十二轮：客户目录失败独立收集落既有错误区，刷新失败保留旧目录 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}
const customerDirectory = ref<Map<number, string>>(new Map())

const orders = computed(() =>
  realMode
    ? realOrders.value
    : mockOrders.value.filter(
        (o) =>
          o.warehouseCode === session.currentWarehouseCode &&
          (statusFilter.value === '' || o.status === statusFilter.value),
      ),
)

/**
 * 当前仓数字 ID（仓库上下文统一包，§48 换标页同口径推广）：会话装配下发的
 * WarehouseOption.id 为真源，装配缺失时回落会话上下文（既有壳层口径），
 * 皆无则 undefined（real 落既有「会话上下文缺失」错误区、不回落本地表）；
 * 壳层切仓即以新仓 ID 重载台账。mock 语义不变。
 */
const currentWarehouseId = computed<number | undefined>(() => sessionContext().warehouseId)

function warehouseIdOrError(): number | null {
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    pageError.value = '会话上下文缺失：会话装配无当前仓 warehouseId（请重新登录），无法加载转运台账'
    return null
  }
  return warehouseId
}

async function loadOrders() {
  const isCurrentLoadOrders = loadOrdersSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = warehouseIdOrError()
  if (warehouseId === null) return
  const client = getApiClient()
  try {
    let mainError: unknown = null
    const [dtos, customers] = await Promise.all([
      listWmsTransshipmentOrders(client, warehouseId, statusFilter.value || undefined).catch(
        (error: unknown) => {
          mainError = error
          return null
        },
      ),
      listWmsCustomers(client).catch((error: unknown) => {
        setDirectoryError('customers', `客户目录加载失败：${pageErrorText(error)}`)
        return null
      }),
    ])
    if (!isCurrentLoadOrders()) return
    if (customers) {
      customerDirectory.value = customerCodeDirectory(customers)
      setDirectoryError('customers', null)
    }
    const directory = customerDirectory.value
    if (!dtos) throw mainError
    realOrders.value = dtos.map((dto) =>
      transshipmentOrderFromDto(dto, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: directory,
      }),
    )
    pageError.value = ''
  } catch (error) {
    if (!isCurrentLoadOrders()) return
    const text = pageErrorText(error)
    pageError.value = `转运台账加载失败：${text}`
  }
}

onMounted(() => {
  if (realMode) void loadOrders()
})

/** 壳层切仓 → 以新仓装配 ID 重载台账（real；mock 台账由计算属性随仓呈现，语义不变） */
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode) void loadOrders()
  },
)

function onFilterChange() {
  if (realMode) void loadOrders()
}

// ---------------------------------------------------------------------------
// 详情抽屉（行级作业：逐箱收货 / 按行出库；留痕随详情回填）
// ---------------------------------------------------------------------------

const detailDrawer = reactive({ visible: false })
const detailOrder = ref<TransshipmentOrderRecord | null>(null)
const detailError = ref('')
/** 行级作业输入（按行 id 键控）：本次收货箱数 / 本行换标件数 */
const receiveCounts = reactive<Record<number, number>>({})
const relabelQtys = reactive<Record<number, number>>({})
/** 深挖三十轮：行级作业 busy 守卫（收货/出库防双发） */
const actionBusy = ref('')
const detailProgress = computed(() =>
  detailOrder.value ? transshipmentBoxProgress(detailOrder.value) : { received: 0, total: 0 },
)
const detailBoxes = computed(() =>
  (detailOrder.value?.lines ?? []).flatMap((line) =>
    line.boxes.map((box) => ({ sku: line.sku, ...box })),
  ),
)

async function loadDetail(id: number) {
  const isCurrentLoadDetail = loadDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = warehouseIdOrError()
  if (warehouseId === null) return
  try {
    const view = await getWmsTransshipmentOrderDetail(getApiClient(), id, warehouseId)
    if (!isCurrentLoadDetail()) return
    detailOrder.value = transshipmentViewToRecord(view, {
      warehouseCode: session.currentWarehouseCode,
    })
    // 详情 DTO 无客户目录回填位：沿列表行已解析的客户代码（如有）
    const listed = realOrders.value.find((o) => o.id === id)
    if (listed) detailOrder.value.customerCode = listed.customerCode
    for (const line of detailOrder.value.lines) {
      receiveCounts[line.id] = receiveCounts[line.id] ?? 1
      relabelQtys[line.id] = relabelQtys[line.id] ?? line.relabelQty
    }
  } catch (error) {
    if (!isCurrentLoadDetail()) return
    const text = pageErrorText(error)
    detailError.value = `转运单详情加载失败：${text}`
  }
}

async function openDetail(row: TransshipmentOrderRecord) {
  const isCurrentOpenDetail = openDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  detailError.value = ''
  detailOrder.value = null
  detailDrawer.visible = true
  if (realMode) {
    await loadDetail(row.id)
    return
  }
  if (!isCurrentOpenDetail()) return
  const found = mockOrders.value.find((o) => o.id === row.id) ?? row
  detailOrder.value = found
  for (const line of found.lines) {
    receiveCounts[line.id] = receiveCounts[line.id] ?? 1
    relabelQtys[line.id] = relabelQtys[line.id] ?? line.relabelQty
  }
}

function replaceMockOrder(next: TransshipmentOrderRecord) {
  const idx = mockOrders.value.findIndex((o) => o.id === next.id)
  if (idx >= 0) mockOrders.value[idx] = next
  if (detailOrder.value?.id === next.id) detailOrder.value = next
}

async function doReceive(lineId: number) {
  if (actionBusy.value) return
  actionBusy.value = `receive-${lineId}`
  try {
    await doReceiveInner(lineId)
  } finally {
    actionBusy.value = ''
  }
}

async function doReceiveInner(lineId: number) {
  const order = detailOrder.value
  if (!order) return
  detailError.value = ''
  const boxCount = receiveCounts[lineId] ?? 1
  if (realMode) {
    try {
      await receiveWmsTransshipmentBoxes(getApiClient(), order.id, lineId, boxCount)
      ElMessage.success(`已收 ${boxCount} 箱`)
      // 成功清本次收货数（回读重置为默认 1，防残留数重复收货）
      delete receiveCounts[lineId]
      await loadDetail(order.id)
      await loadOrders()
    } catch (error) {
      const text = pageErrorText(error)
      detailError.value = `收货失败：${text}`
    }
    return
  }
  const res = receiveTransshipmentBoxesLocal(order, lineId, boxCount, {
    operator,
    atIso: new Date().toISOString(),
  })
  if (!res.ok || !res.order) {
    detailError.value = `收货失败：${pageErrorText({ code: 'VALIDATION_FAILED', message: res.message })}`
    return
  }
  replaceMockOrder(res.order)
  receiveCounts[lineId] = 1
  ElMessage.success(res.message)
}

async function doShip(lineId: number) {
  if (actionBusy.value) return
  actionBusy.value = `ship-${lineId}`
  try {
    await doShipInner(lineId)
  } finally {
    actionBusy.value = ''
  }
}

async function doShipInner(lineId: number) {
  const order = detailOrder.value
  if (!order) return
  detailError.value = ''
  const relabelQty = relabelQtys[lineId] ?? 0
  if (realMode) {
    try {
      await shipWmsTransshipmentLine(getApiClient(), order.id, lineId, relabelQty)
      ElMessage.success('本行已出库（转运全程不生成费用单，计费基数已落行留痕）')
      // 成功清换标件数输入（回读以服务端行值重置）
      delete relabelQtys[lineId]
      await loadDetail(order.id)
      await loadOrders()
    } catch (error) {
      const text = pageErrorText(error)
      detailError.value = `出库失败：${text}`
      // 拦截留痕独立落库：重拉详情让 SHIP_BLOCKED 出现在留痕表（状态不变）
      await loadDetail(order.id)
    }
    return
  }
  const res = shipTransshipmentLineLocal(order, lineId, relabelQty, {
    operator,
    atIso: new Date().toISOString(),
  })
  if (!res.ok) {
    // 本地拦截同源：拦截留痕已随返回 order 落账（状态不变），原文文案直显
    if (res.order) replaceMockOrder(res.order)
    detailError.value = `出库失败：${pageErrorText({ code: 'ILLEGAL_STATE_TRANSITION', message: res.message })}`
    return
  }
  if (res.order) replaceMockOrder(res.order)
  relabelQtys[lineId] = res.order?.lines.find((l) => l.id === lineId)?.relabelQty ?? 0
  ElMessage.success('本行已出库（转运全程不生成费用单，计费基数已落行留痕）')
}
</script>

<template>
  <div>
    <h2 class="page-title">转运 · {{ tabTitle }}（{{ session.currentWarehouseCode }}）</h2>
    <p class="note">
      仓库逐箱收货、收齐后按行出库关单：未收齐禁止出库关单，未收箱保留收货入口（批次 D
      缺陷修正）；拦截落 SHIP_BLOCKED 留痕、详情可见。转运全程无费用记录。
    </p>
    <p v-if="props.tab === 'picking'" class="note">
      转运链无独立拣货环节：收齐后直接按行出库，本页作业面与收货/出库相同。
    </p>
    <el-form inline class="filter-form">
      <el-form-item label="状态">
        <el-select
          v-model="statusFilter"
          data-testid="wms-transshipment-status-filter"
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
    </el-form>
    <el-alert
      v-if="pageError || directoryError"
      type="error"
      :closable="false"
      :title="[pageError, directoryError].filter(Boolean).join('；')"
      data-testid="wms-transshipment-error"
      class="load-error"
    />
    <el-table :data="orders" border data-testid="wms-transshipment-table">
      <el-table-column prop="code" label="转运单号" width="160" />
      <el-table-column prop="customerCode" label="客户" width="110" />
      <el-table-column label="目的地" width="90">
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
      <el-table-column label="操作" width="110">
        <template #default="{ row }">
          <el-button
            size="small"
            type="primary"
            :data-testid="`wms-transshipment-row-detail-${row.code}`"
            @click="openDetail(row)"
            >作业详情</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="orders.length === 0" description="暂无符合条件的转运单" />

    <!-- 作业详情抽屉：行级收货/出库 + 逐箱 + 留痕 -->
    <el-drawer
      v-model="detailDrawer.visible"
      title="转运作业详情"
      size="680px"
      data-testid="wms-transshipment-detail-drawer"
    >
      <el-alert
        v-if="detailError"
        type="error"
        :closable="false"
        :title="detailError"
        data-testid="wms-transshipment-detail-error"
        class="dialog-error"
      />
      <template v-if="detailOrder">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="转运单号">{{ detailOrder.code }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            {{ ORDER_STATUS_LABELS[detailOrder.status] ?? detailOrder.status }}
          </el-descriptions-item>
          <el-descriptions-item label="客户">{{ detailOrder.customerCode }}</el-descriptions-item>
          <el-descriptions-item label="目的地">{{
            detailOrder.destinationType
          }}</el-descriptions-item>
          <el-descriptions-item label="收箱进度">
            {{ detailProgress.received }} / {{ detailProgress.total }} 箱
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">
            {{ fmtTime(detailOrder.createdAtIso) }}
          </el-descriptions-item>
        </el-descriptions>
        <h3 class="section-title">明细行作业（逐箱收货 / 按行出库）</h3>
        <el-table
          :data="detailOrder.lines"
          border
          data-testid="wms-transshipment-detail-lines-table"
        >
          <el-table-column prop="sku" label="SKU" min-width="130" />
          <el-table-column label="收箱" width="80">
            <template #default="{ row }">{{ row.receivedBoxCount }} / {{ row.boxCount }}</template>
          </el-table-column>
          <el-table-column label="行状态" width="90">
            <template #default="{ row }">
              {{ LINE_STATUS_LABELS[row.status] ?? row.status }}
            </template>
          </el-table-column>
          <el-table-column label="计费留痕" min-width="180">
            <template #default="{ row }">{{ row.feeTraceNote ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="收货" width="190">
            <template #default="{ row }">
              <el-input-number
                v-model="receiveCounts[row.id]"
                :min="0"
                size="small"
                style="width: 100px"
                :data-testid="`wms-transshipment-line-receive-count-${row.id}`"
              />
              <el-button
                size="small"
                type="primary"
                :disabled="row.status === 'SHIPPED' || actionBusy !== ''"
                :loading="actionBusy === `receive-${row.id}`"
                :data-testid="`wms-transshipment-line-receive-${row.id}`"
                @click="doReceive(row.id)"
                >收货</el-button
              >
            </template>
          </el-table-column>
          <el-table-column label="出库（换标件数）" width="210">
            <template #default="{ row }">
              <el-input-number
                v-model="relabelQtys[row.id]"
                :min="0"
                size="small"
                style="width: 100px"
                :data-testid="`wms-transshipment-line-relabel-${row.id}`"
              />
              <el-button
                size="small"
                type="primary"
                :disabled="row.status === 'SHIPPED' || actionBusy !== ''"
                :loading="actionBusy === `ship-${row.id}`"
                :data-testid="`wms-transshipment-line-ship-${row.id}`"
                @click="doShip(row.id)"
                >出库</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <h3 class="section-title">逐箱明细</h3>
        <el-table :data="detailBoxes" border data-testid="wms-transshipment-detail-boxes-table">
          <el-table-column prop="sku" label="所属行 SKU" min-width="130" />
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
          data-testid="wms-transshipment-detail-traces-table"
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
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin: 0 0 12px;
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
