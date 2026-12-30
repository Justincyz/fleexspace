package com.fleexspace.billing.freight.service;

import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.repo.FreightBandRepository;
import com.fleexspace.billing.freight.repo.FreightRepository;
import com.fleexspace.billing.freight.repo.FreightTemplateRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 重量段表导入（规格 §7.4；模板与物流费共用）：领星 Excel 导入口径的服务化——
 * ① 结束重量最多 3 位小数：原始值超 3 位 → 整文件失败（TC-WP08-010：0.0625oz 文件整批回滚）；
 * ② 归一化到物流费单位（oz→lb ÷16 等）后 3 位定标，归一后段界必须严格递增——
 *    重复段界报「重量段不连续」并定位行（TC-WP08-011：15.999oz → 1.000 与 1LB 行撞界；改 0.999 等效值通过）；
 * ③ 全部校验通过才落库（整文件原子性），失败明细随异常返回；
 * ④ 目标已有段表且未确认覆盖 → 要求确认（TC-WP08-012）。
 */
@Service
public class BandImportService {

    public enum RowUnit { OZ, LB, G, KG }

    /** 一行导入数据：原始结束重量（保留原始精度以校验 3 位规则）+ 单位 + 各分区价格。 */
    public record ImportRow(int rowNo, BigDecimal endWeight, RowUnit unit, Map<String, BigDecimal> priceByZone) {
    }

    public record ImportResult(int rowsWritten, int bandsWritten) {
    }

    private final FreightBandRepository bandRepository;
    private final FreightRepository freightRepository;
    private final FreightTemplateRepository templateRepository;
    private final AuditService auditService;

    public BandImportService(FreightBandRepository bandRepository,
                             FreightRepository freightRepository,
                             FreightTemplateRepository templateRepository,
                             AuditService auditService) {
        this.bandRepository = bandRepository;
        this.freightRepository = freightRepository;
        this.templateRepository = templateRepository;
        this.auditService = auditService;
    }

    /** 原始结束重量换算到目标单位（未定标）。 */
    static BigDecimal convert(BigDecimal value, RowUnit from, WeightUnit to) {
        BigDecimal inLb = switch (from) {
            case OZ -> value.divide(new BigDecimal("16"), 10, RoundingMode.HALF_UP);
            case LB -> value;
            case G -> value.divide(new BigDecimal("1000"), 10, RoundingMode.HALF_UP)
                    .divide(BillingWeights.KG_PER_LB, 10, RoundingMode.HALF_UP);
            case KG -> value.divide(BillingWeights.KG_PER_LB, 10, RoundingMode.HALF_UP);
        };
        return to == WeightUnit.LB ? inLb : inLb.multiply(BillingWeights.KG_PER_LB);
    }

