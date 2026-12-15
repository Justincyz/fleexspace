import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  ApiError,
  createApiClient,
  createOmpEmployee,
  createOmsRole,
  createOmsSubAccount,
  deleteOmpCustomer,
  disableOmpEmployee,
  employeeStatusLabel,
  emergencyDisableOmpEmployee,
  getOmpCustomerResponsibleEmployee,
  getOmpEmployee,
  getOmpEmployeeDisablePreview,
  getOmpResponsibilityFallback,
  getOmsPermissionTree,
  listOmpAuditLogs,
  listOmpEmployeeCandidates,
  listOmpEmployeeCustomerBindings,
  listOmpEmployees,
  listOmpResponsibilityVacuumTodos,
  listOmsAccounts,
  listOmsBusinessWarehouses,
  listOmsRoles,
  resetApiConfig,
  resetOmsSubAccountPassword,
  resolveOmpResponsibilityVacuumTodo,
  setOmpCustomerResponsibleEmployee,
  setOmpEmployeeDataScope,
  setOmpEmployeeStatus,
  setOmpEmployeeSuperior,
  setOmpResponsibilityFallback,
  setOmsSubAccountStatus,
  setOmsSubAccountWarehouseScope,
  startOmpCustomerSsoLogin,
  updateOmsRole,
  type FetchFn,
} from '../api'

/**
 * 账号簇端点组（账号簇前端接线包 2026-12-08；契约 OMS v1.0.12 / OMP v1.0.12 新增面）：
 * 路径 / 参数 / 请求体形状与后端控制器逐字对齐；范围守卫错误（403 FORBIDDEN
 * 管理员专属、400 ROLE_REQUIRED 定案口径）以 ApiError 原文透传，不在本层吞改。
 */

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}

interface Call {
  url: string
  method: string
  body: unknown
}

function stubClient(handler: (call: Call) => Response) {
  const calls: Call[] = []
  const fetchFn: FetchFn = async (input, init) => {
    const call: Call = {
      url: String(input),
      method: init?.method ?? 'GET',
      body: init?.body ? JSON.parse(String(init.body)) : undefined,
    }
    calls.push(call)
    return handler(call)
  }
  const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn })
  return { client, calls }
}

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
})

describe('OMS 权限树 / 角色 / 子账号端点', () => {
  it('权限树枚举走 GET /api/oms/permissions/tree，计数与节点原样回传', async () => {
    const { client, calls } = stubClient(() =>
      jsonResponse(
        ok({
          tree: 'OMS',
          total: 348,
          level1Count: 17,
          level2Count: 50,
          level3Count: 281,
          nodes: [{ code: 'OMS-1', level: 1, name: '产品', parentCode: null }],
        }),
      ),
    )
    const tree = await getOmsPermissionTree(client)
    expect(calls[0]?.url).toBe('http://api.test/api/oms/permissions/tree')
    expect(tree.total).toBe(348)
    expect(tree.level3Count).toBe(281)
    expect(tree.nodes[0]?.code).toBe('OMS-1')
  })

  it('角色列表/建/改：account 参数随行，改角色 null 字段原样下发（不改语义）', async () => {
    const { client, calls } = stubClient(() =>
      jsonResponse(ok({ id: 5, customerId: 11, name: '操作员', menuPermissions: ['OMS-2.1'] })),
    )
    await listOmsRoles(client, 'admin01')
    expect(calls[0]?.url).toBe('http://api.test/api/oms/roles?account=admin01')
    await createOmsRole(client, 'admin01', { name: '操作员', menuPermissions: ['OMS-2.1'] })
    expect(calls[1]?.method).toBe('POST')
    expect(calls[1]?.body).toEqual({ name: '操作员', menuPermissions: ['OMS-2.1'] })
    await updateOmsRole(client, 'admin01', 5, { name: null, menuPermissions: ['OMS-2.3'] })
    expect(calls[2]?.url).toBe('http://api.test/api/oms/roles/5?account=admin01')
    expect(calls[2]?.body).toEqual({ name: null, menuPermissions: ['OMS-2.3'] })
  })

  it('建子账号不带 omsRoleId 时请求体如实省略，后端 ROLE_REQUIRED 原文透传', async () => {
    const { client, calls } = stubClient(() =>
      jsonResponse({ code: 'ROLE_REQUIRED', message: '角色不能为空', data: null }, 400),
    )
    await expect(
      createOmsSubAccount(client, 'admin01', { account: 'sub01', password: 'secret1' }),
    ).rejects.toMatchObject({ code: 'ROLE_REQUIRED', message: '角色不能为空', status: 400 })
    expect(calls[0]?.body).toEqual({ account: 'sub01', password: 'secret1' })
  })

  it('子账号操作员调用管理面回 403 FORBIDDEN 时原文透传（管理员专属口径）', async () => {
    const { client } = stubClient(() =>
      jsonResponse(
        { code: 'FORBIDDEN', message: '仅客户管理员账号可管理子账号与角色', data: null },
        403,
      ),
    )
    const error = await listOmsAccounts(client, 'sub01').catch((e: unknown) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).code).toBe('FORBIDDEN')
    expect((error as ApiError).message).toBe('仅客户管理员账号可管理子账号与角色')
  })

  it('子账号重置/仓库范围/启停三动作路径与请求体形状', async () => {
    const { client, calls } = stubClient(() => jsonResponse(ok({ account: 'sub01' })))
    await resetOmsSubAccountPassword(client, 'admin01', 'sub01', 'newpass1')
    expect(calls[0]?.url).toBe(
      'http://api.test/api/oms/accounts/sub01/reset-password?account=admin01',
    )
    expect(calls[0]?.body).toEqual({ newPassword: 'newpass1' })
    await setOmsSubAccountWarehouseScope(client, 'admin01', 'sub01', {
      scopeAll: false,
      warehouseIds: [21, 22],
    })
    expect(calls[1]?.url).toBe(
      'http://api.test/api/oms/accounts/sub01/warehouse-scope?account=admin01',
    )
    expect(calls[1]?.body).toEqual({ scopeAll: false, warehouseIds: [21, 22] })
    await setOmsSubAccountStatus(client, 'admin01', 'sub01', false)
    expect(calls[2]?.url).toBe('http://api.test/api/oms/accounts/sub01/status?account=admin01')
    expect(calls[2]?.body).toEqual({ enabled: false })
  })

  it('仓库业务下拉走 GET /api/oms/warehouses/business', async () => {
    const { client, calls } = stubClient(() =>
      jsonResponse(ok([{ id: 21, code: 'MUSEZIYING', name: '自营仓', enabled: true }])),
    )
    const rows = await listOmsBusinessWarehouses(client)
    expect(calls[0]?.url).toBe('http://api.test/api/oms/warehouses/business')
    expect(rows[0]?.code).toBe('MUSEZIYING')
  })
})

