import { describe, expect, it } from 'vitest'
import { collectMenuCodes, filterMenus } from '../permissions'
import {
  buildLoginResultFromEmployeeMe,
  buildLoginResultFromOmsMe,
  mockLogin,
  OMP_MENUS,
  OMS_MENUS,
} from '../mock'
import type { EmployeeMeDto, OmsMeDto } from '../api'

describe('菜单权限过滤（规格 §8）', () => {
  it('分组节点在子项全部未授予时隐藏，部分授予时只留子项', () => {
    const granted = new Set(['oms.home', 'oms.inventory.products'])
    const menus = filterMenus(OMS_MENUS, granted)
    const titles = menus.map((m) => m.title)
    expect(titles).toContain('首页')
    expect(titles).toContain('库存')
    expect(titles).not.toContain('系统设置')
    const inventory = menus.find((m) => m.code === 'oms.inventory')
    expect(inventory?.children?.map((c) => c.code)).toEqual(['oms.inventory.products'])
  })
})

describe('OMP 菜单权威枚举对齐（QA 第 4 轮 S3-4 差额复核）', () => {
  // 权威枚举：《OMP二级菜单差额复核.md》第二节（主证＝开发文档 §15.1 实测菜单树）
  const EXPECTED: [string, string[]][] = [
    ['首页', []],
    ['客户管理', ['客户列表', '充值审核']],
    ['全局订单', ['到货通知单', '一件代发出库', '备货中转出库', '退件', '入库认领', '工单']],
    ['全局库存', ['产品库存', '箱库存', '退货库存']],
    ['产品管理', ['产品审核', '分类管理', '序列号管理']],
    ['物流管理', ['物流商账号', '物流渠道列表', '物流优选']],
    ['仓库列表', []],
    ['运费设置', ['燃油规则', '分区规则', '附加费规则', '物流费模板']],
    ['报价设置', ['物流费', '操作费', '仓租费', '总报价方案']],
    ['财务结算', ['业务费用', '应收账单', '成本对账', '账单模版']],
    ['统计分析', ['库存分析', '库龄分析', '物流分析']],
    ['账号权限', ['账号列表', '角色管理']],
    [
      '系统设置',
      [
        '全局设置',
        '打印模板',
        '公告设置',
        '品牌设置',
        '代理设置',
        'ERP授权',
        '预警设置',
        '预警消息',
        '收款账号',
        '汇率管理',
      ],
    ],
    ['工具模块', ['费用试算', '接口推送记录', '测试物流费分区', '任务中心']],
  ]

  it('一级 14 个、二级合计 48，逐组逐项与权威枚举一致', () => {
    expect(OMP_MENUS).toHaveLength(14)
    const actual = OMP_MENUS.map(
      (m) => [m.title, (m.children ?? []).map((c) => c.title)] as [string, string[]],
    )
    expect(actual).toEqual(EXPECTED)
    const childTotal = OMP_MENUS.reduce((sum, m) => sum + (m.children?.length ?? 0), 0)
    expect(childTotal).toBe(48)
  })

  it('补齐的实测节点存在（分类管理/全局设置/代理设置/ERP授权/预警消息 + 拆分 3 项）', () => {
    const codes = collectMenuCodes(OMP_MENUS)
    for (const code of [
      'omp.product.categories',
      'omp.product.serial-numbers',
      'omp.system.global',
      'omp.system.agents',
      'omp.system.erp-auth',
      'omp.system.alert-messages',
      'omp.system.announcements',
      'omp.system.branding',
      'omp.system.alert-settings',
    ]) {
      expect(codes).toContain(code)
    }
  })

  it('非菜单节点已撤下（增值服务/入库单/转运/库区/库位/合并节点）', () => {
    const codes = collectMenuCodes(OMP_MENUS)
    for (const code of [
      'omp.pricing.value-added',
      'omp.global-orders.inbound',
      'omp.global-orders.transshipment',
      'omp.warehouse.locations',
      'omp.system.notices',
    ]) {
      expect(codes).not.toContain(code)
    }
    const titles: string[] = []
    for (const m of OMP_MENUS) {
      titles.push(m.title, ...(m.children ?? []).map((c) => c.title))
    }
    expect(titles).not.toContain('增值服务')
    expect(titles).not.toContain('库区/库位')
    expect(titles).not.toContain('预警/公告/品牌')
    const orders = OMP_MENUS.find((m) => m.code === 'omp.global-orders')
    expect((orders?.children ?? []).map((c) => c.title)).not.toContain('入库单')
    expect((orders?.children ?? []).map((c) => c.title)).not.toContain('转运')
  })

  it('仓库列表为独立一级页（有路径、无二级子项）', () => {
    const warehouse = OMP_MENUS.find((m) => m.code === 'omp.warehouse')
    expect(warehouse?.title).toBe('仓库列表')
    expect(warehouse?.path).toBe('/warehouse/list')
    expect(warehouse?.children).toBeUndefined()
  })

  it('套餐锁集合恰为 3 项且带 locked 标记，登录过滤后标记保留', async () => {
    // 前端预警包（2026-12-08）口径变更：预警设置随预警规则模块落地
    // （P0009 / 契约 OMP v1.0.16）解除套餐锁，锁集合由 4 项收为 3 项；
    // 预警设置节点本身仍在菜单内（下方断言其存在且未锁定）。
    const lockedTitles: string[] = []
    const walk = (nodes: typeof OMP_MENUS) => {
      for (const n of nodes) {
        if (n.locked) lockedTitles.push(n.title)
        if (n.children) walk(n.children)
      }
    }
    walk(OMP_MENUS)
    expect(lockedTitles.sort()).toEqual(['公告设置', '品牌设置', '序列号管理'])
    const alertSettings = OMP_MENUS.flatMap((m) => m.children ?? []).find(
      (c) => c.code === 'omp.system.alert-settings',
    )
    expect(alertSettings?.title).toBe('预警设置')
    expect(alertSettings?.locked).toBeUndefined()
    const admin = await mockLogin('omp', 'admin', 'mock1234')
    const grantedLocked: string[] = []
    const walkGranted = (nodes: typeof admin.menus) => {
      for (const n of nodes) {
        if (n.locked) grantedLocked.push(n.title)
        if (n.children) walkGranted(n.children)
      }
    }
    walkGranted(admin.menus)
    expect(grantedLocked.sort()).toEqual(['公告设置', '品牌设置', '序列号管理'])
  })
})

