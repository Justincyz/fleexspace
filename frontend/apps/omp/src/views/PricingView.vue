<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  adjustmentExplanation,
  ALL_CHANNELS,
  ApiError,
  billingSettingsFromDto,
  channelName,
  createOmpFeeItem,
  feeItemFromDto,
  feeItemToSavePayload,
  listOmpFeeItems,
  updateOmpFeeItem,
  FEE_CONDITION_FIELD_REGISTRY,
  FEE_CONDITION_OPERATOR_LABELS,
  feeItemLadderFromRules,
  customerCodeDirectory,
  customersEligibleForNewPlan,
  findPlanOverlap,
  findRentTableLocal,
  formatMoney,
  freightSyncStatus,
  getApiClient,
  getOmpBillingSettings,
  getOmpPlanRentTable,
  isRealApiMode,
  listOmpCustomers,
  listOmpPricingPlans,
  MOCK_BILLING_SETTINGS,
  MOCK_CHANNELS,
  MOCK_CUSTOMERS,
  MOCK_FEE_ITEMS,
  MOCK_FREIGHTS,
  MOCK_FREIGHT_TEMPLATES,
  MOCK_PRICING_PLANS,
  MOCK_RENT_TABLES,
  MOCK_WAREHOUSE_RECORDS,
  planEffectiveStatus,
  RENT_INVENTORY_TYPE_LABELS,
  rentTableFromView,
  rentTierToPayload,
  saveOmpPlanRentTable,
  saveRentTableLocal,
  setOmpPreCharge,
  syncFreightFromTemplate,
  approveOmpPricingPlan,
  attachOmpPlanFeeItem,
  attachOmpPlanFreight,
  createOmpPricingPlan,
  detachOmpPlanFeeItem,
  detachOmpPlanFreight,
  discardOmpPricingPlan,
  freightFromDto,
  getOmpFreightSyncStatus,
  listOmpFreights,
  listOmpPlanFeeItems,
  listOmpPlanFreights,
  listOmpLogisticsChannels,
  listOmpWarehouses,
  pricingPlanFromDto,
  syncOmpFreightFromTemplate,
  updateOmpFreight,
  updateOmpPlanValidity,
  updateOmpPricingPlan,
  volumetricModeToDto,
  validateFeeItem,
  type BillingSettingsRecord,
  type BillingWeightParams,
  type FeeItem,
  type FeeItemRule,
  type Freight,
  type PlanAdjustment,
  type PricingPlan,
  type PricingPlanDto,
  type RentInventoryType,
  type RentTableRecord,
  type RentTierRecord,
  pageErrorText,
  createDirtyTracker,
} from '@fleex/shared'
import {
  useDirtyDialogClose,
  useDirtyFormDialog,
  useDirtyLeaveGuard,
  useRequestSeq,
} from '@fleex/ui-shell'
import BillingWeightPipelineForm from '../components/BillingWeightPipelineForm.vue'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealFeeItemsSeq = useRequestSeq()
const queryRentTableSeq = useRequestSeq()
const loadBillingSettingsSeq = useRequestSeq()

