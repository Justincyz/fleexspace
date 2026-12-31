<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  listLocations,
  listZones,
  MOCK_PRODUCTS,
  productVolumetricWeightKg,
  volumetricWeightKg,
  getApiClient,
  isRealApiMode,
  listWmsLocations,
  listWmsProducts,
  pageErrorText,
  type LocationDirectoryEntryDto,
  type ProductDirectoryEntryDto,
  settleFaces,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'

/** §109 真列表：real 库位/产品目录走服务端，产品尺寸重量目录回读（未维护 null 明示）；库区由库位目录派生 */
const realMode = isRealApiMode()

const props = defineProps<{ tab?: 'zones' | 'locations' | 'products' }>()
const activeTab = ref(props.tab ?? 'zones')

/** WMS 只见员工可见仓（§8.2 数据范围）；当前仓来自壳上下文 */
const warehouseCode = computed(() => session.currentWarehouseCode ?? '')

const loadError = ref('')
const realLocations = ref<LocationDirectoryEntryDto[]>([])
const realProducts = ref<ProductDirectoryEntryDto[]>([])
const loadSeq = useRequestSeq()
async function loadMasterData() {
  const warehouseId = sessionContext().warehouseId
  if (warehouseId === undefined) {
    loadError.value = '会话上下文缺失：无当前仓 warehouseId，无法加载基础数据'
    return
  }
  const isCurrent = loadSeq.begin(() => sessionContext().warehouseId === warehouseId)
  const client = getApiClient()
  // 深挖三十一轮：库位/产品两面分面，一面失败另一面照常呈现+错误明示
  const {
    values: [locations, products],
    errors,
  } = await settleFaces(
    [listWmsLocations(client, warehouseId), listWmsProducts(client, warehouseId)],
    [null, null],
  )
  if (!isCurrent()) return
  if (locations) realLocations.value = locations
  if (products) realProducts.value = products
  loadError.value = errors.length
    ? `基础数据加载失败：${errors.map((e) => pageErrorText(e)).join('；')}`
    : ''
}
onMounted(() => {
  if (realMode) void loadMasterData()
})
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode) void loadMasterData()
  },
)

const zoneTypeLabel = (t: string) =>
  t === 'POSITIVE' ? '正品区' : t === 'DEFECTIVE' ? '次品区' : t
const zones = computed(() => {
  if (!realMode) return listZones(warehouseCode.value)
  const byZone = new Map<string, LocationDirectoryEntryDto[]>()
  for (const l of realLocations.value)
    byZone.set(l.zoneCode, [...(byZone.get(l.zoneCode) ?? []), l])
  return [...byZone.entries()].map(([code, rows]) => ({
    id: String(rows[0].zoneId),
    warehouseCode: warehouseCode.value,
    code,
    name: code,
    type: zoneTypeLabel(rows[0].zoneType),
    zoneType: zoneTypeLabel(rows[0].zoneType),
    enabled: rows.some((r) => r.enabled),
    system: rows.some((r) => r.systemVirtual),
  }))
})
const locations = computed(() =>
  realMode
    ? realLocations.value.map((l) => ({
        id: String(l.id),
        warehouseCode: warehouseCode.value,
        zoneCode: l.zoneCode,
        code: l.code,
        enabled: l.enabled,
        system: l.systemVirtual,
      }))
    : listLocations(warehouseCode.value),
)
/** 产品只读：本仓有货/可作业的产品口径以主数据为准，维护在 OMS/OMP 侧 */
const dim = (v: number | string | null | undefined) =>
  v === null || v === undefined ? null : Number(v)
