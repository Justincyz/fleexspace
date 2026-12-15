import { deflateRawSync } from 'node:zlib'
import { describe, expect, it } from 'vitest'
import { buildStoredZipBytes } from '../announcements'
import { parseBandXlsx } from '../band-xlsx'

/**
 * 盘点 A16：运费模板正式 xlsx 解析（销 frontend/README §9.4）。
 * 夹具为真实 OOXML 容器字节（stored / deflate 两种压缩），解析后走同一
 * 原子校验（validateBandRows）：任一行不合规整文件失败、错误定位到表内行号。
 */

const CONTENT_TYPES =
  '<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="xml" ContentType="application/xml"/><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/></Types>'

function workbook(sheetName = '段表') {
  return `<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="${sheetName}" sheetId="1" r:id="rId1"/></sheets></workbook>`
}

const WORKBOOK_RELS =
  '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/></Relationships>'

function sheetXml(rows: string) {
  return `<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>${rows}</sheetData></worksheet>`
}

function sharedStrings(items: string[]) {
  return `<?xml version="1.0" encoding="UTF-8"?><sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="${items.length}" uniqueCount="${items.length}">${items
    .map((s) => `<si><t>${s}</t></si>`)
    .join('')}</sst>`
}

function xlsxBytes(sheet: string, strings?: string[]): Uint8Array {
  const entries = [
    { name: '[Content_Types].xml', content: CONTENT_TYPES },
    { name: 'xl/workbook.xml', content: workbook() },
    { name: 'xl/_rels/workbook.xml.rels', content: WORKBOOK_RELS },
    { name: 'xl/worksheets/sheet1.xml', content: sheet },
  ]
  if (strings) entries.push({ name: 'xl/sharedStrings.xml', content: sharedStrings(strings) })
  return buildStoredZipBytes(entries)
}

/** deflate 压缩版 zip（Excel 实际产物形态），stored 夹具之外再钉一条解压腿。 */
function deflatedXlsxBytes(sheet: string): Uint8Array {
  const encoder = new TextEncoder()
  const entries = [
    { name: '[Content_Types].xml', content: CONTENT_TYPES },
    { name: 'xl/workbook.xml', content: workbook() },
    { name: 'xl/_rels/workbook.xml.rels', content: WORKBOOK_RELS },
    { name: 'xl/worksheets/sheet1.xml', content: sheet },
  ]
  const localParts: Uint8Array[] = []
  const centralParts: Uint8Array[] = []
  let offset = 0
  for (const entry of entries) {
    const name = encoder.encode(entry.name)
    const raw = encoder.encode(entry.content)
    const compressed = new Uint8Array(deflateRawSync(raw))
    const local = new Uint8Array(30 + name.length + compressed.length)
    const lv = new DataView(local.buffer)
    lv.setUint32(0, 0x04034b50, true)
    lv.setUint16(4, 20, true)
    lv.setUint16(8, 8, true) // deflate
    lv.setUint32(18, compressed.length, true)
    lv.setUint32(22, raw.length, true)
    lv.setUint16(26, name.length, true)
    local.set(name, 30)
    local.set(compressed, 30 + name.length)
    localParts.push(local)
    const central = new Uint8Array(46 + name.length)
    const cv = new DataView(central.buffer)
    cv.setUint32(0, 0x02014b50, true)
    cv.setUint16(4, 20, true)
    cv.setUint16(6, 20, true)
    cv.setUint16(10, 8, true)
    cv.setUint32(20, compressed.length, true)
    cv.setUint32(24, raw.length, true)
    cv.setUint16(28, name.length, true)
    cv.setUint32(42, offset, true)
    central.set(name, 46)
    centralParts.push(central)
    offset += local.length
  }
  const centralSize = centralParts.reduce((n, p) => n + p.length, 0)
  const eocd = new Uint8Array(22)
  const ev = new DataView(eocd.buffer)
  ev.setUint32(0, 0x06054b50, true)
  ev.setUint16(8, entries.length, true)
  ev.setUint16(10, entries.length, true)
  ev.setUint32(12, centralSize, true)
  ev.setUint32(16, offset, true)
  const out = new Uint8Array(offset + centralSize + 22)
  let pos = 0
  for (const part of [...localParts, ...centralParts, eocd]) {
    out.set(part, pos)
    pos += part.length
  }
  return out
}

