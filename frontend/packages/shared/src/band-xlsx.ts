import { decimalPlaces, validateBandRows, type BandImportError, type BandRow } from './pricing'

/**
 * 运费模板段表 xlsx 正式解析（盘点 A16，销 frontend/README §9.4「正式 xlsx
 * 文件解析未接，现为粘贴等价文本」；规格 §7.4 原子导入）。
 *
 * 不引入第三方解析库：xlsx 即 OOXML zip 容器，沿公告附件容器校验同路手写
 * 中央目录读取 + stored/deflate 解压 + workbook/sharedStrings/sheet XML
 * 解析（首个工作表）。解析产物与粘贴文本同一 BandRow[]，校验口径不变——
 * 整文件原子：任一行不合规全文件失败、一条不落，错误定位到表内行号。
 *
 * 支持两种表式（首个非空行判别）：
 * ① 矩阵式（领星 Excel / 后端 BandImport priceByZone 同形）：首行表头，
 *    首列结束重量、其余列分区代码，单元格为该分区该段价格；空价单元格
 *    表示该分区此段无价、不生成段行，整行无价报错。
 * ② 长表式：表头含分区/结束重量/价格（任意列序）逐行三列；无表头时
 *    三列（分区,结束重量,价格）与粘贴文本同口径。
 * 结束重量可带单位后缀 oz/lb/g/kg（无后缀按模板单位）；原始值超 3 位
 * 小数整文件失败（TC-WP08-010），归一化到模板单位后 3 位定标，撞界报
 * 「重量段不连续」（TC-WP08-011）——与后端 BandImportService 同口径。
 */

export const BAND_XLSX_MAX_BYTES = 10 * 1024 * 1024

export interface BandXlsxParseResult {
  rows: BandRow[]
  errors: BandImportError[]
  sheetName: string | null
}

const MAX_ENTRIES = 1024
const MAX_ENTRY_BYTES = 32 * 1024 * 1024
const MAX_TOTAL_BYTES = 64 * 1024 * 1024
const KG_PER_LB = 0.45359237

interface ZipEntry {
  name: string
  method: number
  compressedSize: number
  uncompressedSize: number
  localOffset: number
}

function fail(message: string): BandXlsxParseResult {
  return { rows: [], errors: [{ row: 1, message }], sheetName: null }
}

function readZipDirectory(bytes: Uint8Array): ZipEntry[] | string {
  if (bytes.length < 22) return '文件不是 xlsx（压缩容器不可读）'
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  const u16 = (o: number) => view.getUint16(o, true)
  const u32 = (o: number) => view.getUint32(o, true)
  let eocd = -1
  const min = Math.max(0, bytes.length - 22 - 0xffff)
  for (let offset = bytes.length - 22; offset >= min; offset -= 1) {
    if (u32(offset) === 0x06054b50 && offset + 22 + u16(offset + 20) === bytes.length) {
      eocd = offset
      break
    }
  }
  if (eocd < 0) return '文件不是 xlsx（压缩容器不可读）'
  const count = u16(eocd + 10)
  if (count > MAX_ENTRIES) return `xlsx 条目过多（${count}），拒绝解析`
  const decoder = new TextDecoder()
  const entries: ZipEntry[] = []
  let total = 0
  let position = u32(eocd + 16)
  for (let i = 0; i < count; i += 1) {
    if (position + 46 > bytes.length || u32(position) !== 0x02014b50)
      return 'xlsx 压缩容器损坏或不可读'
    const flags = u16(position + 8)
    if ((flags & 0x0001) !== 0) return 'xlsx 已加密，无法解析，请另存为未加密文件后重导'
    const compressedSize = u32(position + 20)
    const uncompressedSize = u32(position + 24)
    if (compressedSize === 0xffffffff || uncompressedSize === 0xffffffff)
      return 'xlsx 为 ZIP64 容器，暂不支持，请另存后重导'
    if (uncompressedSize > MAX_ENTRY_BYTES) return 'xlsx 内含超大条目，拒绝解析'
    total += uncompressedSize
    if (total > MAX_TOTAL_BYTES) return 'xlsx 解压总量超限，拒绝解析'
    const nameLength = u16(position + 28)
    const extraLength = u16(position + 30)
    const commentLength = u16(position + 32)
    if (position + 46 + nameLength > bytes.length) return 'xlsx 压缩容器损坏或不可读'
    entries.push({
      name: decoder.decode(bytes.slice(position + 46, position + 46 + nameLength)),
      method: u16(position + 10),
      compressedSize,
      uncompressedSize,
      localOffset: u32(position + 42),
    })
    position += 46 + nameLength + extraLength + commentLength
  }
  return entries
}