describe('Mock 登录（规格 §2.2 / §8.3）', () => {
  it('OMP 管理员拿到全部菜单与客户切换位数据', async () => {
    const result = await mockLogin('omp', 'admin', 'mock1234')
    expect(result.menus.map((m) => m.code)).toEqual(OMP_MENUS.map((m) => m.code))
    expect(result.permissions).toEqual(collectMenuCodes(OMP_MENUS))
    expect(result.customers).toHaveLength(3)
  })

  it('密码错误与账号不存在统一提示', async () => {
    await expect(mockLogin('oms', 'musetest', 'wrong')).rejects.toThrow('账号或密码不正确')
    await expect(mockLogin('oms', 'nobody', 'mock1234')).rejects.toThrow('账号或密码不正确')
  })

  it('停用客户：密码正确才走到停用拦截（§8.3 顺序）', async () => {
    await expect(mockLogin('oms', 'disabled01', 'mock1234')).rejects.toThrow(
      '账号已经被停用，请联系WMS管理员',
    )
    await expect(mockLogin('oms', 'disabled01', 'wrong')).rejects.toThrow('账号或密码不正确')
  })

  it('F5 定案：子账号个人中心回显本人联系方式，不回显主账号', async () => {
    const admin = await mockLogin('oms', 'musetest', 'mock1234')
    const sub = await mockLogin('oms', 'musetestsub01', 'mock1234')
    expect(sub.profile.accountType).toBe('customer_sub')
    expect(sub.profile.email).toBe('sub01@musetest.example')
    expect(sub.profile.phone).toBe('13900000001')
    expect(sub.profile.email).not.toBe(admin.profile.email)
    expect(sub.profile.phone).not.toBe(admin.profile.phone)
  })

  it('子账号菜单被角色收窄、无系统设置入口（§8.2）', async () => {
    const sub = await mockLogin('oms', 'musetestsub01', 'mock1234')
    const codes = collectMenuCodes(sub.menus)
    expect(codes).toContain('oms.warehouse-service.outbound')
    expect(codes).not.toContain('oms.system.accounts')
    expect(codes).not.toContain('oms.account.assets')
  })

  it('子账号仓库数据范围收窄：仅自营仓（§8.2），管理员可见两仓', async () => {
    const admin = await mockLogin('oms', 'musetest', 'mock1234')
    const sub = await mockLogin('oms', 'musetestsub01', 'mock1234')
    expect(admin.warehouses.map((w) => w.code)).toEqual(['MUSEZIYING', 'MUSEEU01'])
    expect(sub.warehouses.map((w) => w.code)).toEqual(['MUSEZIYING'])
  })

  it('WMS 拣货员菜单为子集', async () => {
    const picker = await mockLogin('wms', 'wms.picker', 'mock1234')
    const codes = collectMenuCodes(picker.menus)
    expect(codes).toContain('wms.outbound.picking')
    expect(codes).not.toContain('wms.internal.destroy')
  })

  it('WMS 菜单口径：左侧一级 10 个，设置是顶栏入口（§3.3，总控裁定）', async () => {
    const admin = await mockLogin('wms', 'musetestwms', 'mock1234')
    const sidebar = admin.menus.filter((m) => m.placement !== 'topbar')
    const topbar = admin.menus.filter((m) => m.placement === 'topbar')
    expect(sidebar).toHaveLength(10)
    expect(sidebar.map((m) => m.code)).not.toContain('wms.settings')
    expect(topbar.map((m) => m.code)).toEqual(['wms.settings'])
    expect(topbar[0]?.path).toBe('/system')
    // 未授予设置权限的账号，顶栏入口同样不出现（与菜单同一授权口径）
    const picker = await mockLogin('wms', 'wms.picker', 'mock1234')
    expect(picker.menus.some((m) => m.code === 'wms.settings')).toBe(false)
  })
})

