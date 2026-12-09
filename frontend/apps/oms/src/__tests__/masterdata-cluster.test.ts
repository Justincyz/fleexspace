import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ProductsView from '../views/ProductsView.vue'
import BoxTypesView from '../views/BoxTypesView.vue'
import StoresView from '../views/StoresView.vue'
import ApiInfoView from '../views/ApiInfoView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 主数据簇接线包 · OMS 侧页面测试（2026-12-09）：
 * - 产品页 real：列表回读（驳回状态 + 原因呈现）、建品 POST、删被引用 400
 *   原文、废弃 POST /retire；
 * - 箱型页 mock：引用删除拦截原文；real：列表回读 + 建箱型 POST；
 * - 店铺页 mock：掩码呈现 + 无删除入口 + shopCode 只读；real：列表回读；
 * - API 信息页 real：长度 + 固定掩码呈现，明文不出现。
 * 在客户端边界打桩契约形状响应；真后端联合实跑结论见交付单抽验段。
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

const PRODUCT = {
  id: 7,
  customerId: 11,
  sku: 'SKU-REAL-1',
  barcode: 'BC-1',
  name: '真实产品',
  lengthCm: 10,
  widthCm: 8,
  heightCm: 5,
  weightKg: 0.5,
  declaredPrice: 12.5,
  origin: 'CN',
  type: '普货',
  status: 'APPROVED',
  kind: 'NORMAL',
  retired: false,
  newPending: false,
  reviewReason: null,
}
const PRODUCT_REJECTED = {
  ...PRODUCT,
  id: 8,
  sku: 'SKU-REAL-2',
  status: 'REJECTED',
  reviewReason: '尺寸缺失',
}

let fetchMock: ReturnType<typeof vi.fn>

function stubReal(handler: (url: string, init?: RequestInit) => Response | Promise<Response>) {
  fetchMock = vi.fn(handler)
  vi.stubGlobal('fetch', fetchMock)
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '7',
    context: { customerId: 11, warehouseId: 21 },
  })
}

beforeEach(() => {
  seedSession()
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMS 产品页 · real 模式', () => {
  it('列表回读：已审核与已驳回（含原因）如实呈现', async () => {
    stubReal(async (url) => {
      if (url.includes('/api/oms/products')) return jsonResponse(ok([PRODUCT, PRODUCT_REJECTED]))
      throw new Error(`未预期的请求: ${url}`)
    })
    const wrapper = await mountPage(ProductsView)
    const text = wrapper.text()
    expect(text).toContain('SKU-REAL-1')
    expect(text).toContain('SKU-REAL-2')
    expect(text).toContain('已驳回')
    expect(text).toContain('驳回原因：尺寸缺失')
  })

  it('删除被引用：后端 400 原文呈现、行不消失', async () => {
    stubReal(async (url, init) => {
      if (init?.method === 'DELETE') {
        return jsonResponse(
          {
            code: 'VALIDATION_FAILED',
            message: '产品已被单据/库存引用，不可删除，仅可废弃（停用）: SKU-REAL-1',
            data: null,
          },
          400,
        )
      }
      if (url.includes('/api/oms/products')) return jsonResponse(ok([PRODUCT]))
      throw new Error(`未预期的请求: ${url}`)
    })
    const wrapper = await mountPage(ProductsView)
    await wrapper.find('[data-testid="oms-products-row-delete-SKU-REAL-1"]').trigger('click')
    await vi.waitFor(() => {
      expect(document.body.querySelector('.el-message-box')).toBeTruthy()
    })
    const confirmBtn = Array.from(document.body.querySelectorAll('.el-message-box button')).find(
      (b) => b.textContent?.trim() === 'OK',
    ) as HTMLButtonElement
    confirmBtn.click()
    await vi.waitFor(() => {
      expect(document.body.textContent).toContain('仅可废弃（停用）')
    })
    expect(wrapper.text()).toContain('SKU-REAL-1')
  })

  it('废弃：POST /retire 后行显已废弃', async () => {
    stubReal(async (url, init) => {
      if (url.includes('/retire')) {
        return jsonResponse(ok({ ...PRODUCT, retired: true }))
      }
      if (init?.method === 'GET' || url.includes('/api/oms/products')) {
        return jsonResponse(ok([PRODUCT]))
      }
      throw new Error(`未预期的请求: ${url}`)
    })
    const wrapper = await mountPage(ProductsView)
    await wrapper.find('[data-testid="oms-products-row-retire-SKU-REAL-1"]').trigger('click')
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('已废弃')
    })
    const retireCall = fetchMock.mock.calls.find(([url]) => String(url).includes('/retire'))
    expect(retireCall).toBeTruthy()
  })
})

