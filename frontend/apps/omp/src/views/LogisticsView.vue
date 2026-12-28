<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  MOCK_CARRIERS,
  MOCK_CHANNELS,
  MOCK_FEE_ITEMS,
  MOCK_FREIGHTS,
  MOCK_WAREHOUSE_RECORDS,
  ApiError,
  getApiClient,
  getOmpWarehouseRoutingConfig,
  getWarehouseRoutingConfigLocal,
  importCarrierZonesLocal,
  importOmpCarrierZones,
  isRealApiMode,
  listCarrierZonesLocal,
  listOmpCarrierZones,
  listOmpCustomers,
  listOmpWarehouses,
  MOCK_INTEGRATION_CUSTOMERS,
  MOCK_INTEGRATION_WAREHOUSES,
  ROUTING_CARRIER_OPTIONS,
  saveOmpWarehouseRoutingConfig,
  saveWarehouseRoutingConfigLocal,
  unboundFeeItemsForChannel,
  carrierFromDto,
  carrierKindToDto,
  channelFromDto,
  channelKindToDto,
  createOmpLogisticsCarrier,
  createOmpLogisticsChannel,
  listOmpFreights,
  listOmpLogisticsCarriers,
  listOmpLogisticsChannels,
  updateOmpLogisticsCarrier,
  updateOmpLogisticsChannel,
  upsertCarrierZoneLocal,
  upsertOmpCarrierZone,
  type CarrierZoneRule,
  type LogisticsCarrier,
  type LogisticsChannel,
  pageErrorText,
  settleFaces,
} from '@fleex/shared'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRoutingDirectoriesSeq = useRequestSeq()

const props = defineProps<{ tab?: 'carriers' | 'channels' | 'routing' }>()
const activeTab = ref(props.tab ?? 'carriers')
watch(
  () => props.tab,
  (tab) => {
    if (tab) activeTab.value = tab
  },
)
const realMode = isRealApiMode()

// --- 物流商账号 ---------------------------------------------------------------
const carriers = ref<LogisticsCarrier[]>(realMode ? [] : MOCK_CARRIERS.map((c) => ({ ...c })))
const logisticsError = ref('')
const realFreightOptions = ref<Array<{ id: string; name: string }>>([])
const carrierDialog = ref(false)
const carrierForm = reactive<LogisticsCarrier>({
  code: '',
  name: '',
  kind: '自定义物流商',
  enabled: true,
})
// 深挖二十六轮：新建物流商弹窗脏守卫（tracker+离开+关闭路）
const {
  markClean: markCarrierClean,
  onClosed: onCarrierClosed,
  beforeClose: carrierBeforeClose,
  saving: carrierSaving,
  runSaving: runCarrierSaving,
  requestClose: requestCloseCarrier,
} = useDirtyFormDialog(() => (carrierDialog.value ? { ...carrierForm } : null), {
  leave: 'omp-logistics-carrier-dirty-leave-dialog',
  close: 'omp-logistics-carrier-dirty-close-dialog',
})

