<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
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
  closeWmsReturnCounting,
  countWmsReturn,
  getWmsReturnOrder,
  listWmsReturnOrders,
  listWmsReturnLocationCandidates,
  processWmsReturnGoodLines,
  processWmsReturnDefectiveLines,
  type WmsReturnLocationCandidateDto,
  registerWmsReturnArrival,
  returnRecordFromDto,
  requestDestructionGateLocal,
  requestWmsReturnDestruction,
  statusLabel,
  type DispositionStateDto,
  type LocationDirectoryEntryDto,
  type ReturnRecord,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadDispositionSupportSeq = useRequestSeq()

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
  isRealApiMode() ? [] : MOCK_RETURNS.map((r) => ({ ...r, lines: r.lines.map((l) => ({ ...l })) })),
)
const returnsError = ref('')
const returnsBusy = ref(false)
const warehouseTz = computed(
  () =>
    session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone ??
    'UTC',
)

async function loadRealReturns() {
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    returnsError.value = '会话上下文缺失：无当前仓库 id，无法加载退件列表'
    return
  }
  try {
    const page = await listWmsReturnOrders(getApiClient(), { warehouseId, page: 0, size: 50 })
    const settled = await Promise.allSettled(
      page.items.map(async (dto) => {
        const detail = await getWmsReturnOrder(getApiClient(), dto.id)
        return returnRecordFromDto(detail.order, detail.lines, '', session.currentWarehouseCode)
      }),
    )
    returns.value = settled.flatMap((r) => (r.status === 'fulfilled' ? [r.value] : []))
    const failed = settled.find((r) => r.status === 'rejected')
    returnsError.value =
      failed?.status === 'rejected' ? `退件详情加载失败：${pageErrorText(failed.reason)}` : ''
    await loadLineCandidates()
  } catch (error) {
    returnsError.value = `退件列表加载失败：${pageErrorText(error)}`
  }
}

// --- 正品逐行选位（深挖三十五轮，契约 WMS v1.0.32，backend §155）-------------
// 每行候选只下发本仓启用非虚拟正品区库位；候选为空如实空选不回落首个/虚拟位；
// 批量上架整批原子（任一行不合格整批拒绝），不再逐行单发/取目录首个库位。
const lineCandidates = ref<Record<string, WmsReturnLocationCandidateDto[]>>({})
const lineLocationSelection = ref<Record<string, number | undefined>>({})
const lineKey = (orderId: number | undefined, lineId: number | undefined) => `${orderId}:${lineId}`
const pendingGoodLines = (row: ReturnRecord) =>
  row.lines.filter((l) => l.id && l.goodQty > 0 && !l.goodProcessed)

async function loadLineCandidates() {
  const targets = returns.value.filter((r) => r.status === 'counted' && r.id)
  const settled = await Promise.allSettled(
    targets.flatMap((row) =>
      pendingGoodLines(row).map(async (line) => {
        const res = await listWmsReturnLocationCandidates(
          getApiClient(),
          row.id as number,
          line.id as number,
          'GOOD',
        )
        return { key: lineKey(row.id as number, line.id as number), candidates: res.candidates }
      }),
    ),
  )
  const next: Record<string, WmsReturnLocationCandidateDto[]> = {}
  for (const r of settled) if (r.status === 'fulfilled') next[r.value.key] = r.value.candidates
  lineCandidates.value = next
  const failed = settled.find((r) => r.status === 'rejected')
  if (failed?.status === 'rejected')
    returnsError.value = `逐行可选库位加载失败：${pageErrorText(failed.reason)}`
}

async function registerReceipt(row: ReturnRecord) {
  if (realMode) {
    if (!row.id || returnsBusy.value) return
    returnsBusy.value = true
    try {
      await registerWmsReturnArrival(getApiClient(), row.id)
      ElMessage.success('退件已登记到仓：到仓状态以登记时点为准（F3）')
      await loadRealReturns()
    } catch (error) {
      returnsError.value = pageErrorText(error)
    } finally {
      returnsBusy.value = false
    }
    return
  }
  row.status = 'received'
  row.arrivedAtIso = new Date().toISOString()
  ElMessage.success('退件已登记到仓：到仓状态以登记时点为准（F3）')
}