    @Transactional
    public ImportResult importBands(Long tenantId, FreightBand.OwnerType ownerType, Long ownerId,
                                    WeightUnit targetUnit, List<ImportRow> rows,
                                    boolean overwriteConfirmed, String operator) {
        // 深挖二十七轮：空 rows 此前校验零错误后删全部既有段写 0 行静默清表；
        // owner 不校验落孤儿段行。整表替换前先明示拒绝。
        if (rows == null || rows.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "导入行不能为空：空导入不得清空既有重量段表");
        }
        // 深挖二十九轮：按 ownerType 锁父行（模板/物流费）后重做存在性+覆盖确认——
        // 无锁时两路同过覆盖确认各删各写，段表并集或撞删 500。
        boolean ownerExists = ownerType == FreightBand.OwnerType.TEMPLATE
                ? templateRepository.findByTenantIdAndIdLocked(tenantId, ownerId).isPresent()
                : freightRepository.findByTenantIdAndIdLocked(tenantId, ownerId).isPresent();
        if (!ownerExists) {
            throw new BizException(ErrorCode.NOT_FOUND, "重量段表归属对象不存在: " + ownerType + "/" + ownerId);
        }
        List<FreightBand> existing = bandRepository.findByTenantIdAndOwnerTypeAndOwnerId(tenantId, ownerType, ownerId);
        if (!existing.isEmpty() && !overwriteConfirmed) {
            throw new BizException(ErrorCode.CONFIRMATION_REQUIRED,
                    "目标已有 " + existing.size() + " 条重量段，重新导入将整体覆盖，请确认后重试");
        }
        // 校验段：先全量校验，任一错误整批失败（原子回滚由事务保证，且校验先于写入）
        List<String> errors = new ArrayList<>();
        Map<String, Map<BigDecimal, Integer>> seenEnds = new TreeMap<>(); // zone -> end -> rowNo
        List<FreightBand> toWrite = new ArrayList<>();
        for (ImportRow row : rows) {
            if (row.endWeight() == null || row.endWeight().signum() <= 0) {
                errors.add("第 " + row.rowNo() + " 行：结束重量必须为正数");
                continue;
            }
            // D-20-01 同类排查：单位省略会在换算处 NPE、无价格行/空价格会静默吞行或
            // 直传 null 落 bl_freight_band.price NOT NULL 列回 500——一律进校验段整批明示。
            if (row.unit() == null) {
                errors.add("第 " + row.rowNo() + " 行：重量单位不能为空");
                continue;
            }
            if (row.priceByZone() == null || row.priceByZone().isEmpty()) {
                errors.add("第 " + row.rowNo() + " 行：无分区价格");
                continue;
            }
            if (row.priceByZone().values().stream().anyMatch(java.util.Objects::isNull)) {
                errors.add("第 " + row.rowNo() + " 行：分区价格不能为空");
                continue;
            }
            // 深挖二十三轮：负段价落负运费行应收倒贴，整批明示失败
            if (row.priceByZone().values().stream().anyMatch(v -> v.signum() < 0)) {
                errors.add("第 " + row.rowNo() + " 行：分区价格不得为负");
                continue;
            }
            if (row.endWeight().stripTrailingZeros().scale() > 3) {
                errors.add("第 " + row.rowNo() + " 行：结束重量 " + row.endWeight().toPlainString()
                        + " 超过 3 位小数，整文件导入失败（请按导入模板的 3 位口径修正，如 0.0625 → 0.063）");
                continue;
            }
            BigDecimal end = convert(row.endWeight(), row.unit(), targetUnit)
                    .setScale(3, RoundingMode.HALF_UP);
            if (end.signum() <= 0) {
                errors.add("第 " + row.rowNo() + " 行：结束重量换算定标后为 0，零段不得导入");
                continue;
            }
            for (Map.Entry<String, BigDecimal> price : row.priceByZone().entrySet()) {
                Map<BigDecimal, Integer> zoneEnds = seenEnds.computeIfAbsent(price.getKey(), k -> new TreeMap<>());
                Integer prevRow = zoneEnds.putIfAbsent(end, row.rowNo());
                if (prevRow != null) {
                    errors.add("第 " + row.rowNo() + " 行与第 " + prevRow + " 行：分区 " + price.getKey()
                            + " 归一化后结束重量同为 " + end.toPlainString()
                            + "，重量段不连续（重复段界）；请改用等效值（如 15.999oz 应写 0.999lb 等效段界）");
                    continue;
                }
                FreightBand band = new FreightBand();
                band.setTenantId(tenantId);
                band.setOwnerType(ownerType);
                band.setOwnerId(ownerId);
                band.setZoneCode(price.getKey());
                band.setEndWeight(end);
                band.setPrice(price.getValue());
                band.setCreatedBy(operator);
                band.setUpdatedBy(operator);
                toWrite.add(band);
            }
        }
        if (!errors.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, String.join("；", errors));
        }
        Set<BigDecimal> distinctEnds = new HashSet<>();
        toWrite.forEach(b -> distinctEnds.add(b.getEndWeight()));
        bandRepository.deleteByTenantIdAndOwnerTypeAndOwnerId(tenantId, ownerType, ownerId);
        // D-45-01：派生删除只排入 Hibernate ActionQueue，默认冲刷时新行 INSERT
        // 先于旧行 DELETE；同 (分区, 段末重量) 覆盖会先撞唯一约束。显式 flush
        // 使旧段表先落删，再插入新段表；约束与整批事务原子性均不变。
        bandRepository.flush();
        bandRepository.saveAll(toWrite);
        // 深挖四十八轮（§149 计价配置审计缺口销项）：段表整表覆盖此前零审计。
        auditService.record(tenantId, "EMPLOYEE", operator, "FREIGHT_BANDS_IMPORTED",
                ownerType.name(), String.valueOf(ownerId),
                "rows=" + distinctEnds.size() + " bands=" + toWrite.size());
        return new ImportResult(distinctEnds.size(), toWrite.size());
    }
}
