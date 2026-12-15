import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { buildStoredZipBytes } from '@fleex/shared'
import FreightSetupView from '../views/FreightSetupView.vue'
import { mountPage } from './helpers'

/**
 * 盘点 A16 页面腿：运费模板导入弹窗选正式 xlsx 文件解析（矩阵式），
 * 原子校验口径不变——合法文件覆盖段表，任一行不合规整文件失败不落表。
 */

afterEach(() => {
  document.body.innerHTML = ''
})

async function settle() {
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await nextTick()
}

function bandXlsxFile(rows: string, name = '段表.xlsx'): File {
  const bytes = buildStoredZipBytes([
    {
      name: '[Content_Types].xml',
      content:
        '<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="xml" ContentType="application/xml"/></Types>',
    },
    {
      name: 'xl/workbook.xml',
      content:
        '<?xml version="1.0"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="段表" sheetId="1" r:id="rId1"/></sheets></workbook>',
    },
    {
      name: 'xl/_rels/workbook.xml.rels',
      content:
        '<?xml version="1.0"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>',
    },
    {
      name: 'xl/worksheets/sheet1.xml',
      content: `<?xml version="1.0"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>${rows}</sheetData></worksheet>`,
    },
  ])
  return new File([bytes as BlobPart], name, {
    type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  })
}

function bodyButton(text: string, root?: ParentNode): HTMLButtonElement {
  root ??= document.body.querySelector('.el-message-box') ?? document.body
  const btn = Array.from(root.querySelectorAll('button')).find(
    (b) => b.textContent?.trim() === text,
  )
  if (!btn) throw new Error(`未找到按钮：${text}`)
  return btn as HTMLButtonElement
}

async function openImportAndPick(file: File) {
  const wrapper = await mountPage(FreightSetupView, { tab: 'templates' })
  const openBtn = wrapper.findAll('button').find((b) => b.text() === '导入段表')
  await openBtn?.trigger('click')
  await settle()
  const input = document.body.querySelector<HTMLInputElement>(
    '[data-testid="omp-freight-setup-import-file"]',
  )
  if (!input) throw new Error('未找到 xlsx 文件选择')
  Object.defineProperty(input, 'files', { value: [file], configurable: true })
  input.dispatchEvent(new Event('change', { bubbles: true }))
  await settle()
  expect(
    document.body.querySelector('[data-testid="omp-freight-setup-import-file-name"]')?.textContent,
  ).toContain(file.name)
  bodyButton('校验并导入', document.body.querySelector('.el-dialog') ?? document.body).click()
  await settle()
  return wrapper
}

describe('OMP 运费模板 xlsx 文件导入（盘点 A16）', () => {
  it('矩阵式 xlsx 合法文件：确认覆盖后段表更新', async () => {
    const file = bandXlsxFile(
      '<row r="1"><c r="A1" t="inlineStr"><is><t>结束重量</t></is></c><c r="B1" t="inlineStr"><is><t>Z9</t></is></c></row>' +
        '<row r="2"><c r="A2"><v>0.5</v></c><c r="B2"><v>3.25</v></c></row>' +
        '<row r="3"><c r="A3"><v>1</v></c><c r="B3"><v>4.5</v></c></row>',
    )
    const wrapper = await openImportAndPick(file)
    bodyButton('确定').click()
    await settle()
    expect(document.body.textContent).toContain('已导入 2 行段表')
    expect(wrapper.text()).toContain('Z9')
  })

  it('结束重量超 3 位小数：整文件失败、错误定位行、段表未变更', async () => {
    const file = bandXlsxFile(
      '<row r="1"><c r="A1" t="inlineStr"><is><t>结束重量</t></is></c><c r="B1" t="inlineStr"><is><t>Z9</t></is></c></row>' +
        '<row r="2"><c r="A2"><v>0.0625</v></c><c r="B2"><v>3.25</v></c></row>',
    )
    const wrapper = await openImportAndPick(file)
    expect(document.body.textContent).toContain('导入失败')
    expect(document.body.textContent).toContain('第 2 行')
    expect(document.body.textContent).toContain('3 位小数')
    expect(wrapper.text()).not.toContain('Z9')
  })
})
