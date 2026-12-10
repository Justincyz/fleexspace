<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  ApiError,
  DISPOSITION_ACTION_TYPE_LABELS,
  formatDateTimeInTimeZone,
  getApiClient,
  isRealApiMode,
  listDispositionStates,
  listWmsLocations,
  MOCK_DISPOSITION_STATES,
  MOCK_RETURNS,
  processDefectiveLocal,
  processWmsReturnDefective,
  requestDestructionGateLocal,
  requestWmsReturnDestruction,
  resolveApiConfig,
  statusLabel,
  type DispositionStateDto,
  type LocationDirectoryEntryDto,
  type ReturnRecord,
} from '@fleex/shared'
import { session } from '../session'

/**
 * 退件处理（第 3 波 · 退件链呈现）：收货登记 → 清点（正品/次品分流落点）→ 上架。
 * 到仓状态定于收货登记时点（复核 F3）；未清点退件与正品出库隔离（批次 H 实测口径）。
 *
 * 次品处置页签（处置簇接线包 2026-12-08，契约 WMS v1.0.16，后端 §42 /
 * D0010）：清点后次品部分按「处置状态集」数据驱动处置——选项不再写死枚举，
 * 由处置状态配置集动态渲染（仅启用且适用次品部分的状态）；选中状态后按其
 * 口径呈现：入库类须选库位、状态要求去向时 destination 必填（destinationRequired
 * 驱动）、DISPOSE 态不可直接处置（后端 400 原文如实呈现）并引导至销毁三段链
 * （request-destruction 申请入口：库位 + 二次确认）。real 模式以退件单 ID +
 * 行 ID 直达（WMS 无退件列表端点，与盘点单 ID 直查同口径）；mock 模式对已
 * 清点演示单以 shared 本地规则同文案运行。
 */
const props = defineProps<{ tab?: 'receiving' | 'counting' | 'putaway' | 'defective' }>()
const activeTab = ref(props.tab ?? 'receiving')
const returns = ref<ReturnRecord[]>(
  MOCK_RETURNS.map((r) => ({ ...r, lines: r.lines.map((l) => ({ ...l })) })),
)
const warehouseTz = computed(
  () =>
    session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone ??
    'UTC',
)

function registerReceipt(row: ReturnRecord) {
  row.status = 'received'
  row.arrivedAtIso = new Date().toISOString()
  ElMessage.success('退件已登记到仓：到仓状态以登记时点为准（F3）')
}

function count(row: ReturnRecord) {
  for (const line of row.lines) {
    if (line.goodQty + line.defectiveQty !== line.qty) {
      return ElMessage.error(`${line.sku} 清点数（正品+次品）须等于到仓数`)
    }
    line.locationCode = line.defectiveQty > 0 ? 'MUSEKW01 / MUSEKW02' : 'MUSEKW01'
  }
  row.status = 'counted'
  ElMessage.success('清点完成：正品落 MUSEKW01、次品落 MUSEKW02（异常必有落点）')
}

function putaway(row: ReturnRecord) {
  row.status = 'putaway'
  ElMessage.success('退件已上架：正品回可用库存，次品隔离存放、不可出库')
}

// ---------------------------------------------------------------------------
// 次品处置（处置状态集动态渲染；real 接 process-defective / request-destruction）
// ---------------------------------------------------------------------------

const realMode = isRealApiMode()
const dispStates = ref<DispositionStateDto[]>(
  realMode ? [] : MOCK_DISPOSITION_STATES.map((s) => ({ ...s })),
)
/**
 * 处置选项 = 退货面（RETURN_LINE）启用且适用次品部分的状态（停用/正品部分/
 * 异常件面状态不入列——两面子集互不串扰，与后端 resolve + scope 守卫口径一致）
 */
const defectiveStateOptions = computed(() =>
  dispStates.value.filter(
    (s) => s.enabled && s.scope === 'RETURN_LINE' && s.targetPart === 'DEFECTIVE',
  ),
)
const dispError = ref('')
const dispResult = ref('')

function errorText(error: unknown): string {
  return error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
}

