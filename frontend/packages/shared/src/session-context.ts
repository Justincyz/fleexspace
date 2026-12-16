import type { LoginResult } from './mock'

/**
 * 会话数值 ID 上下文（盘点 A23 收口）：real 页面调契约端点所需的
 * customerId / warehouseId 只取会话装配真源——OMS 所属客户取 /me 的
 * profile.customerId，OMP 当前客户取 /me customers 清单中当前客户代码
 * 对应项的 id，当前仓取 /me warehouses 清单中当前仓代码对应项的 id。
 * 构建期 VITE_CUSTOMER_ID / VITE_WAREHOUSE_ID 静态上下文已退役：
 * 装配缺失（mock 演示装配不带数值 ID、当前选择不在清单内）一律回
 * undefined，由页面落「会话上下文缺失」错误区明示，不臆造、不回落
 * 构建期常量（防切仓/切客户后仍打旧仓旧客户）。
 */
export interface SessionContext {
  customerId?: number
  warehouseId?: number
}

export function resolveSessionContext(
  result: LoginResult | null,
  currentWarehouseCode: string,
  currentCustomerCode?: string,
): SessionContext {
  if (result === null) return { customerId: undefined, warehouseId: undefined }
  const warehouseId = result.warehouses.find((w) => w.code === currentWarehouseCode)?.id
  const customerId =
    result.profile.customerId ?? result.customers.find((c) => c.code === currentCustomerCode)?.id
  return { customerId, warehouseId }
}
