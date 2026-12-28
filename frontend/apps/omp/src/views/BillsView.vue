<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'
import { confirmBox } from '../confirm'
import {
  BILL_STATUS_LABELS,
  peekMockBillDocNo,
  MOCK_CUSTOMERS,
  sharedMockBillingState,
  auditBill,
  auditOmpBill,
  billableGenericFeeRecordsLocal,
  billFromDto,
  billWriteOffState,
  billableDocumentFromDto,
  billableDocuments,
  customerCodeDirectory,
  discardBill,
  discardOmpBill,
  exportBill,
  exportOmpBill,
  formatMoney,
  generateBill,
  generateOmpBill,
  genericFeeRecordFromDto,
  getApiClient,
  getMockGenericFeeState,
  isRealApiMode,
  listOmpBillDocuments,
  listOmpBillGenericFeeRecords,
  listOmpBillableDocuments,
  listOmpBillableGenericFeeRecords,
  listOmpBills,
  listOmpCustomers,
  writeOffBill,
  writeOffOmpBill,
  type BillRecord,
  type CustomerDto,
  type FeeDocumentRecord,
  type GenericFeeRecord,
  pageErrorText,
  settleFaces,
} from '@fleex/shared'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealCustomersSeq = useRequestSeq()

/**
 * 应收账单：生成（汇集已计费费用单）→ 审核 → OMS 确认 → 核销；废弃回滚；
 * 导出走任务中心。D-49-02 修复（2026-12-12，QA 第 49 轮 S2）：本页此前
 * mock-only，real 栈呈现 MOCK_BILLS 演示数据冒充真实账单——现 real 模式
 * 全面接契约端点（客户目录 / 可出账费用单 / 账单列表 / 生成 / 审核 /
 * 核销 / 废弃 / 导出 / 账单内费用单），服务端错误原文落页内错误区，
 * 不回落演示数据；mock 模式保留 shared 本地规则同语义。
 * 生成日期面（规格 §9.1，TC-WP09-005）：日期选择器允许选今日（领星
 * 「只允许选过去日期」为实测 UI 怪癖、复刻勿学），文本填入真实更新
 * 内部值；未来日期拦截。生成日期随生成请求提交并持久化（契约 OMP
 * v1.0.29 generateDate，账单号/账期/总额仍服务端派生）——mock 落账单
 * createdAt，real 落 bl_bill.generate_date 并回读（§53 登记销项）。
 */
const realMode = isRealApiMode()

function todayString(): string {
  const now = new Date()
  const mm = String(now.getMonth() + 1).padStart(2, '0')
  const dd = String(now.getDate()).padStart(2, '0')
  return `${now.getFullYear()}-${mm}-${dd}`
}
/** 生成日期不可晚于今日（允许选今日；面板禁用未来日，文本填入生成时复检） */
function disableFutureDate(date: Date): boolean {
  const endOfToday = new Date()
  endOfToday.setHours(23, 59, 59, 999)
  return date.getTime() > endOfToday.getTime()
}

// mock 同账单例（深挖三十轮）：与费用页/成本对账同读一本账，mock 写
// 回 store；real 模式不回写单例。跨 SPA 不可见为 mock 限制
const billingState = sharedMockBillingState()
const bills = ref<BillRecord[]>(realMode ? [] : billingState.bills)
const docs = ref<FeeDocumentRecord[]>(realMode ? [] : billingState.feeDocuments)
function setBills(rows: BillRecord[]) {
  bills.value = rows
  if (!realMode) billingState.bills = rows
}
function setDocs(rows: FeeDocumentRecord[]) {
  docs.value = rows
  if (!realMode) billingState.feeDocuments = rows
}
const realCustomers = ref<CustomerDto[]>([])
const pageError = ref('')

function errorText(error: unknown): string {
  return pageErrorText(error)
}

