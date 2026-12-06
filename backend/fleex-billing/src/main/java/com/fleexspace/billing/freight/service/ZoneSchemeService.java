package com.fleexspace.billing.freight.service;

import com.fleexspace.billing.freight.domain.ZoneRow;
import com.fleexspace.billing.freight.domain.ZoneScheme;
import com.fleexspace.billing.freight.repo.ZoneRowRepository;
import com.fleexspace.billing.freight.repo.ZoneSchemeRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * 分区方案维护（规格 §7.4）：方案 = 国家维度 + 邮编段行集。
 * 保存时对**无范围行**（无邮编起止）显式报警——复刻口径下无范围行不参与匹配（不做通配），
 * 必须让配置方当场知晓，而不是等计费时静默吞邮编（领星批次 O 缺陷的修正）。
 */
@Service
public class ZoneSchemeService {

    public record RowInput(String zoneCode, String zipFrom, String zipTo) {
    }

    public record SaveResult(ZoneScheme scheme, List<String> warnings) {
    }

    private final ZoneSchemeRepository schemeRepository;
    private final ZoneRowRepository rowRepository;

    public ZoneSchemeService(ZoneSchemeRepository schemeRepository, ZoneRowRepository rowRepository) {
        this.schemeRepository = schemeRepository;
        this.rowRepository = rowRepository;
    }

    @Transactional
    public SaveResult saveScheme(Long tenantId, Long schemeId, String name, String country,
                                 List<RowInput> rows, String operator) {
        ZoneScheme scheme = schemeId == null ? new ZoneScheme()
                : schemeRepository.findByTenantIdAndId(tenantId, schemeId)
                        .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "分区方案不存在"));
        scheme.setTenantId(tenantId);
        scheme.setName(name);
        scheme.setCountry(country);
        scheme.setCreatedBy(operator);
        scheme.setUpdatedBy(operator);
        scheme = schemeRepository.save(scheme);

        rowRepository.deleteByTenantIdAndSchemeId(tenantId, scheme.getId());
        List<String> warnings = new ArrayList<>();
        int sort = 0;
        for (RowInput input : rows) {
            ZoneRow row = new ZoneRow();
            row.setTenantId(tenantId);
            row.setSchemeId(scheme.getId());
            row.setZoneCode(input.zoneCode());
            row.setZipFrom(blankToNull(input.zipFrom()));
            row.setZipTo(blankToNull(input.zipTo()));
            row.setSortOrder(sort++);
            row.setCreatedBy(operator);
            row.setUpdatedBy(operator);
            rowRepository.save(row);
            if (!row.hasRange()) {
                warnings.add("分区行 " + input.zoneCode() + " 无邮编范围：复刻口径下该行不参与匹配（不作全国通配），"
                        + "请补邮编段或改用哨兵段 00000-00000 占位");
            }
            if (row.getZipFrom() != null && row.getZipTo() != null
                    && ZoneMatcher.compareZip(row.getZipFrom(), row.getZipTo()) > 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "分区行 " + input.zoneCode() + " 邮编起止倒置：" + row.getZipFrom() + " > " + row.getZipTo());
            }
        }
        return new SaveResult(scheme, warnings);
    }

    /**
     * 快速导入（TC-WP08-028）：每行「分区 邮编起 邮编止」，分隔符兼容逗号/中文逗号/分号/制表符/空格；
     * 任一行格式错误 → 整批失败并指出行号（不静默吞行）。
     */
    @Transactional
    public SaveResult quickImport(Long tenantId, Long schemeId, String name, String country,
                                  String text, String operator) {
        List<RowInput> rows = new ArrayList<>();
        String[] lines = text.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("[,，;\\t ]+");
            if (parts.length != 3) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "快速导入第 " + (i + 1) + " 行格式错误（应为「分区 邮编起 邮编止」）：" + lines[i]);
            }
            rows.add(new RowInput(parts[0], parts[1], parts[2]));
        }
        return saveScheme(tenantId, schemeId, name, country, rows, operator);
    }

    @Transactional(readOnly = true)
    public List<ZoneRow> rows(Long tenantId, Long schemeId) {
        return rowRepository.findByTenantIdAndSchemeIdOrderBySortOrderAsc(tenantId, schemeId);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