async function count(row: ReturnRecord) {
  if (realMode) {
    if (!row.id || returnsBusy.value) return
    returnsBusy.value = true
    try {
      for (const line of row.lines) {
        if (!line.id) continue
        await countWmsReturn(getApiClient(), row.id, {
          lineId: line.id,
          goodQty: line.goodQty,
          defectiveQty: line.defectiveQty,
        })
      }
      await closeWmsReturnCounting(getApiClient(), row.id, true)
      ElMessage.success('清点完成：正品/次品分流落点以服务端清点结果为准')
      await loadRealReturns()
    } catch (error) {
      returnsError.value = pageErrorText(error)
    } finally {
      returnsBusy.value = false
    }
    return
  }
  for (const line of row.lines) {
    if (line.goodQty + line.defectiveQty !== line.qty) {
      return ElMessage.error(`${line.sku} 清点数（正品+次品）须等于到仓数`)
    }
    line.locationCode = line.defectiveQty > 0 ? 'MUSEKW01 / MUSEKW02' : 'MUSEKW01'
  }
  row.status = 'counted'
  ElMessage.success('清点完成：正品落 MUSEKW01、次品落 MUSEKW02（异常必有落点）')
}

async function putaway(row: ReturnRecord) {
  if (realMode) {
    if (!row.id || returnsBusy.value) return
    const lines = pendingGoodLines(row)
    if (lines.length === 0) {
      returnsError.value = '无待上架正品行（正品量为 0 或已处置）'
      return
    }
    const unselected = lines.filter(
      (l) => lineLocationSelection.value[lineKey(row.id as number, l.id as number)] === undefined,
    )
    if (unselected.length > 0) {
      returnsError.value = `请为每行正品选择上架库位（尚有 ${unselected.length} 行未选，候选为空请先维护正品区库位）`
      return
    }
    returnsBusy.value = true
    try {
      await processWmsReturnGoodLines(
        getApiClient(),
        row.id,
        lines.map((l) => ({
          lineId: l.id as number,
          locationId: lineLocationSelection.value[
            lineKey(row.id as number, l.id as number)
          ] as number,
        })),
      )
      ElMessage.success('退件正品已逐行选位上架，次品隔离存放、不可出库')
      await loadRealReturns()
    } catch (error) {
      returnsError.value = pageErrorText(error)
    } finally {
      returnsBusy.value = false
    }
    return
  }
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
/** 深挖三十轮：次品处置/销毁申请 busy 守卫+成功清表单 */
const defectiveBusy = ref(false)
const destroyBusy = ref(false)

function errorText(error: unknown): string {
  return pageErrorText(error)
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
 * WarehouseOption.id 为真源，装配缺失时回落会话上下文（既有壳层口径），
 * 皆无则 undefined（库位目录不加载、与既有静默口径一致）；壳层切仓即以新仓
 * ID 重载库位目录。mock 语义不变（本页 real 面为 ID 直达，仓库维度仅库位
 * 目录一处）。
 */
const currentWarehouseId = computed<number | undefined>(() => sessionContext().warehouseId)

async function loadDispositionSupport() {
  const isCurrentLoadDispositionSupport = loadDispositionSupportSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const client = getApiClient()
  // 深挖二十二轮：处置状态集与库位目录失败收集后一并落 dispError 区，
  // 刷新失败保留旧目录，不吞成空集
  const errors: string[] = []
  try {
    dispStates.value = await listDispositionStates(client, 'RETURN_LINE')
    if (!isCurrentLoadDispositionSupport()) return
  } catch (error) {
    if (!isCurrentLoadDispositionSupport()) return
    errors.push(`处置状态集目录加载失败：${errorText(error)}`)
  }
  const warehouseId = currentWarehouseId.value
  if (warehouseId !== undefined) {
    try {
      locationEntries.value = await listWmsLocations(client, warehouseId)
    } catch (error) {
      if (!isCurrentLoadDispositionSupport()) return
      errors.push(`库位目录加载失败：${errorText(error)}`)
    }
  }
  if (!isCurrentLoadDispositionSupport()) return
  dispError.value = errors.join('；')
}

async function submitRealDefective() {
  if (defectiveBusy.value) return
  defectiveBusy.value = true
  try {
    await submitRealDefectiveInner()
  } finally {
    defectiveBusy.value = false
  }
}

async function submitRealDefectiveInner() {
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
    // 成功清处置表单（保留退件单/行 ID 供销毁链直达，防残留状态重复处置）
    realForm.dispositionCode = ''
    realForm.locationId = undefined
    realForm.destination = ''
    ElMessage.success('次品部分已处置')
  } catch (error) {
    // DISPOSE 态的 400 在此原文呈现，下方销毁三段链入口同步引导（不吞）
    dispError.value = errorText(error)
  }
}

async function submitRealDestruction() {
  if (destroyBusy.value) return
  destroyBusy.value = true
  try {
    await submitRealDestructionInner()
  } finally {
    destroyBusy.value = false
  }
}

async function submitRealDestructionInner() {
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
    // 成功清销毁表单（落点/二次确认重置，防残留确认重复申请；结果区保留可见）
    destroyForm.locationId = undefined
    destroyForm.confirmed = false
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
    dispError.value = `${pageErrorText(res)}`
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
  // 成功清处置表单（防残留选择重复处置）
  mockForm.returnCode = ''
  mockForm.dispositionCode = ''
  mockForm.locationCode = 'MUSEKW02'
  mockForm.destination = ''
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
  mockForm.destroyConfirmed = false
  ElMessage.success('销毁申请已提交，进入待审批')
}

// --- 次品逐行批量处置（深挖三十六轮，契约 WMS v1.0.33，backend §156）---
// 逐行各选处置状态（配置集动态下发）+ 次品区候选库位（part=DEFECTIVE，
// 只回次品区启用非虚拟位）+ 去向（状态要求时必填），整批原子提交
// process-defective-lines：任一行不合格整批拒绝、无半批中间态。mock
// 本地同语义（全量预检通过才逐行落标记）。单行直达面（上方）不变。
const batchOrderCode = ref('')
const batchSelections = reactive<
  Record<
    string,
    {
      dispositionCode: string
      locationId: number | undefined
      locationCode: string
      destination: string
    }
  >
>({})
const batchCandidates = ref<Record<string, WmsReturnLocationCandidateDto[]>>({})
const batchBusy = ref(false)
const batchResult = ref('')
const pendingDefectiveLines = (row: ReturnRecord) =>
  row.lines.filter((l) => l.defectiveQty > 0 && !l.defectiveProcessed)
const batchOrders = computed(() =>
  returns.value.filter((r) => r.status === 'counted' && pendingDefectiveLines(r).length > 0),
)
const batchOrder = computed(() => returns.value.find((r) => r.code === batchOrderCode.value))
function batchSelection(row: ReturnRecord, line: ReturnRecord['lines'][number]) {
  const key = `${row.code}:${line.id ?? line.sku}`
  if (!batchSelections[key])
    batchSelections[key] = {
      dispositionCode: '',
      locationId: undefined,
      locationCode: 'MUSEKW02',
      destination: '',
    }
  return batchSelections[key]
}
function batchStateOf(code: string) {
  return defectiveStateOptions.value.find((st) => st.code === code)
}
async function loadBatchCandidates() {
  const row = batchOrder.value
  if (!realMode || !row?.id) return
  const settled = await Promise.allSettled(
    pendingDefectiveLines(row)
      .filter((line) => line.id)
      .map(async (line) => {
        const res = await listWmsReturnLocationCandidates(
          getApiClient(),
          row.id as number,
          line.id as number,
          'DEFECTIVE',
        )
        return { key: lineKey(row.id as number, line.id as number), candidates: res.candidates }
      }),
  )
  const next: Record<string, WmsReturnLocationCandidateDto[]> = {}
  for (const r of settled) if (r.status === 'fulfilled') next[r.value.key] = r.value.candidates
  batchCandidates.value = next
  const failed = settled.find((r) => r.status === 'rejected')
  if (failed?.status === 'rejected')
    dispError.value = `次品逐行可选库位加载失败：${pageErrorText(failed.reason)}`
}
watch(batchOrderCode, (code) => {
  // D-127-01：提交成功后程序清选中（code=''）不得清掉刚写入的结果面板；
  // 仅用户改选新单时清旧结果。
  if (code) batchResult.value = ''
  void loadBatchCandidates()
})
async function submitBatchDefective() {
  if (batchBusy.value) return
  dispError.value = ''
  batchResult.value = ''
  const row = batchOrder.value
  if (!row) {
    dispError.value = '请选择已清点且含待处置次品行的退件单后批量处置'
    return
  }
  const lines = pendingDefectiveLines(row)
  // 全量预检（与服务端整批原子同口径）：任一行不合格整批不提交
  for (const line of lines) {
    const sel = batchSelection(row, line)
    const state = batchStateOf(sel.dispositionCode)
    if (!state) {
      dispError.value = `${line.sku} 行未选择次品处置状态（整批未提交）`
      return
    }
    if (
      (state.actionType === 'PUTAWAY_DEFECTIVE' || state.actionType === 'PUTAWAY_POSITIVE') &&
      (realMode ? sel.locationId === undefined : !sel.locationCode)
    ) {
      dispError.value = `${line.sku} 行未选择落点库位（整批未提交）`
      return
    }
    if (state.destinationRequired && !sel.destination.trim()) {
      dispError.value = `${line.sku} 行处置去向必填（整批未提交）`
      return
    }
  }
  batchBusy.value = true
  try {
    if (realMode) {
      if (!row.id || lines.some((l) => !l.id)) {
        dispError.value = '退件单/行 ID 缺失，无法批量处置'
        return
      }
      const order = await processWmsReturnDefectiveLines(
        getApiClient(),
        row.id,
        lines.map((line) => {
          const sel = batchSelection(row, line)
          const state = batchStateOf(sel.dispositionCode)
          return {
            lineId: line.id as number,
            dispositionCode: sel.dispositionCode,
            ...(state &&
            (state.actionType === 'PUTAWAY_DEFECTIVE' || state.actionType === 'PUTAWAY_POSITIVE')
              ? { locationId: sel.locationId as number }
              : {}),
            ...(state?.destinationRequired ? { destination: sel.destination.trim() } : {}),
          }
        }),
      )
      batchOrderCode.value = ''
      batchResult.value = `批量处置完成：退件单 ${order.docNo}（状态 ${order.status}），${lines.length} 行次品整批原子处置`
      await loadRealReturns()
    } else {
      // mock 全量预检后才落标记（整批原子本地同语义）
      const outcomes = lines.map((line) => {
        const sel = batchSelection(row, line)
        const state = batchStateOf(sel.dispositionCode)
        return processDefectiveLocal(
          dispStates.value,
          {
            dispositionCode: sel.dispositionCode,
            locationId:
              state &&
              (state.actionType === 'PUTAWAY_DEFECTIVE' || state.actionType === 'PUTAWAY_POSITIVE')
                ? (MOCK_LOCATION_IDS[sel.locationCode] ?? null)
                : null,
            destination: state?.destinationRequired ? sel.destination : null,
          },
          { repairDocNo: `RPR${String(Date.now()).slice(-8)}` },
        )
      })
      const failed = outcomes.find((o) => !o.ok)
      if (failed) {
        dispError.value = `${pageErrorText(failed)}（整批未处置）`
        return
      }
      lines.forEach((line, i) => {
        const sel = batchSelection(row, line)
        line.defectiveProcessed = true
        line.defectiveDispositionCode = sel.dispositionCode
        line.dispositionDocNo = outcomes[i].value?.dispositionDocNo
        line.dispositionDestination = outcomes[i].value?.dispositionDestination
      })
      batchOrderCode.value = ''
      batchResult.value = `批量处置完成：${row.code} ${lines.length} 行次品整批原子处置（本地演示）`
    }
    ElMessage.success('次品逐行批量处置完成')
  } catch (error) {
    dispError.value = errorText(error)
  } finally {
    batchBusy.value = false
  }
}

onMounted(() => {
  if (realMode) {
    void loadDispositionSupport()
    void loadRealReturns()
  }
})

/** 壳层切仓 → 以新仓装配 ID 重载库位目录（real；mock 语义不变） */
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode) {
      void loadDispositionSupport()
      void loadRealReturns()
    }
  },
)
</script>

