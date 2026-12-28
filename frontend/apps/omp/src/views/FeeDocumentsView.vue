<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  ADJUSTMENT_WARNING,
  CURRENCY_OPTIONS,
  FEE_DOCUMENT_STATUS_LABELS,
  GENERIC_FEE_RELATED_DOC_TYPE_LABELS,
  GENERIC_FEE_STATUS_LABELS,
  MOCK_CUSTOMERS,
  sharedMockBillingState,
  MOCK_FEE_ITEMS,
  adjustOmpFeeDocument,
  applyFeeDocumentAdjustment,
  canAdjustFeeDocument,
  canCreateGenericFeeActor,
  canRecalculateFeeDocument,
  canViewGenericFeeActor,
  canVoidGenericFeeActor,
  createGenericFeeRecordLocal,
  createOmpGenericFeeRecord,
  customerCodeDirectory,
  feeDocumentCostTotal,
  feeDocumentFromDto,
  feeDocumentReceivableTotal,
  formatMoney,
  genericFeeRecordFromDto,
  getOmpFeeDocument,
  getApiClient,
  getMockGenericFeeState,
  isRealApiMode,
  listGenericFeeRecordsLocal,
  listOmpCustomers,
  listOmpFeeDocuments,
  listOmpFeeItems,
  listOmpGenericFeeRecords,
  profitOf,
  profitRateOf,
  recalculateFeeDocument,
  recalculateOmpFeeDocument,
  voidGenericFeeRecordLocal,
  voidOmpGenericFeeRecord,
  type CustomerDto,
  type FeeDocumentRecord,
  type GenericFeeRecord,
  type GenericFeeRecordStatus,
  type GenericFeeRelatedDocType,
  type ResponsibilityActor,
  pageErrorText,
} from '@fleex/shared'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'
import { session } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadGenericFeesSeq = useRequestSeq()
const loadGenericFeeCustomersSeq = useRequestSeq()

/** #34 业务费用列表 + 费用单详情（费用详情/成本详情双页签、手动调整入口、重新计费） */
// mock 同账单例（深挖三十轮）：调整写回后账单页/成本对账同仓可见
const billingState = sharedMockBillingState()
const docs = ref<FeeDocumentRecord[]>(isRealApiMode() ? [] : billingState.feeDocuments)
const customerFilter = ref<number | string>('')
const statusFilter = ref('')

const filtered = computed(() =>
  docs.value.filter(
    (d) =>
      (realMode || !customerFilter.value || d.customerCode === customerFilter.value) &&
      (!statusFilter.value || d.status === statusFilter.value),
  ),
)

const detail = ref<FeeDocumentRecord | null>(null)
const detailVisible = ref(false)
const detailTab = ref('receivable')
async function openDetail(doc: FeeDocumentRecord) {
  detailTab.value = 'receivable'
  if (realMode) {
    try {
      const dto = await getOmpFeeDocument(getApiClient(), doc.id)
      detail.value = feeDocumentFromDto(dto, {
        customerCode: doc.customerCode,
        warehouseCode: doc.warehouseCode,
      })
    } catch (e) {
      ElMessage.error(`费用单详情加载失败：${pageErrorText(e)}`)
      return
    }
  } else {
    detail.value = doc
  }
  detailVisible.value = true
}

const receivableLines = computed(
  () => detail.value?.lines.filter((l) => l.side === 'RECEIVABLE') ?? [],
)
const costLines = computed(() => detail.value?.lines.filter((l) => l.side === 'COST') ?? [])

// ---- 手动调整（增值服务勾选 + 人工增减行；调整后不可重新计费须明示并二次确认） ----
const adjustVisible = ref(false)
const adjustForm = reactive({ feeItemId: '', qty: 1, name: '', amount: '' })
// 深挖二十六轮：手动调整弹窗脏守卫（tracker+离开+关闭路）
const {
  markClean: markAdjustClean,
  onClosed: onAdjustClosed,
  beforeClose: adjustBeforeClose,
  saving: adjustSaving,
  runSaving: runAdjustSaving,
  requestClose: requestCloseAdjust,
} = useDirtyFormDialog(() => (adjustVisible.value ? { ...adjustForm } : null), {
  leave: 'omp-fee-documents-adjust-dirty-leave-dialog',
  close: 'omp-fee-documents-adjust-dirty-close-dialog',
})
const valueAddedItems = ref<Array<{ id: string; name: string }>>(
  MOCK_FEE_ITEMS.filter((f) => f.category === '增值服务' && f.enabled).map((f) => ({
    id: f.id,
    name: f.name,
  })),
)

