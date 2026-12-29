<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  canCustomerTransition,
  changeOmpCustomerStatus,
  createOmpCustomer,
  creditLimitFromDto,
  customerFromDto,
  deleteOmpCustomer,
  filterCustomers,
  formatMoney,
  generateCustomerCode,
  getApiClient,
  getMockResponsibilityState,
  isCustomerBindingAdminActor,
  isRealApiMode,
  listBindingsLocal,
  listOmpCustomerCreditLimits,
  listOmpEmployeeCandidates,
  listOmpEmployeeCustomerBindings,
  listOmpWarehouses,
  MOCK_CUSTOMERS,
  MOCK_CUSTOMER_CREDIT_LIMITS,
  MOCK_WAREHOUSE_RECORDS,
  mockResponsibilityActor,
  pageOmpCustomers,
  resetOmpCustomerOmsPassword,
  setCustomerBindingLocal,
  setOmpCustomerCreditLimit,
  setOmpCustomerResponsibleEmployee,
  setOmpCustomerWarningBalance,
  startOmpCustomerSsoLogin,
  updateOmpCustomer,
  upsertCreditLimitLocal,
  type CustomerCreditLimitRecord,
  type CustomerRecord,
  type CustomerResponsibleEmployeeDto,
  type CustomerStatus,
  type EmployeeDto,
  type ResponsibilityActor,
  pageErrorText,
  createDirtyTracker,
  settleFaces,
} from '@fleex/shared'
import {
  useDirtyDialogClose,
  useDirtyFormDialog,
  useDirtyLeaveGuard,
  useRequestSeq,
} from '@fleex/ui-shell'
import { session } from '../session'
import { useMenuGate } from '../menu-gate'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealPageSeq = useRequestSeq()
const loadResponsibilitySeq = useRequestSeq()

/** 高危按钮门扩围（B16④）：删除客户无客户列表节点不呈现 */
const canHighRisk = useMenuGate('omp.customer.list')

/**
 * 客户管理（联调轮）：real 模式列表走服务端分页 GET /api/omp/customers?page=&size=
 * （契约 v1.0.4 分页变体，联调登记项销项）：page 0 起、分页控件接服务端 total；
 * 参数非法 400 等加载失败落页内错误区（omp-customer-error）明示（错误码 + 后端文案）。
 * 工具栏筛选在 real 模式只作用于当前页（服务端筛选未在契约内，不自创参数）；
 * 新建/状态流转/编辑（backend §145 更新端点）real 均走服务端；编辑面只含
 * 资料维与联系方式，授信/预警/限制下单各有专用面，real 编辑禁用不假保存。
 * mock 模式：分页控件对本地全量做本地分页，行为口径与 real 一致。
 */
const realMode = isRealApiMode()
const customers = ref<CustomerRecord[]>(
  realMode ? [] : MOCK_CUSTOMERS.map((c) => ({ ...c, balances: { ...c.balances } })),
)

// --- 分页（real 服务端分页 / mock 本地分页，控件共用） ---------------------------
const currentPage = ref(1)
const pageSize = ref(20)
const serverTotal = ref(0)
const loadError = ref('')

/** real 模式客户元数据（代码 → 数值 ID 与预警余额原始值；计费维护端点寻址与未配置判定用） */
const realMetaByCode = ref<Map<string, { id: number; warningBalance: number | string | null }>>(
  new Map(),
)

async function loadRealPage() {
  const isCurrentLoadRealPage = loadRealPageSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    const page = await pageOmpCustomers(getApiClient(), currentPage.value - 1, pageSize.value)
    if (!isCurrentLoadRealPage()) return
    // 可用仓库 id → 代码回填（编辑保存按代码寻址；目录失败退 ID: 明示不静默）
    // 深挖二十八轮：仓库目录失败落错误区明示，不静默 catch
    let directoryError = ''
    const warehouseCodeById = await listOmpWarehouses(getApiClient())
      .then((warehouses) => {
        // 深挖三十轮：可用仓库选项与列表回填共用服务端目录（不再用 mock 目录）
        realWarehouseOptions.value = warehouses.map((w) => ({ code: w.code, name: w.name }))
        warehouseDirectoryError.value = ''
        return new Map(warehouses.map((w) => [w.id, w.code]))
      })
      .catch((error: unknown) => {
        directoryError = `仓库目录加载失败：${pageErrorText(error)}`
        realWarehouseOptions.value = []
        warehouseDirectoryError.value = directoryError
        return undefined
      })
    if (!isCurrentLoadRealPage()) return
    customers.value = page.items.map((dto) => customerFromDto(dto, warehouseCodeById))
    realMetaByCode.value = new Map(
      page.items.map((dto) => [dto.code, { id: dto.id, warningBalance: dto.warningBalance }]),
    )
    serverTotal.value = page.total
    loadError.value = directoryError
  } catch (error) {
    if (!isCurrentLoadRealPage()) return
    const message = pageErrorText(error)
    loadError.value = `客户列表加载失败：${message}`
    ElMessage.error(loadError.value)
  }
}

onMounted(() => {
  // real 先落客户页再拉绑定分页（绑定按当前页客户 id 覆盖拉取，见 loadResponsibility）
  if (realMode) void loadRealPage().then(() => loadResponsibility())
  else void loadResponsibility()
})

watch([currentPage, pageSize], () => {
  if (realMode) void loadRealPage().then(() => loadResponsibility())
})
/** 深挖三十轮：real 可用仓库选项走服务端目录（与列表回填共用）；目录失败禁用保存+明示 */
const realWarehouseOptions = ref<Array<{ code: string; name: string }>>([])
const warehouseDirectoryError = ref('')
const warehouseOptions = computed(() =>
  realMode
    ? realWarehouseOptions.value
    : MOCK_WAREHOUSE_RECORDS.map((w) => ({ code: w.code, name: w.name })),
)

// --- 负责员工绑定（P0011，契约 OMP v1.0.23） ---------------------------------
/**
 * 责任绑客户不绑单据：一客户至多一负责员工，未绑定为显式状态。
 * real 走绑定清单分页（A7）+ 员工候选专用端点（A8，全量不截断）；mock 走 shared 责任
 * 引擎与员工页同状态。维护权限呈现门控：管理员任意、直属上级改绑下属名下、
 * 本人不得自解绑；后端 403/409 原文为最终判定（双保险）。
 * 绑定辅助加载失败落独立错误区，不阻断客户列表主面。
 */
const mockState = getMockResponsibilityState()
const mockVersion = ref(0)
const bindings = ref<CustomerResponsibleEmployeeDto[]>([])
const bindingError = ref('')
const bindingsLoaded = ref(false)
const realEmployees = ref<EmployeeDto[]>([])
const bindingFilter = reactive({ unboundOnly: false, employeeId: '' as number | '' })

const actor = computed<ResponsibilityActor>(() => {
  if (!realMode) {
    void mockVersion.value
    return mockResponsibilityActor(mockState, session.result?.profile.account)
  }
  const account = session.result?.profile.account ?? ''
  return {
    account,
    employeeId: realEmployees.value.find((e) => e.account === account)?.id ?? null,
    permissions: session.result?.permissions ?? [],
  }
})

interface EmployeeCandidate {
  id: number
  account: string
  name: string
  status: string
  visibleCustomerIds: number[]
  superiorEmployeeId: number | null
}

const employeeCandidates = computed<EmployeeCandidate[]>(() => {
  if (realMode) {
    return realEmployees.value.map((e) => ({
      id: e.id,
      account: e.account,
      name: e.name,
      status: e.status,
      visibleCustomerIds: e.visibleCustomerIds ?? [],
      superiorEmployeeId: e.superiorEmployeeId ?? null,
    }))
  }
  void mockVersion.value
  return mockState.employees.map((e) => ({
    id: e.id,
    account: e.account,
    name: e.name,
    status: e.status,
    visibleCustomerIds: e.visibleCustomerIds,
    superiorEmployeeId: e.superiorEmployeeId,
  }))
})

