<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  ApiError,
  filterEmployeesLocal,
  getApiClient,
  getOmpEmployee,
  isRealApiMode,
  listOmpCustomers,
  listOmpEmployees,
  listOmpWarehouses,
  MOCK_CUSTOMERS,
  MOCK_EMPLOYEES,
  MOCK_PLATFORM_ROLES,
  MOCK_WAREHOUSE_RECORDS,
  setOmpEmployeeDataScope,
  setOmpEmployeeStatus,
  type EmployeeDto,
  type EmployeeRecord,
} from '@fleex/shared'

/**
 * 员工账号（账号簇前端接线包 2026-12-08 补强；列表升级 2026-12-08 §25）：
 * real 模式接员工列表（GET /api/omp/employees，契约 OMP v1.0.15：服务端
 * 分页 page 0 起 / size 1~200 + keyword/status 筛选，响应 EmployeeView
 * 不含 passwordHash），行选中进既有详情面（GET /{id}）、数据范围三维设置
 * （POST .../data-scope：null 维 = 不改该维，页面仅下发实际变更维）与启停
 * （POST .../status：禁用即时生效）；保存/启停后重拉当前页与列表联动。
 * 账号簇包期的 ID 直查过渡面（当时无列表端点）随列表端点落地正式退役。
 * mock 模式以 filterEmployeesLocal 与服务端同语义供数（本地过滤/分页）。
 */
const realMode = isRealApiMode()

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

// ---------------------------------------------------------------------------
// mock 模式：与服务端同语义的本地筛选 / 分页（filterEmployeesLocal）
// ---------------------------------------------------------------------------

const mockFilterInput = reactive({ keyword: '', status: '' })
const mockApplied = reactive({ keyword: '', status: '' })
const mockPage = ref(1)
const mockPageSize = ref(20)
const mockPaged = computed(() =>
  filterEmployeesLocal(
    employees.value,
    {
      keyword: mockApplied.keyword.trim() || undefined,
      status: mockApplied.status || undefined,
    },
    mockPage.value - 1,
    mockPageSize.value,
  ),
)

function applyMockFilters() {
  mockApplied.keyword = mockFilterInput.keyword
  mockApplied.status = mockFilterInput.status
  mockPage.value = 1
}

