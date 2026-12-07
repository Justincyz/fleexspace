<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  isWarehouseCodeTaken,
  listLocations,
  listZones,
  MOCK_WAREHOUSE_RECORDS,
  validateWarehouseEdit,
  type LocationRecord,
  type WarehouseRecord,
  type ZoneRecord,
} from '@fleex/shared'

const props = defineProps<{ tab?: 'warehouses' | 'locations' }>()
const activeTab = ref(props.tab ?? 'warehouses')

// --- 仓库列表 ---------------------------------------------------------------
const warehouses = ref<WarehouseRecord[]>(MOCK_WAREHOUSE_RECORDS.map((w) => ({ ...w })))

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
}

function openEdit(row: WarehouseRecord) {
  editingCode.value = row.code
  Object.assign(form, { ...row })
  dialogVisible.value = true
}

function saveWarehouse() {
  if (editingCode.value === null) {
    if (!form.code.trim()) return ElMessage.error('仓库编码不能为空')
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
    Object.assign(original, { ...form })
    ElMessage.success('仓库已保存')
  }
  dialogVisible.value = false
}

// --- 库区 / 库位 --------------------------------------------------------------
const selectedWarehouse = ref('MUSEZIYING')
const zones = computed<ZoneRecord[]>(() => listZones(selectedWarehouse.value))
const locations = computed<LocationRecord[]>(() => listLocations(selectedWarehouse.value))
</script>

<template>
  <div>
    <h2 class="page-title">仓库管理</h2>
    <el-tabs v-model="activeTab" data-testid="omp-warehouse-tabs">
      <el-tab-pane label="仓库列表" name="warehouses" data-testid="omp-warehouse-tab-warehouses">
        <div class="toolbar">
          <el-button type="primary" data-testid="omp-warehouse-create" @click="openCreate"
            >新建仓库</el-button
          >
        </div>
        <el-table :data="warehouses" border data-testid="omp-warehouse-table">
          <el-table-column prop="code" label="仓库编码" width="150" />
          <el-table-column prop="name" label="仓库名称" min-width="170" />
          <el-table-column prop="type" label="类型" width="90" />
          <el-table-column prop="currency" label="结算币种" width="90" />
          <el-table-column prop="timeZone" label="时区" min-width="170" />
          <el-table-column prop="address" label="发货地址" min-width="180" />
          <el-table-column label="启用" width="80">
            <template #default="{ row }">
              <el-switch
                v-model="row.enabled"
                :data-testid="`omp-warehouse-row-enabled-${row.code}`"
              />
            </template>
          </el-table-column>
          <el-table-column label="操作" width="90">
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
        </div>
        <h3 class="section-title">库区</h3>
        <el-table :data="zones" border data-testid="omp-warehouse-zones-table">
          <el-table-column prop="code" label="库区编码" width="170" />
          <el-table-column prop="name" label="库区名称" min-width="160" />
          <el-table-column prop="type" label="类型" width="100" />
          <el-table-column label="标记" width="110">
            <template #default="{ row }">
              <el-tag v-if="row.system" type="info">系统对象</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="启用" width="80">
            <template #default="{ row }">
              <el-switch
                v-model="row.enabled"
                :disabled="row.system"
                :data-testid="`omp-warehouse-zone-row-enabled-${row.code}`"
              />
            </template>
          </el-table-column>
        </el-table>
        <h3 class="section-title">库位</h3>
        <el-table :data="locations" border data-testid="omp-warehouse-locations-table">
          <el-table-column prop="code" label="库位编码" width="190" />
          <el-table-column prop="zoneCode" label="所属库区" width="170" />
          <el-table-column label="标记" width="110">
            <template #default="{ row }">
              <el-tag v-if="row.system" type="info">系统虚拟库位</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="启用" width="80">
            <template #default="{ row }">
              <el-switch
                v-model="row.enabled"
                :disabled="row.system"
                :data-testid="`omp-warehouse-location-row-enabled-${row.code}`"
              />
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
          <el-select v-model="form.type" data-testid="omp-warehouse-type-select">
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
            <el-option label="USD" value="USD" />
            <el-option label="EUR" value="EUR" />
            <el-option label="CNY" value="CNY" />
          </el-select>
        </el-form-item>
        <el-form-item label="时区">
          <el-select v-model="form.timeZone" data-testid="omp-warehouse-timezone-select">
            <el-option label="America/Los_Angeles" value="America/Los_Angeles" />
            <el-option label="America/New_York" value="America/New_York" />
            <el-option label="Europe/Berlin" value="Europe/Berlin" />
            <el-option label="Asia/Shanghai" value="Asia/Shanghai" />
          </el-select>
        </el-form-item>
        <el-form-item label="发货地址">
          <el-input v-model="form.address" data-testid="omp-warehouse-address-input" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" data-testid="omp-warehouse-enabled-switch" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button data-testid="omp-warehouse-dialog-cancel" @click="dialogVisible = false"
          >取消</el-button
        >
        <el-button type="primary" data-testid="omp-warehouse-dialog-confirm" @click="saveWarehouse"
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
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
.muted {
  color: #8492a6;
  font-size: 13px;
}
</style>