// --- real 模式：ID 直达 + 目录库位 ---
const realForm = reactive({
  returnOrderId: undefined as number | undefined,
  lineId: undefined as number | undefined,
  dispositionCode: '',
  locationId: undefined as number | undefined,
  destination: '',
})
const locationEntries = ref<LocationDirectoryEntryDto[]>([])
const realSelectedState = computed(() =>
  defectiveStateOptions.value.find((s) => s.code === realForm.dispositionCode),
)
/** 入库类落点库位：按动作过滤库区类型（次品上架只列次品区、正品入库只列正品区） */
const realLocationOptions = computed(() => {
  const action = realSelectedState.value?.actionType
  return locationEntries.value.filter((e) => {
    if (!e.enabled || e.systemVirtual) return false
    if (action === 'PUTAWAY_DEFECTIVE') return e.zoneType === 'DEFECTIVE'
    if (action === 'PUTAWAY_POSITIVE') return e.zoneType === 'POSITIVE'
    return e.zoneType === 'DEFECTIVE'
  })
})
const destroyForm = reactive({
  locationId: undefined as number | undefined,
  confirmed: false,
})
const destroyResult = ref('')

/**
 * 当前仓数字 ID（仓库上下文统一包，§48 换标页同口径推广）：会话装配下发的
 * WarehouseOption.id 为真源，装配缺失时回落联调静态上下文（既有壳层口径），
 * 皆无则 undefined（库位目录不加载、与既有静默口径一致）；壳层切仓即以新仓
 * ID 重载库位目录。mock 语义不变（本页 real 面为 ID 直达，仓库维度仅库位
 * 目录一处）。
 */
const currentWarehouse = computed(() =>
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode),
)
const currentWarehouseId = computed<number | undefined>(
  () => currentWarehouse.value?.id ?? resolveApiConfig().context.warehouseId,
)

async function loadDispositionSupport() {
  const client = getApiClient()
  try {
    dispStates.value = await listDispositionStates(client, 'RETURN_LINE')
  } catch (error) {
    dispError.value = `处置状态加载失败：${errorText(error)}`
  }
  const warehouseId = currentWarehouseId.value
  if (warehouseId !== undefined) {
    locationEntries.value = await listWmsLocations(client, warehouseId).catch(() => [])
  }
}

async function submitRealDefective() {
  dispError.value = ''
  dispResult.value = ''
  if (realForm.returnOrderId === undefined || realForm.lineId === undefined) {
    dispError.value = '请输入退件单 ID 与行 ID 后处置'
    return
  }
  if (!realForm.dispositionCode) {
    dispError.value = '[VALIDATION_FAILED] 请选择次品处置状态'
    return
  }
  const state = realSelectedState.value
  try {
    const order = await processWmsReturnDefective(getApiClient(), realForm.returnOrderId, {
      lineId: realForm.lineId,
      dispositionCode: realForm.dispositionCode,
      locationId:
        state &&
        (state.actionType === 'PUTAWAY_DEFECTIVE' || state.actionType === 'PUTAWAY_POSITIVE')
          ? (realForm.locationId ?? null)
          : null,
      destination: state?.destinationRequired ? realForm.destination : null,
    })
    dispResult.value =
      `处置完成：退件单 ${order.docNo}（状态 ${order.status}）` +
      (state?.actionType === 'RETURN_TO_MERCHANT'
        ? '；返修出仓单号与去向见退件行留痕（RPR 单号）'
        : '')
    ElMessage.success('次品部分已处置')
  } catch (error) {
    // DISPOSE 态的 400 在此原文呈现，下方销毁三段链入口同步引导（不吞）
    dispError.value = errorText(error)
  }
}

async function submitRealDestruction() {
  dispError.value = ''
  destroyResult.value = ''
  if (realForm.returnOrderId === undefined || realForm.lineId === undefined) {
    dispError.value = '请输入退件单 ID 与行 ID 后申请销毁'
    return
  }
  if (destroyForm.locationId === undefined) {
    dispError.value = '[VALIDATION_FAILED] 销毁须指定次品落点库位'
    return
  }
  try {
    const audit = await requestWmsReturnDestruction(getApiClient(), realForm.returnOrderId, {
      lineId: realForm.lineId,
      locationId: destroyForm.locationId,
      confirmed: destroyForm.confirmed,
    })
    destroyResult.value = `销毁申请已提交：审计单 #${audit.id}（${audit.status}，数量 ${audit.qty}），待审批后执行`
    ElMessage.success('销毁申请已提交，进入待审批')
  } catch (error) {
    dispError.value = errorText(error)
  }
}

