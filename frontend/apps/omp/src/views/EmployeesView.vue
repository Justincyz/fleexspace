<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  canDisableEmployeeActor,
  createOmpEmployee,
  disableEmployeeLocal,
  disableOmpEmployee,
  emergencyDisableLocal,
  emergencyDisableOmpEmployee,
  employeeStatusLabel,
  enableEmployeeLocal,
  getApiClient,
  getMockResponsibilityState,
  getOmpEmployee,
  getOmpEmployeeDisablePreview,
  getOmpResponsibilityFallback,
  isEmployeeAdminActor,
  isHighestAdminActor,
  isRealApiMode,
  listOmpCustomers,
  listOmpEmployeeCandidates,
  listOmpEmployees,
  listOmpResponsibilityVacuumTodos,
  listOmpRoles,
  listOmpWarehouses,
  listVacuumTodosLocal,
  MOCK_CUSTOMERS,
  MOCK_PLATFORM_ROLES,
  MOCK_WAREHOUSE_RECORDS,
  mockResponsibilityActor,
  previewDisableLocal,
  resolveOmpResponsibilityVacuumTodo,
  resolveVacuumTodoLocal,
  responsibilityEmployeeView,
  setFallbackLocal,
  setOmpEmployeeDataScope,
  setOmpEmployeeStatus,
  setOmpEmployeeSuperior,
  setOmpResponsibilityFallback,
  setSuperiorLocal,
  type EmployeeDisablePreviewDto,
  type EmployeeDisableResultDto,
  type EmployeeDto,
  type EmployeeStatus,
  type PlatformRoleOptionDto,
  type ResponsibilityActor,
  type ResponsibilityFallbackDto,
  type ResponsibilityVacuumTodoDto,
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
import { confirmBox } from '../confirm'
import { session } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadFallbackSeq = useRequestSeq()
const loadTodosSeq = useRequestSeq()
const loadRealListSeq = useRequestSeq()
const loadAllRealEmployeesSeq = useRequestSeq()

/**
 * 员工账号 + 员工责任面（P0011，契约 OMP v1.0.23）：上级列/绑定客户数/直属
 * 下属数/兜底标记、「未设上级」与按上级筛选、上级选择器、兜底责任管理员指定、
 * 停用两步（预览弹窗：绑定清单+在途数+解析链+唯一可见拦截清单+blockers/
 * warnings 区分+canDisable 门控；确认原子转交+结果汇总）、紧急停用（仅最高
 * 管理员、原因必填+二次确认）、数据范围真空待办队列。
 * real 模式判定真源为后端端点；mock 模式走 shared 责任引擎同语义供数
 * （三维唯一可见/解析链/不可达标红与后端逐项同源），跨页与客户面同状态。
 * 候选员工集 real 走候选专用端点全量下发（盘点 A8，契约 OMP v1.0.33，§51 登记①销项）。
 */
const realMode = isRealApiMode()
const roles = MOCK_PLATFORM_ROLES
const warehouseOptions = MOCK_WAREHOUSE_RECORDS.map((w) => ({ code: w.code, name: w.name }))
const customerOptions = MOCK_CUSTOMERS.map((c) => ({ code: c.code, name: c.name }))

function roleName(roleId: string): string {
  return roles.find((r) => r.id === roleId)?.name ?? roleId
}

function errorText(error: unknown): string {
  return pageErrorText(error)
}

// ---------------------------------------------------------------------------
// actor（权限呈现门控；后端 403/409 原文为最终判定）
// ---------------------------------------------------------------------------

const mockState = getMockResponsibilityState()
const mockVersion = ref(0)

const actor = computed<ResponsibilityActor>(() => {
  if (!realMode) {
    void mockVersion.value
    return mockResponsibilityActor(mockState, session.result?.profile.account)
  }
  const account = session.result?.profile.account ?? ''
  return {
    account,
    employeeId: allRealEmployees.value.find((e) => e.account === account)?.id ?? null,
    permissions: session.result?.permissions ?? [],
  }
})
const isHighestAdmin = computed(() => isHighestAdminActor(actor.value))
const isEmployeeAdmin = computed(() => isEmployeeAdminActor(actor.value))
const canDisable = computed(() => canDisableEmployeeActor(actor.value))

// ---------------------------------------------------------------------------
// 兜底责任管理员 + 真空待办（双模式共用呈现）
// ---------------------------------------------------------------------------

const fallback = ref<ResponsibilityFallbackDto>({ employeeId: null, account: null, name: null })
const fallbackSelectId = ref<number | ''>('')
const fallbackError = ref('')
/**
 * 深挖二十二轮：员工候选名单加载失败独立明示（兜底栏下方），不再吞成空名单；
 * 刷新失败保留旧名单，依赖候选集的保存入口在失败态拦截报根因、不发请求。
 */
const candidatesError = ref('')

const todos = ref<ResponsibilityVacuumTodoDto[]>([])
const todoStatusFilter = ref('PENDING')
const todoError = ref('')

async function loadFallback() {
  const isCurrentLoadFallback = loadFallbackSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  fallbackError.value = ''
  try {
    fallback.value = realMode
      ? await getOmpResponsibilityFallback(getApiClient())
      : (() => {
          const emp =
            mockState.fallbackEmployeeId === null
              ? undefined
              : mockState.employees.find((e) => e.id === mockState.fallbackEmployeeId)
          return {
            employeeId: mockState.fallbackEmployeeId,
            account: emp?.account ?? null,
            name: emp?.name ?? null,
          }
        })()
    if (!isCurrentLoadFallback()) return
    fallbackSelectId.value = fallback.value.employeeId ?? ''
  } catch (error) {
    if (!isCurrentLoadFallback()) return
    fallbackError.value = errorText(error)
  }
}

async function saveFallback() {
  if (candidatesError.value) {
    fallbackError.value = `${candidatesError.value}；无法确认兜底候选，请重试`
    return
  }
  if (fallbackSelectId.value === '') {
    fallbackError.value = '请选择兜底责任管理员（须启用员工）'
    return
  }
  fallbackError.value = ''
  try {
    if (realMode) {
      fallback.value = await setOmpResponsibilityFallback(getApiClient(), fallbackSelectId.value)
      void loadRealList()
      void loadAllRealEmployees()
    } else {
      const result = setFallbackLocal(mockState, fallbackSelectId.value, actor.value)
      if (!result.ok || !result.value) throw new Error(`${pageErrorText(result)}`)
      fallback.value = result.value
      mockVersion.value += 1
    }
    ElMessage.success(`兜底责任管理员已指定为 ${fallback.value.account ?? ''}`)
  } catch (error) {
    fallbackError.value = errorText(error)
  }
}

async function loadTodos() {
  const isCurrentLoadTodos = loadTodosSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  todoError.value = ''
  try {
    if (realMode) {
      todos.value = await listOmpResponsibilityVacuumTodos(getApiClient(), {
        status: todoStatusFilter.value || undefined,
      })
    } else {
      void mockVersion.value
      const result = listVacuumTodosLocal(mockState, actor.value, {
        status: todoStatusFilter.value || undefined,
      })
      if (!result.ok || !result.value) throw new Error(`${pageErrorText(result)}`)
      todos.value = result.value
    }
    if (!isCurrentLoadTodos()) return
  } catch (error) {
    if (!isCurrentLoadTodos()) return
    todoError.value = errorText(error)
    todos.value = []
  }
}

async function resolveTodo(todo: ResponsibilityVacuumTodoDto) {
  todoError.value = ''
  try {
    if (realMode) {
      await resolveOmpResponsibilityVacuumTodo(getApiClient(), todo.id)
    } else {
      const result = resolveVacuumTodoLocal(mockState, todo.id, actor.value)
      if (!result.ok) throw new Error(`${pageErrorText(result)}`)
      mockVersion.value += 1
    }
    ElMessage.success(`真空待办 #${todo.id} 已出清`)
    void loadTodos()
  } catch (error) {
    todoError.value = errorText(error)
  }
}

const dimensionLabel: Record<string, string> = {
  WMS_WAREHOUSE: 'WMS 可见仓',
  OMP_WAREHOUSE: 'OMP 可见仓',
  VISIBLE_CUSTOMER: '可见客户',
}

// ---------------------------------------------------------------------------
// 停用预览两步 + 紧急停用（双模式共用弹窗，数据源分流）
// ---------------------------------------------------------------------------

interface EmployeeRef {
  id: number
  account: string
  name: string
}

