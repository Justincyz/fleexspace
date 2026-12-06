import { describe, expect, it } from 'vitest'
import { collectMenuCodes, filterMenus } from '../permissions'
import { mockLogin, OMP_MENUS, OMS_MENUS } from '../mock'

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

  it('套餐锁集合恰为 4 项且带 locked 标记，登录过滤后标记保留', async () => {
    const lockedTitles: string[] = []
    const walk = (nodes: typeof OMP_MENUS) => {
      for (const n of nodes) {
        if (n.locked) lockedTitles.push(n.title)
        if (n.children) walk(n.children)
      }
    }
    walk(OMP_MENUS)
    expect(lockedTitles.sort()).toEqual(['公告设置', '品牌设置', '序列号管理', '预警设置'])
    const admin = await mockLogin('omp', 'admin', 'mock1234')
    const grantedLocked: string[] = []
    const walkGranted = (nodes: typeof admin.menus) => {
      for (const n of nodes) {
        if (n.locked) grantedLocked.push(n.title)
        if (n.children) walkGranted(n.children)
      }
    }
    walkGranted(admin.menus)
    expect(grantedLocked.sort()).toEqual(['公告设置', '品牌设置', '序列号管理', '预警设置'])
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