describe('OMP 员工详情 / 数据范围 / 启停端点', () => {
  it('详情走 GET /api/omp/employees/{id}，视图不含 passwordHash 字段', async () => {
    const { client, calls } = stubClient(() =>
      jsonResponse(
        ok({
          id: 9,
          account: 'staff01',
          name: '员工一',
          status: 'ENABLED',
          roleId: 3,
          wmsVisibleWarehouseIds: [21],
          ompVisibleWarehouseIds: [],
          visibleCustomerIds: [11],
        }),
      ),
    )
    const dto = await getOmpEmployee(client, 9)
    expect(calls[0]?.url).toBe('http://api.test/api/omp/employees/9')
    expect(dto.account).toBe('staff01')
    expect(dto).not.toHaveProperty('passwordHash')
  })

  it('数据范围三维独立：未改维以 null 下发（不改语义），状态走枚举名', async () => {
    const { client, calls } = stubClient(() => jsonResponse(ok({ id: 9 })))
    await setOmpEmployeeDataScope(client, 9, {
      wmsVisibleWarehouseIds: [21, 22],
      ompVisibleWarehouseIds: null,
      visibleCustomerIds: null,
    })
    expect(calls[0]?.url).toBe('http://api.test/api/omp/employees/9/data-scope')
    expect(calls[0]?.body).toEqual({
      wmsVisibleWarehouseIds: [21, 22],
      ompVisibleWarehouseIds: null,
      visibleCustomerIds: null,
    })
    await setOmpEmployeeStatus(client, 9, 'DISABLED')
    expect(calls[1]?.url).toBe('http://api.test/api/omp/employees/9/status')
    expect(calls[1]?.body).toEqual({ status: 'DISABLED' })
  })
})

