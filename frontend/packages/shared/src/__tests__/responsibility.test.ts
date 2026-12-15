import { describe, expect, it } from 'vitest'
import {
  createMockResponsibilityState,
  disableEmployeeLocal,
  emergencyDisableLocal,
  enableEmployeeLocal,
  isHighestAdminActor,
  listBindingsLocal,
  listVacuumTodosLocal,
  previewDisableLocal,
  resolveVacuumTodoLocal,
  responsibilityPermissionCovers,
  setCustomerBindingLocal,
  setFallbackLocal,
  setSuperiorLocal,
  type ResponsibilityActor,
  type ResponsibilityState,
} from '../responsibility'

/**
 * P0011 mock 同语义引擎钉：判定与文案对齐后端 EmployeeResponsibilityService
 * （backend/README §72）。种子：admin(1,兜底) ← omp.ops(2) ← museteststaff(4,停用)，
 * musetestwms(3) 上级 admin；绑定 5PAE001→omp.ops、5PAE002→admin。
 */
const admin: ResponsibilityActor = {
  account: 'admin',
  employeeId: 1,
  permissions: ['OMP-4.1.2', 'OMP-4.2.2', 'OMP-4.1.7', 'OMP-1.1.22'],
}
const ops: ResponsibilityActor = { account: 'omp.ops', employeeId: 2, permissions: ['OMP-1.1.2'] }
const wms: ResponsibilityActor = { account: 'musetestwms', employeeId: 3, permissions: [] }

function fresh(): ResponsibilityState {
  return createMockResponsibilityState()
}

describe('P0011 权限覆盖判定（与后端 covers 同口径）', () => {
  it('直命中与祖先勾选覆盖，兄弟码不覆盖', () => {
    expect(responsibilityPermissionCovers(admin, 'OMP-4.1.2')).toBe(true)
    expect(
      responsibilityPermissionCovers(
        { account: 'x', employeeId: 9, permissions: ['OMP-4'] },
        'OMP-4.1.2',
      ),
    ).toBe(true)
    expect(
      responsibilityPermissionCovers(
        { account: 'x', employeeId: 9, permissions: ['OMP-4.1'] },
        'OMP-4.2.2',
      ),
    ).toBe(false)
    expect(isHighestAdminActor(admin)).toBe(true)
    expect(isHighestAdminActor(ops)).toBe(false)
  })
})

describe('P0011 上级维护校验', () => {
  it('本人/下属成环/停用上级/无权限逐项原文拦截，合法指派与清除生效', () => {
    const state = fresh()
    expect(setSuperiorLocal(state, 2, 2, admin).message).toBe('员工不可将自己设为上级')
    // museteststaff(4) 是 omp.ops(2) 下属（已停用先命中停用校验）；改启用后命中成环
    state.employees.find((e) => e.id === 4)!.status = 'ENABLED'
    expect(setSuperiorLocal(state, 2, 4, admin).message).toContain('不可将下属设为上级')
    state.employees.find((e) => e.id === 4)!.status = 'DISABLED'
    expect(setSuperiorLocal(state, 3, 4, admin).message).toContain('上级员工已停用，不可指派')
    expect(setSuperiorLocal(state, 3, 2, ops).code).toBe('FORBIDDEN')
    const ok = setSuperiorLocal(state, 3, 2, admin)
    expect(ok.ok).toBe(true)
    expect(ok.value?.superiorAccount).toBe('omp.ops')
    expect(setSuperiorLocal(state, 3, null, admin).value?.superiorEmployeeId).toBeNull()
  })

  it('兜底指定须启用员工且仅员工管理员', () => {
    const state = fresh()
    expect(setFallbackLocal(state, 4, admin).message).toContain('兜底责任管理员已停用')
    expect(setFallbackLocal(state, 2, ops).code).toBe('FORBIDDEN')
    expect(setFallbackLocal(state, 2, admin).value?.account).toBe('omp.ops')
  })
})