// ---- 生成账单 ----
const genForm = reactive({
  /** mock = 客户代码；real = 客户数值 ID */
  customerKey: (realMode ? undefined : '5PAE001') as number | string | undefined,
  docNo: peekMockBillDocNo(billingState),
  generateDate: todayString(),
})
const selectedDocs = ref<FeeDocumentRecord[]>([])
// 通用费用记录汇集（D0003）：可与费用单混合勾选，也可只含通用费用
const gfState = getMockGenericFeeState()
const billableGenericFees = ref<GenericFeeRecord[]>([])
const selectedGenericFees = ref<GenericFeeRecord[]>([])
function refreshMockBillableGenericFees() {
  billableGenericFees.value = billableGenericFeeRecordsLocal(
    gfState,
    String(genForm.customerKey ?? ''),
  )
  selectedGenericFees.value = []
}
function onGenericFeeSelectionChange(rows: GenericFeeRecord[]) {
  selectedGenericFees.value = rows
}
const customerOptions = computed(() =>
  realMode
    ? realCustomers.value.map((c) => ({
        value: c.id as number | string,
        label: `${c.code} ${c.name}`,
      }))
    : MOCK_CUSTOMERS.map((c) => ({
        value: c.code as number | string,
        label: `${c.code} ${c.name}`,
      })),
)
const billable = computed(() =>
  realMode ? docs.value : billableDocuments(docs.value, String(genForm.customerKey ?? ''), 'USD'),
)
function onSelectionChange(rows: FeeDocumentRecord[]) {
  selectedDocs.value = rows
}

// 深挖三十轮：切客户请求序号——旧客户响应迟到不回写（防跨客户出账）
let loadRealSeq = 0
async function loadReal(): Promise<'ok' | 'failed' | 'stale'> {
  const customerId = typeof genForm.customerKey === 'number' ? genForm.customerKey : undefined
  if (customerId === undefined) return 'stale'
  const seq = ++loadRealSeq
  const isCurrent = () => seq === loadRealSeq && genForm.customerKey === customerId
  const client = getApiClient()
  try {
    // 深挖三十一轮：账单/可出账费用单/通用费用三面分面，单面失败其余照常
    const {
      values: [billDtos, docDtos, gfDtos],
      errors,
    } = await settleFaces(
      [
        listOmpBills(client, customerId),
        listOmpBillableDocuments(client, customerId),
        listOmpBillableGenericFeeRecords(client, customerId),
      ],
      [null, null, null],
    )
    if (!isCurrent()) return 'stale'
    const directory = customerCodeDirectory(realCustomers.value)
    if (billDtos)
      bills.value = billDtos.map((dto) => billFromDto(dto, { customerCodeById: directory }))
    if (docDtos)
      docs.value = docDtos.map((dto) =>
        billableDocumentFromDto(dto, { customerCodeById: directory }),
      )
    if (gfDtos)
      billableGenericFees.value = gfDtos.map((dto) =>
        genericFeeRecordFromDto(dto, { customerCodeById: directory }),
      )
    selectedDocs.value = []
    selectedGenericFees.value = []
    pageError.value = errors.length
      ? `账单数据加载失败：${errors.map((e) => errorText(e)).join('；')}`
      : ''
    return errors.length ? 'failed' : 'ok'
  } catch (error) {
    if (!isCurrent()) return 'stale'
    pageError.value = `账单数据加载失败：${errorText(error)}`
    return 'failed'
  }
}

async function loadRealCustomers() {
  const isCurrentLoadRealCustomers = loadRealCustomersSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    realCustomers.value = await listOmpCustomers(getApiClient())
    if (!isCurrentLoadRealCustomers()) return
    if (genForm.customerKey === undefined && realCustomers.value.length > 0) {
      genForm.customerKey = realCustomers.value[0]!.id
    }
    await loadReal()
    if (!isCurrentLoadRealCustomers()) return
  } catch (error) {
    if (!isCurrentLoadRealCustomers()) return
    pageError.value = `客户目录加载失败：${errorText(error)}`
  }
}

onMounted(() => {
  if (realMode) void loadRealCustomers()
  else refreshMockBillableGenericFees()
})

