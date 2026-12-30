import { afterEach, describe, expect, it } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { elementPlusOptions } from '../element-plus'
import { defineComponent } from 'vue'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { beginPageRequest, endPageRequest, mockLogin } from '@fleex/shared'
import ShellView from '../views/ShellView.vue'
import { session } from '../session'
import { seedSession } from './helpers'

const Blank = defineComponent({ template: '<div>页面占位</div>' })

function makeRouter(): Router {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/',
        component: ShellView,
        children: [{ path: '/home', component: Blank }],
      },
    ],
  })
}

/** 以真实 Mock 登录结果（含菜单）挂载应用壳 */
async function mountShell(account: string): Promise<VueWrapper> {
  const login = await mockLogin('omp', account, 'mock1234')
  seedSession(login)
  const router = makeRouter()
  const wrapper = mount(ShellView, {
    global: { plugins: [[ElementPlus, elementPlusOptions], router] },
    attachTo: document.body,
  })
  await router.push('/home')
  await router.isReady()
  await flushPromises()
  // el-menu 首轮渲染需真实时钟节拍（同 mountPage 口径）
  await new Promise((r) => setTimeout(r, 350))
  await flushPromises()
  return wrapper
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMP 应用壳 · 菜单权威枚举对齐（QA 第 4 轮 S3-4）', () => {
  it('全权限账号：补齐节点渲染、非菜单节点不出现、仓库列表为独立一级项', async () => {
    const wrapper = await mountShell('admin')
    const aside = wrapper.find('.aside')
    const text = aside.text()
    for (const title of ['分类管理', '全局设置', '代理设置', 'ERP授权', '预警消息', '仓库列表']) {
      expect(text).toContain(title)
    }
    expect(text).not.toContain('增值服务')
    expect(text).not.toContain('库区/库位')
    expect(text).not.toContain('预警/公告/品牌')
    const orders = wrapper
      .findAll('.el-sub-menu')
      .find((s) => s.find('.el-sub-menu__title').text() === '全局订单')
    expect(orders?.text()).toContain('到货通知单')
    expect(orders?.text()).not.toContain('入库单')
    expect(orders?.text()).not.toContain('转运')
  })

  it('套餐锁节点带「套餐锁定」标记，恰 2 项（序列号管理/品牌）', async () => {
    // 前端预警包（2026-12-08）口径变更：预警设置随预警规则模块落地
    // （P0009 / 契约 OMP v1.0.16）解除套餐锁，锁集合由 4 项收为 3 项；
    // 公告前端接线包（2026-12-10）口径变更：公告设置随公告模块落地
    // （P0010 / 契约 OMP v1.0.22）解除套餐锁，锁集合由 3 项收为 2 项；
    // 两菜单项仍渲染、仅不再带锁定标记（下方断言）。
    const wrapper = await mountShell('admin')
    const tags = wrapper.findAll('.locked-tag')
    expect(tags.length).toBeGreaterThan(0)
    for (const tag of tags) expect(tag.text()).toBe('套餐锁定')
    // el-menu 在 jsdom 下子菜单项有重复渲染，按菜单项去重后统计锁定项集合
    // UI 63 图标成套：品牌设置图标为 logo 字形 <text>，菜单文本提取须剔除图标字形
    const menuTitle = (item: { text: () => string; find: (s: string) => { exists: () => boolean; text: () => string } }) =>
      item.text().replace(item.find('.menu-icon').exists() ? item.find('.menu-icon').text() : '', '').replace('套餐锁定', '').trim()
    const lockedItems = wrapper
      .findAll('.el-menu-item')
      .filter((item) => item.find('.locked-tag').exists())
      .map(menuTitle)
    expect([...new Set(lockedItems)].sort()).toEqual(['品牌设置', '序列号管理'])
    const alertItem = wrapper
      .findAll('.el-menu-item')
      .find((item) => menuTitle(item) === '预警设置')
    expect(alertItem).toBeTruthy()
    expect(alertItem?.find('.locked-tag').exists()).toBe(false)
    const announcementItem = wrapper
      .findAll('.el-menu-item')
      .find((item) => menuTitle(item) === '公告设置')
    expect(announcementItem).toBeTruthy()
    expect(announcementItem?.find('.locked-tag').exists()).toBe(false)
  })

  it('子集账号（运营专员）：未授予的补齐节点与锁定标记均不渲染', async () => {
    const wrapper = await mountShell('omp.ops')
    const text = wrapper.find('.aside').text()
    expect(text).toContain('到货通知单')
    expect(text).not.toContain('分类管理')
    expect(text).not.toContain('ERP授权')
    expect(wrapper.findAll('.locked-tag')).toHaveLength(0)
  })

  it('菜单重装配失败：壳层错误提示呈现失败原文（无失败时不呈现）', async () => {
    const clean = await mountShell('admin')
    expect(clean.find('[data-testid="omp-shell-menu-error"]').exists()).toBe(false)
    clean.unmount()
    const wrapper = await mountShell('admin')
    session.menuError = '菜单服务不可用（INTERNAL）'
    await flushPromises()
    const banner = wrapper.find('[data-testid="omp-shell-menu-error"]')
    expect(banner.exists()).toBe(true)
    expect(banner.text()).toContain('菜单服务不可用（INTERNAL）')
    expect(banner.text()).toContain('上次装配的菜单')
    session.menuError = ''
  })
})

describe('五态深挖·加载态（§89）', () => {
  it('请求在途时 Shell 明示加载中，归零后消失', async () => {
    const wrapper = await mountShell('admin')
    expect(wrapper.find('[data-testid="omp-shell-loading"]').exists()).toBe(false)
    beginPageRequest()
    await flushPromises()
    expect(wrapper.find('[data-testid="omp-shell-loading"]').text()).toContain('加载中')
    endPageRequest()
    await flushPromises()
    expect(wrapper.find('[data-testid="omp-shell-loading"]').exists()).toBe(false)
  })
})
