// 文件说明：分区方案维护服务（规格 §7.4，行级区间/前缀/清单三方式 P0005）。
// 用途：分区方案保存/快速导入/清单导入/列表与行回读；关联 FreightController 分区面。
package com.fleexspace.billing.freight.service;

import com.fleexspace.billing.freight.domain.ZoneMatchType;
import com.fleexspace.billing.freight.domain.ZoneRow;
import com.fleexspace.billing.freight.domain.ZoneScheme;
import com.fleexspace.billing.freight.repo.ZoneRowRepository;
import com.fleexspace.billing.freight.repo.ZoneSchemeRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * 分区方案维护（规格 §7.4）：方案 = 国家维度 + 分区行集（行级三方式：区间 / 前缀 / 清单，补丁 P0005）。
 * 保存时对**无范围行**（区间行无邮编起止）与配置不全的前缀/清单行显式报警——复刻口径下这类行
 * 不参与匹配（不做通配），必须让配置方当场知晓，而不是等计费时静默吞邮编（领星批次 O 缺陷的修正）。
 */
@Service
public class ZoneSchemeService {

    /**
     * 分区行入参：RANGE 用 zipFrom/zipTo；PREFIX 时 zipFrom = 前缀；LIST 时 listValues = 邮编枚举。
     */
    public record RowInput(String zoneCode, String zipFrom, String zipTo,
                           ZoneMatchType matchType, List<String> listValues) {

        public RowInput {
            matchType = matchType == null ? ZoneMatchType.RANGE : matchType;
            listValues = listValues == null ? List.of() : List.copyOf(listValues);
        }

        /** 现行区间行构造（兼容 WP-08 调用点）。 */
        public RowInput(String zoneCode, String zipFrom, String zipTo) {
            this(zoneCode, zipFrom, zipTo, ZoneMatchType.RANGE, List.of());
        }

        public static RowInput prefix(String zoneCode, String prefix) {
            return new RowInput(zoneCode, prefix, null, ZoneMatchType.PREFIX, List.of());
        }

        public static RowInput list(String zoneCode, List<String> values) {
            return new RowInput(zoneCode, null, null, ZoneMatchType.LIST, values);
        }
    }

    public record SaveResult(ZoneScheme scheme, List<String> warnings) {
    }

    private final ZoneSchemeRepository schemeRepository;
    private final ZoneRowRepository rowRepository;
    private final AuditService auditService;

    public ZoneSchemeService(ZoneSchemeRepository schemeRepository, ZoneRowRepository rowRepository,
                             AuditService auditService) {
        this.schemeRepository = schemeRepository;
        this.rowRepository = rowRepository;
        this.auditService = auditService;
    }