describe('OMP 审计日志 / 客户软删 / SSO 端点', () => {
  it('审计日志筛选参数成对下发、空值不下发，分页形状原样回传', async () => {
    const { client, calls } = stubClient(() =>
      jsonResponse(ok({ items: [], total: 0, page: 0, size: 50 })),
    )
    await listOmpAuditLogs(client, {
      targetType: 'OMS_ROLE',
      action: 'OMS_ROLE_CREATED',
      actorAccount: 'admin01',
      from: '2026-12-08T00:00:00.000Z',
      page: 0,
      size: 50,
    })
    const url = calls[0]?.url ?? ''
    expect(url).toContain('/api/omp/audit-logs?')
    expect(url).toContain('targetType=OMS_ROLE')
    expect(url).toContain('action=OMS_ROLE_CREATED')
    expect(url).toContain('actorAccount=admin01')
    expect(url).toContain('from=2026-12-08T00%3A00%3A00.000Z')
    expect(url).not.toContain('targetId=')
  })

  it('客户软删走 DELETE 动词，SSO 发起回 stage 形状', async () => {
    const { client, calls } = stubClient((call) =>
      call.method === 'DELETE'
        ? jsonResponse(ok({ id: 11, code: '5PAE001' }))
        : jsonResponse(
            ok({ account: 'admin01', sessionToken: 'sess', bearerToken: 'tok', stage: 'SUCCESS' }),
          ),
    )
    await deleteOmpCustomer(client, 11)
    expect(calls[0]?.method).toBe('DELETE')
    expect(calls[0]?.url).toBe('http://api.test/api/omp/customers/11')
    const sso = await startOmpCustomerSsoLogin(client, 11)
    expect(calls[1]?.url).toBe('http://api.test/api/omp/customers/11/sso-login')
    expect(sso.stage).toBe('SUCCESS')
    expect(sso.account).toBe('admin01')
  })
})

describe('OMP 员工列表端点（契约 OMP v1.0.15）', () => {
  it('筛选/分页参数成对下发、空值不下发，分页形状原样回传', async () => {
    const { client, calls } = stubClient(() =>
      jsonResponse(
        ok({
          items: [
            {
              id: 9,
              account: 'staff01',
              name: '员工一',
              status: 'ENABLED',
              roleId: 3,
              wmsVisibleWarehouseIds: [21],
              ompVisibleWarehouseIds: [21, 22],
              visibleCustomerIds: [11],
            },
          ],
          total: 1,
          page: 0,
          size: 20,
        }),
      ),
    )
    const page = await listOmpEmployees(client, {
      keyword: 'staff',
      status: 'ENABLED',
      page: 0,
      size: 20,
    })
    const url = calls[0]?.url ?? ''
    expect(url).toContain('/api/omp/employees?')
    expect(url).toContain('keyword=staff')
    expect(url).toContain('status=ENABLED')
    expect(url).toContain('page=0')
    expect(url).toContain('size=20')
    expect(page.total).toBe(1)
    expect(page.items[0]?.account).toBe('staff01')
    expect(page.items[0]).not.toHaveProperty('passwordHash')
  })

  it('无筛选时仅下发分页参数（keyword/status 不出现）', async () => {
    const { client, calls } = stubClient(() =>
      jsonResponse(ok({ items: [], total: 0, page: 1, size: 20 })),
    )
    await listOmpEmployees(client, { page: 1, size: 20 })
    const url = calls[0]?.url ?? ''
    expect(url).toContain('page=1')
    expect(url).not.toContain('keyword=')
    expect(url).not.toContain('status=')
  })
})