describe('运费模板 xlsx 解析（盘点 A16）', () => {
  it('矩阵式（结束重量 × 分区列，sharedStrings 表头）：逐区展开段行，空价不生成行', async () => {
    const strings = ['结束重量', 'Z2', 'Z8']
    const sheet = sheetXml(
      '<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="s"><v>2</v></c></row>' +
        '<row r="2"><c r="A2"><v>0.5</v></c><c r="B2"><v>4.1745</v></c><c r="C2"><v>6.5</v></c></row>' +
        '<row r="3"><c r="A3"><v>1</v></c><c r="B3"><v>5.9455</v></c></row>',
    )
    const { rows, errors, sheetName } = await parseBandXlsx(xlsxBytes(sheet, strings), 'lb')
    expect(errors).toEqual([])
    expect(sheetName).toBe('段表')
    expect(rows).toEqual([
      { zone: 'Z2', endWeight: 0.5, price: 4.1745 },
      { zone: 'Z8', endWeight: 0.5, price: 6.5 },
      { zone: 'Z2', endWeight: 1, price: 5.9455 },
    ])
  })

  it('长表式（分区/结束重量/价格表头任意列序，inlineStr）：按表头映射列', async () => {
    const sheet = sheetXml(
      '<row r="1"><c r="A1" t="inlineStr"><is><t>价格</t></is></c><c r="B1" t="inlineStr"><is><t>分区</t></is></c><c r="C1" t="inlineStr"><is><t>结束重量</t></is></c></row>' +
        '<row r="2"><c r="A2"><v>4.1745</v></c><c r="B2" t="inlineStr"><is><t>Z2</t></is></c><c r="C2"><v>0.5</v></c></row>' +
        '<row r="3"><c r="A3"><v>5.9455</v></c><c r="B3" t="inlineStr"><is><t>Z2</t></is></c><c r="C3"><v>1</v></c></row>',
    )
    const { rows, errors } = await parseBandXlsx(xlsxBytes(sheet), 'lb')
    expect(errors).toEqual([])
    expect(rows).toEqual([
      { zone: 'Z2', endWeight: 0.5, price: 4.1745 },
      { zone: 'Z2', endWeight: 1, price: 5.9455 },
    ])
  })

  it('无表头长表三列与粘贴文本同口径；deflate 压缩容器可读', async () => {
    const sheet = sheetXml(
      '<row r="1"><c r="A1" t="inlineStr"><is><t>Z2</t></is></c><c r="B1"><v>0.5</v></c><c r="C1"><v>4.1745</v></c></row>',
    )
    const { rows, errors } = await parseBandXlsx(deflatedXlsxBytes(sheet), 'lb')
    expect(errors).toEqual([])
    expect(rows).toEqual([{ zone: 'Z2', endWeight: 0.5, price: 4.1745 }])
  })

  it('TC-WP08-010：原始结束重量超 3 位小数整文件失败并定位表内行', async () => {
    const strings = ['结束重量', 'Z2']
    const sheet = sheetXml(
      '<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>' +
        '<row r="2"><c r="A2" t="inlineStr"><is><t>0.0625oz</t></is></c><c r="B2"><v>1.5</v></c></row>',
    )
    const { errors } = await parseBandXlsx(xlsxBytes(sheet, strings), 'lb')
    expect(errors).toHaveLength(1)
    expect(errors[0].row).toBe(2)
    expect(errors[0].message).toContain('3 位小数')
  })

  it('TC-WP08-011：oz 归一化撞界报「重量段不连续」并定位表内行', async () => {
    const strings = ['结束重量', 'Z2']
    const sheet = sheetXml(
      '<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>' +
        '<row r="2"><c r="A2" t="inlineStr"><is><t>15.999oz</t></is></c><c r="B2"><v>5</v></c></row>' +
        '<row r="3"><c r="A3" t="inlineStr"><is><t>1lb</t></is></c><c r="B3"><v>5.9455</v></c></row>',
    )
    const { errors } = await parseBandXlsx(xlsxBytes(sheet, strings), 'lb')
    expect(errors.some((e) => e.row === 3 && e.message.includes('重量段不连续'))).toBe(true)
  })

  it('非数字价格/空表/伪 xlsx 明确报错，不静默失败（TC-WP08-028）', async () => {
    const strings = ['结束重量', 'Z2']
    const badPrice = sheetXml(
      '<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>' +
        '<row r="2"><c r="A2"><v>0.5</v></c><c r="B2" t="inlineStr"><is><t>面议</t></is></c></row>',
    )
    const bad = await parseBandXlsx(xlsxBytes(badPrice, strings), 'lb')
    expect(bad.errors).toHaveLength(1)
    expect(bad.errors[0].row).toBe(2)
    expect(bad.errors[0].message).toContain('价格')

    const empty = await parseBandXlsx(xlsxBytes(sheetXml(''), strings), 'lb')
    expect(empty.errors.length).toBeGreaterThan(0)
    expect(empty.rows).toEqual([])

    const fake = await parseBandXlsx(
      buildStoredZipBytes([{ name: 'readme.txt', content: 'hello' }]),
      'lb',
    )
    expect(fake.errors[0].message).toContain('非 Office Open XML')

    const notZip = await parseBandXlsx(new TextEncoder().encode('Z2,0.5,4.1745'), 'lb')
    expect(notZip.errors.length).toBeGreaterThan(0)
  })
})