function openCarrierCreate() {
  Object.assign(carrierForm, { code: '', name: '', kind: '自定义物流商', enabled: true })
  carrierDialog.value = true
  markCarrierClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveCarrier(...args: Parameters<typeof saveCarrierInner>) {
  await runCarrierSaving(async () => {
    await saveCarrierInner(...args)
  })
}
async function saveCarrierInner() {
  if (realMode) {
    if (!carrierForm.code.trim() || !carrierForm.name.trim()) {
      return ElMessage.error('物流商编码与名称不能为空')
    }
    try {
      const dto = await createOmpLogisticsCarrier(getApiClient(), {
        code: carrierForm.code.trim(),
        name: carrierForm.name.trim(),
        kind: carrierKindToDto(carrierForm.kind),
        enabled: carrierForm.enabled,
      })
      carriers.value.push(carrierFromDto(dto))
      markCarrierClean()
      carrierDialog.value = false
      ElMessage.success('物流商已创建')
    } catch (error) {
      logisticsError.value = pageErrorText(error)
    }
    return
  }
  if (!carrierForm.code.trim() || !carrierForm.name.trim()) {
    return ElMessage.error('物流商编码与名称不能为空')
  }
  if (carriers.value.some((c) => c.code === carrierForm.code.trim())) {
    return ElMessage.error('物流商编码已存在')
  }
  carriers.value.push({ ...carrierForm, code: carrierForm.code.trim() })
  markCarrierClean()
  carrierDialog.value = false
  ElMessage.success('物流商已创建')
}

// --- 物流渠道（绑仓 + 绑物流费） ------------------------------------------------
const channels = ref<LogisticsChannel[]>(
  realMode ? [] : MOCK_CHANNELS.map((c) => ({ ...c, warehouseCodes: [...c.warehouseCodes] })),
)
const channelDialog = ref(false)
const editingChannelCode = ref<string | null>(null)
const channelForm = reactive<LogisticsChannel>({
  code: '',
  name: '',
  carrierCode: '',
  kind: '物流商渠道',
  warehouseCodes: [],
  freightId: null,
  enabled: true,
})
// 深挖二十六轮：渠道弹窗脏守卫（tracker+离开+关闭路）
const {
  markClean: markChannelClean,
  onClosed: onChannelClosed,
  beforeClose: channelBeforeClose,
  saving: channelSaving,
  runSaving: runChannelSaving,
  requestClose: requestCloseChannel,
} = useDirtyFormDialog(
  () =>
    channelDialog.value
      ? { ...channelForm, warehouseCodes: [...channelForm.warehouseCodes] }
      : null,
  {
    leave: 'omp-logistics-channel-dirty-leave-dialog',
    close: 'omp-logistics-channel-dirty-close-dialog',
  },
)

const freightName = (id: string | null) =>
  id
    ? ((realMode ? realFreightOptions.value : MOCK_FREIGHTS).find((f) => f.id === id)?.name ?? id)
    : '—'
const carrierName = (code: string) =>
  code ? (carriers.value.find((c) => c.code === code)?.name ?? code) : '—'

/** 新建渠道时提示未绑定的费用项（规格 §7.2：费用项按渠道绑定计费，未绑不计） */
const unboundHint = computed(() =>
  !realMode && editingChannelCode.value === null && channelForm.code
    ? unboundFeeItemsForChannel(MOCK_FEE_ITEMS, channelForm.code)
    : [],
)

function openChannelCreate() {
  editingChannelCode.value = null
  Object.assign(channelForm, {
    code: '',
    name: '',
    carrierCode: '',
    kind: '物流商渠道',
    warehouseCodes: [],
    freightId: null,
    enabled: true,
  })
  channelDialog.value = true
  markChannelClean()
}

function openChannelEdit(row: LogisticsChannel) {
  editingChannelCode.value = row.code
  Object.assign(channelForm, { ...row, warehouseCodes: [...row.warehouseCodes] })
  channelDialog.value = true
  markChannelClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveChannel(...args: Parameters<typeof saveChannelInner>) {
  await runChannelSaving(async () => {
    await saveChannelInner(...args)
  })
}
async function saveChannelInner() {
  if (realMode) {
    if (!channelForm.name.trim()) return ElMessage.error('渠道名称不能为空')
    if (editingChannelCode.value === null && !channelForm.code.trim())
      return ElMessage.error('渠道编码不能为空')
    if (!channelForm.warehouseCodes.length) return ElMessage.error('渠道至少绑定一个仓库')
    const payload = {
      name: channelForm.name.trim(),
      carrierCode: channelForm.carrierCode || null,
      kind: channelKindToDto(channelForm.kind),
      warehouseCodes: [...channelForm.warehouseCodes],
      freightId: channelForm.freightId ? Number(channelForm.freightId) : null,
      clearFreight: !channelForm.freightId,
      enabled: channelForm.enabled,
    }
    try {
      if (editingChannelCode.value === null) {
        const dto = await createOmpLogisticsChannel(getApiClient(), {
          ...payload,
          code: channelForm.code.trim(),
        })
        channels.value.push(channelFromDto(dto))
        ElMessage.success('渠道已创建')
      } else {
        const original = channels.value.find((c) => c.code === editingChannelCode.value)
        if (!original?.id) return ElMessage.error('渠道缺服务端 id，请刷新后重试')
        const dto = await updateOmpLogisticsChannel(getApiClient(), original.id, payload)
        Object.assign(original, channelFromDto(dto))
        ElMessage.success('渠道已保存')
      }
      markChannelClean()
      channelDialog.value = false
    } catch (error) {
      logisticsError.value = pageErrorText(error)
    }
    return
  }
  if (!channelForm.name.trim()) return ElMessage.error('渠道名称不能为空')
  if (editingChannelCode.value === null) {
    if (!channelForm.code.trim()) return ElMessage.error('渠道编码不能为空')
    // 深挖二十八轮：渠道新建 code 唯一校验（与物流商同口径）
    if (channels.value.some((c) => c.code === channelForm.code.trim())) {
      return ElMessage.error('渠道编码已存在')
    }
  }
  if (!channelForm.warehouseCodes.length) return ElMessage.error('渠道至少绑定一个仓库')
  if (editingChannelCode.value === null) {
    channels.value.push({
      ...channelForm,
      code: channelForm.code.trim(),
      warehouseCodes: [...channelForm.warehouseCodes],
    })
    ElMessage.success('渠道已创建')
  } else {
    const original = channels.value.find((c) => c.code === editingChannelCode.value)
    if (!original) return
    Object.assign(original, { ...channelForm, warehouseCodes: [...channelForm.warehouseCodes] })
    ElMessage.success('渠道已保存')
  }
  markChannelClean()
  channelDialog.value = false
}
// 深挖三十四轮：启停开关 real 走更新端点，失败回滚开关并明示
async function toggleCarrier(row: LogisticsCarrier, enabled: boolean) {
  if (!realMode) return
  if (!row.id) return
  try {
    Object.assign(
      row,
      carrierFromDto(await updateOmpLogisticsCarrier(getApiClient(), row.id, { enabled })),
    )
  } catch (error) {
    row.enabled = !enabled
    logisticsError.value = pageErrorText(error)
  }
}
async function toggleChannel(row: LogisticsChannel, enabled: boolean) {
  if (!realMode) return
  if (!row.id) return
  try {
    Object.assign(
      row,
      channelFromDto(await updateOmpLogisticsChannel(getApiClient(), row.id, { enabled })),
    )
  } catch (error) {
    row.enabled = !enabled
    logisticsError.value = pageErrorText(error)
  }
}
async function loadLogisticsDirectory() {
  if (!realMode) return
  const { values, errors } = await settleFaces(
    [
      listOmpLogisticsCarriers(getApiClient()),
      listOmpLogisticsChannels(getApiClient()),
      listOmpFreights(getApiClient()),
    ],
    [null, null, null],
  )
  if (values[0]) carriers.value = values[0].map(carrierFromDto)
  if (values[1]) channels.value = values[1].map(channelFromDto)
  if (values[2])
    realFreightOptions.value = values[2].map((f) => ({ id: String(f.id), name: f.name }))
  if (errors.length)
    logisticsError.value = `物流目录加载失败：${errors.map((e) => pageErrorText(e)).join('；')}`
}

// --- 物流优选：多仓选仓配置 + zone 表（D0018 / 规格 §5.9，只做美国） --------
interface DirectoryOption {
  id: number
  code: string
  name: string
}
const routingCustomers = ref<DirectoryOption[]>(realMode ? [] : [...MOCK_INTEGRATION_CUSTOMERS])
const routingWarehouses = ref<DirectoryOption[]>(realMode ? [] : [...MOCK_INTEGRATION_WAREHOUSES])
const routingError = ref('')
const routingCustomerId = ref<number | undefined>(realMode ? undefined : 1)
const routingForm = reactive({
  enabled: false,
  carrierCode: 'UPS',
  priorityWarehouseIds: [] as number[],
})
const routingConfigured = ref(false)
/** 深挖二十八轮：选仓配置非 404 加载失败时清空表单并禁用保存，防上一客户策略误写当前客户 */
const routingLoadFailed = ref(false)

function routingErrText(error: unknown): string {
  return pageErrorText(error)
}

async function loadRoutingDirectories() {
  const isCurrentLoadRoutingDirectories = loadRoutingDirectoriesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) return
  // 深挖三十一轮：客户/仓库目录分面，一面失败另一面照常+错误明示
  const {
    values: [customers, warehouses],
    errors,
  } = await settleFaces(
    [listOmpCustomers(getApiClient()), listOmpWarehouses(getApiClient())],
    [null, null],
  )
  if (!isCurrentLoadRoutingDirectories()) return
  if (customers)
    routingCustomers.value = customers.map((c) => ({ id: c.id, code: c.code, name: c.name }))
  if (warehouses)
    routingWarehouses.value = warehouses.map((w) => ({ id: w.id, code: w.code, name: w.name }))
  if (errors.length)
    routingError.value = `目录加载失败：${errors.map((e) => pageErrorText(e)).join('；')}`
}

// 深挖三十轮：切客户/切仓请求序号——旧响应迟到不回写当前选择（防跨客户写配置）
let routingLoadSeq = 0
let zoneLoadSeq = 0
async function loadRoutingConfig() {
  const customerId = routingCustomerId.value
  const seq = ++routingLoadSeq
  const isCurrent = () => seq === routingLoadSeq && routingCustomerId.value === customerId
  routingError.value = ''
  if (!customerId) return
  try {
    const config = realMode
      ? await getOmpWarehouseRoutingConfig(getApiClient(), customerId).catch((error: unknown) => {
          // 未配置后端回 404：呈现未配置空态，不冒充已配置
          if (error instanceof ApiError && error.code === 'NOT_FOUND') return null
          throw error
        })
      : getWarehouseRoutingConfigLocal(customerId)
    if (!isCurrent()) return
    routingLoadFailed.value = false
    routingConfigured.value = config !== null
    routingForm.enabled = config?.enabled ?? false
    routingForm.carrierCode = config?.carrierCode ?? 'UPS'
    routingForm.priorityWarehouseIds = [...(config?.priorityWarehouseIds ?? [])]
  } catch (error) {
    if (!isCurrent()) return
    routingLoadFailed.value = true
    routingConfigured.value = false
    routingForm.enabled = false
    routingForm.carrierCode = 'UPS'
    routingForm.priorityWarehouseIds = []
    routingError.value = routingErrText(error)
  }
}

async function saveRoutingConfig() {
  if (routingLoadFailed.value) {
    routingError.value = '选仓配置加载失败，保存已禁用，请重新选择客户或刷新后重试'
    return
  }
  routingError.value = ''
  if (!routingCustomerId.value) {
    routingError.value = '请先选择客户'
    return
  }
  const customerId = routingCustomerId.value
  const payload = {
    enabled: routingForm.enabled,
    carrierCode: routingForm.carrierCode,
    priorityWarehouseIds: [...routingForm.priorityWarehouseIds],
  }
  try {
    if (realMode) {
      await saveOmpWarehouseRoutingConfig(getApiClient(), customerId, payload)
    } else {
      saveWarehouseRoutingConfigLocal(customerId, payload)
    }
    if (routingCustomerId.value === customerId) routingConfigured.value = true
    ElMessage.success('选仓配置已保存')
  } catch (error) {
    routingError.value = routingErrText(error)
  }
}

// zone 表维护/导入（仓 × 承运商）
const zoneWarehouseId = ref<number | undefined>(realMode ? undefined : 1)
const zoneCarrierCode = ref('UPS')
const zoneRows = ref<CarrierZoneRule[]>([])
const zoneForm = reactive({ zipFrom: '', zipTo: '', zone: 2 })
const zoneImportText = ref('')
/** 深挖三十轮：zone 行保存/整表导入 busy 防重复提交 */
const zoneSaving = ref(false)
const zoneImporting = ref(false)

async function loadZones() {
  const warehouseId = zoneWarehouseId.value
  const carrierCode = zoneCarrierCode.value
  const seq = ++zoneLoadSeq
  const isCurrent = () =>
    seq === zoneLoadSeq &&
    zoneWarehouseId.value === warehouseId &&
    zoneCarrierCode.value === carrierCode
  routingError.value = ''
  if (!warehouseId) return
  try {
    const rows = realMode
      ? await listOmpCarrierZones(getApiClient(), warehouseId, carrierCode)
      : listCarrierZonesLocal(warehouseId, carrierCode)
    if (!isCurrent()) return
    zoneRows.value = rows
  } catch (error) {
    if (!isCurrent()) return
    routingError.value = routingErrText(error)
  }
}

async function saveZoneRow() {
  if (zoneSaving.value) return
  routingError.value = ''
  if (!zoneWarehouseId.value) {
    routingError.value = '请先选择仓库'
    return
  }
  const payload = {
    warehouseId: zoneWarehouseId.value,
    carrierCode: zoneCarrierCode.value,
    zipFrom: zoneForm.zipFrom.trim(),
    zipTo: zoneForm.zipTo.trim(),
    zone: zoneForm.zone,
  }
  zoneSaving.value = true
  try {
    if (realMode) await upsertOmpCarrierZone(getApiClient(), payload)
    else upsertCarrierZoneLocal(payload)
    ElMessage.success('zone 行已保存')
    await loadZones()
  } catch (error) {
    routingError.value = routingErrText(error)
  } finally {
    zoneSaving.value = false
  }
}

async function importZones() {
  if (zoneImporting.value) return
  routingError.value = ''
  if (!zoneWarehouseId.value) {
    routingError.value = '请先选择仓库'
    return
  }
  // 粘贴导入：每行「邮编起,邮编止,zone」，整表替换同仓同承运商
  const rows = zoneImportText.value
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean)
    .map((line) => {
      const [zipFrom = '', zipTo = '', zone = ''] = line.split(/[,\t]/).map((v) => v.trim())
      return { zipFrom, zipTo, zone: Number(zone) }
    })
  if (!rows.length) {
    routingError.value = '导入内容为空：每行「邮编起,邮编止,zone」'
    return
  }
  zoneImporting.value = true
  try {
    const result = realMode
      ? await importOmpCarrierZones(
          getApiClient(),
          zoneWarehouseId.value,
          zoneCarrierCode.value,
          rows,
        )
      : { imported: importCarrierZonesLocal(zoneWarehouseId.value, zoneCarrierCode.value, rows) }
    ElMessage.success(`zone 表已导入 ${result.imported} 行（整表替换）`)
    await loadZones()
  } catch (error) {
    routingError.value = routingErrText(error)
  } finally {
    zoneImporting.value = false
  }
}

