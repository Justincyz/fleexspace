<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  cancelOutboundOrder,
  channelName,
  formatMoney,
  maskRecipientAddress,
  maskRecipientName,
  MOCK_CHANNELS,
  MOCK_CUSTOMERS,
  MOCK_OUTBOUND_EXCEPTIONS,
  MOCK_OUTBOUND_ORDERS,
  outboundSelectableProducts,
  requestInterception,
  statusLabel,
  submitOutbound,
  trialForDraft,
  type AddressType,
  type ChannelTypeCode,
  type OutboundExceptionRecord,
  type OutboundOrderRecord,
} from '@fleex/shared'
import { session } from '../session'

/**
 * 一件代发出库（第 4 波 #24 新建 + #25 列表/详情）：
 * - 新建：渠道下拉、产品选择器（只列有可用库存）、addressType 录入（区分型附加费触发源）、
 *   费用试算区（与实扣同源、无包材行）、超量实时提示（不静默截断）；
 * - 提交：截断确认双值明示 → 校验失败落异常（不锁定）→ D0007 两错误码文案透传；
 * - 详情：状态时间线、费用详情页签、收件信息脱敏、包裹维度。
 */
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const customer = computed(() => MOCK_CUSTOMERS.find((c) => c.code === customerCode.value))
const warehouseCode = computed(() => session.currentWarehouseCode)

const orders = ref<OutboundOrderRecord[]>(
  MOCK_OUTBOUND_ORDERS.map((o) => ({
    ...o,
    lines: o.lines.map((l) => ({ ...l })),
    parcels: o.parcels.map((p) => ({ ...p })),
  })),
)
const exceptions = ref<OutboundExceptionRecord[]>(MOCK_OUTBOUND_EXCEPTIONS.map((e) => ({ ...e })))
const myOrders = computed(() => orders.value.filter((o) => o.customerCode === customerCode.value))

const tab = ref('all')
const TABS = [
  { key: 'all', label: '全部' },
  { key: 'draft', label: '草稿' },
  { key: 'pending_submit', label: '待提交' },
  { key: 'warehouse_processing', label: '仓库处理中' },
  { key: 'exception', label: '异常' },
  { key: 'shipped', label: '已出库' },
  { key: 'cancelled', label: '已取消' },
] as const
const tabCounts = computed(() => {
  const counts: Record<string, number> = { all: myOrders.value.length }
  for (const t of TABS.slice(1)) {
    counts[t.key] = myOrders.value.filter((o) => o.omsStatus === t.key).length
  }
  return counts
})
const visibleOrders = computed(() =>
  tab.value === 'all' ? myOrders.value : myOrders.value.filter((o) => o.omsStatus === tab.value),
)

const selectedCode = ref('')
const selected = computed(() => myOrders.value.find((o) => o.code === selectedCode.value))

function replaceOrder(next: OutboundOrderRecord) {
  const idx = orders.value.findIndex((o) => o.code === next.code)
  if (idx >= 0) orders.value[idx] = next
}

// --- 提交（含截断确认协议与两错误码透传） --------------------------------------
async function doSubmit(order: OutboundOrderRecord, confirmTruncation = false) {
  if (!customer.value) return
  const trial = trialForDraft({
    channelCode: order.channelCode,
    country: order.recipientCountry,
    zip: order.recipientZip,
    state: order.recipientState,
    lines: order.lines,
    customerCode: order.customerCode,
    date: '2026-12-06',
  })
  const res = submitOutbound(order, {
    customer: customer.value,
    trialAmount: trial.total,
    confirmTruncation,
  })
  if (res.outcome === 'TRUNCATION_CONFIRMATION_REQUIRED') {
    try {
      await ElMessageBox.confirm(
        `${res.message}。确认后按可用量成单，是否继续？`,
        '超量截断确认（双值明示）',
        { confirmButtonText: '确认截断并提交', cancelButtonText: '取消' },
      )
    } catch {
      return // 取消：不成单、不锁定
    }
    return doSubmit(order, true)
  }
  if (res.outcome === 'ERROR') {
    // D0007 两错误码明示文案透传（ORDERABLE_INSUFFICIENT / ORDER_LIMIT_EXCEEDED）
    ElMessage.error(`[${res.errorCode}] ${res.message}`)
    return
  }
  replaceOrder(res.order)
  if (res.outcome === 'VALIDATION_FAILED_ABNORMAL') {
    if (res.exception) exceptions.value.push(res.exception)
    ElMessage.warning(res.message)
    return
  }
  ElMessage.success(res.message)
}

