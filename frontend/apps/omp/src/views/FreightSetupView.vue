<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  formatMoney,
  MOCK_FREIGHT_TEMPLATES,
  MOCK_FUEL_RULES,
  MOCK_SURCHARGES,
  MOCK_ZONE_SCHEMES,
  parseBandImport,
  parseBandXlsx,
  readAnnouncementAttachmentFileBytes,
  parseZoneListImport,
  getApiClient,
  isRealApiMode,
  fuelSegmentsFromRows,
  getOmpFreightTemplateBands,
  getOmpSurcharge,
  listOmpFreightSurcharges,
  listOmpFreightTemplates,
  listOmpFreights,
  listOmpFuelRateRows,
  listOmpFuelRateTables,
  listOmpZoneSchemeRows,
  listOmpZoneSchemes,
  surchargeFormFromDto,
  surchargePayloadFromForm,
  templateBandsFromDto,
  updateOmpSurcharge,
  zoneRowFromDto,
  appendOmpFuelRateRow,
  bandImportPayloadFromRows,
  createOmpFuelRateTable,
  importOmpTemplateBands,
  saveOmpFreightTemplate,
  saveOmpZoneScheme,
  volumetricModeFromDto,
  volumetricModeToDto,
  pageErrorText,
  createDirtyTracker,
  validateZoneScheme,
  zoneRowMatchType,
  type BillingWeightParams,
  type FreightTemplate,
  type FuelRule,
  type SurchargeDef,
  type ZoneMatchType,
  type ZoneRow,
  type OmpFreightDto,
  type OmpSurchargeForm,
  type ZoneScheme,
} from '@fleex/shared'
import { useDirtyDialogClose, useDirtyFormDialog, useDirtyLeaveGuard } from '@fleex/ui-shell'
import BillingWeightPipelineForm from '../components/BillingWeightPipelineForm.vue'
import { useMenuGate } from '../menu-gate'

/** 高危按钮门扩围（B16④）：分区行删除无分区规则节点不呈现 */
const canHighRisk = useMenuGate('omp.freight-setup.zones')

const props = defineProps<{ tab?: 'fuel' | 'zones' | 'surcharges' | 'templates' }>()

/**
 * 契约缺口三面 + 剩余契约面前端接线（backend §135/§136）：real
 * 三页签列表回读——燃油表（含费率段回读）/分区方案（行走
 * /{id}/rows 子面）/运费模板（含段表回读）；附加费按物流费回读，
 * 编辑走按 id 回读 + 原地更新（全字段保留、子行全量替换）。
 * mock 本地同语义。
 */
const realMode = isRealApiMode()
const realFreights = ref<OmpFreightDto[]>([])
const realFreightId = ref<number | undefined>(undefined)
const realError = ref('')
/** 深挖三十四轮：real 模板/分区/燃油表保存所需本体字段（页面记录未携带部分） */
const realTemplateMeta = ref(
  new Map<string, { method: string; zoneSchemeId: number | null; weightCarry: boolean }>(),
)
const realSchemeCountry = ref(new Map<string, string>())
const realFuelSource = ref(new Map<string, string>())
const freightEditBusy = ref(false)

/** 深挖三十轮：附加费加载返回错误文案（调用方决定落页级/分面汇总，不再互相清错） */
async function loadRealSurcharges(): Promise<string> {
  if (realFreightId.value === undefined) {
    surcharges.value = []
    return ''
  }
  try {
    const rows = await listOmpFreightSurcharges(getApiClient(), realFreightId.value)
    surcharges.value = rows.map((r) => ({
      id: String(r.surcharge.id),
      name: r.surcharge.name,
      category: r.surcharge.category as SurchargeDef['category'],
      calcType: (r.surcharge.calcType === 'FIXED'
        ? '固定金额'
        : r.surcharge.calcType) as SurchargeDef['calcType'],
      amount: r.surcharge.amount === null ? undefined : Number(r.surcharge.amount),
      percent: r.surcharge.ratePct === null ? undefined : Number(r.surcharge.ratePct),
      condition: '全部',
      dateWindows: r.windows.map((w) => ({ from: w.fromDate ?? '', to: w.toDate ?? '' })),
      minBillingWeight:
        r.surcharge.minBillingWeight === null ? null : Number(r.surcharge.minBillingWeight),
    }))
    return ''
  } catch (error) {
    return `附加费加载失败：${pageErrorText(error)}`
  }
}

async function onRealFreightChange() {
  realError.value = await loadRealSurcharges()
}

onMounted(async () => {
  if (!realMode) return
  fuelRules.value = []
  schemes.value = []
  selectedSchemeId.value = ''
  templates.value = []
  selectedTemplateId.value = ''
  surcharges.value = []
  const client = getApiClient()
  // 深挖三十轮：三面（燃油/分区/模板）+ 附加费面独立加载（allSettled 分面落数据），
  // 一面失败只明示该面，不再 Promise.all 拖死其余面；面内子行亦逐项 allSettled。
  const errors: string[] = []
  const loadFuel = async () => {
    const tables = await listOmpFuelRateTables(client)
    const settled = await Promise.allSettled(
      tables.map(async (t) => ({
        id: String(t.id),
        name: t.name,
        source: '外挂费率' as const,
        base: '仅运费' as const,
        segments: fuelSegmentsFromRows(await listOmpFuelRateRows(client, t.id)),
      })),
    )
    fuelRules.value = settled.flatMap((r) => (r.status === 'fulfilled' ? [r.value] : []))
    realFuelSource.value = new Map(tables.map((t) => [String(t.id), t.sourceCode ?? '']))
    const failed = settled.find((r) => r.status === 'rejected')
    if (failed?.status === 'rejected')
      errors.push(`燃油费率段加载失败：${pageErrorText(failed.reason)}`)
  }
  const loadZones = async () => {
    const zoneSchemes = await listOmpZoneSchemes(client)
    const settled = await Promise.allSettled(
      zoneSchemes.map(async (scheme) => ({
        id: String(scheme.id),
        name: scheme.name,
        rows: (await listOmpZoneSchemeRows(client, scheme.id)).map((r) =>
          zoneRowFromDto(r, scheme.country ?? ''),
        ),
      })),
    )
    schemes.value = settled.flatMap((r) => (r.status === 'fulfilled' ? [r.value] : []))
    realSchemeCountry.value = new Map(zoneSchemes.map((z) => [String(z.id), z.country ?? '']))
    selectedSchemeId.value = schemes.value[0]?.id ?? ''
    const failed = settled.find((r) => r.status === 'rejected')
    if (failed?.status === 'rejected')
      errors.push(`分区行加载失败：${pageErrorText(failed.reason)}`)
  }
  const loadTemplates = async () => {
    const freightTemplates = await listOmpFreightTemplates(client)
    const settled = await Promise.allSettled(
      freightTemplates.map(async (t) => ({
        id: String(t.id),
        name: t.name,
        unit: t.unitSystem === 'LB' ? ('lb' as const) : ('kg' as const),
        divisor: t.divisor,
        bands: templateBandsFromDto(await getOmpFreightTemplateBands(client, t.id)),
        updatedAt: '',
        volumetricTriggerMode: volumetricModeFromDto(t.volumetricTriggerMode),
        volumetricVolumeThreshold:
          t.volumetricVolumeThreshold == null ? null : Number(t.volumetricVolumeThreshold),
        volumetricMultipleThreshold:
          t.volumetricMultipleThreshold == null ? null : Number(t.volumetricMultipleThreshold),
        volumetricActualThreshold:
          t.volumetricActualThreshold == null ? null : Number(t.volumetricActualThreshold),
        carryStep: t.carryStep == null ? null : Number(t.carryStep),
        minBillingWeight: t.minBillingWeight == null ? null : Number(t.minBillingWeight),
      })),
    )
    templates.value = settled.flatMap((r) => (r.status === 'fulfilled' ? [r.value] : []))
    realTemplateMeta.value = new Map(
      freightTemplates.map((t) => [
        String(t.id),
        { method: t.method, zoneSchemeId: t.zoneSchemeId, weightCarry: t.weightCarry ?? false },
      ]),
    )
    selectedTemplateId.value = templates.value[0]?.id ?? ''
    const failed = settled.find((r) => r.status === 'rejected')
    if (failed?.status === 'rejected')
      errors.push(`模板段表加载失败：${pageErrorText(failed.reason)}`)
  }
  const loadFreights = async () => {
    realFreights.value = await listOmpFreights(client)
    realFreightId.value = realFreights.value[0]?.id
    const surchargeError = await loadRealSurcharges()
    if (surchargeError) errors.push(surchargeError)
  }
  const faces: Array<[string, () => Promise<void>]> = [
    ['燃油表', loadFuel],
    ['分区方案', loadZones],
    ['运费模板', loadTemplates],
    ['物流费/附加费', loadFreights],
  ]
  const settled = await Promise.allSettled(faces.map(([, load]) => load()))
  settled.forEach((result, i) => {
    if (result.status === 'rejected')
      errors.push(`${faces[i]![0]}加载失败：${pageErrorText(result.reason)}`)
  })
  realError.value = errors.join('；')
})
const activeTab = ref(props.tab ?? 'fuel')
watch(
  () => props.tab,
  (tab) => {
    if (tab) activeTab.value = tab
  },
)