function onCustomerChange() {
  selectedDocs.value = []
  selectedGenericFees.value = []
  if (realMode) void loadReal()
  else refreshMockBillableGenericFees()
}

/** 生成日期校验（双模式同口径）：必填、不得晚于今日 */
function validateGenerateDate(): boolean {
  if (!genForm.generateDate) {
    pageError.value = '请选择账单生成日期'
    return false
  }
  if (genForm.generateDate > todayString()) {
    pageError.value = '账单生成日期不能晚于今日'
    return false
  }
  return true
}

// 深挖三十轮：生成账单 busy 防重复提交
const generateBusy = ref(false)
async function runGenerate() {
  if (generateBusy.value) return
  generateBusy.value = true
  try {
    await runGenerateInner()
  } finally {
    generateBusy.value = false
  }
}
async function runGenerateInner() {
  pageError.value = ''
  if (!validateGenerateDate()) return
  if (realMode) {
    const customerId = typeof genForm.customerKey === 'number' ? genForm.customerKey : undefined
    if (customerId === undefined) {
      pageError.value = '请选择客户'
      return
    }
    if (selectedDocs.value.length === 0 && selectedGenericFees.value.length === 0) {
      pageError.value = '请先勾选可出账费用单或通用费用记录'
      return
    }
    try {
      const dto = await generateOmpBill(getApiClient(), {
        customerId,
        feeDocIds: selectedDocs.value.map((d) => d.id),
        genericFeeRecordIds: selectedGenericFees.value.map((r) => r.id),
        generateDate: genForm.generateDate,
      })
      // 成功先清勾选再刷新；刷新失败明示已生成，防误判失败重复生成
      selectedDocs.value = []
      selectedGenericFees.value = []
      ElMessage.success(`账单 ${dto.docNo} 已生成，所选费用单与通用费用记录已转已出账`)
      const refreshed = await loadReal()
      if (refreshed === 'failed') {
        pageError.value = `账单 ${dto.docNo} 已生成，但刷新失败（${pageError.value}），请勿重复生成，可切换客户或刷新页面核对`
      }
    } catch (error) {
      pageError.value = `账单生成失败：${errorText(error)}`
    }
    return
  }
  try {
    const { bill, documents, genericFeeRecords } = generateBill({
      state: billingState,
      docNo: genForm.docNo,
      customerCode: String(genForm.customerKey ?? ''),
      documents: selectedDocs.value,
      genericFeeRecords: selectedGenericFees.value,
      createdAtIso: `${genForm.generateDate}T00:00:00.000Z`,
    })
    setBills([bill, ...bills.value])
    // 单号序号已递增：表单预填下一张，第二张不重号
    genForm.docNo = peekMockBillDocNo(billingState)
    const updated = new Map(documents.map((d) => [d.docNo, d]))
    setDocs(docs.value.map((d) => updated.get(d.docNo) ?? d))
    const updatedRecords = new Map(genericFeeRecords.map((r) => [r.id, r]))
    gfState.records = gfState.records.map((r) => updatedRecords.get(r.id) ?? r)
    selectedDocs.value = []
    refreshMockBillableGenericFees()
    ElMessage.success(`账单 ${bill.docNo} 已生成，所选费用单与通用费用记录已转已出账`)
  } catch (e) {
    ElMessage.error(pageErrorText(e))
  }
}

// ---- 账单动作 ----
const writeOffVisible = ref(false)
const writeOffForm = reactive({ amount: '' })
// 深挖二十六轮：核销弹窗脏守卫（tracker+离开+关闭路）
const {
  markClean: markWriteOffClean,
  onClosed: onWriteOffClosed,
  beforeClose: writeOffBeforeClose,
  saving: writeOffSaving,
  runSaving: runWriteOffSaving,
  requestClose: requestCloseWriteOff,
} = useDirtyFormDialog(() => (writeOffVisible.value ? { amount: writeOffForm.amount } : null), {
  leave: 'omp-bill-writeoff-dirty-leave-dialog',
  close: 'omp-bill-writeoff-dirty-close-dialog',
})
const activeBill = ref<BillRecord | null>(null)
/** 深挖三十轮：核销失败落弹窗内错误区（页级错误被 modal 遮） */
const writeOffError = ref('')