function doCancel(order: OutboundOrderRecord) {
  const res = cancelOutboundOrder(order)
  if (!res.ok) return ElMessage.error(res.message)
  replaceOrder(res.order)
  ElMessage.success(res.message)
}

function doRequestInterception(order: OutboundOrderRecord) {
  const res = requestInterception(order, `INT-${Date.now().toString().slice(-6)}`)
  if (!res.ok) return ElMessage.error(res.message)
  replaceOrder(res.order)
  ElMessage.success(`${res.message}（单号 ${res.request?.id}，阶段 ${res.request?.stage}）`)
}

// --- 新建出库单（#24） ---------------------------------------------------------
const dialogVisible = ref(false)
const form = reactive({
  channelCode: 'ch-chenshi-usps',
  channelType: 'WAREHOUSE_LABEL' as ChannelTypeCode,
  labelFileRef: '',
  recipientName: '',
  recipientCountry: 'US',
  recipientState: '',
  recipientCity: '',
  recipientAddress: '',
  recipientZip: '',
  addressType: 'RESIDENTIAL' as AddressType,
  sku: '',
  qty: 1,
})
const selectable = computed(() =>
  outboundSelectableProducts(customerCode.value, warehouseCode.value),
)
const selectedProduct = computed(() => selectable.value.find((r) => r.sku === form.sku))
const overAvailable = computed(
  () => !!selectedProduct.value && form.qty > selectedProduct.value.availableQty,
)
const draftTrial = computed(() =>
  trialForDraft({
    channelCode: form.channelCode,
    country: form.recipientCountry,
    zip: form.recipientZip,
    state: form.recipientState,
    lines: form.sku ? [{ sku: form.sku, qty: form.qty }] : [],
    customerCode: customerCode.value,
    date: '2026-12-06',
  }),
)
const channelsForWarehouse = computed(() =>
  MOCK_CHANNELS.filter((c) => c.enabled && c.warehouseCodes.includes(warehouseCode.value)),
)

function openCreate() {
  Object.assign(form, {
    channelCode: 'ch-chenshi-usps',
    channelType: 'WAREHOUSE_LABEL',
    labelFileRef: '',
    recipientName: '',
    recipientState: '',
    recipientCity: '',
    recipientAddress: '',
    recipientZip: '',
    addressType: 'RESIDENTIAL',
    sku: '',
    qty: 1,
  })
  dialogVisible.value = true
}

function submitCreate() {
  if (!form.sku) return ElMessage.error('请选择产品（选择器只列有可用库存的 SKU）')
  if (form.channelType === 'UPLOAD_LABEL' && !form.labelFileRef.trim()) {
    return ElMessage.error('上传物流面单渠道：面单文件必填')
  }
  if (!form.recipientZip.trim()) return ElMessage.error('收件邮编必填（分区校验依据）')
  const order: OutboundOrderRecord = {
    id: Date.now(),
    code: `OBS${Date.now().toString().slice(-10)}`,
    customerCode: customerCode.value,
    warehouseCode: warehouseCode.value,
    channelCode: form.channelCode,
    channelType: form.channelType,
    recipientName: form.recipientName,
    recipientCountry: form.recipientCountry,
    recipientState: form.recipientState,
    recipientCity: form.recipientCity,
    recipientAddress: form.recipientAddress,
    recipientZip: form.recipientZip.trim(),
    addressType: form.addressType,
    currency: 'USD',
    labelFileRef: form.channelType === 'UPLOAD_LABEL' ? form.labelFileRef.trim() : null,
    lines: [{ sku: form.sku, qty: form.qty, lockedQty: 0 }],
    omsStatus: 'pending_submit',
    wmsStatus: null,
    interceptionStatus: 'NONE',
    waveCode: null,
    parcels: [],
    reviewed: false,
    reviewedQty: 0,
    weighedWeightKg: null,
    zone: null,
    trialAmount: null,
    feeAmount: null,
    feeDocCode: null,
    abnormalHold: false,
    createdAtIso: new Date().toISOString(),
  }
  orders.value.unshift(order)
  dialogVisible.value = false
  ElMessage.success('出库单已创建（待提交），可在列表提交')
}
</script>