function customerNumericId(row: CustomerRecord): number | null {
  if (realMode) return realMetaByCode.value.get(row.code)?.id ?? null
  void mockVersion.value
  return mockState.customers.find((c) => c.code === row.code)?.id ?? null
}

function bindingOf(row: CustomerRecord): CustomerResponsibleEmployeeDto | undefined {
  const id = customerNumericId(row)
  if (id !== null) {
    const byId = bindings.value.find((b) => b.customerId === id)
    if (byId) return byId
  }
  return bindings.value.find((b) => b.customerCode === row.code)
}

/**
 * 绑定清单分页消费（盘点 A7，契约 OMP v1.0.33）：逐页拉取（size=200）
 * 直至覆盖当前客户页全部客户 id 或清单耗尽——只为当前页行集供数，
 * 不全量拉取、不假设客户列表与绑定清单同序；mock 筛选作用于本地
 * 全量，逐页拉至 total 耗尽（同分页形状、同语义）。
 */
async function loadBindingPages(): Promise<CustomerResponsibleEmployeeDto[]> {
  const rows: CustomerResponsibleEmployeeDto[] = []
  const wantIds = realMode
    ? new Set(
        customers.value
          .map((row) => realMetaByCode.value.get(row.code)?.id)
          .filter((id): id is number => id !== undefined),
      )
    : null
  for (let page = 0; ; page += 1) {
    let items: CustomerResponsibleEmployeeDto[]
    let total: number
    if (realMode) {
      const result = await listOmpEmployeeCustomerBindings(getApiClient(), { page, size: 200 })
      items = result?.items ?? []
      total = result?.total ?? items.length
    } else {
      const result = listBindingsLocal(mockState, { page, size: 200 })
      if (!result.ok || !result.value) throw new Error(`${pageErrorText(result)}`)
      items = result.value.items
      total = result.value.total
    }
    rows.push(...items)
    if (rows.length >= total || items.length === 0) break
    if (wantIds && [...wantIds].every((id) => rows.some((b) => b.customerId === id))) break
  }
  return rows
}

async function loadResponsibility() {
  const isCurrentLoadResponsibility = loadResponsibilitySeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  bindingError.value = ''
  try {
    if (realMode) {
      // 深挖三十一轮：绑定关系/员工候选分面，候选失败绑定照常呈现
      const {
        values: [bindingRows, candidates],
        errors,
      } = await settleFaces(
        [loadBindingPages(), listOmpEmployeeCandidates(getApiClient())],
        [null, null],
      )
      if (bindingRows) bindings.value = bindingRows
      if (candidates) realEmployees.value = candidates
      if (errors.length) bindingError.value = errors.map((e) => pageErrorText(e)).join('；')
      bindingsLoaded.value = bindingRows !== null
      return
    }
    if (!isCurrentLoadResponsibility()) return
    bindings.value = await loadBindingPages()
    if (!isCurrentLoadResponsibility()) return
    bindingsLoaded.value = true
  } catch (error) {
    if (!isCurrentLoadResponsibility()) return
    bindingError.value = pageErrorText(error)
    bindings.value = []
    bindingsLoaded.value = false
  }
}

/** 维护权限门控（呈现层）：管理员 / 当前负责员工的直属上级；actor 未定位时放行交后端判定 */
function canMaintainBinding(row: CustomerRecord): boolean {
  if (isCustomerBindingAdminActor(actor.value)) return true
  const binding = bindingOf(row)
  if (!binding?.employeeId) return false
  if (actor.value.employeeId === null) return true
  const current = employeeCandidates.value.find((e) => e.id === binding.employeeId)
  return current?.superiorEmployeeId === actor.value.employeeId
}

function isSelfResponsible(row: CustomerRecord): boolean {
  const binding = bindingOf(row)
  return (
    binding?.employeeId !== null &&
    binding?.employeeId !== undefined &&
    actor.value.employeeId !== null &&
    binding.employeeId === actor.value.employeeId
  )
}

const bindingDialog = reactive({
  visible: false,
  customerCode: '',
  customerName: '',
  currentEmployeeId: null as number | null,
  currentText: '',
  warnings: [] as string[],
  targetId: '' as number | '',
  error: '',
  canMaintain: false,
  selfResponsible: false,
})
// 深挖二十六轮：负责员工弹窗脏守卫（只看目标员工，排除 visible/error/警告/权限态）
const {
  markClean: markBindingClean,
  onClosed: onBindingClosed,
  beforeClose: bindingBeforeClose,
  saving: bindingSaving,
  runSaving: runBindingSaving,
  requestClose: requestCloseBinding,
} = useDirtyFormDialog(
  () => (bindingDialog.visible ? { targetId: bindingDialog.targetId } : null),
  {
    leave: 'omp-customer-binding-dirty-leave-dialog',
    close: 'omp-customer-binding-dirty-close-dialog',
  },
)

/** 目标候选：启用且可见客户维可达该客户（空集 = 全部可见） */
const bindingTargetCandidates = computed<EmployeeCandidate[]>(() => {
  const row = customers.value.find((c) => c.code === bindingDialog.customerCode)
  const customerId = row ? customerNumericId(row) : null
  return employeeCandidates.value.filter(
    (e) =>
      e.status === 'ENABLED' &&
      (customerId === null ||
        e.visibleCustomerIds.length === 0 ||
        e.visibleCustomerIds.includes(customerId)),
  )
})

function ensureMockCustomer(row: CustomerRecord): number {
  const existing = mockState.customers.find((c) => c.code === row.code)
  if (existing) return existing.id
  const id = Math.max(0, ...mockState.customers.map((c) => c.id)) + 1
  mockState.customers.push({
    id,
    code: row.code,
    name: row.name,
    status:
      row.status === '可用' ? 'ACTIVE' : row.status === '停用' ? 'DISABLED' : 'PENDING_ACTIVATION',
    usableWarehouseIds: row.usableWarehouses
      .map((code) => mockState.warehouses.find((w) => w.code === code)?.id)
      .filter((v): v is number => v !== undefined),
    deleted: false,
  })
  return id
}