describe('real 模式会话装配（安全轮 · /auth/me 下发）', () => {
  function employeeMe(partial: Partial<EmployeeMeDto>): EmployeeMeDto {
    return {
      end: 'OMP',
      account: 'ops01',
      name: '运营一号',
      roleId: 5,
      roleName: '运营角色',
      permissions: [],
      warehouses: [{ id: 1, code: 'WH01', name: '一仓' }],
      customers: [{ id: 11, code: '5PAE001', name: '客户一' }],
      ...partial,
    }
  }

  it('员工装配：profile/清单用 /me 可证实字段，菜单按目录授权集收口（子项级）', () => {
    const result = buildLoginResultFromEmployeeMe(
      'omp',
      employeeMe({ permissions: ['OMP-1.1'] }),
      'tok-me-1',
    )
    expect(result.token).toBe('tok-me-1')
    expect(result.profile).toMatchObject({
      account: 'ops01',
      displayName: '运营一号',
      roleName: '运营角色',
      accountType: 'employee',
    })
    // 员工装配无联系方式字段：置空不臆造
    expect(result.profile.email).toBe('')
    expect(result.profile.phone).toBe('')
    expect(result.permissions).toEqual(['OMP-1.1'])
    expect(result.warehouses.map((w) => w.code)).toEqual(['WH01'])
    expect(result.customers.map((c) => c.code)).toEqual(['5PAE001'])
    // 只授予「客户列表」(OMP-1.1)：客户管理组仅剩客户列表，充值审核与首页均收口；
    // 产品管理组只剩序列号管理——目录无对应节点的套餐锁占位项，呈现层不设门（§16.10 口径）
    expect(result.menus.map((m) => m.code)).toEqual(['omp.customer', 'omp.product'])
    expect(result.menus[0]?.children?.map((c) => c.code)).toEqual(['omp.customer.list'])
    expect(result.menus[1]?.children?.map((c) => c.code)).toEqual(['omp.product.serial-numbers'])
  })

  it('员工装配：祖先授予覆盖子项、按钮级授予反显其菜单（与服务端同链口径）', () => {
    const byAncestor = buildLoginResultFromEmployeeMe(
      'omp',
      employeeMe({ permissions: ['OMP-13'] }),
      'tok-me-2',
    )
    const orders = byAncestor.menus.find((m) => m.code === 'omp.global-orders')
    expect(orders?.children?.map((c) => c.code)).toEqual([
      'omp.global-orders.arrival',
      'omp.global-orders.outbound',
      'omp.global-orders.stocking',
      'omp.global-orders.returns',
      'omp.global-orders.claims',
      'omp.global-orders.workorders',
    ])
    const byButton = buildLoginResultFromEmployeeMe(
      'omp',
      employeeMe({ permissions: ['OMP-1.1.3'] }),
      'tok-me-3',
    )
    expect(byButton.menus.map((m) => m.code)).toEqual(['omp.customer', 'omp.product'])
    expect(byButton.menus[0]?.children?.map((c) => c.code)).toEqual(['omp.customer.list'])
  })

  it('员工装配：授权集含前端菜单码（骨架期自由字符串角色）同样视为已授予', () => {
    const result = buildLoginResultFromEmployeeMe(
      'omp',
      employeeMe({ permissions: ['omp.customer.list'] }),
      'tok-me-4',
    )
    expect(result.menus.map((m) => m.code)).toEqual(['omp.customer', 'omp.product'])
    expect(result.menus[0]?.children?.map((c) => c.code)).toEqual(['omp.customer.list'])
  })

  it('WMS 装配：按 WMS 维权限集收口（收货 = 预到货通知单节点），顶栏设置同口径', () => {
    const result = buildLoginResultFromEmployeeMe(
      'wms',
      employeeMe({ end: 'WMS', permissions: ['WMS-1.1'] }),
      'tok-me-5',
    )
    expect(result.menus.map((m) => m.code)).toEqual(['wms.inbound'])
    expect(result.menus[0]?.children?.map((c) => c.code)).toEqual(['wms.inbound.receiving'])
  })

  function omsMe(partial: Partial<OmsMeDto>): OmsMeDto {
    return {
      account: 'devcust',
      type: 'ADMIN',
      email: 'dev@example.com',
      phone: '13800000000',
      roleId: null,
      roleName: null,
      permissions: [],
      customer: { id: 11, code: '5PAE001', name: '客户一', status: 'ENABLED' },
      warehouses: [{ id: 1, code: 'WH01', name: '一仓' }],
      ...partial,
    }
  }

  it('OMS 管理员装配：无角色口径呈现全量菜单，客户/联系方式用 /me 字段', () => {
    const result = buildLoginResultFromOmsMe(omsMe({}), 'tok-me-6')
    expect(result.profile).toMatchObject({
      account: 'devcust',
      accountType: 'customer_admin',
      email: 'dev@example.com',
      phone: '13800000000',
      customerCode: '5PAE001',
      customerName: '客户一',
    })
    expect(collectMenuCodes(result.menus)).toEqual(collectMenuCodes(OMS_MENUS))
    expect(result.warehouses.map((w) => w.code)).toEqual(['WH01'])
    expect(result.customers).toEqual([])
  })

  it('OMS 子账号装配：菜单按角色目录授权集收口，无目录对应节点的首页恒显', () => {
    const result = buildLoginResultFromOmsMe(
      omsMe({
        account: 'sub01',
        type: 'SUB',
        roleId: 9,
        roleName: '子账号角色',
        permissions: ['OMS-2.4'],
      }),
      'tok-me-7',
    )
    expect(result.profile.accountType).toBe('customer_sub')
    expect(result.profile.roleName).toBe('子账号角色')
    const codes = collectMenuCodes(result.menus)
    expect(codes).toContain('oms.home')
    expect(codes).toContain('oms.inventory')
    expect(codes).toContain('oms.inventory.products')
    expect(codes).not.toContain('oms.inventory.boxes')
    expect(codes).not.toContain('oms.system')
    expect(codes).not.toContain('oms.warehouse-service')
  })
})