    @Transactional
    public SaveResult saveScheme(Long tenantId, Long schemeId, String name, String country,
                                 List<RowInput> rows, String operator) {
        // D-20-01 同类排查：国家落 bl_zone_scheme.country NOT NULL 列、分区编码落
        // bl_zone_row.zone_code NOT NULL 列，均无自然缺省——省略须明示拦截（400），
        // 不许直传 null 落库回 500。
        if (country == null || country.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "分区方案国家不能为空");
        }
        for (RowInput input : rows) {
            if (input.zoneCode() == null || input.zoneCode().isBlank()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "分区行分区编码不能为空");
            }
        }
        // 深挖二十九轮：更新整表替换分区行先锁方案父行串行化，防两路删旧写新并集/撞删。
        ZoneScheme scheme = schemeId == null ? new ZoneScheme()
                : schemeRepository.findByTenantIdAndIdLocked(tenantId, schemeId)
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
            row.setSortOrder(sort++);
            row.setCreatedBy(operator);
            row.setUpdatedBy(operator);
            applyInput(row, input, warnings);
            rowRepository.save(row);
        }
        // 深挖四十八轮（§149 计价配置审计缺口销项）：整表替换分区行此前零审计。
        auditService.record(tenantId, "EMPLOYEE", operator, "ZONE_SCHEME_SAVED",
                "ZoneScheme", String.valueOf(scheme.getId()),
                "name=" + scheme.getName() + " country=" + country + " rows=" + rows.size());
        return new SaveResult(scheme, warnings);
    }

    /** 入参 → 行实体（按匹配方式落字段）+ 保存时报警/校验（三种方式共用，FreightService 快照行同口径）。 */
    static void applyInput(ZoneRow row, RowInput input, List<String> warnings) {
        row.setMatchType(input.matchType());
        switch (input.matchType()) {
            case RANGE -> {
                row.setZipFrom(blankToNull(input.zipFrom()));
                row.setZipTo(blankToNull(input.zipTo()));
                row.setMatchValues(null);
                if (!row.hasRange()) {
                    warnings.add("分区行 " + input.zoneCode() + " 无邮编范围：复刻口径下该行不参与匹配（不作全国通配），"
                            + "请补邮编段或改用哨兵段 00000-00000 占位");
                } else if (ZoneMatcher.compareZip(row.getZipFrom(), row.getZipTo()) > 0) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "分区行 " + input.zoneCode() + " 邮编起止倒置：" + row.getZipFrom() + " > " + row.getZipTo());
                }
            }
            case PREFIX -> {
                row.setZipFrom(blankToNull(input.zipFrom()));
                row.setZipTo(null);
                row.setMatchValues(null);
                if (row.getZipFrom() == null) {
                    warnings.add("分区行 " + input.zoneCode() + " 前缀为空：复刻口径下该行不参与匹配，请补邮编前缀");
                }
            }
            case LIST -> {
                row.setZipFrom(null);
                row.setZipTo(null);
                row.setListValues(input.listValues());
                if (row.listValues().isEmpty()) {
                    warnings.add("分区行 " + input.zoneCode() + " 清单为空：复刻口径下该行不参与匹配，请导入邮编清单");
                }
            }
        }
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

    /**
     * 清单批量导入（规格 §7.4 清单行「支持批量导入，须承载千行级」）：把文本中的邮编值
     * （换行/逗号/分号/空格分隔）整体替换方案内该分区的清单行；方案其余行保留。
     * 方案须已存在（先 saveScheme 建方案与其他行）。
     */
    @Transactional
    public SaveResult importListValues(Long tenantId, Long schemeId, String zoneCode,
                                       String text, String operator) {
        // 深挖二十九轮：读既有行拼整表前先锁方案行——无锁时与并发 saveScheme 交错，
        // 拼出的行集基于旧快照回写，覆盖对方刚落的整表（lost update）。
        ZoneScheme scheme = schemeRepository.findByTenantIdAndIdLocked(tenantId, schemeId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "分区方案不存在"));
        List<String> values = ZoneRow.parseListValues(text == null ? null
                : text.replaceAll("[\\t ]+", "\n"));
        if (values.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "清单导入无有效邮编值");
        }
        List<RowInput> rows = new ArrayList<>();
        for (ZoneRow existing : rows(tenantId, schemeId)) {
            if (existing.getMatchType() == ZoneMatchType.LIST && existing.getZoneCode().equals(zoneCode)) {
                continue; // 本次导入整体替换该分区的清单行
            }
            rows.add(new RowInput(existing.getZoneCode(), existing.getZipFrom(), existing.getZipTo(),
                    existing.getMatchType(), existing.listValues()));
        }
        rows.add(RowInput.list(zoneCode, values));
        return saveScheme(tenantId, schemeId, scheme.getName(), scheme.getCountry(), rows, operator);
    }

    /** 分区方案列表（契约缺口三面，frontend §103）：租户维度、id 升序，行明细走 rows 面。 */
    @Transactional(readOnly = true)
    public List<ZoneScheme> listSchemes(Long tenantId) {
        return schemeRepository.findByTenantIdOrderByIdAsc(tenantId);
    }

    @Transactional(readOnly = true)
    public List<ZoneRow> rows(Long tenantId, Long schemeId) {
        // 矩阵三批黑盒：方案不存在/他租户回 400 明示，不以空列冒充无行
        // （与段表/燃油行回读同口径）；方案存在但无行仍回空列。
        schemeRepository.findByTenantIdAndId(tenantId, schemeId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "分区方案不存在"));
        return rowRepository.findByTenantIdAndSchemeIdOrderBySortOrderAsc(tenantId, schemeId);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
