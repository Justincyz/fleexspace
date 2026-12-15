import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 63 轮 · OMP 页面腿（D0017 B1/B3/B5 + 盘点 A16，
 * frontend/README §72/§73/§74）：悬空菜单锁藏不展示 + 直达
 * 明示未开放、单位标注抽验、看板自定义勾选保存、xlsx 段表
 * 导入矩阵/长表两式 + 原子失败定位。REST 数据面归 Cucumber
 * round63-b1b5 卷，本文件只验页面呈现与交互。
 */

function storedZip(entries: Array<[string, string]>): Buffer {
  const locals: Buffer[] = [];
  const centrals: Buffer[] = [];
  let offset = 0;
  for (const [name, content] of entries) {
    const nameBuf = Buffer.from(name, 'utf8');
    const data = Buffer.from(content, 'utf8');
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt32LE(data.length, 18);
    local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(nameBuf.length, 26);
    locals.push(local, nameBuf, data);
    const central = Buffer.alloc(46);
    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(20, 4);
    central.writeUInt16LE(20, 6);
    central.writeUInt32LE(data.length, 20);
    central.writeUInt32LE(data.length, 24);
    central.writeUInt16LE(nameBuf.length, 28);
    central.writeUInt32LE(offset, 42);
    centrals.push(central, nameBuf);
    offset += 30 + nameBuf.length + data.length;
  }
  const centralSize = centrals.reduce((n, b) => n + b.length, 0);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(entries.length, 8);
  eocd.writeUInt16LE(entries.length, 10);
  eocd.writeUInt32LE(centralSize, 12);
  eocd.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, ...centrals, eocd]);
}

const CONTENT_TYPES =
  '<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="xml" ContentType="application/xml"/><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/></Types>';
const WORKBOOK =
  '<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="段表" sheetId="1" r:id="rId1"/></sheets></workbook>';
const RELS =
  '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/></Relationships>';

function xlsx(rows: string, strings?: string[]): Buffer {
  const entries: Array<[string, string]> = [
    ['[Content_Types].xml', CONTENT_TYPES],
    ['xl/workbook.xml', WORKBOOK],
    ['xl/_rels/workbook.xml.rels', RELS],
    [
      'xl/worksheets/sheet1.xml',
      `<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>${rows}</sheetData></worksheet>`,
    ],
  ];
  if (strings) {
    entries.push([
      'xl/sharedStrings.xml',
      `<?xml version="1.0" encoding="UTF-8"?><sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="${strings.length}" uniqueCount="${strings.length}">${strings.map((s) => `<si><t>${s}</t></si>`).join('')}</sst>`,
    ]);
  }
  return storedZip(entries);
}

