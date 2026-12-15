import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import CustomerView from '../views/CustomerView.vue'
import EmployeesView from '../views/EmployeesView.vue'
import InventoryGlobalView from '../views/InventoryGlobalView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * A 类包七 · OMP real 模式（盘点 A19+A20，契约 OMP v1.0.35）：
 * 箱/退货库存查询三参下发；新建员工当场选角色随创建载荷下发；
 * 新建客户真建后同流程绑定负责员工。以 stub fetch 在客户端边界断言。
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
async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}
function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}
async function chooseSelectOption(testId: string, label: string) {
  const host = byTestId(testId)
  const input = host.querySelector('input') as HTMLElement | null
  ;(input ?? host).click()
  await settle()
  await new Promise((resolve) => setTimeout(resolve, 150))
  await settle()
  const controls = input?.getAttribute('aria-controls')
  const scope = controls ? (document.getElementById(controls) ?? document.body) : document.body
  const item = [...scope.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find(
    (el) => el.textContent?.trim() === label,
  )
  if (!item) throw new Error(`未找到下拉选项：${label}`)
  item.click()
  await settle()
}
async function setInputValue(testId: string, value: string) {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

function customerDto(id: number, code: string) {
  return {
    id,
    code,
    name: code,
    company: code,
    country: 'CN',
    adminAccount: 'x',
    usableWarehouseIds: [21],
    productReviewExempt: false,
    status: 'ACTIVE',
    balances: {},
    creditLimit: 0,
    creditExpiry: null,
    warningBalance: 0,
    orderLimitAmount: 0,
    frozenAmount: 0,
  }
}
function employeeDto(id: number, account: string, name: string) {
  return {
    id,
    account,
    name,
    status: 'ENABLED',
    roleId: null,
    roleName: null,
    wmsVisibleWarehouseIds: [],
    ompVisibleWarehouseIds: [],
    visibleCustomerIds: [],
    superiorEmployeeId: null,
    superiorAccount: null,
    superiorName: null,
    boundCustomerCount: 0,
    directSubordinateCount: 0,
    fallbackAdministrator: false,
  }
}

interface Call {
  url: string
  method: string
  body: Record<string, unknown> | null
}
const calls: Call[] = []

function stubFetch() {
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    const method = init?.method ?? 'GET'
    const body = init?.body ? (JSON.parse(String(init.body)) as Record<string, unknown>) : null
    calls.push({ url, method, body })
    const path = new URL(url).pathname
    if (path === '/api/omp/customers' && method === 'GET') {
      if (url.includes('page=')) {
        return jsonResponse(
          ok({ items: [customerDto(11, '5PAE001')], total: 1, page: 0, size: 20 }),
        )
      }
      return jsonResponse(ok([customerDto(11, '5PAE001')]))
    }
    if (path === '/api/omp/customers' && method === 'POST') {
      return jsonResponse(ok(customerDto(12, '5PAE009')))
    }
    if (path === '/api/omp/products') {
      return jsonResponse(
        ok([
          {
            id: 3,
            customerId: 11,
            sku: 'DEV-SKU-DEFECT',
            barcode: null,
            name: '次品演示产品',
            status: 'APPROVED',
            kind: 'NORMAL',
            retired: false,
            newPending: false,
          },
        ]),
      )
    }
    if (path === '/api/omp/inventory/boxes') {
      return jsonResponse(
        ok([
          {
            id: 5,
            customerId: 11,
            warehouseId: 21,
            productId: 3,
            locationId: 101,
            batchNo: '2026-12-10',
            boxBarcode: 'BOX-REAL-01',
            qtyBoxes: 2,
            qtyPerBox: 6,
            status: 'IN_STOCK',
          },
        ]),
      )
    }
    if (path === '/api/omp/inventory/returns') {
      return jsonResponse(
        ok([
          {
            id: 6,
            customerId: 11,
            warehouseId: 21,
            productId: 3,
            locationId: 102,
            batchNo: '2026-12-10',
            expiryDate: null,
            quality: 'DEFECTIVE',
            qtyTotal: 3,
            qtyAvailable: 3,
            qtyLocked: 0,
          },
        ]),
      )
    }
    if (path === '/api/omp/roles' && method === 'GET') {
      return jsonResponse(ok([{ id: 9, name: '运营角色' }]))
    }
    if (path === '/api/omp/employees/candidates') {
      return jsonResponse(ok([employeeDto(1, 'admin', '平台管理员')]))
    }
    if (path === '/api/omp/employees' && method === 'GET') {
      return jsonResponse(
        ok({ items: [employeeDto(1, 'admin', '平台管理员')], total: 1, page: 0, size: 20 }),
      )
    }
    if (path === '/api/omp/employees' && method === 'POST') {
      return jsonResponse(ok(employeeDto(2, String(body?.account ?? ''), String(body?.name ?? ''))))
    }
    if (path === '/api/omp/employee-customer-bindings') {
      return jsonResponse(ok({ items: [], total: 0, page: 0, size: 200 }))
    }
    if (path === '/api/omp/customers/12/responsible-employee') {
      return jsonResponse(
        ok({
          customerId: 12,
          customerCode: '5PAE009',
          employeeId: body?.employeeId ?? null,
          employeeAccount: 'admin',
          employeeName: '平台管理员',
          warnings: [],
        }),
      )
    }
    if (path === '/api/omp/warehouses') {
      return jsonResponse(
        ok([
          {
            id: 21,
            code: 'MUSEZIYING',
            name: 'MUSETEST自营仓',
            country: 'US',
            currency: 'USD',
            timezone: 'America/Los_Angeles',
            enabled: true,
          },
        ]),
      )
    }
    if (path === '/api/omp/employees/responsibility-fallback') {
      return jsonResponse(ok({ employeeId: 1, account: 'admin', name: '平台管理员' }))
    }
    if (path === '/api/omp/responsibility-vacuum-todos') {
      return jsonResponse(ok([]))
    }
    return jsonResponse(ok([]))
  })
  vi.stubGlobal('fetch', fetchMock)
}