describe('P0011 客户绑定权限', () => {
  it('未绑定显式成行、unboundOnly 与 employeeId 筛选、双筛拦截', () => {
    const state = fresh()
    const all = listBindingsLocal(state)
    expect(all.value?.items.find((r) => r.customerCode === '5PAE003')?.employeeId).toBeNull()
    expect(
      listBindingsLocal(state, { unboundOnly: true }).value?.items.map((r) => r.customerCode),
    ).toEqual(['5PAE003', '5PAE009', '5PAE010'])
    expect(
      listBindingsLocal(state, { employeeId: 2 }).value?.items.map((r) => r.customerCode),
    ).toEqual(['5PAE001'])
    expect(listBindingsLocal(state, { employeeId: 2, unboundOnly: true }).ok).toBe(false)
  })

  it('绑定清单分页形状与非法参数同后端（A7）', () => {
    const state = fresh()
    const first = listBindingsLocal(state, { page: 0, size: 2 })
    expect(first.value?.total).toBeGreaterThan(2)
    expect(first.value?.items).toHaveLength(2)
    expect(first.value?.page).toBe(0)
    expect(first.value?.size).toBe(2)
    const second = listBindingsLocal(state, { page: 1, size: 2 })
    expect(second.value?.items[0]?.customerId).not.toBe(first.value?.items[0]?.customerId)
    const beyond = listBindingsLocal(state, { page: 99, size: 2 })
    expect(beyond.value?.items).toEqual([])
    expect(beyond.value?.total).toBe(first.value?.total)
    const invalid = listBindingsLocal(state, { page: -1, size: 201 })
    expect(invalid.ok).toBe(false)
    expect(invalid.message).toContain('分页参数非法：page 须 ≥ 0、size 须在 1~200 之间')
  })

  it('管理员绑定/改绑/解绑；目标看不见客户拦截；可用仓不可见只警告', () => {
    const state = fresh()
    // omp.ops 可见客户仅 5PAE001：绑 5PAE003 被拦
    const blocked = setCustomerBindingLocal(state, 3, 2, admin)
    expect(blocked.ok).toBe(false)
    expect(blocked.message).toContain('数据范围看不见该客户')
    // musetestwms 可见客户空集=全部，但 OMP 可见仓空集同样全部：无警告
    const bound = setCustomerBindingLocal(state, 3, 3, admin)
    expect(bound.ok).toBe(true)
    expect(bound.value?.warnings).toEqual([])
    // omp.ops OMP 仓仅 MUSEZIYING，5PAE002 可用仓 MUSEEU01：先扩可见客户再绑得警告
    state.employees.find((e) => e.id === 2)!.visibleCustomerIds.push(2)
    const warned = setCustomerBindingLocal(state, 2, 2, admin)
    expect(warned.ok).toBe(true)
    expect(warned.value?.warnings[0]).toContain('看不见该客户可用仓: MUSEEU01')
    expect(setCustomerBindingLocal(state, 2, null, admin).value?.employeeId).toBeNull()
  })

  it('负责员工不得自解绑；直属上级可改绑下属名下；无关员工拒绝', () => {
    const state = fresh()
    // 5PAE001 绑 omp.ops(2)，其本人（同时是客户管理员）自解绑仍被拦
    const self = setCustomerBindingLocal(state, 1, null, ops)
    expect(self.code).toBe('FORBIDDEN')
    expect(self.message).toContain('不可自解绑')
    // admin 是 omp.ops 直属上级（且管理员）可改绑给 musetestwms
    expect(setCustomerBindingLocal(state, 1, 3, admin).ok).toBe(true)
    // musetestwms 无权限改绑自己名下客户给别人
    expect(setCustomerBindingLocal(state, 1, 2, wms).code).toBe('FORBIDDEN')
    // 直属上级非管理员：构造上级 actor（admin 去掉管理员码）
    const superiorOnly: ResponsibilityActor = { account: 'admin', employeeId: 1, permissions: [] }
    expect(setCustomerBindingLocal(state, 1, 2, superiorOnly).ok).toBe(true)
  })
})