function openAdjust(doc: FeeDocumentRecord) {
  if (!canAdjustFeeDocument(doc)) return ElMessage.error('仅已计费费用单可手动调整')
  detail.value = doc
  adjustForm.feeItemId = ''
  adjustForm.qty = 1
  adjustForm.name = ''
  adjustForm.amount = ''
  adjustVisible.value = true
  markAdjustClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitAdjust(...args: Parameters<typeof submitAdjustInner>) {
  await runAdjustSaving(async () => {
    await submitAdjustInner(...args)
  })
}
async function submitAdjustInner() {
  const doc = detail.value
  if (!doc) return
  if (adjustForm.amount.trim() && !Number.isFinite(Number(adjustForm.amount))) {
    return ElMessage.error('调整金额须为有限数字')
  }
  try {
    await confirmBox(ADJUSTMENT_WARNING, '手动调整确认', {
      testId: 'omp-fee-documents-adjust-dialog',
      type: 'warning',
    })
  } catch {
    return // 取消即中止，不落调整
  }
  try {
    if (realMode) {
      // backend §153 前整面接线：金额由调用方按次给出（勾选增值服务
      // 时单次金额 × 件数，行名取费用项名；人工行名称+金额）
      const item = valueAddedItems.value.find((f) => f.id === adjustForm.feeItemId)
      const amount = Number(adjustForm.amount)
      if (!adjustForm.amount.trim() || !Number.isFinite(amount)) {
        return ElMessage.error('调整金额须填写有限数字（勾选增值服务时为单次金额）')
      }
      const name = item ? item.name : adjustForm.name.trim()
      if (!name) return ElMessage.error('人工调整行须填写名称')
      const result = await adjustOmpFeeDocument(getApiClient(), doc.id, {
        feeItemId: item ? Number(item.id) : null,
        name,
        amount: item ? amount * adjustForm.qty : amount,
      })
      const next = feeDocumentFromDto(result.document, {
        customerCode: doc.customerCode,
        warehouseCode: doc.warehouseCode,
      })
      docs.value = docs.value.map((d) => (d.docNo === next.docNo ? next : d))
      detail.value = next
      markAdjustClean()
      adjustVisible.value = false
      ElMessage.success(`已调整：${result.warning ?? ADJUSTMENT_WARNING}`)
      return
    }
    const next = applyFeeDocumentAdjustment(doc, {
      feeItemId: adjustForm.feeItemId || undefined,
      qty: adjustForm.qty,
      name: adjustForm.name || undefined,
      amount: adjustForm.amount || undefined,
    })
    docs.value = docs.value.map((d) => (d.docNo === next.docNo ? next : d))
    billingState.feeDocuments = docs.value
    detail.value = next
    markAdjustClean()
    adjustVisible.value = false
    ElMessage.success(`已调整：${ADJUSTMENT_WARNING}`)
  } catch (e) {
    ElMessage.error(pageErrorText(e))
  }
}

// ---- 通用费用记录（D0003：头程泛化记账，契约 OMP v1.0.24） ----
// 创建只记账不扣款、随账单汇集出账过账、作废仅未出账终态。权限门控按
// 契约挂点：查看 OMP-10.1.1、创建 OMP-10.1.7、作废 OMP-10.1.7/10.1.5
// （呈现门控 + 服务端 403 原文兜底）。real 走契约端点不回落演示数据；
// mock 走 shared 本地引擎，状态与应收账单页跨页共享同一本账。mock 会话
// 未下发权限集时按超级管理员全通财务节点（与 mock 登录口径一致）。
const realMode = isRealApiMode()
const actor = computed<ResponsibilityActor>(() => {
  const permissions = session.result?.permissions ?? []
  return {
    account: session.result?.profile.account ?? 'omp-admin',
    employeeId: null,
    permissions: !realMode && permissions.length === 0 ? ['OMP-10'] : permissions,
  }
})
const canViewGenericFee = computed(() => canViewGenericFeeActor(actor.value))
const canCreateGenericFee = computed(() => canCreateGenericFeeActor(actor.value))
const canVoidGenericFee = computed(() => canVoidGenericFeeActor(actor.value))

function todayString(): string {
  const now = new Date()
  const mm = String(now.getMonth() + 1).padStart(2, '0')
  const dd = String(now.getDate()).padStart(2, '0')
  return `${now.getFullYear()}-${mm}-${dd}`
}

const gfState = getMockGenericFeeState()
const gfRecords = ref<GenericFeeRecord[]>([])
const gfError = ref('')
const gfRealCustomers = ref<CustomerDto[]>([])
const gfCustomerKey = ref<number | string | undefined>(realMode ? undefined : '5PAE001')
const gfStatusFilter = ref<GenericFeeRecordStatus | ''>('')
const gfCurrencyFilter = ref('')
const gfCustomerOptions = computed(() =>
  realMode
    ? gfRealCustomers.value.map((c) => ({
        value: c.id as number | string,
        label: `${c.code} ${c.name}`,
      }))
    : MOCK_CUSTOMERS.map((c) => ({
        value: c.code as number | string,
        label: `${c.code} ${c.name}`,
      })),
)

function gfErrorText(error: unknown): string {
  return pageErrorText(error)
}

async function loadGenericFees() {
  const isCurrentLoadGenericFees = loadGenericFeesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!canViewGenericFee.value) {
    gfRecords.value = []
    return
  }
  gfError.value = ''
  if (realMode) {
    const customerId = typeof gfCustomerKey.value === 'number' ? gfCustomerKey.value : undefined
    if (customerId === undefined) return
    try {
      const dtos = await listOmpGenericFeeRecords(
        getApiClient(),
        customerId,
        gfStatusFilter.value || undefined,
      )
      const directory = customerCodeDirectory(gfRealCustomers.value)
      // 契约列表无币种参数，币种筛选在回读集上同口径过滤（登记 §55）
      gfRecords.value = dtos
        .map((dto) => genericFeeRecordFromDto(dto, { customerCodeById: directory }))
        .filter((r) => !gfCurrencyFilter.value || r.currency === gfCurrencyFilter.value)
    } catch (error) {
      if (!isCurrentLoadGenericFees()) return
      gfError.value = `通用费用记录加载失败：${gfErrorText(error)}`
    }
    return
  }
  if (!isCurrentLoadGenericFees()) return
  gfRecords.value = listGenericFeeRecordsLocal(gfState, {
    customerCode: String(gfCustomerKey.value ?? ''),
    status: gfStatusFilter.value,
    currency: gfCurrencyFilter.value,
  })
}