const products = computed(() =>
  realMode
    ? realProducts.value.map((p) => ({
        id: String(p.id),
        sku: p.sku,
        barcode: p.barcode ?? '',
        name: p.name,
        lengthCm: dim(p.lengthCm),
        widthCm: dim(p.widthCm),
        heightCm: dim(p.heightCm),
        weightKg: dim(p.weightKg),
        isNewPending: p.newPending,
      }))
    : MOCK_PRODUCTS.filter((p) => p.status === '已审核').map((p) => ({ ...p })),
)
function sizeText(row: {
  lengthCm: number | null
  widthCm: number | null
  heightCm: number | null
}) {
  return row.lengthCm === null || row.widthCm === null || row.heightCm === null
    ? '未维护'
    : `${row.lengthCm}×${row.widthCm}×${row.heightCm}`
}
function volumetricText(row: {
  lengthCm: number | null
  widthCm: number | null
  heightCm: number | null
}) {
  return row.lengthCm === null || row.widthCm === null || row.heightCm === null
    ? '未维护'
    : volumetricWeightKg(row.lengthCm, row.widthCm, row.heightCm).toFixed(2)
}

function zoneName(zoneCode: string): string {
  return zones.value.find((z) => z.code === zoneCode)?.name ?? zoneCode
}
</script>

<template>
  <div>
    <h2 class="page-title">基础数据（{{ warehouseCode }}）</h2>
    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      data-testid="wms-master-data-error"
      :title="loadError"
    />
    <el-tabs v-model="activeTab" data-testid="wms-master-data-tabs">
      <el-tab-pane label="库区" name="zones" data-testid="wms-master-data-tab-zones">
        <el-table :data="zones" border data-testid="wms-master-data-zones-table">
          <el-table-column prop="code" label="库区编码" width="170" />
          <el-table-column prop="name" label="库区名称" min-width="160" />
          <el-table-column label="类型" width="110">
            <template #default="{ row }">
              <el-tag
                :type="
                  row.zoneType === '正品区'
                    ? 'success'
                    : row.zoneType === '次品区'
                      ? 'warning'
                      : 'info'
                "
              >
                {{ row.zoneType }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag :type="row.enabled ? 'success' : 'info'">{{
                row.enabled ? '启用' : '停用'
              }}</el-tag>
              <el-tag v-if="row.system" type="info" class="tag-gap">系统</el-tag>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="库位" name="locations" data-testid="wms-master-data-tab-locations">
        <el-table :data="locations" border data-testid="wms-master-data-locations-table">
          <el-table-column prop="code" label="库位编码" width="190" />
          <el-table-column label="所属库区" min-width="180">
            <template #default="{ row }"
              >{{ zoneName(row.zoneCode) }}（{{ row.zoneCode }}）</template
            >
          </el-table-column>
          <el-table-column label="状态" width="140">
            <template #default="{ row }">
              <el-tag :type="row.enabled ? 'success' : 'info'">{{
                row.enabled ? '启用' : '停用'
              }}</el-tag>
              <el-tag v-if="row.system" type="info" class="tag-gap">系统虚拟库位</el-tag>
            </template>
          </el-table-column>
        </el-table>
        <p class="note">系统虚拟库位（Virtual_Location）不可删除、不可停用（TC-WP02-009）。</p>
      </el-tab-pane>

      <el-tab-pane label="产品（只读）" name="products" data-testid="wms-master-data-tab-products">
        <el-table :data="products" border data-testid="wms-master-data-products-table">
          <el-table-column prop="sku" label="SKU" min-width="170" />
          <el-table-column prop="barcode" label="条码" min-width="170" />
          <el-table-column prop="name" label="产品名称" min-width="150" />
          <el-table-column label="尺寸（cm）" width="150">
            <template #default="{ row }">{{ sizeText(row) }}</template>
          </el-table-column>
          <el-table-column label="重量（kg）" width="100">
            <template #default="{ row }">{{ row.weightKg ?? '未维护' }}</template>
          </el-table-column>
          <el-table-column label="体积重（kg）" width="110">
            <template #default="{ row }">{{
              realMode ? volumetricText(row) : productVolumetricWeightKg(row).toFixed(2)
            }}</template>
          </el-table-column>
          <el-table-column label="新品维护" width="120">
            <template #default="{ row }">
              <el-tag v-if="row.isNewPending" type="warning">待维护</el-tag>
              <span v-else>已维护</span>
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          产品主数据在 OMS 维护、OMP 审核；WMS
          侧只读，首入仓时经「新品维护」核对尺寸重量后方可上架。
        </p>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.tag-gap {
  margin-left: 4px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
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