function replaceBill(next: BillRecord) {
  setBills(
    bills.value.map((b) =>
      b.id === next.id
        ? { ...next, feeDocNos: b.feeDocNos, genericFeeDocNos: b.genericFeeDocNos }
        : b,
    ),
  )
}

async function runAudit(bill: BillRecord) {
  pageError.value = ''
  if (realMode) {
    try {
      const dto = await auditOmpBill(getApiClient(), bill.id)
      replaceBill(
        billFromDto(dto, { customerCodeById: customerCodeDirectory(realCustomers.value) }),
      )
      ElMessage.success('已审核：账单进入对账中，OMS 侧可见')
    } catch (error) {
      pageError.value = `账单审核失败：${errorText(error)}`
    }
    return
  }
  try {
    replaceBill(auditBill(bill))
    ElMessage.success('已审核：账单进入对账中，OMS 侧可见')
  } catch (e) {
    ElMessage.error(pageErrorText(e))
  }
}

function openWriteOff(bill: BillRecord) {
  activeBill.value = bill
  writeOffError.value = ''
  writeOffForm.amount = ''
  writeOffVisible.value = true
  markWriteOffClean()
}
// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function runWriteOff(...args: Parameters<typeof runWriteOffInner>) {
  await runWriteOffSaving(async () => {
    await runWriteOffInner(...args)
  })
}
async function runWriteOffInner() {
  const bill = activeBill.value
  if (!bill) return
  writeOffError.value = ''
  if (realMode) {
    try {
      const dto = await writeOffOmpBill(getApiClient(), bill.id, writeOffForm.amount || '0')
      replaceBill(
        billFromDto(dto, { customerCodeById: customerCodeDirectory(realCustomers.value) }),
      )
      markWriteOffClean()
      writeOffVisible.value = false
      ElMessage.success('核销已记录（核销状态与金额同步 OMS）')
    } catch (error) {
      writeOffError.value = `账单核销失败：${errorText(error)}`
    }
    return
  }
  try {
    replaceBill(writeOffBill(bill, writeOffForm.amount || '0'))
    markWriteOffClean()
    writeOffVisible.value = false
    ElMessage.success('核销已记录（核销状态与金额同步 OMS）')
  } catch (e) {
    writeOffError.value = `账单核销失败：${pageErrorText(e)}`
  }
}

async function runDiscard(bill: BillRecord) {
  try {
    await confirmBox(
      '废弃后账单内费用单将回滚为已计费、通用费用记录回滚为未出账，过账等额冲回，确定废弃？',
      '废弃账单',
      { testId: 'omp-bill-discard-dialog', type: 'warning' },
    )
  } catch {
    return
  }
  pageError.value = ''
  if (realMode) {
    try {
      const dto = await discardOmpBill(getApiClient(), bill.id)
      replaceBill(
        billFromDto(dto, { customerCodeById: customerCodeDirectory(realCustomers.value) }),
      )
      ElMessage.success('账单已废弃，费用单与通用费用记录已回滚')
      await loadReal()
    } catch (error) {
      pageError.value = `账单废弃失败：${errorText(error)}`
    }
    return
  }
  try {
    const contained = docs.value.filter((d) => bill.feeDocNos.includes(d.docNo))
    const containedRecords = gfState.records.filter((r) => r.billDocNo === bill.docNo)
    const {
      bill: discarded,
      documents,
      genericFeeRecords,
    } = discardBill(bill, contained, containedRecords)
    replaceBill(discarded)
    const updated = new Map(documents.map((d) => [d.docNo, d]))
    setDocs(docs.value.map((d) => updated.get(d.docNo) ?? d))
    const rolledBack = new Map(genericFeeRecords.map((r) => [r.id, r]))
    gfState.records = gfState.records.map((r) => rolledBack.get(r.id) ?? r)
    refreshMockBillableGenericFees()
    ElMessage.success('账单已废弃，费用单与通用费用记录已回滚')
  } catch (e) {
    ElMessage.error(pageErrorText(e))
  }
}