const previewVisible = ref(false)
const previewEmployee = ref<EmployeeRef | null>(null)
const preview = ref<EmployeeDisablePreviewDto | null>(null)
const previewError = ref('')
const previewTransferTargetId = ref<number | ''>('')
const previewFallbackId = ref<number | ''>('')
const disableResult = ref<EmployeeDisableResultDto | null>(null)
// 深挖三十轮：停用预览脏守卫——转交目标/兜底选择为可编辑输入，
// 打开 markClean、取消走 requestClose、before-close 拦 X/ESC/遮罩
const {
  markClean: markPreviewClean,
  onClosed: onPreviewClosed,
  beforeClose: previewBeforeClose,
  saving: previewSaving,
  runSaving: runPreviewSaving,
  requestClose: requestClosePreview,
} = useDirtyFormDialog(
  () =>
    previewVisible.value
      ? { transferTargetId: previewTransferTargetId.value, fallbackId: previewFallbackId.value }
      : null,
  {
    leave: 'omp-employees-disable-preview-dirty-leave-dialog',
    close: 'omp-employees-disable-preview-dirty-close-dialog',
  },
)

const emergencyVisible = ref(false)
const emergencyEmployee = ref<EmployeeRef | null>(null)
const emergencyReason = ref('')
const emergencyFallbackId = ref<number | ''>('')
const emergencySecondConfirm = ref(false)
const emergencyError = ref('')
// 深挖二十六轮：紧急停用弹窗脏守卫（原因/兜底/二次确认，排除 visible/error）
// 深挖三十轮：停用预览弹窗含转交目标/兜底两个可编辑选择（非只读），
// 同接脏守卫（快照两选择值，见下方 preview 守卫）
const {
  markClean: markEmergencyClean,
  onClosed: onEmergencyClosed,
  beforeClose: emergencyBeforeClose,
  saving: emergencySaving,
  runSaving: runEmergencySaving,
  requestClose: requestCloseEmergency,
} = useDirtyFormDialog(
  () =>
    emergencyVisible.value
      ? {
          reason: emergencyReason.value,
          fallbackId: emergencyFallbackId.value,
          secondConfirm: emergencySecondConfirm.value,
        }
      : null,
  {
    leave: 'omp-employees-emergency-dirty-leave-dialog',
    close: 'omp-employees-emergency-dirty-close-dialog',
  },
)

/** 全部员工候选集（real 候选端点全量；mock 状态全量） */
const allRealEmployees = ref<EmployeeDto[]>([])
const allEmployees = computed<EmployeeRef[]>(() => {
  if (realMode) {
    return allRealEmployees.value.map((e) => ({ id: e.id, account: e.account, name: e.name }))
  }
  void mockVersion.value
  return mockState.employees.map((e) => ({ id: e.id, account: e.account, name: e.name }))
})
const enabledCandidates = computed(() => {
  const enabledIds = new Set(
    realMode
      ? allRealEmployees.value.filter((e) => e.status === 'ENABLED').map((e) => e.id)
      : mockState.employees.filter((e) => e.status === 'ENABLED').map((e) => e.id),
  )
  void mockVersion.value
  return allEmployees.value.filter((e) => enabledIds.has(e.id))
})

function superiorIdOf(id: number): number | null {
  if (realMode) {
    return allRealEmployees.value.find((e) => e.id === id)?.superiorEmployeeId ?? null
  }
  return mockState.employees.find((e) => e.id === id)?.superiorEmployeeId ?? null
}

/** 转交目标改选候选 = 启用祖先 + 兜底管理员（与后端改选校验同集） */
const previewTargetCandidates = computed<EmployeeRef[]>(() => {
  const employee = previewEmployee.value
  if (!employee) return []
  const enabled = new Map(enabledCandidates.value.map((e) => [e.id, e]))
  const result: EmployeeRef[] = []
  const seen = new Set<number>([employee.id])
  let cursor = superiorIdOf(employee.id)
  while (cursor !== null && !seen.has(cursor)) {
    seen.add(cursor)
    const candidate = enabled.get(cursor)
    if (candidate) result.push(candidate)
    cursor = superiorIdOf(cursor)
  }
  const fbId = preview.value?.fallbackAdministratorId ?? fallback.value.employeeId
  if (
    fbId !== null &&
    fbId !== undefined &&
    enabled.has(fbId) &&
    !result.some((r) => r.id === fbId)
  ) {
    result.push(enabled.get(fbId) as EmployeeRef)
  }
  return result
})

const previewNeedsFallback = computed(
  () =>
    preview.value?.blockers.some(
      (b) => b.code === 'FALLBACK_NOT_DESIGNATED' || b.code === 'FALLBACK_SUCCESSOR_REQUIRED',
    ) ?? false,
)

// 深挖三十轮：预览请求序号——改选乱序/关开另一员工时旧预览不落入
let previewLoadSeq = 0
async function loadPreview() {
  const employee = previewEmployee.value
  if (!employee) return
  const seq = ++previewLoadSeq
  const isCurrent = () => seq === previewLoadSeq && previewEmployee.value?.id === employee.id
  previewError.value = ''
  try {
    if (realMode) {
      const result = await getOmpEmployeeDisablePreview(getApiClient(), employee.id, {
        transferTargetEmployeeId:
          previewTransferTargetId.value === '' ? undefined : previewTransferTargetId.value,
        fallbackAdministratorId:
          previewFallbackId.value === '' ? undefined : previewFallbackId.value,
      })
      if (!isCurrent()) return
      preview.value = result
    } else {
      const result = previewDisableLocal(mockState, employee.id, actor.value, {
        transferTargetEmployeeId:
          previewTransferTargetId.value === '' ? undefined : previewTransferTargetId.value,
        fallbackAdministratorId:
          previewFallbackId.value === '' ? undefined : previewFallbackId.value,
      })
      if (!result.ok || !result.value) throw new Error(`${pageErrorText(result)}`)
      if (!isCurrent()) return
      preview.value = result.value
    }
  } catch (error) {
    if (!isCurrent()) return
    previewError.value = errorText(error)
    preview.value = null
  }
}

