/**
 * 时区渲染 —— 规格 §2.3：
 * 所有时间统一存 UTC，按查看端时区渲染；
 * 日期型字段（如认领失效日）的到期判定以为准，且三端显示一致。
 * 领星实测教训：同一失效日 WMS 显示 12-30、OMS 显示 12-31（差 1 天）——
 * 本模块的 dateInTimeZone / isExpiredOnWarehouseDate 即为防线：
 * 任何「日期」语义只允许从仓库时区推出，禁止用查看端时区判定到期。
 */

interface DateParts {
  year: string
  month: string
  day: string
  hour: string
  minute: string
  second: string
}

/**
 * 时区是否可用（D-53-02 防御）：会话装配曾把仓库 timeZone 置空串，
 * Intl 对空串/非法 IANA 名抛 RangeError 使整卡渲染消失。
 * 缺失/非法一律判定为「未配置」，展示层须明示并按 UTC 兜底，
 * 不得把 UTC 时间冒充仓库本地时间（后端 /me 时区下发为正解）。
 */
export function isValidTimeZone(timeZone: string | null | undefined): boolean {
  if (!timeZone) return false
  try {
    new Intl.DateTimeFormat('en-US', { timeZone })
    return true
  } catch {
    return false
  }
}

/** 展示用时区解析：有效原样返回；缺失/非法回落 UTC 且 configured=false 供页面明示。 */
export function resolveDisplayTimeZone(timeZone: string | null | undefined): {
  timeZone: string
  configured: boolean
} {
  return isValidTimeZone(timeZone)
    ? { timeZone: timeZone as string, configured: true }
    : { timeZone: 'UTC', configured: false }
}

function partsInTimeZone(instant: Date, timeZone: string): DateParts {
  const formatter = new Intl.DateTimeFormat('en-US', {
    timeZone: resolveDisplayTimeZone(timeZone).timeZone,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hourCycle: 'h23',
  })
  const out: Record<string, string> = {}
  for (const part of formatter.formatToParts(instant)) {
    if (part.type !== 'literal') out[part.type] = part.value
  }
  return {
    year: out.year,
    month: out.month,
    day: out.day,
    hour: out.hour,
    minute: out.minute,
    second: out.second,
  }
}

function toDate(instantIso: string): Date {
  const date = new Date(instantIso)
  if (Number.isNaN(date.getTime())) throw new Error(`无法解析时间: ${instantIso}`)
  return date
}

/** UTC 时刻 → 指定时区的日期（YYYY-MM-DD）。日期语义一律走这里。 */
export function dateInTimeZone(instantIso: string, timeZone: string): string {
  const p = partsInTimeZone(toDate(instantIso), timeZone)
  return `${p.year}-${p.month}-${p.day}`
}

/** UTC 时刻 → 指定时区的日期时间（YYYY-MM-DD HH:mm:ss）。 */
export function formatDateTimeInTimeZone(instantIso: string, timeZone: string): string {
  const p = partsInTimeZone(toDate(instantIso), timeZone)
  return `${p.year}-${p.month}-${p.day} ${p.hour}:${p.minute}:${p.second}`
}

/**
 * 日期型到期判定：以仓库时区的「今天」与到期日（YYYY-MM-DD）比较。
 * 今天（仓库时区）> 到期日 才算已到期；到期日当天仍有效。
 * 与查看端时区无关——同一时刻在任何端调用结果一致。
 */
export function isExpiredOnWarehouseDate(
  expiryDate: string,
  nowIso: string,
  warehouseTimeZone: string,
): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(expiryDate)) {
    throw new Error(`到期日格式须为 YYYY-MM-DD: ${expiryDate}`)
  }
  return dateInTimeZone(nowIso, warehouseTimeZone) > expiryDate
}