async function extractEntry(bytes: Uint8Array, entry: ZipEntry): Promise<Uint8Array | string> {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  const offset = entry.localOffset
  if (offset + 30 > bytes.length || view.getUint32(offset, true) !== 0x04034b50)
    return 'xlsx 压缩容器损坏或不可读'
  const nameLength = view.getUint16(offset + 26, true)
  const extraLength = view.getUint16(offset + 28, true)
  const start = offset + 30 + nameLength + extraLength
  const compressed = bytes.slice(start, start + entry.compressedSize)
  if (compressed.length !== entry.compressedSize) return 'xlsx 压缩容器损坏或不可读'
  if (entry.method === 0) return compressed
  if (entry.method !== 8) return `xlsx 压缩方式不支持（method ${entry.method}）`
  if (typeof DecompressionStream === 'undefined') return '当前环境不支持 xlsx 解压'
  try {
    const stream = new Blob([compressed as BlobPart])
      .stream()
      .pipeThrough(new DecompressionStream('deflate-raw'))
    const out = new Uint8Array(await new Response(stream).arrayBuffer())
    if (out.length !== entry.uncompressedSize) return 'xlsx 压缩容器损坏或不可读'
    return out
  } catch {
    return 'xlsx 压缩容器损坏或不可读'
  }
}