function resetMockFilters() {
  mockFilterInput.keyword = ''
  mockFilterInput.status = ''
  applyMockFilters()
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

// ===========================================================================
// real 模式：员工列表（服务端分页/筛选）+ 详情 + 数据范围三维设置 + 启停
// （契约 OMP v1.0.15 列表端点 / v1.0.12 详情面）
// ===========================================================================

const realFilterInput = reactive({ keyword: '', status: '' })
const realRows = ref<EmployeeDto[]>([])
const realCurrentPage = ref(1)
const realPageSize = ref(20)
const realTotal = ref(0)
const realDetail = ref<EmployeeDto | null>(null)
const realError = ref('')
const realWarehouseOptions = ref<{ id: number; code: string; name: string }[]>([])
const realCustomerOptions = ref<{ id: number; code: string; name: string }[]>([])
const scopeForm = reactive({
  wmsVisibleWarehouseIds: [] as number[],
  ompVisibleWarehouseIds: [] as number[],
  visibleCustomerIds: [] as number[],
})
/** 已加载详情的范围快照：保存时与表单比对，未变更维以 null 下发（不改语义） */
const scopeSnapshot = ref<{
  wmsVisibleWarehouseIds: number[]
  ompVisibleWarehouseIds: number[]
  visibleCustomerIds: number[]
} | null>(null)

function realFail(error: unknown) {
  realError.value = error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
}

async function loadRealList() {
  realError.value = ''
  try {
    const page = await listOmpEmployees(getApiClient(), {
      keyword: realFilterInput.keyword.trim() || undefined,
      status: realFilterInput.status || undefined,
      page: realCurrentPage.value - 1,
      size: realPageSize.value,
    })
    realRows.value = page.items
    realTotal.value = page.total
  } catch (error) {
    realFail(error)
  }
}

function applyRealFilters() {
  realCurrentPage.value = 1
  void loadRealList()
}

function resetRealFilters() {
  realFilterInput.keyword = ''
  realFilterInput.status = ''
  applyRealFilters()
}

function onRealSizeChange() {
  realCurrentPage.value = 1
  void loadRealList()
}

function applyDetail(dto: EmployeeDto) {
  realDetail.value = dto
  scopeForm.wmsVisibleWarehouseIds = [...dto.wmsVisibleWarehouseIds]
  scopeForm.ompVisibleWarehouseIds = [...dto.ompVisibleWarehouseIds]
  scopeForm.visibleCustomerIds = [...dto.visibleCustomerIds]
  scopeSnapshot.value = {
    wmsVisibleWarehouseIds: [...dto.wmsVisibleWarehouseIds],
    ompVisibleWarehouseIds: [...dto.ompVisibleWarehouseIds],
    visibleCustomerIds: [...dto.visibleCustomerIds],
  }
}

/** 行选中 → 既有详情面接线（GET /{id} 拉全量详情后回显身份/状态/三维范围） */
async function selectRealEmployee(id: number) {
  realError.value = ''
  try {
    applyDetail(await getOmpEmployee(getApiClient(), id))
  } catch (error) {
    realDetail.value = null
    realFail(error)
  }
}

function sameIdSet(a: number[], b: number[]): boolean {
  return (
    JSON.stringify([...a].sort((x, y) => x - y)) === JSON.stringify([...b].sort((x, y) => x - y))
  )
}

async function saveRealScope() {
  const detail = realDetail.value
  const snapshot = scopeSnapshot.value
  if (!detail || !snapshot) return
  realError.value = ''
  try {
    const dto = await setOmpEmployeeDataScope(getApiClient(), detail.id, {
      wmsVisibleWarehouseIds: sameIdSet(
        scopeForm.wmsVisibleWarehouseIds,
        snapshot.wmsVisibleWarehouseIds,
      )
        ? null
        : [...scopeForm.wmsVisibleWarehouseIds],
      ompVisibleWarehouseIds: sameIdSet(
        scopeForm.ompVisibleWarehouseIds,
        snapshot.ompVisibleWarehouseIds,
      )
        ? null
        : [...scopeForm.ompVisibleWarehouseIds],
      visibleCustomerIds: sameIdSet(scopeForm.visibleCustomerIds, snapshot.visibleCustomerIds)
        ? null
        : [...scopeForm.visibleCustomerIds],
    })
    applyDetail(dto)
    ElMessage.success(`员工 ${dto.account} 数据范围已保存`)
    void loadRealList()
  } catch (error) {
    realFail(error)
  }
}

async function toggleRealStatus() {
  const detail = realDetail.value
  if (!detail) return
  realError.value = ''
  const to = detail.status === 'ENABLED' ? 'DISABLED' : 'ENABLED'
  try {
    const dto = await setOmpEmployeeStatus(getApiClient(), detail.id, to)
    applyDetail(dto)
    ElMessage.success(`员工 ${dto.account} 已${to === 'ENABLED' ? '启用' : '禁用'}`)
    void loadRealList()
  } catch (error) {
    realFail(error)
  }
}

onMounted(async () => {
  if (!realMode) return
  try {
    const client = getApiClient()
    const [warehouses, customers] = await Promise.all([
      listOmpWarehouses(client),
      listOmpCustomers(client),
    ])
    realWarehouseOptions.value = warehouses.map((w) => ({ id: w.id, code: w.code, name: w.name }))
    realCustomerOptions.value = customers.map((c) => ({ id: c.id, code: c.code, name: c.name }))
  } catch (error) {
    realFail(error)
  }
  void loadRealList()
})
</script>

<template>
  <div>
    <h2 class="page-title">员工账号</h2>

    <!-- real 模式：列表（服务端分页/筛选）+ 行选中详情 / 数据范围 / 启停 -->
    <template v-if="realMode">
      <p class="note">
        员工列表接 GET /api/omp/employees（契约 OMP v1.0.15）：服务端分页与 keyword（账号/姓名）/
        status 筛选；行选中进详情面维护数据范围与启停。 账号簇包期的员工 ID
        直查过渡面已随列表端点落地退役。
      </p>
      <div class="toolbar">
        <el-input
          v-model="realFilterInput.keyword"
          placeholder="账号或姓名关键字"
          class="keyword-input"
          clearable
          data-testid="omp-employees-real-keyword-input"
          @keyup.enter="applyRealFilters"
        />
        <el-select
          v-model="realFilterInput.status"
          placeholder="全部状态"
          class="status-filter"
          data-testid="omp-employees-real-status-filter"
        >
          <el-option label="全部状态" value="" />
          <el-option label="启用" value="ENABLED" />
          <el-option label="禁用" value="DISABLED" />
        </el-select>
        <el-button type="primary" data-testid="omp-employees-real-search" @click="applyRealFilters"
          >查询</el-button
        >
        <el-button data-testid="omp-employees-real-reset" @click="resetRealFilters">重置</el-button>
      </div>
      <el-alert
        v-if="realError"
        :title="realError"
        type="error"
        show-icon
        class="load-error"
        data-testid="omp-employees-real-error"
        @close="realError = ''"
      />
      <el-table
        :data="realRows"
        border
        row-key="id"
        highlight-current-row
        data-testid="omp-employees-real-table"
        @row-click="(row: EmployeeDto) => selectRealEmployee(row.id)"
      >
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column prop="account" label="账号" width="150" />
        <el-table-column prop="name" label="姓名" width="130" />
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.status === 'ENABLED' ? 'success' : 'info'">
              {{ row.status === 'ENABLED' ? '启用' : '禁用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="角色 ID" width="100">
          <template #default="{ row }">{{ row.roleId ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="90">
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :data-testid="`omp-employees-real-row-detail-${row.id}`"
              @click.stop="selectRealEmployee(row.id)"
              >详情</el-button
            >
          </template>
        </el-table-column>
      </el-table>
      <el-pagination
        v-model:current-page="realCurrentPage"
        v-model:page-size="realPageSize"
        :total="realTotal"
        :page-sizes="[10, 20, 50, 100, 200]"
        layout="total, sizes, prev, pager, next"
        class="pager"
        data-testid="omp-employees-real-pagination"
        @size-change="onRealSizeChange"
        @current-change="loadRealList"
      />
      <template v-if="realDetail">
        <el-descriptions :column="2" border data-testid="omp-employees-real-detail">
          <el-descriptions-item label="账号">{{ realDetail.account }}</el-descriptions-item>
          <el-descriptions-item label="姓名">{{ realDetail.name }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag :type="realDetail.status === 'ENABLED' ? 'success' : 'info'">
              {{ realDetail.status === 'ENABLED' ? '启用' : '禁用' }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="角色 ID">
            {{ realDetail.roleId ?? '—' }}
          </el-descriptions-item>
        </el-descriptions>
        <el-form :model="scopeForm" label-width="110px" class="scope-form">
          <el-form-item label="WMS 可见仓">
            <el-select
              v-model="scopeForm.wmsVisibleWarehouseIds"
              multiple
              class="full-width"
              data-testid="omp-employees-real-wms-warehouses-select"
            >
              <el-option
                v-for="w in realWarehouseOptions"
                :key="w.id"
                :label="`${w.name}（${w.code}）`"
                :value="w.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="OMP 可见仓">
            <el-select
              v-model="scopeForm.ompVisibleWarehouseIds"
              multiple
              class="full-width"
              data-testid="omp-employees-real-omp-warehouses-select"
            >
              <el-option
                v-for="w in realWarehouseOptions"
                :key="w.id"
                :label="`${w.name}（${w.code}）`"
                :value="w.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="可见客户">
            <el-select
              v-model="scopeForm.visibleCustomerIds"
              multiple
              class="full-width"
              data-testid="omp-employees-real-customers-select"
            >
              <el-option
                v-for="c in realCustomerOptions"
                :key="c.id"
                :label="`${c.name}（${c.code}）`"
                :value="c.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button
              type="primary"
              data-testid="omp-employees-real-scope-save"
              @click="saveRealScope"
              >保存数据范围</el-button
            >
            <el-button
              :type="realDetail.status === 'ENABLED' ? 'danger' : 'primary'"
              data-testid="omp-employees-real-status-toggle"
              @click="toggleRealStatus"
              >{{ realDetail.status === 'ENABLED' ? '禁用员工' : '启用员工' }}</el-button
            >
            <span class="hint">未改动的数据范围维度以 null 下发（不改该维）；禁用即时生效。</span>
          </el-form-item>
        </el-form>
      </template>
    </template>

    <template v-else>
      <div class="toolbar">
        <el-button type="primary" data-testid="omp-employees-create" @click="openCreate"
          >新建员工</el-button
        >
        <el-input
          v-model="mockFilterInput.keyword"
          placeholder="账号或姓名关键字"
          class="keyword-input"
          clearable
          data-testid="omp-employees-keyword-input"
          @keyup.enter="applyMockFilters"
        />
        <el-select
          v-model="mockFilterInput.status"
          placeholder="全部状态"
          class="status-filter"
          data-testid="omp-employees-status-filter"
        >
          <el-option label="全部状态" value="" />
          <el-option label="启用" value="ENABLED" />
          <el-option label="停用" value="DISABLED" />
        </el-select>
        <el-button type="primary" data-testid="omp-employees-search" @click="applyMockFilters"
          >查询</el-button
        >
        <el-button data-testid="omp-employees-reset" @click="resetMockFilters">重置</el-button>
      </div>
      <el-table :data="mockPaged.items" border data-testid="omp-employees-table">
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
      <el-pagination
        v-model:current-page="mockPage"
        v-model:page-size="mockPageSize"
        :total="mockPaged.total"
        :page-sizes="[10, 20, 50, 100, 200]"
        layout="total, sizes, prev, pager, next"
        class="pager"
        data-testid="omp-employees-pagination"
        @size-change="mockPage = 1"
      />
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
    </template>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.toolbar {
  margin-bottom: 12px;
  display: flex;
  gap: 8px;
  align-items: center;
  flex-wrap: wrap;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
.full-width {
  width: 100%;
}
.keyword-input {
  width: 220px;
}
.status-filter {
  width: 140px;
}
.load-error {
  margin-bottom: 12px;
}
.pager {
  margin-top: 12px;
}
.scope-form {
  margin-top: 16px;
}
.hint {
  color: #8492a6;
  font-size: 12px;
  margin-left: 8px;
}
</style>