// --- mock 模式：已清点演示单本地处置 ---
const mockForm = reactive({
  returnCode: '',
  dispositionCode: '',
  locationCode: 'MUSEKW02',
  destination: '',
  destroyConfirmed: false,
})
const mockDestroyResult = ref('')
const mockCountedReturns = computed(() =>
  returns.value.filter(
    (r) =>
      r.status === 'counted' &&
      (r.lines[0]?.defectiveQty ?? 0) > 0 &&
      !r.lines[0]?.defectiveProcessed,
  ),
)
const mockSelectedReturn = computed(() => returns.value.find((r) => r.code === mockForm.returnCode))
const mockSelectedState = computed(() =>
  defectiveStateOptions.value.find((s) => s.code === mockForm.dispositionCode),
)
/** mock 库位代码 → 本地规则用伪 ID（本地规则只判存在性，与 MUSEKW01/02 演示口径对齐） */
const MOCK_LOCATION_IDS: Record<string, number> = { MUSEKW01: 101, MUSEKW02: 102 }

function submitMockDefective() {
  dispError.value = ''
  dispResult.value = ''
  const record = mockSelectedReturn.value
  const line = record?.lines[0]
  if (!record || !line) {
    dispError.value = '请选择已清点且含次品的退件单后处置'
    return
  }
  const state = mockSelectedState.value
  const res = processDefectiveLocal(
    dispStates.value,
    {
      dispositionCode: mockForm.dispositionCode,
      locationId:
        state &&
        (state.actionType === 'PUTAWAY_DEFECTIVE' || state.actionType === 'PUTAWAY_POSITIVE')
          ? (MOCK_LOCATION_IDS[mockForm.locationCode] ?? null)
          : null,
      destination: state?.destinationRequired ? mockForm.destination : null,
    },
    { repairDocNo: `RPR${String(Date.now()).slice(-8)}` },
  )
  if (!res.ok || !res.value) {
    dispError.value = `[${res.code}] ${res.message}`
    return
  }
  line.defectiveProcessed = true
  line.defectiveDispositionCode = mockForm.dispositionCode
  line.dispositionDocNo = res.value.dispositionDocNo
  line.dispositionDestination = res.value.dispositionDestination
  dispResult.value =
    `处置完成：${record.code} 次品 ${line.defectiveQty} 件 → ${state?.name}（${mockForm.dispositionCode}）` +
    (res.value.dispositionDocNo
      ? `；返修单号 ${res.value.dispositionDocNo}，去向：${res.value.dispositionDestination}`
      : '')
  ElMessage.success('次品部分已处置')
}

function submitMockDestruction() {
  dispError.value = ''
  mockDestroyResult.value = ''
  const gate = requestDestructionGateLocal(mockForm.destroyConfirmed)
  if (gate) {
    dispError.value = `[DESTRUCTION_APPROVAL_REQUIRED] ${gate}`
    return
  }
  const record = mockSelectedReturn.value
  if (!record) {
    dispError.value = '请选择已清点且含次品的退件单后申请销毁'
    return
  }
  mockDestroyResult.value = `销毁申请已提交：${record.code} 次品 ${record.lines[0]?.defectiveQty ?? 0} 件（落点 ${mockForm.locationCode}），待审批后执行（本地演示）`
  ElMessage.success('销毁申请已提交，进入待审批')
}

onMounted(() => {
  if (realMode) void loadDispositionSupport()
})

/** 壳层切仓 → 以新仓装配 ID 重载库位目录（real；mock 语义不变） */
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode) void loadDispositionSupport()
  },
)
</script>