function decodeXmlEntities(text: string): string {
  // 深挖二十八轮：越界码点（&#x110000;）此前抛 RangeError 英文原文；
  // 非法实体原样保留，交上层校验明示。
  const codePoint = (n: number, raw: string) =>
    Number.isInteger(n) && n >= 0 && n <= 0x10ffff ? String.fromCodePoint(n) : raw
  return text
    .replace(/&#x([0-9a-fA-F]+);/g, (raw, hex: string) => codePoint(parseInt(hex, 16), raw))
    .replace(/&#(\d+);/g, (raw, dec: string) => codePoint(Number(dec), raw))
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&apos;/g, "'")
    .replace(/&amp;/g, '&')
}

function attr(tag: string, name: string): string | null {
  const match = new RegExp(`\\b${name.replace(':', '\\:')}="([^"]*)"`).exec(tag)
  return match ? decodeXmlEntities(match[1]) : null
}

function textOf(xml: string): string {
  const parts: string[] = []
  const re = /<t(?:\s[^>]*)?>([\s\S]*?)<\/t>/g
  let match: RegExpExecArray | null
  while ((match = re.exec(xml)) !== null) parts.push(decodeXmlEntities(match[1]))
  return parts.join('')
}

type CellValue = string | number | null

interface SheetRow {
  rowNo: number
  cells: CellValue[]
}

function columnIndex(ref: string): number | null {
  const match = /^([A-Z]+)\d+$/.exec(ref)
  if (!match) return null
  let index = 0
  for (const ch of match[1]) index = index * 26 + (ch.charCodeAt(0) - 64)
  return index - 1
}

// 深挖二十八轮：列引用上限（Excel XFD=16384 列）——r="ZZZZZZ1" 此前
// 列号约 3.2 亿，填 null 循环挂死标签页；超限整文件明示拒绝。
const MAX_SHEET_COLUMN = 16383
const MAX_SHEET_ROWS = 100000

function parseSheet(xml: string, sharedStrings: string[]): SheetRow[] | null {
  const rows: SheetRow[] = []
  const rowRe = /<row\b([^>]*)>([\s\S]*?)<\/row>|<row\b([^>]*)\/>/g
  let rowMatch: RegExpExecArray | null
  let fallbackRowNo = 0
  while ((rowMatch = rowRe.exec(xml)) !== null) {
    if (rows.length >= MAX_SHEET_ROWS) return null
    fallbackRowNo += 1
    const rowAttrs = rowMatch[1] ?? rowMatch[3] ?? ''
    const rowNo = Number(attr(rowAttrs, 'r')) || fallbackRowNo
    const body = rowMatch[2] ?? ''
    const cells: CellValue[] = []
    const cellRe = /<c\b([^>]*)>([\s\S]*?)<\/c>|<c\b([^>]*)\/>/g
    let cellMatch: RegExpExecArray | null
    let nextColumn = 0
    while ((cellMatch = cellRe.exec(body)) !== null) {
      const cellAttrs = cellMatch[1] ?? cellMatch[3] ?? ''
      const cellBody = cellMatch[2] ?? ''
      const ref = attr(cellAttrs, 'r')
      const column = (ref ? columnIndex(ref) : null) ?? nextColumn
      if (column > MAX_SHEET_COLUMN) return null
      nextColumn = column + 1
      const type = attr(cellAttrs, 't')
      let value: CellValue = null
      if (type === 'inlineStr') {
        value = textOf(cellBody)
      } else {
        const vMatch = /<v>([\s\S]*?)<\/v>/.exec(cellBody)
        const raw = vMatch ? decodeXmlEntities(vMatch[1]) : null
        if (raw !== null && raw !== '') {
          if (type === 's') value = sharedStrings[Number(raw)] ?? null
          else if (type === 'str' || type === 'e') value = raw
          else if (type === 'b') value = raw === '1' ? 'TRUE' : 'FALSE'
          else {
            const num = Number(raw)
            value = Number.isNaN(num) ? raw : num
          }
        }
      }
      while (cells.length <= column) cells.push(null)
      cells[column] = value
    }
    rows.push({ rowNo, cells })
  }
  return rows
}

const WEIGHT_HEADER = /结束重量|截止重量|重量段|重量|weight/i
const ZONE_HEADER = /分区|zone/i
const PRICE_HEADER = /价格|运费|price/i

function cellText(value: CellValue): string {
  if (value === null) return ''
  return String(value).trim()
}

function isBlankRow(row: SheetRow): boolean {
  return row.cells.every((c) => cellText(c) === '')
}

type RowUnit = 'oz' | 'lb' | 'g' | 'kg'

function parseWeight(
  value: CellValue,
  targetUnit: 'kg' | 'lb',
): { endWeight: number } | { error: string } {
  const text = cellText(value).replace(/,/g, '')
  const match = /^([+-]?\d+(?:\.\d+)?)\s*(oz|lb|g|kg|盎司|磅|克|千克)?$/i.exec(text)
  if (!match) return { error: `结束重量不是数字：${cellText(value) || '（空）'}` }
  const raw = Number(match[1])
  const unitText = (match[2] ?? targetUnit).toLowerCase()
  const unit: RowUnit =
    unitText === '盎司'
      ? 'oz'
      : unitText === '磅'
        ? 'lb'
        : unitText === '克'
          ? 'g'
          : unitText === '千克'
            ? 'kg'
            : (unitText as RowUnit)
  if (raw <= 0) return { error: '结束重量必须为正数' }
  if (decimalPlaces(raw) > 3)
    return {
      error: `结束重量 ${match[1]}${unit} 超过 3 位小数，整文件导入失败（请按导入模板的 3 位口径修正，如 0.0625 → 0.063）`,
    }
  const inLb =
    unit === 'oz'
      ? raw / 16
      : unit === 'lb'
        ? raw
        : unit === 'g'
          ? raw / 1000 / KG_PER_LB
          : raw / KG_PER_LB
  const converted = targetUnit === 'lb' ? inLb : inLb * KG_PER_LB
  // 归一化后 3 位定标（HALF_UP，与后端 BandImportService 同口径）
  const endWeight = Math.round((converted + Number.EPSILON) * 1000) / 1000
  return { endWeight }
}

function parsePrice(value: CellValue): number | null {
  const text = cellText(value).replace(/[,¥$€]/g, '')
  if (text === '') return null
  const num = Number(text)
  return Number.isNaN(num) ? Number.NaN : num
}

/** 解析段表 xlsx 字节 → BandRow[] + 原子校验错误（定位表内行号）。 */
export async function parseBandXlsx(
  bytes: Uint8Array,
  targetUnit: 'kg' | 'lb',
): Promise<BandXlsxParseResult> {
  if (bytes.length === 0) return fail('xlsx 文件为空')
  if (bytes.length > BAND_XLSX_MAX_BYTES) return fail('xlsx 文件超过上限 10MB')
  const directory = readZipDirectory(bytes)
  if (typeof directory === 'string') return fail(directory)
  const byName = new Map(directory.map((e) => [e.name, e]))
  if (!byName.has('[Content_Types].xml') || !byName.has('xl/workbook.xml'))
    return fail('文件内容与扩展名不一致（非 Office Open XML 容器）: xlsx')

  const readText = async (name: string): Promise<string | null> => {
    const entry = byName.get(name)
    if (!entry) return null
    const data = await extractEntry(bytes, entry)
    if (typeof data === 'string') throw new Error(data)
    return new TextDecoder().decode(data)
  }

  try {
    const workbookXml = (await readText('xl/workbook.xml')) ?? ''
    const sheetTag = /<sheet\b[^>]*>/.exec(workbookXml)?.[0] ?? ''
    const sheetName = attr(sheetTag, 'name')
    const relId = attr(sheetTag, 'r:id')
    let sheetPath = 'xl/worksheets/sheet1.xml'
    const relsXml = await readText('xl/_rels/workbook.xml.rels')
    if (relsXml && relId) {
      const relRe = /<Relationship\b[^>]*>/g
      let relMatch: RegExpExecArray | null
      while ((relMatch = relRe.exec(relsXml)) !== null) {
        if (attr(relMatch[0], 'Id') === relId) {
          const target = attr(relMatch[0], 'Target') ?? ''
          sheetPath = target.startsWith('/') ? target.slice(1) : `xl/${target.replace(/^\.\//, '')}`
          break
        }
      }
    }
    const sheetXmlText = await readText(sheetPath)
    if (sheetXmlText === null) return fail('xlsx 无可读工作表')

    const sharedXml = await readText('xl/sharedStrings.xml')
    const sharedStrings: string[] = []
    if (sharedXml) {
      const siRe = /<si>([\s\S]*?)<\/si>/g
      let siMatch: RegExpExecArray | null
      while ((siMatch = siRe.exec(sharedXml)) !== null) sharedStrings.push(textOf(siMatch[1]))
    }

    const parsedSheet = parseSheet(sheetXmlText, sharedStrings)
    if (parsedSheet === null) return fail('xlsx 工作表行列超出上限（列 ≤ XFD、行 ≤ 100000），拒绝导入')
    const sheetRows = parsedSheet.filter((r) => !isBlankRow(r))
    if (!sheetRows.length)
      return { rows: [], errors: [{ row: 1, message: '段表为空：工作表无数据行' }], sheetName }

    const rows: BandRow[] = []
    const sourceRowNos: number[] = []
    const errors: BandImportError[] = []
    const pushRow = (rowNo: number, zone: string, weightCell: CellValue, priceCell: CellValue) => {
      const weight = parseWeight(weightCell, targetUnit)
      if ('error' in weight) {
        errors.push({ row: rowNo, message: weight.error })
        return
      }
      const price = parsePrice(priceCell)
      if (price === null || Number.isNaN(price)) {
        errors.push({
          row: rowNo,
          message: `分区 ${zone} 价格不是数字：${cellText(priceCell) || '（空）'}`,
        })
        return
      }
      rows.push({ zone, endWeight: weight.endWeight, price })
      sourceRowNos.push(rowNo)
    }

    const first = sheetRows[0]
    const headerTexts = first.cells.map(cellText)
    const zoneCol = headerTexts.findIndex((t) => ZONE_HEADER.test(t))
    const weightCol = headerTexts.findIndex((t) => WEIGHT_HEADER.test(t))
    const priceCol = headerTexts.findIndex((t) => PRICE_HEADER.test(t))

    if (zoneCol >= 0 && weightCol >= 0 && priceCol >= 0) {
      // 长表式（表头映射列序）
      for (const row of sheetRows.slice(1)) {
        const zone = cellText(row.cells[zoneCol] ?? null)
        if (!zone) {
          errors.push({ row: row.rowNo, message: '分区为空' })
          continue
        }
        pushRow(row.rowNo, zone, row.cells[weightCol] ?? null, row.cells[priceCol] ?? null)
      }
    } else if (
      first.cells.length >= 2 &&
      (headerTexts[0] === '' || WEIGHT_HEADER.test(headerTexts[0])) &&
      headerTexts.slice(1).some((t) => t !== '') &&
      headerTexts.slice(1).every((t) => t === '' || Number.isNaN(Number(t)))
    ) {
      // 矩阵式：首列结束重量，其余列分区代码
      const zones = headerTexts.slice(1)
      const seenZones = new Set<string>()
      zones.forEach((zone, i) => {
        if (!zone) errors.push({ row: first.rowNo, message: `第 ${i + 2} 列分区代码为空` })
        else if (seenZones.has(zone))
          errors.push({ row: first.rowNo, message: `分区列重复：${zone}` })
        else seenZones.add(zone)
      })
      if (!errors.length) {
        for (const row of sheetRows.slice(1)) {
          let priced = 0
          zones.forEach((zone, i) => {
            const priceCell = row.cells[i + 1] ?? null
            if (cellText(priceCell) === '') return // 空价 = 该分区此段无价
            priced += 1
            pushRow(row.rowNo, zone, row.cells[0] ?? null, priceCell)
          })
          if (!priced) errors.push({ row: row.rowNo, message: '无分区价格' })
        }
      }
    } else if (
      first.cells.length === 3 &&
      cellText(first.cells[0]) !== '' &&
      Number.isNaN(Number(cellText(first.cells[0])))
    ) {
      // 无表头长表三列（分区,结束重量,价格），与粘贴文本同口径
      for (const row of sheetRows) {
        if (row.cells.length !== 3) {
          errors.push({
            row: row.rowNo,
            message: `列数应为 3（分区,结束重量,价格），实际 ${row.cells.length}`,
          })
          continue
        }
        const zone = cellText(row.cells[0])
        if (!zone) {
          errors.push({ row: row.rowNo, message: '分区为空' })
          continue
        }
        pushRow(row.rowNo, zone, row.cells[1], row.cells[2])
      }
    } else {
      errors.push({
        row: first.rowNo,
        message:
          '无法识别段表格式：首行须为矩阵式表头（结束重量 + 分区列）或长表式表头（分区/结束重量/价格），无表头时每行三列（分区,结束重量,价格）',
      })
    }

    if (!errors.length && !rows.length)
      errors.push({ row: first.rowNo, message: '段表为空：无有效段行' })
    if (!errors.length) {
      // 原子校验口径不变（validateBandRows），错误行号回映射到表内行
      for (const error of validateBandRows(rows)) {
        errors.push({ row: sourceRowNos[error.row - 1] ?? error.row, message: error.message })
      }
    }
    return { rows, errors, sheetName }
  } catch (error) {
    return fail(error instanceof Error ? error.message : 'xlsx 解析失败')
  }
}