// --- 燃油规则 -----------------------------------------------------------------
const fuelRules = ref<FuelRule[]>(
  MOCK_FUEL_RULES.map((r) => ({ ...r, segments: r.segments.map((s) => ({ ...s })) })),
)

const fuelSegmentsText = (rule: FuelRule) =>
  rule.segments.map((s) => `${s.from} ~ ${s.to}：${s.rate}%`).join('；')

// --- 分区方案（行编辑器：三方式 区间/前缀/清单，规格 §7.4 P0005） -------------------
const schemes = ref<ZoneScheme[]>(
  MOCK_ZONE_SCHEMES.map((s) => ({
    ...s,
    rows: s.rows.map((r) => ({ ...r, listValues: r.listValues ? [...r.listValues] : undefined })),
  })),
)
const selectedSchemeId = ref(schemes.value[0]?.id ?? '')
const selectedScheme = computed(() => schemes.value.find((s) => s.id === selectedSchemeId.value))
const schemeWarnings = computed(() =>
  selectedScheme.value ? validateZoneScheme(selectedScheme.value) : [],
)
const rowMatchType = (row: ZoneRow) => zoneRowMatchType(row)

function setRowMatchType(row: ZoneRow, kind: ZoneMatchType) {
  row.matchType = kind
  if (kind === '清单' && !row.listValues) row.listValues = []
}

// --- 分区行增删（盘点 A17，销 §14.4「分区行编辑器未做增删行」登记） -------------
// 新行默认区间方式、邮编段为空（无范围行，validateZoneScheme 保存报警口径不变）；
// 分区/国家与匹配值同为行内可编辑，新行靠行内输入补齐。删行即时生效于编辑态
// （方案保存口径不变），删至零行允许——空方案由校验面报警、不在此硬拦。
function addZoneRow() {
  selectedScheme.value?.rows.push({
    zone: '',
    country: '',
    zipFrom: null,
    zipTo: null,
    matchType: '区间',
  })
}

function removeZoneRow(index: number) {
  selectedScheme.value?.rows.splice(index, 1)
}

// --- 清单批量导入（整体替换该行清单，其余行不动） --------------------------------
const listDialog = ref(false)
const listText = ref('')
// 深挖二十六轮：邮编清单弹窗脏守卫（只看清单文本；surchargeDialog 已接勿动）
const {
  markClean: markListClean,
  onClosed: onListClosed,
  beforeClose: listBeforeClose,
  saving: listSaving,
  runSaving: runListSaving,
  requestClose: requestCloseList,
} = useDirtyFormDialog(() => (listDialog.value ? { text: listText.value } : null), {
  leave: 'omp-freight-setup-zone-list-dirty-leave-dialog',
  close: 'omp-freight-setup-zone-list-dirty-close-dialog',
})
const listTarget = ref<ZoneRow | null>(null)

