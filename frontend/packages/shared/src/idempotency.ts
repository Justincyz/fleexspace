/**
 * 客户端幂等键（backend §122，契约 OMS v1.0.36）：充值提交经
 * Idempotency-Key 头携带，同客户同键同载荷重复提交回原单、同键异
 * 载荷 409。前端职责是「一次提交意图一个键」：双击/失败重试复用
 * 同键（服务端只落一单），改了载荷换键（避免同键异载荷 409），
 * 成功落单后清意图（同载荷再充是新一笔，必须换键）。
 */

let fallbackSeq = 0

/** 生成幂等键（≤128 字符，同后端上限）；优先 crypto.randomUUID。 */
export function createIdempotencyKey(): string {
  const cryptoObj = globalThis.crypto
  if (cryptoObj && typeof cryptoObj.randomUUID === 'function') {
    return cryptoObj.randomUUID()
  }
  fallbackSeq += 1
  return `idem-${Date.now().toString(36)}-${fallbackSeq.toString(36)}-${Math.random()
    .toString(36)
    .slice(2, 12)}`
}

export interface SubmitIntent {
  /** 同载荷（JSON 指纹一致）复用当前键；载荷变化生成新键。 */
  keyFor(payload: unknown): string
  /** 提交成功后清意图：下一次同载荷提交生成新键（新一笔）。 */
  succeed(): void
}

/**
 * 提交意图跟踪器：页面持有一个实例，提交时 keyFor(载荷) 取键、
 * 成功后 succeed()。失败不清除——重试同载荷复用同键，服务端幂等
 * 兜底不重复落单。generate 可注入以便测试钉住键序。
 */
export function createSubmitIntent(
  generate: () => string = createIdempotencyKey,
): SubmitIntent {
  let current: { fingerprint: string; key: string } | null = null
  return {
    keyFor(payload: unknown): string {
      const fingerprint = JSON.stringify(payload ?? null)
      if (current && current.fingerprint === fingerprint) return current.key
      current = { fingerprint, key: generate() }
      return current.key
    },
    succeed(): void {
      current = null
    },
  }
}
