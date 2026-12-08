import { describe, expect, it } from 'vitest'
import {
  canCustomerTransition,
  dashboardSummary,
  filterCustomers,
  filterEmployeesLocal,
  filterProducts,
  findSkuConflict,
  generateCustomerCode,
  getApiCredential,
  isWarehouseCodeTaken,
  listLocations,
  listZones,
  maskSecret,
  MOCK_CUSTOMERS,
  MOCK_EMPLOYEES,
  MOCK_OMS_ROLES,
  MOCK_PRODUCTS,
  MOCK_WAREHOUSE_RECORDS,
  omsRoleCanCreate,
  productVolumetricWeightKg,
  validateProduct,
  validateWarehouseEdit,
} from '../masterdata'

describe('仓库主数据（规格 §4.1 / TC-WP02-001）', () => {
  it('编码与币种为 ★ 字段：编辑时改动被校验拦下，其余字段可改', () => {
    const original = MOCK_WAREHOUSE_RECORDS[0]
    expect(validateWarehouseEdit(original, { code: 'OTHER' })).toContain('仓库编码创建后不可修改')
    expect(validateWarehouseEdit(original, { currency: 'EUR' })).toContain('结算币种创建后不可修改')
    expect(validateWarehouseEdit(original, { name: '新名称', address: 'New Addr' })).toEqual([])
  })

  it('仓库编码唯一：含已存在编码重复新建被识别', () => {
    expect(isWarehouseCodeTaken('MUSEZIYING')).toBe(true)
    expect(isWarehouseCodeTaken('MUSEZIYING', 'MUSEZIYING')).toBe(false)
    expect(isWarehouseCodeTaken('NEWCODE')).toBe(false)
  })

  it('库区/库位按仓过滤，系统虚拟区/位带 system 标记（TC-WP02-009）', () => {
    const zones = listZones('MUSEZIYING')
    expect(zones.map((z) => z.code)).toEqual(['MUSEAQ01', 'MUSEAQ02', 'Virtual_Zone'])
    const locations = listLocations('MUSEZIYING')
    expect(locations.find((l) => l.code === 'Virtual_Location')?.system).toBe(true)
    expect(locations.find((l) => l.code === 'MUSEKW01')?.zoneCode).toBe('MUSEAQ01')
  })
})

describe('客户主数据（规格 §4.1 / TC-WP02-002）', () => {
  it('客户代码按 5PAE 序列生成且不与现有冲突', () => {
    const codes = MOCK_CUSTOMERS.map((c) => c.code)
    const next = generateCustomerCode(codes)
    expect(next).toBe('5PAE011')
    expect(codes).not.toContain(next)
  })

  it('多维筛选：状态 + 可用仓 + 关键词', () => {
    expect(filterCustomers(MOCK_CUSTOMERS, { status: '停用' }).map((c) => c.code)).toEqual([
      '5PAE009',
    ])
    expect(
      filterCustomers(MOCK_CUSTOMERS, { warehouseCode: 'MUSEEU01' }).map((c) => c.code),
    ).toEqual(['5PAE002'])
    expect(filterCustomers(MOCK_CUSTOMERS, { keyword: 'jdt' }).map((c) => c.code)).toEqual([
      '5PAE003',
    ])
  })

  it('状态机：待激活只能到可用，可用/停用可互转，待激活不得直达停用', () => {
    expect(canCustomerTransition('待激活', '可用')).toBe(true)
    expect(canCustomerTransition('待激活', '停用')).toBe(false)
    expect(canCustomerTransition('可用', '停用')).toBe(true)
    expect(canCustomerTransition('停用', '可用')).toBe(true)
  })
})

describe('产品主数据（规格 §4.2 / TC-WP02-003/004/006）', () => {
  it('SKU 客户内唯一：同客户撞码拒绝、跨客户同码放行（D0006 裁定）', () => {
    // 同客户（5PAE001）已有 MUSETESTSKU01 → 冲突，拒绝
    const conflict = findSkuConflict(MOCK_PRODUCTS, '5PAE001', 'MUSETESTSKU01')
    expect(conflict?.id).toBe('p1')
    expect(conflict?.customerCode).toBe('5PAE001')
    // 跨客户同码放行：MUSETESTSKU01 只属 5PAE001，5PAE002 / 5PAE003 可同码建品
    expect(findSkuConflict(MOCK_PRODUCTS, '5PAE002', 'MUSETESTSKU01')).toBeNull()
    expect(findSkuConflict(MOCK_PRODUCTS, '5PAE003', 'MUSETESTSKU01')).toBeNull()
    // 反向同理：MUSE-J10-001 属 5PAE002，对 5PAE001 不构成冲突、对 5PAE002 本人构成冲突
    expect(findSkuConflict(MOCK_PRODUCTS, '5PAE001', 'MUSE-J10-001')).toBeNull()
    expect(findSkuConflict(MOCK_PRODUCTS, '5PAE002', 'MUSE-J10-001')?.id).toBe('p6')
    // 编辑时排除自身不算冲突；全新 SKU 无冲突
    expect(findSkuConflict(MOCK_PRODUCTS, '5PAE001', 'MUSETESTSKU01', 'p1')).toBeNull()
    expect(findSkuConflict(MOCK_PRODUCTS, '5PAE001', 'BRAND-NEW-SKU')).toBeNull()
  })

  it('表单校验：长宽高/重量必填为正数（缺失不得静默放行）', () => {
    expect(
      validateProduct({ sku: 'X', name: 'n', lengthCm: 0, widthCm: 1, heightCm: 1, weightKg: 1 }),
    ).toContain('长宽高必须为正数（入库计费主数据必填）')
    expect(
      validateProduct({ sku: 'X', name: 'n', lengthCm: 1, widthCm: 1, heightCm: 1, weightKg: 1 }),
    ).toEqual([])
  })

  it('按客户 + 状态筛选；BIG 样品体积重走共享口径 = 200kg', () => {
    const pending = filterProducts(MOCK_PRODUCTS, { status: '待审核' })
    expect(pending.map((p) => p.sku)).toEqual(['JDT-PEND-001', 'MUSETESTSKU05-NEW'])
    const big = MOCK_PRODUCTS.find((p) => p.sku === 'MUSETESTSKU02-BIG')
    expect(big && productVolumetricWeightKg(big)).toBe(200)
  })
})