function openListImport(row: ZoneRow) {
  listTarget.value = row
  listText.value = (row.listValues ?? []).join('\n')
  listDialog.value = true
  markListClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function applyListImport(...args: Parameters<typeof applyListImportInner>) {
  await runListSaving(async () => {
    await applyListImportInner(...args)
  })
}
function applyListImportInner() {
  if (!listTarget.value) return
  // 整体替换：导入内容即该行的完整清单（逗号/分号/换行分隔，去重）
  listTarget.value.listValues = parseZoneListImport(listText.value)
  markListClean()
  listDialog.value = false
  ElMessage.success(`清单已整体替换为 ${listTarget.value.listValues.length} 个邮编`)
}

// --- 附加费规则 ---------------------------------------------------------------
const surcharges = ref<SurchargeDef[]>(
  MOCK_SURCHARGES.map((s) => ({ ...s, dateWindows: s.dateWindows.map((w) => ({ ...w })) })),
)
const windowText = (s: SurchargeDef) =>
  s.dateWindows.length ? s.dateWindows.map((w) => `${w.from} ~ ${w.to}`).join('；') : '长期生效'

// --- 附加费编辑全字段（深挖十三轮：§105「仍只编辑携带最低计费重」销项） ---
// real 表单与契约 SurchargeSave 全字段对位（shared 转换收口空值）；
// mock 表单与 SurchargeDef 全字段对位（本地引擎同语义）。携带最低
// 计费重承载口径不变（规格 §7.4 P0005，仅命中且互斥胜出时生效）。
const surchargeDialog = ref(false)
const surchargeTarget = ref<SurchargeDef | null>(null)
const surchargeForm = ref<OmpSurchargeForm | null>(null)
/** real 编辑原挂载物流费（保存不迁挂，backend §136） */
const surchargeFreightId = ref(0)
const surchargeSaving = ref(false)
/** 深挖三十轮：附加费回读/保存失败落弹窗内错误区（页级 realError 被 modal 遮） */
const surchargeDialogError = ref('')
/** mock 编辑表单（SurchargeDef 深拷贝，保存时整体回写目标行） */
const mockForm = ref<SurchargeDef | null>(null)
const mockStateRates = ref<Array<{ province: string; ratePct?: number }>>([])

// 深挖十九轮：附加费全字段编辑脏守卫（real 异步回读赋值后 markClean；
// mock 深拷贝即基线）+ 打开竞态令牌（开 A 关开 B，A 回读不覆 B 表单）
const surchargeDirtyTracker = createDirtyTracker<unknown>(null)
let surchargeOpenToken = 0
const isSurchargeDirty = () =>
  surchargeDirtyTracker.isDirty(
    realMode ? surchargeForm.value : { form: mockForm.value, rates: mockStateRates.value },
  )
useDirtyLeaveGuard(
  () => surchargeDialog.value && isSurchargeDirty(),
  'omp-freight-setup-surcharge-dirty-leave-dialog',
)
// 深挖二十四轮：关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定，保存中不关
const {
  beforeClose: surchargeBeforeClose,
  saving: surchargeDialogSaving,
  runSaving: runSurchargeSaving,
  requestClose: requestCloseSurcharge,
} = useDirtyDialogClose(isSurchargeDirty, 'omp-freight-setup-surcharge-dirty-close-dialog', {
  busy: () => surchargeSaving.value,
})
async function openSurchargeEdit(row: SurchargeDef) {
  const token = ++surchargeOpenToken
  surchargeDialogError.value = ''
  surchargeTarget.value = row
  surchargeForm.value = null
  mockForm.value = {
    ...row,
    dateWindows: row.dateWindows.map((w) => ({ ...w })),
    stateRates: row.stateRates ? { ...row.stateRates } : undefined,
  }
  mockStateRates.value = Object.entries(row.stateRates ?? {}).map(([province, ratePct]) => ({
    province,
    ratePct,
  }))
  surchargeDialog.value = true
  surchargeDirtyTracker.markClean(
    realMode ? null : { form: mockForm.value, rates: mockStateRates.value },
  )
  if (!realMode) return
  try {
    const view = await getOmpSurcharge(getApiClient(), Number(row.id))
    if (token !== surchargeOpenToken) return
    surchargeFreightId.value = view.surcharge.freightId
    surchargeForm.value = surchargeFormFromDto(view)
    surchargeDirtyTracker.markClean(surchargeForm.value)
  } catch (error) {
    if (token !== surchargeOpenToken) return
    surchargeDialogError.value = `附加费回读失败：${pageErrorText(error)}`
  }
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveSurcharge(...args: Parameters<typeof saveSurchargeInner>) {
  await runSurchargeSaving(async () => {
    await saveSurchargeInner(...args)
  })
}
async function saveSurchargeInner() {
  if (!surchargeTarget.value) return
  if (realMode) {
    const form = surchargeForm.value
    if (!form) return ElMessage.warning('附加费尚未回读完成，请稍候再保存')
    if (!form.name.trim()) return ElMessage.warning('附加费名称不能为空')
    surchargeSaving.value = true
    try {
      await updateOmpSurcharge(
        getApiClient(),
        Number(surchargeTarget.value.id),
        surchargePayloadFromForm(surchargeFreightId.value, form),
      )
      surchargeDirtyTracker.markClean(surchargeForm.value)
      surchargeDialog.value = false
      ElMessage.success('附加费已保存')
      realError.value = await loadRealSurcharges()
    } catch (error) {
      surchargeDialogError.value = `附加费保存失败：${pageErrorText(error)}`
    } finally {
      surchargeSaving.value = false
    }
    return
  }
  const form = mockForm.value
  if (!form) return
  if (!form.name.trim()) return ElMessage.warning('附加费名称不能为空')
  form.dateWindows = form.dateWindows.filter((w) => w.from || w.to)
  form.stateRates = Object.fromEntries(
    mockStateRates.value
      .filter((r) => r.province.trim())
      .map((r) => [r.province.trim(), r.ratePct ?? 0]),
  )
  Object.assign(surchargeTarget.value, form)
  surchargeDirtyTracker.markClean({ form: mockForm.value, rates: mockStateRates.value })
  surchargeDialog.value = false
  ElMessage.success('附加费已保存')
}

// --- 运费模板（xlsx 导入式，无手工加行） ------------------------------------------
const templates = ref<FreightTemplate[]>(
  MOCK_FREIGHT_TEMPLATES.map((t) => ({ ...t, bands: t.bands.map((b) => ({ ...b })) })),
)
const selectedTemplateId = ref(templates.value[0]?.id ?? '')
const selectedTemplate = computed(() =>
  templates.value.find((t) => t.id === selectedTemplateId.value),
)

/** 模板计费重管线参数（与物流费同名六参数，快照同步时携带到物流费，P5-12） */
const templatePipeline = computed<BillingWeightParams>(() => selectedTemplate.value ?? {})
function applyTemplatePipeline(value: BillingWeightParams) {
  if (selectedTemplate.value) Object.assign(selectedTemplate.value, value)
}
const importDialog = ref(false)
const importText = ref('')
const importFile = ref<File | null>(null)
// 深挖二十六轮：导入段表弹窗脏守卫（粘贴文本 + 已选文件标识，排除错误清单）
const {
  markClean: markImportClean,
  onClosed: onImportClosed,
  beforeClose: importBeforeClose,
  saving: importSaving,
  runSaving: runImportSaving,
  requestClose: requestCloseImport,
} = useDirtyFormDialog(
  () =>
    importDialog.value
      ? {
          text: importText.value,
          file: importFile.value
            ? {
                name: importFile.value.name,
                size: importFile.value.size,
                lastModified: importFile.value.lastModified,
              }
            : null,
        }
      : null,
  {
    leave: 'omp-freight-setup-import-dirty-leave-dialog',
    close: 'omp-freight-setup-import-dirty-close-dialog',
  },
)
const importErrors = ref<{ row: number; message: string }[]>([])

function openImport() {
  importText.value = ''
  importFile.value = null
  importErrors.value = []
  importDialog.value = true
  markImportClean()
}

function onImportFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  importFile.value = input.files?.[0] ?? null
  importErrors.value = []
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function runImport(...args: Parameters<typeof runImportInner>) {
  await runImportSaving(async () => {
    await runImportInner(...args)
  })
}
async function runImportInner() {
  const template = selectedTemplate.value
  if (!template) return
  // 正式 xlsx 文件解析（盘点 A16）：选了文件走文件解析（矩阵式/长表式，
  // 原子校验口径不变）；未选文件回落粘贴等价文本备选路。
  let rows: ReturnType<typeof parseBandImport>['rows']
  let errors: ReturnType<typeof parseBandImport>['errors']
  try {
    ;({ rows, errors } = importFile.value
      ? await parseBandXlsx(
          await readAnnouncementAttachmentFileBytes(importFile.value),
          template.unit,
        )
      : parseBandImport(importText.value))
  } catch (error) {
    // 深挖十九轮：文件读取/解析拒绝落导入错误区（此前 try 外未捕获）
    importErrors.value = [{ row: 0, message: `文件读取失败：${pageErrorText(error)}` }]
    ElMessage.error('导入失败：文件读取失败，段表未变更')
    return
  }
  importErrors.value = errors
  if (errors.length) {
    // 整文件原子导入：一行不合规全文件失败、一条不落（规格 §7.4）
    ElMessage.error(`导入失败：${errors.length} 处错误，段表未变更`)
    return
  }
  try {
    await confirmBox(
      `将以导入的 ${rows.length} 行段表覆盖模板「${template.name}」现有段表，继续？`,
      '覆盖导入确认',
      { testId: 'omp-freight-setup-import-overwrite-dialog', type: 'warning' },
    )
  } catch {
    return // 取消：不覆盖段表、不关弹窗（confirm 取消路 reject 须吞掉，模式同 PricingView）
  }
  if (realMode) {
    try {
      await importOmpTemplateBands(
        getApiClient(),
        Number(template.id),
        bandImportPayloadFromRows(rows, template.unit),
      )
    } catch (error) {
      importErrors.value = [{ row: 0, message: pageErrorText(error) }]
      ElMessage.error('导入失败：服务端拒绝，段表未变更')
      return
    }
  }
  template.bands = rows
  template.updatedAt = new Date().toISOString().slice(0, 10)
  markImportClean()
  importDialog.value = false
  ElMessage.success(`已导入 ${rows.length} 行段表`)
}
// 深挖三十四轮：分区方案整表保存（real 走保存端点，mock 本地编辑即生效明示）
async function saveZoneScheme() {
  const scheme = selectedScheme.value
  if (!scheme || freightEditBusy.value) return
  if (!realMode) return ElMessage.success('分区方案已保存（本地演示）')
  freightEditBusy.value = true
  try {
    await saveOmpZoneScheme(getApiClient(), {
      schemeId: Number(scheme.id),
      name: scheme.name,
      country: realSchemeCountry.value.get(scheme.id) || scheme.rows[0]?.country || null,
      rows: scheme.rows.map((r) => ({
        zoneCode: r.zone,
        zipFrom: r.zipFrom,
        zipTo: r.zipTo,
        matchType:
          rowMatchType(r) === '前缀' ? 'PREFIX' : rowMatchType(r) === '清单' ? 'LIST' : 'RANGE',
        listValues: r.listValues,
      })),
    })
    ElMessage.success('分区方案已保存')
  } catch (error) {
    realError.value = `分区方案保存失败：${pageErrorText(error)}`
  } finally {
    freightEditBusy.value = false
  }
}
// 深挖三十四轮：模板计费重管线保存（real 本体保存端点，携带方法/分区/进位原值）
async function saveTemplatePipeline() {
  const template = selectedTemplate.value
  if (!template || freightEditBusy.value) return
  if (!realMode) return ElMessage.success('模板计费重管线已保存（本地演示）')
  const meta = realTemplateMeta.value.get(template.id)
  freightEditBusy.value = true
  try {
    await saveOmpFreightTemplate(getApiClient(), {
      templateId: Number(template.id),
      name: template.name,
      method: meta?.method,
      unitSystem: template.unit === 'lb' ? 'LB' : 'KG',
      divisor: template.divisor,
      weightCarry: meta?.weightCarry ?? false,
      zoneSchemeId: meta?.zoneSchemeId ?? null,
      volumetricTriggerMode: volumetricModeToDto(template.volumetricTriggerMode),
      volumetricVolumeThreshold: template.volumetricVolumeThreshold ?? null,
      volumetricMultipleThreshold: template.volumetricMultipleThreshold ?? null,
      volumetricActualThreshold: template.volumetricActualThreshold ?? null,
      carryStep: template.carryStep ?? null,
      minBillingWeight: template.minBillingWeight ?? null,
    })
    ElMessage.success('模板计费重管线已保存')
  } catch (error) {
    realError.value = `模板保存失败：${pageErrorText(error)}`
  } finally {
    freightEditBusy.value = false
  }
}
// 深挖三十四轮：燃油表新建/费率段追加（real 端点；mock 本地追加）
const fuelForm = ref({
  sourceCode: '',
  name: '',
  tableId: '',
  periodFrom: '',
  periodTo: '',
  ratePct: 0,
})
async function createFuelTable() {
  if (!fuelForm.value.sourceCode.trim() || !fuelForm.value.name.trim())
    return ElMessage.error('燃油表来源编码与名称不能为空')
  if (!realMode) {
    fuelRules.value.push({
      id: `fuel-${Date.now()}`,
      name: fuelForm.value.name.trim(),
      source: '外挂费率',
      base: '仅运费',
      segments: [],
    })
    return ElMessage.success('燃油表已创建（本地演示）')
  }
  try {
    const dto = await createOmpFuelRateTable(getApiClient(), {
      sourceCode: fuelForm.value.sourceCode.trim(),
      name: fuelForm.value.name.trim(),
    })
    fuelRules.value.push({
      id: String(dto.id),
      name: dto.name,
      source: '外挂费率',
      base: '仅运费',
      segments: [],
    })
    ElMessage.success('燃油表已创建')
  } catch (error) {
    realError.value = `燃油表创建失败：${pageErrorText(error)}`
  }
}
async function appendFuelSegment() {
  const rule = fuelRules.value.find((r) => r.id === fuelForm.value.tableId)
  if (!rule || !fuelForm.value.periodFrom) return ElMessage.error('请选择燃油表并填写生效起始日')
  if (realMode) {
    try {
      await appendOmpFuelRateRow(getApiClient(), Number(rule.id), {
        periodFrom: fuelForm.value.periodFrom,
        periodTo: fuelForm.value.periodTo || null,
        ratePct: fuelForm.value.ratePct,
      })
    } catch (error) {
      realError.value = `燃油费率段追加失败：${pageErrorText(error)}`
      return
    }
  }
  rule.segments.push({
    from: fuelForm.value.periodFrom,
    to: fuelForm.value.periodTo,
    rate: fuelForm.value.ratePct,
  })
  ElMessage.success('燃油费率段已追加')
}
</script>

<template>
  <div>
    <h2 class="page-title">运费设置</h2>
    <el-alert
      v-if="realMode"
      type="info"
      :closable="false"
      style="margin-bottom: 12px"
      data-testid="omp-freight-setup-real-note"
      title="回读真实：燃油表/分区方案（含分区行）/运费模板列表与附加费均来自服务端回读；分区方案、运费模板（含段表导入、计费重管线）与附加费编辑保存均走服务端。"
    />
    <el-alert
      v-if="realError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      :title="realError"
      data-testid="omp-freight-setup-error"
    />
    <el-tabs v-model="activeTab" data-testid="omp-freight-setup-tabs">
      <el-tab-pane label="燃油规则" name="fuel" data-testid="omp-freight-setup-tab-fuel">
        <el-table :data="fuelRules" border data-testid="omp-freight-setup-fuel-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="name" label="规则名称" min-width="220" / empty-text="暂无符合条件的数据">
          <el-table-column prop="source" label="费率来源" width="110" / empty-text="暂无符合条件的数据">
          <el-table-column prop="base" label="燃油基数" width="140" / empty-text="暂无符合条件的数据">
          <el-table-column label="费率段" min-width="260" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ fuelSegmentsText(row) }}</template>
          </el-table-column>
          <el-table-column label="折扣系数" width="100" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.discount ?? '—' }}</template>
          </el-table-column>
        </el-table>
        <el-form inline label-width="90px">
          <el-form-item label="来源编码">
            <el-input
              v-model="fuelForm.sourceCode"
              data-testid="omp-freight-setup-fuel-source-input"
            />
          </el-form-item>
          <el-form-item label="燃油表名">
            <el-input v-model="fuelForm.name" data-testid="omp-freight-setup-fuel-name-input" />
          </el-form-item>
          <el-form-item>
            <el-button
              type="primary"
              data-testid="omp-freight-setup-fuel-create"
              @click="createFuelTable"
            >
              新建燃油表
            </el-button>
          </el-form-item>
        </el-form>
        <el-form inline label-width="90px">
          <el-form-item label="燃油表">
            <el-select v-model="fuelForm.tableId" data-testid="omp-freight-setup-fuel-table-select">
              <el-option v-for="r in fuelRules" :key="r.id" :label="r.name" :value="r.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="生效起">
            <el-input
              v-model="fuelForm.periodFrom"
              placeholder="YYYY-MM-DD"
              data-testid="omp-freight-setup-fuel-from-input"
            />
          </el-form-item>
          <el-form-item label="生效止">
            <el-input
              v-model="fuelForm.periodTo"
              placeholder="YYYY-MM-DD"
              data-testid="omp-freight-setup-fuel-to-input"
            />
          </el-form-item>
          <el-form-item label="费率%">
            <el-input-number
              v-model="fuelForm.ratePct"
              :min="0"
              data-testid="omp-freight-setup-fuel-rate-input"
            />
          </el-form-item>
          <el-form-item>
            <el-button data-testid="omp-freight-setup-fuel-append" @click="appendFuelSegment">
              追加费率段
            </el-button>
          </el-form-item>
        </el-form>
        <p class="note">
          外挂费率：实际费率 = 费率表当期值 × 折扣系数；费率表只追加新周期、不改历史行（规格
          §7.5）。
        </p>
      </el-tab-pane>

      <el-tab-pane label="分区规则" name="zones" data-testid="omp-freight-setup-tab-zones">
        <div class="toolbar">
          <span class="muted">分区方案</span>
          <el-select
            v-model="selectedSchemeId"
            class="scheme-select"
            data-testid="omp-freight-setup-zone-scheme-select"
          >
            <el-option v-for="s in schemes" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
          <el-button type="primary" data-testid="omp-freight-setup-zone-row-add" @click="addZoneRow"
            >添加分区行</el-button
          >
          <el-button
            :loading="freightEditBusy"
            :disabled="freightEditBusy"
            data-testid="omp-freight-setup-zone-save"
            @click="saveZoneScheme"
            >保存分区方案</el-button
          >
        </div>
        <el-alert
          v-for="(w, i) in schemeWarnings"
          :key="i"
          type="warning"
          :closable="false"
          :title="w"
          class="warn"
        />
        <el-table
          v-if="selectedScheme"
          :data="selectedScheme.rows"
          border
          data-testid="omp-freight-setup-zones-table" empty-text="暂无符合条件的数据">
          <el-table-column label="分区" width="110" empty-text="暂无符合条件的数据">
            <template #default="{ row, $index }">
              <el-input
                v-model="row.zone"
                placeholder="如 Z2"
                :data-testid="`omp-freight-setup-zone-row-zone-${$index}`"
              />
            </template>
          </el-table-column>
          <el-table-column label="国家" width="110" empty-text="暂无符合条件的数据">
            <template #default="{ row, $index }">
              <el-input
                v-model="row.country"
                placeholder="如 US"
                :data-testid="`omp-freight-setup-zone-row-country-${$index}`"
              />
            </template>
          </el-table-column>
          <el-table-column label="匹配方式" width="120" empty-text="暂无符合条件的数据">
            <template #default="{ row, $index }">
              <el-select
                :model-value="rowMatchType(row)"
                :data-testid="`omp-freight-setup-zone-row-match-type-${$index}`"
                @update:model-value="(v: ZoneMatchType) => setRowMatchType(row, v)"
              >
                <el-option label="区间" value="区间" />
                <el-option label="前缀" value="前缀" />
                <el-option label="清单" value="清单" />
              </el-select>
            </template>
          </el-table-column>
          <el-table-column label="匹配值" min-width="340" empty-text="暂无符合条件的数据">
            <template #default="{ row, $index }">
              <template v-if="rowMatchType(row) === '区间'">
                <el-input
                  v-model="row.zipFrom"
                  placeholder="段起（空 = 无范围行）"
                  style="width: 150px"
                  :data-testid="`omp-freight-setup-zone-row-from-${$index}`"
                />
                <span class="sep">~</span>
                <el-input
                  v-model="row.zipTo"
                  placeholder="段止"
                  style="width: 120px"
                  :data-testid="`omp-freight-setup-zone-row-to-${$index}`"
                />
              </template>
              <template v-else-if="rowMatchType(row) === '前缀'">
                <el-input
                  v-model="row.zipFrom"
                  placeholder="邮编前缀（如 902 / IV）"
                  style="width: 190px"
                  :data-testid="`omp-freight-setup-zone-row-prefix-${$index}`"
                />
                <span class="muted">前缀长者优先；字母前缀不区分大小写</span>
              </template>
              <template v-else>
                <span class="muted">
                  已录 {{ (row.listValues ?? []).length }} 个邮编{{
                    (row.listValues ?? []).length
                      ? `：${(row.listValues ?? []).slice(0, 4).join('、')}${(row.listValues ?? []).length > 4 ? '…' : ''}`
                      : ''
                  }}
                </span>
                <el-button
                  link
                  type="primary"
                  :data-testid="`omp-freight-setup-zone-row-list-edit-${$index}`"
                  @click="openListImport(row)"
                  >编辑清单</el-button
                >
              </template>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="80" empty-text="暂无符合条件的数据">
            <template #default="{ $index }">
              <el-button
                v-if="canHighRisk"
                link
                type="danger"
                :data-testid="`omp-freight-setup-zone-row-delete-${$index}`"
                @click="removeZoneRow($index)"
                >删除</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          命中优先级：清单精确 &gt; 前缀（长者优先）&gt; 区间（窄者优先）&gt; 无邮编范围行；
          无范围行只作最后兜底、保存时报警；哨兵段 00000-00000 只命中字面邮编 00000（规格 §7.4）。
        </p>
      </el-tab-pane>

      <el-tab-pane
        label="附加费规则"
        name="surcharges"
        data-testid="omp-freight-setup-tab-surcharges"
      >
        <div v-if="realMode" class="toolbar">
          <span class="muted">物流费</span>
          <el-select
            v-model="realFreightId"
            class="scheme-select"
            data-testid="omp-freight-setup-freight-select"
            @change="onRealFreightChange"
          >
            <el-option
              v-for="f in realFreights"
              :key="f.id"
              :label="`${f.name}（${f.channelCode}）`"
              :value="f.id"
            />
          </el-select>
        </div>
        <el-table :data="surcharges" border data-testid="omp-freight-setup-surcharges-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="name" label="附加费名称" min-width="200" / empty-text="暂无符合条件的数据">
          <el-table-column prop="category" label="类目" width="80" / empty-text="暂无符合条件的数据">
          <el-table-column prop="calcType" label="计算方式" width="110" / empty-text="暂无符合条件的数据">
          <el-table-column label="金额/比例" width="120" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <span v-if="row.calcType === '固定金额'">{{ formatMoney(row.amount ?? 0) }}</span>
              <span v-else-if="row.percent !== undefined">{{ row.percent }}%</span>
              <span v-else>—</span>
            </template>
          </el-table-column>
          <el-table-column label="生效日期窗" min-width="200" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ windowText(row) }}</template>
          </el-table-column>
          <el-table-column label="互斥组" width="130" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ row.mutexGroup ? `${row.mutexGroup}（${row.mutexMode ?? '取大'}）` : '—' }}
            </template>
          </el-table-column>
          <el-table-column label="携带最低计费重（随渠道单位）" width="140" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ row.minBillingWeight != null ? row.minBillingWeight : '—' }}
            </template>
          </el-table-column>
          <el-table-column label="操作" width="80" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                :data-testid="`omp-freight-setup-surcharge-row-edit-${row.id}`"
                @click="openSurchargeEdit(row)"
                >编辑</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          日期窗按仓库时区以出库完成日判定；互斥组同票只收一项（取大/优先级），被裁项在费用单
          calc_trace 留痕；税费按附加费类目处理、不单设税费层（规格 §7.5）。 附加费携带的最低计费重
          仅在本项命中且互斥胜出时生效（管线②，被裁项携带的不生效，规格 §7.4）。
        </p>
      </el-tab-pane>

      <el-tab-pane
        label="物流费模板"
        name="templates"
        data-testid="omp-freight-setup-tab-templates"
      >
        <div class="toolbar">
          <span class="muted">运费模板</span>
          <el-select
            v-model="selectedTemplateId"
            class="scheme-select"
            data-testid="omp-freight-setup-template-select"
          >
            <el-option v-for="t in templates" :key="t.id" :label="t.name" :value="t.id" />
          </el-select>
          <el-button type="primary" data-testid="omp-freight-setup-import" @click="openImport"
            >导入段表</el-button
          >
        </div>
        <el-table
          v-if="selectedTemplate"
          :data="selectedTemplate.bands"
          border
          data-testid="omp-freight-setup-template-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="zone" label="分区" width="90" / empty-text="暂无符合条件的数据">
          <el-table-column label="结束重量（随模板单位）" width="130" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ row.endWeight }} {{ selectedTemplate?.unit }}
            </template>
          </el-table-column>
          <el-table-column label="价格" width="130" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ formatMoney(row.price) }}</template>
          </el-table-column>
        </el-table>
        <p class="note">
          模板为导入式（xlsx），无手工加行；结束重量最多 3 位小数，整文件原子导入。
          模板变更不传播到已建物流费（快照关系），物流费侧有未同步提示与一键同步（规格 §7.4）。
        </p>
        <h3 class="section-title">计费重管线参数（模板级，随快照同步携带到物流费）</h3>
        <el-form v-if="selectedTemplate" label-width="100px" class="pipeline-form">
          <BillingWeightPipelineForm
            :model-value="templatePipeline"
            :unit="selectedTemplate.unit"
            testid-prefix="omp-freight-setup-template-pipeline"
            @update:model-value="applyTemplatePipeline"
          />
        </el-form>
        <el-button
          type="primary"
          :loading="freightEditBusy"
          :disabled="freightEditBusy"
          data-testid="omp-freight-setup-template-pipeline-save"
          @click="saveTemplatePipeline"
          >保存模板管线</el-button
        >
      </el-tab-pane>
    </el-tabs>

    <el-dialog
      v-model="listDialog"
      title="编辑邮编清单（批量导入 · 整体替换）"
      width="560px"
      data-testid="omp-freight-setup-zone-list-dialog"
      :before-close="listBeforeClose"
      @closed="onListClosed"
    >
      <p class="muted">
        一行一个邮编，也可用逗号/分号分隔；确认后整体替换该分区行的清单（其余行不动），重复值自动去重。
      </p>
      <el-input
        v-model="listText"
        data-testid="omp-freight-setup-zone-list-input"
        type="textarea"
        :rows="8"
        placeholder="60601&#10;60602"
      />
      <template #footer>
        <el-button
          data-testid="omp-freight-setup-zone-list-dialog-cancel"
          @click="requestCloseList(() => (listDialog = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          :disabled="listSaving"
          data-testid="omp-freight-setup-zone-list-dialog-confirm"
          :loading="listSaving"
          @click="applyListImport"
          >整体替换</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="surchargeDialog"
      title="编辑附加费"
      width="720px"
      data-testid="omp-freight-setup-surcharge-dialog"
      :before-close="surchargeBeforeClose"
    >
      <el-alert
        v-if="surchargeDialogError"
        type="error"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
        :title="surchargeDialogError"
        data-testid="omp-freight-setup-surcharge-dialog-error"
      />
      <el-form v-if="realMode && surchargeForm" label-width="130px">
        <el-form-item label="名称">
          <el-input
            v-model="surchargeForm.name"
            data-testid="omp-freight-setup-surcharge-name-input"
          />
        </el-form-item>
        <el-form-item label="类目">
          <el-select
            v-model="surchargeForm.category"
            data-testid="omp-freight-setup-surcharge-category-select"
          >
            <el-option label="一般附加费" value="GENERAL" />
            <el-option label="燃油" value="FUEL" />
            <el-option label="税费" value="TAX" />
          </el-select>
        </el-form-item>
        <el-form-item label="计算方式">
          <el-select
            v-model="surchargeForm.calcType"
            data-testid="omp-freight-setup-surcharge-calc-type-select"
          >
            <el-option label="固定金额" value="FIXED" />
            <el-option label="按重量" value="PER_WEIGHT" />
            <el-option label="百分比" value="PERCENT" />
          </el-select>
        </el-form-item>
        <el-form-item label="金额/单价">
          <el-input-number
            v-model="surchargeForm.amount"
            :min="0"
            :step="0.1"
            data-testid="omp-freight-setup-surcharge-amount-input"
          />
        </el-form-item>
        <el-form-item label="比例（%）">
          <el-input-number
            v-model="surchargeForm.ratePct"
            :min="0"
            :step="0.1"
            data-testid="omp-freight-setup-surcharge-rate-pct-input"
          />
        </el-form-item>
        <el-form-item label="百分比基数">
          <el-select
            v-model="surchargeForm.pctBase"
            clearable
            data-testid="omp-freight-setup-surcharge-pct-base-select"
          >
            <el-option label="基础运费" value="BASE_FREIGHT" />
            <el-option label="运费（含附加费）" value="FREIGHT_INCL_SURCHARGES" />
            <el-option label="运费（含附加费+燃油）" value="FREIGHT_INCL_SURCHARGES_AND_FUEL" />
            <el-option label="保险金额" value="INSURED_AMOUNT" />
          </el-select>
        </el-form-item>
        <el-form-item label="触发条件">
          <el-select
            v-model="surchargeForm.conditionType"
            data-testid="omp-freight-setup-surcharge-condition-select"
          >
            <el-option label="全部" value="ALL" />
            <el-option label="按地址类型" value="ADDRESS_TYPE" />
          </el-select>
        </el-form-item>
        <el-form-item label="住宅金额">
          <el-input-number
            v-model="surchargeForm.residentialAmount"
            :min="0"
            :step="0.1"
            data-testid="omp-freight-setup-surcharge-residential-amount-input"
          />
        </el-form-item>
        <el-form-item label="商业金额">
          <el-input-number
            v-model="surchargeForm.commercialAmount"
            :min="0"
            :step="0.1"
            data-testid="omp-freight-setup-surcharge-commercial-amount-input"
          />
        </el-form-item>
        <el-form-item label="计入燃油基数">
          <el-switch
            v-model="surchargeForm.calcFuel"
            data-testid="omp-freight-setup-surcharge-calc-fuel-switch"
          />
        </el-form-item>
        <el-form-item label="互斥组">
          <el-input
            v-model="surchargeForm.mutexGroup"
            placeholder="空 = 不入组"
            data-testid="omp-freight-setup-surcharge-mutex-group-input"
          />
        </el-form-item>
        <el-form-item label="互斥序">
          <el-input-number
            v-model="surchargeForm.mutexSeq"
            :min="0"
            data-testid="omp-freight-setup-surcharge-mutex-seq-input"
          />
        </el-form-item>
        <el-form-item label="互斥模式">
          <el-select
            v-model="surchargeForm.mutexMode"
            clearable
            data-testid="omp-freight-setup-surcharge-mutex-mode-select"
          >
            <el-option label="取大" value="MAX_AMOUNT" />
            <el-option label="优先级" value="PRIORITY" />
          </el-select>
        </el-form-item>
        <el-form-item label="费率来源">
          <el-select
            v-model="surchargeForm.rateSource"
            clearable
            data-testid="omp-freight-setup-surcharge-rate-source-select"
          >
            <el-option label="固定" value="FIXED" />
            <el-option label="外挂费率表" value="EXTERNAL" />
          </el-select>
        </el-form-item>
        <el-form-item label="费率表">
          <el-select
            v-model="surchargeForm.rateTableId"
            clearable
            data-testid="omp-freight-setup-surcharge-rate-table-select"
          >
            <el-option v-for="t in fuelRules" :key="t.id" :label="t.name" :value="Number(t.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="折扣系数">
          <el-input-number
            v-model="surchargeForm.discountFactor"
            :min="0"
            :step="0.01"
            data-testid="omp-freight-setup-surcharge-discount-factor-input"
          />
        </el-form-item>
        <el-form-item label="最低计费重（随渠道单位）">
          <el-input-number
            v-model="surchargeForm.minBillingWeight"
            :min="0"
            :step="0.1"
            placeholder="不携带"
            data-testid="omp-freight-setup-surcharge-min-weight-input"
          />
        </el-form-item>
        <el-form-item label="排序">
          <el-input-number
            v-model="surchargeForm.sortOrder"
            data-testid="omp-freight-setup-surcharge-sort-order-input"
          />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch
            v-model="surchargeForm.enabled"
            data-testid="omp-freight-setup-surcharge-enabled-switch"
          />
        </el-form-item>
        <el-form-item label="生效日期窗">
          <div>
            <div v-for="(w, i) in surchargeForm.windows" :key="i" class="sub-row">
              <el-input
                v-model="w.fromDate"
                placeholder="起 YYYY-MM-DD"
                :data-testid="`omp-freight-setup-surcharge-window-from-${i}`"
              />
              <span class="sep">~</span>
              <el-input
                v-model="w.toDate"
                placeholder="止 YYYY-MM-DD"
                :data-testid="`omp-freight-setup-surcharge-window-to-${i}`"
              />
              <el-button
                link
                type="danger"
                :data-testid="`omp-freight-setup-surcharge-window-delete-${i}`"
                @click="surchargeForm.windows.splice(i, 1)"
                >删除</el-button
              >
            </div>
            <el-button
              data-testid="omp-freight-setup-surcharge-window-add"
              @click="surchargeForm.windows.push({ fromDate: '', toDate: '' })"
              >添加日期窗</el-button
            >
          </div>
        </el-form-item>
        <el-form-item label="省州费率">
          <div>
            <div v-for="(r, i) in surchargeForm.provinceRates" :key="i" class="sub-row">
              <el-input
                v-model="r.province"
                placeholder="省/州"
                :data-testid="`omp-freight-setup-surcharge-province-${i}`"
              />
              <el-input-number
                v-model="r.ratePct"
                :min="0"
                :step="0.1"
                :data-testid="`omp-freight-setup-surcharge-province-rate-${i}`"
              />
              <el-button
                link
                type="danger"
                :data-testid="`omp-freight-setup-surcharge-province-delete-${i}`"
                @click="surchargeForm.provinceRates.splice(i, 1)"
                >删除</el-button
              >
            </div>
            <el-button
              data-testid="omp-freight-setup-surcharge-province-add"
              @click="surchargeForm.provinceRates.push({ province: '', ratePct: undefined })"
              >添加省州费率</el-button
            >
          </div>
        </el-form-item>
      </el-form>
      <el-form v-else-if="!realMode && mockForm" label-width="130px">
        <el-form-item label="名称">
          <el-input v-model="mockForm.name" data-testid="omp-freight-setup-surcharge-name-input" />
        </el-form-item>
        <el-form-item label="类目">
          <el-select
            v-model="mockForm.category"
            data-testid="omp-freight-setup-surcharge-category-select"
          >
            <el-option label="附加费" value="附加费" />
            <el-option label="税费" value="税费" />
          </el-select>
        </el-form-item>
        <el-form-item label="计算方式">
          <el-select
            v-model="mockForm.calcType"
            data-testid="omp-freight-setup-surcharge-calc-type-select"
          >
            <el-option label="固定金额" value="固定金额" />
            <el-option label="按重量" value="按重量" />
            <el-option label="按运费比例" value="按运费比例" />
            <el-option label="百分比" value="百分比" />
            <el-option label="百分比+省州" value="百分比+省州" />
          </el-select>
        </el-form-item>
        <el-form-item label="固定金额">
          <el-input-number
            v-model="mockForm.amount"
            :min="0"
            :step="0.1"
            data-testid="omp-freight-setup-surcharge-amount-input"
          />
        </el-form-item>
        <el-form-item label="按重量单价">
          <el-input-number
            v-model="mockForm.perUnit"
            :min="0"
            :step="0.1"
            data-testid="omp-freight-setup-surcharge-per-unit-input"
          />
        </el-form-item>
        <el-form-item label="比例（%）">
          <el-input-number
            v-model="mockForm.percent"
            :min="0"
            :step="0.1"
            data-testid="omp-freight-setup-surcharge-rate-pct-input"
          />
        </el-form-item>
        <el-form-item label="税费基数">
          <el-select
            v-model="mockForm.taxBase"
            clearable
            data-testid="omp-freight-setup-surcharge-pct-base-select"
          >
            <el-option label="运费（含附加费+燃油）" value="运费（含附加费+燃油）" />
            <el-option label="基础运费" value="基础运费" />
            <el-option label="保险金额" value="保险金额" />
          </el-select>
        </el-form-item>
        <el-form-item label="省州缺省比例（%）">
          <el-input-number
            v-model="mockForm.fallbackPercent"
            :min="0"
            :step="0.1"
            data-testid="omp-freight-setup-surcharge-fallback-percent-input"
          />
        </el-form-item>
        <el-form-item label="触发条件">
          <el-input
            v-model="mockForm.condition"
            data-testid="omp-freight-setup-surcharge-condition-input"
          />
        </el-form-item>
        <el-form-item label="互斥组">
          <el-input
            v-model="mockForm.mutexGroup"
            placeholder="空 = 不入组"
            data-testid="omp-freight-setup-surcharge-mutex-group-input"
          />
        </el-form-item>
        <el-form-item label="互斥模式">
          <el-select
            v-model="mockForm.mutexMode"
            clearable
            data-testid="omp-freight-setup-surcharge-mutex-mode-select"
          >
            <el-option label="取大" value="取大" />
            <el-option label="优先级" value="优先级" />
          </el-select>
        </el-form-item>
        <el-form-item label="互斥序">
          <el-input-number
            v-model="mockForm.mutexOrder"
            :min="0"
            data-testid="omp-freight-setup-surcharge-mutex-seq-input"
          />
        </el-form-item>
        <el-form-item label="最低计费重（随渠道单位）">
          <el-input-number
            v-model="mockForm.minBillingWeight"
            :min="0"
            :step="0.1"
            placeholder="不携带"
            data-testid="omp-freight-setup-surcharge-min-weight-input"
          />
        </el-form-item>
        <el-form-item label="生效日期窗">
          <div>
            <div v-for="(w, i) in mockForm.dateWindows" :key="i" class="sub-row">
              <el-input
                v-model="w.from"
                placeholder="起 YYYY-MM-DD"
                :data-testid="`omp-freight-setup-surcharge-window-from-${i}`"
              />
              <span class="sep">~</span>
              <el-input
                v-model="w.to"
                placeholder="止 YYYY-MM-DD"
                :data-testid="`omp-freight-setup-surcharge-window-to-${i}`"
              />
              <el-button
                link
                type="danger"
                :data-testid="`omp-freight-setup-surcharge-window-delete-${i}`"
                @click="mockForm.dateWindows.splice(i, 1)"
                >删除</el-button
              >
            </div>
            <el-button
              data-testid="omp-freight-setup-surcharge-window-add"
              @click="mockForm.dateWindows.push({ from: '', to: '' })"
              >添加日期窗</el-button
            >
          </div>
        </el-form-item>
        <el-form-item label="省州费率">
          <div>
            <div v-for="(r, i) in mockStateRates" :key="i" class="sub-row">
              <el-input
                v-model="r.province"
                placeholder="省/州"
                :data-testid="`omp-freight-setup-surcharge-province-${i}`"
              />
              <el-input-number
                v-model="r.ratePct"
                :min="0"
                :step="0.1"
                :data-testid="`omp-freight-setup-surcharge-province-rate-${i}`"
              />
              <el-button
                link
                type="danger"
                :data-testid="`omp-freight-setup-surcharge-province-delete-${i}`"
                @click="mockStateRates.splice(i, 1)"
                >删除</el-button
              >
            </div>
            <el-button
              data-testid="omp-freight-setup-surcharge-province-add"
              @click="mockStateRates.push({ province: '', ratePct: undefined })"
              >添加省州费率</el-button
            >
          </div>
        </el-form-item>
      </el-form>
      <el-alert
        type="info"
        :closable="false"
        title="承载口径：携带的最低计费重仅在本附加费命中、且在互斥裁决中胜出时，才在计费重管线②生效；被裁项携带的最低计费重不生效（规格 §7.4）。"
      />
      <template #footer>
        <el-button
          data-testid="omp-freight-setup-surcharge-dialog-cancel"
          @click="requestCloseSurcharge(() => (surchargeDialog = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          :loading="surchargeSaving || surchargeDialogSaving"
          data-testid="omp-freight-setup-surcharge-dialog-confirm"
          :disabled="surchargeSaving || surchargeDialogSaving"
          @click="saveSurcharge"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="importDialog"
      title="导入段表（覆盖导入）"
      width="620px"
      data-testid="omp-freight-setup-dialog"
      :before-close="importBeforeClose"
      @closed="onImportClosed"
    >
      <p class="muted">
        选择 xlsx
        文件导入：矩阵式（首行表头，首列结束重量、其余列分区代码）或长表式（分区/结束重量/价格）；
        结束重量可带 oz/lb/g/kg 后缀。整文件原子校验，任一行不合规全文件失败。
      </p>
      <div class="toolbar">
        <!-- eslint-disable-next-line vue/html-self-closing -- 原生 file input 供 QA setInputFiles，Prettier 规范为自闭合 -->
        <input
          type="file"
          accept=".xlsx"
          data-testid="omp-freight-setup-import-file"
          @change="onImportFileChange"
        />
        <span v-if="importFile" class="muted" data-testid="omp-freight-setup-import-file-name">
          已选：{{ importFile.name }}
        </span>
      </div>
      <p class="muted">未选文件时可粘贴等价文本（每行三列：分区,结束重量,价格）。</p>
      <el-input
        v-model="importText"
        data-testid="omp-freight-setup-import-input"
        type="textarea"
        :rows="10"
        placeholder="Z2,0.5,4.1745&#10;Z2,1,5.9455"
      />
      <el-alert
        v-for="(e, i) in importErrors"
        :key="i"
        type="error"
        :closable="false"
        :title="`第 ${e.row} 行：${e.message}`"
        class="warn"
      />
      <template #footer>
        <el-button
          data-testid="omp-freight-setup-dialog-cancel"
          @click="requestCloseImport(() => (importDialog = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          :disabled="importSaving"
          data-testid="omp-freight-setup-dialog-confirm"
          :loading="importSaving"
          @click="runImport"
          >校验并导入</el-button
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
  gap: 8px;
  margin-bottom: 12px;
}
.scheme-select {
  width: 300px;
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
.sep {
  margin: 0 4px;
}
.section-title {
  font-size: 15px;
  margin: 18px 0 10px;
}
.sub-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.pipeline-form {
  max-width: 640px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
