/**
 * 币种/时区选项全量常量（深挖三十二轮，销 §121「币种/时区选项全量」
 * 登记）：此前各页写死 2–4 项（仓库币种只有 USD/EUR/CNY、时区只有
 * 4 个，GBP 仓/波兰仓/加拿大仓/澳洲仓无从选），现统一走本表。
 * 覆盖口径：飞思博运营国家（美/加/德/法/西/英/波/澳）+ 客户侧常用
 * 币种与 IANA 时区；后端币种为三位代码自由面、时区为 IANA 字符串，
 * 本表是呈现选项不构成校验白名单——现值不在表内（历史仓/外部回读）
 * 经 *OptionsWith 补入首位，绝不静默改值或呈现为空。
 */
export interface SelectOption {
  value: string
  label: string
}

export const CURRENCY_OPTIONS: readonly SelectOption[] = [
  { value: 'USD', label: 'USD 美元' },
  { value: 'EUR', label: 'EUR 欧元' },
  { value: 'GBP', label: 'GBP 英镑' },
  { value: 'PLN', label: 'PLN 波兰兹罗提' },
  { value: 'CAD', label: 'CAD 加元' },
  { value: 'AUD', label: 'AUD 澳元' },
  { value: 'CNY', label: 'CNY 人民币' },
  { value: 'HKD', label: 'HKD 港币' },
  { value: 'JPY', label: 'JPY 日元' },
  { value: 'KRW', label: 'KRW 韩元' },
  { value: 'TWD', label: 'TWD 新台币' },
  { value: 'SGD', label: 'SGD 新加坡元' },
  { value: 'NZD', label: 'NZD 新西兰元' },
  { value: 'CHF', label: 'CHF 瑞士法郎' },
  { value: 'SEK', label: 'SEK 瑞典克朗' },
  { value: 'NOK', label: 'NOK 挪威克朗' },
  { value: 'DKK', label: 'DKK 丹麦克朗' },
  { value: 'CZK', label: 'CZK 捷克克朗' },
  { value: 'HUF', label: 'HUF 匈牙利福林' },
  { value: 'RON', label: 'RON 罗马尼亚列伊' },
  { value: 'TRY', label: 'TRY 土耳其里拉' },
  { value: 'AED', label: 'AED 阿联酋迪拉姆' },
  { value: 'MXN', label: 'MXN 墨西哥比索' },
  { value: 'BRL', label: 'BRL 巴西雷亚尔' },
  { value: 'INR', label: 'INR 印度卢比' },
  { value: 'VND', label: 'VND 越南盾' },
  { value: 'THB', label: 'THB 泰铢' },
  { value: 'MYR', label: 'MYR 马来西亚林吉特' },
  { value: 'IDR', label: 'IDR 印尼盾' },
  { value: 'PHP', label: 'PHP 菲律宾比索' },
  { value: 'ZAR', label: 'ZAR 南非兰特' },
  { value: 'ILS', label: 'ILS 以色列谢克尔' },
]

export const TIME_ZONE_OPTIONS: readonly SelectOption[] = [
  'UTC',
  'Asia/Shanghai',
  'Asia/Hong_Kong',
  'Asia/Taipei',
  'Asia/Tokyo',
  'Asia/Seoul',
  'Asia/Singapore',
  'Asia/Bangkok',
  'Asia/Jakarta',
  'Asia/Ho_Chi_Minh',
  'Asia/Manila',
  'Asia/Kuala_Lumpur',
  'Asia/Kolkata',
  'Asia/Dubai',
  'Europe/London',
  'Europe/Berlin',
  'Europe/Paris',
  'Europe/Madrid',
  'Europe/Rome',
  'Europe/Amsterdam',
  'Europe/Warsaw',
  'Europe/Prague',
  'Europe/Vienna',
  'Europe/Zurich',
  'Europe/Stockholm',
  'Europe/Istanbul',
  'Europe/Moscow',
  'America/New_York',
  'America/Chicago',
  'America/Denver',
  'America/Phoenix',
  'America/Los_Angeles',
  'America/Anchorage',
  'Pacific/Honolulu',
  'America/Toronto',
  'America/Vancouver',
  'America/Mexico_City',
  'America/Sao_Paulo',
  'Australia/Sydney',
  'Australia/Melbourne',
  'Australia/Brisbane',
  'Australia/Perth',
  'Pacific/Auckland',
  'Africa/Johannesburg',
  'Africa/Cairo',
].map((value) => ({ value, label: value }))

function optionsWith(
  options: readonly SelectOption[],
  current: string | null | undefined,
): readonly SelectOption[] {
  if (!current || options.some((o) => o.value === current)) return options
  return [{ value: current, label: current }, ...options]
}

/** 币种选项 + 现值补入（现值已在表内/为空时回原表引用） */
export function currencyOptionsWith(current: string | null | undefined): readonly SelectOption[] {
  return optionsWith(CURRENCY_OPTIONS, current)
}

/** 时区选项 + 现值补入（现值已在表内/为空时回原表引用） */
export function timeZoneOptionsWith(current: string | null | undefined): readonly SelectOption[] {
  return optionsWith(TIME_ZONE_OPTIONS, current)
}
