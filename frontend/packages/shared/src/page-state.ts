/**
 * 五态深挖收口（2026-12-18 深挖一轮·前端，frontend/README §89）：
 * 82 页逐页核五态（正常/空/加载/报错/无权限）后，全局缺口两处在此收口——
 * ① 加载态：此前全仓无 v-loading，real 模式请求在途时页面与空数据无区别；
 *    以请求在途计数驱动三端 Shell 加载条，api 客户端统一 begin/end。
 * ② 无权限态：此前仅首页区分 403，其余页面把无权限与普通报错混呈现；
 *    pageErrorText 对 403 明示「无权限」并保留后端原文，网络错误明示连接问题。
 * 空态由 Element Plus zh-cn locale 默认「暂无数据」覆盖（107 张 el-table
 * 机械盘点，见 §89）；报错态各页已有错误区/ElMessage 原文呈现。
 */

let pending = 0
const listeners = new Set<(count: number) => void>()

function notify(): void {
  for (const listener of listeners) listener(pending)
}

export function beginPageRequest(): void {
  pending += 1
  notify()
}

export function endPageRequest(): void {
  if (pending === 0) return
  pending -= 1
  notify()
}

export function pageRequestPending(): number {
  return pending
}

export function subscribePageRequests(listener: (count: number) => void): () => void {
  listeners.add(listener)
  return () => listeners.delete(listener)
}

/** 页面报错文案收口：无权限/网络明示类别，后端原文始终保留不吞。 */
interface ApiErrorShape {
  code?: unknown
  status?: unknown
  message: string
}
function apiShape(error: unknown): ApiErrorShape | null {
  if (error instanceof Error && ('code' in error || 'status' in error)) {
    return error as ApiErrorShape
  }
  // 深挖九轮：mock/服务层结果对象 {ok:false, code, message} 同样收口——
  // 此前只认 Error 实例，各页手写 `[code] message` 绕过收口，
  // FORBIDDEN 结果对象不明示「无权限」与 real 抛错面不一致。
  if (
    error !== null &&
    typeof error === 'object' &&
    typeof (error as ApiErrorShape).message === 'string' &&
    ('code' in error || 'status' in error)
  ) {
    return error as ApiErrorShape
  }
  return null
}

export function pageErrorText(error: unknown): string {
  const shape = apiShape(error)
  // 深挖二轮（§92）：保留 `[code]` 错误码前缀（各页原手写口径），迁移收口不丢码；
  // 已带同码前缀不重复加。
  const coded =
    shape &&
    typeof shape.code === 'string' &&
    shape.code &&
    !shape.message.startsWith(`[${shape.code}]`)
      ? `[${shape.code}] ${shape.message}`
      : shape
        ? shape.message
        : null
  // 与 api.ts isForbiddenError 同口径（403 或 FORBIDDEN 码）；鸭子判定避免与 api 循环导入
  if (shape && coded && (shape.status === 403 || shape.code === 'FORBIDDEN')) {
    return coded.includes('无权限') ? coded : `无权限：${coded}`
  }
  if (shape && coded && shape.code === 'NETWORK_ERROR') {
    return coded.includes('网络') ? coded : `网络连接失败：${coded}`
  }
  if (coded) return coded
  if (error instanceof Error) return error.message
  // 纯 {message} 结果对象原样呈现，不落 [object Object]
  if (
    error !== null &&
    typeof error === 'object' &&
    typeof (error as ApiErrorShape).message === 'string'
  ) {
    return (error as ApiErrorShape).message
  }
  return String(error)
}