async function runExport(bill: BillRecord) {
  pageError.value = ''
  if (realMode) {
    try {
      const task = await exportOmpBill(getApiClient(), bill.id)
      if (task.status === 'SUCCESS') {
        ElMessage.success(`导出任务 #${task.id} 已完成：${task.fileName ?? ''}（任务中心可下载）`)
      } else {
        ElMessage.error(`导出失败：${task.failureReason ?? ''}`)
      }
    } catch (error) {
      pageError.value = `账单导出失败：${errorText(error)}`
    }
    return
  }
  const task = exportBill(bill, new Date().toISOString())
  if (task.status === 'SUCCESS') {
    ElMessage.success(`导出任务 #${task.id} 已完成：${task.fileName ?? ''}（任务中心可下载）`)
  } else {
    ElMessage.error(`导出失败：${task.failureReason ?? ''}`)
  }
}

const detail = ref<BillRecord | null>(null)
const detailVisible = ref(false)
const detailGenericFees = ref<GenericFeeRecord[]>([])
/** 深挖三十轮：详情加载失败落弹窗内错误区；打开先清旧数据防串账单残留 */
const detailError = ref('')
let detailLoadSeq = 0
async function openDetail(bill: BillRecord) {
  const seq = ++detailLoadSeq
  detailError.value = ''
  detailGenericFees.value = []
  detail.value = realMode ? { ...bill, feeDocNos: [], genericFeeDocNos: [] } : bill
  detailVisible.value = true
  if (!realMode) {
    detailGenericFees.value = gfState.records.filter((r) => r.billDocNo === bill.docNo)
    return
  }
  try {
    // 深挖三十一轮评估保留原子：详情费用单/通用费用同账呈现，半面
    // 呈现会误导核销判断（deep30 测试钉死失败不残留旧面），不分面
    const [docDtos, gfDtos] = await Promise.all([
      listOmpBillDocuments(getApiClient(), bill.id),
      listOmpBillGenericFeeRecords(getApiClient(), bill.id),
    ])
    if (seq !== detailLoadSeq) return
    const feeDocNos = docDtos.map((d) => d.docNo)
    const directory = customerCodeDirectory(realCustomers.value)
    detailGenericFees.value = gfDtos.map((dto) =>
      genericFeeRecordFromDto(dto, { customerCodeById: directory }),
    )
    const genericFeeDocNos = detailGenericFees.value.map((r) => r.docNo)
    detail.value = { ...bill, feeDocNos, genericFeeDocNos }
    bills.value = bills.value.map((b) =>
      b.id === bill.id ? { ...b, feeDocNos, genericFeeDocNos } : b,
    )
  } catch (error) {
    if (seq !== detailLoadSeq) return
    detailError.value = `账单内费用单/通用费用记录加载失败：${errorText(error)}`
  }
}
</script>