const props = defineProps<{ tab?: 'freight' | 'fees' | 'plans' | 'rent' | 'settings' }>()
const activeTab = ref(props.tab ?? 'plans')
// 深挖二十八轮：页签 props 同步（父级切 tab 时跟随）
watch(
  () => props.tab,
  (tab) => {
    if (tab) activeTab.value = tab
  },
)
/** 真实今日（本地日期，防 UTC 跨日偏移） */
const today = (() => {
  const now = new Date()
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`
})()

// --- 物流费（快照同步） ---------------------------------------------------------
const freights = ref(
  isRealApiMode()
    ? []
    : MOCK_FREIGHTS.map((f) => ({ ...f, bands: f.bands.map((b) => ({ ...b })) })),
)
const pricingError = ref('')
const realSyncStatus = ref(new Map<string, string>())
const templateOf = (id: string) => MOCK_FREIGHT_TEMPLATES.find((t) => t.id === id)
const syncStatusOf = (f: (typeof freights.value)[number]) => {
  if (isRealApiMode()) return realSyncStatus.value.get(f.id) ?? '已同步'
  const t = templateOf(f.templateId)
  return t ? freightSyncStatus(f, t) : '已同步'
}
async function loadRealFreights() {
  try {
    const dtos = await listOmpFreights(getApiClient())
    freights.value = dtos.map(freightFromDto)
    const settled = await Promise.allSettled(
      dtos.map(
        async (d) => [String(d.id), await getOmpFreightSyncStatus(getApiClient(), d.id)] as const,
      ),
    )
    realSyncStatus.value = new Map(
      settled.flatMap((r) =>
        r.status === 'fulfilled'
          ? [
              [
                r.value[0],
                r.value[1].status === 'OUT_OF_SYNC' ? '模板已变更未同步' : '已同步',
              ] as const,
            ]
          : [],
      ),
    )
  } catch (error) {
    pricingError.value = `物流费列表加载失败：${pageErrorText(error)}`
  }
}

async function syncFreight(row: (typeof freights.value)[number]) {
  if (realMode) {
    try {
      await syncOmpFreightFromTemplate(getApiClient(), Number(row.id))
      ElMessage.success(`「${row.name}」已同步模板段表`)
      await loadRealFreights()
    } catch (error) {
      pricingError.value = pageErrorText(error)
    }
    return
  }
  const t = templateOf(row.templateId)
  if (!t) return
  Object.assign(row, syncFreightFromTemplate(row, t))
  ElMessage.success(`「${row.name}」已同步模板段表`)
}

// --- 物流费计费重管线配置（规格 §7.4 P0005，契约 FreightCreate 六参数） -------------
const freightDialog = ref(false)
const freightTarget = ref<Freight | null>(null)
const freightPipelineForm = reactive<BillingWeightParams>({})
// 深挖二十六轮：物流费管线弹窗脏守卫（fee/plan 已接勿动）。快照只在弹窗
// 打开时取六参数，关闭回 null，不与页内其他表单共用对象互相污染。
// （守卫定义见上注）
const {
  markClean: markFreightClean,
  onClosed: onFreightClosed,
  beforeClose: freightBeforeClose,
  saving: freightSaving,
  runSaving: runFreightSaving,
  requestClose: requestCloseFreight,
} = useDirtyFormDialog(
  () =>
    freightDialog.value
      ? {
          volumetricTriggerMode: freightPipelineForm.volumetricTriggerMode ?? null,
          volumetricVolumeThreshold: freightPipelineForm.volumetricVolumeThreshold ?? null,
          volumetricMultipleThreshold: freightPipelineForm.volumetricMultipleThreshold ?? null,
          volumetricActualThreshold: freightPipelineForm.volumetricActualThreshold ?? null,
          carryStep: freightPipelineForm.carryStep ?? null,
          minBillingWeight: freightPipelineForm.minBillingWeight ?? null,
        }
      : null,
  {
    leave: 'omp-pricing-freight-dirty-leave-dialog',
    close: 'omp-pricing-freight-dirty-close-dialog',
  },
)

function openFreightEdit(row: Freight) {
  freightTarget.value = row
  Object.assign(freightPipelineForm, {
    volumetricTriggerMode: row.volumetricTriggerMode ?? null,
    volumetricVolumeThreshold: row.volumetricVolumeThreshold ?? null,
    volumetricMultipleThreshold: row.volumetricMultipleThreshold ?? null,
    volumetricActualThreshold: row.volumetricActualThreshold ?? null,
    carryStep: row.carryStep ?? null,
    minBillingWeight: row.minBillingWeight ?? null,
  })
  freightDialog.value = true
  markFreightClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveFreightPipeline(...args: Parameters<typeof saveFreightPipelineInner>) {
  await runFreightSaving(async () => {
    await saveFreightPipelineInner(...args)
  })
}
async function saveFreightPipelineInner() {
  if (!freightTarget.value) return
  if (realMode) {
    try {
      const dto = await updateOmpFreight(getApiClient(), Number(freightTarget.value.id), {
        volumetricTriggerMode: volumetricModeToDto(freightPipelineForm.volumetricTriggerMode),
        volumetricVolumeThreshold: freightPipelineForm.volumetricVolumeThreshold ?? null,
        volumetricMultipleThreshold: freightPipelineForm.volumetricMultipleThreshold ?? null,
        volumetricActualThreshold: freightPipelineForm.volumetricActualThreshold ?? null,
        carryStep: freightPipelineForm.carryStep ?? null,
        minBillingWeight: freightPipelineForm.minBillingWeight ?? null,
        clearThresholds:
          freightPipelineForm.volumetricVolumeThreshold == null &&
          freightPipelineForm.volumetricMultipleThreshold == null &&
          freightPipelineForm.volumetricActualThreshold == null,
      })
      Object.assign(freightTarget.value, freightFromDto(dto))
      markFreightClean()
      freightDialog.value = false
      ElMessage.success(`「${freightTarget.value.name}」计费重管线参数已保存`)
    } catch (error) {
      pricingError.value = pageErrorText(error)
    }
    return
  }
  Object.assign(freightTarget.value, { ...freightPipelineForm })
  markFreightClean()
  freightDialog.value = false
  ElMessage.success(`「${freightTarget.value.name}」计费重管线参数已保存`)
}

// --- 计费项管理（操作费） -------------------------------------------------------
// 费用项接真（主数据簇接线包 2026-12-09；条件编辑面对齐包 2026-12-09，契约
// OMP v1.0.18）：real 模式列表/新建/编辑接真 /api/omp/fee-items（后端无删除
// 端点，页面不提供删除）。GET 回 FeeItemView（实体 + rules），编辑面按后端
// 条件模型（字段/算子/值三段）+ 分档（rangeFrom/rangeTo/unitPrice）逐字段
// 呈现、顺序即回读序；保存以表单全部规则整体替换（后端整体替换口径），
// 条件真实下发。同源 validateFeeItem 为前端预检（与后端校验原文逐项对齐），
// 后端校验原文为最终判定。mock 模式同模型同校验（种子标签条件已保形映射）。
// 五标量编辑面（标量字段编辑面补齐包 2026-12-10）：freeQty / dimDivisor /
// boxWeightLimitLb / minCharge / maxCharge 由「回读原样回环」升级为表单可编辑
// 控件，语义以后端实体/引擎为准（见 pricing.ts FeeItem 五字段注）：freeQty
// 不可空（缺省 0）、其余四字段可空（清空回写 null = 清除），后端对五字段无
// 取值范围校验、前端不另立口径，仅 ELIGIBLE_BOX_QTY 须 boxWeightLimitLb
// 非空一条由 validateFeeItem 同源镜像。
const cloneFeeRules = (rules: FeeItemRule[]): FeeItemRule[] =>
  rules.map((r) => ({
    conditions: r.conditions.map((c) => ({ ...c })),
    tiers: r.tiers.map((t) => ({ ...t })),
  }))

const feeItems = ref<FeeItem[]>(
  isRealApiMode()
    ? []
    : MOCK_FEE_ITEMS.map((i) => ({
        ...i,
        rules: cloneFeeRules(i.rules),
        tiers: i.tiers.map((t) => ({ ...t })),
        applicableChannels: Array.isArray(i.applicableChannels)
          ? [...i.applicableChannels]
          : i.applicableChannels,
      })),
)
const feeLoadError = ref('')

async function loadRealFeeItems() {
  const isCurrentLoadRealFeeItems = loadRealFeeItemsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    const dtos = await listOmpFeeItems(getApiClient())
    if (!isCurrentLoadRealFeeItems()) return
    feeItems.value = dtos.map((dto) => feeItemFromDto(dto))
    feeLoadError.value = ''
  } catch (error) {
    if (!isCurrentLoadRealFeeItems()) return
    const text = pageErrorText(error)
    feeLoadError.value = `费用项列表加载失败：${text}`
  }
}
const feeDialog = ref(false)
const editingFeeId = ref<string | null>(null)
const feeWarnings = ref<string[]>([])
const emptyFeeRule = (): FeeItemRule => ({
  conditions: [],
  tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 0 }],
})
const feeFormDefaults = (): FeeItem => ({
  id: '',
  name: '',
  category: '出库操作费',
  billingVariable: '件数',
  dispositionAction: null,
  pricingMode: 'PER_UNIT',
  rules: [emptyFeeRule()],
  weightUnit: 'kg',
  weightBasis: '实重',
  dimDivisor: null,
  boxWeightLimitLb: null,
  freeQty: 0,
  minCharge: null,
  maxCharge: null,
  tiers: [{ upTo: null, price: 0 }],
  applicableChannels: ALL_CHANNELS,
  enabled: true,
})
const feeForm = reactive<FeeItem>(feeFormDefaults())
const feeAllChannels = ref(true)
const feeChannelList = ref<string[]>([])

// 深挖二十二轮：费用项编辑脏守卫——快照含渠道两 ref（勾选集排序防换序
// 假脏），派生 tiers 置 undefined 由 stableStringify 过滤排除（tiers ≡
// rules[0] 分档链，规则变更已由 rules 本身致脏，不重复计）
const feeDirtyTracker = createDirtyTracker<unknown>(null)
function feeSnapshot() {
  return {
    ...feeForm,
    tiers: undefined,
    allChannels: feeAllChannels.value,
    channelList: [...feeChannelList.value].sort(),
  }
}
const isFeeDirty = () => feeDirtyTracker.isDirty(feeSnapshot())
useDirtyLeaveGuard(() => feeDialog.value && isFeeDirty(), 'omp-pricing-fee-dirty-leave-dialog')
// 深挖二十四轮：费用项弹窗关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定
const {
  beforeClose: feeBeforeClose,
  saving: feeSaving,
  runSaving: runFeeSaving,
  requestClose: requestCloseFee,
} = useDirtyDialogClose(isFeeDirty, 'omp-pricing-fee-dirty-close-dialog')

function openFeeCreate() {
  editingFeeId.value = null
  Object.assign(feeForm, feeFormDefaults())
  feeAllChannels.value = true
  feeChannelList.value = []
  feeWarnings.value = []
  feeDialog.value = true
  feeDirtyTracker.markClean(feeSnapshot())
}

function openFeeEdit(row: FeeItem) {
  editingFeeId.value = row.id
  Object.assign(feeForm, {
    ...row,
    rules: cloneFeeRules(row.rules),
    tiers: row.tiers.map((t) => ({ ...t })),
    applicableChannels: Array.isArray(row.applicableChannels)
      ? [...row.applicableChannels]
      : row.applicableChannels,
  })
  feeAllChannels.value = row.applicableChannels === ALL_CHANNELS
  feeChannelList.value = Array.isArray(row.applicableChannels) ? [...row.applicableChannels] : []
  feeWarnings.value = validateFeeItem(row).warnings
  feeDialog.value = true
  feeDirtyTracker.markClean(feeSnapshot())
}

function refreshFeeWarnings() {
  feeForm.applicableChannels = feeAllChannels.value ? ALL_CHANNELS : [...feeChannelList.value]
  feeWarnings.value = validateFeeItem({ ...feeForm }).warnings
}

/** 规则集变更后同步派生阶梯（tiers ≡ rules[0] 分档链）并刷新预检提示 */
function syncFeeDerived() {
  feeForm.tiers = feeItemLadderFromRules(feeForm.rules)
  refreshFeeWarnings()
}

function addFeeRule() {
  feeForm.rules.push(emptyFeeRule())
  syncFeeDerived()
}

function deleteFeeRule(index: number) {
  feeForm.rules.splice(index, 1)
  syncFeeDerived()
}

function addFeeCondition(rule: FeeItemRule) {
  rule.conditions.push({ field: 'ARRIVAL_TYPE', operator: 'EQ', value: '' })
  syncFeeDerived()
}

function deleteFeeCondition(rule: FeeItemRule, index: number) {
  rule.conditions.splice(index, 1)
  syncFeeDerived()
}

function addFeeTier(rule: FeeItemRule) {
  rule.tiers.push({ rangeFrom: null, rangeTo: null, unitPrice: 0 })
  syncFeeDerived()
}

function deleteFeeTier(rule: FeeItemRule, index: number) {
  rule.tiers.splice(index, 1)
  syncFeeDerived()
}

/** 计费变量变更：重量型变量后端强制 FLAT_PER_TICKET，选入时自动切换定价模式 */
function onFeeBillingVariableChange() {
  if (feeForm.billingVariable === '票总重' || feeForm.billingVariable === '单SKU重量') {
    feeForm.pricingMode = 'FLAT_PER_TICKET'
  }
  refreshFeeWarnings()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveFeeItem(...args: Parameters<typeof saveFeeItemInner>) {
  await runFeeSaving(async () => {
    await saveFeeItemInner(...args)
  })
}
async function saveFeeItemInner() {
  feeForm.applicableChannels = feeAllChannels.value ? ALL_CHANNELS : [...feeChannelList.value]
  // 计费动作标识归一：空白即空置（null），与契约 FeeItemSave 可空口径一致；
  // DISPOSITION_QTY 下空置由 validateFeeItem 按后端原文拦截（防静默 0 量）
  feeForm.dispositionAction = feeForm.dispositionAction?.trim()
    ? feeForm.dispositionAction.trim()
    : null
  // 五标量归一（与后端落库口径一致）：freeQty 不可空——后端控制器仅在非空时
  // 赋值、实体缺省 0，清空/未填一律按 0 保存；其余四字段可空，输入框清空
  // 产生的 undefined 归一为 null（回写即清除已设值，后端整体覆盖口径）
  feeForm.freeQty = feeForm.freeQty ?? 0
  feeForm.dimDivisor = feeForm.dimDivisor ?? null
  feeForm.boxWeightLimitLb = feeForm.boxWeightLimitLb ?? null
  feeForm.minCharge = feeForm.minCharge ?? null
  feeForm.maxCharge = feeForm.maxCharge ?? null
  const { errors, warnings } = validateFeeItem({ ...feeForm })
  feeWarnings.value = warnings
  if (errors.length) return ElMessage.error(errors[0])
  const snapshot: FeeItem = {
    ...feeForm,
    rules: cloneFeeRules(feeForm.rules),
    tiers: feeItemLadderFromRules(feeForm.rules),
    applicableChannels: Array.isArray(feeForm.applicableChannels)
      ? [...feeForm.applicableChannels]
      : feeForm.applicableChannels,
  }
  if (realMode) {
    try {
      const payload = feeItemToSavePayload(snapshot)
      if (editingFeeId.value === null) {
        const dto = await createOmpFeeItem(getApiClient(), payload)
        feeItems.value.unshift({ ...snapshot, id: String(dto.id) })
        ElMessage.success('费用项已创建')
      } else {
        const dto = await updateOmpFeeItem(getApiClient(), Number(editingFeeId.value), payload)
        const original = feeItems.value.find((i) => i.id === editingFeeId.value)
        if (!original) return
        Object.assign(original, { ...snapshot, id: String(dto.id) })
        ElMessage.success('费用项已保存（规则已按表单整体替换）')
      }
      feeDirtyTracker.markClean(feeSnapshot())
      feeDialog.value = false
    } catch (error) {
      const text = pageErrorText(error)
      ElMessage.error(text)
    }
    return
  }
  if (editingFeeId.value === null) {
    feeItems.value.push({ ...snapshot, id: `fi-${Date.now()}` })
    ElMessage.success('费用项已创建')
  } else {
    const original = feeItems.value.find((i) => i.id === editingFeeId.value)
    if (!original) return
    Object.assign(original, snapshot)
    ElMessage.success('费用项已保存')
  }
  feeDirtyTracker.markClean(feeSnapshot())
  feeDialog.value = false
}

/** 列表「规则/分档」呈现：全部规则逐条——条件摘要（字段 算子 值，AND 衔接）+ 分档链，顺序即回读序 */
const feeRulesText = (item: FeeItem) =>
  item.rules
    .map((rule, i) => {
      const conditions = rule.conditions.length
        ? rule.conditions
            .map(
              (c) =>
                `${FEE_CONDITION_FIELD_REGISTRY[c.field].label} ${FEE_CONDITION_OPERATOR_LABELS[c.operator]} ${c.value}`,
            )
            .join(' 且 ')
        : '无条件'
      const tiers = rule.tiers
        .map(
          (t) =>
            `[${t.rangeFrom === null ? '不限' : t.rangeFrom}, ${t.rangeTo === null ? '不限' : t.rangeTo}]：${formatMoney(t.unitPrice)}`,
        )
        .join('；')
      return `规则${i + 1}（${conditions}）：${tiers}`
    })
    .join(' ｜ ')

const feeScopeText = (item: FeeItem) =>
  item.applicableChannels === ALL_CHANNELS
    ? '全部渠道'
    : item.applicableChannels.map((c) => channelName(c)).join('、')

// --- 总报价方案 ---------------------------------------------------------------
const plans = ref<PricingPlan[]>(
  isRealApiMode()
    ? []
    : MOCK_PRICING_PLANS.map((p) => ({
        ...p,
        feeItemIds: [...p.feeItemIds],
        freightIds: [...p.freightIds],
        adjustments: p.adjustments.map((a) => ({ ...a })),
      })),
)
const typeFilter = ref<'全部' | '应收' | '应付'>('全部')
const filteredPlans = computed(() =>
  typeFilter.value === '全部'
    ? plans.value
    : plans.value.filter((p) => p.type === typeFilter.value),
)

const planDialog = ref(false)
const editingPlanId = ref<string | null>(null)
const planForm = reactive<PricingPlan>({
  id: '',
  code: '',
  name: '',
  type: '应收',
  customerCode: '',
  warehouseCode: 'MUSEZIYING',
  validFrom: '2026-12-06',
  validTo: '2027-12-31',
  status: '草稿',
  currency: 'USD',
  feeItemIds: [],
  freightIds: [],
  fuelPercent: null,
  adjustments: [],
})

const realWarehouseOptions = ref<Array<{ code: string; name: string; id: number }>>([])
const realChannelOptions = ref<Array<{ code: string; name: string }>>([])
const eligibleCustomers = computed(() => {
  const codes = isRealApiMode()
    ? [...realCustomerIdByCode.value.keys()]
    : MOCK_CUSTOMERS.map((c) => c.code)
  return editingPlanId.value !== null
    ? codes
    : customersEligibleForNewPlan(
        plans.value,
        codes,
        planForm.warehouseCode,
        planForm.validFrom,
        planForm.validTo,
      )
})
async function loadRealPlans() {
  try {
    const [customers, warehouses, dtos, channels] = await Promise.all([
      listOmpCustomers(getApiClient()),
      listOmpWarehouses(getApiClient()),
      listOmpPricingPlans(getApiClient()),
      listOmpLogisticsChannels(getApiClient()).catch(() => []),
    ])
    realCustomerIdByCode.value = new Map(customers.map((c) => [c.code, c.id]))
    realWarehouseOptions.value = warehouses.map((w) => ({ code: w.code, name: w.name, id: w.id }))
    realChannelOptions.value = channels.map((c) => ({ code: c.code, name: c.name }))
    const customerCode = new Map(customers.map((c) => [c.id, c.code]))
    const warehouseCode = new Map(warehouses.map((w) => [w.id, w.code]))
    realPlans.value = dtos
    plans.value = dtos.map((d) =>
      pricingPlanFromDto(
        d,
        customerCode.get(d.customerId) ?? `#${d.customerId}`,
        warehouseCode.get(d.warehouseId) ?? `#${d.warehouseId}`,
      ),
    )
    if (!rentPlanKey.value && dtos.length) rentPlanKey.value = String(dtos[0].id)
  } catch (error) {
    pricingError.value = `方案列表加载失败：${pageErrorText(error)}`
  }
}

