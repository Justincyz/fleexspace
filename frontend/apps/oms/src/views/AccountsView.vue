<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  MOCK_OMS_ROLES,
  MOCK_SUB_ACCOUNTS,
  MOCK_WAREHOUSE_RECORDS,
  omsRoleCanCreate,
  type OmsRole,
  type SubAccountRecord,
} from '@fleex/shared'

const props = defineProps<{ tab?: 'accounts' | 'roles' }>()
const activeTab = ref(props.tab ?? 'accounts')

const roles = ref<OmsRole[]>(MOCK_OMS_ROLES.map((r) => ({ ...r, permissions: [...r.permissions] })))
const subAccounts = ref<SubAccountRecord[]>(
  MOCK_SUB_ACCOUNTS.map((s) => ({ ...s, warehouseScope: [...s.warehouseScope] })),
)
const warehouseOptions = MOCK_WAREHOUSE_RECORDS.map((w) => ({ code: w.code, name: w.name }))

function roleOf(id: string): OmsRole | undefined {
  return roles.value.find((r) => r.id === id)
}
function roleName(id: string): string {
  return roleOf(id)?.name ?? id
}
function scopeText(scope: string[]): string {
  return scope.length ? scope.join('、') : '全部仓库'
}

/** F13 定案 A：下单能力随角色走——角色含仓储服务创建权限即放行 */
function canOrder(roleId: string): boolean {
  const role = roleOf(roleId)
  if (!role) return false
  return omsRoleCanCreate(role, 'inbound') || omsRoleCanCreate(role, 'outbound')
}

// --- 子账号新建 / 编辑 ---------------------------------------------------------
const dialogVisible = ref(false)
const editingAccount = ref<string | null>(null)
const form = reactive<SubAccountRecord>({
  account: '',
  name: '',
  email: '',
  phone: '',
  roleId: '',
  warehouseScope: [],
  status: '启用',
})

function openCreate() {
  editingAccount.value = null
  Object.assign(form, {
    account: '',
    name: '',
    email: '',
    phone: '',
    roleId: roles.value[0]?.id ?? '',
    warehouseScope: [],
    status: '启用',
  })
  dialogVisible.value = true
}

function openEdit(row: SubAccountRecord) {
  editingAccount.value = row.account
  Object.assign(form, { ...row, warehouseScope: [...row.warehouseScope] })
  dialogVisible.value = true
}

function saveSubAccount() {
  if (!form.account.trim()) return ElMessage.error('子账号不能为空')
  if (!form.roleId) return ElMessage.error('角色不能为空（无角色不得建子账号）')
  if (editingAccount.value === null) {
    if (subAccounts.value.some((s) => s.account === form.account.trim())) {
      return ElMessage.error('子账号已存在')
    }
    subAccounts.value.push({ ...form, account: form.account.trim() })
    ElMessage.success('子账号已创建')
  } else {
    const original = subAccounts.value.find((s) => s.account === editingAccount.value)
    if (original) Object.assign(original, { ...form })
    ElMessage.success('子账号已保存')
  }
  dialogVisible.value = false
}

/** 子账号密码重置在 OMS 系统设置 → 账号管理（§8.3）；验证码发主账号手机 */
async function resetPassword(row: SubAccountRecord) {
  await ElMessageBox.confirm(
    `确认重置子账号 ${row.account} 的密码？验证码将发送到主账号手机。`,
    '重置密码',
    { type: 'warning' },
  )
  ElMessage.success(`子账号 ${row.account} 密码已重置（Mock）`)
}

const roleSummary = computed(() =>
  roles.value.map((r) => ({
    role: r,
    canOrder: omsRoleCanCreate(r, 'inbound') || omsRoleCanCreate(r, 'outbound'),
    permissionCount: r.permissions.includes('*') ? '全部' : String(r.permissions.length),
  })),
)
</script>