describe('P0011 停用预览解析链', () => {
  it('直接上级转交：绑定清单+在途数+目标说明，canDisable', () => {
    const state = fresh()
    const preview = previewDisableLocal(state, 2, admin)
    expect(preview.ok).toBe(true)
    expect(preview.value?.transferTarget?.resolution).toBe('DIRECT_SUPERIOR')
    expect(preview.value?.transferTarget?.account).toBe('admin')
    expect(preview.value?.boundCustomerCount).toBe(1)
    expect(preview.value?.inFlightDocumentCount).toBe(3)
    expect(preview.value?.transferCustomers[0]?.reachable).toBe(true)
    expect(preview.value?.canDisable).toBe(true)
  })

  it('直接上级停用跳过至最近启用祖先并警告', () => {
    const state = fresh()
    state.employees.push({
      id: 5,
      account: 'leaf',
      name: '叶子',
      status: 'ENABLED',
      roleId: null,
      wmsVisibleWarehouseIds: [],
      ompVisibleWarehouseIds: [],
      visibleCustomerIds: [],
      superiorEmployeeId: 4, // museteststaff 已停用，其上级 omp.ops 启用
      ompPermissions: [],
    })
    state.bindings.push({ customerId: 3, employeeId: 5 })
    const preview = previewDisableLocal(state, 5, admin)
    expect(preview.value?.transferTarget?.resolution).toBe('NEAREST_ENABLED_ANCESTOR')
    expect(preview.value?.transferTarget?.account).toBe('omp.ops')
    expect(preview.value?.warnings.some((w) => w.includes('已停用，转交目标沿上级链上溯'))).toBe(
      true,
    )
  })

  it('无上级走兜底；未指定兜底拦截；同事务指定兜底预演放行', () => {
    const state = fresh()
    state.employees.find((e) => e.id === 2)!.superiorEmployeeId = null
    const viaFallback = previewDisableLocal(state, 2, admin)
    expect(viaFallback.value?.transferTarget?.resolution).toBe('FALLBACK_ADMINISTRATOR')
    state.fallbackEmployeeId = null
    const blocked = previewDisableLocal(state, 2, admin)
    expect(blocked.value?.canDisable).toBe(false)
    expect(blocked.value?.blockers.map((b) => b.code)).toContain('FALLBACK_NOT_DESIGNATED')
    const rehearsed = previewDisableLocal(state, 2, admin, { fallbackAdministratorId: 3 })
    expect(rehearsed.value?.transferTarget?.account).toBe('musetestwms')
    expect(rehearsed.value?.canDisable).toBe(true)
  })

  it('兜底本人停用须先指定继任，指定后放行', () => {
    const state = fresh()
    const blocked = previewDisableLocal(state, 1, admin)
    expect(blocked.value?.fallbackAdministrator).toBe(true)
    expect(blocked.value?.blockers.map((b) => b.code)).toContain('FALLBACK_SUCCESSOR_REQUIRED')
    const rehearsed = previewDisableLocal(state, 1, admin, { fallbackAdministratorId: 3 })
    expect(rehearsed.value?.blockers.map((b) => b.code)).not.toContain(
      'FALLBACK_SUCCESSOR_REQUIRED',
    )
  })

  it('改选目标仅限启用祖先/兜底，非祖先非兜底原文拒绝', () => {
    const state = fresh()
    const bad = previewDisableLocal(state, 2, admin, { transferTargetEmployeeId: 3 })
    expect(bad.ok).toBe(false)
    expect(bad.message).toBe('转交目标只能改选启用祖先或兜底责任管理员')
    const manual = previewDisableLocal(state, 2, admin, { transferTargetEmployeeId: 1 })
    expect(manual.value?.transferTarget?.resolution).toBe('MANUAL_ANCESTOR')
  })
})