<template>
  <div>
    <h2>应收账单</h2>
    <el-button
      style="margin-bottom: 12px"
      data-testid="omp-bill-balance-flows-entry"
      @click="$router.push('/finance/balance-flows')"
      >资金流水</el-button
    >
    <el-alert
      v-if="pageError"
      :title="pageError"
      type="error"
      show-icon
      style="margin-bottom: 12px"
      data-testid="omp-bill-error"
    />

    <el-card shadow="never" style="margin-bottom: 16px">
      <template #header
        >生成账单（勾选已计费费用单与未出账通用费用记录汇集，可混合也可只含通用费用，生成即转已出账）</template
      >
      <div style="display: flex; gap: 12px; margin-bottom: 12px; flex-wrap: wrap">
        <el-select
          v-model="genForm.customerKey"
          placeholder="客户"
          style="width: 200px"
          data-testid="omp-bill-customer-select"
          @change="onCustomerChange"
        >
          <el-option
            v-for="c in customerOptions"
            :key="String(c.value)"
            :label="c.label"
            :value="c.value"
          />
        </el-select>
        <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记 -->
        <div data-testid="omp-bill-generate-date-picker">
          <el-date-picker
            v-model="genForm.generateDate"
            type="date"
            format="YYYY-MM-DD"
            value-format="YYYY-MM-DD"
            placeholder="生成日期"
            :disabled-date="disableFutureDate"
            style="width: 180px"
          />
        </div>
        <el-input
          v-model="genForm.docNo"
          :disabled="realMode"
          :placeholder="realMode ? '账单号由服务端生成' : '账单号'"
          style="width: 200px"
          data-testid="omp-bill-docno-input"
        />
        <el-button
          type="primary"
          :loading="generateBusy"
          :disabled="generateBusy"
          data-testid="omp-bill-generate"
          @click="runGenerate"
          >生成账单</el-button
        >
      </div>
      <el-table
        :data="billable"
        border
        size="small"
        data-testid="omp-bill-billable-table"
        @selection-change="onSelectionChange" empty-text="暂无符合条件的数据">
        <el-table-column type="selection" width="45" / empty-text="暂无符合条件的数据">
        <el-table-column prop="docNo" label="费用单号" min-width="170" / empty-text="暂无符合条件的数据">
        <el-table-column prop="businessDate" label="业务日期" width="110" / empty-text="暂无符合条件的数据">
        <el-table-column label="结算金额" width="120" align="right" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ formatMoney(row.settlementAmount ?? '0') }}</template>
        </el-table-column>
      </el-table>
      <p style="margin: 12px 0 8px">可出账通用费用记录（D0003 补入费用）</p>
      <el-table
        :data="billableGenericFees"
        border
        size="small"
        data-testid="omp-bill-generic-fee-table"
        @selection-change="onGenericFeeSelectionChange" empty-text="暂无符合条件的数据">
        <el-table-column type="selection" width="45" / empty-text="暂无符合条件的数据">
        <el-table-column prop="docNo" label="记录单号" min-width="170" / empty-text="暂无符合条件的数据">
        <el-table-column prop="businessDate" label="业务日期" width="110" / empty-text="暂无符合条件的数据">
        <el-table-column label="备注" min-width="180" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ row.remark ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="金额" width="140" align="right" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ formatMoney(row.amount) }} {{ row.currency }}</template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-table :data="bills" border data-testid="omp-bill-table" empty-text="暂无符合条件的数据">
      <el-table-column prop="docNo" label="账单号" min-width="170" / empty-text="暂无符合条件的数据">
      <el-table-column prop="customerCode" label="客户" width="100" / empty-text="暂无符合条件的数据">
      <el-table-column label="账期" min-width="180" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ row.periodStart }} ~ {{ row.periodEnd }}</template>
      </el-table-column>
      <el-table-column label="总额" width="120" align="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ formatMoney(row.totalAmount) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <el-tag>{{ BILL_STATUS_LABELS[row.status as keyof typeof BILL_STATUS_LABELS] }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="核销进度" min-width="170" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          {{ formatMoney(row.writtenOffAmount) }} / {{ formatMoney(row.totalAmount) }}
          <el-tag size="small" type="info">{{ billWriteOffState(row) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="300" fixed="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`omp-bill-row-view-${row.docNo}`"
            @click="openDetail(row)"
            >详情</el-button
          >
          <el-button
            size="small"
            :disabled="row.status !== 'UNRECONCILED'"
            :data-testid="`omp-bill-row-audit-${row.docNo}`"
            @click="runAudit(row)"
          >
            审核
          </el-button>
          <el-button
            size="small"
            :disabled="row.status !== 'RECONCILED'"
            :data-testid="`omp-bill-row-writeoff-${row.docNo}`"
            @click="openWriteOff(row)"
          >
            核销
          </el-button>
          <el-button
            size="small"
            :disabled="row.status !== 'UNRECONCILED' && row.status !== 'RECONCILING'"
            :data-testid="`omp-bill-row-discard-${row.docNo}`"
            @click="runDiscard(row)"
          >
            废弃
          </el-button>
          <el-button
            size="small"
            :data-testid="`omp-bill-row-export-${row.docNo}`"
            @click="runExport(row)"
            >导出</el-button
          >
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="detailVisible" title="账单详情" width="640px" data-testid="omp-bill-dialog">
      <el-alert
        v-if="detailError"
        :title="detailError"
        type="error"
        show-icon
        :closable="false"
        style="margin-bottom: 12px"
        data-testid="omp-bill-detail-error"
      />
      <template v-if="detail">
        <p>
          {{ detail.docNo }} · {{ detail.customerCode }} · {{ BILL_STATUS_LABELS[detail.status] }} ·
          核销 {{ formatMoney(detail.writtenOffAmount) }} / {{ formatMoney(detail.totalAmount) }}
        </p>
        <el-timeline>
          <el-timeline-item :timestamp="detail.createdAtIso"
            >生成账单（费用单转已出账）</el-timeline-item
          >
          <el-timeline-item v-if="detail.status !== 'UNRECONCILED'" timestamp="—">
            OMP 审核（OMS 可见）
          </el-timeline-item>
          <el-timeline-item
            v-if="['RECONCILED', 'WRITTEN_OFF'].includes(detail.status)"
            timestamp="—"
          >
            OMS 确认对账（不可逆）
          </el-timeline-item>
          <el-timeline-item v-if="detail.status === 'WRITTEN_OFF'" timestamp="—">
            核销完成
          </el-timeline-item>
          <el-timeline-item v-if="detail.status === 'DISCARDED'" timestamp="—">
            已废弃（费用单已回滚）
          </el-timeline-item>
        </el-timeline>
        <p>汇集费用单：{{ detail.feeDocNos.join('、') || '（无）' }}</p>
        <div data-testid="omp-bill-detail-generic-fees">
          <p>汇集通用费用记录：</p>
          <el-table v-if="detailGenericFees.length" :data="detailGenericFees" border size="small" empty-text="暂无符合条件的数据">
            <el-table-column prop="docNo" label="记录单号" min-width="170" / empty-text="暂无符合条件的数据">
            <el-table-column prop="businessDate" label="业务日期" width="110" / empty-text="暂无符合条件的数据">
            <el-table-column label="备注" min-width="160" empty-text="暂无符合条件的数据">
              <template #default="{ row }">{{ row.remark ?? '—' }}</template>
            </el-table-column>
            <el-table-column label="金额" width="140" align="right" empty-text="暂无符合条件的数据">
              <template #default="{ row }"
                >{{ formatMoney(row.amount) }} {{ row.currency }}</template
              >
            </el-table-column>
          </el-table>
          <p v-else>（无）</p>
        </div>
      </template>
    </el-dialog>

    <el-dialog
      v-model="writeOffVisible"
      title="核销账单"
      width="420px"
      data-testid="omp-bill-writeoff-dialog"
      :before-close="writeOffBeforeClose"
      @closed="onWriteOffClosed"
    >
      <el-alert
        v-if="writeOffError"
        :title="writeOffError"
        type="error"
        show-icon
        :closable="false"
        style="margin-bottom: 12px"
        data-testid="omp-bill-writeoff-error"
      />
      <el-form label-width="90px">
        <el-form-item label="核销金额">
          <el-input
            v-model="writeOffForm.amount"
            placeholder="可部分核销，超额拦截"
            data-testid="omp-bill-writeoff-amount-input"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-bill-writeoff-dialog-cancel"
          @click="requestCloseWriteOff(() => (writeOffVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-bill-writeoff-dialog-confirm"
          :loading="writeOffSaving"
          :disabled="writeOffSaving"
          @click="runWriteOff"
          >确认核销</el-button
        >
      </template>
    </el-dialog>
  </div>
</template>
<style scoped>
/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