onMounted(() => {
  void (async () => {
    try {
      await loadRoutingDirectories()
    } catch (error) {
      routingError.value = routingErrText(error)
    }
    await loadLogisticsDirectory()
    await loadRoutingConfig()
    await loadZones()
  })()
})
</script>

<template>
  <div>
    <h2 class="page-title">物流管理</h2>
    <el-alert
      v-if="logisticsError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      :title="logisticsError"
      data-testid="omp-logistics-error"
    />
    <el-tabs v-model="activeTab" data-testid="omp-logistics-tabs">
      <el-tab-pane label="物流商账号" name="carriers" data-testid="omp-logistics-tab-carriers">
        <el-alert
          v-if="realMode"
          type="info"
          :closable="false"
          style="margin-bottom: 12px"
          title="物流商账号已接通服务端：列表/新建/启停走服务端目录。"
          data-testid="omp-logistics-carriers-real-note"
        />
        <div class="toolbar">
          <el-button
            type="primary"
            data-testid="omp-logistics-carrier-create"
            @click="openCarrierCreate"
            >新建物流商</el-button
          >
        </div>
        <el-table :data="carriers" border data-testid="omp-logistics-carriers-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="code" label="物流商编码" width="140" / empty-text="暂无符合条件的数据">
          <el-table-column prop="name" label="物流商名称" min-width="200" / empty-text="暂无符合条件的数据">
          <el-table-column prop="kind" label="类型" width="130" / empty-text="暂无符合条件的数据">
          <el-table-column label="启用" width="80" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-switch
                v-model="row.enabled"
                :data-testid="`omp-logistics-carrier-row-enabled-${row.code}`"
                @change="(v: boolean) => toggleCarrier(row, v)"
              />
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="物流渠道列表" name="channels" data-testid="omp-logistics-tab-channels">
        <el-alert
          v-if="realMode"
          type="info"
          :closable="false"
          style="margin-bottom: 12px"
          title="物流渠道已接通服务端：列表/新建/编辑/启停走服务端目录，绑仓与绑物流费以服务端校验为准。"
          data-testid="omp-logistics-channels-real-note"
        />
        <div class="toolbar">
          <el-button
            type="primary"
            data-testid="omp-logistics-channel-create"
            @click="openChannelCreate"
            >新建渠道</el-button
          >
        </div>
        <el-table :data="channels" border data-testid="omp-logistics-channels-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="name" label="渠道名称" min-width="220" / empty-text="暂无符合条件的数据">
          <el-table-column label="物流商" min-width="150" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ carrierName(row.carrierCode) }}</template>
          </el-table-column>
          <el-table-column prop="kind" label="类型" width="120" / empty-text="暂无符合条件的数据">
          <el-table-column label="绑定仓库" min-width="150" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.warehouseCodes.join('、') || '—' }}</template>
          </el-table-column>
          <el-table-column label="绑定物流费" min-width="200" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ freightName(row.freightId) }}</template>
          </el-table-column>
          <el-table-column label="启用" width="80" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-switch
                v-model="row.enabled"
                :data-testid="`omp-logistics-channel-row-enabled-${row.code}`"
                @change="(v: boolean) => toggleChannel(row, v)"
              />
            </template>
          </el-table-column>
          <el-table-column label="操作" width="90" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                :data-testid="`omp-logistics-channel-row-edit-${row.code}`"
                @click="openChannelEdit(row)"
                >编辑</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          渠道计价走其绑定的物流费；费用项按适用渠道绑定计费，未绑渠道的订单不计该项费用（规格
          §7.2）。
        </p>
      </el-tab-pane>

      <el-tab-pane label="物流优选" name="routing" data-testid="omp-logistics-tab-routing">
        <p class="note">
          多仓选仓（第一阶段只做美国）：美国订单提交时在有货仓中按比较承运商 zone 更小选仓，同 zone
          按仓库优先级；无有货仓/无 zone 数据落选仓异常，不静默回落。
        </p>
        <el-alert
          v-if="routingError"
          type="error"
          :closable="false"
          :title="routingError"
          data-testid="omp-routing-error"
        />
        <el-form label-width="110px" data-testid="omp-routing-config-form">
          <el-form-item label="客户">
            <el-select
              v-model="routingCustomerId"
              placeholder="选择客户"
              data-testid="omp-routing-customer-select"
              @change="loadRoutingConfig"
            >
              <el-option
                v-for="c in routingCustomers"
                :key="c.id"
                :label="`${c.name}（${c.code}）`"
                :value="c.id"
              />
            </el-select>
            <span v-if="!routingConfigured" class="note" data-testid="omp-routing-unconfigured">
              该客户未配置选仓策略（回落指定仓发货）
            </span>
          </el-form-item>
          <el-form-item label="启用选仓">
            <el-switch v-model="routingForm.enabled" data-testid="omp-routing-enabled-switch" />
          </el-form-item>
          <el-form-item label="比较承运商">
            <el-select
              v-model="routingForm.carrierCode"
              filterable
              allow-create
              data-testid="omp-routing-carrier-select"
            >
              <el-option v-for="c in ROUTING_CARRIER_OPTIONS" :key="c" :label="c" :value="c" />
            </el-select>
          </el-form-item>
          <el-form-item label="仓库优先级">
            <el-select
              v-model="routingForm.priorityWarehouseIds"
              multiple
              placeholder="按选择顺序即优先级（同 zone 时靠前优先）"
              data-testid="omp-routing-priority-select"
            >
              <el-option
                v-for="w in routingWarehouses"
                :key="w.id"
                :label="`${w.name}（${w.code}）`"
                :value="w.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button
              type="primary"
              :disabled="routingLoadFailed"
              data-testid="omp-routing-save"
              @click="saveRoutingConfig"
            >
              保存选仓配置
            </el-button>
          </el-form-item>
        </el-form>

        <h3>承运商 zone 表（仓 × 承运商 × 收件邮编段 → zone）</h3>
        <div class="toolbar">
          <el-select
            v-model="zoneWarehouseId"
            placeholder="选择仓库"
            data-testid="omp-routing-zone-warehouse-select"
            @change="loadZones"
          >
            <el-option
              v-for="w in routingWarehouses"
              :key="w.id"
              :label="`${w.name}（${w.code}）`"
              :value="w.id"
            />
          </el-select>
          <el-select
            v-model="zoneCarrierCode"
            filterable
            allow-create
            data-testid="omp-routing-zone-carrier-select"
            @change="loadZones"
          >
            <el-option v-for="c in ROUTING_CARRIER_OPTIONS" :key="c" :label="c" :value="c" />
          </el-select>
          <el-button data-testid="omp-routing-zone-refresh" @click="loadZones">查询</el-button>
        </div>
        <el-table :data="zoneRows" border data-testid="omp-routing-zone-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="zipFrom" label="邮编起" min-width="140" / empty-text="暂无符合条件的数据">
          <el-table-column prop="zipTo" label="邮编止" min-width="140" / empty-text="暂无符合条件的数据">
          <el-table-column prop="zone" label="Zone" width="100" / empty-text="暂无符合条件的数据">
        </el-table>
        <el-form inline label-width="80px">
          <el-form-item label="邮编起">
            <el-input v-model="zoneForm.zipFrom" data-testid="omp-routing-zone-zip-from-input" />
          </el-form-item>
          <el-form-item label="邮编止">
            <el-input v-model="zoneForm.zipTo" data-testid="omp-routing-zone-zip-to-input" />
          </el-form-item>
          <el-form-item label="Zone">
            <el-input-number
              v-model="zoneForm.zone"
              :min="1"
              data-testid="omp-routing-zone-value-input"
            />
          </el-form-item>
          <el-form-item>
            <el-button
              type="primary"
              :loading="zoneSaving"
              :disabled="zoneSaving"
              data-testid="omp-routing-zone-save"
              @click="saveZoneRow"
            >
              保存 zone 行
            </el-button>
          </el-form-item>
        </el-form>
        <el-form label-width="110px">
          <el-form-item label="整表导入">
            <el-input
              v-model="zoneImportText"
              type="textarea"
              :rows="5"
              placeholder="每行：邮编起,邮编止,zone（整表替换同仓同承运商，全行校验后落库）"
              data-testid="omp-routing-zone-import-input"
            />
          </el-form-item>
          <el-form-item>
            <el-button
              :loading="zoneImporting"
              :disabled="zoneImporting"
              data-testid="omp-routing-zone-import"
              @click="importZones"
            >
              导入 zone 表
            </el-button>
          </el-form-item>
        </el-form>
      </el-tab-pane>
    </el-tabs>

    <el-dialog
      v-model="carrierDialog"
      title="新建物流商"
      width="460px"
      data-testid="omp-logistics-carrier-dialog"
      :before-close="carrierBeforeClose"
      @closed="onCarrierClosed"
    >
      <el-form :model="carrierForm" label-width="90px">
        <el-form-item label="编码">
          <el-input v-model="carrierForm.code" data-testid="omp-logistics-carrier-code-input" />
        </el-form-item>
        <el-form-item label="名称">
          <el-input v-model="carrierForm.name" data-testid="omp-logistics-carrier-name-input" />
        </el-form-item>
        <el-form-item label="类型">
          <el-select v-model="carrierForm.kind" data-testid="omp-logistics-carrier-kind-select">
            <el-option label="自定义物流商" value="自定义物流商" />
            <el-option label="系统物流商" value="系统物流商" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-logistics-carrier-dialog-cancel"
          @click="requestCloseCarrier(() => (carrierDialog = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          :disabled="carrierSaving"
          data-testid="omp-logistics-carrier-dialog-confirm"
          :loading="carrierSaving"
          @click="saveCarrier"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="channelDialog"
      data-testid="omp-logistics-channel-dialog"
      :title="editingChannelCode === null ? '新建渠道' : '编辑渠道'"
      width="560px"
      :before-close="channelBeforeClose"
      @closed="onChannelClosed"
    >
      <el-form :model="channelForm" label-width="90px">
        <el-form-item label="渠道编码">
          <el-input
            v-model="channelForm.code"
            :disabled="editingChannelCode !== null"
            data-testid="omp-logistics-channel-code-input"
          />
        </el-form-item>
        <el-form-item label="渠道名称">
          <el-input v-model="channelForm.name" data-testid="omp-logistics-channel-name-input" />
        </el-form-item>
        <el-form-item label="物流商">
          <el-select
            v-model="channelForm.carrierCode"
            clearable
            data-testid="omp-logistics-channel-carrier-select"
          >
            <el-option v-for="c in carriers" :key="c.code" :label="c.name" :value="c.code" />
          </el-select>
        </el-form-item>
        <el-form-item label="渠道类型">
          <el-select v-model="channelForm.kind" data-testid="omp-logistics-channel-kind-select">
            <el-option label="物流商渠道" value="物流商渠道" />
            <el-option label="上传物流面单" value="上传物流面单" />
            <el-option label="无需物流服务" value="无需物流服务" />
          </el-select>
        </el-form-item>
        <el-form-item label="绑定仓库">
          <el-select
            v-model="channelForm.warehouseCodes"
            multiple
            data-testid="omp-logistics-channel-warehouses-select"
          >
            <el-option
              v-for="w in realMode ? routingWarehouses : MOCK_WAREHOUSE_RECORDS"
              :key="w.code"
              :label="`${w.name}（${w.code}）`"
              :value="w.code"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="绑定物流费">
          <el-select
            v-model="channelForm.freightId"
            clearable
            data-testid="omp-logistics-channel-freight-select"
          >
            <el-option
              v-for="f in realMode ? realFreightOptions : MOCK_FREIGHTS"
              :key="f.id"
              :label="f.name"
              :value="f.id"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <el-alert
        v-if="unboundHint.length"
        type="warning" class="fs-early-warning"
        :closable="false"
        :title="`以下费用项尚未绑定到新渠道，走该渠道的订单将不计这些费用：${unboundHint.map((i) => i.name).join('、')}`"
      />
      <template #footer>
        <el-button
          data-testid="omp-logistics-channel-dialog-cancel"
          @click="requestCloseChannel(() => (channelDialog = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          :disabled="channelSaving"
          data-testid="omp-logistics-channel-dialog-confirm"
          :loading="channelSaving"
          @click="saveChannel"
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
  margin-bottom: 12px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