describe('P0011 目标不可达与唯一可见人', () => {
  it('目标看不见绑定客户/在途仓标红拦截，扩范围后放行', () => {
    const state = fresh()
    const adminEmp = state.employees.find((e) => e.id === 1)!
    adminEmp.visibleCustomerIds = [2, 3] // 看不见 5PAE001
    adminEmp.wmsVisibleWarehouseIds = [2, 3] // 看不见在途仓 MUSEZIYING(1)
    const preview = previewDisableLocal(state, 2, admin)
    expect(preview.value?.canDisable).toBe(false)
    expect(preview.value?.transferCustomers[0]?.reachable).toBe(false)
    expect(preview.value?.transferCustomers[0]?.unreachableReasons.length).toBeGreaterThanOrEqual(2)
    expect(preview.value?.blockers.map((b) => b.code)).toContain('TRANSFER_TARGET_UNREACHABLE')
    adminEmp.visibleCustomerIds = []
    adminEmp.wmsVisibleWarehouseIds = []
    expect(previewDisableLocal(state, 2, admin).value?.canDisable).toBe(true)
  })

  it('三维唯一可见分别命中；空集合=全部可达解除；无绑定也拦', () => {
    const state = fresh()
    // 收窄其他人：admin 三维只留仓2/客户2，omp.ops 仓1/客户1，musetestwms 全空集
    // 先让 musetestwms 三维显式小集合，避免空集全可达掩盖命中
    const wmsEmp = state.employees.find((e) => e.id === 3)!
    wmsEmp.wmsVisibleWarehouseIds = [1]
    wmsEmp.ompVisibleWarehouseIds = [2, 3]
    wmsEmp.visibleCustomerIds = [1]
    const adminEmp = state.employees.find((e) => e.id === 1)!
    adminEmp.wmsVisibleWarehouseIds = [1]
    adminEmp.ompVisibleWarehouseIds = [2, 3]
    adminEmp.visibleCustomerIds = [1]
    // omp.ops OMP 仓仅仓1（唯一）、可见客户扩到 5PAE003（唯一）
    state.employees.find((e) => e.id === 2)!.visibleCustomerIds = [1, 3]
    // omp.ops 是仓2/3 与客户2/3/5 的唯一可见者（WMS 维其为空集=全仓，但他人覆盖仓1）
    const preview = previewDisableLocal(state, 2, admin)
    const dims = preview.value?.interceptions.map((i) => i.dimension) ?? []
    expect(dims).toContain('WMS_WAREHOUSE')
    expect(dims).toContain('OMP_WAREHOUSE')
    expect(dims).toContain('VISIBLE_CUSTOMER')
    expect(preview.value?.canDisable).toBe(false)
    // 给 musetestwms 恢复空集（全部可达）后唯一可见全解除
    wmsEmp.wmsVisibleWarehouseIds = []
    wmsEmp.ompVisibleWarehouseIds = []
    wmsEmp.visibleCustomerIds = []
    const cleared = previewDisableLocal(state, 2, admin)
    expect(cleared.value?.interceptions).toEqual([])
  })

  it('客户维并拢：绑定客户目标可达不拦截；未绑唯一可见保留拦截', () => {
    const state = fresh()
    // admin（转交目标）能看见绑定客户 5PAE001 → 该客户不构成唯一可见拦截
    // （判定 otherEnabled 含转交目标，命中随转交解除不进 interceptions；
    // 原 clearedInterceptions 恒空字段契约 OMP v1.0.29 已移除）
    const adminEmp = state.employees.find((e) => e.id === 1)!
    adminEmp.visibleCustomerIds = [1, 2]
    const wmsEmp = state.employees.find((e) => e.id === 3)!
    wmsEmp.visibleCustomerIds = [2]
    wmsEmp.wmsVisibleWarehouseIds = [1, 2, 3]
    wmsEmp.ompVisibleWarehouseIds = [1, 2, 3]
    adminEmp.wmsVisibleWarehouseIds = [1, 2, 3]
    adminEmp.ompVisibleWarehouseIds = [1, 2, 3]
    const opsEmp = state.employees.find((e) => e.id === 2)!
    opsEmp.visibleCustomerIds = [1, 3]
    const preview = previewDisableLocal(state, 2, admin)
    expect(preview.value?.interceptions.map((i) => i.objectCode)).not.toContain('5PAE001')
    expect(preview.value).not.toHaveProperty('clearedInterceptions')
    // 未绑的 5PAE003 仅 omp.ops 可见 → 保留拦截
    expect(preview.value?.interceptions.map((i) => i.objectCode)).toContain('5PAE003')
    expect(preview.value?.canDisable).toBe(false)
    // 目标看不见绑定客户时：唯一可见拦截 + 不可达拦截双命中
    adminEmp.visibleCustomerIds = [2]
    wmsEmp.visibleCustomerIds = [2]
    const blocked = previewDisableLocal(state, 2, admin)
    expect(blocked.value?.interceptions.map((i) => i.objectCode)).toContain('5PAE001')
    expect(blocked.value?.blockers.map((b) => b.code)).toContain('TRANSFER_TARGET_UNREACHABLE')
  })
})

