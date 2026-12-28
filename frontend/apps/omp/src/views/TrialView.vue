<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  formatMoney,
  inToCm,
  kgToLb,
  lbToKg,
  MOCK_FEE_ITEMS,
  MOCK_FREIGHTS,
  MOCK_FUEL_RULES,
  MOCK_PRICING_PLANS,
  MOCK_SURCHARGES,
  MOCK_ZONE_SCHEMES,
  TRIAL_RENT_NOTE,
  trialFreight,
  trialInboundFees,
  trialOperationFees,
  getApiClient,
  isRealApiMode,
  listOmpCustomers,
  listOmpFreights,
  pageErrorText,
  trialOmpFreight,
  trialOmpFreightInbound,
  type CustomerDto,
  type FreightTrialResultDto,
  type OmpFreightDto,
  type TrialLine,
  type TrialResult,
} from '@fleex/shared'
import { session } from '../session'

const plans = MOCK_PRICING_PLANS.filter((p) => p.type === '应收' && p.status === '已审核')
const form = reactive({
  planId: plans[0]?.id ?? '',
  freightId: 'fr-musetest-main',
  country: 'US',
  zip: '90210',
  actualWeight: 0.5,
  length: 10,
  width: 8,
  height: 5,
  qty: 1,
  boxWeightsLb: '',
  date: '2026-12-01',
})

/**
 * mock-only 页接线（§102 登记）：real 试算走契约 POST /freight/trial
 * 与 /trial-inbound（客户/仓库/渠道为服务端事实，不再用演示方案）；
 * mock 本地试算引擎同语义不变。
 */
const realMode = isRealApiMode()
const realCustomers = ref<CustomerDto[]>([])
const realFreights = ref<OmpFreightDto[]>([])
const realCustomerId = ref<number | undefined>(undefined)
const realWarehouseId = ref<number | undefined>(undefined)
const realChannelCode = ref('')
const realError = ref('')
const realResult = ref<FreightTrialResultDto | null>(null)
const realInboundResult = ref<FreightTrialResultDto | null>(null)
const realWarehouses = computed(() => session.result?.warehouses ?? [])

onMounted(async () => {
  if (!realMode) return
  try {
    realCustomers.value = await listOmpCustomers(getApiClient())
    realCustomerId.value = realCustomers.value[0]?.id
    realWarehouseId.value = realWarehouses.value[0]?.id
    realFreights.value = await listOmpFreights(getApiClient())
    realChannelCode.value = realFreights.value[0]?.channelCode ?? ''
  } catch (error) {
    realError.value = `试算目录加载失败：${pageErrorText(error)}`
  }
})

function parseBoxWeights(): number[] | null {
  const weights = form.boxWeightsLb
    .split(/[,，\s]+/)
    .filter((t) => t.trim() !== '')
    .map((t) => Number(t))
  if (weights.some((w) => !Number.isFinite(w) || w < 0)) {
    ElMessage.error('逐箱重量须为非负数字（lb），以逗号分隔')
    return null
  }
  return weights
}

async function runRealTrial(inbound: boolean) {
  if (realCustomerId.value === undefined || realWarehouseId.value === undefined) {
    return ElMessage.error('请选择客户与仓库')
  }
  const boxWeightsLb = parseBoxWeights()
  if (boxWeightsLb === null) return
  const base = {
    customerId: realCustomerId.value,
    warehouseId: realWarehouseId.value,
    businessDate: form.date,
    actualWeightKg: form.actualWeight,
    lengthCm: form.length,
    widthCm: form.width,
    heightCm: form.height,
    qty: form.qty,
    boxWeightsLb,
  }
  try {
    if (inbound) {
      realInboundResult.value = await trialOmpFreightInbound(getApiClient(), base)
    } else {
      if (!realChannelCode.value) return ElMessage.error('请选择物流渠道')
      realResult.value = await trialOmpFreight(getApiClient(), {
        ...base,
        channelCode: realChannelCode.value,
        recipientCountry: form.country,
        recipientZip: form.zip,
      })
    }
    realError.value = ''
  } catch (error) {
    realError.value = `试算失败：${pageErrorText(error)}`
  }
}

const plan = computed(() => MOCK_PRICING_PLANS.find((p) => p.id === form.planId))
const planFreights = computed(() =>
  MOCK_FREIGHTS.filter((f) => plan.value?.freightIds.includes(f.id)),
)
const freight = computed(() => MOCK_FREIGHTS.find((f) => f.id === form.freightId))

// 切换方案时物流费须落回该方案名下（避免跨方案错配计价）
watch(
  () => form.planId,
  () => {
    if (!planFreights.value.some((f) => f.id === form.freightId)) {
      form.freightId = planFreights.value[0]?.id ?? ''
    }
  },
)