async function loadGenericFeeCustomers() {
  const isCurrentLoadGenericFeeCustomers = loadGenericFeeCustomersSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    gfRealCustomers.value = await listOmpCustomers(getApiClient())
    if (!isCurrentLoadGenericFeeCustomers()) return
    if (gfCustomerKey.value === undefined && gfRealCustomers.value.length > 0) {
      gfCustomerKey.value = gfRealCustomers.value[0]!.id
    }
    await loadGenericFees()
    if (!isCurrentLoadGenericFeeCustomers()) return
  } catch (error) {
    if (!isCurrentLoadGenericFeeCustomers()) return
    gfError.value = `客户目录加载失败：${gfErrorText(error)}`
  }
}

/**
 * 费用单本体 real 整面接线（深挖三十三轮，销 §119 锁藏登记）：
 * 列表按客户（契约 customerId 必填）、详情/调整/重新计费走端点；
 * 增值服务勾选目录走 fee-items（VALUE_ADDED 启用项）。
 */
const feeDocsError = ref('')
const loadFeeDocumentsSeq = useRequestSeq()
async function loadFeeDocuments() {
  if (!realMode) return
  const customerId = typeof customerFilter.value === 'number' ? customerFilter.value : undefined
  if (customerId === undefined) {
    docs.value = []
    return
  }
  const isCurrent = loadFeeDocumentsSeq.begin()
  try {
    const dtos = await listOmpFeeDocuments(getApiClient(), customerId)
    if (!isCurrent()) return
    const customer = gfRealCustomers.value.find((c) => c.id === customerId)
    docs.value = dtos.map((dto) =>
      feeDocumentFromDto(dto, {
        customerCode: customer?.code ?? String(customerId),
        warehouseCode: dto.warehouseId ? `#${dto.warehouseId}` : '',
      }),
    )
    feeDocsError.value = ''
  } catch (error) {
    if (!isCurrent()) return
    feeDocsError.value = `费用单加载失败：${pageErrorText(error)}`
  }
}

async function loadValueAddedItems() {
  if (!realMode) return
  try {
    const items = await listOmpFeeItems(getApiClient())
    valueAddedItems.value = items
      .filter((f) => f.category === 'VALUE_ADDED' && f.enabled)
      .map((f) => ({ id: String(f.id), name: f.name }))
  } catch {
    // 目录失败不灭调整面：勾选为空，人工行仍可用；错误由调整提交原文兜底
    valueAddedItems.value = []
  }
}

onMounted(() => {
  if (realMode) {
    void loadGenericFeeCustomers().then(() => {
      if (customerFilter.value === '' && gfRealCustomers.value.length > 0) {
        customerFilter.value = gfRealCustomers.value[0]!.id
      }
      void loadFeeDocuments()
    })
    void loadValueAddedItems()
  } else void loadGenericFees()
})

// 创建补入费用
const gfCreateVisible = ref(false)
const gfCreateForm = reactive({
  customerKey: undefined as number | string | undefined,
  amount: '',
  currency: 'USD',
  remark: '',
  relatedDocType: '' as GenericFeeRelatedDocType | '',
  relatedDocNo: '',
  businessDate: todayString(),
})
// 深挖二十六轮：创建补入费用弹窗脏守卫（tracker+离开+关闭路）
const {
  markClean: markGfCreateClean,
  onClosed: onGfCreateClosed,
  beforeClose: gfCreateBeforeClose,
  saving: gfCreateSaving,
  runSaving: runGfCreateSaving,
  requestClose: requestCloseGfCreate,
} = useDirtyFormDialog(() => (gfCreateVisible.value ? { ...gfCreateForm } : null), {
  leave: 'omp-generic-fee-create-dirty-leave-dialog',
  close: 'omp-generic-fee-create-dirty-close-dialog',
})