const planDirtyTracker = createDirtyTracker(planForm)
const isPlanDirty = () => planDirtyTracker.isDirty(planForm)
useDirtyLeaveGuard(() => planDialog.value && isPlanDirty(), 'omp-pricing-plan-dirty-leave-dialog')
// 深挖二十四轮：计价方案弹窗关闭路与离开守卫共用裸判定
const {
  beforeClose: planBeforeClose,
  saving: planSaving,
  runSaving: runPlanSaving,
  requestClose: requestClosePlan,
} = useDirtyDialogClose(isPlanDirty, 'omp-pricing-plan-dirty-close-dialog')

function openPlanCreate() {
  editingPlanId.value = null
  Object.assign(planForm, {
    id: '',
    code: '',
    name: '',
    type: '应收',
    customerCode: '',
    warehouseCode: 'MUSEZIYING',
    validFrom: '2026-12-06',
    validTo: '2027-12-31',
    status: '草稿',
    currency: 'USD',
    feeItemIds: [],
    freightIds: [],
    fuelPercent: null,
    adjustments: [],
  })
  planDialog.value = true
  planDirtyTracker.markClean(planForm)
}

async function openPlanEdit(row: PricingPlan) {
  editingPlanId.value = row.id
  Object.assign(planForm, {
    ...row,
    feeItemIds: [...row.feeItemIds],
    freightIds: [...row.freightIds],
    adjustments: row.adjustments.map((a) => ({ ...a })),
  })
  if (realMode) {
    try {
      const [feeMounts, freightMounts] = await Promise.all([
        listOmpPlanFeeItems(getApiClient(), Number(row.id)),
        listOmpPlanFreights(getApiClient(), Number(row.id)).catch(() => []),
      ])
      planForm.feeItemIds = feeMounts.map((m) => String(m.feeItemId))
      planForm.adjustments = feeMounts.map((m) => ({
        feeItemId: String(m.feeItemId),
        type:
          m.adjustmentType === 'SUBTRACT' ? '减' : m.adjustmentType === 'MULTIPLY' ? '乘' : '加',
        value: m.adjustmentValue == null ? 0 : Number(m.adjustmentValue),
      }))
      planForm.freightIds = freightMounts.map((m) => String(m.freightId))
    } catch (error) {
      pricingError.value = `方案挂载回读失败：${pageErrorText(error)}`
    }
  }
  // 深挖十九轮：渲染期 adjustmentFor 会给已勾费用项补默认调整行，
  // 须在 markClean 前预填，否则打开即假脏（离开误拦）
  for (const fid of planForm.feeItemIds) adjustmentFor(fid)
  planDialog.value = true
  planDirtyTracker.markClean(planForm)
}

function adjustmentFor(feeItemId: string): PlanAdjustment {
  let adj = planForm.adjustments.find((a) => a.feeItemId === feeItemId)
  if (!adj) {
    adj = { feeItemId, type: '加', value: 0 }
    planForm.adjustments.push(adj)
  }
  return adj
}