<template>
  <div>
    <h2 class="page-title">一件代发出库</h2>
    <el-button type="primary" data-testid="oms-outbound-create" @click="openCreate"
      >新建出库单</el-button
    >
    <el-tabs v-model="tab" class="tabs" data-testid="oms-outbound-tabs">
      <el-tab-pane
        v-for="t in TABS"
        :key="t.key"
        :name="t.key"
        :label="`${t.label}（${tabCounts[t.key] ?? 0}）`"
        :data-testid="`oms-outbound-tab-${t.key}`"
      />
    </el-tabs>
    <el-table
      :data="visibleOrders"
      border
      data-testid="oms-outbound-table"
      highlight-current-row
      @current-change="(r: OutboundOrderRecord) => (selectedCode = r?.code ?? '')"
    >
      <el-table-column prop="code" label="出库单号" width="150" />
      <el-table-column label="物流渠道" min-width="170">
        <template #default="{ row }">{{ channelName(row.channelCode) }}</template>
      </el-table-column>
      <el-table-column label="收件地" width="150">
        <template #default="{ row }">{{ row.recipientCity }} {{ row.recipientZip }}</template>
      </el-table-column>
      <el-table-column label="状态" width="120">
        <template #default="{ row }">{{ statusLabel('outboundOms', row.omsStatus) }}</template>
      </el-table-column>
      <el-table-column label="截单" width="100">
        <template #default="{ row }">
          <el-tag v-if="row.interceptionStatus !== 'NONE'" type="warning">截单处理中</el-tag>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column label="试算/费用" width="130">
        <template #default="{ row }">
          {{
            row.feeAmount
              ? formatMoney(row.feeAmount)
              : row.trialAmount
                ? formatMoney(row.trialAmount)
                : '-'
          }}
        </template>
      </el-table-column>
      <el-table-column label="操作" width="230">
        <template #default="{ row }">
          <el-button
            v-if="row.omsStatus === 'pending_submit'"
            size="small"
            type="primary"
            :data-testid="`oms-outbound-row-submit-${row.code}`"
            @click="doSubmit(row)"
          >
            提交
          </el-button>
          <el-button
            v-if="row.omsStatus === 'draft' || row.omsStatus === 'pending_submit'"
            size="small"
            :data-testid="`oms-outbound-row-cancel-${row.code}`"
            @click="doCancel(row)"
          >
            取消
          </el-button>
          <el-button
            v-if="row.omsStatus === 'warehouse_processing' && row.interceptionStatus === 'NONE'"
            size="small"
            type="warning"
            :data-testid="`oms-outbound-row-interception-${row.code}`"
            @click="doRequestInterception(row)"
          >
            发起截单
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <div v-if="selected" class="detail">
      <h3 class="section-title">出库单详情 · {{ selected?.code }}</h3>
      <div class="timeline">
        <span class="tl-step done">草稿/待提交</span>
        <span class="tl-arrow">→</span>
        <span
          class="tl-step"
          :class="{
            done:
              selected?.omsStatus === 'warehouse_processing' || selected?.omsStatus === 'shipped',
          }"
          >仓库处理中</span
        >
        <span class="tl-arrow">→</span>
        <span class="tl-step" :class="{ done: selected?.omsStatus === 'shipped' }">已出库</span>
        <span v-if="selected?.omsStatus === 'exception'" class="tl-step warn"
          >异常（落 OMS 异常队列）</span
        >
        <span v-if="selected?.omsStatus === 'cancelled'" class="tl-step warn">已取消</span>
      </div>
      <el-descriptions :column="3" border class="desc">
        <el-descriptions-item label="收件人">
          {{ maskRecipientName(selected?.recipientName ?? '') }}（脱敏）
        </el-descriptions-item>
        <el-descriptions-item label="地址">
          {{ maskRecipientAddress(selected?.recipientAddress ?? '') }}（脱敏）
        </el-descriptions-item>
        <el-descriptions-item label="地址类型">
          {{ selected?.addressType === 'COMMERCIAL' ? '商业' : '住宅' }}
        </el-descriptions-item>
        <el-descriptions-item label="渠道">{{
          channelName(selected?.channelCode ?? '')
        }}</el-descriptions-item>
        <el-descriptions-item label="分区">{{
          selected?.zone ?? '出库时定格'
        }}</el-descriptions-item>
        <el-descriptions-item label="波次">{{ selected?.waveCode ?? '-' }}</el-descriptions-item>
      </el-descriptions>
      <el-table
        :data="selected?.lines ?? []"
        border
        class="tbl"
        data-testid="oms-outbound-detail-table"
      >
        <el-table-column prop="sku" label="SKU" min-width="200" />
        <el-table-column prop="qty" label="数量" width="90" />
        <el-table-column prop="lockedQty" label="已锁定" width="90" />
      </el-table>
      <h4 class="section-title">费用详情</h4>
      <p class="note">
        试算金额 {{ selected?.trialAmount ? formatMoney(selected.trialAmount) : '-' }}；实扣费用
        {{ selected?.feeAmount ? formatMoney(selected.feeAmount) : '未生成' }}；费用单
        {{ selected?.feeDocCode ?? '未生成' }}（费用以 OMP 费用单为唯一事实源，试算与实扣同源）
      </p>
      <h4 class="section-title">包裹维度</h4>
      <el-table :data="selected?.parcels ?? []" border data-testid="oms-outbound-parcels-table">
        <el-table-column prop="parcelNo" label="包裹序号" width="90" />
        <el-table-column prop="weightKg" label="重量(kg)" width="100" />
        <el-table-column label="分区" width="90">
          <template #default="{ row }">{{ row.zone ?? '出库时定格' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            {{
              row.status === 'shipped'
                ? '已出库'
                : row.status === 'removed'
                  ? '已回架（截单）'
                  : '待出库'
            }}
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog
      v-model="dialogVisible"
      title="新建出库单"
      width="640px"
      data-testid="oms-outbound-dialog"
    >
      <el-form :model="form" label-width="110px">
        <el-form-item label="物流渠道">
          <el-select v-model="form.channelCode" data-testid="oms-outbound-channel-select">
            <el-option
              v-for="c in channelsForWarehouse"
              :key="c.code"
              :label="c.name"
              :value="c.code"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="渠道类型">
          <el-select v-model="form.channelType" data-testid="oms-outbound-channel-type-select">
            <el-option label="仓库面单" value="WAREHOUSE_LABEL" />
            <el-option label="上传物流面单" value="UPLOAD_LABEL" />
            <el-option label="无需物流服务" value="NO_SERVICE" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="form.channelType === 'UPLOAD_LABEL'" label="面单文件">
          <el-input
            v-model="form.labelFileRef"
            placeholder="面单文件必填（引用）"
            data-testid="oms-outbound-label-file-input"
          />
        </el-form-item>
        <el-form-item label="收件人"
          ><el-input v-model="form.recipientName" data-testid="oms-outbound-recipient-name-input"
        /></el-form-item>
        <el-form-item label="国家/州/城市">
          <el-input
            v-model="form.recipientCountry"
            style="width: 100px"
            data-testid="oms-outbound-recipient-country-input"
          />
          <el-input
            v-model="form.recipientState"
            style="width: 100px; margin-left: 8px"
            data-testid="oms-outbound-recipient-state-input"
          />
          <el-input
            v-model="form.recipientCity"
            style="width: 140px; margin-left: 8px"
            data-testid="oms-outbound-recipient-city-input"
          />
        </el-form-item>
        <el-form-item label="地址"
          ><el-input
            v-model="form.recipientAddress"
            data-testid="oms-outbound-recipient-address-input"
        /></el-form-item>
        <el-form-item label="邮编"
          ><el-input v-model="form.recipientZip" data-testid="oms-outbound-recipient-zip-input"
        /></el-form-item>
        <el-form-item label="地址类型">
          <el-select v-model="form.addressType" data-testid="oms-outbound-address-type-select">
            <el-option label="住宅" value="RESIDENTIAL" />
            <el-option label="商业" value="COMMERCIAL" />
          </el-select>
          <span class="note">区分商住附加费的计费依据（TC-WP08-024）</span>
        </el-form-item>
        <el-form-item label="产品">
          <el-select
            v-model="form.sku"
            placeholder="只列有可用库存的 SKU"
            data-testid="oms-outbound-product-select"
          >
            <el-option
              v-for="r in selectable"
              :key="r.sku"
              :label="`${r.sku}（可用 ${r.availableQty}）`"
              :value="r.sku"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="数量">
          <el-input-number v-model="form.qty" :min="1" data-testid="oms-outbound-qty-input" />
          <span v-if="selectedProduct" class="note"
            >可用库存 {{ selectedProduct.availableQty }}</span
          >
        </el-form-item>
        <el-alert
          v-if="overAvailable"
          type="warning"
          :closable="false"
          :title="`数量 ${form.qty} 超过可用库存 ${selectedProduct?.availableQty}：提交时将双值明示并须确认截断（不静默截断）`"
        />
        <el-form-item label="费用试算">
          <div class="trial">
            <p v-for="l in draftTrial.trial?.lines ?? []" :key="l.label" class="trial-line">
              {{ l.label }}：{{ formatMoney(l.amount) }}
            </p>
            <p v-for="l in draftTrial.operationLines" :key="l.label" class="trial-line">
              {{ l.label }}：{{ formatMoney(l.amount) }}
            </p>
            <p class="trial-line total">试算总计：{{ formatMoney(draftTrial.total) }} USD</p>
            <el-alert
              v-if="draftTrial.trial?.warning"
              type="warning"
              :closable="false"
              :title="draftTrial.trial.warning"
            />
            <p class="note">试算与实扣同源；不含包材行（包材费本版不计费，F2 定案）</p>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button data-testid="oms-outbound-dialog-cancel" @click="dialogVisible = false"
          >取消</el-button
        >
        <el-button type="primary" data-testid="oms-outbound-dialog-confirm" @click="submitCreate"
          >创建（待提交）</el-button
        >
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.section-title {
  font-size: 15px;
  margin: 18px 0 10px;
}
.tabs {
  margin-top: 12px;
}
.detail {
  margin-top: 8px;
}
.timeline {
  display: flex;
  gap: 8px;
  align-items: center;
  margin: 10px 0 16px;
}
.tl-step {
  padding: 4px 12px;
  border: 1px solid var(--el-border-color);
  border-radius: 12px;
  color: #8492a6;
  font-size: 13px;
}
.tl-step.done {
  color: var(--el-color-primary);
  border-color: var(--el-color-primary);
  font-weight: 600;
}
.tl-step.warn {
  color: var(--el-color-danger);
  border-color: var(--el-color-danger);
}
.tl-arrow {
  color: #c0c4cc;
}
.desc {
  margin-bottom: 12px;
}
.tbl {
  margin-top: 12px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-left: 8px;
}
.trial-line {
  margin: 2px 0;
}
.trial-line.total {
  font-weight: 600;
}
</style>
