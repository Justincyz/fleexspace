/**
 * 文件说明：OMS 壳层骨架屏 routeReady 回归测试（D-169-02）。
 * 切页后页面请求在 60ms 内快速归零时，内容不得永久隐藏：
 * 请求归零回调清掉兜底定时器后必须仍有路径标记 routeReady，
 * 否则订单规则表等页面元素存在但 hidden（E2E oms-round95-dirtyguard 实证）。
 */
import { afterEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, nextTick, onMounted } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beginPageRequest, endPageRequest } from '@fleex/shared'
import { elementPlusOptions } from '../element-plus'
import ShellView from '../views/ShellView.vue'
import { seedSession } from './helpers'

const Home = defineComponent({ template: '<div data-testid="home-stub">home</div>' })
const Rules = defineComponent({
  template: '<div data-testid="oms-order-rules-table">rules</div>',
  setup() {
    // 模拟订单规则页单请求快返回：挂载即 begin/end 同步归零
    onMounted(() => {
      beginPageRequest()
      endPageRequest()
    })
  },
})

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMS 壳层 routeReady（D-169-02）', () => {
  it('切页后请求 60ms 内归零，页面内容仍须显现不得永久 hidden', async () => {
    seedSession({ account: 'musetest', customerCode: '5PAE001' })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        {
          path: '/',
          component: ShellView,
          children: [
            { path: '/home', component: Home },
            { path: '/platform/rules', component: Rules },
          ],
        },
      ],
    })
    const wrapper = mount(ShellView, {
      global: { plugins: [[ElementPlus, elementPlusOptions], router] },
      attachTo: document.body,
    })
    await router.push('/home')
    await router.isReady()
    await flushPromises()
    // 等首页 routeReady 兜底闩锁（400ms）完成，模拟 E2E 先在其他页停留
    await new Promise((resolve) => setTimeout(resolve, 500))
    await flushPromises()
    expect(wrapper.find('[data-testid="home-stub"]').isVisible()).toBe(true)

    // 回订单规则页：固定时钟模拟真实浏览器时序——切页后请求 begin
    // 清掉 400ms 兜底、60ms 守卫窗内归零（jsdom push 本身耗时会掩盖竞态）
    const fixedNow = Date.now()
    const nowSpy = vi.spyOn(Date, 'now').mockReturnValue(fixedNow)
    await router.push('/platform/rules')
    await flushPromises()
    await nextTick()
    beginPageRequest()
    endPageRequest()
    nowSpy.mockRestore()
    await flushPromises()
    // 超过骨架 300ms 与兜底 400ms 两道定时后仍须显现
    await new Promise((resolve) => setTimeout(resolve, 600))
    await flushPromises()
    await nextTick()
    expect(wrapper.find('[data-testid="oms-order-rules-table"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="oms-order-rules-table"]').isVisible()).toBe(true)
    wrapper.unmount()
  })
})
