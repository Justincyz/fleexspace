<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  ApiError,
  createOmsRole,
  createOmsSubAccount,
  getApiClient,
  getOmsAccount,
  getOmsPermissionTree,
  isRealApiMode,
  listOmsAccounts,
  listOmsBusinessWarehouses,
  listOmsRoles,
  MOCK_OMS_ROLES,
  MOCK_SUB_ACCOUNTS,
  MOCK_WAREHOUSE_RECORDS,
  OMS_PERMISSION_TREE,
  omsRoleCanCreate,
  resetOmsSubAccountPassword,
  setOmsSubAccountStatus,
  setOmsSubAccountWarehouseScope,
  updateOmsRole,
  type MenuNode,
  type OmsAccountDto,
  type OmsPermissionNodeDto,
  type OmsRole,
  type OmsRoleDto,
  type SubAccountRecord,
  pageErrorText,
  createDirtyTracker,
} from '@fleex/shared'
import {
  useDirtyDialogClose,
  useDirtyFormDialog,
  useDirtyLeaveGuard,
  useRequestSeq,
} from '@fleex/ui-shell'
import { session } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealAllSeq = useRequestSeq()
const openRealDetailSeq = useRequestSeq()

const props = defineProps<{ tab?: 'accounts' | 'roles' }>()
const activeTab = ref(props.tab ?? 'accounts')

/**
 * 账号管理（账号簇前端接线包 2026-12-08，契约 OMS v1.0.12 新增面）：
 * real 模式接真实端点——子账号列表/详情/新建/重置密码/仓库范围/启停与
 * 角色列表/新建/改名改权，权限树数据源 = GET /api/oms/permissions/tree
 * （348 节点，勾选集按节点 code 原样落存、不级联展开，与服务层口径一致）。
 * 管理面为客户管理员专属：子账号操作员整页收起管理 UI 并明示口径，
 * 服务端 403 FORBIDDEN 文案另以错误区原文透出（双通道，不预拦截改写）。
 * mock 模式沿既有种子 + 本地规则（角色权限为前端语义码、权限树为语义树）。
 */
const realMode = isRealApiMode()
const operatorAccount = computed(() => session.result?.profile.account ?? '')
const isAdmin = computed(() => session.result?.profile.accountType !== 'customer_sub')

// ===========================================================================
// mock 模式（既有口径不变）
// ===========================================================================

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

// 深挖九轮：子账号编辑弹窗脏守卫；D-97-01 扩 real 新建弹窗（此前仅 mock 分支）
const createVisible = ref(false)
const createError = ref('')
const createForm = reactive({
  account: '',
  password: '',
  roleId: null as number | null,
  email: '',
  phone: '',
  scopeAll: true,
  warehouseIds: [] as number[],
})
const accountDirtyTracker = createDirtyTracker(form)
const realCreateDirtyTracker = createDirtyTracker(createForm)
const isAccountDialogDirty = () => accountDirtyTracker.isDirty(form)
const isRealCreateDialogDirty = () => realCreateDirtyTracker.isDirty(createForm)
useDirtyLeaveGuard(
  () =>
    (dialogVisible.value && isAccountDialogDirty()) ||
    (createVisible.value && isRealCreateDialogDirty()),
  'oms-accounts-dirty-leave-dialog',
)
// 深挖二十四轮：关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定
const {
  beforeClose: accountBeforeClose,
  saving: accountSaving,
  runSaving: runAccountSaving,
  requestClose: requestCloseAccount,
} = useDirtyDialogClose(isAccountDialogDirty, 'oms-accounts-dirty-close-dialog')
const {
  beforeClose: realCreateBeforeClose,
  saving: realCreateSaving,
  runSaving: runRealCreateSaving,
  requestClose: requestCloseRealCreate,
} = useDirtyDialogClose(isRealCreateDialogDirty, 'oms-accounts-create-dirty-close-dialog')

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
  accountDirtyTracker.markClean(form)
}

