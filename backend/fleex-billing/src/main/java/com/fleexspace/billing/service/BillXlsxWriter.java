package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.domain.GenericFeeRecord;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.masterdata.domain.Customer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 账单导出 xlsx 写出（规格 §9.1 异步导出，WP-09）：生成真实可打开的 OOXML 工作簿
 * （最小部件集 + 内联字符串，无第三方依赖）——账单头 + 费用单明细 + 通用费用明细逐行
 * （深挖四十二轮 §149 登记：通用费用计入账单总额，导出漏行则明细和≠总额）。
 * 文件名口径由 BillService 按 Bill_&lt;客户代码&gt;_&lt;账期起~止&gt;_&lt;时间戳&gt;.xlsx 组装（批次 M1 实测）。
 */
final class BillXlsxWriter {

    private BillXlsxWriter() {
    }

    static byte[] write(Bill bill, Customer customer, List<FeeDocument> docs,
                        List<GenericFeeRecord> records) {
        StringBuilder sheet = new StringBuilder();
        sheet.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
                .append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>");
        int r = 1;
        r = row(sheet, r, "账单号", bill.getDocNo());
        r = row(sheet, r, "客户代码", customer == null ? "" : customer.getCode());
        r = row(sheet, r, "账期", bill.getPeriodStart() + "~" + bill.getPeriodEnd());
        r = row(sheet, r, "币种", bill.getCurrency());
        r = row(sheet, r, "总金额", bill.getTotalAmount().toPlainString());
        r = row(sheet, r, "对账状态", bill.getStatus().name());
        r = row(sheet, r, "已核销金额", bill.getWrittenOffAmount().toPlainString());
        r++;
        r = row(sheet, r, "费用单号", "来源类型", "来源单号", "业务日期", "金额");
        for (FeeDocument doc : docs) {
            r = row(sheet, r, doc.getDocNo(), doc.getSourceType().name(),
                    doc.getSourceDocNo() == null ? "" : doc.getSourceDocNo(),
                    doc.getBusinessDate() == null ? "" : doc.getBusinessDate().toString(),
                    doc.getTotalAmount().toPlainString());
        }
        if (records != null && !records.isEmpty()) {
            r++;
            r = row(sheet, r, "通用费用单号", "备注", "关联单据", "业务日期", "金额");
            for (GenericFeeRecord rec : records) {
                String related = rec.getRelatedDocType() == null ? ""
                        : rec.getRelatedDocType().name() + ":"
                                + (rec.getRelatedDocNo() == null ? "" : rec.getRelatedDocNo());
                r = row(sheet, r, rec.getDocNo(),
                        rec.getRemark() == null ? "" : rec.getRemark(), related,
                        rec.getBusinessDate() == null ? "" : rec.getBusinessDate().toString(),
                        rec.getAmount().toPlainString());
            }
        }
        sheet.append("</sheetData></worksheet>");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            entry(zip, "[Content_Types].xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>""");
            entry(zip, "_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""");
            entry(zip, "xl/workbook.xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="账单" sheetId="1" r:id="rId1"/></sheets></workbook>""");
            entry(zip, "xl/_rels/workbook.xml.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""");
            entry(zip, "xl/worksheets/sheet1.xml", sheet.toString());
        } catch (IOException e) {
            throw new UncheckedIOException("账单导出文件生成失败", e);
        }
        return out.toByteArray();
    }

    private static void entry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static int row(StringBuilder sheet, int r, String... cells) {
        sheet.append("<row r=\"").append(r).append("\">");
        for (int c = 0; c < cells.length; c++) {
            sheet.append("<c r=\"").append((char) ('A' + c)).append(r)
                    .append("\" t=\"inlineStr\"><is><t>").append(escape(cells[c])).append("</t></is></c>");
        }
        sheet.append("</row>");
        return r + 1;
    }

    private static String escape(String v) {
        return v == null ? "" : v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