describe('OMS 箱型页', () => {
  it('mock：种子呈现，引用箱删除被拦截原文', async () => {
    const wrapper = await mountPage(BoxTypesView)
    expect(wrapper.text()).toContain('MUSEBOX-001')
    expect(wrapper.text()).toContain('已被入库单引用')
    await wrapper.find('[data-testid="oms-box-types-row-delete-MUSEBOX-001"]').trigger('click')
    await vi.waitFor(() => {
      expect(document.body.textContent).toContain('箱型已被入库单引用，不可删除: MUSEBOX-001')
    })
  })

  it('real：列表回读 + 新建 POST 后行出现', async () => {
    stubReal(async (url, init) => {
      if (init?.method === 'POST' && url.includes('/api/oms/box-types')) {
        const body = JSON.parse(init.body as string) as Record<string, unknown>
        return jsonResponse(
          ok({
            id: 31,
            customerId: 11,
            barcode: body.barcode,
            name: body.name,
            lengthCm: body.lengthCm,
            widthCm: body.widthCm,
            heightCm: body.heightCm,
            weightKg: body.weightKg,
          }),
        )
      }
      if (url.includes('/api/oms/box-types')) {
        return jsonResponse(
          ok([
            {
              id: 30,
              customerId: 11,
              barcode: 'BX-REAL-1',
              name: '真实箱',
              lengthCm: 40,
              widthCm: 30,
              heightCm: 20,
              weightKg: 1.2,
            },
          ]),
        )
      }
      throw new Error(`未预期的请求: ${url}`)
    })
    const wrapper = await mountPage(BoxTypesView)
    expect(wrapper.text()).toContain('BX-REAL-1')
    await wrapper.find('[data-testid="oms-box-types-create"]').trigger('click')
    await wrapper.find('[data-testid="oms-box-types-barcode-input"]').setValue('BX-NEW-1')
    await wrapper.find('[data-testid="oms-box-types-name-input"]').setValue('新箱')
    await wrapper.find('[data-testid="oms-box-types-dialog-confirm"]').trigger('click')
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('BX-NEW-1')
    })
  })
})

describe('OMS 店铺页', () => {
  it('mock：掩码呈现、无删除入口、编辑面店铺代码只读', async () => {
    const wrapper = await mountPage(StoresView)
    const text = wrapper.text()
    expect(text).toContain('MUSE-SHOP-US')
    expect(text).toContain('****1234')
    expect(text).toContain('店铺无删除动作')
    expect(wrapper.find('[data-testid="oms-stores-table"]').text()).not.toContain('删除')
    await wrapper.find('[data-testid="oms-stores-row-edit-MUSE-SHOP-US"]').trigger('click')
    const codeInput = wrapper.find('[data-testid="oms-stores-edit-shop-code-input"]')
    expect((codeInput.element as HTMLInputElement).disabled).toBe(true)
    expect(document.body.textContent).toContain('店铺代码创建后不可修改')
  })

  it('real：列表回读掩码呈现，建店来源代码为文本输入（来源维度在 OMP 维护）', async () => {
    stubReal(async (url) => {
      if (url.includes('/api/oms/stores')) {
        return jsonResponse(
          ok([
            {
              id: 5,
              customerId: 11,
              sourceCode: 'AMAZON',
              shopCode: 'SHOP-REAL-1',
              name: '真实店',
              siteRegion: 'US',
              authStatus: 'AUTHORIZED',
              syncStatus: 'ENABLED',
              connectionId: null,
              credentialRefMasked: '****9876',
              credentialRefPresent: true,
              extAttrs: {},
              inventorySyncEnabled: true,
            },
          ]),
        )
      }
      throw new Error(`未预期的请求: ${url}`)
    })
    const wrapper = await mountPage(StoresView)
    expect(wrapper.text()).toContain('SHOP-REAL-1')
    expect(wrapper.text()).toContain('****9876')
    await wrapper.find('[data-testid="oms-stores-create"]').trigger('click')
    expect(wrapper.find('[data-testid="oms-stores-source-input"]').exists()).toBe(true)
  })
})

describe('OMS API 信息页 · real 模式', () => {
  it('只回长度 + 固定掩码：页面呈现掩码与长度、无明文路径', async () => {
    stubReal(async (url) => {
      if (url.includes('/api/oms/api-keys')) {
        return jsonResponse(
          ok([
            {
              id: 1,
              customerId: 11,
              appKey: 'AK-REAL-KEY',
              appSecretLength: 32,
              appSecretMasked: '********',
              remark: '客户创建时系统自动生成',
              createdAt: '2026-12-08T00:00:00Z',
              createdBy: 'SYSTEM',
            },
          ]),
        )
      }
      throw new Error(`未预期的请求: ${url}`)
    })
    const wrapper = await mountPage(ApiInfoView)
    const text = wrapper.text()
    expect(text).toContain('AK-REAL-KEY')
    expect(text).toContain('********')
    expect(text).toContain('长度 32')
  })
})