<template>
  <div>
    <h2 class="page-title">退件处理（{{ session.currentWarehouseCode }}）</h2>
    <el-alert
      v-if="realMode && activeTab !== 'defective'"
      type="info"
      :closable="false"
      style="margin-bottom: 12px"
      data-testid="wms-returns-real-note"
      title="收货登记 / 清点 / 上架三页签已接通真实服务：列表按当前仓库下发，正品逐行选位批量上架（整批原子）。"
    />
    <el-alert
      v-if="returnsError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      :title="returnsError"
      data-testid="wms-returns-error"
    />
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
                :disabled="returnsBusy"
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
                :disabled="returnsBusy"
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
          <el-table-column label="正品上架库位（逐行选位）" min-width="260">
            <template #default="{ row }">
              <template v-if="realMode && row.status === 'counted'">
                <div v-for="line in pendingGoodLines(row)" :key="line.id" class="line-location">
                  <span>{{ line.sku }} ×{{ line.goodQty }}</span>
                  <el-select
                    v-model="lineLocationSelection[lineKey(row.id, line.id)]"
                    placeholder="选择正品区库位"
                    size="small"
                    style="width: 190px"
                    :data-testid="`wms-returns-putaway-line-location-${row.code}-${line.id}`"
                  >
                    <el-option
                      v-for="loc in lineCandidates[lineKey(row.id, line.id)] ?? []"
                      :key="loc.locationId"
                      :label="`${loc.code}（${loc.zoneCode}）`"
                      :value="loc.locationId"
                    />
                  </el-select>
                  <span
                    v-if="(lineCandidates[lineKey(row.id, line.id)] ?? []).length === 0"
                    class="note"
                    >无可选正品区库位</span
                  >
                </div>
                <span v-if="pendingGoodLines(row).length === 0">无待上架正品行</span>
              </template>
              <template v-else>{{ row.lines[0]?.locationCode }}</template>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="110">
            <template #default="{ row }">
              <el-button
                v-if="row.status === 'counted'"
                size="small"
                type="primary"
                :data-testid="`wms-returns-row-putaway-${row.code}`"
                :disabled="returnsBusy"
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
                :loading="defectiveBusy"
                :disabled="defectiveBusy"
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
                  :loading="destroyBusy"
                  :disabled="destroyBusy"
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
            处置选项由处置状态配置集动态下发（次品处理页可维护）；本面以退件单 ID + 行 ID
            直达（列表见收货登记页签）。DISPOSE（弃置）态提交回 400 原文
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
                :loading="defectiveBusy"
                :disabled="defectiveBusy"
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
                  :loading="destroyBusy"
                  :disabled="destroyBusy"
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
        <div class="batch-panel">
          <p class="guide-title">次品逐行批量处置（整批原子，任一行不合格整批拒绝）</p>
          <el-form inline class="filter-form">
            <el-form-item label="退件单">
              <el-select
                v-model="batchOrderCode"
                data-testid="wms-returns-defective-batch-order-select"
                placeholder="选择已清点退件单"
                style="width: 280px"
              >
                <el-option
                  v-for="r in batchOrders"
                  :key="r.code"
                  :label="`${r.code}（待处置次品 ${pendingDefectiveLines(r).length} 行）`"
                  :value="r.code"
                />
              </el-select>
            </el-form-item>
            <el-form-item>
              <el-button
                type="primary"
                data-testid="wms-returns-defective-batch-submit"
                :loading="batchBusy"
                :disabled="batchBusy || !batchOrder"
                @click="submitBatchDefective"
              >
                整批提交处置
              </el-button>
            </el-form-item>
          </el-form>
          <template v-if="batchOrder">
            <div
              v-for="line in pendingDefectiveLines(batchOrder)"
              :key="line.id ?? line.sku"
              class="line-location"
            >
              <span>{{ line.sku }} 次品 ×{{ line.defectiveQty }}</span>
              <el-select
                v-model="batchSelection(batchOrder, line).dispositionCode"
                placeholder="选择处置状态"
                size="small"
                style="width: 240px"
                :data-testid="`wms-returns-defective-line-state-${batchOrder.code}-${line.id ?? line.sku}`"
              >
                <el-option
                  v-for="st in defectiveStateOptions"
                  :key="st.code"
                  :label="`${st.name}（${st.code} · ${DISPOSITION_ACTION_TYPE_LABELS[st.actionType]}）`"
                  :value="st.code"
                />
              </el-select>
              <el-select
                v-if="
                  batchStateOf(batchSelection(batchOrder, line).dispositionCode) &&
                  (batchStateOf(batchSelection(batchOrder, line).dispositionCode)?.actionType ===
                    'PUTAWAY_DEFECTIVE' ||
                    batchStateOf(batchSelection(batchOrder, line).dispositionCode)?.actionType ===
                      'PUTAWAY_POSITIVE')
                "
                v-model="batchSelection(batchOrder, line).locationId"
                placeholder="选择次品区库位"
                size="small"
                style="width: 200px"
                :data-testid="`wms-returns-defective-line-location-${batchOrder.code}-${line.id ?? line.sku}`"
              >
                <template v-if="realMode">
                  <el-option
                    v-for="loc in batchCandidates[lineKey(batchOrder.id, line.id)] ?? []"
                    :key="loc.locationId"
                    :label="`${loc.code}（${loc.zoneCode}）`"
                    :value="loc.locationId"
                  />
                </template>
              </el-select>
              <el-select
                v-if="
                  !realMode &&
                  batchStateOf(batchSelection(batchOrder, line).dispositionCode) &&
                  (batchStateOf(batchSelection(batchOrder, line).dispositionCode)?.actionType ===
                    'PUTAWAY_DEFECTIVE' ||
                    batchStateOf(batchSelection(batchOrder, line).dispositionCode)?.actionType ===
                      'PUTAWAY_POSITIVE')
                "
                v-model="batchSelection(batchOrder, line).locationCode"
                size="small"
                style="width: 200px"
                :data-testid="`wms-returns-defective-line-location-code-${batchOrder.code}-${line.id ?? line.sku}`"
              >
                <el-option label="MUSEKW02（次品区）" value="MUSEKW02" />
                <el-option label="MUSEKW01（正品区）" value="MUSEKW01" />
              </el-select>
              <span
                v-if="
                  realMode &&
                  batchStateOf(batchSelection(batchOrder, line).dispositionCode)?.actionType ===
                    'PUTAWAY_DEFECTIVE' &&
                  (batchCandidates[lineKey(batchOrder.id, line.id)] ?? []).length === 0
                "
                class="note"
                >无可选次品区库位</span
              >
              <el-input
                v-if="
                  batchStateOf(batchSelection(batchOrder, line).dispositionCode)
                    ?.destinationRequired
                "
                v-model="batchSelection(batchOrder, line).destination"
                placeholder="处置去向（必填）"
                size="small"
                style="width: 200px"
                :data-testid="`wms-returns-defective-line-destination-${batchOrder.code}-${line.id ?? line.sku}`"
              />
            </div>
          </template>
          <p
            v-if="batchResult"
            class="result-panel"
            data-testid="wms-returns-defective-batch-result"
          >
            {{ batchResult }}
          </p>
        </div>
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
.load-error {
  margin-bottom: 12px;
}
.result-panel {
  border: 1px solid var(--fs-border);
  border-left: 4px solid var(--fs-success);
  background: var(--fs-surface-muted, #f5f7fa);
  padding: 10px 14px;
  margin-bottom: 12px;
}
.batch-panel {
  border: 1px solid var(--fs-border);
  border-left: 4px solid var(--fs-navy-600);
  background: var(--fs-surface-muted, #f5f7fa);
  padding: 10px 14px;
  margin: 12px 0;
}
.destroy-panel {
  border: 1px solid var(--fs-border);
  border-left: 4px solid var(--fs-exception);
  background: var(--fs-tag-exception-bg);
  padding: 10px 14px;
  margin: 12px 0;
}
.line-location {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 2px 0;
}
.guide-title {
  margin: 0 0 8px;
  font-weight: 600;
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