function openDisablePreview(employee: EmployeeRef) {
  previewEmployee.value = employee
  preview.value = null
  disableResult.value = null
  previewTransferTargetId.value = ''
  previewFallbackId.value = ''
  previewVisible.value = true
  markPreviewClean()
  void loadPreview()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function confirmDisable(...args: Parameters<typeof confirmDisableInner>) {
  await runPreviewSaving(async () => {
    await confirmDisableInner(...args)
  })
}
async function confirmDisableInner() {
  const employee = previewEmployee.value
  if (!employee || !preview.value?.canDisable) return
  previewError.value = ''
  const payload = {
    transferTargetEmployeeId:
      previewTransferTargetId.value === '' ? null : previewTransferTargetId.value,
    fallbackAdministratorId: previewFallbackId.value === '' ? null : previewFallbackId.value,
  }
  try {
    if (realMode) {
      disableResult.value = await disableOmpEmployee(getApiClient(), employee.id, payload)
      void loadRealList()
      void loadAllRealEmployees()
      void loadFallback()
      if (realDetail.value?.id === employee.id)
        void selectRealEmployee(employee.id, { force: true })
    } else {
      const result = disableEmployeeLocal(mockState, employee.id, actor.value, payload)
      if (!result.ok || !result.value) throw new Error(`${pageErrorText(result)}`)
      disableResult.value = result.value
      mockVersion.value += 1
      void loadFallback()
    }
    // 选择已被停用动作消费，结果汇总关闭不再报脏
    markPreviewClean()
    void loadTodos()
  } catch (error) {
    // 409 拦截原文呈现并重拉预览（确认时服务端复检口径）
    previewError.value = errorText(error)
    void loadPreview()
  }
}

/** 去扩数据范围：跳接替人（转交目标优先）的数据范围维护面 */
async function goExpandScope() {
  const successorId =
    preview.value?.transferTarget?.employeeId ??
    enabledCandidates.value.find((e) => e.id !== previewEmployee.value?.id)?.id
  if (successorId === undefined) {
    ElMessage.error(
      candidatesError.value
        ? `${candidatesError.value}；无可用接替人，无法定位数据范围维护面`
        : '无可用接替人，无法定位数据范围维护面',
    )
    return
  }
  if (realMode) {
    // 深挖二十四轮：先经切换确认（脏时弹 switch 确认），确认且加载成功后
    // 才关预览弹窗；取消/加载失败预览保持开、详情与编辑态原样保留
    const switched = await selectRealEmployee(successorId)
    if (!switched) return
    markPreviewClean()
    previewVisible.value = false
    ElMessage.info('已定位接替人详情，请在下方数据范围区扩范围后重新停用预览')
  } else {
    markPreviewClean()
    previewVisible.value = false
    const row = mockRows.value.find((r) => r.id === successorId)
    if (row) openEdit(row)
    ElMessage.info('已打开接替人编辑，请扩数据范围后重新停用预览')
  }
}

function openEmergency(employee: EmployeeRef) {
  emergencyEmployee.value = employee
  emergencyReason.value = ''
  emergencyFallbackId.value = ''
  emergencySecondConfirm.value = false
  emergencyError.value = ''
  emergencyVisible.value = true
  markEmergencyClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function confirmEmergency(...args: Parameters<typeof confirmEmergencyInner>) {
  await runEmergencySaving(async () => {
    await confirmEmergencyInner(...args)
  })
}
async function confirmEmergencyInner() {
  const employee = emergencyEmployee.value
  if (!employee) return
  emergencyError.value = ''
  if (!emergencyReason.value.trim()) {
    emergencyError.value = '紧急停用原因不能为空'
    return
  }
  if (!emergencySecondConfirm.value) {
    emergencyError.value = '请勾选二次确认'
    return
  }
  if (emergencyFallbackId.value === '' && candidatesError.value) {
    emergencyError.value = `${candidatesError.value}；未选兜底管理员且候选名单不可用，已拦截紧急停用，请重试`
    return
  }
  const payload = {
    reason: emergencyReason.value.trim(),
    fallbackAdministratorId: emergencyFallbackId.value === '' ? null : emergencyFallbackId.value,
  }
  try {
    if (realMode) {
      disableResult.value = await emergencyDisableOmpEmployee(getApiClient(), employee.id, payload)
      void loadRealList()
      void loadAllRealEmployees()
      void loadFallback()
      if (realDetail.value?.id === employee.id)
        void selectRealEmployee(employee.id, { force: true })
    } else {
      const result = emergencyDisableLocal(mockState, employee.id, payload.reason, actor.value, {
        fallbackAdministratorId: payload.fallbackAdministratorId,
      })
      if (!result.ok || !result.value) throw new Error(`${pageErrorText(result)}`)
      disableResult.value = result.value
      mockVersion.value += 1
      void loadFallback()
    }
    markEmergencyClean()
    emergencyVisible.value = false
    previewEmployee.value = employee
    preview.value = null
    previewVisible.value = true
    markPreviewClean()
    void loadTodos()
  } catch (error) {
    emergencyError.value = errorText(error)
  }
}

function resultTargetText(): string {
  const targetId = disableResult.value?.transferTargetEmployeeId
  if (targetId === null || targetId === undefined) return '—'
  const target = allEmployees.value.find((e) => e.id === targetId)
  return target ? `${target.name}（${target.account}）` : `#${targetId}`
}

// ===========================================================================
// mock 模式：责任状态全量供数（筛选/分页本地同语义）
// ===========================================================================

interface MockEmployeeRow {
  id: number
  account: string
  name: string
  roleId: string
  visibleWarehousesWms: string[]
  visibleWarehousesOmp: string[]
  visibleCustomers: string[]
  status: '启用' | '停用'
  superiorEmployeeId: number | null
  superiorAccount: string | null
  superiorName: string | null
  boundCustomerCount: number
  directSubordinateCount: number
  fallbackAdministrator: boolean
}

const warehouseCodeById = new Map(mockState.warehouses.map((w) => [w.id, w.code]))
const customerCodeById = new Map(mockState.customers.map((c) => [c.id, c.code]))
const warehouseIdByCode = new Map(mockState.warehouses.map((w) => [w.code, w.id]))
const customerIdByCode = new Map(mockState.customers.map((c) => [c.code, c.id]))

const mockRoleByAccount: Record<string, string> = {
  admin: 'r-admin',
  musetestwms: 'r-wms',
}

const mockRows = computed<MockEmployeeRow[]>(() => {
  void mockVersion.value
  return mockState.employees.map((e) => {
    const view = responsibilityEmployeeView(mockState, e)
    return {
      id: e.id,
      account: e.account,
      name: e.name,
      roleId: mockRoleByAccount[e.account] ?? 'r-ops',
      visibleWarehousesWms: e.wmsVisibleWarehouseIds.map(
        (id) => warehouseCodeById.get(id) ?? `#${id}`,
      ),
      visibleWarehousesOmp: e.ompVisibleWarehouseIds.map(
        (id) => warehouseCodeById.get(id) ?? `#${id}`,
      ),
      visibleCustomers: e.visibleCustomerIds.map((id) => customerCodeById.get(id) ?? `#${id}`),
      status: employeeStatusLabel(e.status) as '启用' | '停用',
      superiorEmployeeId: view.superiorEmployeeId,
      superiorAccount: view.superiorAccount,
      superiorName: view.superiorName,
      boundCustomerCount: view.boundCustomerCount,
      directSubordinateCount: view.directSubordinateCount,
      fallbackAdministrator: view.fallbackAdministrator,
    }
  })
})

const mockFilterInput = reactive({
  keyword: '',
  status: '',
  withoutSuperior: false,
  superiorId: '' as number | '',
})
const mockApplied = reactive({
  keyword: '',
  status: '',
  withoutSuperior: false,
  superiorId: '' as number | '',
})
const mockPage = ref(1)
const mockPageSize = ref(20)
const mockFiltered = computed(() => {
  const keyword = mockApplied.keyword.trim().toLowerCase()
  return mockRows.value
    .filter(
      (row) =>
        !keyword ||
        row.account.toLowerCase().includes(keyword) ||
        row.name.toLowerCase().includes(keyword),
    )
    .filter(
      (row) =>
        !mockApplied.status ||
        (mockApplied.status === 'ENABLED' && row.status === '启用') ||
        (mockApplied.status === 'DISABLED' && row.status === '停用'),
    )
    .filter((row) => !mockApplied.withoutSuperior || row.superiorEmployeeId === null)
    .filter(
      (row) => mockApplied.superiorId === '' || row.superiorEmployeeId === mockApplied.superiorId,
    )
})
const mockPaged = computed(() => ({
  items: mockFiltered.value.slice(
    (mockPage.value - 1) * mockPageSize.value,
    mockPage.value * mockPageSize.value,
  ),
  total: mockFiltered.value.length,
}))

function applyMockFilters() {
  Object.assign(mockApplied, mockFilterInput)
  mockPage.value = 1
}

function resetMockFilters() {
  Object.assign(mockFilterInput, {
    keyword: '',
    status: '',
    withoutSuperior: false,
    superiorId: '',
  })
  applyMockFilters()
}

function scopeText(codes: string[]): string {
  return codes.length ? codes.join('、') : '无'
}

const dialogVisible = ref(false)
const editingId = ref<number | null>(null)
const dialogError = ref('')
const form = reactive({
  account: '',
  name: '',
  roleId: '',
  visibleWarehousesWms: [] as string[],
  visibleWarehousesOmp: [] as string[],
  visibleCustomers: [] as string[],
  status: '启用' as '启用' | '停用',
  superiorId: '' as number | '',
})

// 深挖九轮：员工编辑弹窗脏守卫；D-97-01 扩 real 新建弹窗（此前仅 mock 分支）
const realCreateVisible = ref(false)
const realCreateError = ref('')
const realCreateForm = reactive({
  account: '',
  name: '',
  password: '',
  superiorId: '' as number | '',
  roleId: '' as number | '',
})
const employeeDirtyTracker = createDirtyTracker(form)
const realCreateDirtyTracker = createDirtyTracker(realCreateForm)
const isEmployeeFormDirty = () => employeeDirtyTracker.isDirty(form)
const isRealCreateDirty = () => realCreateDirtyTracker.isDirty(realCreateForm)
// 深挖二十四轮：real 详情面板（数据范围+上级）脏态 OR 进同一离开守卫，
// 不新增第二个守卫；isDetailDirty 定义在详情面（函数声明提升，回调时求值）
useDirtyLeaveGuard(
  () =>
    (dialogVisible.value && isEmployeeFormDirty()) ||
    (realCreateVisible.value && isRealCreateDirty()) ||
    isDetailDirty(),
  'omp-employees-dirty-leave-dialog',
)
// 深挖二十四轮：两弹窗关闭路（X/ESC/遮罩/取消）与离开守卫共用各自裸判定
const {
  beforeClose: employeeBeforeClose,
  saving: employeeSaving,
  runSaving: runEmployeeSaving,
  requestClose: requestCloseEmployee,
} = useDirtyDialogClose(isEmployeeFormDirty, 'omp-employees-dirty-close-dialog')
const {
  beforeClose: realCreateBeforeClose,
  saving: realCreateSaving,
  runSaving: runRealCreateSaving,
  requestClose: requestCloseRealCreate,
} = useDirtyDialogClose(isRealCreateDirty, 'omp-employees-real-create-dirty-close-dialog')

function openCreate() {
  editingId.value = null
  dialogError.value = ''
  Object.assign(form, {
    account: '',
    name: '',
    roleId: roles[0]?.id ?? '',
    visibleWarehousesWms: [],
    visibleWarehousesOmp: [],
    visibleCustomers: [],
    status: '启用',
    superiorId: '',
  })
  dialogVisible.value = true
  employeeDirtyTracker.markClean(form)
}

function openEdit(row: MockEmployeeRow) {
  editingId.value = row.id
  dialogError.value = ''
  Object.assign(form, {
    account: row.account,
    name: row.name,
    roleId: row.roleId,
    visibleWarehousesWms: [...row.visibleWarehousesWms],
    visibleWarehousesOmp: [...row.visibleWarehousesOmp],
    visibleCustomers: [...row.visibleCustomers],
    status: row.status,
    superiorId: row.superiorEmployeeId ?? '',
  })
  dialogVisible.value = true
  employeeDirtyTracker.markClean(form)
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveEmployee(...args: Parameters<typeof saveEmployeeInner>) {
  await runEmployeeSaving(async () => {
    await saveEmployeeInner(...args)
  })
}
function saveEmployeeInner() {
  dialogError.value = ''
  if (!form.account.trim()) return ElMessage.error('员工账号不能为空')
  if (!form.roleId) return ElMessage.error('角色不能为空')
  const superiorId = form.superiorId === '' ? null : form.superiorId
  if (editingId.value === null) {
    if (mockState.employees.some((e) => e.account === form.account.trim())) {
      return ElMessage.error('员工账号已存在')
    }
    const id = mockState.nextEmployeeId++
    mockState.employees.push({
      id,
      account: form.account.trim(),
      name: form.name,
      status: form.status === '启用' ? 'ENABLED' : 'DISABLED',
      roleId: null,
      wmsVisibleWarehouseIds: form.visibleWarehousesWms
        .map((c) => warehouseIdByCode.get(c))
        .filter((v): v is number => v !== undefined),
      ompVisibleWarehouseIds: form.visibleWarehousesOmp
        .map((c) => warehouseIdByCode.get(c))
        .filter((v): v is number => v !== undefined),
      visibleCustomerIds: form.visibleCustomers
        .map((c) => customerIdByCode.get(c))
        .filter((v): v is number => v !== undefined),
      superiorEmployeeId: null,
      ompPermissions: [],
    })
    if (superiorId !== null) {
      const result = setSuperiorLocal(mockState, id, superiorId, actor.value)
      if (!result.ok) {
        mockState.employees = mockState.employees.filter((e) => e.id !== id)
        dialogError.value = `${pageErrorText(result)}`
        return
      }
    } else {
      ElMessage.warning('未设上级：停用转交将走兜底链，请尽快在「未设上级」清单补齐')
    }
    mockVersion.value += 1
    ElMessage.success('员工已创建')
  } else {
    const employee = mockState.employees.find((e) => e.id === editingId.value)
    if (!employee) return
    if (employee.status === 'ENABLED' && form.status === '停用') {
      dialogVisible.value = false
      openDisablePreview({ id: employee.id, account: employee.account, name: employee.name })
      ElMessage.info('停用须走停用预览两步（转交+唯一可见拦截复检）')
      return
    }
    const superiorResult = setSuperiorLocal(mockState, employee.id, superiorId, actor.value)
    if (!superiorResult.ok) {
      dialogError.value = `${pageErrorText(superiorResult)}`
      return
    }
    employee.name = form.name
    employee.wmsVisibleWarehouseIds = form.visibleWarehousesWms
      .map((c) => warehouseIdByCode.get(c))
      .filter((v): v is number => v !== undefined)
    employee.ompVisibleWarehouseIds = form.visibleWarehousesOmp
      .map((c) => warehouseIdByCode.get(c))
      .filter((v): v is number => v !== undefined)
    employee.visibleCustomerIds = form.visibleCustomers
      .map((c) => customerIdByCode.get(c))
      .filter((v): v is number => v !== undefined)
    if (employee.status === 'DISABLED' && form.status === '启用') {
      const enabled = enableEmployeeLocal(mockState, employee.id, actor.value)
      if (!enabled.ok) {
        dialogError.value = `${pageErrorText(enabled)}`
        return
      }
    }
    mockVersion.value += 1
    void loadFallback()
    ElMessage.success('员工已保存')
  }
  dialogVisible.value = false
}

function enableMockEmployee(row: MockEmployeeRow) {
  const result = enableEmployeeLocal(mockState, row.id, actor.value)
  if (!result.ok) return ElMessage.error(`${pageErrorText(result)}`)
  mockVersion.value += 1
  ElMessage.success(`员工 ${row.account} 已启用（已转交客户不拉回）`)
}

// ===========================================================================
// real 模式：列表 + 详情 + 数据范围 + 上级维护 + 新建
// ===========================================================================

const realFilterInput = reactive({
  keyword: '',
  status: '' as EmployeeStatus | '',
  withoutSuperior: false,
  superiorId: '' as number | '',
})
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
const scopeSnapshot = ref<{
  wmsVisibleWarehouseIds: number[]
  ompVisibleWarehouseIds: number[]
  visibleCustomerIds: number[]
} | null>(null)
const realSuperiorSelectId = ref<number | ''>('')
const realSuperiorError = ref('')

/** real 角色候选（盘点 A20，契约 OMP v1.0.35 GET /api/omp/roles） */
const realRoleOptions = ref<PlatformRoleOptionDto[]>([])

function realFail(error: unknown) {
  realError.value = errorText(error)
}

async function loadRealList() {
  const isCurrentLoadRealList = loadRealListSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  realError.value = ''
  try {
    const page = await listOmpEmployees(getApiClient(), {
      keyword: realFilterInput.keyword.trim() || undefined,
      status: realFilterInput.status || undefined,
      withoutSuperior: realFilterInput.withoutSuperior || undefined,
      superiorEmployeeId:
        realFilterInput.superiorId === '' ? undefined : realFilterInput.superiorId,
      page: realCurrentPage.value - 1,
      size: realPageSize.value,
    })
    if (!isCurrentLoadRealList()) return
    realRows.value = page.items
    realTotal.value = page.total
  } catch (error) {
    if (!isCurrentLoadRealList()) return
    realFail(error)
  }
}

/** 候选集（上级/兜底/转交目标选择器）：候选端点全量下发不截断，失败不阻断主列表
 * 但必须明示（candidatesError）且保留旧名单，不吞成空集 */
async function loadAllRealEmployees() {
  const isCurrentLoadAllRealEmployees = loadAllRealEmployeesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    allRealEmployees.value = (await listOmpEmployeeCandidates(getApiClient())) ?? []
    if (!isCurrentLoadAllRealEmployees()) return
    candidatesError.value = ''
  } catch (error) {
    if (!isCurrentLoadAllRealEmployees()) return
    candidatesError.value = `员工候选名单加载失败：${errorText(error)}`
  }
}

function applyRealFilters() {
  realCurrentPage.value = 1
  void loadRealList()
}

function resetRealFilters() {
  Object.assign(realFilterInput, {
    keyword: '',
    status: '',
    withoutSuperior: false,
    superiorId: '',
  })
  applyRealFilters()
}

function onRealSizeChange() {
  realCurrentPage.value = 1
  void loadRealList()
}

function sameIdSet(a: number[], b: number[]): boolean {
  return (
    JSON.stringify([...a].sort((x, y) => x - y)) === JSON.stringify([...b].sort((x, y) => x - y))
  )
}

/**
 * 深挖二十四轮：详情面板脏判定——数据范围三维与快照同集比较（顺序不敏感，
 * 复用既有 sameIdSet 不新建 tracker）；上级选择与详情回读值比较。
 */
function isScopeDirty(): boolean {
  const snapshot = scopeSnapshot.value
  if (!realDetail.value || !snapshot) return false
  return (
    !sameIdSet(scopeForm.wmsVisibleWarehouseIds, snapshot.wmsVisibleWarehouseIds) ||
    !sameIdSet(scopeForm.ompVisibleWarehouseIds, snapshot.ompVisibleWarehouseIds) ||
    !sameIdSet(scopeForm.visibleCustomerIds, snapshot.visibleCustomerIds)
  )
}
function isSuperiorDirty(): boolean {
  return (
    !!realDetail.value && realSuperiorSelectId.value !== (realDetail.value.superiorEmployeeId ?? '')
  )
}
function isDetailDirty(): boolean {
  return isScopeDirty() || isSuperiorDirty()
}

/**
 * 详情回填（深挖二十四轮交叉保存保留）：preserveScope 保留 scopeForm
 * 编辑态且 scopeSnapshot 不动（保存上级/启用后范围修改不丢、仍脏）；
 * preserveSuperior 保留上级选择（保存范围后上级修改不丢）。
 */
function applyDetail(
  dto: EmployeeDto,
  opts: { preserveScope?: boolean; preserveSuperior?: boolean } = {},
) {
  realDetail.value = dto
  if (!opts.preserveScope) {
    scopeForm.wmsVisibleWarehouseIds = [...dto.wmsVisibleWarehouseIds]
    scopeForm.ompVisibleWarehouseIds = [...dto.ompVisibleWarehouseIds]
    scopeForm.visibleCustomerIds = [...dto.visibleCustomerIds]
    scopeSnapshot.value = {
      wmsVisibleWarehouseIds: [...dto.wmsVisibleWarehouseIds],
      ompVisibleWarehouseIds: [...dto.ompVisibleWarehouseIds],
      visibleCustomerIds: [...dto.visibleCustomerIds],
    }
  }
  if (!opts.preserveSuperior) {
    realSuperiorSelectId.value = dto.superiorEmployeeId ?? ''
  }
  realSuperiorError.value = ''
}

/**
 * 切换详情员工（深挖二十四轮）：非 force 且详情脏时先确认丢弃，取消不拉取；
 * 加载失败保留旧 realDetail/scopeForm 只报错。返回是否切换成功
 * （goExpandScope 据此决定是否关预览弹窗）。停用/紧急停用后刷新走 force。
 */
async function selectRealEmployee(id: number, opts: { force?: boolean } = {}): Promise<boolean> {
  if (!opts.force && isDetailDirty()) {
    try {
      await confirmBox('当前员工数据范围/上级有未保存修改，切换员工将丢弃，继续？', '未保存修改', {
        type: 'warning',
        testId: 'omp-employees-scope-switch-dirty-dialog',
      })
    } catch {
      return false
    }
  }
  realError.value = ''
  try {
    applyDetail(await getOmpEmployee(getApiClient(), id))
    return true
  } catch (error) {
    realFail(error)
    return false
  }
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
    applyDetail(dto, { preserveSuperior: true })
    ElMessage.success(`员工 ${dto.account} 数据范围已保存`)
    void loadRealList()
    void loadAllRealEmployees()
  } catch (error) {
    realFail(error)
  }
}

async function saveRealSuperior() {
  const detail = realDetail.value
  if (!detail) return
  if (candidatesError.value) {
    realSuperiorError.value = `${candidatesError.value}；无法确认上级候选，请重试`
    return
  }
  realSuperiorError.value = ''
  try {
    const dto = await setOmpEmployeeSuperior(
      getApiClient(),
      detail.id,
      realSuperiorSelectId.value === '' ? null : realSuperiorSelectId.value,
    )
    applyDetail(dto, { preserveScope: true })
    ElMessage.success(
      dto.superiorAccount
        ? `员工 ${dto.account} 上级已设为 ${dto.superiorAccount}`
        : `员工 ${dto.account} 上级已清除（未设上级）`,
    )
    void loadRealList()
    void loadAllRealEmployees()
  } catch (error) {
    // 环路/停用上级等后端校验原文呈现
    realSuperiorError.value = errorText(error)
  }
}

async function enableRealEmployee(employee: EmployeeRef) {
  realError.value = ''
  try {
    const dto = await setOmpEmployeeStatus(getApiClient(), employee.id, 'ENABLED')
    if (realDetail.value?.id === employee.id)
      applyDetail(dto, { preserveScope: true, preserveSuperior: true })
    ElMessage.success(`员工 ${dto.account} 已启用（已转交客户不拉回）`)
    void loadRealList()
    void loadAllRealEmployees()
  } catch (error) {
    realFail(error)
  }
}

async function openRealCreate() {
  realCreateError.value = ''
  Object.assign(realCreateForm, { account: '', name: '', password: '', superiorId: '', roleId: '' })
  realCreateVisible.value = true
  realCreateDirtyTracker.markClean(realCreateForm)
  try {
    realRoleOptions.value = (await listOmpRoles(getApiClient())) ?? []
  } catch (error) {
    realRoleOptions.value = []
    realCreateError.value = `角色候选加载失败：${errorText(error)}`
  }
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitRealCreate(...args: Parameters<typeof submitRealCreateInner>) {
  await runRealCreateSaving(async () => {
    await submitRealCreateInner(...args)
  })
}
async function submitRealCreateInner() {
  realCreateError.value = ''
  if (!realCreateForm.account.trim() || !realCreateForm.name.trim() || !realCreateForm.password) {
    realCreateError.value = '账号、姓名、初始密码不能为空'
    return
  }
  if (realCreateForm.superiorId === '' && candidatesError.value) {
    realCreateError.value = `${candidatesError.value}；未选直属上级且候选名单不可用，已拦截创建，请重试`
    return
  }
  try {
    const dto = await createOmpEmployee(getApiClient(), {
      account: realCreateForm.account.trim(),
      name: realCreateForm.name.trim(),
      password: realCreateForm.password,
      superiorEmployeeId: realCreateForm.superiorId === '' ? null : realCreateForm.superiorId,
      roleId: realCreateForm.roleId === '' ? null : realCreateForm.roleId,
    })
    realCreateForm.password = ''
    realCreateVisible.value = false
    if (realCreateForm.superiorId === '') {
      ElMessage.warning('未设上级：停用转交将走兜底链，请尽快在「未设上级」清单补齐')
    }
    ElMessage.success(`员工 ${dto.account} 已创建`)
    void loadRealList()
    void loadAllRealEmployees()
  } catch (error) {
    realCreateError.value = errorText(error)
  }
}

onMounted(async () => {
  void loadFallback()
  void loadTodos()
  if (!realMode) return
  const client = getApiClient()
  // 深挖三十一轮：仓库/客户目录分面，一面失败另一面照常+错误明示
  const {
    values: [warehouses, customers],
    errors,
  } = await settleFaces([listOmpWarehouses(client), listOmpCustomers(client)], [null, null])
  if (warehouses)
    realWarehouseOptions.value = warehouses.map((w) => ({ id: w.id, code: w.code, name: w.name }))
  if (customers)
    realCustomerOptions.value = customers.map((c) => ({ id: c.id, code: c.code, name: c.name }))
  if (errors.length) realFail(errors[0])
  void loadRealList()
  void loadAllRealEmployees()
})
</script>

<template>
  <div>
    <h2 class="page-title">员工账号</h2>

    <!-- 兜底责任管理员（P0011） -->
    <div class="fallback-bar">
      <span>
        兜底责任管理员：
        <strong v-if="fallback.employeeId"> {{ fallback.name }}（{{ fallback.account }}） </strong>
        <el-tag v-else type="warning" class="fs-early-warning">未指定</el-tag>
      </span>
      <el-select
        v-model="fallbackSelectId"
        placeholder="选择启用员工"
        clearable
        class="fallback-select"
        data-testid="omp-employees-fallback-select"
      >
        <el-option
          v-for="e in enabledCandidates"
          :key="e.id"
          :label="`${e.name}（${e.account}）`"
          :value="e.id"
        />
      </el-select>
      <el-button
        type="primary"
        :disabled="!isEmployeeAdmin"
        data-testid="omp-employees-fallback-save"
        @click="saveFallback"
        >指定兜底</el-button
      >
      <span v-if="!isEmployeeAdmin" class="hint">仅员工管理员可指定</span>
    </div>
    <el-alert
      v-if="candidatesError"
      :title="candidatesError"
      type="error"
      show-icon
      class="load-error"
      data-testid="omp-employees-candidates-error"
    />
    <el-alert
      v-if="fallbackError"
      :title="fallbackError"
      type="error"
      show-icon
      class="load-error"
      data-testid="omp-employees-fallback-error"
      @close="fallbackError = ''"
    />

    <!-- real 模式 -->
    <template v-if="realMode">
      <p class="note">
        员工列表接 GET /api/omp/employees（契约 OMP v1.0.23）：服务端分页与 keyword/status/
        未设上级/按上级筛选；行选中进详情面维护数据范围、上级与停用预览。 账号簇包期的员工 ID
        直查过渡面已随列表端点落地退役。
      </p>
      <div class="toolbar">
        <el-button type="primary" data-testid="omp-employees-real-create" @click="openRealCreate"
          >新建员工</el-button
        >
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
          <el-option label="停用" value="DISABLED" />
        </el-select>
        <el-checkbox
          v-model="realFilterInput.withoutSuperior"
          data-testid="omp-employees-real-without-superior"
          >未设上级</el-checkbox
        >
        <el-select
          v-model="realFilterInput.superiorId"
          placeholder="按上级筛选"
          clearable
          class="status-filter"
          data-testid="omp-employees-real-superior-filter"
        >
          <el-option
            v-for="e in allEmployees"
            :key="e.id"
            :label="`${e.name}（${e.account}）`"
            :value="e.id"
          />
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
        @row-click="(row: EmployeeDto) = empty-text="暂无符合条件的数据"> selectRealEmployee(row.id)"
      >
        <el-table-column prop="id" label="ID" width="60" / empty-text="暂无符合条件的数据">
        <el-table-column prop="account" label="账号" width="130" / empty-text="暂无符合条件的数据">
        <el-table-column prop="name" label="姓名" width="110" / empty-text="暂无符合条件的数据">
        <el-table-column label="状态" width="80" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            <el-tag :type="row.status === 'ENABLED' ? 'success' : 'info'">
              {{ employeeStatusLabel(row.status) }}
            </el-tag>
            <el-tag v-if="row.fallbackAdministrator" type="warning" class="fallback-tag fs-early-warning"
              >兜底</el-tag
            >
          </template>
        </el-table-column>
        <el-table-column label="上级" min-width="140" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            <span v-if="row.superiorAccount">
              {{ row.superiorName }}（{{ row.superiorAccount }}）
            </span>
            <el-tag v-else type="warning" class="fs-early-warning">未设上级</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="绑定客户" width="80" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ row.boundCustomerCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="直属下属" width="80" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ row.directSubordinateCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="角色 ID" width="80" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ row.roleId ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="200" fixed="right" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :data-testid="`omp-employees-real-row-detail-${row.id}`"
              @click.stop="selectRealEmployee(row.id)"
              >详情</el-button
            >
            <el-button
              v-if="row.status === 'ENABLED'"
              link
              type="danger"
              :disabled="!canDisable"
              :data-testid="`omp-employees-real-row-disable-${row.id}`"
              @click.stop="openDisablePreview(row)"
              >停用</el-button
            >
            <el-button
              v-else
              link
              type="primary"
              :data-testid="`omp-employees-real-row-enable-${row.id}`"
              @click.stop="enableRealEmployee(row)"
              >启用</el-button
            >
            <el-button
              v-if="row.status === 'ENABLED' && isHighestAdmin"
              link
              type="danger"
              :data-testid="`omp-employees-real-row-emergency-${row.id}`"
              @click.stop="openEmergency(row)"
              >紧急停用</el-button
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
        <el-descriptions :column="3" border data-testid="omp-employees-real-detail">
          <el-descriptions-item label="账号">{{ realDetail.account }}</el-descriptions-item>
          <el-descriptions-item label="姓名">{{ realDetail.name }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag :type="realDetail.status === 'ENABLED' ? 'success' : 'info'">
              {{ employeeStatusLabel(realDetail.status) }}
            </el-tag>
            <el-tag v-if="realDetail.fallbackAdministrator" type="warning" class="fallback-tag fs-early-warning"
              >兜底责任管理员</el-tag
            >
          </el-descriptions-item>
          <el-descriptions-item label="上级">
            <span v-if="realDetail.superiorAccount">
              {{ realDetail.superiorName }}（{{ realDetail.superiorAccount }}）
            </span>
            <el-tag v-else type="warning" class="fs-early-warning">未设上级</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="绑定客户数">
            {{ realDetail.boundCustomerCount ?? 0 }}
          </el-descriptions-item>
          <el-descriptions-item label="直属下属数">
            {{ realDetail.directSubordinateCount ?? 0 }}
          </el-descriptions-item>
          <el-descriptions-item label="角色 ID">{{
            realDetail.roleId ?? '—'
          }}</el-descriptions-item>
        </el-descriptions>
        <el-alert
          v-if="realSuperiorError"
          :title="realSuperiorError"
          type="error"
          show-icon
          class="load-error"
          data-testid="omp-employees-real-superior-error"
          @close="realSuperiorError = ''"
        />
        <el-form label-width="110px" class="scope-form">
          <el-form-item label="直属上级">
            <el-select
              v-model="realSuperiorSelectId"
              placeholder="未设上级（顶层）"
              clearable
              class="superior-select"
              data-testid="omp-employees-real-superior-select"
            >
              <el-option
                v-for="e in enabledCandidates.filter((c) => c.id !== realDetail?.id)"
                :key="e.id"
                :label="`${e.name}（${e.account}）`"
                :value="e.id"
              />
            </el-select>
            <el-button
              type="primary"
              :disabled="!isEmployeeAdmin"
              data-testid="omp-employees-real-superior-save"
              @click="saveRealSuperior"
              >保存上级</el-button
            >
            <span class="hint"
              >候选为启用员工（排除本人）；环路由后端校验回错。改上级不迁移已绑定客户。</span
            >
          </el-form-item>
        </el-form>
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
              @click="
                realDetail.status === 'ENABLED'
                  ? openDisablePreview(realDetail)
                  : enableRealEmployee(realDetail)
              "
              >{{ realDetail.status === 'ENABLED' ? '停用员工' : '启用员工' }}</el-button
            >
            <el-button
              v-if="realDetail.status === 'ENABLED' && isHighestAdmin"
              type="danger"
              plain
              data-testid="omp-employees-real-emergency-open"
              @click="openEmergency(realDetail)"
              >紧急停用</el-button
            >
            <span class="hint"
              >未改动的数据范围维度以 null 下发（不改该维）；停用走预览两步，启用即时生效。</span
            >
          </el-form-item>
        </el-form>
      </template>

      <el-dialog
        v-model="realCreateVisible"
        :before-close="realCreateBeforeClose"
        title="新建员工"
        width="520px"
        data-testid="omp-employees-real-create-dialog"
      >
        <el-alert
          v-if="realCreateError"
          :title="realCreateError"
          type="error"
          show-icon
          class="load-error"
          data-testid="omp-employees-real-create-error"
          @close="realCreateError = ''"
        />
        <el-form label-width="110px">
          <el-form-item label="账号">
            <el-input
              v-model="realCreateForm.account"
              data-testid="omp-employees-real-create-account-input"
            />
          </el-form-item>
          <el-form-item label="姓名">
            <el-input
              v-model="realCreateForm.name"
              data-testid="omp-employees-real-create-name-input"
            />
          </el-form-item>
          <el-form-item label="初始密码">
            <el-input
              v-model="realCreateForm.password"
              type="password"
              show-password
              autocomplete="new-password"
              data-testid="omp-employees-real-create-password-input"
            />
          </el-form-item>
          <el-form-item label="角色">
            <el-select
              v-model="realCreateForm.roleId"
              placeholder="可空（建后走角色面）"
              clearable
              class="full-width"
              data-testid="omp-employees-real-create-role-select"
            >
              <el-option v-for="r in realRoleOptions" :key="r.id" :label="r.name" :value="r.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="直属上级">
            <el-select
              v-model="realCreateForm.superiorId"
              placeholder="强烈建议填写（未设走兜底链）"
              clearable
              class="full-width"
              data-testid="omp-employees-real-create-superior-select"
            >
              <el-option
                v-for="e in enabledCandidates"
                :key="e.id"
                :label="`${e.name}（${e.account}）`"
                :value="e.id"
              />
            </el-select>
          </el-form-item>
        </el-form>
        <template #footer>
          <el-button
            data-testid="omp-employees-real-create-dialog-cancel"
            @click="requestCloseRealCreate(() => (realCreateVisible = false))"
            >取消</el-button
          >
          <el-button
            type="primary"
            data-testid="omp-employees-real-create-dialog-confirm"
            :loading="realCreateSaving"
            :disabled="realCreateSaving"
            @click="submitRealCreate"
            >创建</el-button
          >
        </template>
      </el-dialog>
    </template>

    <!-- mock 模式 -->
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
        <el-checkbox
          v-model="mockFilterInput.withoutSuperior"
          data-testid="omp-employees-without-superior"
          >未设上级</el-checkbox
        >
        <el-select
          v-model="mockFilterInput.superiorId"
          placeholder="按上级筛选"
          clearable
          class="status-filter"
          data-testid="omp-employees-superior-filter"
        >
          <el-option
            v-for="e in allEmployees"
            :key="e.id"
            :label="`${e.name}（${e.account}）`"
            :value="e.id"
          />
        </el-select>
        <el-button type="primary" data-testid="omp-employees-search" @click="applyMockFilters"
          >查询</el-button
        >
        <el-button data-testid="omp-employees-reset" @click="resetMockFilters">重置</el-button>
      </div>
      <el-table :data="mockPaged.items" border data-testid="omp-employees-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="account" label="账号" width="130" / empty-text="暂无符合条件的数据">
        <el-table-column prop="name" label="姓名" width="110" / empty-text="暂无符合条件的数据">
        <el-table-column label="角色" width="110" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ roleName(row.roleId) }}</template>
        </el-table-column>
        <el-table-column label="上级" min-width="140" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            <span v-if="row.superiorAccount"
              >{{ row.superiorName }}（{{ row.superiorAccount }}）</span
            >
            <el-tag v-else type="warning" class="fs-early-warning">未设上级</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="boundCustomerCount" label="绑定客户" width="80" / empty-text="暂无符合条件的数据">
        <el-table-column prop="directSubordinateCount" label="直属下属" width="80" / empty-text="暂无符合条件的数据">
        <el-table-column label="WMS 可见仓" min-width="150" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ scopeText(row.visibleWarehousesWms) }}</template>
        </el-table-column>
        <el-table-column label="OMP 可见仓" min-width="150" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ scopeText(row.visibleWarehousesOmp) }}</template>
        </el-table-column>
        <el-table-column label="可见客户" min-width="130" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ scopeText(row.visibleCustomers) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            <el-tag :type="row.status === '启用' ? 'success' : 'info'">{{ row.status }}</el-tag>
            <el-tag v-if="row.fallbackAdministrator" type="warning" class="fallback-tag fs-early-warning"
              >兜底</el-tag
            >
          </template>
        </el-table-column>
        <el-table-column label="操作" width="220" fixed="right" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :data-testid="`omp-employees-row-edit-${row.account}`"
              @click="openEdit(row)"
              >编辑</el-button
            >
            <el-button
              v-if="row.status === '启用'"
              link
              type="danger"
              :disabled="!canDisable"
              :data-testid="`omp-employees-row-disable-${row.account}`"
              @click="openDisablePreview(row)"
              >停用</el-button
            >
            <el-button
              v-else
              link
              type="primary"
              :data-testid="`omp-employees-row-enable-${row.account}`"
              @click="enableMockEmployee(row)"
              >启用</el-button
            >
            <el-button
              v-if="row.status === '启用' && isHighestAdmin"
              link
              type="danger"
              :data-testid="`omp-employees-row-emergency-${row.account}`"
              @click="openEmergency(row)"
              >紧急停用</el-button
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
        可见客户，两端可见仓不得并成一套（规格 §8.2，复核 F10）。责任绑客户不绑单据（P0011）。
      </p>

      <el-dialog
        v-model="dialogVisible"
        :before-close="employeeBeforeClose"
        data-testid="omp-employees-dialog"
        :title="editingId === null ? '新建员工' : '编辑员工'"
        width="620px"
      >
        <el-alert
          v-if="dialogError"
          :title="dialogError"
          type="error"
          show-icon
          class="load-error"
          data-testid="omp-employees-dialog-error"
          @close="dialogError = ''"
        />
        <el-form :model="form" label-width="110px">
          <el-form-item label="账号">
            <el-input
              v-model="form.account"
              :disabled="editingId !== null"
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
          <el-form-item label="直属上级">
            <el-select
              v-model="form.superiorId"
              placeholder="强烈建议填写（未设走兜底链）"
              clearable
              class="full-width"
              data-testid="omp-employees-superior-select"
            >
              <el-option
                v-for="e in enabledCandidates.filter((c) => c.id !== editingId)"
                :key="e.id"
                :label="`${e.name}（${e.account}）`"
                :value="e.id"
              />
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
            <span class="hint">改停用将转入停用预览两步</span>
          </el-form-item>
        </el-form>
        <template #footer>
          <el-button
            data-testid="omp-employees-dialog-cancel"
            @click="requestCloseEmployee(() => (dialogVisible = false))"
            >取消</el-button
          >
          <el-button
            type="primary"
            data-testid="omp-employees-dialog-confirm"
            :loading="employeeSaving"
            :disabled="employeeSaving"
            @click="saveEmployee"
            >保存</el-button
          >
        </template>
      </el-dialog>
    </template>

    <!-- 数据范围真空待办队列（紧急停用产物） -->
    <h3 class="section-title">数据范围真空待办</h3>
    <div class="toolbar">
      <el-select
        v-model="todoStatusFilter"
        placeholder="全部状态"
        clearable
        class="status-filter"
        data-testid="omp-employees-vacuum-todos-status-filter"
        @change="loadTodos"
      >
        <el-option label="全部状态" value="" />
        <el-option label="待出清" value="PENDING" />
        <el-option label="已出清" value="RESOLVED" />
      </el-select>
      <el-button data-testid="omp-employees-vacuum-todos-refresh" @click="loadTodos"
        >刷新</el-button
      >
      <span class="hint">紧急停用产生的可见真空落点：扩数据范围给接替人后出清。</span>
    </div>
    <el-alert
      v-if="todoError"
      :title="todoError"
      type="error"
      show-icon
      class="load-error"
      data-testid="omp-employees-vacuum-todos-error"
      @close="todoError = ''"
    />
    <el-table :data="todos" border data-testid="omp-employees-vacuum-todos-table" empty-text="暂无符合条件的数据">
      <el-table-column prop="id" label="ID" width="60" / empty-text="暂无符合条件的数据">
      <el-table-column label="责任人" width="130" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ row.employeeAccount ?? `#${row.employeeId}` }}</template>
      </el-table-column>
      <el-table-column label="维度" width="110" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ dimensionLabel[row.dimension] ?? row.dimension }}</template>
      </el-table-column>
      <el-table-column label="客户/仓库" width="110" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          {{ row.customerId !== null ? `客户 #${row.customerId}` : `仓库 #${row.warehouseId}` }}
        </template>
      </el-table-column>
      <el-table-column prop="reason" label="原因" min-width="320" / empty-text="暂无符合条件的数据">
      <el-table-column label="状态" width="90" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <el-tag :type="row.status === 'PENDING' ? 'warning' : 'success'">
            {{ row.status === 'PENDING' ? '待出清' : '已出清' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="90" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <el-button
            v-if="row.status === 'PENDING'"
            link
            type="primary"
            :data-testid="`omp-employees-vacuum-todo-resolve-${row.id}`"
            @click="resolveTodo(row)"
            >出清</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="todos.length === 0" description="暂无真空待办" />

    <!-- 停用预览弹窗（两步第一步 + 结果汇总） -->
    <el-dialog
      v-model="previewVisible"
      :title="`停用预览 · ${previewEmployee?.name ?? ''}（${previewEmployee?.account ?? ''}）`"
      width="760px"
      data-testid="omp-employees-disable-preview-dialog"
      :before-close="previewBeforeClose"
      @closed="onPreviewClosed"
    >
      <el-alert
        v-if="previewError"
        :title="previewError"
        type="error"
        show-icon
        class="load-error"
        data-testid="omp-employees-disable-preview-error"
        @close="previewError = ''"
      />
      <template v-if="disableResult">
        <div data-testid="omp-employees-disable-result">
          <el-alert
            :title="disableResult.alreadyDisabled ? '员工已停用（幂等无操作）' : '停用已执行'"
            type="success"
            show-icon
            :closable="false"
          />
          <el-descriptions :column="2" border class="result-desc">
            <el-descriptions-item label="转交客户数">
              {{ disableResult.transferredCustomerCount }}
            </el-descriptions-item>
            <el-descriptions-item label="转交目标">{{ resultTargetText() }}</el-descriptions-item>
            <el-descriptions-item label="在途单据数">
              {{ disableResult.inFlightDocumentCount }}
            </el-descriptions-item>
            <el-descriptions-item label="转交批次">
              {{ disableResult.transferBatchNo ?? '—' }}
            </el-descriptions-item>
            <el-descriptions-item v-if="disableResult.emergency" label="真空待办数">
              {{ disableResult.vacuumTodoCount }}
            </el-descriptions-item>
          </el-descriptions>
        </div>
      </template>
      <template v-else-if="preview">
        <p class="preview-summary">
          绑定客户 {{ preview.boundCustomerCount }} 个（在途单据
          {{ preview.inFlightDocumentCount }} 张），直属下属
          {{ preview.directSubordinateCount }} 名<template v-if="preview.fallbackAdministrator">
            ，该员工为兜底责任管理员</template
          >。
        </p>
        <p v-if="preview.transferTarget" class="preview-target">
          转交目标：<strong>
            {{ preview.transferTarget.name }}（{{ preview.transferTarget.account }}）</strong
          >——{{ preview.transferTarget.explanation }}
        </p>
        <p v-else class="preview-target unreachable">无可用转交目标（无启用上级且未指定兜底）</p>

        <el-form label-width="110px">
          <el-form-item label="改选转交目标">
            <el-select
              v-model="previewTransferTargetId"
              placeholder="解析链默认目标"
              clearable
              class="superior-select"
              data-testid="omp-employees-disable-preview-target-select"
              @change="loadPreview"
            >
              <el-option
                v-for="e in previewTargetCandidates"
                :key="e.id"
                :label="`${e.name}（${e.account}）`"
                :value="e.id"
              />
            </el-select>
            <span class="hint">仅可改选启用祖先或兜底管理员</span>
          </el-form-item>
          <el-form-item v-if="previewNeedsFallback" label="指定兜底/继任">
            <el-select
              v-model="previewFallbackId"
              placeholder="选择启用员工（同事务指定）"
              clearable
              class="superior-select"
              data-testid="omp-employees-disable-preview-fallback-select"
              @change="loadPreview"
            >
              <el-option
                v-for="e in enabledCandidates.filter((c) => c.id !== previewEmployee?.id)"
                :key="e.id"
                :label="`${e.name}（${e.account}）`"
                :value="e.id"
              />
            </el-select>
          </el-form-item>
        </el-form>

        <h4 class="section-title">绑定客户清单</h4>
        <el-table
          :data="preview.transferCustomers"
          border
          data-testid="omp-employees-disable-preview-customers-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="customerCode" label="客户代码" width="100" / empty-text="暂无符合条件的数据">
          <el-table-column prop="customerName" label="客户名称" min-width="140" / empty-text="暂无符合条件的数据">
          <el-table-column prop="inFlightDocumentCount" label="在途单据" width="90" / empty-text="暂无符合条件的数据">
          <el-table-column label="目标可达" width="90" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-tag :type="row.reachable ? 'success' : 'danger'">
                {{ row.reachable ? '可达' : '不可达' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="不可达原因" min-width="220" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <span class="unreachable">{{ row.unreachableReasons.join('；') }}</span>
            </template>
          </el-table-column>
        </el-table>
        <el-empty v-if="preview.transferCustomers.length === 0" description="无绑定客户" />

        <template v-if="preview.interceptions.length > 0">
          <h4 class="section-title">唯一可见人拦截</h4>
          <ul class="issue-list" data-testid="omp-employees-disable-preview-interceptions">
            <li v-for="item in preview.interceptions" :key="`${item.dimension}-${item.objectId}`">
              [{{ dimensionLabel[item.dimension] ?? item.dimension }}] {{ item.message }}
            </li>
          </ul>
        </template>
        <template v-if="preview.blockers.length > 0">
          <h4 class="section-title">拦截项（blockers）</h4>
          <ul class="issue-list blockers" data-testid="omp-employees-disable-preview-blockers">
            <li v-for="(blocker, index) in preview.blockers" :key="index">
              [{{ blocker.code }}] {{ blocker.message }}
            </li>
          </ul>
        </template>
        <template v-if="preview.warnings.length > 0">
          <h4 class="section-title">警告（warnings，不拦截）</h4>
          <ul class="issue-list warnings" data-testid="omp-employees-disable-preview-warnings">
            <li v-for="(warning, index) in preview.warnings" :key="index">{{ warning }}</li>
          </ul>
        </template>
      </template>
      <template #footer>
        <el-button
          v-if="!disableResult && preview && preview.interceptions.length > 0"
          data-testid="omp-employees-disable-preview-expand-scope"
          @click="goExpandScope"
          >去扩数据范围</el-button
        >
        <el-button
          data-testid="omp-employees-disable-preview-cancel"
          @click="requestClosePreview(() => (previewVisible = false))"
          >{{ disableResult ? '关闭' : '取消' }}</el-button
        >
        <el-button
          v-if="!disableResult"
          type="danger"
          :disabled="!preview?.canDisable || previewSaving"
          data-testid="omp-employees-disable-preview-confirm"
          :loading="previewSaving"
          @click="confirmDisable"
          >确认停用</el-button
        >
      </template>
    </el-dialog>

    <!-- 紧急停用弹窗（仅最高管理员入口可见） -->
    <el-dialog
      v-model="emergencyVisible"
      :title="`紧急停用 · ${emergencyEmployee?.name ?? ''}（${emergencyEmployee?.account ?? ''}）`"
      width="560px"
      data-testid="omp-employees-emergency-dialog"
      :before-close="emergencyBeforeClose"
      @closed="onEmergencyClosed"
    >
      <el-alert
        v-if="emergencyError"
        :title="emergencyError"
        type="error"
        show-icon
        class="load-error"
        data-testid="omp-employees-emergency-error"
        @close="emergencyError = ''"
      />
      <p class="note">
        紧急停用仍整批转交绑定客户；唯一可见/目标不可达不拦截，但逐项落数据范围真空待办，
        须事后扩范围出清。无转交目标时须同请求指定兜底/继任。
      </p>
      <el-form label-width="110px">
        <el-form-item label="紧急原因">
          <el-input
            v-model="emergencyReason"
            type="textarea"
            placeholder="必填，入审计（如账号疑似被盗）"
            data-testid="omp-employees-emergency-reason-input"
          />
        </el-form-item>
        <el-form-item label="指定兜底/继任">
          <el-select
            v-model="emergencyFallbackId"
            placeholder="可选（无转交目标时必填）"
            clearable
            class="full-width"
            data-testid="omp-employees-emergency-fallback-select"
          >
            <el-option
              v-for="e in enabledCandidates.filter((c) => c.id !== emergencyEmployee?.id)"
              :key="e.id"
              :label="`${e.name}（${e.account}）`"
              :value="e.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-checkbox
            v-model="emergencySecondConfirm"
            data-testid="omp-employees-emergency-second-confirm"
          >
            二次确认：我确认紧急停用该员工，绑定客户整批转交、真空落待办
          </el-checkbox>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-employees-emergency-cancel"
          @click="requestCloseEmergency(() => (emergencyVisible = false))"
          >取消</el-button
        >
        <el-button
          type="danger"
          data-testid="omp-employees-emergency-confirm"
          :loading="emergencySaving"
          :disabled="emergencySaving"
          @click="confirmEmergency"
          >确认紧急停用</el-button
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
.section-title {
  font-size: 15px;
  margin: 20px 0 10px;
}
.toolbar {
  margin-bottom: 12px;
  display: flex;
  gap: 8px;
  align-items: center;
  flex-wrap: wrap;
}
.fallback-bar {
  margin-bottom: 12px;
  display: flex;
  gap: 8px;
  align-items: center;
  flex-wrap: wrap;
}
.fallback-select {
  width: 220px;
}
.fallback-tag {
  margin-left: 4px;
}
.note {
  color: var(--fs-text-secondary);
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
  width: 160px;
}
.superior-select {
  width: 260px;
  margin-right: 8px;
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
  color: var(--fs-text-secondary);
  font-size: 12px;
  margin-left: 8px;
}
.preview-summary,
.preview-target {
  font-size: 14px;
  margin: 0 0 10px;
}
.unreachable {
  color: var(--fs-exception);
}
.issue-list {
  margin: 0 0 8px;
  padding-left: 20px;
  font-size: 13px;
  line-height: 1.7;
}
.issue-list.blockers {
  color: var(--fs-exception);
}
.issue-list.warnings {
  color: var(--fs-early-warning-text);
}
.result-desc {
  margin-top: 12px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
