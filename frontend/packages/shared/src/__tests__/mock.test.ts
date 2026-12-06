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
})