const inboundLines = ref<TrialLine[] | null>(null)
const inboundTotal = ref('0.000000')

// 入库试算（backend §115）：只算入库操作费，运费恒 0；与出库试算共用方案/件数/逐箱事实
function runInboundTrial() {
  if (realMode) return void runRealTrial(true)
  const p = plan.value
  if (!p) return ElMessage.error('请选择方案')
  const boxWeightsLb = form.boxWeightsLb
    .split(/[,，\s]+/)
    .filter((t) => t.trim() !== '')
    .map((t) => Number(t))
  if (boxWeightsLb.some((w) => !Number.isFinite(w) || w < 0)) {
    return ElMessage.error('逐箱重量须为非负数字（lb），以逗号分隔')
  }
  const items = MOCK_FEE_ITEMS.filter((i) => p.feeItemIds.includes(i.id))
  const lines: TrialLine[] = []
  let totalMicro = 0n
  for (const unit of ['kg', 'lb'] as const) {
    const scoped = items.filter((i) => i.weightUnit === unit)
    if (!scoped.length) continue
    const part = trialInboundFees(scoped, {
      qty: form.qty,
      ticketWeight: unit === 'kg' ? form.actualWeight : kgToLb(form.actualWeight),
      boxWeightsLb,
      adjustments: p.adjustments,
      length: form.length,
      width: form.width,
      height: form.height,
    })
    lines.push(...part.lines)
    totalMicro += BigInt(Math.round(Number(part.total) * 1e6))
  }
  inboundLines.value = lines
  inboundTotal.value = (Number(totalMicro) / 1e6).toFixed(6)
}

const result = ref<TrialResult | null>(null)
const opLines = ref<TrialLine[]>([])
const opTotal = ref('0.000000')
const grandTotal = ref('0.000000')

function runTrial() {
  if (realMode) return void runRealTrial(false)
  const f = freight.value
  const p = plan.value
  if (!f || !p) return ElMessage.error('请选择方案与物流费')
  const scheme = MOCK_ZONE_SCHEMES.find((s) => s.id === f.zoneSchemeId)
  if (!scheme) return ElMessage.error('物流费未绑分区方案')
  const surcharges = MOCK_SURCHARGES.filter((s) => f.surchargeIds.includes(s.id))
  const fuelRule = f.fuelRuleId
    ? (MOCK_FUEL_RULES.find((r) => r.id === f.fuelRuleId) ?? null)
    : null
  result.value = trialFreight({
    freight: f,
    scheme,
    country: form.country,
    zip: form.zip,
    actualWeight: form.actualWeight,
    length: form.length,
    width: form.width,
    height: form.height,
    date: form.date,
    surcharges,
    fuelRule,
    planFuelPercent: fuelRule ? null : p.fuelPercent,
  })
  // 操作费与运费同源试算（规格 §7.6 复刻要求）：按方案费用项、按渠道绑定过滤
  const items = MOCK_FEE_ITEMS.filter((i) => p.feeItemIds.includes(i.id))
  const weightKg = f.unit === 'kg' ? form.actualWeight : lbToKg(form.actualWeight)
  const dimsCm = {
    length: f.unit === 'kg' ? form.length : inToCm(form.length),
    width: f.unit === 'kg' ? form.width : inToCm(form.width),
    height: f.unit === 'kg' ? form.height : inToCm(form.height),
  }
  // 逐箱重量事实（盘点 A12）：逗号分隔 lb，ELIGIBLE_BOX_QTY 按上限数合格箱；
  // 留空 = 空箱集（合格箱数 0，与后端试算 boxWeightsLb 省略同口径）
  const boxWeightsLb = form.boxWeightsLb
    .split(/[,，\s]+/)
    .filter((t) => t.trim() !== '')
    .map((t) => Number(t))
  if (boxWeightsLb.some((w) => !Number.isFinite(w) || w < 0)) {
    return ElMessage.error('逐箱重量须为非负数字（lb），以逗号分隔')
  }
  const lines: TrialLine[] = []
  let totalMicro = 0n
  for (const unit of ['kg', 'lb'] as const) {
    const scoped = items.filter((i) => i.weightUnit === unit)
    if (!scoped.length) continue
    const part = trialOperationFees(scoped, {
      category: '出库操作费',
      channelCode: f.channelCode,
      qty: form.qty,
      ticketWeight: unit === 'kg' ? weightKg : kgToLb(weightKg),
      boxWeightsLb,
      adjustments: p.adjustments,
      ...dimsCm,
    })
    lines.push(...part.lines)
    totalMicro += BigInt(Math.round(Number(part.total) * 1e6))
  }
  opLines.value = lines
  opTotal.value = (Number(totalMicro) / 1e6).toFixed(6)
  const grand = Number(result.value.total) + Number(opTotal.value)
  grandTotal.value = grand.toFixed(6)
}
</script>