<template>
  <div>
    <h2 class="page-title">退件处理（{{ session.currentWarehouseCode }}）</h2>
    <el-tabs v-model="activeTab" data-testid="wms-returns-tabs">
      <el-tab-pane label="收货登记" name="receiving" data-testid="wms-returns-tab-receiving">
        <el-table :data="returns" border data-testid="wms-returns-receiving-table">
          <el-table-column prop="code" label="退件单号" width="160" />
          <el-table-column prop="trackingNo" label="退件跟踪号" min-width="170" />
          <el-table-column prop="customerCode" label="客户" width="100" />
          <el-table-column label="到仓时间（登记时点）" width="190">
            <template #default="{ row }">
              {{
                row.arrivedAtIso
                  ? formatDateTimeInTimeZone(row.arrivedAtIso, warehouseTz)
                  : '未登记'
              }}
            </template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">{{ statusLabel('returnOrder', row.status) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="120">
            <template #default="{ row }">
              <el-button
                v-if="row.status === 'forecast'"
                size="small"
                type="primary"
                :data-testid="`wms-returns-row-register-${row.code}`"
                @click="registerReceipt(row)"
              >
                登记到仓
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
      <el-tab-pane label="清点" name="counting" data-testid="wms-returns-tab-counting">
        <el-table :data="returns" border data-testid="wms-returns-counting-table">
          <el-table-column prop="code" label="退件单号" width="160" />
          <el-table-column label="SKU" min-width="180">
            <template #default="{ row }">{{ row.lines[0]?.sku }}</template>
          </el-table-column>
          <el-table-column label="到仓数" width="90">
            <template #default="{ row }">{{ row.lines[0]?.qty }}</template>
          </el-table-column>
          <el-table-column label="正品" width="150">
            <template #default="{ row }">
              <el-input-number
                v-model="row.lines[0].goodQty"
                :min="0"
                size="small"
                :data-testid="`wms-returns-row-good-qty-input-${row.code}`"
              />
            </template>
          </el-table-column>
          <el-table-column label="次品" width="150">
            <template #default="{ row }">
              <el-input-number
                v-model="row.lines[0].defectiveQty"
                :min="0"
                size="small"
                :data-testid="`wms-returns-row-defective-qty-input-${row.code}`"
              />
            </template>
          </el-table-column>
          <el-table-column label="落点" width="190">
            <template #default="{ row }">{{ row.lines[0]?.locationCode || '清点后分配' }}</template>
          </el-table-column>
          <el-table-column label="操作" width="110">
            <template #default="{ row }">
              <el-button
                v-if="row.status === 'received'"
                size="small"
                type="primary"
                :data-testid="`wms-returns-row-count-${row.code}`"
                @click="count(row)"
              >
                提交清点
              </el-button>
            </template>
          </el-table-column>
        </el-table>
        <p class="note">未清点退件与正品出库隔离；次品落次品区、不可出库（批次 H 实测口径）。</p>
      </el-tab-pane>
      <el-tab-pane label="上架" name="putaway" data-testid="wms-returns-tab-putaway">
        <el-table
          data-testid="wms-returns-putaway-table"
          :data="returns.filter((r) => r.status === 'counted' || r.status === 'putaway')"
          border
        >
          <el-table-column prop="code" label="退件单号" width="160" />
          <el-table-column label="SKU" min-width="180">
            <template #default="{ row }">{{ row.lines[0]?.sku }}</template>
          </el-table-column>
          <el-table-column label="正品/次品" width="120">
            <template #default="{ row }">
              {{ row.lines[0]?.goodQty }} / {{ row.lines[0]?.defectiveQty }}
            </template>
          </el-table-column>
          <el-table-column label="落点" width="190">
            <template #default="{ row }">{{ row.lines[0]?.locationCode }}</template>
          </el-table-column>
          <el-table-column label="操作" width="110">
            <template #default="{ row }">
              <el-button
                v-if="row.status === 'counted'"
                size="small"
                type="primary"
                :data-testid="`wms-returns-row-putaway-${row.code}`"
                @click="putaway(row)"
              >
                上架
              </el-button>
              <span v-else>已上架</span>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
      <el-tab-pane label="次品处置" name="defective" data-testid="wms-returns-tab-defective">
        <el-alert
          v-if="dispError"
          type="error"
          :closable="false"
          :title="dispError"
          data-testid="wms-returns-defective-error"
          class="load-error"
        />
        <template v-if="realMode">
          <el-form inline class="filter-form">
            <el-form-item label="退件单 ID">
              <el-input-number
                v-model="realForm.returnOrderId"
                data-testid="wms-returns-defective-order-id-input"
                :min="1"
                placeholder="退件单 ID"
                style="width: 150px"
              />
            </el-form-item>
            <el-form-item label="行 ID">
              <el-input-number
                v-model="realForm.lineId"
                data-testid="wms-returns-defective-line-id-input"
                :min="1"
                placeholder="退件行 ID"
                style="width: 150px"
              />
            </el-form-item>
            <el-form-item label="处置状态">
              <el-select
                v-model="realForm.dispositionCode"
                data-testid="wms-returns-defective-state-select"
                placeholder="选择处置状态（配置集动态下发）"
                style="width: 260px"
              >
                <el-option
                  v-for="s in defectiveStateOptions"
                  :key="s.code"
                  :label="`${s.name}（${s.code} · ${DISPOSITION_ACTION_TYPE_LABELS[s.actionType]}）`"
                  :value="s.code"
                />
              </el-select>
            </el-form-item>
            <el-form-item
              v-if="
                realSelectedState &&
                (realSelectedState.actionType === 'PUTAWAY_DEFECTIVE' ||
                  realSelectedState.actionType === 'PUTAWAY_POSITIVE')
              "
              label="落点库位"
            >
              <el-select
                v-model="realForm.locationId"
                data-testid="wms-returns-defective-location-select"
                placeholder="选择落点库位"
                style="width: 220px"
              >
                <el-option
                  v-for="loc in realLocationOptions"
                  :key="loc.id"
                  :label="`${loc.code}（${loc.zoneCode}）`"
                  :value="loc.id"
                />
              </el-select>
            </el-form-item>
            <el-form-item v-if="realSelectedState?.destinationRequired" label="处置去向">
              <el-input
                v-model="realForm.destination"
                data-testid="wms-returns-defective-destination-input"
                placeholder="必填（处置必有落点）"
                style="width: 220px"
              />
            </el-form-item>
            <el-form-item>
              <el-button
                type="primary"
                data-testid="wms-returns-defective-submit"
                @click="submitRealDefective"
              >
                提交处置
              </el-button>
            </el-form-item>
          </el-form>
          <p v-if="dispResult" class="result-panel" data-testid="wms-returns-defective-result">
            {{ dispResult }}
          </p>
          <div
            v-if="realSelectedState?.actionType === 'DISPOSE'"
            class="destroy-panel"
            data-testid="wms-returns-defective-destroy-panel"
          >
            <p class="guide-title">弃置须走销毁三段链：申请（二次确认）→ 审批 → 执行留痕</p>
            <el-form inline class="filter-form">
              <el-form-item label="落点库位">
                <el-select
                  v-model="destroyForm.locationId"
                  data-testid="wms-returns-defective-destroy-location-select"
                  placeholder="选择次品落点库位"
                  style="width: 220px"
                >
                  <el-option
                    v-for="loc in realLocationOptions"
                    :key="loc.id"
                    :label="`${loc.code}（${loc.zoneCode}）`"
                    :value="loc.id"
                  />
                </el-select>
              </el-form-item>
              <el-form-item label="二次确认">
                <el-checkbox
                  v-model="destroyForm.confirmed"
                  data-testid="wms-returns-defective-destroy-confirm-checkbox"
                >
                  已核对，确认提交销毁审批
                </el-checkbox>
              </el-form-item>
              <el-form-item>
                <el-button
                  type="primary"
                  data-testid="wms-returns-defective-destroy-submit"
                  @click="submitRealDestruction"
                >
                  申请销毁
                </el-button>
              </el-form-item>
            </el-form>
            <p v-if="destroyResult" data-testid="wms-returns-defective-destroy-result">
              {{ destroyResult }}
            </p>
          </div>
          <p class="note">
            处置选项由处置状态配置集动态下发（次品处理页可维护）；WMS 无退件列表端点，本面以 退件单
            ID + 行 ID 直达（与盘点单 ID 直查同口径）。DISPOSE（弃置）态提交回 400 原文
            在上方呈现，并以销毁三段链承接——销毁审批在销毁审计链完成。
          </p>
        </template>
        <template v-else>
          <el-form inline class="filter-form">
            <el-form-item label="退件单">
              <el-select
                v-model="mockForm.returnCode"
                data-testid="wms-returns-defective-order-select"
                placeholder="选择已清点退件单"
                style="width: 240px"
              >
                <el-option
                  v-for="r in mockCountedReturns"
                  :key="r.code"
                  :label="`${r.code}（次品 ${r.lines[0]?.defectiveQty} 件）`"
                  :value="r.code"
                />
              </el-select>
            </el-form-item>
            <el-form-item label="处置状态">
              <el-select
                v-model="mockForm.dispositionCode"
                data-testid="wms-returns-defective-state-select"
                placeholder="选择处置状态（配置集动态下发）"
                style="width: 260px"
              >
                <el-option
                  v-for="s in defectiveStateOptions"
                  :key="s.code"
                  :label="`${s.name}（${s.code} · ${DISPOSITION_ACTION_TYPE_LABELS[s.actionType]}）`"
                  :value="s.code"
                />
              </el-select>
            </el-form-item>
            <el-form-item
              v-if="
                mockSelectedState &&
                (mockSelectedState.actionType === 'PUTAWAY_DEFECTIVE' ||
                  mockSelectedState.actionType === 'PUTAWAY_POSITIVE')
              "
              label="落点库位"
            >
              <el-select
                v-model="mockForm.locationCode"
                data-testid="wms-returns-defective-location-select"
                style="width: 200px"
              >
                <el-option label="MUSEKW02（次品区）" value="MUSEKW02" />
                <el-option label="MUSEKW01（正品区）" value="MUSEKW01" />
              </el-select>
            </el-form-item>
            <el-form-item v-if="mockSelectedState?.destinationRequired" label="处置去向">
              <el-input
                v-model="mockForm.destination"
                data-testid="wms-returns-defective-destination-input"
                placeholder="必填（处置必有落点）"
                style="width: 220px"
              />
            </el-form-item>
            <el-form-item>
              <el-button
                type="primary"
                data-testid="wms-returns-defective-submit"
                @click="submitMockDefective"
              >
                提交处置
              </el-button>
            </el-form-item>
          </el-form>
          <p v-if="dispResult" class="result-panel" data-testid="wms-returns-defective-result">
            {{ dispResult }}
          </p>
          <div
            v-if="mockSelectedState?.actionType === 'DISPOSE'"
            class="destroy-panel"
            data-testid="wms-returns-defective-destroy-panel"
          >
            <p class="guide-title">弃置须走销毁三段链：申请（二次确认）→ 审批 → 执行留痕</p>
            <el-form inline class="filter-form">
              <el-form-item label="二次确认">
                <el-checkbox
                  v-model="mockForm.destroyConfirmed"
                  data-testid="wms-returns-defective-destroy-confirm-checkbox"
                >
                  已核对，确认提交销毁审批
                </el-checkbox>
              </el-form-item>
              <el-form-item>
                <el-button
                  type="primary"
                  data-testid="wms-returns-defective-destroy-submit"
                  @click="submitMockDestruction"
                >
                  申请销毁
                </el-button>
              </el-form-item>
            </el-form>
            <p v-if="mockDestroyResult" data-testid="wms-returns-defective-destroy-result">
              {{ mockDestroyResult }}
            </p>
          </div>
          <p class="note">
            处置选项由处置状态配置集动态下发（次品处理页可维护）；DISPOSE（弃置）态提交回原文
            拦截在上方呈现，并以销毁三段链承接。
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
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
.filter-form {
  margin-bottom: 4px;
}
.load-error {
  margin-bottom: 12px;
}
.result-panel {
  border: 1px solid #dcdfe6;
  border-left: 4px solid #67c23a;
  background: #f5f7fa;
  padding: 10px 14px;
  margin-bottom: 12px;
}
.destroy-panel {
  border: 1px solid #dcdfe6;
  border-left: 4px solid #e6a23c;
  background: #fdf6ec;
  padding: 10px 14px;
  margin: 12px 0;
}
.guide-title {
  margin: 0 0 8px;
  font-weight: 600;
}
</style>