function feeBasePrice(feeItemId: string): number {
  const item = feeItems.value.find((i) => i.id === feeItemId)
  return item?.tiers[0]?.price ?? 0
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function savePlan(...args: Parameters<typeof savePlanInner>) {
  await runPlanSaving(async () => {
    await savePlanInner(...args)
  })
}
async function savePlanInner() {
  if (!planForm.name.trim()) return ElMessage.error('方案名称不能为空')
  if (!planForm.customerCode) return ElMessage.error('请选择客户')
  if (planForm.validFrom > planForm.validTo) return ElMessage.error('有效期起止颠倒')
  const overlap = findPlanOverlap(plans.value, planForm, editingPlanId.value ?? undefined)
  if (overlap) {
    return ElMessage.error(
      `同客户同仓同时段已有应收方案「${overlap.name}（${overlap.code}）」，硬拦截：只允许一份`,
    )
  }
  // 缩短有效期保存确认（TC-WP07-017，盘点 A15）：与废弃同属计费影响动作，
  // 提示文案沿领星实测「未计费业务费用将按最新内容计费」（后端同口径须确认）；
  // 仅编辑既有方案且止日变早时触发，新建/延长/不变不弹框
  const editingOriginal =
    editingPlanId.value === null ? undefined : plans.value.find((p) => p.id === editingPlanId.value)
  if (editingOriginal && planForm.validTo < editingOriginal.validTo) {
    try {
      await confirmBox(
        `缩短方案「${planForm.name}」有效期至 ${planForm.validTo} 后，未计费业务费用将按最新内容计费，确认保存？`,
        '缩短有效期（计费影响确认）',
        { testId: 'omp-pricing-shorten-validity-dialog', type: 'warning' },
      )
    } catch {
      return // 取消：停留在编辑弹窗，不保存
    }
  }
  // 「乘」调整二次确认：把换算结果摆明，防止把 1.20% 误当 ×1.2（TC-WP07-005）
  const multiply = planForm.adjustments.filter((a) => a.type === '乘' && a.value !== 0)
  if (multiply.length) {
    const text = multiply.map((a) => adjustmentExplanation(a, feeBasePrice(a.feeItemId))).join('；')
    try {
      await confirmBox(`请确认百分比调整的字面换算：${text}`, '乘调整二次确认', {
        testId: 'omp-pricing-multiply-adjust-dialog',
        type: 'warning',
      })
    } catch {
      return // 取消二次确认：停留在编辑弹窗，不保存（勿让 confirm 的 reject 变成未处理异常）
    }
  }
  if (realMode) {
    try {
      let planId: number
      if (editingPlanId.value === null) {
        const customerId = realCustomerIdByCode.value.get(planForm.customerCode)
        const warehouse = realWarehouseOptions.value.find((w) => w.code === planForm.warehouseCode)
        if (!customerId || !warehouse)
          return ElMessage.error('客户/仓库目录未加载完成，请刷新后重试')
        if (!planForm.code.trim()) return ElMessage.error('方案编号不能为空')
        const dto = await createOmpPricingPlan(getApiClient(), {
          code: planForm.code.trim(),
          name: planForm.name.trim(),
          type: planForm.type === '应付' ? 'PAYABLE' : 'RECEIVABLE',
          customerId,
          warehouseId: warehouse.id,
          currency: planForm.currency,
          validFrom: planForm.validFrom,
          validTo: planForm.validTo,
          fuelPct: planForm.fuelPercent,
        })
        planId = dto.id
      } else {
        planId = Number(editingPlanId.value)
        await updateOmpPricingPlan(getApiClient(), planId, {
          name: planForm.name.trim(),
          fuelPct: planForm.fuelPercent,
          clearFuelPct: planForm.fuelPercent === null,
        })
        if (
          editingOriginal &&
          (planForm.validFrom !== editingOriginal.validFrom ||
            planForm.validTo !== editingOriginal.validTo)
        ) {
          await updateOmpPlanValidity(getApiClient(), planId, {
            validFrom: planForm.validFrom,
            validTo: planForm.validTo,
            confirmed: true,
          })
        }
      }
      // 挂载差量同步：费用项（含调整）与物流费增删走挂载端点
      const [feeMounts, freightMounts] = await Promise.all([
        listOmpPlanFeeItems(getApiClient(), planId),
        listOmpPlanFreights(getApiClient(), planId).catch(() => []),
      ])
      const mountedFeeIds = new Set(feeMounts.map((m) => String(m.feeItemId)))
      for (const fid of planForm.feeItemIds) {
        const adj = planForm.adjustments.find((a) => a.feeItemId === fid)
        await attachOmpPlanFeeItem(getApiClient(), planId, {
          feeItemId: Number(fid),
          adjustmentType: adj?.type === '减' ? 'SUBTRACT' : adj?.type === '乘' ? 'MULTIPLY' : 'ADD',
          adjustmentValue: adj?.value ?? 0,
          adjustmentInput: adj?.type === '乘' ? 'PERCENT' : 'LITERAL',
          confirmed: true,
        })
      }
      for (const fid of mountedFeeIds) {
        if (!planForm.feeItemIds.includes(fid))
          await detachOmpPlanFeeItem(getApiClient(), planId, Number(fid))
      }
      const mountedFreightIds = new Set(freightMounts.map((m) => String(m.freightId)))
      for (const fid of planForm.freightIds) {
        if (!mountedFreightIds.has(fid))
          await attachOmpPlanFreight(getApiClient(), planId, Number(fid))
      }
      for (const fid of mountedFreightIds) {
        if (!planForm.freightIds.includes(fid))
          await detachOmpPlanFreight(getApiClient(), planId, Number(fid))
      }
      planDirtyTracker.markClean(planForm)
      planDialog.value = false
      ElMessage.success(editingPlanId.value === null ? '方案已创建（草稿）' : '方案已保存')
      await loadRealPlans()
    } catch (error) {
      pricingError.value = pageErrorText(error)
    }
    return
  }
  const snapshot: PricingPlan = {
    ...planForm,
    feeItemIds: [...planForm.feeItemIds],
    freightIds: [...planForm.freightIds],
    adjustments: planForm.adjustments
      .filter((a) => planForm.feeItemIds.includes(a.feeItemId))
      .map((a) => ({ ...a })),
  }
  if (editingPlanId.value === null) {
    plans.value.push({ ...snapshot, id: `plan-${Date.now()}`, code: snapshot.code || 'QS-新方案' })
    ElMessage.success('方案已创建（草稿）')
  } else {
    const original = plans.value.find((p) => p.id === editingPlanId.value)
    if (!original) return
    Object.assign(original, snapshot)
    ElMessage.success('方案已保存')
  }
  planDialog.value = false
}

async function advancePlan(row: PricingPlan, to: PricingPlan['status']) {
  if (realMode) {
    // 后端无「提交审核」中间态：草稿直接审核（DRAFT→APPROVED）
    try {
      await approveOmpPricingPlan(getApiClient(), Number(row.id))
      ElMessage.success(`方案「${row.name}」已审核通过`)
      await loadRealPlans()
    } catch (error) {
      pricingError.value = pageErrorText(error)
    }
    return
  }
  row.status = to
  ElMessage.success(`方案「${row.name}」已${to === '已审核' ? '审核通过' : '提交审核'}`)
}

async function discardPlan(row: PricingPlan) {
  try {
    await confirmBox(
      `废弃方案「${row.name}」后，该方案覆盖时段的未计费业务费用将无方案可依，确认废弃？`,
      '废弃方案（计费影响警告）',
      { testId: 'omp-pricing-discard-plan-dialog', type: 'warning' },
    )
  } catch {
    return // 取消废弃：状态不变（勿让 confirm 的 reject 变成未处理异常）
  }
  if (realMode) {
    try {
      await discardOmpPricingPlan(getApiClient(), Number(row.id))
      ElMessage.success('方案已废弃')
      await loadRealPlans()
    } catch (error) {
      pricingError.value = pageErrorText(error)
    }
    return
  }
  row.status = '已废弃'
  ElMessage.success('方案已废弃')
}

// --- 仓租表 + 计费设置（计费设置面接线包 2026-12-08，契约 OMP v1.0.10，后端 §39④⑥） ---
const realMode = isRealApiMode()

function cloneRentTable(table: RentTableRecord): RentTableRecord {
  return {
    ...table,
    tiers: table.tiers.map((t) => ({ ...t, monthlyRates: { ...t.monthlyRates } })),
  }
}

function blankRentTier(): RentTierRecord {
  return { fromAgeDays: 1, toAgeDays: null, monthlyRates: {} }
}

const rentPlanKey = ref('')
const realPlans = ref<PricingPlanDto[]>([])
const rentType = ref<RentInventoryType>('PRODUCT')
const rentStore = ref<RentTableRecord[]>(MOCK_RENT_TABLES.map(cloneRentTable))
const rentLoaded = ref<RentTableRecord | null>(null)
const rentNotConfigured = ref('')
const rentError = ref('')
const rentWarnings = ref<string[]>([])
const rentMinVolume = ref('')
const rentTiers = ref<RentTierRecord[]>([blankRentTier()])
const rentBusy = ref(false)
/**
 * 深挖二十四轮：仓租内联编辑器归属——编辑内容来自哪张表（方案+库存类型）。
 * 初始 null（尚未查询回填）允许直接建表保存；回填/未配表重置时设定，
 * 保存时与当前选择不一致硬拦截，防旧表内容整表误写到新方案/类型。
 */
const rentEditorOwner = ref<{ planKey: string; inventoryType: RentInventoryType } | null>(null)

/** 十进制字符串归一（防浮点）：'1.500000'≡'1.5'、'0.800000'≡'0.8'；非法原样（trim 后）保留致脏 */
function normalizeDecimal(raw: string): string {
  const text = raw.trim()
  if (!/^[+-]?(\d+(\.\d*)?|\.\d+)$/.test(text)) return text
  const sign = text.startsWith('-') ? '-' : ''
  const [intRaw, fracRaw = ''] = text.replace(/^[+-]/, '').split('.')
  const intPart = intRaw.replace(/^0+(?=\d)/, '') || '0'
  const fracPart = fracRaw.replace(/0+$/, '')
  const isZero = intPart === '0' && fracPart === ''
  return `${isZero ? '' : sign}${intPart}${fracPart ? `.${fracPart}` : ''}`
}

/**
 * 仓租编辑快照归一：最小体积 trim 空→null、十进制归一；档位有序，
 * from/to 缺省→null，月费率空串（trim 后）≡缺月过滤、费率十进制归一。
 * 方案键不入快照（改选择本身不致脏，归属由 rentEditorOwner 单独把关）；
 * rentLoaded/错误区不入快照。
 */
function rentSnapshot() {
  return {
    minBillableVolumeCbm:
      rentMinVolume.value.trim() === '' ? null : normalizeDecimal(rentMinVolume.value),
    tiers: rentTiers.value.map((tier) => ({
      fromAgeDays: tier.fromAgeDays ?? null,
      toAgeDays: tier.toAgeDays ?? null,
      monthlyRates: Object.fromEntries(
        Object.entries(tier.monthlyRates)
          .filter(([, rate]) => String(rate).trim() !== '')
          .map(([month, rate]) => [month, normalizeDecimal(String(rate))]),
      ),
    })),
  }
}
// 基线 = 空白编辑器快照：onMounted 异步回填方案键不假脏
const rentDirtyTracker = createDirtyTracker(rentSnapshot())
useDirtyLeaveGuard(
  () => rentDirtyTracker.isDirty(rentSnapshot()),
  'omp-pricing-rent-dirty-leave-dialog',
)

const rentPlanOptions = computed(() =>
  realMode
    ? realPlans.value.map((p) => ({ key: String(p.id), label: `${p.code} ${p.name}` }))
    : plans.value.map((p) => ({ key: p.id, label: `${p.code} ${p.name}` })),
)

function fillRentEditor(table: RentTableRecord) {
  rentLoaded.value = cloneRentTable(table)
  rentMinVolume.value = table.minBillableVolumeCbm ?? ''
  rentTiers.value = table.tiers.map((t) => ({ ...t, monthlyRates: { ...t.monthlyRates } }))
  rentEditorOwner.value = { planKey: table.planKey, inventoryType: table.inventoryType }
  rentDirtyTracker.markClean(rentSnapshot())
}

/** 未配表重置为空白编辑器：归属记为当前选择（可直接建表保存），基线随之干净 */
function resetRentEditor(owner: { planKey: string; inventoryType: RentInventoryType }) {
  rentLoaded.value = null
  rentMinVolume.value = ''
  rentTiers.value = [blankRentTier()]
  rentEditorOwner.value = owner
  rentDirtyTracker.markClean(rentSnapshot())
}

/**
 * 用户触发查询入口（深挖二十四轮）：脏时先确认丢弃，取消中止且编辑原样保留；
 * rentBusy 在途禁用查询/保存按钮，防双击与查询在途被保存竞态。
 * 保存内部回查走 doQueryRentTable 绕过确认。
 */
async function queryRentTable() {
  const isCurrentQueryRentTable = queryRentTableSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (rentBusy.value) return
  if (!rentPlanKey.value) {
    rentError.value = '请先选择方案'
    return
  }
  rentBusy.value = true
  try {
    if (rentDirtyTracker.isDirty(rentSnapshot())) {
      try {
        await confirmBox('仓租表有未保存修改，查询将丢弃，继续？', '未保存修改', {
          type: 'warning',
          testId: 'omp-pricing-rent-switch-dirty-dialog',
        })
      } catch {
        if (!isCurrentQueryRentTable()) return
        return // 取消：保留未保存编辑，不查询
      }
    }
    if (!isCurrentQueryRentTable()) return
    await doQueryRentTable()
    if (!isCurrentQueryRentTable()) return
  } finally {
    rentBusy.value = false
  }
}

async function doQueryRentTable() {
  rentError.value = ''
  rentWarnings.value = []
  rentNotConfigured.value = ''
  rentLoaded.value = null
  if (!rentPlanKey.value) {
    rentError.value = '请先选择方案'
    return
  }
  // 查询在途编辑被覆盖防护：响应到达时编辑快照已变则丢弃回填、保留编辑
  const startTracker = createDirtyTracker(rentSnapshot())
  const editedDuringQuery = () => startTracker.isDirty(rentSnapshot())
  const owner = { planKey: rentPlanKey.value, inventoryType: rentType.value }
  if (realMode) {
    try {
      const view = await getOmpPlanRentTable(
        getApiClient(),
        Number(rentPlanKey.value),
        rentType.value,
      )
      if (editedDuringQuery()) {
        rentError.value = '查询期间编辑内容已变更，已保留当前编辑，未回填查询结果，请重新查询'
        return
      }
      fillRentEditor(rentTableFromView(view))
    } catch (error) {
      if (error instanceof ApiError && error.code === 'NOT_FOUND') {
        // 未配表 404 明示（不返回空壳）：呈现后端原文，不作失败处理
        rentNotConfigured.value = `${pageErrorText(error)}`
        if (!editedDuringQuery()) resetRentEditor(owner)
      } else {
        // 非 404 查询失败不 markClean、不动编辑器与归属，脏态保留
        const text = pageErrorText(error)
        rentError.value = `仓租表查询失败：${text}`
      }
    }
    return
  }
  const found = findRentTableLocal(rentStore.value, rentPlanKey.value, rentType.value)
  if (!found) {
    rentNotConfigured.value = `[NOT_FOUND] 方案仓租表未配置: planId=${rentPlanKey.value}, inventoryType=${rentType.value}`
    resetRentEditor(owner)
    return
  }
  fillRentEditor(found)
}

async function saveRentTable() {
  if (rentBusy.value) return
  rentBusy.value = true
  try {
    await doSaveRentTable()
  } finally {
    rentBusy.value = false
  }
}

async function doSaveRentTable() {
  rentError.value = ''
  rentWarnings.value = []
  if (!rentPlanKey.value) {
    rentError.value = '请先选择方案'
    return
  }
  // 归属硬拦截（深挖二十四轮）：编辑内容来自其他方案/类型时整表保存即误写，
  // 明示归属并中止，不走确认放行；owner 为 null（未查询直接建表）放行
  const owner = rentEditorOwner.value
  if (owner && (owner.planKey !== rentPlanKey.value || owner.inventoryType !== rentType.value)) {
    rentError.value =
      `仓租表编辑内容属于方案 ${owner.planKey}（${RENT_INVENTORY_TYPE_LABELS[owner.inventoryType]}），` +
      `与当前选择方案 ${rentPlanKey.value}（${RENT_INVENTORY_TYPE_LABELS[rentType.value]}）不一致，` +
      '已拦截保存（防整表误写），请切回原选择或先查询当前选择'
    return
  }
  if (rentTiers.value.length === 0) {
    rentError.value = '仓租表至少配置一档（空档保存回 400）'
    return
  }
  const minVolume = rentMinVolume.value.trim() === '' ? null : rentMinVolume.value.trim()
  try {
    if (realMode) {
      // 基线以 POST 发出时快照为准：POST 在途的新编辑未落库，不得被 markClean/回查冲掉
      const savedSnapshot = rentSnapshot()
      const result = await saveOmpPlanRentTable(getApiClient(), Number(rentPlanKey.value), {
        inventoryType: rentType.value,
        minBillableVolumeCbm: minVolume === null ? null : Number(minVolume),
        tiers: rentTiers.value.map(rentTierToPayload),
      })
      const warnings = result.missingMonthWarnings
      // POST 已成功：回查前先记归属并 markClean，回查失败也不假脏
      rentEditorOwner.value = { planKey: rentPlanKey.value, inventoryType: rentType.value }
      rentDirtyTracker.markClean(savedSnapshot)
      if (rentDirtyTracker.isDirty(rentSnapshot())) {
        rentWarnings.value = warnings
        rentError.value = '保存期间编辑内容已变更，已保留当前编辑，未回填保存结果'
      } else {
        await doQueryRentTable()
        rentWarnings.value = warnings
      }
    } else {
      const { store, result } = saveRentTableLocal(rentStore.value, {
        planKey: rentPlanKey.value,
        inventoryType: rentType.value,
        minBillableVolumeCbm: minVolume,
        tiers: rentTiers.value,
      })
      rentStore.value = store
      rentWarnings.value = result.missingMonthWarnings
      rentLoaded.value = cloneRentTable(result.table)
      rentEditorOwner.value = { planKey: rentPlanKey.value, inventoryType: rentType.value }
      rentDirtyTracker.markClean(rentSnapshot())
    }
    ElMessage.success('仓租表已保存（整表替换）')
  } catch (error) {
    // 保存失败不 markClean，脏态保留待重试
    const text = pageErrorText(error)
    rentError.value = `仓租表保存失败：${text}`
  }
}

function addRentTier() {
  const last = rentTiers.value[rentTiers.value.length - 1]
  rentTiers.value.push({
    fromAgeDays: last?.toAgeDays !== null && last?.toAgeDays !== undefined ? last.toAgeDays + 1 : 1,
    toAgeDays: null,
    monthlyRates: {},
  })
}

function removeRentTier(index: number) {
  rentTiers.value.splice(index, 1)
}

// --- 计费全局设置（前置计费开关 + 名单） ---------------------------------------
const settingsForm = reactive<BillingSettingsRecord>({
  preChargeEnabled: false,
  preChargeCustomerCodes: [],
})
const settingsError = ref('')
/** 深挖二十八轮：计费设置回读成功才允许保存，防空名单绕过防护全量写回 */
const settingsLoaded = ref(false)
const realCustomerIdByCode = ref<Map<string, number>>(new Map())
const settingsCustomerOptions = computed(() =>
  realMode ? [...realCustomerIdByCode.value.keys()] : MOCK_CUSTOMERS.map((c) => c.code),
)

async function loadBillingSettings() {
  const isCurrentLoadBillingSettings = loadBillingSettingsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) {
    Object.assign(settingsForm, {
      preChargeEnabled: MOCK_BILLING_SETTINGS.preChargeEnabled,
      preChargeCustomerCodes: [...MOCK_BILLING_SETTINGS.preChargeCustomerCodes],
    })
    settingsLoaded.value = true
    return
  }
  settingsLoaded.value = false
  try {
    // 深挖十九轮：客户目录失败不再吞成空表——否则保存时名单代码全
    // 映射不到 id 被静默清空并报成功（数据销毁）；失败落设置错误区
    const [dto, customers] = await Promise.all([
      getOmpBillingSettings(getApiClient()),
      listOmpCustomers(getApiClient()),
    ])
    if (!isCurrentLoadBillingSettings()) return
    realCustomerIdByCode.value = new Map(customers.map((c) => [c.code, c.id]))
    Object.assign(settingsForm, billingSettingsFromDto(dto, customerCodeDirectory(customers)))
    settingsLoaded.value = true
  } catch (error) {
    if (!isCurrentLoadBillingSettings()) return
    const text = pageErrorText(error)
    settingsError.value = `计费设置加载失败：${text}`
  }
}

