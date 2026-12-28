<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  createDirtyTracker,
  currencyOptionsWith,
  timeZoneOptionsWith,
  createLocationLocal,
  createOmpWarehouse,
  createOmpWarehouseZone,
  createOmpZoneLocation,
  createZoneLocal,
  deleteLocationLocal,
  deleteOmpLocation,
  deleteOmpZone,
  deleteZoneLocal,
  getApiClient,
  isRealApiMode,
  isWarehouseCodeTaken,
  listOmpWarehouseZones,
  listOmpWarehouses,
  listOmpZoneLocations,
  MOCK_LOCATIONS,
  MOCK_WAREHOUSE_RECORDS,
  MOCK_ZONES,
  pageErrorText,
  updateOmpWarehouse,
  validateWarehouseEdit,
  warehouseRecordFromDto,
  type LocationRecord,
  type WarehouseRecord,
  type ZoneRecord,
  settleFaces,
} from '@fleex/shared'
import {
  useDirtyDialogClose,
  useDirtyFormDialog,
  useDirtyLeaveGuard,
  useRequestSeq,
} from '@fleex/ui-shell'
import { confirmBox } from '../confirm'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealWarehousesSeq = useRequestSeq()

/**
 * 仓库管理（深挖九轮·前端 real 接线）：此前 real 模式仍纯 mock——列表呈现
 * 演示仓、新建/编辑/启停假成功不落服务端。现 real 走契约既有面
 * GET/POST/PUT /api/omp/warehouses + GET zones/locations 回读；
 * type 后端一期固定自营仓（创建不下发、编辑不改），code/currency
 * 创建后不可改同既有校验；mock 本地同语义不变。
 */
const realMode = isRealApiMode()
const props = defineProps<{ tab?: 'warehouses' | 'locations' }>()
const activeTab = ref(props.tab ?? 'warehouses')
watch(
  () => props.tab,
  (tab) => {
    if (tab) activeTab.value = tab
  },
)

type WarehouseRow = WarehouseRecord & { id?: number }
const warehouses = ref<WarehouseRow[]>(
  realMode ? [] : MOCK_WAREHOUSE_RECORDS.map((w) => ({ ...w })),
)
const loadError = ref('')

async function loadRealWarehouses() {
  const isCurrentLoadRealWarehouses = loadRealWarehousesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    const dtos = await listOmpWarehouses(getApiClient())
    if (!isCurrentLoadRealWarehouses()) return
    warehouses.value = dtos.map(warehouseRecordFromDto)
    if (!warehouses.value.some((w) => w.code === selectedWarehouse.value)) {
      selectedWarehouse.value = warehouses.value[0]?.code ?? ''
    }
    loadError.value = ''
    await loadRealZonesLocations()
    if (!isCurrentLoadRealWarehouses()) return
  } catch (error) {
    if (!isCurrentLoadRealWarehouses()) return
    loadError.value = `仓库列表加载失败：${pageErrorText(error)}`
  }
}

onMounted(() => {
  if (realMode) void loadRealWarehouses()
})

// --- 新建 / 编辑 ---------------------------------------------------------------
const dialogVisible = ref(false)
const editingCode = ref<string | null>(null)
const form = reactive<WarehouseRecord>({
  code: '',
  name: '',
  type: '自营仓',
  currency: 'USD',
  timeZone: 'America/Los_Angeles',
  address: '',
  enabled: true,
})

// 深挖九轮：仓库编辑弹窗脏守卫
const warehouseDirtyTracker = createDirtyTracker(form)
const isWarehouseDirty = () => warehouseDirtyTracker.isDirty(form)
useDirtyLeaveGuard(
  () => dialogVisible.value && isWarehouseDirty(),
  'omp-warehouse-dirty-leave-dialog',
)
// 深挖二十四轮：关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定
const {
  beforeClose: warehouseBeforeClose,
  saving: warehouseSaving,
  runSaving: runWarehouseSaving,
  requestClose: requestCloseWarehouse,
} = useDirtyDialogClose(isWarehouseDirty, 'omp-warehouse-dirty-close-dialog')

function openCreate() {
  editingCode.value = null
  Object.assign(form, {
    code: '',
    name: '',
    type: '自营仓',
    currency: 'USD',
    timeZone: 'America/Los_Angeles',
    address: '',
    enabled: true,
  })
  dialogVisible.value = true
  warehouseDirtyTracker.markClean(form)
}