function openGenericFeeCreate() {
  gfCreateForm.customerKey = gfCustomerKey.value
  gfCreateForm.amount = ''
  gfCreateForm.currency = 'USD'
  gfCreateForm.remark = ''
  gfCreateForm.relatedDocType = ''
  gfCreateForm.relatedDocNo = ''
  gfCreateForm.businessDate = todayString()
  gfCreateVisible.value = true
  markGfCreateClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitGenericFeeCreate(...args: Parameters<typeof submitGenericFeeCreateInner>) {
  await runGfCreateSaving(async () => {
    await submitGenericFeeCreateInner(...args)
  })
}
async function submitGenericFeeCreateInner() {
  gfError.value = ''
  // 关联单据类型与单号同有同无（前端先行校验，服务端原文兜底）
  if (Boolean(gfCreateForm.relatedDocType) !== Boolean(gfCreateForm.relatedDocNo.trim())) {
    gfError.value = '关联单据类型与单号须同时填写或同时留空'
    return
  }
  // 深挖二十八轮：NaN/Infinity 拦截（Number.isFinite），防非有限金额下发
  if (
    !gfCreateForm.amount.trim() ||
    !Number.isFinite(Number(gfCreateForm.amount)) ||
    Number(gfCreateForm.amount) === 0
  ) {
    gfError.value = '金额须为非零有限数字（可负冲减）'
    return
  }
  if (realMode) {
    const customerId =
      typeof gfCreateForm.customerKey === 'number' ? gfCreateForm.customerKey : undefined
    if (customerId === undefined) {
      gfError.value = '请选择客户'
      return
    }
    try {
      const dto = await createOmpGenericFeeRecord(getApiClient(), {
        customerId,
        amount: Number(gfCreateForm.amount),
        currency: gfCreateForm.currency,
        remark: gfCreateForm.remark.trim() || null,
        relatedDocType: gfCreateForm.relatedDocType || null,
        relatedDocNo: gfCreateForm.relatedDocNo.trim() || null,
        businessDate: gfCreateForm.businessDate || null,
      })
      markGfCreateClean()
      gfCreateVisible.value = false
      ElMessage.success(`通用费用记录 ${dto.docNo} 已记账（只记账不扣款，随账单汇集出账）`)
      gfCustomerKey.value = customerId
      await loadGenericFees()
    } catch (error) {
      gfError.value = `创建补入费用失败：${gfErrorText(error)}`
    }
    return
  }
  try {
    const record = createGenericFeeRecordLocal(
      gfState,
      {
        customerCode: String(gfCreateForm.customerKey ?? ''),
        amount: gfCreateForm.amount,
        currency: gfCreateForm.currency,
        remark: gfCreateForm.remark,
        relatedDocType: gfCreateForm.relatedDocType || null,
        relatedDocNo: gfCreateForm.relatedDocNo,
        businessDate: gfCreateForm.businessDate || null,
        today: todayString(),
        nowIso: new Date().toISOString(),
      },
      actor.value,
    )
    markGfCreateClean()
    gfCreateVisible.value = false
    ElMessage.success(`通用费用记录 ${record.docNo} 已记账（只记账不扣款，随账单汇集出账）`)
    gfCustomerKey.value = record.customerCode
    await loadGenericFees()
  } catch (e) {
    gfError.value = pageErrorText(e)
  }
}

// 详情与作废
const gfDetail = ref<GenericFeeRecord | null>(null)
const gfDetailVisible = ref(false)
function openGenericFeeDetail(record: GenericFeeRecord) {
  gfDetail.value = record
  gfDetailVisible.value = true
}

const gfVoidVisible = ref(false)
const gfVoidReason = ref('')
// 深挖二十六轮：作废通用费用弹窗脏守卫（只看作废原因）
const {
  markClean: markGfVoidClean,
  onClosed: onGfVoidClosed,
  beforeClose: gfVoidBeforeClose,
  saving: gfVoidSaving,
  runSaving: runGfVoidSaving,
  requestClose: requestCloseGfVoid,
} = useDirtyFormDialog(() => (gfVoidVisible.value ? { reason: gfVoidReason.value } : null), {
  leave: 'omp-generic-fee-void-dirty-leave-dialog',
  close: 'omp-generic-fee-void-dirty-close-dialog',
})
const gfVoidTarget = ref<GenericFeeRecord | null>(null)
function openGenericFeeVoid(record: GenericFeeRecord) {
  gfVoidTarget.value = record
  gfVoidReason.value = ''
  gfVoidVisible.value = true
  markGfVoidClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitGenericFeeVoid(...args: Parameters<typeof submitGenericFeeVoidInner>) {
  await runGfVoidSaving(async () => {
    await submitGenericFeeVoidInner(...args)
  })
}
async function submitGenericFeeVoidInner() {
  const target = gfVoidTarget.value
  if (!target) return
  gfError.value = ''
  if (realMode) {
    try {
      await voidOmpGenericFeeRecord(getApiClient(), target.id, gfVoidReason.value.trim() || null)
      markGfVoidClean()
      gfVoidVisible.value = false
      ElMessage.success(`通用费用记录 ${target.docNo} 已作废（终态不可恢复）`)
      await loadGenericFees()
    } catch (error) {
      gfError.value = `作废通用费用记录失败：${gfErrorText(error)}`
    }
    return
  }
  try {
    voidGenericFeeRecordLocal(
      gfState,
      target.id,
      gfVoidReason.value,
      actor.value,
      new Date().toISOString(),
    )
    markGfVoidClean()
    gfVoidVisible.value = false
    ElMessage.success(`通用费用记录 ${target.docNo} 已作废（终态不可恢复）`)
    await loadGenericFees()
  } catch (e) {
    gfError.value = pageErrorText(e)
  }
}

// ---- 重新计费（经任务中心异步执行，失败原因原文透传） ----
const recalculating = ref(false)
async function runRecalculate(doc: FeeDocumentRecord) {
  if (realMode) {
    if (!canRecalculateFeeDocument(doc)) {
      return ElMessage.error(doc.adjusted ? ADJUSTMENT_WARNING : '已出账/仓租费用单不可重新计费')
    }
    if (recalculating.value) return
    recalculating.value = true
    try {
      const task = await recalculateOmpFeeDocument(getApiClient(), doc.id)
      if (task.status === 'FAILED') {
        ElMessage.error(
          `重新计费失败：${task.failureReason ?? ''}（任务 #${task.id} 已落任务中心）`,
        )
      } else {
        ElMessage.success(`重新计费任务 #${task.id} 已完成（任务中心可查）`)
        await loadFeeDocuments()
      }
    } catch (e) {
      ElMessage.error(pageErrorText(e))
    } finally {
      recalculating.value = false
    }
    return
  }
  if (!canRecalculateFeeDocument(doc)) {
    return ElMessage.error(doc.adjusted ? ADJUSTMENT_WARNING : '已出账/仓租费用单不可重新计费')
  }
  const task = recalculateFeeDocument(doc, new Date().toISOString())
  if (task.status === 'FAILED') {
    ElMessage.error(`重新计费失败：${task.failureReason ?? ''}（任务 #${task.id} 已落任务中心）`)
  } else {
    ElMessage.success(`重新计费任务 #${task.id} 已完成（任务中心可查）`)
  }
}
</script>

<template>
  <div>
    <h2>业务费用</h2>
    <el-alert
      v-if="realMode && customerFilter === ''"
      type="info"
      :closable="false"
      style="margin-bottom: 12px"
      title="费用单已接通真实数据：请选择客户加载该客户费用单（契约按客户查询）。"
      data-testid="omp-fee-documents-real-note"
    />
    <el-alert
      v-if="feeDocsError"
      type="error"
      show-icon
      :closable="false"
      style="margin-bottom: 12px"
      :title="feeDocsError"
      data-testid="omp-fee-documents-error"
    />
    <div style="display: flex; gap: 12px; margin-bottom: 12px">
      <el-select
        v-model="customerFilter"
        placeholder="全部客户"
        clearable
        style="width: 200px"
        data-testid="omp-fee-documents-customer-select"
        @change="loadFeeDocuments"
      >
        <el-option
          v-for="c in realMode ? gfRealCustomers : MOCK_CUSTOMERS"
          :key="
            String(realMode ? (c as CustomerDto).id : (c as (typeof MOCK_CUSTOMERS)[number]).code)
          "
          :label="`${c.code} ${c.name}`"
          :value="realMode ? (c as CustomerDto).id : (c as (typeof MOCK_CUSTOMERS)[number]).code"
        />
      </el-select>
      <el-select
        v-model="statusFilter"
        placeholder="全部状态"
        clearable
        style="width: 160px"
        data-testid="omp-fee-documents-status-select"
      >
        <el-option
          v-for="(label, code) in FEE_DOCUMENT_STATUS_LABELS"
          :key="code"
          :label="label"
          :value="code"
        />
      </el-select>
    </div>

    <el-table :data="filtered" border data-testid="omp-fee-documents-table" empty-text="暂无符合条件的数据">
      <el-table-column prop="docNo" label="费用单号" min-width="170" / empty-text="暂无符合条件的数据">
      <el-table-column prop="sourceDocNo" label="来源单号" min-width="150" / empty-text="暂无符合条件的数据">
      <el-table-column prop="customerCode" label="客户" width="100" / empty-text="暂无符合条件的数据">
      <el-table-column prop="businessDate" label="业务日期" width="110" / empty-text="暂无符合条件的数据">
      <el-table-column label="状态" width="90" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <el-tag>{{
            FEE_DOCUMENT_STATUS_LABELS[row.status as keyof typeof FEE_DOCUMENT_STATUS_LABELS]
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="应收金额" width="120" align="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <span v-if="row.settlementAmount === null" class="unbilled">未计费</span>
          <span v-else>{{ formatMoney(feeDocumentReceivableTotal(row)) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="成本" width="110" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <el-tag v-if="row.costStatus === 'NOT_CALCULATED'" type="warning" class="fs-early-warning">未计成本</el-tag>
          <span v-else>{{ formatMoney(feeDocumentCostTotal(row)) }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="billDocNo" label="账单号" min-width="130" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ row.billDocNo ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="240" fixed="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`omp-fee-documents-row-view-${row.docNo}`"
            @click="openDetail(row)"
            >详情</el-button
          >
          <el-button
            size="small"
            :disabled="!canAdjustFeeDocument(row)"
            :data-testid="`omp-fee-documents-row-adjust-${row.docNo}`"
            @click="openAdjust(row)"
          >
            手动调整
          </el-button>
          <el-button
            size="small"
            :disabled="recalculating"
            :data-testid="`omp-fee-documents-row-recalculate-${row.docNo}`"
            @click="runRecalculate(row)"
            >重新计费</el-button
          >
        </template>
      </el-table-column>
    </el-table>

    <el-card shadow="never" style="margin-top: 16px">
      <template #header>通用费用记录（头程等补入费用：只记账不扣款，随账单汇集出账）</template>
      <el-alert
        v-if="gfError"
        :title="gfError"
        type="error"
        show-icon
        style="margin-bottom: 12px"
        data-testid="omp-generic-fee-error"
      />
      <el-alert
        v-if="!canViewGenericFee"
        title="无查看通用费用记录权限（OMP-10.1.1 搜索）"
        type="error" class="fs-no-permission"
        :closable="false"
        data-testid="omp-generic-fee-forbidden"
      />
      <template v-else>
        <div style="display: flex; gap: 12px; margin-bottom: 12px; flex-wrap: wrap">
          <el-select
            v-model="gfCustomerKey"
            placeholder="客户"
            style="width: 200px"
            data-testid="omp-generic-fee-customer-select"
            @change="loadGenericFees"
          >
            <el-option
              v-for="c in gfCustomerOptions"
              :key="String(c.value)"
              :label="c.label"
              :value="c.value"
            />
          </el-select>
          <el-select
            v-model="gfStatusFilter"
            placeholder="全部状态"
            clearable
            style="width: 160px"
            data-testid="omp-generic-fee-status-select"
            @change="loadGenericFees"
          >
            <el-option
              v-for="(label, code) in GENERIC_FEE_STATUS_LABELS"
              :key="code"
              :label="label"
              :value="code"
            />
          </el-select>
          <el-select
            v-model="gfCurrencyFilter"
            placeholder="全部币种"
            clearable
            style="width: 140px"
            data-testid="omp-generic-fee-currency-select"
            @change="loadGenericFees"
          >
            <el-option
              v-for="o in CURRENCY_OPTIONS"
              :key="o.value"
              :label="o.label"
              :value="o.value"
            />
          </el-select>
          <el-button
            type="primary"
            :disabled="!canCreateGenericFee"
            data-testid="omp-generic-fee-create"
            @click="openGenericFeeCreate"
          >
            创建补入费用
          </el-button>
        </div>
        <el-table :data="gfRecords" border data-testid="omp-generic-fee-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="docNo" label="记录单号" min-width="170" / empty-text="暂无符合条件的数据">
          <el-table-column prop="customerCode" label="客户" width="100" / empty-text="暂无符合条件的数据">
          <el-table-column label="金额" width="130" align="right" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ formatMoney(row.amount) }} {{ row.currency }}</template>
          </el-table-column>
          <el-table-column prop="businessDate" label="业务日期" width="110" / empty-text="暂无符合条件的数据">
          <el-table-column label="备注" min-width="180" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.remark ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="关联单据" min-width="170" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <span v-if="row.relatedDocType">
                {{
                  GENERIC_FEE_RELATED_DOC_TYPE_LABELS[
                    row.relatedDocType as GenericFeeRelatedDocType
                  ]
                }}
                {{ row.relatedDocNo }}
              </span>
              <span v-else>—</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="90" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-tag
                :type="
                  row.status === 'VOIDED' ? 'info' : row.status === 'BILLED' ? 'success' : 'warning'
                "
              >
                {{ GENERIC_FEE_STATUS_LABELS[row.status as GenericFeeRecordStatus] }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="所属账单" min-width="140" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.billDocNo ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="操作" width="170" fixed="right" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                size="small"
                :data-testid="`omp-generic-fee-row-view-${row.docNo}`"
                @click="openGenericFeeDetail(row)"
                >详情</el-button
              >
              <el-button
                size="small"
                :disabled="!canVoidGenericFee || row.status !== 'UNBILLED'"
                :data-testid="`omp-generic-fee-row-void-${row.docNo}`"
                @click="openGenericFeeVoid(row)"
              >
                作废
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </template>
    </el-card>

    <el-dialog
      v-model="gfCreateVisible"
      title="创建补入费用"
      width="520px"
      data-testid="omp-generic-fee-create-dialog"
      :before-close="gfCreateBeforeClose"
      @closed="onGfCreateClosed"
    >
      <el-alert
        type="info"
        :closable="false"
        title="只记账不扣款：随账单汇集出账时过账扣款；金额可负冲减。"
        style="margin-bottom: 12px"
      />
      <el-form label-width="110px">
        <el-form-item label="客户">
          <el-select
            v-model="gfCreateForm.customerKey"
            placeholder="客户"
            style="width: 260px"
            data-testid="omp-generic-fee-create-customer-select"
          >
            <el-option
              v-for="c in gfCustomerOptions"
              :key="String(c.value)"
              :label="c.label"
              :value="c.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="金额">
          <el-input
            v-model="gfCreateForm.amount"
            placeholder="非零，可负冲减"
            style="width: 180px"
            data-testid="omp-generic-fee-create-amount-input"
          />
          <el-input
            v-model="gfCreateForm.currency"
            placeholder="币种"
            style="width: 90px; margin-left: 8px"
            data-testid="omp-generic-fee-create-currency-input"
          />
        </el-form-item>
        <el-form-item label="备注">
          <el-input
            v-model="gfCreateForm.remark"
            placeholder="如 头程海运费"
            data-testid="omp-generic-fee-create-remark-input"
          />
        </el-form-item>
        <el-form-item label="关联单据">
          <el-select
            v-model="gfCreateForm.relatedDocType"
            placeholder="不关联"
            clearable
            style="width: 140px"
            data-testid="omp-generic-fee-create-related-type-select"
          >
            <el-option
              v-for="(label, code) in GENERIC_FEE_RELATED_DOC_TYPE_LABELS"
              :key="code"
              :label="label"
              :value="code"
            />
          </el-select>
          <el-input
            v-model="gfCreateForm.relatedDocNo"
            placeholder="关联单号（与类型同有同无）"
            style="width: 220px; margin-left: 8px"
            data-testid="omp-generic-fee-create-related-no-input"
          />
        </el-form-item>
        <el-form-item label="业务日期">
          <!-- el-date-picker 不透传 data-testid，外包 div 承载标记（§53 口径） -->
          <div data-testid="omp-generic-fee-create-business-date-picker">
            <el-date-picker
              v-model="gfCreateForm.businessDate"
              type="date"
              format="YYYY-MM-DD"
              value-format="YYYY-MM-DD"
              placeholder="费用所属日期"
              style="width: 180px"
            />
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-generic-fee-create-dialog-cancel"
          @click="requestCloseGfCreate(() => (gfCreateVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-generic-fee-create-dialog-confirm"
          :loading="gfCreateSaving"
          :disabled="gfCreateSaving"
          @click="submitGenericFeeCreate"
          >确认记账</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="gfDetailVisible"
      title="通用费用记录详情"
      width="560px"
      data-testid="omp-generic-fee-detail-dialog"
    >
      <template v-if="gfDetail">
        <p>
          {{ gfDetail.docNo }} · {{ gfDetail.customerCode }} ·
          {{ GENERIC_FEE_STATUS_LABELS[gfDetail.status] }}
        </p>
        <p>
          金额 {{ formatMoney(gfDetail.amount) }} {{ gfDetail.currency }} · 业务日期
          {{ gfDetail.businessDate }}
        </p>
        <p>备注：{{ gfDetail.remark ?? '—' }}</p>
        <p>
          关联单据：<span v-if="gfDetail.relatedDocType">
            {{ GENERIC_FEE_RELATED_DOC_TYPE_LABELS[gfDetail.relatedDocType] }}
            {{ gfDetail.relatedDocNo }} </span
          ><span v-else>—</span>
        </p>
        <p>所属账单：{{ gfDetail.billDocNo ?? '—（未出账）' }}</p>
        <p>记账人：{{ gfDetail.createdBy ?? '—' }} · {{ gfDetail.createdAtIso }}</p>
        <p v-if="gfDetail.status === 'VOIDED'">
          作废：{{ gfDetail.voidedBy ?? '—' }} · {{ gfDetail.voidedAtIso ?? '' }} ·
          {{ gfDetail.voidReason ?? '（未填原因）' }}（终态不可恢复）
        </p>
      </template>
    </el-dialog>

    <el-dialog
      v-model="gfVoidVisible"
      title="作废通用费用记录"
      width="460px"
      data-testid="omp-generic-fee-void-dialog"
      :before-close="gfVoidBeforeClose"
      @closed="onGfVoidClosed"
    >
      <el-alert
        type="warning"
        :closable="false"
        title="作废为终态、不可恢复、不物理删除；仅未出账记录可作废，已出账须先废弃所属账单回滚。"
        style="margin-bottom: 12px"
      />
      <el-form label-width="90px">
        <el-form-item label="作废原因">
          <el-input
            v-model="gfVoidReason"
            placeholder="入审计（可空）"
            data-testid="omp-generic-fee-void-reason-input"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-generic-fee-void-dialog-cancel"
          @click="requestCloseGfVoid(() => (gfVoidVisible = false))"
          >取消</el-button
        >
        <el-button
          type="danger"
          data-testid="omp-generic-fee-void-dialog-confirm"
          :loading="gfVoidSaving"
          :disabled="gfVoidSaving"
          @click="submitGenericFeeVoid"
          >确认作废</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="detailVisible"
      title="费用单详情"
      width="760px"
      data-testid="omp-fee-documents-dialog"
    >
      <template v-if="detail">
        <p>
          {{ detail.docNo }} · {{ detail.customerCode }} · {{ detail.businessDate }} · 方案
          {{ detail.planCode ?? '无（未找到对应的方案）' }}
        </p>
        <el-tabs v-model="detailTab" data-testid="omp-fee-documents-dialog-tabs">
          <el-tab-pane
            label="费用详情"
            name="receivable"
            data-testid="omp-fee-documents-tab-receivable"
          >
            <el-table
              :data="receivableLines"
              border
              size="small"
              data-testid="omp-fee-documents-receivable-table" empty-text="暂无符合条件的数据">
              <el-table-column prop="feeItemName" label="费用项" min-width="200" / empty-text="暂无符合条件的数据">
              <el-table-column prop="qty" label="数量" width="70" / empty-text="暂无符合条件的数据">
              <el-table-column label="金额" width="110" align="right" empty-text="暂无符合条件的数据">
                <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
              </el-table-column>
              <el-table-column prop="calcTrace" label="计算留痕" min-width="220" / empty-text="暂无符合条件的数据">
              <el-table-column label="调整行" width="80" empty-text="暂无符合条件的数据">
                <template #default="{ row }">{{ row.adjustment ? '是' : '' }}</template>
              </el-table-column>
            </el-table>
            <p>
              应收合计 <strong>{{ formatMoney(feeDocumentReceivableTotal(detail)) }}</strong>
              <span v-if="detail.adjusted">（含手动调整，{{ ADJUSTMENT_WARNING }}）</span>
            </p>
          </el-tab-pane>
          <el-tab-pane label="成本详情" name="cost" data-testid="omp-fee-documents-tab-cost">
            <el-alert
              v-if="detail.costStatus === 'NOT_CALCULATED'"
              type="warning" class="fs-early-warning"
              :closable="false"
              :title="detail.costNote ?? '未计成本'"
              style="margin-bottom: 12px"
            />
            <el-table
              :data="costLines"
              border
              size="small"
              data-testid="omp-fee-documents-cost-table" empty-text="暂无符合条件的数据">
              <el-table-column prop="feeItemName" label="成本项" min-width="200" / empty-text="暂无符合条件的数据">
              <el-table-column prop="qty" label="数量" width="70" / empty-text="暂无符合条件的数据">
              <el-table-column label="金额" width="110" align="right" empty-text="暂无符合条件的数据">
                <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
              </el-table-column>
              <el-table-column prop="calcTrace" label="计算留痕" min-width="220" / empty-text="暂无符合条件的数据">
            </el-table>
            <p v-if="profitOf(detail) !== null">
              利润 {{ formatMoney(profitOf(detail) ?? '0') }} · 利润率 {{ profitRateOf(detail) }}
            </p>
            <p v-else>利润口径不可用（未计成本，不显示利润率）</p>
          </el-tab-pane>
        </el-tabs>
      </template>
    </el-dialog>

    <el-dialog
      v-model="adjustVisible"
      title="手动调整"
      width="520px"
      data-testid="omp-fee-documents-adjust-dialog"
      :before-close="adjustBeforeClose"
      @closed="onAdjustClosed"
    >
      <el-alert
        type="warning"
        :closable="false"
        :title="ADJUSTMENT_WARNING"
        style="margin-bottom: 12px"
      />
      <el-form label-width="110px">
        <el-form-item label="增值服务勾选">
          <el-select
            v-model="adjustForm.feeItemId"
            data-testid="omp-fee-documents-adjust-fee-item-select"
            placeholder="不勾选"
            clearable
            style="width: 260px"
          >
            <el-option v-for="f in valueAddedItems" :key="f.id" :label="f.name" :value="f.id" />
          </el-select>
          <el-input-number
            v-model="adjustForm.qty"
            :min="1"
            style="margin-left: 8px"
            data-testid="omp-fee-documents-adjust-qty-input"
          />
        </el-form-item>
        <el-form-item label="人工增减行">
          <el-input
            v-model="adjustForm.name"
            data-testid="omp-fee-documents-adjust-name-input"
            placeholder="名称（如 燃油差额补收）"
            style="width: 200px"
          />
          <el-input
            v-model="adjustForm.amount"
            data-testid="omp-fee-documents-adjust-amount-input"
            placeholder="金额（可负）"
            style="width: 130px; margin-left: 8px"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-fee-documents-adjust-dialog-cancel"
          @click="requestCloseAdjust(() => (adjustVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-fee-documents-adjust-dialog-confirm"
          :loading="adjustSaving"
          :disabled="adjustSaving"
          @click="submitAdjust"
          >确认调整</el-button
        >
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.unbilled {
  color: var(--el-color-warning);
  font-weight: 600;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