async function saveBillingSettings() {
  if (!settingsLoaded.value) {
    settingsError.value = '计费设置尚未加载成功，保存已禁用（防空名单覆盖前置计费名单）'
    return
  }
  settingsError.value = ''
  try {
    if (realMode) {
      const unmapped = settingsForm.preChargeCustomerCodes.filter(
        (code) => !realCustomerIdByCode.value.has(code),
      )
      if (unmapped.length) {
        settingsError.value = `前置计费名单含目录外客户 ${unmapped.join('、')}，已拦截保存（防静默清空名单）`
        return
      }
      const ids = settingsForm.preChargeCustomerCodes
        .map((code) => realCustomerIdByCode.value.get(code))
        .filter((id): id is number => id !== undefined)
      const dto = await setOmpPreCharge(getApiClient(), {
        preChargeEnabled: settingsForm.preChargeEnabled,
        preChargeCustomerIds: ids,
      })
      const directory = new Map([...realCustomerIdByCode.value].map(([code, id]) => [id, code]))
      Object.assign(settingsForm, billingSettingsFromDto(dto, directory))
    }
    ElMessage.success('计费设置已保存')
  } catch (error) {
    const text = pageErrorText(error)
    settingsError.value = `计费设置保存失败：${text}`
  }
}

onMounted(() => {
  void loadBillingSettings()
  if (realMode) {
    void loadRealFeeItems()
    void loadRealPlans()
    void loadRealFreights()
  } else if (!rentPlanKey.value && plans.value.length) {
    rentPlanKey.value = plans.value[0].id
  }
})
</script>