<template>
  <div>
    <h2 class="page-title">费用试算</h2>
    <el-form :model="form" label-width="90px" class="trial-form">
      <el-form-item v-if="realMode" label="客户">
        <el-select v-model="realCustomerId" data-testid="omp-trial-customer-select">
          <el-option
            v-for="c in realCustomers"
            :key="c.id"
            :label="`${c.code} ${c.name}`"
            :value="c.id"
          />
        </el-select>
      </el-form-item>
      <el-form-item v-if="realMode" label="仓库">
        <el-select v-model="realWarehouseId" data-testid="omp-trial-warehouse-select">
          <el-option
            v-for="w in realWarehouses"
            :key="w.id"
            :label="`${w.code} ${w.name}`"
            :value="w.id"
          />
        </el-select>
      </el-form-item>
      <el-form-item v-if="!realMode" label="报价方案">
        <el-select v-model="form.planId" data-testid="omp-trial-plan-select">
          <el-option
            v-for="p in plans"
            :key="p.id"
            :label="`${p.name}（${p.code}）`"
            :value="p.id"
          />
        </el-select>
      </el-form-item>
      <el-form-item v-if="realMode" label="物流渠道">
        <el-select v-model="realChannelCode" data-testid="omp-trial-channel-select">
          <el-option
            v-for="f in realFreights"
            :key="f.id"
            :label="`${f.name}（${f.channelCode}）`"
            :value="f.channelCode"
          />
        </el-select>
      </el-form-item>
      <el-form-item v-if="!realMode" label="物流费">
        <el-select v-model="form.freightId" data-testid="omp-trial-freight-select">
          <el-option
            v-for="f in planFreights"
            :key="f.id"
            :label="`${f.name}（${f.method}）`"
            :value="f.id"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="目的地">
        <el-input
          v-model="form.country"
          style="width: 90px"
          data-testid="omp-trial-country-input"
        />
        <el-input
          v-model="form.zip"
          style="width: 130px; margin-left: 8px"
          placeholder="邮编"
          data-testid="omp-trial-zip-input"
        />
      </el-form-item>
      <el-form-item :label="`实重（${freight?.unit ?? 'kg'}）`">
        <el-input-number
          v-model="form.actualWeight"
          :min="0"
          :step="0.1"
          data-testid="omp-trial-weight-input"
        />
        <span class="muted">{{ freight?.unit }}（随物流费单位）</span>
      </el-form-item>
      <el-form-item :label="`尺寸（${freight?.unit === 'kg' ? 'cm' : 'in'}）`">
        <el-input-number v-model="form.length" :min="0" data-testid="omp-trial-length-input" />
        <span class="sep">×</span>
        <el-input-number v-model="form.width" :min="0" data-testid="omp-trial-width-input" />
        <span class="sep">×</span>
        <el-input-number v-model="form.height" :min="0" data-testid="omp-trial-height-input" />
        <span class="muted">{{ freight?.unit === 'kg' ? 'cm' : 'in' }}</span>
      </el-form-item>
      <el-form-item label="件数">
        <el-input-number v-model="form.qty" :min="1" data-testid="omp-trial-qty-input" />
      </el-form-item>
      <el-form-item label="逐箱重量（lb）">
        <el-input
          v-model="form.boxWeightsLb"
          style="width: 260px"
          placeholder="如 10, 50, 80（lb，逗号分隔；留空 = 无逐箱事实）"
          data-testid="omp-trial-box-weights-input"
        />
        <span class="muted">按合格箱数计费的费用项据此数箱（≤ 单箱上限）</span>
      </el-form-item>
      <el-form-item label="计费日期">
        <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
        <div data-testid="omp-trial-date-picker">
          <el-date-picker v-model="form.date" type="date" value-format="YYYY-MM-DD" />
        </div>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" data-testid="omp-trial-submit" @click="runTrial">试算</el-button>
        <el-button data-testid="omp-trial-inbound-submit" @click="runInboundTrial">
          入库试算
        </el-button>
      </el-form-item>
    </el-form>

    <el-alert
      v-if="realError"
      type="error"
      :closable="false"
      :title="realError"
      data-testid="omp-trial-error"
    />
    <div v-if="realMode && realInboundResult" class="result" data-testid="omp-trial-real-inbound-result">
      <h3 class="section-title">入库试算构成（服务端，与上架实扣同源）</h3>
      <el-table :data="realInboundResult.lines" border empty-text="暂无符合条件的数据">
        <el-table-column prop="label" label="费用行" min-width="240" / empty-text="暂无符合条件的数据">
        <el-table-column label="金额" width="140" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ formatMoney(String(row.amount)) }}</template>
        </el-table-column>
        <el-table-column prop="note" label="口径" min-width="240" / empty-text="暂无符合条件的数据">
      </el-table>
      <p class="total">
        入库试算总计 <strong>{{ formatMoney(String(realInboundResult.total)) }}</strong>
      </p>
    </div>
    <div v-if="realMode && realResult" class="result" data-testid="omp-trial-real-result">
      <el-alert
        v-for="(w, i) in realResult.warnings"
        :key="i"
        type="warning"
        :closable="false"
        :title="w"
      />
      <h3 class="section-title">试算构成（服务端，与实扣同源）</h3>
      <el-table :data="realResult.lines" border empty-text="暂无符合条件的数据">
        <el-table-column prop="label" label="费用行" min-width="240" / empty-text="暂无符合条件的数据">
        <el-table-column label="金额" width="140" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ formatMoney(String(row.amount)) }}</template>
        </el-table-column>
        <el-table-column prop="note" label="口径" min-width="240" / empty-text="暂无符合条件的数据">
      </el-table>
      <p class="total">
        运费合计 {{ formatMoney(String(realResult.freightTotal)) }} + 操作费合计
        {{ formatMoney(String(realResult.operationFeeTotal)) }} =
        <strong>试算总计 {{ formatMoney(String(realResult.total)) }}</strong>
      </p>
      <p v-if="realResult.trace" class="note">{{ realResult.trace }}</p>
    </div>

    <div v-if="inboundLines" class="result" data-testid="omp-trial-inbound-result">
      <h3 class="section-title">入库试算构成（只算入库操作费）</h3>
      <el-table :data="inboundLines" border data-testid="omp-trial-inbound-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="label" label="费用行" min-width="240" / empty-text="暂无符合条件的数据">
        <el-table-column label="金额" width="140" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
        </el-table-column>
        <el-table-column prop="note" label="口径" min-width="240" / empty-text="暂无符合条件的数据">
      </el-table>
      <p class="total">
        运费 {{ formatMoney('0') }}（入库无尾程物流费）+ 入库操作费合计
        {{ formatMoney(inboundTotal) }} =
        <strong>入库试算总计 {{ formatMoney(inboundTotal) }}</strong>
      </p>
    </div>

    <div v-if="result" class="result">
      <el-alert v-if="result.warning" type="warning" :closable="false" :title="result.warning" />
      <h3 class="section-title">
        运费构成（命中分区 {{ result.zone ?? '—'
        }}<template v-if="result.matchType">
          · 匹配方式 {{ result.matchType }} · 命中值 {{ result.matchedValue ?? '—' }}</template
        >）
      </h3>
      <el-table :data="result.lines" border data-testid="omp-trial-freight-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="label" label="费用行" min-width="240" / empty-text="暂无符合条件的数据">
        <el-table-column label="金额" width="140" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
        </el-table-column>
        <el-table-column prop="note" label="口径" min-width="240" / empty-text="暂无符合条件的数据">
      </el-table>
      <p v-if="result.dropped.length" class="note">
        互斥裁掉（留痕）：{{
          result.dropped.map((d) => `${d.name} ${formatMoney(d.amount)}`).join('；')
        }}
      </p>
      <h3 class="section-title">操作费构成</h3>
      <el-table :data="opLines" border data-testid="omp-trial-operation-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="label" label="费用行" min-width="240" / empty-text="暂无符合条件的数据">
        <el-table-column label="金额" width="140" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
        </el-table-column>
        <el-table-column prop="note" label="口径" min-width="240" / empty-text="暂无符合条件的数据">
      </el-table>
      <div class="steps">
        <p v-for="(s, i) in result.steps" :key="i" class="step">{{ s }}</p>
      </div>
      <p class="total">
        运费合计 {{ formatMoney(result.total) }} + 操作费合计 {{ formatMoney(opTotal) }} =
        <strong>试算总计 {{ formatMoney(grandTotal) }}</strong>
      </p>
      <p class="note">{{ TRIAL_RENT_NOTE }}</p>
      <p class="note">试算不含包材费行：包材绑定仅作仓内耗材管理、本版不计费（规格 §7.2 F2）。</p>
    </div>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.trial-form {
  max-width: 560px;
}
.section-title {
  font-size: 15px;
  margin: 18px 0 10px;
}
.muted {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-left: 8px;
}
.sep {
  margin: 0 4px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
}
.steps {
  margin-top: 12px;
}
.step {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin: 2px 0;
}
.total {
  font-size: 15px;
  margin-top: 14px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