test.describe('第 63 轮 · OMP B1/B3/B5/A16 页面腿', () => {
  test.beforeEach(async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
  });

  test('B1 打印模板菜单锁藏不展示、直达明示未开放', async ({ page }) => {
    await page.goto('/#/home');
    await expect(page.getByTestId('omp-home-scope-note')).toBeVisible();
    await expect(page.getByText('打印模板', { exact: true })).toHaveCount(0);
    await page.goto('/#/system/print-templates');
    const note = page.getByTestId('omp-placeholder-not-open');
    await expect(note).toBeVisible();
    await expect(note).toContainText('该功能尚未开放（菜单已锁藏，权限节点保留）');
  });

  test('B3 单位标注抽验（试算实重/尺寸/逐箱、段表结束重量）', async ({ page }) => {
    await page.goto('/#/tools/trial');
    await expect(page.locator('body')).toContainText(/实重（(kg|lb)）/);
    await expect(page.locator('body')).toContainText(/尺寸（(cm|in)）/);
    await expect(page.locator('body')).toContainText('逐箱重量（lb）');
    await page.goto('/#/freight/templates');
    await expect(page.getByTestId('omp-freight-setup-template-table')).toBeVisible();
    await expect(page.locator('body')).toContainText('结束重量（随模板单位）');
  });

  test('B5 看板自定义勾选人效保存后未采集呈现', async ({ page }) => {
    await page.goto('/#/home');
    const board = page.getByTestId('omp-dashboard-board');
    await expect(board).toBeVisible();
    await expect(page.getByTestId('omp-dashboard-error')).toHaveCount(0);
    await page.getByTestId('omp-dashboard-customize-open').click();
    await expect(page.getByTestId('omp-dashboard-customize-dialog')).toBeVisible();
    const draft = page.getByTestId('omp-dashboard-draft-outbound_orders_per_operator');
    await expect(draft).toBeVisible();
    await page.getByTestId('omp-dashboard-draft-visible-outbound_orders_per_operator').click();
    await page.getByTestId('omp-dashboard-customize-save').click();
    await expect(page.getByTestId('omp-dashboard-customize-dialog')).toBeHidden();
    const field = page.getByTestId('omp-dashboard-field-outbound_orders_per_operator');
    await expect(field).toBeVisible();
    await expect(field).toContainText('未采集');
  });

  test('A16 xlsx 段表导入矩阵式落表、长表式原子失败定位不落表', async ({ page }) => {
    await page.goto('/#/freight/templates');
    const table = page.getByTestId('omp-freight-setup-template-table');
    await expect(table).toBeVisible();

    // 原子失败先行：长表式超 3 位小数整文件失败、段表未变更。
    const before = await table.innerText();
    await page.getByTestId('omp-freight-setup-import').click();
    await expect(page.getByTestId('omp-freight-setup-dialog')).toBeVisible();
    const bad = xlsx(
      '<row r="1"><c r="A1" t="inlineStr"><is><t>分区</t></is></c><c r="B1" t="inlineStr"><is><t>结束重量</t></is></c><c r="C1" t="inlineStr"><is><t>价格</t></is></c></row>' +
        '<row r="2"><c r="A2" t="inlineStr"><is><t>Z2</t></is></c><c r="B2" t="inlineStr"><is><t>0.0625oz</t></is></c><c r="C2"><v>1.5</v></c></row>',
    );
    await page.getByTestId('omp-freight-setup-import-file').setInputFiles({
      name: 'bad.xlsx',
      mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
      buffer: bad,
    });
    await expect(page.getByTestId('omp-freight-setup-import-file-name')).toContainText('bad.xlsx');
    await page.getByTestId('omp-freight-setup-dialog-confirm').click();
    await expect(page.getByTestId('omp-freight-setup-dialog')).toContainText('第 2 行');
    await expect(page.getByTestId('omp-freight-setup-dialog')).toContainText('3 位小数');
    await page.getByTestId('omp-freight-setup-dialog-cancel').click();
    expect(await table.innerText()).toBe(before);

    // 矩阵式成功覆盖：确认框后段表呈现新分区价。
    await page.getByTestId('omp-freight-setup-import').click();
    const good = xlsx(
      '<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="s"><v>2</v></c></row>' +
        '<row r="2"><c r="A2"><v>0.5</v></c><c r="B2"><v>4.1745</v></c><c r="C2"><v>6.5</v></c></row>' +
        '<row r="3"><c r="A3"><v>1</v></c><c r="B3"><v>5.9455</v></c></row>',
      ['结束重量', 'Z2', 'Z8'],
    );
    await page.getByTestId('omp-freight-setup-import-file').setInputFiles({
      name: 'bands.xlsx',
      mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
      buffer: good,
    });
    await page.getByTestId('omp-freight-setup-dialog-confirm').click();
    const overwrite = page.getByTestId('omp-freight-setup-import-overwrite-dialog');
    await expect(overwrite).toBeVisible();
    await page.getByTestId('omp-freight-setup-import-overwrite-dialog-confirm').click();
    await expect(table).toContainText('Z8');
    await expect(table).toContainText('6.5');
  });
});
