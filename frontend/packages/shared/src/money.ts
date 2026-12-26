/**
 * 金额工具 —— 规格 §2.3 金额精度口径（D0008 三值恒等，P0012 并入）：
 * 费用行金额按 4 位小数舍入定格，展示值 = 结算值 = 账户扣款值三者恒等，
 * 不存在「展示舍入、扣款未舍入」的双轨差额；内部计算/存储保留 ≥ 6 位小数。
 * 实现：一切金额先解析为「微单位」（1e-6）整数（bigint）再运算，杜绝浮点误差；
 * 展示格式化在微单位上做四舍五入（half-up，取绝对值后进位、符号另行处理）。
 */

export type MoneyInput = string | number

const MICRO_PER_UNIT = 1_000_000n

function parseDecimalToMicro(raw: string): bigint {
  const text = raw.trim()
  const match = /^([+-]?)(\d*)(?:\.(\d*))?(?:[eE]([+-]?\d+))?$/.exec(text)
  if (!match || (match[2] === '' && (match[3] ?? '') === '')) {
    throw new Error(`无法解析金额: ${raw}`)
  }
  const sign = match[1] === '-' ? -1n : 1n
  const intPart = match[2] ?? ''
  const fracPart = match[3] ?? ''
  // 深挖二十八轮：指数/总位数设界——1e100000 此前生成十万位 bigint，
  // 更大量级可挂死标签页；金额面（调整/核销/充值）均可达此解析。
  const expNum = match[4] ? Number(match[4]) : 0
  if (!Number.isFinite(expNum) || Math.abs(expNum) > 30 || intPart.length + fracPart.length > 40) {
    throw new Error(`无法解析金额: ${raw}`)
  }
  const exp = BigInt(expNum)

  // digits 为去掉小数点后的全部数字串，小数位数 = fracPart.length - exp
  const digits = (intPart + fracPart).replace(/^0+(?=\d)/, '')
  const scale = BigInt(fracPart.length) - exp // value = digits × 10^(-scale)
  // micro = value × 1e6 = digits × 10^(6 - scale)
  const shift = 6n - scale
  const digitsBig = BigInt(digits || '0')
  let micro: bigint
  if (shift >= 0n) {
    micro = digitsBig * 10n ** shift
  } else {
    const divisor = 10n ** -shift
    const quotient = digitsBig / divisor
    const remainder = digitsBig % divisor
    // 超出 6 位精度的部分四舍五入（half-up，按绝对值）
    micro = remainder * 2n >= divisor ? quotient + 1n : quotient
  }
  return sign * micro
}

/** 把金额输入解析为微单位整数（1 = 0.000001）。超出 6 位小数按 half-up 舍入。 */
export function moneyToMicro(value: MoneyInput): bigint {
  if (typeof value === 'number') {
    if (!Number.isFinite(value)) throw new Error(`无法解析金额: ${value}`)
    return parseDecimalToMicro(String(value))
  }
  return parseDecimalToMicro(value)
}

/** 微单位整数 → 6 位小数的规范字符串（内部口径，不带千分位）。 */
export function microToString(micro: bigint): string {
  const negative = micro < 0n
  const abs = negative ? -micro : micro
  const intPart = abs / MICRO_PER_UNIT
  const fracPart = (abs % MICRO_PER_UNIT).toString().padStart(6, '0')
  return `${negative ? '-' : ''}${intPart.toString()}.${fracPart}`
}

/** 多金额精确求和，返回微单位整数。 */
export function addMoney(...values: MoneyInput[]): bigint {
  return values.reduce<bigint>((acc, v) => acc + moneyToMicro(v), 0n)
}

/** 多金额精确求和，返回 6 位小数规范字符串。 */
export function sumMoney(values: MoneyInput[]): string {
  return microToString(addMoney(...values))
}

export interface FormatMoneyOptions {
  /** 展示小数位，默认 4（规格 §2.3） */
  decimals?: number
  /** 是否带千分位，默认 true */
  thousands?: boolean
}

/**
 * 展示格式化：默认 4 位小数、带千分位。
 * 舍入在微单位整数上完成（half-up）；舍入后为 0 时不显示负号（避免出现 "-0.0000"）。
 */
export function formatMoney(value: MoneyInput, options: FormatMoneyOptions = {}): string {
  const decimals = options.decimals ?? 4
  const thousands = options.thousands ?? true
  if (decimals < 0 || decimals > 6) throw new Error(`展示小数位须在 0–6 之间: ${decimals}`)
  const micro = moneyToMicro(value)
  const negative = micro < 0n
  const abs = negative ? -micro : micro

  // 把微单位换算到目标小数位并 half-up 舍入
  const dropDigits = 6 - decimals
  const divisor = 10n ** BigInt(dropDigits)
  let scaled = abs / divisor
  const remainder = abs % divisor
  if (remainder * 2n >= divisor) scaled += 1n

  const unit = 10n ** BigInt(decimals)
  const intPart = scaled / unit
  const fracPart = scaled % unit
  let intText = intPart.toString()
  if (thousands) intText = intText.replace(/\B(?=(\d{3})+(?!\d))/g, ',')
  const sign = negative && scaled !== 0n ? '-' : ''
  if (decimals === 0) return `${sign}${intText}`
  return `${sign}${intText}.${fracPart.toString().padStart(decimals, '0')}`
}
