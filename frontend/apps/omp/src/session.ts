import { reactive } from 'vue'
import type { LoginResult } from '@fleex/shared'

const STORAGE_KEY = 'fleex-omp-session'

interface SessionState {
  result: LoginResult | null
  currentWarehouseCode: string
  currentCustomerCode: string
}

export const session = reactive<SessionState>({
  result: null,
  currentWarehouseCode: '',
  currentCustomerCode: '',
})

export function restoreSession(): void {
  try {
    const raw = sessionStorage.getItem(STORAGE_KEY)
    if (raw) {
      const parsed = JSON.parse(raw) as SessionState
      session.result = parsed.result
      session.currentWarehouseCode = parsed.currentWarehouseCode
      session.currentCustomerCode = parsed.currentCustomerCode
    }
  } catch {
    session.result = null
  }
}

export function saveSession(result: LoginResult): void {
  session.result = result
  session.currentWarehouseCode = result.warehouses[0]?.code ?? ''
  session.currentCustomerCode = result.customers[0]?.code ?? ''
  persist()
}

export function updateContext(): void {
  persist()
}

export function clearSession(): void {
  session.result = null
  session.currentWarehouseCode = ''
  session.currentCustomerCode = ''
  sessionStorage.removeItem(STORAGE_KEY)
}

function persist(): void {
  sessionStorage.setItem(
    STORAGE_KEY,
    JSON.stringify({
      result: session.result,
      currentWarehouseCode: session.currentWarehouseCode,
      currentCustomerCode: session.currentCustomerCode,
    }),
  )
}

export function isLoggedIn(): boolean {
  return session.result !== null
}