<template>
  <div>
    <h2 class="page-title">报价设置</h2>
    <el-alert
      v-if="pricingError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      :title="pricingError"
      data-testid="omp-pricing-error"
    />
    <el-tabs v-model="activeTab" data-testid="omp-pricing-tabs">
      <el-tab-pane label="总报价方案" name="plans" data-testid="omp-pricing-tab-plans">
        <el-alert
          v-if="realMode"
          type="info"
          :closable="false"
          style="margin-bottom: 12px"
          title="总报价方案已接通服务端：新建/编辑/审核/废弃与费用项、物流费挂载走服务端（草稿直接审核，无提交审核中间态）。"
          data-testid="omp-pricing-plans-real-note"
        />
        <div class="toolbar">
          <el-radio-group v-model="typeFilter" data-testid="omp-pricing-type-filter">
            <el-radio-button value="全部">全部</el-radio-button>
            <el-radio-button value="应收">应收</el-radio-button>
            <el-radio-button value="应付">应付</el-radio-button>
          </el-radio-group>
          <el-button type="primary" data-testid="omp-pricing-plan-create" @click="openPlanCreate"
            >新建方案</el-button
          >
        </div>
        <el-table :data="filteredPlans" border data-testid="omp-pricing-plans-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="code" label="方案编号" width="130" / empty-text="暂无符合条件的数据">
          <el-table-column prop="name" label="方案名称" min-width="190" / empty-text="暂无符合条件的数据">
          <el-table-column prop="type" label="类型" width="70" / empty-text="暂无符合条件的数据">
          <el-table-column prop="customerCode" label="客户" width="100" / empty-text="暂无符合条件的数据">
          <el-table-column prop="warehouseCode" label="仓库" width="120" / empty-text="暂无符合条件的数据">
          <el-table-column label="有效期" width="200" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.validFrom }} ~ {{ row.validTo }}</template>
          </el-table-column>
          <el-table-column label="状态" width="90" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-tag :type="planEffectiveStatus(row, today) === '已过期' ? 'danger' : 'info'">
                {{ planEffectiveStatus(row, today) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="220" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                :data-testid="`omp-pricing-plan-row-edit-${row.code}`"
                @click="openPlanEdit(row)"
              >
                {{ row.status === '已审核' ? '更新' : '编辑' }}
              </el-button>
              <el-button
                v-if="row.status === '草稿'"
                link
                type="primary"
                :data-testid="`omp-pricing-plan-row-submit-${row.code}`"
                @click="advancePlan(row, '待审核')"
              >
                提交审核
              </el-button>
              <el-button
                v-if="row.status === '待审核'"
                link
                type="primary"
                :data-testid="`omp-pricing-plan-row-audit-${row.code}`"
                @click="advancePlan(row, '已审核')"
              >
                审核
              </el-button>
              <el-button
                v-if="row.status !== '已废弃'"
                link
                type="danger"
                :data-testid="`omp-pricing-plan-row-discard-${row.code}`"
                @click="discardPlan(row)"
              >
                废弃
              </el-button>
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          方案无删除/停用，只有更新/废弃；同客户 × 同仓 × 同时段只允许一份应收方案（规格 §7.1）。
          已过期方案显示「已过期」，不与计费状态分裂。
        </p>
      </el-tab-pane>

      <el-tab-pane label="操作费（计费项）" name="fees" data-testid="omp-pricing-tab-fees">
        <div class="toolbar">
          <el-button type="primary" data-testid="omp-pricing-fee-create" @click="openFeeCreate"
            >新建费用项</el-button
          >
        </div>
        <el-alert
          v-if="feeLoadError"
          type="error"
          :closable="false"
          :title="feeLoadError"
          data-testid="omp-pricing-fee-load-error"
          class="load-error"
        />
        <el-table :data="feeItems" border data-testid="omp-pricing-fees-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="name" label="费用项名称" min-width="210" / empty-text="暂无符合条件的数据">
          <el-table-column prop="category" label="分类" width="110" / empty-text="暂无符合条件的数据">
          <el-table-column prop="billingVariable" label="计费变量" width="130" / empty-text="暂无符合条件的数据">
          <el-table-column label="计费动作标识" width="140" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.dispositionAction ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="规则/分档" min-width="260" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ feeRulesText(row) }}</template>
          </el-table-column>
          <el-table-column label="适用渠道" min-width="180" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ feeScopeText(row) }}</template>
          </el-table-column>
          <el-table-column label="启用" width="80" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-switch
                v-model="row.enabled"
                :disabled="realMode"
                :data-testid="`omp-pricing-fee-row-enabled-${row.id}`"
              />
            </template>
          </el-table-column>
          <el-table-column label="操作" width="90" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                :data-testid="`omp-pricing-fee-row-edit-${row.id}`"
                @click="openFeeEdit(row)"
                >编辑</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <p v-if="realMode" class="note" data-testid="omp-pricing-fee-enabled-real-note">
          费用项启停无服务端端点，real 模式开关已禁用，当前状态以服务端回读为准。
        </p>
        <p class="note">
          增值服务费项不绑方案、全方案默认适用，在费用单「手动调整」时勾选计费（规格 §7.2）。
        </p>
      </el-tab-pane>

      <el-tab-pane label="物流费" name="freight" data-testid="omp-pricing-tab-freight">
        <el-alert
          v-if="realMode"
          type="info"
          :closable="false"
          style="margin-bottom: 12px"
          title="物流费已接通服务端：编辑配置/一键同步/计费重管线保存走服务端，同步状态以服务端判定为准。"
          data-testid="omp-pricing-freight-real-note"
        />
        <el-table :data="freights" border data-testid="omp-pricing-freight-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="name" label="物流费名称" min-width="220" / empty-text="暂无符合条件的数据">
          <el-table-column label="渠道" min-width="170" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ channelName(row.channelCode) }}</template>
          </el-table-column>
          <el-table-column prop="method" label="计费方式" width="90" / empty-text="暂无符合条件的数据">
          <el-table-column label="单位/除数" width="110" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.unit }} / {{ row.divisor }}</template>
          </el-table-column>
          <el-table-column label="模板同步状态" width="150" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-tag :type="syncStatusOf(row) === '已同步' ? 'success' : 'warning'">
                {{ syncStatusOf(row) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="170" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                :data-testid="`omp-pricing-freight-row-edit-${row.id}`"
                @click="openFreightEdit(row)"
              >
                编辑配置
              </el-button>
              <el-button
                v-if="syncStatusOf(row) !== '已同步'"
                link
                type="primary"
                :data-testid="`omp-pricing-freight-row-sync-${row.id}`"
                @click="syncFreight(row)"
              >
                一键同步
              </el-button>
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          物流费是模板的快照：模板改价不自动传播，须在此一键同步（规格 §7.4，防价格事故）。
          计费重管线参数（触发模式/进位步长/最低计费重）留在物流费级，同仓不同渠道可不同（规格
          §7.4）。
        </p>
      </el-tab-pane>

      <el-tab-pane label="仓租表" name="rent" data-testid="omp-pricing-tab-rent">
        <div class="toolbar">
          <el-select
            v-model="rentPlanKey"
            placeholder="选择方案"
            class="rent-plan-select"
            data-testid="omp-pricing-rent-plan-select"
          >
            <el-option
              v-for="option in rentPlanOptions"
              :key="option.key"
              :label="option.label"
              :value="option.key"
            />
          </el-select>
          <el-select
            v-model="rentType"
            class="rent-type-select"
            data-testid="omp-pricing-rent-type-select"
          >
            <el-option
              v-for="(label, type) in RENT_INVENTORY_TYPE_LABELS"
              :key="type"
              :label="label"
              :value="type"
            />
          </el-select>
          <el-button
            data-testid="omp-pricing-rent-query"
            :disabled="rentBusy"
            @click="queryRentTable"
            >查询</el-button
          >
          <el-button
            type="primary"
            data-testid="omp-pricing-rent-save"
            :disabled="rentBusy"
            @click="saveRentTable"
            >保存仓租表（整表替换）</el-button
          >
        </div>
        <el-alert
          v-if="rentError"
          :title="rentError"
          type="error"
          show-icon
          class="load-error"
          data-testid="omp-pricing-rent-error"
          @close="rentError = ''"
        />
        <el-alert
          v-if="rentNotConfigured"
          :title="rentNotConfigured"
          type="warning"
          show-icon
          class="load-error fs-early-warning"
          data-testid="omp-pricing-rent-not-configured"
          @close="rentNotConfigured = ''"
        />
        <div v-if="rentWarnings.length" data-testid="omp-pricing-rent-warnings">
          <el-alert
            v-for="warning in rentWarnings"
            :key="warning"
            :title="warning"
            type="warning"
            show-icon
            class="load-error"
          />
        </div>
        <el-table
          v-if="rentLoaded"
          :data="rentLoaded.tiers"
          border
          data-testid="omp-pricing-rent-table" empty-text="暂无符合条件的数据">
          <el-table-column label="库龄档（天）" width="130" empty-text="暂无符合条件的数据">
            <template #default="{ row }"
              >{{ row.fromAgeDays }} ~ {{ row.toAgeDays ?? '∞' }}</template
            >
          </el-table-column>
          <el-table-column v-for="month in 12" :key="month" :label="`${month}月`" width="76" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <span v-if="row.monthlyRates[month] !== undefined">{{
                row.monthlyRates[month]
              }}</span>
              <span v-else class="missing-rate">缺</span>
            </template>
          </el-table-column>
        </el-table>
        <p v-if="rentLoaded" class="note">
          最小计费体积：{{ rentLoaded.minBillableVolumeCbm ?? '不设' }} CBM；费率单位 /CBM/天，
          缺月在计费时按 0 计并在费用单标注原因（禁止静默 0）。
        </p>
        <h4 class="section-title">编辑（保存即整表替换）</h4>
        <el-form inline>
          <el-form-item label="最小计费体积 CBM">
            <el-input
              v-model="rentMinVolume"
              placeholder="不设留空"
              class="rent-min-volume"
              data-testid="omp-pricing-rent-min-volume-input"
            />
          </el-form-item>
          <el-form-item>
            <el-button data-testid="omp-pricing-rent-tier-add" @click="addRentTier"
              >新增一档</el-button
            >
          </el-form-item>
        </el-form>
        <div v-for="(tier, index) in rentTiers" :key="index" class="rent-tier-editor">
          <el-form inline>
            <el-form-item label="库龄起">
              <el-input-number
                v-model="tier.fromAgeDays"
                :min="0"
                :data-testid="`omp-pricing-rent-tier-from-${index}`"
              />
            </el-form-item>
            <el-form-item label="库龄止">
              <el-input-number
                :model-value="tier.toAgeDays ?? undefined"
                :min="0"
                clearable
                placeholder="无上限"
                :data-testid="`omp-pricing-rent-tier-to-${index}`"
                @update:model-value="(v: number | undefined) => (tier.toAgeDays = v ?? null)"
              />
            </el-form-item>
            <el-form-item>
              <el-button
                link
                type="danger"
                :data-testid="`omp-pricing-rent-tier-remove-${index}`"
                @click="removeRentTier(index)"
                >删除本档</el-button
              >
            </el-form-item>
          </el-form>
          <el-form inline>
            <el-form-item v-for="month in 12" :key="month" :label="`${month}月`">
              <el-input
                v-model="tier.monthlyRates[month]"
                placeholder="缺月"
                class="rent-month-input"
                :data-testid="`omp-pricing-rent-tier-month-${index}-${month}`"
              />
            </el-form-item>
          </el-form>
        </div>
        <p class="note">
          月费率留空 = 缺月：保存不拦截，但保存结果逐条报警明示；查询未配表回 404 明示、不返回空壳。
        </p>
      </el-tab-pane>

      <el-tab-pane label="计费设置" name="settings" data-testid="omp-pricing-tab-settings">
        <el-alert
          v-if="settingsError"
          :title="settingsError"
          type="error"
          show-icon
          class="load-error"
          data-testid="omp-pricing-settings-error"
          @close="settingsError = ''"
        />
        <el-form label-width="130px" class="settings-form">
          <el-form-item label="前置计费开关">
            <el-switch
              v-model="settingsForm.preChargeEnabled"
              data-testid="omp-pricing-settings-precharge-switch"
            />
            <span class="hint"
              >开启后命中的 FBA 退货入库/出库/换标单在提交时按报价方案预扣，完结时实扣轧差（执行属
              WP-09，本面只维护开关与名单）</span
            >
          </el-form-item>
          <el-form-item label="指定客户名单">
            <el-select
              v-model="settingsForm.preChargeCustomerCodes"
              multiple
              clearable
              placeholder="空 = 全客户"
              class="settings-customers"
              data-testid="omp-pricing-settings-customers-select"
            >
              <el-option
                v-for="code in settingsCustomerOptions"
                :key="code"
                :label="code"
                :value="code"
              />
            </el-select>
            <span class="hint">名单为空 = 开关开启时对全客户生效</span>
          </el-form-item>
          <el-form-item>
            <el-button
              type="primary"
              :disabled="!settingsLoaded"
              data-testid="omp-pricing-settings-save"
              @click="saveBillingSettings"
              >保存计费设置</el-button
            >
          </el-form-item>
        </el-form>
      </el-tab-pane>
    </el-tabs>

    <!-- 物流费计费重管线配置 -->
    <el-dialog
      v-model="freightDialog"
      title="物流费配置 · 计费重管线"
      width="620px"
      data-testid="omp-pricing-freight-dialog"
      :before-close="freightBeforeClose"
      @closed="onFreightClosed"
    >
      <el-form label-width="100px">
        <el-form-item label="物流费">
          <span>
            {{ freightTarget?.name }}（{{ freightTarget?.unit }} / 除数
            {{ freightTarget?.divisor }}）
          </span>
        </el-form-item>
        <BillingWeightPipelineForm
          v-if="freightTarget"
          v-model="freightPipelineForm"
          :unit="freightTarget.unit"
          testid-prefix="omp-pricing-freight-pipeline"
        />
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-pricing-freight-dialog-cancel"
          @click="requestCloseFreight(() => (freightDialog = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          :disabled="freightSaving"
          data-testid="omp-pricing-freight-dialog-confirm"
          :loading="freightSaving"
          @click="saveFreightPipeline"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <!-- 费用项编辑 -->
    <el-dialog
      v-model="feeDialog"
      :before-close="feeBeforeClose"
      data-testid="omp-pricing-fee-dialog"
      :title="editingFeeId === null ? '新建费用项' : '编辑费用项'"
      width="640px"
    >
      <el-alert
        v-if="realMode"
        type="warning"
        :closable="false"
        title="real 模式口径（契约 OMP v1.0.18）：表单按服务端 FeeItemView 回读的标量/规则/条件/分档逐字段呈现（顺序即回读序）；保存时以表单全部规则整体替换该费用项的规则集（后端整体替换口径）。"
        data-testid="omp-pricing-fee-real-rules-note"
        class="dialog-note"
      />
      <el-form :model="feeForm" label-width="100px">
        <el-form-item label="名称">
          <el-input v-model="feeForm.name" data-testid="omp-pricing-fee-name-input" />
        </el-form-item>
        <el-form-item label="分类">
          <el-select v-model="feeForm.category" data-testid="omp-pricing-fee-category-select">
            <el-option label="入库操作费" value="入库操作费" />
            <el-option label="出库操作费" value="出库操作费" />
            <el-option label="退件操作费" value="退件操作费" />
            <el-option label="增值服务" value="增值服务" />
          </el-select>
        </el-form-item>
        <el-form-item label="计费变量">
          <el-select
            v-model="feeForm.billingVariable"
            data-testid="omp-pricing-fee-billing-variable-select"
            @change="onFeeBillingVariableChange"
          >
            <el-option label="件数" value="件数" />
            <el-option label="票数" value="票数" />
            <el-option label="票总重" value="票总重" />
            <el-option label="单SKU重量" value="单SKU重量" />
            <el-option label="按处置状态件数（DISPOSITION_QTY）" value="DISPOSITION_QTY" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="feeForm.billingVariable === 'DISPOSITION_QTY'" label="计费动作标识">
          <el-input
            v-model="feeForm.dispositionAction"
            data-testid="omp-pricing-fee-disposition-action-input"
            placeholder="必填，如 DISPOSED_QTY / REPAIR_QTY（与处置状态 billingAction 对应）"
          />
        </el-form-item>
        <el-form-item label="定价模式">
          <el-select
            v-model="feeForm.pricingMode"
            data-testid="omp-pricing-fee-pricing-mode-select"
            @change="refreshFeeWarnings"
          >
            <el-option label="按计费量计价（PER_UNIT）" value="PER_UNIT" />
            <el-option label="每票固定额（FLAT_PER_TICKET）" value="FLAT_PER_TICKET" />
          </el-select>
        </el-form-item>
        <el-form-item label="重量口径">
          <el-select
            v-model="feeForm.weightUnit"
            style="width: 110px"
            data-testid="omp-pricing-fee-weight-unit-select"
          >
            <el-option label="kg" value="kg" />
            <el-option label="lb" value="lb" />
          </el-select>
          <el-select
            v-model="feeForm.weightBasis"
            style="width: 190px; margin-left: 8px"
            data-testid="omp-pricing-fee-weight-basis-select"
          >
            <el-option label="实重" value="实重" />
            <el-option label="实重与体积重取大" value="实重与体积重取大" />
          </el-select>
        </el-form-item>
        <el-form-item label="免计数量">
          <el-input-number
            v-model="feeForm.freeQty"
            data-testid="omp-pricing-fee-free-qty-input"
            placeholder="0 = 不减免"
          />
          <span class="hint"
            >计费量先扣减免量再计价（仅按量计价 PER_UNIT 生效，扣后 ≤ 0 不计费）；不可空，清空按 0
            保存</span
          >
        </el-form-item>
        <el-form-item label="体积重除数">
          <el-input-number
            v-model="feeForm.dimDivisor"
            data-testid="omp-pricing-fee-dim-divisor-input"
            placeholder="留空 = 后端默认 5000"
          />
          <span class="hint"
            >体积重 = 总体积（cm³）÷ 除数（kg 口径）；仅计费变量 = 票总重且重量口径 =
            实重与体积重取大时生效</span
          >
        </el-form-item>
        <el-form-item label="单箱上限">
          <el-input-number
            v-model="feeForm.boxWeightLimitLb"
            data-testid="omp-pricing-fee-box-weight-limit-input"
            placeholder="留空 = 未设置"
          />
          <span class="hint"
            >单位 lb（含等于）；计费变量 = 合格箱数（ELIGIBLE_BOX_QTY）时必填，统计单箱重量 ≤
            上限的箱数</span
          >
        </el-form-item>
        <el-form-item label="最低收费">
          <el-input-number
            v-model="feeForm.minCharge"
            data-testid="omp-pricing-fee-min-charge-input"
            placeholder="留空 = 不设下限"
          />
          <span class="hint">命中金额 &gt; 0 且低于下限时按下限收取；留空 = 不设下限</span>
        </el-form-item>
        <el-form-item label="最高收费">
          <el-input-number
            v-model="feeForm.maxCharge"
            data-testid="omp-pricing-fee-max-charge-input"
            placeholder="留空 = 不设上限"
          />
          <span class="hint">命中金额高于上限时按上限封顶；留空 = 不设上限</span>
        </el-form-item>
        <el-form-item label="规则/分档">
          <div v-for="(rule, r) in feeForm.rules" :key="r" class="fee-rule-block">
            <div class="fee-rule-head">
              <span>规则 {{ r + 1 }}（条件 AND 衔接，至多 3 个；保存时整体替换）</span>
              <el-button
                link
                type="danger"
                :data-testid="`omp-pricing-fee-rule-delete-${r}`"
                @click="deleteFeeRule(r)"
                >删规则</el-button
              >
            </div>
            <div v-for="(condition, c) in rule.conditions" :key="c" class="tier-row">
              <el-select
                v-model="condition.field"
                :data-testid="`omp-pricing-fee-rule-${r}-condition-field-${c}`"
                style="width: 210px"
                @change="syncFeeDerived"
              >
                <el-option
                  v-for="(meta, key) in FEE_CONDITION_FIELD_REGISTRY"
                  :key="key"
                  :label="`${meta.label}（${key}）${meta.enterable ? '' : '·无录入字段'}`"
                  :value="key"
                />
              </el-select>
              <el-select
                v-model="condition.operator"
                :data-testid="`omp-pricing-fee-rule-${r}-condition-operator-${c}`"
                style="width: 110px"
                @change="syncFeeDerived"
              >
                <el-option
                  v-for="(label, key) in FEE_CONDITION_OPERATOR_LABELS"
                  :key="key"
                  :label="`${label}（${key}）`"
                  :value="key"
                />
              </el-select>
              <el-input
                v-model="condition.value"
                placeholder="条件值（原文）"
                :data-testid="`omp-pricing-fee-rule-${r}-condition-value-${c}`"
                style="width: 170px"
                @change="syncFeeDerived"
              />
              <el-button
                link
                type="danger"
                :data-testid="`omp-pricing-fee-rule-${r}-condition-delete-${c}`"
                @click="deleteFeeCondition(rule, c)"
                >删</el-button
              >
            </div>
            <el-button
              link
              type="primary"
              :disabled="rule.conditions.length >= 3"
              :data-testid="`omp-pricing-fee-rule-${r}-condition-add`"
              @click="addFeeCondition(rule)"
            >
              加条件
            </el-button>
            <div v-for="(band, t) in rule.tiers" :key="t" class="tier-row">
              <span>[</span>
              <el-input-number
                v-model="band.rangeFrom"
                placeholder="不限"
                :data-testid="`omp-pricing-fee-rule-${r}-tier-from-${t}`"
              />
              <span>,</span>
              <el-input-number
                v-model="band.rangeTo"
                placeholder="不限"
                :data-testid="`omp-pricing-fee-rule-${r}-tier-to-${t}`"
              />
              <span>] {{ feeForm.weightUnit }}：</span>
              <el-input-number
                v-model="band.unitPrice"
                :min="0"
                :step="0.05"
                :data-testid="`omp-pricing-fee-rule-${r}-tier-price-${t}`"
                @change="syncFeeDerived"
              />
              <el-button
                link
                type="danger"
                :data-testid="`omp-pricing-fee-rule-${r}-tier-delete-${t}`"
                @click="deleteFeeTier(rule, t)"
                >删</el-button
              >
            </div>
            <el-button
              link
              type="primary"
              :data-testid="`omp-pricing-fee-rule-${r}-tier-add`"
              @click="addFeeTier(rule)"
            >
              加一档
            </el-button>
          </div>
          <el-button link type="primary" data-testid="omp-pricing-fee-rule-add" @click="addFeeRule">
            加一行规则
          </el-button>
        </el-form-item>
        <el-form-item label="适用渠道">
          <el-checkbox
            v-model="feeAllChannels"
            data-testid="omp-pricing-fee-all-channels-checkbox"
            @change="refreshFeeWarnings"
            >全部渠道</el-checkbox
          >
          <el-select
            v-model="feeChannelList"
            data-testid="omp-pricing-fee-channels-select"
            multiple
            :disabled="feeAllChannels"
            placeholder="选择适用渠道（必填）"
            style="width: 100%"
            @change="refreshFeeWarnings"
          >
            <el-option
              v-for="c in realMode ? realChannelOptions : MOCK_CHANNELS"
              :key="c.code"
              :label="c.name"
              :value="c.code"
            />
          </el-select>
          <span v-if="realMode" class="note" data-testid="omp-pricing-fee-channels-real-note">
            适用渠道选项来自服务端渠道目录；全部渠道为显式口径，空选不等于全部。
          </span>
        </el-form-item>
      </el-form>
      <el-alert
        v-for="(w, i) in feeWarnings"
        :key="i"
        type="warning"
        :closable="false"
        :title="w"
        class="warn"
      />
      <template #footer>
        <el-button
          data-testid="omp-pricing-fee-dialog-cancel"
          @click="requestCloseFee(() => (feeDialog = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-pricing-fee-dialog-confirm"
          :loading="feeSaving"
          :disabled="feeSaving"
          @click="saveFeeItem"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <!-- 方案编辑 -->
    <el-dialog
      v-model="planDialog"
      :before-close="planBeforeClose"
      data-testid="omp-pricing-plan-dialog"
      :title="editingPlanId === null ? '新建报价方案' : '编辑报价方案'"
      width="680px"
    >
      <el-form :model="planForm" label-width="100px">
        <el-form-item label="方案编号">
          <el-input
            v-model="planForm.code"
            :disabled="editingPlanId !== null"
            data-testid="omp-pricing-plan-code-input"
          />
        </el-form-item>
        <el-form-item label="方案名称">
          <el-input v-model="planForm.name" data-testid="omp-pricing-plan-name-input" />
        </el-form-item>
        <el-form-item label="类型">
          <el-radio-group v-model="planForm.type" data-testid="omp-pricing-plan-type-radio">
            <el-radio value="应收">应收</el-radio>
            <el-radio value="应付">应付</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="客户">
          <el-select
            v-model="planForm.customerCode"
            placeholder="只列无重叠生效应收方案的客户"
            data-testid="omp-pricing-plan-customer-select"
          >
            <el-option v-for="code in eligibleCustomers" :key="code" :label="code" :value="code" />
          </el-select>
        </el-form-item>
        <el-form-item label="仓库">
          <el-select
            v-model="planForm.warehouseCode"
            data-testid="omp-pricing-plan-warehouse-select"
          >
            <el-option
              v-for="w in realMode ? realWarehouseOptions : MOCK_WAREHOUSE_RECORDS"
              :key="w.code"
              :label="`${w.name}（${w.code}）`"
              :value="w.code"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="有效期">
          <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
          <div data-testid="omp-pricing-plan-valid-from-picker">
            <el-date-picker
              v-model="planForm.validFrom"
              type="date"
              value-format="YYYY-MM-DD"
              placeholder="起"
            />
          </div>
          <span class="sep">~</span>
          <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
          <div data-testid="omp-pricing-plan-valid-to-picker">
            <el-date-picker
              v-model="planForm.validTo"
              type="date"
              value-format="YYYY-MM-DD"
              placeholder="止"
            />
          </div>
        </el-form-item>
        <el-form-item label="费用项">
          <el-select
            v-model="planForm.feeItemIds"
            multiple
            style="width: 100%"
            data-testid="omp-pricing-plan-fee-items-select"
          >
            <el-option v-for="i in feeItems" :key="i.id" :label="i.name" :value="i.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="物流费">
          <el-select
            v-model="planForm.freightIds"
            multiple
            style="width: 100%"
            data-testid="omp-pricing-plan-freights-select"
          >
            <el-option v-for="f in freights" :key="f.id" :label="f.name" :value="f.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="方案级燃油">
          <el-input-number
            v-model="planForm.fuelPercent"
            :min="0"
            :step="1"
            placeholder="不设"
            data-testid="omp-pricing-plan-fuel-input"
          />
          <span class="muted">%（与附加费式燃油二选一）</span>
        </el-form-item>
        <el-form-item label="方案调整">
          <div v-for="fid in planForm.feeItemIds" :key="fid" class="adj-row">
            <span class="adj-name">{{ feeItems.find((i) => i.id === fid)?.name }}</span>
            <el-select
              v-model="adjustmentFor(fid).type"
              style="width: 90px"
              :data-testid="`omp-pricing-plan-adjustment-type-${fid}`"
            >
              <el-option label="加" value="加" />
              <el-option label="减" value="减" />
              <el-option label="乘" value="乘" />
            </el-select>
            <el-input-number
              v-model="adjustmentFor(fid).value"
              :step="0.1"
              style="width: 130px"
              :data-testid="`omp-pricing-plan-adjustment-value-${fid}`"
            />
            <span class="adj-note">
              {{ adjustmentExplanation(adjustmentFor(fid), feeBasePrice(fid)) }}
            </span>
          </div>
          <p class="muted">
            调整只有加/减/乘三型、按件字面执行；「乘」填百分比数值（如 1.20 = 1.20%）。
          </p>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-pricing-plan-dialog-cancel"
          @click="requestClosePlan(() => (planDialog = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          :disabled="planSaving"
          data-testid="omp-pricing-plan-dialog-confirm"
          :loading="planSaving"
          @click="savePlan"
          >保存</el-button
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
.toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
}
.muted {
  color: var(--fs-text-secondary);
  font-size: 13px;
}
.warn {
  margin-bottom: 8px;
}
.tier-row {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 6px;
}
.fee-rule-block {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
  padding: 8px 10px;
  margin-bottom: 10px;
}
.fee-rule-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  color: var(--fs-text-secondary);
  margin-bottom: 6px;
}
.section-title {
  font-size: 14px;
  margin: 16px 0 8px;
}
.dialog-note {
  margin-bottom: 12px;
}
.load-error {
  margin-bottom: 12px;
}
.hint {
  color: var(--fs-text-secondary);
  font-size: 12px;
  margin-left: 8px;
}
.rent-plan-select {
  width: 320px;
}
.rent-type-select {
  width: 140px;
}
.rent-min-volume {
  width: 140px;
}
.rent-month-input {
  width: 76px;
}
.rent-tier-editor {
  border: 1px solid var(--fs-divider);
  padding: 10px 12px 2px;
  margin-bottom: 10px;
}
.missing-rate {
  color: var(--fs-exception);
}
.settings-form {
  max-width: 860px;
}
.settings-customers {
  width: 420px;
}
.adj-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
  flex-wrap: wrap;
}
.adj-name {
  min-width: 150px;
}
.adj-note {
  color: var(--fs-early-warning-text);
  font-size: 13px;
}
.sep {
  margin: 0 6px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