describe('P0011 员工责任面端点（契约 OMP v1.0.23 新增 11 操作）', () => {
  it('上级/兜底/绑定/清单路径与请求体形状逐字对齐', async () => {
    const { client, calls } = stubClient(() => jsonResponse(ok({})))
    await setOmpEmployeeSuperior(client, 9, 3)
    await setOmpEmployeeSuperior(client, 9, null)
    await getOmpResponsibilityFallback(client)
    await setOmpResponsibilityFallback(client, 3)
    await getOmpCustomerResponsibleEmployee(client, 11)
    await setOmpCustomerResponsibleEmployee(client, 11, null)
    await listOmpEmployeeCustomerBindings(client, { unboundOnly: true })
    await createOmpEmployee(client, {
      account: 'new01',
      name: '新人',
      password: 'x',
      superiorEmployeeId: 3,
    })
    expect(calls.map((c) => `${c.method} ${new URL(c.url).pathname}`)).toEqual([
      'POST /api/omp/employees/9/superior',
      'POST /api/omp/employees/9/superior',
      'GET /api/omp/employees/responsibility-fallback',
      'POST /api/omp/employees/responsibility-fallback',
      'GET /api/omp/customers/11/responsible-employee',
      'POST /api/omp/customers/11/responsible-employee',
      'GET /api/omp/employee-customer-bindings',
      'POST /api/omp/employees',
    ])
    expect(calls[0]?.body).toEqual({ superiorEmployeeId: 3 })
    expect(calls[1]?.body).toEqual({ superiorEmployeeId: null })
    expect(calls[3]?.body).toEqual({ employeeId: 3 })
    expect(calls[5]?.body).toEqual({ employeeId: null })
    expect(calls[6]?.url).toContain('unboundOnly=true')
    expect(calls[7]?.body).toMatchObject({ account: 'new01', superiorEmployeeId: 3 })
  })

  it('员工候选全量端点与绑定清单分页参数（A7/A8，契约 OMP v1.0.33）', async () => {
    const { client, calls } = stubClient((call) =>
      call.url.includes('/employees/candidates')
        ? jsonResponse(ok([{ id: 1, account: 'admin' }]))
        : jsonResponse(ok({ items: [], total: 0, page: 1, size: 200 })),
    )
    const candidates = await listOmpEmployeeCandidates(client)
    expect(candidates).toHaveLength(1)
    await listOmpEmployeeCandidates(client, { keyword: 'ops', status: 'ENABLED' })
    const page = await listOmpEmployeeCustomerBindings(client, { page: 1, size: 200 })
    expect(page).toEqual({ items: [], total: 0, page: 1, size: 200 })
    expect(calls[0]?.url).toContain('/api/omp/employees/candidates')
    expect(calls[0]?.url).not.toContain('size=')
    expect(calls[1]?.url).toContain('keyword=ops')
    expect(calls[1]?.url).toContain('status=ENABLED')
    expect(calls[2]?.url).toContain('/api/omp/employee-customer-bindings')
    expect(calls[2]?.url).toContain('page=1')
    expect(calls[2]?.url).toContain('size=200')
  })

  it('停用预览参数、确认/紧急请求体、真空待办队列与出清', async () => {
    const { client, calls } = stubClient(() => jsonResponse(ok({})))
    await getOmpEmployeeDisablePreview(client, 9, {
      transferTargetEmployeeId: 3,
      fallbackAdministratorId: 5,
    })
    await disableOmpEmployee(client, 9, { fallbackAdministratorId: 5 })
    await emergencyDisableOmpEmployee(client, 9, { reason: '账号疑似被盗' })
    await listOmpResponsibilityVacuumTodos(client, { status: 'PENDING' })
    await resolveOmpResponsibilityVacuumTodo(client, 7, '已扩范围')
    expect(calls[0]?.url).toContain('/api/omp/employees/9/disable-preview?')
    expect(calls[0]?.url).toContain('transferTargetEmployeeId=3')
    expect(calls[0]?.url).toContain('fallbackAdministratorId=5')
    expect(new URL(calls[1]?.url ?? '').pathname).toBe('/api/omp/employees/9/disable')
    expect(calls[1]?.body).toEqual({ fallbackAdministratorId: 5 })
    expect(new URL(calls[2]?.url ?? '').pathname).toBe('/api/omp/employees/9/emergency-disable')
    expect(calls[2]?.body).toEqual({ reason: '账号疑似被盗' })
    expect(calls[3]?.url).toContain('/api/omp/responsibility-vacuum-todos?')
    expect(calls[3]?.url).toContain('status=PENDING')
    expect(new URL(calls[4]?.url ?? '').pathname).toBe(
      '/api/omp/responsibility-vacuum-todos/7/resolve',
    )
    expect(calls[4]?.body).toEqual({ note: '已扩范围' })
  })

  it('员工列表上级筛选参数下发，409 拦截错误原文透传', async () => {
    const { client, calls } = stubClient((call) =>
      call.url.includes('/disable')
        ? jsonResponse(
            { code: 'EMPLOYEE_DISABLE_BLOCKED', message: '员工停用被拦截：唯一可见', data: null },
            409,
          )
        : jsonResponse(ok({ items: [], total: 0, page: 0, size: 20 })),
    )
    await listOmpEmployees(client, {
      withoutSuperior: true,
      superiorEmployeeId: 3,
      page: 0,
      size: 20,
    })
    expect(calls[0]?.url).toContain('withoutSuperior=true')
    expect(calls[0]?.url).toContain('superiorEmployeeId=3')
    await expect(disableOmpEmployee(client, 9)).rejects.toMatchObject({
      code: 'EMPLOYEE_DISABLE_BLOCKED',
      message: '员工停用被拦截：唯一可见',
    } satisfies Partial<ApiError>)
  })
})

describe('员工状态回读枚举标签（契约 ENABLED/DISABLED）', () => {
  it('两值映射启用/停用，未登记值回落原文不硬套停用', () => {
    expect(employeeStatusLabel('ENABLED')).toBe('启用')
    expect(employeeStatusLabel('DISABLED')).toBe('停用')
    expect(employeeStatusLabel('SUSPENDED')).toBe('SUSPENDED')
  })
})