describe('P0011 确认停用与紧急停用', () => {
  it('确认整批转交+批次号；重复停用幂等；重新启用不拉回', () => {
    const state = fresh()
    const result = disableEmployeeLocal(state, 2, admin)
    expect(result.ok).toBe(true)
    expect(result.value?.transferredCustomerCount).toBe(1)
    expect(result.value?.transferBatchNo).toBeTruthy()
    expect(state.bindings.find((b) => b.customerId === 1)?.employeeId).toBe(1)
    expect(state.employees.find((e) => e.id === 2)?.status).toBe('DISABLED')
    const again = disableEmployeeLocal(state, 2, admin)
    expect(again.value?.alreadyDisabled).toBe(true)
    expect(again.value?.transferredCustomerCount).toBe(0)
    expect(enableEmployeeLocal(state, 2, admin).ok).toBe(true)
    expect(state.bindings.find((b) => b.customerId === 1)?.employeeId).toBe(1)
  })

  it('拦截时确认回 EMPLOYEE_DISABLE_BLOCKED 且不转交不变更状态', () => {
    const state = fresh()
    state.fallbackEmployeeId = null
    state.employees.find((e) => e.id === 2)!.superiorEmployeeId = null
    const result = disableEmployeeLocal(state, 2, admin)
    expect(result.ok).toBe(false)
    expect(result.code).toBe('EMPLOYEE_DISABLE_BLOCKED')
    expect(state.bindings.find((b) => b.customerId === 1)?.employeeId).toBe(2)
    expect(state.employees.find((e) => e.id === 2)?.status).toBe('ENABLED')
  })

  it('紧急停用仅最高管理员+原因必填；真空落待办并可出清幂等', () => {
    const state = fresh()
    // 构造仓库维唯一可见：omp.ops OMP 仓仅仓1，他人 OMP 仓不含仓1
    const adminEmp = state.employees.find((e) => e.id === 1)!
    adminEmp.ompVisibleWarehouseIds = [2, 3]
    const wmsEmp = state.employees.find((e) => e.id === 3)!
    wmsEmp.ompVisibleWarehouseIds = [2, 3]
    expect(emergencyDisableLocal(state, 2, '账号疑似被盗', ops).code).toBe('FORBIDDEN')
    expect(emergencyDisableLocal(state, 2, '  ', admin).message).toBe('紧急停用原因不能为空')
    const result = emergencyDisableLocal(state, 2, '账号疑似被盗', admin)
    expect(result.ok).toBe(true)
    expect(result.value?.emergency).toBe(true)
    expect(result.value?.vacuumTodoCount).toBeGreaterThanOrEqual(1)
    expect(state.bindings.find((b) => b.customerId === 1)?.employeeId).toBe(1)
    const todos = listVacuumTodosLocal(state, admin, { status: 'PENDING' })
    expect(todos.value?.length).toBe(result.value?.vacuumTodoCount)
    const todoId = todos.value![0].id
    expect(resolveVacuumTodoLocal(state, todoId, admin).value?.status).toBe('RESOLVED')
    expect(resolveVacuumTodoLocal(state, todoId, admin).value?.status).toBe('RESOLVED')
    // 非管理员只见自己名下
    expect(listVacuumTodosLocal(state, wms, { employeeId: 1 }).code).toBe('FORBIDDEN')
  })
})