function openEdit(row: SubAccountRecord) {
  editingAccount.value = row.account
  Object.assign(form, { ...row, warehouseScope: [...row.warehouseScope] })
  dialogVisible.value = true
  accountDirtyTracker.markClean(form)
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveSubAccount() {
  await runAccountSaving(async () => {
    await saveSubAccountInner()
  })
}
function saveSubAccountInner() {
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
  try {
    await confirmBox(
      `确认重置子账号 ${row.account} 的密码？验证码将发送到主账号手机。`,
      '重置密码',
      {
        testId: 'oms-accounts-reset-password-dialog',
        type: 'warning',
      },
    )
  } catch {
    return // 深挖十七轮：取消不重置、无未处理 reject（与 OMP 客户重置同口径）
  }
  ElMessage.success(`子账号 ${row.account} 密码已重置（Mock）`)
}

const roleSummary = computed(() =>
  roles.value.map((r) => ({
    role: r,
    canOrder: omsRoleCanCreate(r, 'inbound') || omsRoleCanCreate(r, 'outbound'),
    permissionCount: r.permissions.includes('*') ? '全部' : String(r.permissions.length),
  })),
)

// --- mock 角色新建 / 编辑（语义权限树勾选） -------------------------------------
interface MockTreeNode {
  code: string
  label: string
  children: MockTreeNode[]
}

function toMockTree(nodes: MenuNode[]): MockTreeNode[] {
  return nodes.map((n) => ({
    code: n.code,
    label: n.title,
    children: n.children ? toMockTree(n.children) : [],
  }))
}
const mockTreeData = toMockTree(OMS_PERMISSION_TREE)
const mockTreeCodes: string[] = []
;(function collect(nodes: MockTreeNode[]) {
  for (const n of nodes) {
    mockTreeCodes.push(n.code)
    collect(n.children)
  }
})(mockTreeData)

const mockRoleDialogVisible = ref(false)
const mockRoleEditingId = ref<string | null>(null)
const mockRoleForm = reactive({ name: '' })
const mockRoleChecked = ref<string[]>([])

// 深挖二十二轮：角色弹窗脏守卫（mock/real 两模式互斥，一条守卫 OR 合一，
// 注册在 real 角色面声明之后）——快照 {name, checked 排序} 防勾选换序假脏
const mockRoleDirtyTracker = createDirtyTracker<unknown>(null)
function mockRoleSnapshot() {
  return { name: mockRoleForm.name, checked: [...mockRoleChecked.value].sort() }
}

function openMockRoleCreate() {
  mockRoleEditingId.value = null
  mockRoleForm.name = ''
  mockRoleChecked.value = []
  mockRoleDialogVisible.value = true
  mockRoleDirtyTracker.markClean(mockRoleSnapshot())
}

function openMockRoleEdit(role: OmsRole) {
  mockRoleEditingId.value = role.id
  mockRoleForm.name = role.name
  mockRoleChecked.value = role.permissions.includes('*')
    ? [...mockTreeCodes]
    : [...role.permissions]
  mockRoleDialogVisible.value = true
  // '*' 展开全码后的勾选集为基线（展开本身不算修改）
  mockRoleDirtyTracker.markClean(mockRoleSnapshot())
}

/** el-tree 勾选事件：checkedKeys 即当前勾选集（check-strictly 下不级联） */
function onMockTreeCheck(_node: unknown, state: { checkedKeys: (string | number)[] }) {
  mockRoleChecked.value = state.checkedKeys.map(String)
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveMockRole() {
  await runMockRoleSaving(async () => {
    await saveMockRoleInner()
  })
}
function saveMockRoleInner() {
  if (!mockRoleForm.name.trim()) return ElMessage.error('角色名称不能为空')
  if (mockRoleEditingId.value === null) {
    roles.value.push({
      id: `or-${Date.now().toString(36)}`,
      name: mockRoleForm.name.trim(),
      permissions: [...mockRoleChecked.value],
    })
    ElMessage.success('角色已创建')
  } else {
    const original = roleOf(mockRoleEditingId.value)
    if (original) {
      original.name = mockRoleForm.name.trim()
      original.permissions = [...mockRoleChecked.value]
    }
    ElMessage.success('角色已保存')
  }
  mockRoleDialogVisible.value = false
}

// ===========================================================================
// real 模式（契约 OMS v1.0.12 新增面）
// ===========================================================================

const realRoles = ref<OmsRoleDto[]>([])
const realAccounts = ref<OmsAccountDto[]>([])
const permNodes = ref<OmsPermissionNodeDto[]>([])
const businessWarehouses = ref<{ id: number; code: string; name: string }[]>([])
const pageError = ref('')
const forbiddenMessage = ref('')

interface CatalogTreeNode {
  code: string
  label: string
  children: CatalogTreeNode[]
}

/** 扁平目录节点（parentCode 挂接）→ el-tree 层级数据，勾选/回显按节点 code 对齐 */
const catalogTreeData = computed<CatalogTreeNode[]>(() => {
  const byCode = new Map<string, CatalogTreeNode>()
  for (const node of permNodes.value) {
    byCode.set(node.code, { code: node.code, label: `${node.name}（${node.code}）`, children: [] })
  }
  const roots: CatalogTreeNode[] = []
  for (const node of permNodes.value) {
    const entry = byCode.get(node.code)
    if (!entry) continue
    const parent = node.parentCode ? byCode.get(node.parentCode) : undefined
    if (parent) parent.children.push(entry)
    else roots.push(entry)
  }
  return roots
})

function realRoleName(id: number | null): string {
  if (id === null) return '—'
  return realRoles.value.find((r) => r.id === id)?.name ?? `ID:${id}`
}

function realScopeText(row: OmsAccountDto): string {
  if (row.warehouseScopeAll) return '全部仓库'
  if (!row.warehouseIds.length) return '未设置（无可用仓）'
  return row.warehouseIds
    .map((id) => businessWarehouses.value.find((w) => w.id === id)?.code ?? `ID:${id}`)
    .join('、')
}

function apiFail(error: unknown, target: 'page' | 'dialog'): string {
  const text = pageErrorText(error)
  if (target === 'page') pageError.value = text
  return text
}

async function loadRealAll() {
  const isCurrentLoadRealAll = loadRealAllSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  pageError.value = ''
  forbiddenMessage.value = ''
  // 深挖三十轮：四面分面——目录（权限树/业务仓库）失败不灭账号/角色列表，
  // 成功面照常赋值，失败面独立明示（403 仍走 forbidden 区）
  const client = getApiClient()
  const errors: string[] = []
  const collect = (label: string) => (error: unknown) => {
    if (error instanceof ApiError && error.status === 403 && !forbiddenMessage.value) {
      forbiddenMessage.value = error.message
    } else {
      errors.push(`${label}加载失败：${pageErrorText(error)}`)
    }
    return null
  }
  const [roleRows, accountRows, tree, warehouses] = await Promise.all([
    listOmsRoles(client, operatorAccount.value).catch(collect('角色列表')),
    listOmsAccounts(client, operatorAccount.value).catch(collect('子账号列表')),
    getOmsPermissionTree(client).catch(collect('权限树目录')),
    listOmsBusinessWarehouses(client).catch(collect('业务仓库目录')),
  ])
  if (!isCurrentLoadRealAll()) return
  if (roleRows) realRoles.value = roleRows
  if (accountRows) realAccounts.value = accountRows
  if (tree) permNodes.value = tree.nodes
  if (warehouses) businessWarehouses.value = warehouses
  if (errors.length) pageError.value = errors.join('；')
}

onMounted(() => {
  if (realMode && isAdmin.value) void loadRealAll()
})

// --- real 子账号新建 ------------------------------------------------------------

function openRealCreate() {
  Object.assign(createForm, {
    account: '',
    password: '',
    roleId: null,
    email: '',
    phone: '',
    scopeAll: true,
    warehouseIds: [],
  })
  createError.value = ''
  createVisible.value = true
  realCreateDirtyTracker.markClean(createForm)
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitRealCreate() {
  await runRealCreateSaving(async () => {
    await submitRealCreateInner()
  })
}
async function submitRealCreateInner() {
  createError.value = ''
  try {
    // 角色未选时不做前端预拦截：如实以 omsRoleId=null 提交，
    // 后端 400 ROLE_REQUIRED「角色不能为空」定案原文落弹窗错误区（TC-WP01-003）。
    await createOmsSubAccount(getApiClient(), operatorAccount.value, {
      account: createForm.account.trim(),
      ['password']: createForm.password,
      omsRoleId: createForm.roleId,
      email: createForm.email.trim() || null,
      phone: createForm.phone.trim() || null,
      warehouseScopeAll: createForm.scopeAll,
      warehouseIds: createForm.scopeAll ? null : createForm.warehouseIds,
    })
    ElMessage.success(`子账号 ${createForm.account.trim()} 已创建`)
    createVisible.value = false
    await loadRealAll()
  } catch (error) {
    createError.value = apiFail(error, 'dialog')
  }
}

// --- real 子账号详情 ------------------------------------------------------------
const detailVisible = ref(false)
const detailRow = ref<OmsAccountDto | null>(null)
const detailError = ref('')

async function openRealDetail(row: OmsAccountDto) {
  const isCurrentOpenRealDetail = openRealDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  detailError.value = ''
  detailRow.value = row
  detailVisible.value = true
  try {
    detailRow.value = await getOmsAccount(getApiClient(), operatorAccount.value, row.account)
    if (!isCurrentOpenRealDetail()) return
  } catch (error) {
    if (!isCurrentOpenRealDetail()) return
    detailError.value = apiFail(error, 'dialog')
  }
}

// --- real 子账号重置密码 ----------------------------------------------------------
const resetVisible = ref(false)
const resetTarget = ref('')
const resetError = ref('')
const resetForm = reactive({ newPassword: '' })
// 深挖二十六轮：重置密码弹窗脏守卫（snapshot 排除 visible/error/target）
const {
  markClean: markResetClean,
  onClosed: onResetClosed,
  beforeClose: resetBeforeClose,
  saving: resetSaving,
  runSaving: runResetSaving,
  requestClose: requestCloseReset,
} = useDirtyFormDialog(() => (resetVisible.value ? { newPassword: resetForm.newPassword } : null), {
  leave: 'oms-accounts-reset-dirty-leave-dialog',
  close: 'oms-accounts-reset-dirty-close-dialog',
})

function openRealReset(row: OmsAccountDto) {
  resetTarget.value = row.account
  resetForm.newPassword = ''
  resetError.value = ''
  resetVisible.value = true
  markResetClean()
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitRealReset() {
  await runResetSaving(async () => {
    await submitRealResetInner()
  })
}
async function submitRealResetInner() {
  resetError.value = ''
  try {
    await resetOmsSubAccountPassword(
      getApiClient(),
      operatorAccount.value,
      resetTarget.value,
      resetForm.newPassword,
    )
    ElMessage.success(
      `子账号 ${resetTarget.value} 密码已重置（下次登录须走强制改密 → 新设备二次验证链）`,
    )
    markResetClean()
    resetVisible.value = false
    await loadRealAll()
  } catch (error) {
    resetError.value = apiFail(error, 'dialog')
  }
}

// --- real 子账号仓库范围 ------------------------------------------------------------
const scopeVisible = ref(false)
const scopeTarget = ref('')
const scopeError = ref('')
const scopeForm = reactive({ scopeAll: true, warehouseIds: [] as number[] })
// 深挖二十六轮：仓库数据范围弹窗脏守卫（snapshot 排除 visible/error/target/选项源）
const {
  markClean: markScopeClean,
  onClosed: onScopeClosed,
  beforeClose: scopeBeforeClose,
  saving: scopeSaving,
  runSaving: runScopeSaving,
  requestClose: requestCloseScope,
} = useDirtyFormDialog(
  () =>
    scopeVisible.value
      ? { scopeAll: scopeForm.scopeAll, warehouseIds: [...scopeForm.warehouseIds] }
      : null,
  {
    leave: 'oms-accounts-scope-dirty-leave-dialog',
    close: 'oms-accounts-scope-dirty-close-dialog',
  },
)

function openRealScope(row: OmsAccountDto) {
  scopeTarget.value = row.account
  scopeForm.scopeAll = row.warehouseScopeAll
  scopeForm.warehouseIds = [...row.warehouseIds]
  scopeError.value = ''
  scopeVisible.value = true
  markScopeClean()
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitRealScope() {
  await runScopeSaving(async () => {
    await submitRealScopeInner()
  })
}
async function submitRealScopeInner() {
  scopeError.value = ''
  try {
    await setOmsSubAccountWarehouseScope(getApiClient(), operatorAccount.value, scopeTarget.value, {
      scopeAll: scopeForm.scopeAll,
      warehouseIds: scopeForm.scopeAll ? null : scopeForm.warehouseIds,
    })
    ElMessage.success(`子账号 ${scopeTarget.value} 仓库数据范围已更新`)
    markScopeClean()
    scopeVisible.value = false
    await loadRealAll()
  } catch (error) {
    scopeError.value = apiFail(error, 'dialog')
  }
}

// --- real 子账号启停 ---------------------------------------------------------------
async function toggleRealStatus(row: OmsAccountDto) {
  const toEnabled = !row.enabled
  try {
    await confirmBox(
      `确认${toEnabled ? '启用' : '停用'}子账号 ${row.account}？${toEnabled ? '' : '停用即失效：其会话下一次请求即被拒绝。'}`,
      toEnabled ? '启用子账号' : '停用子账号',
      { testId: 'oms-accounts-toggle-status-dialog', type: 'warning' },
    )
  } catch {
    return
  }
  try {
    await setOmsSubAccountStatus(getApiClient(), operatorAccount.value, row.account, toEnabled)
    ElMessage.success(`子账号 ${row.account} 已${toEnabled ? '启用' : '停用'}`)
    await loadRealAll()
  } catch (error) {
    apiFail(error, 'page')
    ElMessage.error(pageError.value)
  }
}

// --- real 角色新建 / 改名改权 ---------------------------------------------------------
const roleDialogVisible = ref(false)
const roleEditingId = ref<number | null>(null)
const roleError = ref('')
const roleForm = reactive({ name: '' })
const roleChecked = ref<string[]>([])
const roleOriginal = ref<{ name: string; permissions: string[] } | null>(null)

const realRoleDirtyTracker = createDirtyTracker<unknown>(null)
function realRoleSnapshot() {
  return { name: roleForm.name, checked: [...roleChecked.value].sort() }
}
const isMockRoleDialogDirty = () => mockRoleDirtyTracker.isDirty(mockRoleSnapshot())
const isRealRoleDialogDirty = () => realRoleDirtyTracker.isDirty(realRoleSnapshot())
useDirtyLeaveGuard(
  () =>
    (mockRoleDialogVisible.value && isMockRoleDialogDirty()) ||
    (roleDialogVisible.value && isRealRoleDialogDirty()),
  'oms-roles-dirty-leave-dialog',
)
// 深挖二十四轮：关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定
const {
  beforeClose: mockRoleBeforeClose,
  saving: mockRoleSaving,
  runSaving: runMockRoleSaving,
  requestClose: requestCloseMockRole,
} = useDirtyDialogClose(isMockRoleDialogDirty, 'oms-roles-dirty-close-dialog')
const {
  beforeClose: realRoleBeforeClose,
  saving: realRoleSaving,
  runSaving: runRealRoleSaving,
  requestClose: requestCloseRealRole,
} = useDirtyDialogClose(isRealRoleDialogDirty, 'oms-roles-real-dirty-close-dialog')

function openRealRoleCreate() {
  roleEditingId.value = null
  roleOriginal.value = null
  roleForm.name = ''
  roleChecked.value = []
  roleError.value = ''
  roleDialogVisible.value = true
  realRoleDirtyTracker.markClean(realRoleSnapshot())
}

function openRealRoleEdit(role: OmsRoleDto) {
  roleEditingId.value = role.id
  roleOriginal.value = { name: role.name, permissions: [...role.menuPermissions] }
  roleForm.name = role.name
  roleChecked.value = [...role.menuPermissions]
  roleError.value = ''
  roleDialogVisible.value = true
  realRoleDirtyTracker.markClean(realRoleSnapshot())
}

/** el-tree 勾选事件：checkedKeys 即当前勾选集（check-strictly 下不级联展开） */
function onCatalogTreeCheck(_node: unknown, state: { checkedKeys: (string | number)[] }) {
  roleChecked.value = state.checkedKeys.map(String)
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitRealRole() {
  await runRealRoleSaving(async () => {
    await submitRealRoleInner()
  })
}
async function submitRealRoleInner() {
  roleError.value = ''
  const checkedSorted = [...roleChecked.value].sort()
  try {
    if (roleEditingId.value === null) {
      await createOmsRole(getApiClient(), operatorAccount.value, {
        name: roleForm.name.trim(),
        menuPermissions: checkedSorted,
      })
      ElMessage.success('角色已创建')
    } else {
      // null = 不改该项（契约 OmsRoleUpdate 口径）：仅下发实际变更的字段
      const original = roleOriginal.value
      const nameChanged = original !== null && roleForm.name.trim() !== original.name
      const permsChanged =
        original !== null &&
        JSON.stringify(checkedSorted) !== JSON.stringify([...original.permissions].sort())
      await updateOmsRole(getApiClient(), operatorAccount.value, roleEditingId.value, {
        name: nameChanged ? roleForm.name.trim() : null,
        menuPermissions: permsChanged ? checkedSorted : null,
      })
      ElMessage.success('角色已保存')
    }
    roleDialogVisible.value = false
    await loadRealAll()
  } catch (error) {
    roleError.value = apiFail(error, 'dialog')
  }
}
</script>

<template>
  <div>
    <h2 class="page-title">账号管理</h2>

    <!-- 子账号操作员：管理面收起（管理员专属口径），仅呈现说明与服务端原文通道 -->
    <template v-if="!isAdmin">
      <el-alert
        type="warning"
        show-icon
        :closable="false"
        data-testid="oms-accounts-forbidden"
        title="账号与角色管理为客户管理员专属：子账号操作员不可见管理面（服务端对管理动作一律回 403 FORBIDDEN）。"
      />
      <p class="note">如需调整子账号或角色，请联系本客户管理员账号操作；本人信息见「个人中心」。</p>
    </template>

    <template v-else>
      <el-alert
        v-if="realMode && forbiddenMessage"
        :title="forbiddenMessage"
        type="error"
        show-icon
        class="page-alert"
        data-testid="oms-accounts-forbidden"
      />
      <el-alert
        v-if="realMode && pageError"
        :title="pageError"
        type="error"
        show-icon
        class="page-alert"
        data-testid="oms-accounts-real-error"
        @close="pageError = ''"
      />
      <el-tabs v-model="activeTab" data-testid="oms-accounts-tabs">
        <el-tab-pane label="子账号" name="accounts" data-testid="oms-accounts-tab-accounts">
          <!-- real 模式子账号面 -->
          <template v-if="realMode">
            <div class="toolbar">
              <el-button
                type="primary"
                data-testid="oms-accounts-real-create"
                @click="openRealCreate"
                >新建子账号</el-button
              >
            </div>
            <el-table :data="realAccounts" border data-testid="oms-accounts-real-table">
              <el-table-column prop="account" label="账号" width="150" />
              <el-table-column label="类型" width="90">
                <template #default="{ row }">
                  {{ row.type === 'ADMIN' ? '管理员' : '子账号' }}
                </template>
              </el-table-column>
              <el-table-column label="角色" width="160">
                <template #default="{ row }">
                  {{ row.type === 'ADMIN' ? '—（管理员全量）' : realRoleName(row.omsRoleId) }}
                </template>
              </el-table-column>
              <el-table-column label="仓库数据范围" min-width="190">
                <template #default="{ row }">{{ realScopeText(row) }}</template>
              </el-table-column>
              <el-table-column prop="email" label="本人邮箱" min-width="180" />
              <el-table-column prop="phone" label="本人电话" width="130" />
              <el-table-column label="强制改密" width="90">
                <template #default="{ row }">
                  <el-tag v-if="row.mustChangePassword" type="warning">待改密</el-tag>
                  <span v-else>—</span>
                </template>
              </el-table-column>
              <el-table-column label="状态" width="90">
                <template #default="{ row }">
                  <el-tag :type="row.enabled ? 'success' : 'info'">
                    {{ row.enabled ? '启用' : '停用' }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="250">
                <template #default="{ row }">
                  <el-button
                    link
                    type="primary"
                    :data-testid="`oms-accounts-real-row-detail-${row.account}`"
                    @click="openRealDetail(row)"
                    >详情</el-button
                  >
                  <template v-if="row.type !== 'ADMIN'">
                    <el-button
                      link
                      type="primary"
                      :data-testid="`oms-accounts-real-row-reset-${row.account}`"
                      @click="openRealReset(row)"
                      >重置密码</el-button
                    >
                    <el-button
                      link
                      type="primary"
                      :data-testid="`oms-accounts-real-row-scope-${row.account}`"
                      @click="openRealScope(row)"
                      >仓库范围</el-button
                    >
                    <el-button
                      link
                      :type="row.enabled ? 'danger' : 'primary'"
                      :data-testid="`oms-accounts-real-row-status-${row.account}`"
                      @click="toggleRealStatus(row)"
                      >{{ row.enabled ? '停用' : '启用' }}</el-button
                    >
                  </template>
                </template>
              </el-table-column>
            </el-table>
            <p class="note">
              管理范围恒为本客户：他客户账号按不存在处理（404）；管理员账号不在此停用 （客户启停走
              OMP 客户状态流转）。
            </p>
          </template>
          <!-- mock 模式子账号面（既有口径） -->
          <template v-else>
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
                  <el-tag :type="row.status === '启用' ? 'success' : 'info'">{{
                    row.status
                  }}</el-tag>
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
          </template>
        </el-tab-pane>

        <el-tab-pane label="角色管理" name="roles" data-testid="oms-accounts-tab-roles">
          <!-- real 模式角色面 -->
          <template v-if="realMode">
            <div class="toolbar">
              <el-button
                type="primary"
                data-testid="oms-roles-real-create"
                @click="openRealRoleCreate"
                >新建角色</el-button
              >
            </div>
            <el-table :data="realRoles" border data-testid="oms-roles-real-table">
              <el-table-column prop="name" label="角色名称" min-width="170" />
              <el-table-column label="权限项数" width="110">
                <template #default="{ row }">{{ row.menuPermissions.length }}</template>
              </el-table-column>
              <el-table-column label="权限码（目录节点）" min-width="320">
                <template #default="{ row }">
                  <span class="codes">{{ row.menuPermissions.join('、') }}</span>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="90">
                <template #default="{ row }">
                  <el-button
                    link
                    type="primary"
                    :data-testid="`oms-roles-real-row-edit-${row.id}`"
                    @click="openRealRoleEdit(row)"
                    >编辑</el-button
                  >
                </template>
              </el-table-column>
            </el-table>
            <p class="note">
              角色权限以 OMS 权限目录节点码落存（348 节点），勾选集原样保存、不级联展开；
              无权限菜单不渲染（非置灰），服务端另做接口校验（规格 §8.2）。
            </p>
          </template>
          <!-- mock 模式角色面（既有口径 + 本地新建/编辑） -->
          <template v-else>
            <div class="toolbar">
              <el-button
                type="primary"
                data-testid="oms-accounts-roles-create"
                @click="openMockRoleCreate"
                >新建角色</el-button
              >
            </div>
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
              <el-table-column label="操作" width="90">
                <template #default="{ row }">
                  <el-button
                    link
                    type="primary"
                    :data-testid="`oms-accounts-roles-row-edit-${row.role.id}`"
                    @click="openMockRoleEdit(row.role)"
                    >编辑</el-button
                  >
                </template>
              </el-table-column>
            </el-table>
            <p class="note">
              角色定菜单与按钮权限；无权限菜单不渲染（非置灰），服务端另做接口校验（规格 §8.2）。
            </p>
          </template>
        </el-tab-pane>
      </el-tabs>
    </template>

    <!-- mock 子账号新建 / 编辑弹窗（既有） -->
    <el-dialog
      v-model="dialogVisible"
      :title="editingAccount === null ? '新建子账号' : '编辑子账号'"
      width="560px"
      data-testid="oms-accounts-dialog"
      :before-close="accountBeforeClose"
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
        <el-button
          data-testid="oms-accounts-dialog-cancel"
          @click="requestCloseAccount(() => (dialogVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-accounts-dialog-confirm"
          :loading="accountSaving"
          :disabled="accountSaving"
          @click="saveSubAccount"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <!-- mock 角色新建 / 编辑弹窗 -->
    <el-dialog
      v-model="mockRoleDialogVisible"
      :title="mockRoleEditingId === null ? '新建角色' : '编辑角色'"
      width="560px"
      data-testid="oms-roles-dialog"
      :before-close="mockRoleBeforeClose"
    >
      <el-form :model="mockRoleForm" label-width="100px">
        <el-form-item label="角色名称">
          <el-input v-model="mockRoleForm.name" data-testid="oms-roles-name-input" />
        </el-form-item>
        <el-form-item label="权限">
          <el-tree
            :data="mockTreeData"
            node-key="code"
            show-checkbox
            check-strictly
            :default-checked-keys="mockRoleChecked"
            data-testid="oms-roles-tree"
            @check="onMockTreeCheck"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="oms-roles-dialog-cancel"
          @click="requestCloseMockRole(() => (mockRoleDialogVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-roles-dialog-confirm"
          :loading="mockRoleSaving"
          :disabled="mockRoleSaving"
          @click="saveMockRole"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <!-- real 子账号新建弹窗 -->
    <el-dialog
      v-model="createVisible"
      title="新建子账号"
      width="560px"
      data-testid="oms-accounts-create-dialog"
      :before-close="realCreateBeforeClose"
    >
      <el-alert
        v-if="createError"
        :title="createError"
        type="error"
        show-icon
        class="dialog-alert"
        data-testid="oms-accounts-create-error"
        @close="createError = ''"
      />
      <el-form :model="createForm" label-width="100px">
        <el-form-item label="账号">
          <el-input v-model="createForm.account" data-testid="oms-accounts-create-account-input" />
        </el-form-item>
        <el-form-item label="初始密码">
          <el-input
            v-model="createForm.password"
            type="password"
            show-password
            data-testid="oms-accounts-create-password-input"
          />
        </el-form-item>
        <el-form-item label="角色">
          <el-select
            v-model="createForm.roleId"
            class="full-width"
            clearable
            placeholder="请选择角色（必选）"
            data-testid="oms-accounts-create-role-select"
          >
            <el-option v-for="r in realRoles" :key="r.id" :label="r.name" :value="r.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="本人邮箱">
          <el-input v-model="createForm.email" data-testid="oms-accounts-create-email-input" />
        </el-form-item>
        <el-form-item label="本人电话">
          <el-input v-model="createForm.phone" data-testid="oms-accounts-create-phone-input" />
        </el-form-item>
        <el-form-item label="全部仓库">
          <el-switch v-model="createForm.scopeAll" data-testid="oms-accounts-create-scope-all" />
          <span class="hint">开启 = 全部可用仓；关闭后按下选仓库收窄</span>
        </el-form-item>
        <el-form-item v-if="!createForm.scopeAll" label="仓库范围">
          <el-select
            v-model="createForm.warehouseIds"
            multiple
            class="full-width"
            data-testid="oms-accounts-create-warehouses-select"
          >
            <el-option
              v-for="w in businessWarehouses"
              :key="w.id"
              :label="`${w.name}（${w.code}）`"
              :value="w.id"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="oms-accounts-create-cancel"
          @click="requestCloseRealCreate(() => (createVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-accounts-create-confirm"
          :loading="realCreateSaving"
          :disabled="realCreateSaving"
          @click="submitRealCreate"
          >创建</el-button
        >
      </template>
    </el-dialog>

    <!-- real 子账号详情弹窗 -->
    <el-dialog
      v-model="detailVisible"
      :title="`子账号详情 · ${detailRow?.account ?? ''}`"
      width="560px"
      data-testid="oms-accounts-detail-dialog"
    >
      <el-alert
        v-if="detailError"
        :title="detailError"
        type="error"
        show-icon
        class="dialog-alert"
        data-testid="oms-accounts-detail-error"
        @close="detailError = ''"
      />
      <el-descriptions v-if="detailRow" :column="1" border>
        <el-descriptions-item label="账号">{{ detailRow.account }}</el-descriptions-item>
        <el-descriptions-item label="类型">
          {{ detailRow.type === 'ADMIN' ? '管理员' : '子账号' }}
        </el-descriptions-item>
        <el-descriptions-item label="角色">
          {{ detailRow.type === 'ADMIN' ? '—（管理员全量）' : realRoleName(detailRow.omsRoleId) }}
        </el-descriptions-item>
        <el-descriptions-item label="本人邮箱">{{ detailRow.email ?? '—' }}</el-descriptions-item>
        <el-descriptions-item label="本人电话">{{ detailRow.phone ?? '—' }}</el-descriptions-item>
        <el-descriptions-item label="仓库数据范围">
          {{ realScopeText(detailRow) }}
        </el-descriptions-item>
        <el-descriptions-item label="强制改密">
          {{ detailRow.mustChangePassword ? '待改密（下次登录走强制改密链）' : '否' }}
        </el-descriptions-item>
        <el-descriptions-item label="状态">
          {{ detailRow.enabled ? '启用' : '停用' }}
        </el-descriptions-item>
      </el-descriptions>
      <template #footer>
        <el-button data-testid="oms-accounts-detail-close" @click="detailVisible = false"
          >关闭</el-button
        >
      </template>
    </el-dialog>

    <!-- real 子账号重置密码弹窗 -->
    <el-dialog
      v-model="resetVisible"
      :title="`重置密码 · ${resetTarget}`"
      width="480px"
      data-testid="oms-accounts-reset-dialog"
      :before-close="resetBeforeClose"
      @closed="onResetClosed"
    >
      <el-alert
        v-if="resetError"
        :title="resetError"
        type="error"
        show-icon
        class="dialog-alert"
        data-testid="oms-accounts-reset-error"
        @close="resetError = ''"
      />
      <el-form :model="resetForm" label-width="100px">
        <el-form-item label="新密码">
          <el-input
            v-model="resetForm.newPassword"
            type="password"
            show-password
            data-testid="oms-accounts-reset-password-input"
          />
        </el-form-item>
      </el-form>
      <p class="note">重置后该子账号被置强制改密标记，下次登录须先改密并完成新设备二次验证。</p>
      <template #footer>
        <el-button
          data-testid="oms-accounts-reset-cancel"
          @click="requestCloseReset(() => (resetVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-accounts-reset-confirm"
          :loading="resetSaving"
          :disabled="resetSaving"
          @click="submitRealReset"
          >重置</el-button
        >
      </template>
    </el-dialog>

    <!-- real 子账号仓库范围弹窗 -->
    <el-dialog
      v-model="scopeVisible"
      :title="`仓库数据范围 · ${scopeTarget}`"
      width="520px"
      data-testid="oms-accounts-scope-dialog"
      :before-close="scopeBeforeClose"
      @closed="onScopeClosed"
    >
      <el-alert
        v-if="scopeError"
        :title="scopeError"
        type="error"
        show-icon
        class="dialog-alert"
        data-testid="oms-accounts-scope-error"
        @close="scopeError = ''"
      />
      <el-form :model="scopeForm" label-width="100px">
        <el-form-item label="全部仓库">
          <el-switch v-model="scopeForm.scopeAll" data-testid="oms-accounts-scope-all" />
          <span class="hint">开启 = 全部可用仓（scopeAll）</span>
        </el-form-item>
        <el-form-item v-if="!scopeForm.scopeAll" label="仓库范围">
          <el-select
            v-model="scopeForm.warehouseIds"
            multiple
            class="full-width"
            data-testid="oms-accounts-scope-warehouses-select"
          >
            <el-option
              v-for="w in businessWarehouses"
              :key="w.id"
              :label="`${w.name}（${w.code}）`"
              :value="w.id"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <p class="note">仓库范围只改数据口径、不动角色权限（TC-WP01-004 设置腿口径）。</p>
      <template #footer>
        <el-button
          data-testid="oms-accounts-scope-cancel"
          @click="requestCloseScope(() => (scopeVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-accounts-scope-confirm"
          :loading="scopeSaving"
          :disabled="scopeSaving"
          @click="submitRealScope"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <!-- real 角色新建 / 编辑弹窗（权限树 = 权限目录端点） -->
    <el-dialog
      v-model="roleDialogVisible"
      :title="roleEditingId === null ? '新建角色' : '编辑角色'"
      width="620px"
      data-testid="oms-roles-real-dialog"
      :before-close="realRoleBeforeClose"
    >
      <el-alert
        v-if="roleError"
        :title="roleError"
        type="error"
        show-icon
        class="dialog-alert"
        data-testid="oms-roles-real-error"
        @close="roleError = ''"
      />
      <el-form :model="roleForm" label-width="100px">
        <el-form-item label="角色名称">
          <el-input v-model="roleForm.name" data-testid="oms-roles-real-name-input" />
        </el-form-item>
        <el-form-item label="权限">
          <el-tree
            :data="catalogTreeData"
            node-key="code"
            show-checkbox
            check-strictly
            :default-checked-keys="roleChecked"
            data-testid="oms-roles-real-tree"
            @check="onCatalogTreeCheck"
          />
        </el-form-item>
      </el-form>
      <p class="note">勾选集按目录节点 code 原样落存、不自动级联展开（与服务层口径一致）。</p>
      <template #footer>
        <el-button
          data-testid="oms-roles-real-dialog-cancel"
          @click="requestCloseRealRole(() => (roleDialogVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-roles-real-dialog-confirm"
          :loading="realRoleSaving"
          :disabled="realRoleSaving"
          @click="submitRealRole"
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
.codes {
  font-size: 12px;
  color: var(--fs-text-secondary);
  word-break: break-all;
}
.full-width {
  width: 100%;
}
.hint {
  color: var(--fs-text-secondary);
  font-size: 12px;
  margin-left: 8px;
}
.page-alert {
  margin-bottom: 12px;
}
.dialog-alert {
  margin-bottom: 12px;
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

/* OMS 客户自助：费用/余额数字等宽、时间线与状态呈现 */
.tl-step{font-weight:600;color:var(--fs-navy-900)}
.tl-arrow{color:var(--fs-navy-300)}
.anomaly-text{color:var(--fs-exception);font-weight:700}
.secret{font-variant-numeric:tabular-nums;word-break:break-all}
.codes{font-variant-numeric:tabular-nums}
.full-width{width:100%}
</style>