function seedOmpSession() {
  seedSession({
    profile: {
      account: 'admin',
      displayName: '平台管理员',
      email: 'admin@example.com',
      phone: '13000000000',
      roleName: '超级管理员',
      accountType: 'employee',
    },
    warehouses: [
      {
        code: 'MUSEZIYING',
        name: 'MUSETEST自营仓',
        timeZone: 'America/Los_Angeles',
        currency: 'USD',
      },
    ],
    customers: [{ code: '5PAE001', name: 'MUSETEST客户' }],
  })
}

beforeEach(() => {
  calls.length = 0
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '7',
    context: { warehouseId: 21 },
  })
  seedOmpSession()
  stubFetch()
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMP A19/A20 real（契约 OMP v1.0.35）', () => {
  it('箱库存查询三参下发并呈现箱行', async () => {
    const wrapper = await mountPage(InventoryGlobalView, { tab: 'boxes' })
    await settle()
    await chooseSelectOption('omp-inventory-boxes-product-select', 'DEV-SKU-DEFECT（次品演示产品）')
    byTestId('omp-inventory-boxes-query').click()
    await settle()
    const call = calls.find((c) => c.url.includes('/api/omp/inventory/boxes'))
    expect(call?.url).toContain('customerId=11')
    expect(call?.url).toContain('warehouseId=21')
    expect(call?.url).toContain('productId=3')
    expect(wrapper.find('[data-testid="omp-inventory-boxes-table"]').text()).toContain(
      'BOX-REAL-01',
    )
  })

  it('退货库存查询三参下发并呈现次品行', async () => {
    const wrapper = await mountPage(InventoryGlobalView, { tab: 'returns' })
    await settle()
    await chooseSelectOption(
      'omp-inventory-returns-product-select',
      'DEV-SKU-DEFECT（次品演示产品）',
    )
    byTestId('omp-inventory-returns-query').click()
    await settle()
    const call = calls.find((c) => c.url.includes('/api/omp/inventory/returns'))
    expect(call?.url).toContain('customerId=11')
    expect(call?.url).toContain('productId=3')
    const table = wrapper.find('[data-testid="omp-inventory-returns-table"]').text()
    expect(table).toContain('DEV-SKU-DEFECT')
    expect(table).toContain('3')
  })

  it('新建员工当场选角色随创建载荷下发', async () => {
    await mountPage(EmployeesView)
    await settle()
    byTestId('omp-employees-real-create').click()
    await settle()
    expect(calls.some((c) => new URL(c.url).pathname === '/api/omp/roles')).toBe(true)
    await setInputValue('omp-employees-real-create-account-input', 'new02')
    await setInputValue('omp-employees-real-create-name-input', '新人二')
    await setInputValue('omp-employees-real-create-password-input', 'secret-2')
    await chooseSelectOption('omp-employees-real-create-role-select', '运营角色')
    byTestId('omp-employees-real-create-dialog-confirm').click()
    await settle()
    const post = calls.find(
      (c) => c.method === 'POST' && new URL(c.url).pathname === '/api/omp/employees',
    )
    expect(post?.body).toMatchObject({ account: 'new02', roleId: 9 })
  })

  it('新建客户当场选负责员工：真建后同流程绑定', async () => {
    await mountPage(CustomerView)
    await settle()
    byTestId('omp-customer-create').click()
    await settle()
    await setInputValue('omp-customer-name-input', '新客户')
    await setInputValue('omp-customer-admin-account-input', 'newcust')
    await setInputValue('omp-customer-admin-password-input', 'secret-3')
    await chooseSelectOption('omp-customer-responsible-select', '平台管理员（admin）')
    byTestId('omp-customer-dialog-confirm').click()
    await settle()
    const createPost = calls.find(
      (c) => c.method === 'POST' && new URL(c.url).pathname === '/api/omp/customers',
    )
    expect(createPost?.body).toMatchObject({ name: '新客户', adminAccount: 'newcust' })
    const bindPost = calls.find((c) => c.url.includes('/api/omp/customers/12/responsible-employee'))
    expect(bindPost?.body).toEqual({ employeeId: 1 })
  })
})