<template>
  <div>
    <h2 class="page-title">账号管理</h2>
    <el-tabs v-model="activeTab" data-testid="oms-accounts-tabs">
      <el-tab-pane label="子账号" name="accounts" data-testid="oms-accounts-tab-accounts">
        <div class="toolbar">
          <el-button type="primary" data-testid="oms-accounts-create" @click="openCreate"
            >新建子账号</el-button
          >
        </div>
        <el-table :data="subAccounts" border data-testid="oms-accounts-table">
          <el-table-column prop="account" label="账号" width="150" />
          <el-table-column prop="name" label="姓名" min-width="150" />
          <el-table-column label="角色" width="160">
            <template #default="{ row }">{{ roleName(row.roleId) }}</template>
          </el-table-column>
          <el-table-column label="可下单" width="90">
            <template #default="{ row }">
              <el-tag :type="canOrder(row.roleId) ? 'success' : 'info'">
                {{ canOrder(row.roleId) ? '可' : '不可' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="仓库数据范围" min-width="190">
            <template #default="{ row }">{{ scopeText(row.warehouseScope) }}</template>
          </el-table-column>
          <el-table-column prop="email" label="本人邮箱" min-width="180" />
          <el-table-column prop="phone" label="本人电话" width="130" />
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <el-tag :type="row.status === '启用' ? 'success' : 'info'">{{ row.status }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="160">
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                :data-testid="`oms-accounts-row-edit-${row.account}`"
                @click="openEdit(row)"
                >编辑</el-button
              >
              <el-button
                link
                type="primary"
                :data-testid="`oms-accounts-row-reset-password-${row.account}`"
                @click="resetPassword(row)"
                >重置密码</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          下单能力随角色走（F13 定案
          A）：角色含仓储服务创建权限即可下单；仓库范围只收窄数据口径，不影响可用 SKU
          与账号资产等客户级口径（规格 §8.2）。
        </p>
      </el-tab-pane>

      <el-tab-pane label="角色管理" name="roles" data-testid="oms-accounts-tab-roles">
        <el-table :data="roleSummary" border data-testid="oms-accounts-roles-table">
          <el-table-column label="角色名称" min-width="170">
            <template #default="{ row }">{{ row.role.name }}</template>
          </el-table-column>
          <el-table-column label="权限项数" width="110">
            <template #default="{ row }">{{ row.permissionCount }}</template>
          </el-table-column>
          <el-table-column label="仓储服务创建权" width="150">
            <template #default="{ row }">
              <el-tag :type="row.canOrder ? 'success' : 'info'">
                {{ row.canOrder ? '已授予（可下单）' : '未授予' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="权限码" min-width="320">
            <template #default="{ row }">
              <span class="codes">{{ row.role.permissions.join('、') }}</span>
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          角色定菜单与按钮权限；无权限菜单不渲染（非置灰），服务端另做接口校验（规格 §8.2）。
        </p>
      </el-tab-pane>
    </el-tabs>

    <el-dialog
      v-model="dialogVisible"
      :title="editingAccount === null ? '新建子账号' : '编辑子账号'"
      width="560px"
      data-testid="oms-accounts-dialog"
    >
      <el-form :model="form" label-width="100px">
        <el-form-item label="账号">
          <el-input
            v-model="form.account"
            :disabled="editingAccount !== null"
            data-testid="oms-accounts-account-input"
          />
        </el-form-item>
        <el-form-item label="姓名">
          <el-input v-model="form.name" data-testid="oms-accounts-name-input" />
        </el-form-item>
        <el-form-item label="本人邮箱">
          <el-input v-model="form.email" data-testid="oms-accounts-email-input" />
        </el-form-item>
        <el-form-item label="本人电话">
          <el-input v-model="form.phone" data-testid="oms-accounts-phone-input" />
        </el-form-item>
        <el-form-item label="角色">
          <el-select
            v-model="form.roleId"
            class="full-width"
            data-testid="oms-accounts-role-select"
          >
            <el-option v-for="r in roles" :key="r.id" :label="r.name" :value="r.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="仓库范围">
          <el-select
            v-model="form.warehouseScope"
            multiple
            class="full-width"
            placeholder="不选 = 全部仓库"
            data-testid="oms-accounts-warehouse-scope-select"
          >
            <el-option
              v-for="w in warehouseOptions"
              :key="w.code"
              :label="`${w.name}（${w.code}）`"
              :value="w.code"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="form.status" data-testid="oms-accounts-status-select">
            <el-option label="启用" value="启用" />
            <el-option label="停用" value="停用" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button data-testid="oms-accounts-dialog-cancel" @click="dialogVisible = false"
          >取消</el-button
        >
        <el-button type="primary" data-testid="oms-accounts-dialog-confirm" @click="saveSubAccount"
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
.codes {
  font-size: 12px;
  color: #606266;
  word-break: break-all;
}
.full-width {
  width: 100%;
}
</style>