function openEdit(row: WarehouseRow) {
  editingCode.value = row.code
  Object.assign(form, { ...row })
  dialogVisible.value = true
  warehouseDirtyTracker.markClean(form)
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveWarehouse(...args: Parameters<typeof saveWarehouseInner>) {
  await runWarehouseSaving(async () => {
    await saveWarehouseInner(...args)
  })
}
async function saveWarehouseInner() {
  if (editingCode.value === null) {
    if (!form.code.trim()) return ElMessage.error('仓库编码不能为空')
    if (!form.name.trim()) return ElMessage.error('仓库名称不能为空')
    if (realMode) {
      try {
        const dto = await createOmpWarehouse(getApiClient(), {
          code: form.code.trim(),
          name: form.name.trim(),
          currency: form.currency,
          timezone: form.timeZone,
          address: form.address.trim() || undefined,
        })
        warehouses.value.push(warehouseRecordFromDto(dto))
        ElMessage.success('仓库已创建')
        // 深挖二十四轮：保存成功关窗前 markClean，防再开/点 X 误报
        warehouseDirtyTracker.markClean(form)
        dialogVisible.value = false
      } catch (error) {
        ElMessage.error(pageErrorText(error))
      }
      return
    }
    if (isWarehouseCodeTaken(form.code.trim())) {
      return ElMessage.error('仓库编码已存在')
    }
    warehouses.value.push({ ...form, code: form.code.trim() })
    ElMessage.success('仓库已创建')
  } else {
    const original = warehouses.value.find((w) => w.code === editingCode.value)
    if (!original) return
    const errors = validateWarehouseEdit(original, { ...form })
    if (errors.length) return ElMessage.error(errors[0])
    if (realMode) {
      if (original.id === undefined) return ElMessage.error('仓库服务端 ID 缺失，无法保存')
      try {
        const dto = await updateOmpWarehouse(getApiClient(), original.id, {
          name: form.name.trim(),
          timezone: form.timeZone,
          address: form.address,
          enabled: form.enabled,
        })
        Object.assign(original, warehouseRecordFromDto(dto))
        ElMessage.success('仓库已保存')
        // 深挖二十四轮：保存成功关窗前 markClean，防再开/点 X 误报
        warehouseDirtyTracker.markClean(form)
        dialogVisible.value = false
      } catch (error) {
        ElMessage.error(pageErrorText(error))
      }
      return
    }
    Object.assign(original, { ...form })
    ElMessage.success('仓库已保存')
  }
  // 深挖二十四轮：保存成功关窗前 markClean，防再开/点 X 误报
  warehouseDirtyTracker.markClean(form)
  dialogVisible.value = false
}

/** 行启停：real 落 PUT，失败回滚开关并明示（不假成功） */
async function toggleEnabled(row: WarehouseRow, enabled: boolean) {
  if (!realMode) {
    row.enabled = enabled
    return
  }
  if (row.id === undefined) return
  try {
    const dto = await updateOmpWarehouse(getApiClient(), row.id, { enabled })
    Object.assign(row, warehouseRecordFromDto(dto))
  } catch (error) {
    row.enabled = !enabled
    ElMessage.error(pageErrorText(error))
  }
}

// --- 库区 / 库位 --------------------------------------------------------------
const selectedWarehouse = ref('MUSEZIYING')
const realZones = ref<ZoneRecord[]>([])
const realLocations = ref<LocationRecord[]>([])
// mock 写面本地状态（深挖十一轮）：种子拷贝，写引擎同服务端语义
const mockZones = ref<ZoneRecord[]>(MOCK_ZONES.map((z) => ({ ...z })))
const mockLocations = ref<LocationRecord[]>(MOCK_LOCATIONS.map((l) => ({ ...l })))
const zones = computed<ZoneRecord[]>(() =>
  realMode
    ? realZones.value
    : mockZones.value.filter((z) => z.warehouseCode === selectedWarehouse.value),
)
const locations = computed<LocationRecord[]>(() =>
  realMode
    ? realLocations.value
    : mockLocations.value.filter((l) => l.warehouseCode === selectedWarehouse.value),
)

const zonesLoadSeq = useRequestSeq()
async function loadRealZonesLocations() {
  const warehouse = warehouses.value.find((w) => w.code === selectedWarehouse.value)
  const isCurrent = zonesLoadSeq.begin(() => selectedWarehouse.value === warehouse?.code)
  if (!warehouse?.id) {
    realZones.value = []
    realLocations.value = []
    return
  }
  try {
    const zoneDtos = await listOmpWarehouseZones(getApiClient(), warehouse.id)
    if (!isCurrent()) return
    realZones.value = zoneDtos.map((z) => ({
      id: String(z.id),
      warehouseCode: warehouse.code,
      code: z.code,
      // 后端库区无名称字段，名称呈现编码不臆造
      name: z.code,
      type: z.type === 'DEFECTIVE' ? '次品区' : '正品区',
      enabled: z.enabled,
      system: z.systemVirtual,
    }))
    // 深挖三十一轮：逐库区分面——一区库位失败不灭其余区库位，错误明示
    const { values: perZone, errors: zoneErrors } = await settleFaces(
      zoneDtos.map(async (z) => ({
        zone: z,
        locations: await listOmpZoneLocations(getApiClient(), z.id),
      })),
      zoneDtos.map((z) => ({
        zone: z,
        locations: [] as Awaited<ReturnType<typeof listOmpZoneLocations>>,
      })),
    )
    if (!isCurrent()) return
    if (zoneErrors.length) {
      loadError.value = `库区/库位加载失败：${zoneErrors.map((e) => pageErrorText(e)).join('；')}`
    }
    realLocations.value = perZone.flatMap((pz) =>
      (pz?.locations ?? []).map((l) => ({
        id: String(l.id),
        warehouseCode: warehouse.code,
        zoneCode: pz!.zone.code,
        code: l.code,
        enabled: l.enabled,
        system: l.systemVirtual,
      })),
    )
  } catch (error) {
    loadError.value = `库区/库位加载失败：${pageErrorText(error)}`
  }
}

watch(selectedWarehouse, () => {
  if (realMode) void loadRealZonesLocations()
})

// --- 库区/库位写面（深挖十一轮） ---------------------------------------------
const zoneDialogVisible = ref(false)
const zoneForm = reactive({ code: '', type: '正品区' as ZoneRecord['type'] })
const locationDialogVisible = ref(false)
const locationForm = reactive({ zoneCode: '', code: '' })
// 深挖二十六轮：新建库区/库位弹窗脏守卫（主 dialog 已接勿动）
// 库区弹窗守卫
const {
  markClean: markZoneClean,
  onClosed: onZoneClosed,
  beforeClose: zoneBeforeClose,
  saving: zoneSaving,
  runSaving: runZoneSaving,
  requestClose: requestCloseZone,
} = useDirtyFormDialog(() => (zoneDialogVisible.value ? { ...zoneForm } : null), {
  leave: 'omp-warehouse-zone-dirty-leave-dialog',
  close: 'omp-warehouse-zone-dirty-close-dialog',
})
// 库位弹窗守卫
const {
  markClean: markLocationClean,
  onClosed: onLocationClosed,
  beforeClose: locationBeforeClose,
  saving: locationSaving,
  runSaving: runLocationSaving,
  requestClose: requestCloseLocation,
} = useDirtyFormDialog(() => (locationDialogVisible.value ? { ...locationForm } : null), {
  leave: 'omp-warehouse-location-dirty-leave-dialog',
  close: 'omp-warehouse-location-dirty-close-dialog',
})

function openCreateZone() {
  Object.assign(zoneForm, { code: '', type: '正品区' })
  zoneDialogVisible.value = true
  markZoneClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveZone(...args: Parameters<typeof saveZoneInner>) {
  await runZoneSaving(async () => {
    await saveZoneInner(...args)
  })
}
async function saveZoneInner() {
  if (!zoneForm.code.trim()) return ElMessage.error('库区编码不能为空')
  if (realMode) {
    const warehouse = warehouses.value.find((w) => w.code === selectedWarehouse.value)
    if (!warehouse?.id) return ElMessage.error('仓库服务端 ID 缺失，无法保存')
    try {
      await createOmpWarehouseZone(getApiClient(), warehouse.id, {
        code: zoneForm.code.trim(),
        type: zoneForm.type === '次品区' ? 'DEFECTIVE' : 'POSITIVE',
      })
      ElMessage.success('库区已创建')
      markZoneClean()
      zoneDialogVisible.value = false
      await loadRealZonesLocations()
    } catch (error) {
      ElMessage.error(pageErrorText(error))
    }
    return
  }
  const result = createZoneLocal(
    mockZones.value,
    selectedWarehouse.value,
    zoneForm.code,
    zoneForm.type,
  )
  if (!result.ok) return ElMessage.error(pageErrorText(result))
  mockZones.value = [...mockZones.value]
  ElMessage.success('库区已创建')
  markZoneClean()
  zoneDialogVisible.value = false
}

function openCreateLocation() {
  Object.assign(locationForm, { zoneCode: zones.value[0]?.code ?? '', code: '' })
  locationDialogVisible.value = true
  markLocationClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveLocation(...args: Parameters<typeof saveLocationInner>) {
  await runLocationSaving(async () => {
    await saveLocationInner(...args)
  })
}
async function saveLocationInner() {
  if (!locationForm.zoneCode) return ElMessage.error('请选择所属库区')
  if (!locationForm.code.trim()) return ElMessage.error('库位编码不能为空')
  if (realMode) {
    const zone = realZones.value.find((z) => z.code === locationForm.zoneCode)
    if (!zone) return ElMessage.error('库区不存在，请刷新后重试')
    try {
      await createOmpZoneLocation(getApiClient(), Number(zone.id), {
        code: locationForm.code.trim(),
        systemVirtual: false,
      })
      ElMessage.success('库位已创建')
      markLocationClean()
      locationDialogVisible.value = false
      await loadRealZonesLocations()
    } catch (error) {
      ElMessage.error(pageErrorText(error))
    }
    return
  }
  const result = createLocationLocal(
    mockLocations.value,
    selectedWarehouse.value,
    locationForm.zoneCode,
    locationForm.code,
  )
  if (!result.ok) return ElMessage.error(pageErrorText(result))
  mockLocations.value = [...mockLocations.value]
  ElMessage.success('库位已创建')
  markLocationClean()
  locationDialogVisible.value = false
}

async function deleteZone(row: ZoneRecord) {
  try {
    await confirmBox(`删除库区「${row.code}」？库区下库位须先清空，删除后不可恢复。`, '删除库区', {
      type: 'warning',
      testId: 'omp-warehouse-zone-delete-dialog',
    })
  } catch {
    return
  }
  if (realMode) {
    try {
      await deleteOmpZone(getApiClient(), Number(row.id))
      ElMessage.success('库区已删除')
      await loadRealZonesLocations()
    } catch (error) {
      ElMessage.error(pageErrorText(error))
    }
    return
  }
  const result = deleteZoneLocal(mockZones.value, row.id)
  if (!result.ok) return ElMessage.error(pageErrorText(result))
  mockZones.value = [...mockZones.value]
  ElMessage.success('库区已删除')
}

async function deleteLocation(row: LocationRecord) {
  try {
    await confirmBox(`删除库位「${row.code}」？删除后不可恢复。`, '删除库位', {
      type: 'warning',
      testId: 'omp-warehouse-location-delete-dialog',
    })
  } catch {
    return
  }
  if (realMode) {
    try {
      await deleteOmpLocation(getApiClient(), Number(row.id))
      ElMessage.success('库位已删除')
      await loadRealZonesLocations()
    } catch (error) {
      ElMessage.error(pageErrorText(error))
    }
    return
  }
  const result = deleteLocationLocal(mockLocations.value, row.id)
  if (!result.ok) return ElMessage.error(pageErrorText(result))
  mockLocations.value = [...mockLocations.value]
  ElMessage.success('库位已删除')
}
</script>

<template>
  <div>
    <h2 class="page-title">仓库管理</h2>
    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      data-testid="omp-warehouse-error"
      :title="loadError"
    />
    <el-tabs v-model="activeTab" data-testid="omp-warehouse-tabs">
      <el-tab-pane label="仓库列表" name="warehouses" data-testid="omp-warehouse-tab-warehouses">
        <div class="toolbar">
          <el-button type="primary" data-testid="omp-warehouse-create" @click="openCreate"
            >新建仓库</el-button
          >
        </div>
        <el-table :data="warehouses" border data-testid="omp-warehouse-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="code" label="仓库编码" width="150" / empty-text="暂无符合条件的数据">
          <el-table-column prop="name" label="仓库名称" min-width="170" / empty-text="暂无符合条件的数据">
          <el-table-column prop="type" label="类型" width="90" / empty-text="暂无符合条件的数据">
          <el-table-column prop="currency" label="结算币种" width="90" / empty-text="暂无符合条件的数据">
          <el-table-column prop="timeZone" label="时区" min-width="170" / empty-text="暂无符合条件的数据">
          <el-table-column prop="address" label="发货地址" min-width="180" / empty-text="暂无符合条件的数据">
          <el-table-column label="启用" width="80" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-switch
                :model-value="row.enabled"
                :data-testid="`omp-warehouse-row-enabled-${row.code}`"
                @change="(v: boolean) => toggleEnabled(row, v)"
              />
            </template>
          </el-table-column>
          <el-table-column label="操作" width="90" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                :data-testid="`omp-warehouse-row-edit-${row.code}`"
                @click="openEdit(row)"
                >编辑</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <p class="note">仓库编码与结算币种为创建后不可改字段（规格 §4.1 ★）。</p>
      </el-tab-pane>

      <el-tab-pane label="库区/库位" name="locations" data-testid="omp-warehouse-tab-locations">
        <div class="toolbar">
          <span class="muted">仓库</span>
          <el-select
            v-model="selectedWarehouse"
            class="warehouse-select"
            data-testid="omp-warehouse-location-warehouse-select"
          >
            <el-option
              v-for="w in warehouses"
              :key="w.code"
              :label="`${w.name}（${w.code}）`"
              :value="w.code"
            />
          </el-select>
          <el-button type="primary" data-testid="omp-warehouse-zone-create" @click="openCreateZone"
            >新建库区</el-button
          >
          <el-button
            type="primary"
            data-testid="omp-warehouse-location-create"
            @click="openCreateLocation"
            >新建库位</el-button
          >
        </div>
        <el-alert
          v-if="realMode"
          type="warning"
          :closable="false"
          style="margin-bottom: 12px"
          title="库区/库位启停无服务端端点，real 模式启停开关已禁用，当前状态以服务端回读为准。"
          data-testid="omp-warehouse-zone-location-real-note"
        />
        <h3 class="section-title">库区</h3>
        <el-table :data="zones" border data-testid="omp-warehouse-zones-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="code" label="库区编码" width="170" / empty-text="暂无符合条件的数据">
          <el-table-column prop="name" label="库区名称" min-width="160" / empty-text="暂无符合条件的数据">
          <el-table-column prop="type" label="类型" width="100" / empty-text="暂无符合条件的数据">
          <el-table-column label="标记" width="110" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-tag v-if="row.system" type="info">系统对象</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="启用" width="80" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-switch
                v-model="row.enabled"
                :disabled="row.system || realMode"
                :data-testid="`omp-warehouse-zone-row-enabled-${row.code}`"
              />
            </template>
          </el-table-column>
          <el-table-column label="操作" width="80" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                link
                type="danger"
                :disabled="row.system"
                :data-testid="`omp-warehouse-zone-row-delete-${row.code}`"
                @click="deleteZone(row)"
                >删除</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <h3 class="section-title">库位</h3>
        <el-table :data="locations" border data-testid="omp-warehouse-locations-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="code" label="库位编码" width="190" / empty-text="暂无符合条件的数据">
          <el-table-column prop="zoneCode" label="所属库区" width="170" / empty-text="暂无符合条件的数据">
          <el-table-column label="标记" width="110" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-tag v-if="row.system" type="info">系统虚拟库位</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="启用" width="80" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-switch
                v-model="row.enabled"
                :disabled="row.system || realMode"
                :data-testid="`omp-warehouse-location-row-enabled-${row.code}`"
              />
            </template>
          </el-table-column>
          <el-table-column label="操作" width="80" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                link
                type="danger"
                :disabled="row.system"
                :data-testid="`omp-warehouse-location-row-delete-${row.code}`"
                @click="deleteLocation(row)"
                >删除</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <p class="note">系统虚拟区/位不可删、不可被业务误选（TC-WP02-009）。</p>
      </el-tab-pane>
    </el-tabs>

    <el-dialog
      v-model="dialogVisible"
      data-testid="omp-warehouse-dialog"
      :title="editingCode === null ? '新建仓库' : '编辑仓库'"
      width="520px"
      :before-close="warehouseBeforeClose"
    >
      <el-form :model="form" label-width="90px">
        <el-form-item label="仓库编码">
          <el-input
            v-model="form.code"
            :disabled="editingCode !== null"
            data-testid="omp-warehouse-code-input"
          />
        </el-form-item>
        <el-form-item label="仓库名称">
          <el-input v-model="form.name" data-testid="omp-warehouse-name-input" />
        </el-form-item>
        <el-form-item label="类型">
          <el-select
            v-model="form.type"
            :disabled="editingCode !== null || realMode"
            data-testid="omp-warehouse-type-select"
          >
            <el-option label="自营仓" value="自营仓" />
            <el-option label="代理仓" value="代理仓" />
          </el-select>
        </el-form-item>
        <el-form-item label="结算币种">
          <el-select
            v-model="form.currency"
            :disabled="editingCode !== null"
            data-testid="omp-warehouse-currency-select"
          >
            <el-option
              v-for="o in currencyOptionsWith(form.currency)"
              :key="o.value"
              :label="o.label"
              :value="o.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="时区">
          <el-select v-model="form.timeZone" data-testid="omp-warehouse-timezone-select">
            <el-option
              v-for="o in timeZoneOptionsWith(form.timeZone)"
              :key="o.value"
              :label="o.label"
              :value="o.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="发货地址">
          <el-input v-model="form.address" data-testid="omp-warehouse-address-input" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch
            v-model="form.enabled"
            :disabled="realMode && editingCode === null"
            data-testid="omp-warehouse-enabled-switch"
          />
          <span
            v-if="realMode && editingCode === null"
            class="note"
            data-testid="omp-warehouse-enabled-real-note"
          >
            新建仓库 enabled 不下发服务端（默认启用），开关已禁用；类型同不下发（一期固定自营仓）。
          </span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-warehouse-dialog-cancel"
          @click="requestCloseWarehouse(() => (dialogVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-warehouse-dialog-confirm"
          :loading="warehouseSaving"
          :disabled="warehouseSaving"
          @click="saveWarehouse"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="zoneDialogVisible"
      data-testid="omp-warehouse-zone-dialog"
      title="新建库区"
      width="460px"
      :before-close="zoneBeforeClose"
      @closed="onZoneClosed"
    >
      <el-form :model="zoneForm" label-width="90px">
        <el-form-item label="库区编码">
          <el-input v-model="zoneForm.code" data-testid="omp-warehouse-zone-code-input" />
        </el-form-item>
        <el-form-item label="类型">
          <el-select v-model="zoneForm.type" data-testid="omp-warehouse-zone-type-select">
            <el-option label="正品区" value="正品区" />
            <el-option label="次品区" value="次品区" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-warehouse-zone-dialog-cancel"
          @click="requestCloseZone(() => (zoneDialogVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-warehouse-zone-dialog-confirm"
          :loading="zoneSaving"
          :disabled="zoneSaving"
          @click="saveZone"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="locationDialogVisible"
      data-testid="omp-warehouse-location-dialog"
      title="新建库位"
      width="460px"
      :before-close="locationBeforeClose"
      @closed="onLocationClosed"
    >
      <el-form :model="locationForm" label-width="90px">
        <el-form-item label="所属库区">
          <el-select
            v-model="locationForm.zoneCode"
            data-testid="omp-warehouse-location-zone-select"
            style="width: 100%"
          >
            <el-option v-for="z in zones" :key="z.code" :label="z.code" :value="z.code" />
          </el-select>
        </el-form-item>
        <el-form-item label="库位编码">
          <el-input v-model="locationForm.code" data-testid="omp-warehouse-location-code-input" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-warehouse-location-dialog-cancel"
          @click="requestCloseLocation(() => (locationDialogVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-warehouse-location-dialog-confirm"
          :loading="locationSaving"
          :disabled="locationSaving"
          @click="saveLocation"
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
  gap: 8px;
  margin-bottom: 12px;
}
.warehouse-select {
  width: 260px;
}
.section-title {
  font-size: 15px;
  margin: 18px 0 10px;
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

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