describe('OMS 角色与子账号（规格 §8.2 / F13 定案 A）', () => {
  it('下单能力随角色走：无创建权的角色不能下单，授予后放行', () => {
    const sub = MOCK_OMS_ROLES.find((r) => r.id === 'or-sub')
    const operator = MOCK_OMS_ROLES.find((r) => r.id === 'or-operator')
    const admin = MOCK_OMS_ROLES.find((r) => r.id === 'or-admin')
    expect(sub && omsRoleCanCreate(sub, 'outbound')).toBe(false)
    expect(sub && omsRoleCanCreate(sub, 'inbound')).toBe(false)
    expect(operator && omsRoleCanCreate(operator, 'outbound')).toBe(true)
    expect(admin && omsRoleCanCreate(admin, 'outbound')).toBe(true)
  })
})

describe('API 凭证（规格 §4.5 铁律）', () => {
  it('脱敏值不含明文主体，页面无从回显完整 Secret', () => {
    const credential = getApiCredential('5PAE001')
    expect(credential).not.toBeNull()
    const masked = maskSecret(credential?.appSecret ?? '')
    expect(masked).not.toContain('9f8e7d6c')
    expect(masked.startsWith('sk')).toBe(true)
    expect(maskSecret('short')).toBe('********')
  })
})

describe('OMP 首页聚合', () => {
  it('计数与演示数据一致：待审核只计非免审客户产品', () => {
    const summary = dashboardSummary()
    expect(summary.customerTotal).toBe(5)
    expect(summary.customerActive).toBe(3)
    expect(summary.customerDisabled).toBe(1)
    expect(summary.customerPending).toBe(1)
    expect(summary.warehouseTotal).toBe(3)
    expect(summary.pendingReviewCount).toBe(2)
  })
})

describe('员工本地筛选（与服务端 pageEmployees 同语义，契约 OMP v1.0.15）', () => {
  it('keyword 对账号/姓名包含匹配、大小写不敏感、空白不过滤', () => {
    const byAccount = filterEmployeesLocal(MOCK_EMPLOYEES, { keyword: 'MUSETEST' }, 0, 20)
    expect(byAccount.total).toBe(2)
    expect(byAccount.items.map((e) => e.account)).toEqual(['musetestwms', 'museteststaff'])
    const byName = filterEmployeesLocal(MOCK_EMPLOYEES, { keyword: '运营' }, 0, 20)
    expect(byName.items.map((e) => e.account)).toEqual(['omp.ops'])
    const blank = filterEmployeesLocal(MOCK_EMPLOYEES, { keyword: '  ' }, 0, 20)
    expect(blank.total).toBe(MOCK_EMPLOYEES.length)
  })

  it('status 枚举映射中文状态：DISABLED 只留停用、ENABLED 排除停用', () => {
    const disabled = filterEmployeesLocal(MOCK_EMPLOYEES, { status: 'DISABLED' }, 0, 20)
    expect(disabled.items.map((e) => e.account)).toEqual(['museteststaff'])
    const enabled = filterEmployeesLocal(MOCK_EMPLOYEES, { status: 'ENABLED' }, 0, 20)
    expect(enabled.total).toBe(3)
    expect(enabled.items.some((e) => e.account === 'museteststaff')).toBe(false)
  })

  it('分页切片与 total 口径：total 为过滤后总数、items 为页切片', () => {
    const page2 = filterEmployeesLocal(MOCK_EMPLOYEES, {}, 1, 3)
    expect(page2.total).toBe(4)
    expect(page2.items).toHaveLength(1)
    const filtered = filterEmployeesLocal(
      MOCK_EMPLOYEES,
      { keyword: 'muse', status: 'ENABLED' },
      0,
      20,
    )
    expect(filtered.items.map((e) => e.account)).toEqual(['musetestwms'])
  })
})