function openBindingDialog(row: CustomerRecord) {
  if (!realMode) ensureMockCustomer(row)
  const binding = bindingOf(row)
  bindingDialog.customerCode = row.code
  bindingDialog.customerName = row.name
  bindingDialog.currentEmployeeId = binding?.employeeId ?? null
  bindingDialog.currentText = binding?.employeeId
    ? `${binding.employeeName ?? ''}（${binding.employeeAccount ?? ''}）`
    : '未绑定'
  bindingDialog.warnings = binding?.warnings ?? []
  bindingDialog.targetId = binding?.employeeId ?? ''
  bindingDialog.error = ''
  bindingDialog.canMaintain = canMaintainBinding(row)
  bindingDialog.selfResponsible = isSelfResponsible(row)
  bindingDialog.visible = true
  markBindingClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitBinding(...args: Parameters<typeof submitBindingInner>) {
  await runBindingSaving(async () => {
    await submitBindingInner(...args)
  })
}
async function submitBindingInner(employeeId: number | null) {
  const row = customers.value.find((c) => c.code === bindingDialog.customerCode)
  if (!row) return
  bindingDialog.error = ''
  try {
    if (realMode) {
      const meta = realMetaByCode.value.get(row.code)
      if (!meta) throw new Error(`未找到客户 ${row.code} 的服务端 ID`)
      const dto = await setOmpCustomerResponsibleEmployee(getApiClient(), meta.id, employeeId)
      bindingDialog.warnings = dto.warnings
    } else {
      const customerId = ensureMockCustomer(row)
      const result = setCustomerBindingLocal(mockState, customerId, employeeId, actor.value)
      if (!result.ok || !result.value) throw new Error(`${pageErrorText(result)}`)
      bindingDialog.warnings = result.value.warnings
      mockVersion.value += 1
    }
    await loadResponsibility()
    markBindingClean()
    bindingDialog.visible = false
    ElMessage.success(
      employeeId === null
        ? `客户 ${row.code} 已解绑负责员工`
        : `客户 ${row.code} 负责员工已${bindingDialog.currentEmployeeId ? '改绑' : '绑定'}`,
    )
  } catch (error) {
    // 403/409 后端原文呈现（权限双保险的最终判定）
    bindingDialog.error = pageErrorText(error)
  }
}

// --- 多维筛选 ---------------------------------------------------------------
const filters = reactive<{ keyword: string; status: CustomerStatus | ''; warehouseCode: string }>({
  keyword: '',
  status: '',
  warehouseCode: '',
})
/** 软删客户代码集（mock 模式本地口径；real 模式由服务端列表天然排除） */
const deletedCodes = ref<Set<string>>(new Set())
const visibleCustomers = computed(() =>
  customers.value.filter((c) => !deletedCodes.value.has(c.code)),
)
const filtered = computed(() =>
  filterCustomers(visibleCustomers.value, filters).filter((row) => {
    if (!bindingsLoaded.value) return true
    const binding = bindingOf(row)
    if (bindingFilter.unboundOnly) return !binding?.employeeId
    if (bindingFilter.employeeId !== '') return binding?.employeeId === bindingFilter.employeeId
    return true
  }),
)

/** 表格行集：mock 对筛选结果本地分页切片；real 模式服务端已分页，筛选只作用于当前页行集 */
const pagedRows = computed(() =>
  realMode
    ? filtered.value
    : filtered.value.slice(
        (currentPage.value - 1) * pageSize.value,
        currentPage.value * pageSize.value,
      ),
)
const hasLocalFilter = computed(() => !!(filters.keyword || filters.status || filters.warehouseCode || bindingFilter.unboundOnly || bindingFilter.employeeId !== ''))
/** 分页控件 total：real 接服务端 total；mock 为本地筛选后总数 */
const paginationTotal = computed(() => (realMode ? serverTotal.value : filtered.value.length))

watch(
  () => [
    filters.keyword,
    filters.status,
    filters.warehouseCode,
    bindingFilter.unboundOnly,
    bindingFilter.employeeId,
  ],
  () => {
    currentPage.value = 1
  },
)

function statusTagType(status: CustomerStatus): 'success' | 'info' | 'warning' {
  if (status === '可用') return 'success'
  if (status === '停用') return 'info'
  return 'warning'
}

function balanceClass(row: CustomerRecord): string {
  const vals = Object.values(row.balances).map(Number)
  if (vals.some((v) => v < 0)) return 'balance-negative'
  const warn = Number(row.warningBalance)
  if (warn > 0 && vals.some((v) => v < warn)) return 'balance-low'
  return ''
}
function balanceText(row: CustomerRecord): string {
  const entries = Object.entries(row.balances)
  if (!entries.length) return '-'
  return entries.map(([currency, amount]) => `${currency} ${formatMoney(amount)}`).join(' / ')
}

// --- 状态与监管动作 -----------------------------------------------------------
async function changeStatus(row: CustomerRecord, to: CustomerStatus) {
  if (!canCustomerTransition(row.status, to)) {
    return ElMessage.error(`客户状态不可从「${row.status}」直接变更为「${to}」`)
  }
  // 深挖十九轮：real 启停接状态端点（此前纯本地假成功，刷新即回滚）
  if (realMode) {
    const meta = realMetaByCode.value.get(row.code)
    if (!meta) return ElMessage.error(`未找到客户 ${row.code} 的服务端 ID，无法变更状态`)
    try {
      const target = to === '停用' ? 'DISABLED' : to === '待激活' ? 'PENDING_ACTIVATION' : 'ACTIVE'
      await changeOmpCustomerStatus(getApiClient(), meta.id, target)
      row.status = to
      ElMessage.success(`客户 ${row.code} 已变更为「${to}」`)
    } catch (error) {
      ElMessage.error(`客户状态变更失败：${pageErrorText(error)}`)
    }
    return
  }
  row.status = to
  ElMessage.success(`客户 ${row.code} 已变更为「${to}」`)
}

/**
 * SSO 跳转（§8.3；账号簇接线包 2026-12-08 接真实端点，契约 OMP v1.0.12）：
 * real 模式走 POST /api/omp/customers/{id}/sso-login 发起，返回 stage 如实
 * 落结果区呈现（SUCCESS = 会话已签发；MUST_CHANGE_PASSWORD 等其余阶段原文
 * 呈现并提示按阶段继续，不臆断语义）；停用客户由后端 403 ACCOUNT_DISABLED
 * 原文透出。成功跳转会挤掉此前的 SSO 会话（会话互斥）。
 * mock 模式沿既有本地口径：停用拦截 + stage=SUCCESS 结果呈现。
 */
const ssoNotice = ref<{ text: string; type: 'success' | 'warning' | 'error' } | null>(null)

async function jumpToOms(row: CustomerRecord) {
  if (realMode) {
    const meta = realMetaByCode.value.get(row.code)
    if (!meta) {
      ssoNotice.value = { text: `未找到客户 ${row.code} 的服务端 ID，无法发起 SSO`, type: 'error' }
      return
    }
    try {
      const dto = await startOmpCustomerSsoLogin(getApiClient(), meta.id)
      ssoNotice.value =
        dto.stage === 'SUCCESS'
          ? {
              text: `SSO 已发起：客户 ${row.code} 管理员 ${dto.account} 会话已签发（stage=SUCCESS）；此前 SSO 会话将被挤下线`,
              type: 'success',
            }
          : {
              text: `SSO 发起返回阶段 stage=${dto.stage}（账号 ${dto.account}），请按该阶段继续处理`,
              type: 'warning',
            }
    } catch (error) {
      const text = pageErrorText(error)
      ssoNotice.value = { text: `SSO 发起失败：${text}`, type: 'error' }
    }
    return
  }
  if (row.status === '停用') {
    return ElMessage.error('客户已停用，跳转 OMS 登录被拦截')
  }
  ssoNotice.value = {
    text: `已通过 SSO 跳转到 ${row.code} 的 OMS（stage=SUCCESS，免密登录；此前 SSO 会话将被挤下线）`,
    type: 'success',
  }
  ElMessage.success(ssoNotice.value.text)
}

/**
 * 客户软删（账号簇接线包 2026-12-08，契约 OMP v1.0.12 DELETE /api/omp/customers/{id}；
 * TC-WP01-012）：二次确认后执行——删除后业务列表不可见、客户代码永久保留
 * 不复用。real 模式调端点后重拉当前页（服务端列表天然排除已删客户）；
 * mock 模式以本地已删代码集过滤呈现，且新建客户代码生成时已删代码仍占用不复用。
 */
async function deleteCustomer(row: CustomerRecord) {
  try {
    await confirmBox(
      `确认删除客户 ${row.code}？软删除后该客户在业务列表不可见，客户代码 ${row.code} 永久保留、不再复用。`,
      '删除客户（软删）',
      { testId: 'omp-customer-delete-dialog', type: 'warning' },
    )
  } catch {
    return // 取消：不删除、不改状态
  }
  if (realMode) {
    const meta = realMetaByCode.value.get(row.code)
    if (!meta) {
      return ElMessage.error(`未找到客户 ${row.code} 的服务端 ID，无法删除`)
    }
    try {
      await deleteOmpCustomer(getApiClient(), meta.id)
      ElMessage.success(`客户 ${row.code} 已删除（软删）：业务列表不可见，代码永久保留不复用`)
      await loadRealPage()
    } catch (error) {
      const text = pageErrorText(error)
      ElMessage.error(`客户删除失败：${text}`)
    }
    return
  }
  deletedCodes.value.add(row.code)
  ElMessage.success(`客户 ${row.code} 已删除（软删）：业务列表不可见，代码永久保留不复用`)
}

/**
 * 管理式重置密码（主数据簇接线包 2026-12-09，契约 OMP v1.0.12 端点）：
 * real 模式走 POST /api/omp/customers/{id}/oms-accounts/{account}/reset-password
 * ——新密码由运营方在弹窗内录入、仅提交一次（请求体 newPassword），后端换哈希
 * + 置强制改密标记、响应不回密码；页面提交后即清空输入、不留存、不回显。
 * 账号不属该客户回 404 ACCOUNT_NOT_FOUND 原文落弹窗错误区。mock 模式沿既有
 * 确认口径（本地演示、无真实密码）。
 */
const resetDialog = reactive({
  visible: false,
  customerCode: '',
  adminAccount: '',
  newPassword: '',
  error: '',
})
// 深挖二十六轮：重置密码弹窗脏守卫（只看新密码输入，排除 visible/error）
const {
  markClean: markResetClean,
  onClosed: onResetClosed,
  beforeClose: resetBeforeClose,
  saving: resetSaving,
  runSaving: runResetSaving,
  requestClose: requestCloseReset,
} = useDirtyFormDialog(
  () => (resetDialog.visible ? { newPassword: resetDialog.newPassword } : null),
  {
    leave: 'omp-customer-reset-dirty-leave-dialog',
    close: 'omp-customer-reset-dirty-close-dialog',
  },
)

function openResetDialog(row: CustomerRecord) {
  resetDialog.customerCode = row.code
  resetDialog.adminAccount = row.adminAccount
  resetDialog.newPassword = ''
  resetDialog.error = ''
  resetDialog.visible = true
  markResetClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitResetPassword(...args: Parameters<typeof submitResetPasswordInner>) {
  await runResetSaving(async () => {
    await submitResetPasswordInner(...args)
  })
}
async function submitResetPasswordInner() {
  if (!resetDialog.newPassword) {
    resetDialog.error = '新密码不能为空'
    return
  }
  const meta = realMetaByCode.value.get(resetDialog.customerCode)
  if (!meta) {
    resetDialog.error = `未找到客户 ${resetDialog.customerCode} 的服务端 ID，无法重置`
    return
  }
  try {
    await resetOmpCustomerOmsPassword(
      getApiClient(),
      meta.id,
      resetDialog.adminAccount,
      resetDialog.newPassword,
    )
  } catch (error) {
    resetDialog.error = pageErrorText(error)
    return
  }
  const code = resetDialog.customerCode
  markResetClean()
  resetDialog.visible = false
  resetDialog.newPassword = ''
  ElMessage.success(`客户 ${code} 管理员密码已重置，该账号下次登录须先强制改密`)
}

async function resetPassword(row: CustomerRecord) {
  if (realMode) {
    openResetDialog(row)
    return
  }
  try {
    await confirmBox(
      `确认重置客户 ${row.code} 管理员（${row.adminAccount}）的密码？重置后须走强制改密流程。`,
      '重置密码',
      { testId: 'omp-customer-reset-password-dialog', type: 'warning' },
    )
  } catch {
    return // 取消：不重置、不改状态（confirm 取消路 reject 须吞掉，模式同 PricingView）
  }
  ElMessage.success(`客户 ${row.code} 管理员密码已重置（Mock）`)
}

// --- 新建 / 编辑 ---------------------------------------------------------------
const dialogVisible = ref(false)
const editingCode = ref<string | null>(null)
const form = reactive<CustomerRecord>({
  code: '',
  name: '',
  company: '',
  country: 'CN',
  adminAccount: '',
  usableWarehouses: [],
  contactEmail: '',
  contactPhone: '',
  productReviewExempt: false,
  status: '待激活',
  balances: { USD: '0.0000' },
  creditLimit: '0.0000',
  creditExpiry: null,
  warningBalance: '0.0000',
  orderLimitAmount: '0.0000',
  frozenAmount: '0.0000',
})

/** 新建当场选负责员工（盘点 A20）：可空 = 未绑定显式状态，建后同流程绑定 */
const formResponsibleId = ref<number | ''>('')
/** real 新建客户的 OMS 管理员初始密码（仅新建时录入，提交后即清，不回显） */
const formAdminPassword = ref('')
const createResponsibleCandidates = computed(() =>
  employeeCandidates.value.filter((e) => e.status === 'ENABLED'),
)

// 深挖九轮：客户编辑弹窗脏守卫（表单 + 负责员工/初始密码一并判定）
const customerSnapshot = () => ({
  form: { ...form, usableWarehouses: [...form.usableWarehouses], balances: { ...form.balances } },
  formResponsibleId: formResponsibleId.value,
  formAdminPassword: formAdminPassword.value,
})
const customerDirtyTracker = createDirtyTracker(customerSnapshot())
const isCustomerDirty = () => customerDirtyTracker.isDirty(customerSnapshot())
useDirtyLeaveGuard(
  () => dialogVisible.value && isCustomerDirty(),
  'omp-customer-dirty-leave-dialog',
)
// 深挖二十四轮：关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定
const {
  beforeClose: customerBeforeClose,
  saving: customerSaving,
  runSaving: runCustomerSaving,
  requestClose: requestCloseCustomer,
} = useDirtyDialogClose(isCustomerDirty, 'omp-customer-dirty-close-dialog')

function openCreate() {
  editingCode.value = null
  Object.assign(form, {
    // 已软删代码仍占用：生成新代码时把已删代码一并计入占用集（不复用口径）
    code: generateCustomerCode([...customers.value.map((c) => c.code), ...deletedCodes.value]),
    name: '',
    company: '',
    country: 'CN',
    adminAccount: '',
    usableWarehouses: [],
    contactEmail: '',
    contactPhone: '',
    productReviewExempt: false,
    status: '待激活',
    balances: { USD: '0.0000' },
    creditLimit: '0.0000',
    creditExpiry: null,
    warningBalance: '0.0000',
    orderLimitAmount: '0.0000',
    frozenAmount: '0.0000',
  })
  formResponsibleId.value = ''
  formAdminPassword.value = ''
  dialogVisible.value = true
  customerDirtyTracker.markClean(customerSnapshot())
}

function openEdit(row: CustomerRecord) {
  editingCode.value = row.code
  Object.assign(form, {
    ...row,
    contactEmail: row.contactEmail ?? '',
    contactPhone: row.contactPhone ?? '',
    usableWarehouses: [...row.usableWarehouses],
    balances: { ...row.balances },
  })
  dialogVisible.value = true
  customerDirtyTracker.markClean(customerSnapshot())
}

// --- 计费维护（预警余额 + 授信矩阵；计费设置面接线包 2026-12-08，契约 OMP v1.0.10） ---
const billingVisible = ref(false)
const billingCustomer = ref<CustomerRecord | null>(null)
/** 预警余额当前状态：金额字符串；null = 未配置（不预警，合法终态） */
const warningState = ref<string | null>(null)
const warningInput = ref('')
const creditRows = ref<CustomerCreditLimitRecord[]>([])
const creditForm = reactive({ currency: '', limitAmount: '', expiryDate: '' })
const billingError = ref('')
/** mock 模式授信行集（按客户代码；首次打开时从样例集播种） */
const mockCreditByCustomer = ref<Map<string, CustomerCreditLimitRecord[]>>(new Map())
/** mock 模式预警余额原始状态（按客户代码；未播种时按行值 > 0 推定已配置） */
const mockWarningByCode = ref<Map<string, string | null>>(new Map())
// 深挖二十六轮：计费维护弹窗脏守卫。弹窗内多保存不关窗（预警/清除/授信行），
// 快照归一：与已保存状态等值的输入记为干净（预警等于 warningState、授信表单
// 为空或与既有授信行等值），任一保存成功后该面自动回干净、不误拦关闭，
// 另一面未保存编辑仍判脏。
const {
  markClean: markBillingClean,
  onClosed: onBillingClosed,
  beforeClose: billingBeforeClose,
  saving: billingSaving,
  runSaving: runBillingSaving,
  requestClose: requestCloseBilling,
} = useDirtyFormDialog(
  () => {
    if (!billingVisible.value) return null
    const warningSaved =
      warningInput.value.trim() !== '' &&
      warningState.value !== null &&
      Number(warningInput.value) === Number(warningState.value)
    const creditCurrency = creditForm.currency.trim().toUpperCase()
    const creditEmpty =
      creditCurrency === '' && creditForm.limitAmount.trim() === '' && !creditForm.expiryDate
    const creditSaved =
      !creditEmpty &&
      creditRows.value.some(
        (r) =>
          r.currency === creditCurrency &&
          Number(r.limitAmount) === Number(creditForm.limitAmount) &&
          (r.expiryDate ?? '') === (creditForm.expiryDate || ''),
      )
    return {
      warningInput:
        warningSaved || (warningState.value === null && warningInput.value === '')
          ? ''
          : warningInput.value,
      creditForm:
        creditEmpty || creditSaved
          ? { currency: '', limitAmount: '', expiryDate: '' }
          : { ...creditForm },
    }
  },
  {
    leave: 'omp-customer-billing-dirty-leave-dialog',
    close: 'omp-customer-billing-dirty-close-dialog',
  },
)

function billingFail(error: unknown) {
  const text = pageErrorText(error)
  billingError.value = text
}

async function openBilling(row: CustomerRecord) {
  billingCustomer.value = row
  billingError.value = ''
  creditForm.currency = ''
  creditForm.limitAmount = ''
  creditForm.expiryDate = ''
  if (realMode) {
    const meta = realMetaByCode.value.get(row.code)
    warningState.value =
      meta?.warningBalance === null || meta?.warningBalance === undefined
        ? null
        : String(meta.warningBalance)
    warningInput.value = warningState.value ?? ''
    creditRows.value = []
    billingVisible.value = true
    markBillingClean()
    if (meta) {
      try {
        const dtos = await listOmpCustomerCreditLimits(getApiClient(), meta.id)
        creditRows.value = dtos.map((dto) => creditLimitFromDto(dto, row.code))
      } catch (error) {
        billingFail(error)
      }
    }
    return
  }
  if (!mockWarningByCode.value.has(row.code)) {
    mockWarningByCode.value.set(
      row.code,
      Number(row.warningBalance) > 0 ? row.warningBalance : null,
    )
  }
  warningState.value = mockWarningByCode.value.get(row.code) ?? null
  warningInput.value = warningState.value ?? ''
  if (!mockCreditByCustomer.value.has(row.code)) {
    mockCreditByCustomer.value.set(
      row.code,
      MOCK_CUSTOMER_CREDIT_LIMITS.filter((r) => r.customerCode === row.code).map((r) => ({
        ...r,
      })),
    )
  }
  creditRows.value = mockCreditByCustomer.value.get(row.code) ?? []
  billingVisible.value = true
  markBillingClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveWarningBalance(...args: Parameters<typeof saveWarningBalanceInner>) {
  await runBillingSaving(async () => {
    await saveWarningBalanceInner(...args)
  })
}
async function saveWarningBalanceInner() {
  const row = billingCustomer.value
  if (!row) return
  billingError.value = ''
  const value = Number(warningInput.value)
  if (warningInput.value.trim() === '' || Number.isNaN(value)) {
    billingError.value = '预警余额须为数字（取消预警请用「清除为未配置」）'
    return
  }
  if (!realMode && value < 0) {
    // 与后端 CustomerService.updateWarningBalance 文案同源（mock 本地守卫）
    billingError.value = '[VALIDATION_FAILED] 预警余额不可为负'
    return
  }
  try {
    if (realMode) {
      const meta = realMetaByCode.value.get(row.code)
      if (!meta) throw new Error(`未找到客户 ${row.code} 的服务端 ID`)
      const dto = await setOmpCustomerWarningBalance(getApiClient(), meta.id, value)
      meta.warningBalance = dto.warningBalance
      row.warningBalance = dto.warningBalance === null ? '0.0000' : String(dto.warningBalance)
      warningState.value = dto.warningBalance === null ? null : String(dto.warningBalance)
    } else {
      mockWarningByCode.value.set(row.code, String(value))
      row.warningBalance = String(value)
      warningState.value = String(value)
    }
    ElMessage.success(`客户 ${row.code} 预警余额已设置为 ${formatMoney(String(value))}`)
  } catch (error) {
    billingFail(error)
  }
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function clearWarningBalance(...args: Parameters<typeof clearWarningBalanceInner>) {
  await runBillingSaving(async () => {
    await clearWarningBalanceInner(...args)
  })
}
async function clearWarningBalanceInner() {
  const row = billingCustomer.value
  if (!row) return
  billingError.value = ''
  try {
    if (realMode) {
      const meta = realMetaByCode.value.get(row.code)
      if (!meta) throw new Error(`未找到客户 ${row.code} 的服务端 ID`)
      const dto = await setOmpCustomerWarningBalance(getApiClient(), meta.id, null)
      meta.warningBalance = dto.warningBalance
      row.warningBalance = '0.0000'
    } else {
      mockWarningByCode.value.set(row.code, null)
      row.warningBalance = '0.0000'
    }
    warningState.value = null
    warningInput.value = ''
    ElMessage.success(`客户 ${row.code} 预警余额已清除为未配置（不预警）`)
  } catch (error) {
    billingFail(error)
  }
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveCreditLimit(...args: Parameters<typeof saveCreditLimitInner>) {
  await runBillingSaving(async () => {
    await saveCreditLimitInner(...args)
  })
}
async function saveCreditLimitInner() {
  const row = billingCustomer.value
  if (!row) return
  billingError.value = ''
  const currency = creditForm.currency.trim().toUpperCase()
  const limitAmount = Number(creditForm.limitAmount)
  if (!currency) {
    billingError.value = '币种不能为空'
    return
  }
  if (creditForm.limitAmount.trim() === '' || Number.isNaN(limitAmount) || limitAmount < 0) {
    billingError.value = '授信额度须为不小于 0 的数字'
    return
  }
  const record: CustomerCreditLimitRecord = {
    customerCode: row.code,
    currency,
    limitAmount: String(limitAmount),
    expiryDate: creditForm.expiryDate || null,
  }
  try {
    if (realMode) {
      const meta = realMetaByCode.value.get(row.code)
      if (!meta) throw new Error(`未找到客户 ${row.code} 的服务端 ID`)
      await setOmpCustomerCreditLimit(getApiClient(), meta.id, {
        currency,
        limitAmount,
        expiryDate: record.expiryDate,
      })
      const dtos = await listOmpCustomerCreditLimits(getApiClient(), meta.id)
      creditRows.value = dtos.map((dto) => creditLimitFromDto(dto, row.code))
    } else {
      const next = upsertCreditLimitLocal(creditRows.value, record)
      creditRows.value = next
      mockCreditByCustomer.value.set(row.code, next)
    }
    ElMessage.success(`客户 ${row.code} 授信行 ${currency} 已保存`)
  } catch (error) {
    billingFail(error)
  }
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveCustomer(...args: Parameters<typeof saveCustomerInner>) {
  await runCustomerSaving(async () => {
    await saveCustomerInner(...args)
  })
}
async function saveCustomerInner() {
  if (realMode && warehouseDirectoryError.value) {
    return ElMessage.error(`${warehouseDirectoryError.value}，可用仓库无法核对，保存已禁用`)
  }
  if (!form.name.trim()) return ElMessage.error('客户名称不能为空')
  if (!form.adminAccount.trim()) return ElMessage.error('管理员账号不能为空')
  if (editingCode.value !== null) {
    // backend §145：real 编辑走资料更新端点（空串清除可空维）；财务字段不在本面
    if (realMode) {
      const meta = realMetaByCode.value.get(editingCode.value)
      if (!meta) return ElMessage.error('客户记录缺少服务端标识，无法保存')
      try {
        const warehouses = await listOmpWarehouses(getApiClient())
        const idByCode = new Map(warehouses.map((w) => [w.code, w.id]))
        const usableWarehouseIds: number[] = []
        for (const code of form.usableWarehouses) {
          const id = idByCode.get(code)
          if (id === undefined) return ElMessage.error(`可用仓库 ${code} 在服务端目录中不存在`)
          usableWarehouseIds.push(id)
        }
        await updateOmpCustomer(getApiClient(), meta.id, {
          name: form.name.trim(),
          company: form.company.trim(),
          country: form.country.trim(),
          productReviewExempt: form.productReviewExempt,
          usableWarehouseIds,
          contactEmail: (form.contactEmail ?? '').trim(),
          contactPhone: (form.contactPhone ?? '').trim(),
        })
        ElMessage.success('客户已保存')
        // 深挖二十四轮：保存成功关窗前 markClean，防再开/点 X 误报
        customerDirtyTracker.markClean(customerSnapshot())
        dialogVisible.value = false
        await loadRealPage()
      } catch (error) {
        ElMessage.error(`客户保存失败：${pageErrorText(error)}`)
      }
      return
    }
    const original = customers.value.find((c) => c.code === editingCode.value)
    if (original) Object.assign(original, { ...form, balances: { ...form.balances } })
    ElMessage.success('客户已保存')
    // 深挖二十四轮：保存成功关窗前 markClean，防再开/点 X 误报
    customerDirtyTracker.markClean(customerSnapshot())
    dialogVisible.value = false
    return
  }
  const responsibleId = formResponsibleId.value === '' ? null : formResponsibleId.value
  if (!realMode) {
    const row = { ...form, balances: { ...form.balances } }
    customers.value.push(row)
    if (responsibleId !== null) {
      const customerId = ensureMockCustomer(row)
      const result = setCustomerBindingLocal(mockState, customerId, responsibleId, actor.value)
      if (!result.ok) {
        ElMessage.warning(`客户 ${form.code} 已创建，但负责员工绑定失败：${pageErrorText(result)}`)
        // 深挖二十四轮：保存成功关窗前 markClean，防再开/点 X 误报
        customerDirtyTracker.markClean(customerSnapshot())
        dialogVisible.value = false
        return
      }
      mockVersion.value += 1
      await loadResponsibility()
    }
    ElMessage.success(`客户 ${form.code} 已创建（系统已自动生成 1 对 API Key，见 OMS API 信息页）`)
    // 深挖二十四轮：保存成功关窗前 markClean，防再开/点 X 误报
    customerDirtyTracker.markClean(customerSnapshot())
    dialogVisible.value = false
    return
  }
  // real：真建客户（POST /api/omp/customers）后同流程绑定负责员工（盘点 A20）
  if (!formAdminPassword.value) return ElMessage.error('管理员初始密码不能为空')
  try {
    const warehouses = await listOmpWarehouses(getApiClient())
    const idByCode = new Map(warehouses.map((w) => [w.code, w.id]))
    const usableWarehouseIds: number[] = []
    for (const code of form.usableWarehouses) {
      const id = idByCode.get(code)
      if (id === undefined) return ElMessage.error(`可用仓库 ${code} 在服务端目录中不存在`)
      usableWarehouseIds.push(id)
    }
    const dto = await createOmpCustomer(getApiClient(), {
      name: form.name.trim(),
      company: form.company || null,
      country: form.country || null,
      adminAccount: form.adminAccount.trim(),
      adminPassword: formAdminPassword.value,
      productReviewExempt: form.productReviewExempt,
      usableWarehouseIds,
      contactEmail: (form.contactEmail ?? '').trim() || null,
      contactPhone: (form.contactPhone ?? '').trim() || null,
    })
    formAdminPassword.value = ''
    if (responsibleId !== null) {
      try {
        await setOmpCustomerResponsibleEmployee(getApiClient(), dto.id, responsibleId)
      } catch (error) {
        const text = pageErrorText(error)
        ElMessage.warning(`客户 ${dto.code} 已创建，但负责员工绑定失败：${text}`)
        // 深挖二十四轮：保存成功关窗前 markClean，防再开/点 X 误报
        customerDirtyTracker.markClean(customerSnapshot())
        dialogVisible.value = false
        await loadRealPage()
        await loadResponsibility()
        return
      }
    }
    ElMessage.success(`客户 ${dto.code} 已创建（系统已自动生成 1 对 API Key，见 OMS API 信息页）`)
    // 深挖二十四轮：保存成功关窗前 markClean，防再开/点 X 误报
    customerDirtyTracker.markClean(customerSnapshot())
    dialogVisible.value = false
    await loadRealPage()
    await loadResponsibility()
  } catch (error) {
    const text = pageErrorText(error)
    ElMessage.error(`客户创建失败：${text}`)
  }
}
</script>

<template>
  <div>
    <h2 class="page-title">客户管理</h2>
    <div class="toolbar">
      <el-input
        v-model="filters.keyword"
        data-testid="omp-customer-keyword-input"
        placeholder="代码 / 名称 / 管理员账号"
        clearable
        class="filter-keyword"
      />
      <el-select
        v-model="filters.status"
        placeholder="状态"
        clearable
        class="filter-select"
        data-testid="omp-customer-status-select"
      >
        <el-option label="待激活" value="待激活" />
        <el-option label="可用" value="可用" />
        <el-option label="停用" value="停用" />
      </el-select>
      <el-select
        v-model="filters.warehouseCode"
        data-testid="omp-customer-warehouse-select"
        placeholder="可用仓库"
        clearable
        class="filter-select"
      >
        <el-option
          v-for="w in warehouseOptions"
          :key="w.code"
          :label="`${w.name}（${w.code}）`"
          :value="w.code"
        />
      </el-select>
      <el-checkbox v-model="bindingFilter.unboundOnly" data-testid="omp-customer-unbound-only"
        >未绑定负责员工</el-checkbox
      >
      <el-select
        v-model="bindingFilter.employeeId"
        placeholder="按负责员工筛选"
        clearable
        class="filter-select"
        data-testid="omp-customer-responsible-filter"
      >
        <el-option
          v-for="e in employeeCandidates"
          :key="e.id"
          :label="`${e.name}（${e.account}）`"
          :value="e.id"
        />
      </el-select>
      <el-button type="primary" data-testid="omp-customer-create" @click="openCreate"
        >新建客户</el-button
      >
    </div>

    <el-alert
      v-if="bindingError"
      :title="`负责员工绑定加载失败：${bindingError}`"
      type="error"
      show-icon
      class="load-error"
      data-testid="omp-customer-binding-error"
      @close="bindingError = ''"
    />

    <el-alert
      v-if="loadError"
      :title="loadError"
      type="error"
      show-icon
      class="load-error"
      data-testid="omp-customer-error"
      @close="loadError = ''"
    />

    <el-alert
      v-if="ssoNotice"
      :title="ssoNotice.text"
      :type="ssoNotice.type"
      show-icon
      class="load-error"
      data-testid="omp-customer-sso-result"
      @close="ssoNotice = null"
    />

    <el-table :data="pagedRows" border style="width: 100%" data-testid="omp-customer-table" empty-text="暂无符合条件的数据">
      <el-table-column prop="code" label="客户代码" width="100" />
      <el-table-column prop="name" label="客户名称" min-width="120" />
      <el-table-column prop="adminAccount" label="管理员账号" width="130" />
      <el-table-column label="负责员工" min-width="110">
        <template #default="{ row }">
          <template v-if="bindingsLoaded">
            <span v-if="bindingOf(row)?.employeeId">
              {{ bindingOf(row)?.employeeName }}（{{ bindingOf(row)?.employeeAccount }}）
            </span>
            <el-tag v-else type="warning" class="fs-early-warning">未绑定</el-tag>
            <span
              v-if="(bindingOf(row)?.warnings.length ?? 0) > 0"
              class="binding-warning"
              :title="bindingOf(row)?.warnings.join('；')"
              >⚠</span
            >
          </template>
          <span v-else>—</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="statusTagType(row.status)">{{ row.status }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="余额" min-width="100">
        <template #default="{ row }"><span :class="balanceClass(row)">{{ balanceText(row) }}</span></template>
      </el-table-column>
      <el-table-column label="授信额度" width="92">
        <template #default="{ row }">{{ formatMoney(row.creditLimit) }}</template>
      </el-table-column>
      <el-table-column label="预警余额" width="92">
        <template #default="{ row }">{{ formatMoney(row.warningBalance) }}</template>
      </el-table-column>
      <el-table-column label="限制下单" width="92">
        <template #default="{ row }">{{ formatMoney(row.orderLimitAmount) }}</template>
      </el-table-column>
      <el-table-column label="产品免审" width="90">
        <template #default="{ row }">
          <el-tag v-if="row.productReviewExempt" type="success">免审</el-tag>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="264" fixed="right">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            :data-testid="`omp-customer-row-edit-${row.code}`"
            @click="openEdit(row)"
            >编辑</el-button
          >
          <el-button
            link
            type="primary"
            :data-testid="`omp-customer-row-responsible-${row.code}`"
            @click="openBindingDialog(row)"
            >负责员工</el-button
          >
          <el-button
            link
            type="primary"
            :data-testid="`omp-customer-row-billing-${row.code}`"
            @click="openBilling(row)"
            >计费维护</el-button
          >
          <el-button
            v-if="row.status === '可用'"
            link
            type="danger"
            :data-testid="`omp-customer-row-disable-${row.code}`"
            @click="changeStatus(row, '停用')"
          >
            停用
          </el-button>
          <el-button
            v-if="row.status !== '可用'"
            link
            type="primary"
            :data-testid="`omp-customer-row-enable-${row.code}`"
            @click="changeStatus(row, '可用')"
          >
            启用
          </el-button>
          <el-button
            link
            type="primary"
            :data-testid="`omp-customer-row-jump-oms-${row.code}`"
            @click="jumpToOms(row)"
            >跳转OMS登录</el-button
          >
          <el-button
            link
            type="primary"
            :data-testid="`omp-customer-row-reset-password-${row.code}`"
            @click="resetPassword(row)"
            >重置密码</el-button
          >
          <el-button
            v-if="canHighRisk"
            link
            type="danger"
            :data-testid="`omp-customer-row-delete-${row.code}`"
            @click="deleteCustomer(row)"
            >删除</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <el-pagination
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      :total="paginationTotal"
      :page-sizes="[10, 20, 50, 100]"
      layout="total, sizes, prev, pager, next"
      class="pagination"
      data-testid="omp-customer-pagination"
    />
    <p v-if="realMode && hasLocalFilter" class="note">筛选作用于当前页，分页总数为服务端全部客户数；当前页匹配 {{ filtered.length }} 条。</p>
    <p class="note">
      金额按内部未舍入值存储、展示 4 位小数；停用不冻结 WMS 在途作业。
    </p>

    <el-dialog
      v-model="dialogVisible"
      data-testid="omp-customer-dialog"
      :title="editingCode === null ? '新建客户' : '编辑客户'"
      width="620px"
      :before-close="customerBeforeClose"
    >
      <el-form :model="form" label-width="110px">
        <el-form-item label="客户代码">
          <el-input v-model="form.code" disabled data-testid="omp-customer-code-input" />
        </el-form-item>
        <el-form-item label="客户名称">
          <el-input v-model="form.name" data-testid="omp-customer-name-input" />
        </el-form-item>
        <el-form-item label="公司">
          <el-input v-model="form.company" data-testid="omp-customer-company-input" />
        </el-form-item>
        <el-form-item label="国家">
          <el-input v-model="form.country" data-testid="omp-customer-country-input" />
        </el-form-item>
        <el-form-item label="联系邮箱">
          <el-input v-model="form.contactEmail" data-testid="omp-customer-contact-email-input" />
        </el-form-item>
        <el-form-item label="联系电话">
          <el-input v-model="form.contactPhone" data-testid="omp-customer-contact-phone-input" />
        </el-form-item>
        <el-form-item label="管理员账号">
          <el-input
            v-model="form.adminAccount"
            :disabled="editingCode !== null"
            data-testid="omp-customer-admin-account-input"
          />
        </el-form-item>
        <el-form-item v-if="realMode && editingCode === null" label="管理员初始密码">
          <el-input
            v-model="formAdminPassword"
            type="password"
            show-password
            autocomplete="new-password"
            data-testid="omp-customer-admin-password-input"
          />
        </el-form-item>
        <el-form-item v-if="editingCode === null" label="负责员工">
          <el-select
            v-model="formResponsibleId"
            placeholder="可空（未绑定，建后可在客户面绑定）"
            clearable
            class="full-width"
            data-testid="omp-customer-responsible-select"
          >
            <el-option
              v-for="e in createResponsibleCandidates"
              :key="e.id"
              :label="`${e.name}（${e.account}）`"
              :value="e.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="可用仓库">
          <el-select
            v-model="form.usableWarehouses"
            multiple
            class="full-width"
            :disabled="realMode && !!warehouseDirectoryError"
            data-testid="omp-customer-warehouses-select"
          >
            <el-option
              v-for="w in warehouseOptions"
              :key="w.code"
              :label="`${w.name}（${w.code}）`"
              :value="w.code"
            />
          </el-select>
        </el-form-item>
        <el-alert
          v-if="realMode && warehouseDirectoryError"
          type="error"
          :closable="false"
          show-icon
          style="margin-bottom: 12px"
          :title="`${warehouseDirectoryError}，可用仓库选项不可用，保存已禁用`"
          data-testid="omp-customer-warehouse-directory-error"
        />
        <el-form-item label="产品免审">
          <el-switch
            v-model="form.productReviewExempt"
            data-testid="omp-customer-review-exempt-switch"
          />
          <span class="hint">开启后该客户产品免 OMP 审核、直接生效</span>
        </el-form-item>
        <el-form-item label="授信额度">
          <el-input
            v-model="form.creditLimit"
            :disabled="realMode && editingCode !== null"
            data-testid="omp-customer-credit-limit-input"
          />
        </el-form-item>
        <el-form-item label="授信到期日">
          <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
          <div data-testid="omp-customer-credit-expiry-picker">
            <el-date-picker
              v-model="form.creditExpiry"
              :disabled="realMode && editingCode !== null"
              type="date"
              value-format="YYYY-MM-DD"
              placeholder="不设到期日"
            />
          </div>
        </el-form-item>
        <el-form-item label="预警余额">
          <el-input
            v-model="form.warningBalance"
            :disabled="realMode && editingCode !== null"
            data-testid="omp-customer-warning-balance-input"
          />
        </el-form-item>
        <el-form-item label="限制下单金额">
          <el-input
            v-model="form.orderLimitAmount"
            :disabled="realMode && editingCode !== null"
            data-testid="omp-customer-order-limit-input"
          />
          <span v-if="realMode && editingCode !== null" class="hint"
            >授信/预警/限制下单请在「计费维护」维护，编辑保存不改财务字段</span
          >
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-customer-dialog-cancel"
          @click="requestCloseCustomer(() => (dialogVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          :disabled="(realMode && !!warehouseDirectoryError) || customerSaving"
          data-testid="omp-customer-dialog-confirm"
          :loading="customerSaving"
          @click="saveCustomer"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="billingVisible"
      data-testid="omp-customer-billing-dialog"
      :title="`计费维护 · ${billingCustomer?.code ?? ''}`"
      width="640px"
      :before-close="billingBeforeClose"
      @closed="onBillingClosed"
    >
      <el-alert
        v-if="billingError"
        :title="billingError"
        type="error"
        show-icon
        class="load-error"
        data-testid="omp-customer-billing-error"
        @close="billingError = ''"
      />
      <h4 class="section-title">预警余额</h4>
      <p class="note">
        当前状态：<span data-testid="omp-customer-billing-warning-state">{{
          warningState === null ? '未配置（不预警）' : formatMoney(warningState)
        }}</span
        >。可下单金额低于预警余额时落 BALANCE 预警；清除为未配置是不预警的合法终态。
      </p>
      <el-form inline>
        <el-form-item label="预警余额">
          <el-input
            v-model="warningInput"
            data-testid="omp-customer-billing-warning-input"
            placeholder="金额"
            class="billing-input"
          />
        </el-form-item>
        <el-form-item>
          <el-button
            type="primary"
            data-testid="omp-customer-billing-warning-save"
            :loading="billingSaving"
            :disabled="billingSaving"
            @click="saveWarningBalance"
            >保存预警余额</el-button
          >
          <el-button
            data-testid="omp-customer-billing-warning-clear"
            :loading="billingSaving"
            :disabled="billingSaving"
            @click="clearWarningBalance"
            >清除为未配置</el-button
          >
        </el-form-item>
      </el-form>
      <h4 class="section-title">授信额度（客户 × 币种，D0006）</h4>
      <el-table :data="creditRows" border data-testid="omp-customer-billing-credit-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="currency" label="币种" width="90" />
        <el-table-column label="授信额度" width="140">
          <template #default="{ row }">{{ formatMoney(row.limitAmount) }}</template>
        </el-table-column>
        <el-table-column label="到期日" min-width="140">
          <template #default="{ row }">{{ row.expiryDate ?? '无到期日（长期有效）' }}</template>
        </el-table-column>
      </el-table>
      <el-form inline class="credit-form">
        <el-form-item label="币种">
          <el-input
            v-model="creditForm.currency"
            data-testid="omp-customer-billing-credit-currency-input"
            placeholder="如 USD"
            class="billing-input-sm"
          />
        </el-form-item>
        <el-form-item label="额度">
          <el-input
            v-model="creditForm.limitAmount"
            data-testid="omp-customer-billing-credit-amount-input"
            placeholder="金额"
            class="billing-input-sm"
          />
        </el-form-item>
        <el-form-item label="到期日">
          <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
          <div data-testid="omp-customer-billing-credit-expiry-picker">
            <el-date-picker
              v-model="creditForm.expiryDate"
              type="date"
              value-format="YYYY-MM-DD"
              placeholder="不设到期日"
            />
          </div>
        </el-form-item>
        <el-form-item>
          <el-button
            type="primary"
            data-testid="omp-customer-billing-credit-save"
            :loading="billingSaving"
            :disabled="billingSaving"
            @click="saveCreditLimit"
            >保存授信行</el-button
          >
        </el-form-item>
      </el-form>
      <p class="note">同币种重复保存为覆盖该行、其余币种行不受影响；到期清零由运维处置页触发。</p>
      <template #footer>
        <el-button
          data-testid="omp-customer-billing-dialog-close"
          @click="requestCloseBilling(() => (billingVisible = false))"
          >关闭</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="bindingDialog.visible"
      :title="`负责员工 · ${bindingDialog.customerCode} ${bindingDialog.customerName}`"
      width="520px"
      data-testid="omp-customer-binding-dialog"
      :before-close="bindingBeforeClose"
      @closed="onBindingClosed"
    >
      <el-alert
        v-if="bindingDialog.error"
        type="error"
        show-icon
        :title="bindingDialog.error"
        data-testid="omp-customer-binding-dialog-error"
        class="dialog-error"
        @close="bindingDialog.error = ''"
      />
      <el-form label-width="110px">
        <el-form-item label="当前负责员工">
          <span data-testid="omp-customer-binding-current">{{ bindingDialog.currentText }}</span>
        </el-form-item>
        <el-form-item v-if="bindingDialog.warnings.length > 0" label="警告">
          <ul class="binding-warnings">
            <li v-for="(warning, index) in bindingDialog.warnings" :key="index">{{ warning }}</li>
          </ul>
        </el-form-item>
        <el-form-item label="目标员工">
          <el-select
            v-model="bindingDialog.targetId"
            placeholder="选择启用且能看见该客户的员工"
            clearable
            class="full-width"
            data-testid="omp-customer-binding-target-select"
          >
            <el-option
              v-for="e in bindingTargetCandidates"
              :key="e.id"
              :label="`${e.name}（${e.account}）`"
              :value="e.id"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <p v-if="!bindingDialog.canMaintain" class="note">
        无维护权限：仅管理员或当前负责员工的直属上级可绑/改绑/解绑。
      </p>
      <p v-if="bindingDialog.selfResponsible" class="note">
        你是当前负责员工，不得自行解绑，请联系管理员或直属上级。
      </p>
      <template #footer>
        <el-button
          data-testid="omp-customer-binding-dialog-cancel"
          @click="requestCloseBinding(() => (bindingDialog.visible = false))"
          >取消</el-button
        >
        <el-button
          v-if="bindingDialog.currentEmployeeId !== null"
          type="danger"
          plain
          :disabled="!bindingDialog.canMaintain || bindingDialog.selfResponsible || bindingSaving"
          data-testid="omp-customer-binding-unbind"
          :loading="bindingSaving"
          @click="submitBinding(null)"
          >解绑</el-button
        >
        <el-button
          type="primary"
          :disabled="!bindingDialog.canMaintain || bindingDialog.targetId === '' || bindingSaving"
          data-testid="omp-customer-binding-dialog-confirm"
          :loading="bindingSaving"
          @click="submitBinding(bindingDialog.targetId === '' ? null : bindingDialog.targetId)"
          >{{ bindingDialog.currentEmployeeId ? '改绑' : '绑定' }}</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="resetDialog.visible"
      title="重置管理员密码"
      width="480px"
      data-testid="omp-customer-reset-dialog"
      :before-close="resetBeforeClose"
      @closed="onResetClosed"
    >
      <el-alert
        v-if="resetDialog.error"
        type="error"
        :closable="false"
        :title="resetDialog.error"
        data-testid="omp-customer-reset-error"
        class="dialog-error"
      />
      <el-form label-width="90px">
        <el-form-item label="客户">
          <span>{{ resetDialog.customerCode }}（管理员 {{ resetDialog.adminAccount }}）</span>
        </el-form-item>
        <el-form-item label="新密码">
          <el-input
            v-model="resetDialog.newPassword"
            type="password"
            show-password
            autocomplete="new-password"
            placeholder="由运营方录入，仅提交一次"
            data-testid="omp-customer-reset-password-input"
          />
        </el-form-item>
      </el-form>
      <p class="note">
        重置后该账号下次登录须先强制改密；新密码仅本次提交使用，页面不留存、不回显（响应不回密码）。
      </p>
      <template #footer>
        <el-button
          data-testid="omp-customer-reset-dialog-cancel"
          @click="requestCloseReset(() => (resetDialog.visible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-customer-reset-dialog-confirm"
          :loading="resetSaving"
          :disabled="resetSaving"
          @click="submitResetPassword"
          >确认重置</el-button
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
.dialog-error {
  margin-bottom: 12px;
}
.toolbar {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
  align-items: center;
  flex-wrap: wrap;
}
.binding-warning {
  color: var(--fs-early-warning-text);
  margin-left: 4px;
}
.binding-warnings {
  margin: 0;
  padding-left: 18px;
  color: var(--fs-early-warning-text);
  font-size: 13px;
  line-height: 1.6;
}
.filter-keyword {
  width: 240px;
}
.filter-select {
  width: 150px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
}
.load-error {
  margin-bottom: 12px;
}
.pagination {
  margin-top: 12px;
}
.hint {
  color: var(--fs-text-secondary);
  font-size: 12px;
  margin-left: 8px;
}
.full-width {
  width: 100%;
}
.section-title {
  font-size: 14px;
  margin: 14px 0 8px;
}
.billing-input {
  width: 180px;
}
.billing-input-sm {
  width: 120px;
}
.credit-form {
  margin-top: 12px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
.balance-negative{color:var(--fs-exception);font-weight:700}
.balance-low{color:var(--fs-early-warning-text);font-weight:700}
</style>
