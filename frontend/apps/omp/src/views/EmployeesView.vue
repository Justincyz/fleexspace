<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  MOCK_CUSTOMERS,
  MOCK_EMPLOYEES,
  MOCK_PLATFORM_ROLES,
  MOCK_WAREHOUSE_RECORDS,
  type EmployeeRecord,
} from '@fleex/shared'

const employees = ref<EmployeeRecord[]>(
  MOCK_EMPLOYEES.map((e) => ({
    ...e,
    visibleWarehousesWms: [...e.visibleWarehousesWms],
    visibleWarehousesOmp: [...e.visibleWarehousesOmp],
    visibleCustomers: [...e.visibleCustomers],
  })),
)
const roles = MOCK_PLATFORM_ROLES
const warehouseOptions = MOCK_WAREHOUSE_RECORDS.map((w) => ({ code: w.code, name: w.name }))
const customerOptions = MOCK_CUSTOMERS.map((c) => ({ code: c.code, name: c.name }))

function roleName(roleId: string): string {
  return roles.find((r) => r.id === roleId)?.name ?? roleId
}

function scopeText(codes: string[]): string {
  return codes.length ? codes.join('、') : '无'
}

const dialogVisible = ref(false)
const editingAccount = ref<string | null>(null)
const form = reactive<EmployeeRecord>({
  account: '',
  name: '',
  roleId: '',
  visibleWarehousesWms: [],
  visibleWarehousesOmp: [],
  visibleCustomers: [],
  status: '启用',
})

function openCreate() {
  editingAccount.value = null
  Object.assign(form, {
    account: '',
    name: '',
    roleId: roles[0]?.id ?? '',
    visibleWarehousesWms: [],
    visibleWarehousesOmp: [],
    visibleCustomers: [],
    status: '启用',
  })
  dialogVisible.value = true
}

function openEdit(row: EmployeeRecord) {
  editingAccount.value = row.account
  Object.assign(form, {
    ...row,
    visibleWarehousesWms: [...row.visibleWarehousesWms],
    visibleWarehousesOmp: [...row.visibleWarehousesOmp],
    visibleCustomers: [...row.visibleCustomers],
  })
  dialogVisible.value = true
}

function saveEmployee() {
  if (!form.account.trim()) return ElMessage.error('员工账号不能为空')
  if (!form.roleId) return ElMessage.error('角色不能为空')
  if (editingAccount.value === null) {
    if (employees.value.some((e) => e.account === form.account.trim())) {
      return ElMessage.error('员工账号已存在')
    }
    employees.value.push({ ...form, account: form.account.trim() })
    ElMessage.success('员工已创建')
  } else {
    const original = employees.value.find((e) => e.account === editingAccount.value)
    if (original) Object.assign(original, { ...form })
    ElMessage.success('员工已保存')
  }
  dialogVisible.value = false
}
</script>

<template>
  <div>
    <h2 class="page-title">员工账号</h2>
    <div class="toolbar">
      <el-button type="primary" data-testid="omp-employees-create" @click="openCreate"
        >新建员工</el-button
      >
    </div>
    <el-table :data="employees" border data-testid="omp-employees-table">
      <el-table-column prop="account" label="账号" width="140" />
      <el-table-column prop="name" label="姓名" width="130" />
      <el-table-column label="角色" width="130">
        <template #default="{ row }">{{ roleName(row.roleId) }}</template>
      </el-table-column>
      <el-table-column label="WMS 可见仓" min-width="170">
        <template #default="{ row }">{{ scopeText(row.visibleWarehousesWms) }}</template>
      </el-table-column>
      <el-table-column label="OMP 可见仓" min-width="170">
        <template #default="{ row }">{{ scopeText(row.visibleWarehousesOmp) }}</template>
      </el-table-column>
      <el-table-column label="可见客户" min-width="150">
        <template #default="{ row }">{{ scopeText(row.visibleCustomers) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.status === '启用' ? 'success' : 'info'">{{ row.status }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="90">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            :data-testid="`omp-employees-row-edit-${row.account}`"
            @click="openEdit(row)"
            >编辑</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <p class="note">
      数据范围三维独立配置：WMS 可见仓（作业）/ OMP 可见仓（监管）/
      可见客户，两端可见仓不得并成一套（规格 §8.2，复核 F10）。
    </p>

    <el-dialog
      v-model="dialogVisible"
      data-testid="omp-employees-dialog"
      :title="editingAccount === null ? '新建员工' : '编辑员工'"
      width="620px"
    >
      <el-form :model="form" label-width="110px">
        <el-form-item label="账号">
          <el-input
            v-model="form.account"
            :disabled="editingAccount !== null"
            data-testid="omp-employees-account-input"
          />
        </el-form-item>
        <el-form-item label="姓名">
          <el-input v-model="form.name" data-testid="omp-employees-name-input" />
        </el-form-item>
        <el-form-item label="角色">
          <el-select
            v-model="form.roleId"
            class="full-width"
            data-testid="omp-employees-role-select"
          >
            <el-option v-for="r in roles" :key="r.id" :label="r.name" :value="r.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="WMS 可见仓">
          <el-select
            v-model="form.visibleWarehousesWms"
            multiple
            class="full-width"
            data-testid="omp-employees-wms-warehouses-select"
          >
            <el-option
              v-for="w in warehouseOptions"
              :key="w.code"
              :label="`${w.name}（${w.code}）`"
              :value="w.code"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="OMP 可见仓">
          <el-select
            v-model="form.visibleWarehousesOmp"
            multiple
            class="full-width"
            data-testid="omp-employees-omp-warehouses-select"
          >
            <el-option
              v-for="w in warehouseOptions"
              :key="w.code"
              :label="`${w.name}（${w.code}）`"
              :value="w.code"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="可见客户">
          <el-select
            v-model="form.visibleCustomers"
            multiple
            class="full-width"
            data-testid="omp-employees-customers-select"
          >
            <el-option
              v-for="c in customerOptions"
              :key="c.code"
              :label="`${c.name}（${c.code}）`"
              :value="c.code"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="form.status" data-testid="omp-employees-status-select">
            <el-option label="启用" value="启用" />
            <el-option label="停用" value="停用" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button data-testid="omp-employees-dialog-cancel" @click="dialogVisible = false"
          >取消</el-button
        >
        <el-button type="primary" data-testid="omp-employees-dialog-confirm" @click="saveEmployee"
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
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
.full-width {
  width: 100%;
}
</style>
