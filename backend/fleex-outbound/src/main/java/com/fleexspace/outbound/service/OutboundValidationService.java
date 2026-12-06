package com.fleexspace.outbound.service;

import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.outbound.domain.OutboundLine;
import com.fleexspace.outbound.domain.OutboundOrder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 提交同步前的分区/称重校验（规格 §5.2 F1 + §10.1）：先校验、后锁定——本服务只判定不落库，
 * 校验失败由 OutboundService 落 OMS 异常单，库存分毫未动。
 *
 * <p>判定口径：① 收件邮编须命中渠道任一覆盖段，否则「未分区」；
 * ② 计费重 = Σ 行（单件计费重 × 成单量），单件计费重 = max(实重, 体积重)，
 * 体积重 = 长×宽×高 / 渠道除数（实测尺寸优先、缺失时用申报尺寸）；超过命中段上限即「超段」。
 * 两种失败原因统一冠以「分区称重校验：」前缀（批次 R 实测异常原因原文形态）。
 *
 * <p>WP-08 起覆盖段经 {@link ChannelCoverageSource} 取得（真实物流费分区/段表并集，见计费模块实现），
 * 命中段在多段重叠时取**最具体**（段宽最小）者，与计费侧分区口径一致。
 */
@Service
public class OutboundValidationService {

    /** 校验失败（业务原因，非系统错误）：由提交流程捕获并落异常单。 */
    public static class ValidationFailure extends RuntimeException {
        public ValidationFailure(String reason) {
            super(reason);
        }
    }

    public record ValidationResult(BigDecimal billingWeightKg, ChannelCoverageSource.Segment matchedSegment) {
    }

    private final ChannelCoverageSource coverageSource;
    private final ProductRepository productRepository;

    public OutboundValidationService(ChannelCoverageSource coverageSource,
                                     ProductRepository productRepository) {
        this.coverageSource = coverageSource;
        this.productRepository = productRepository;
    }

    /**
     * 校验判定：ValidationFailure 是预期内的业务结论（落异常单），不是事务故障——
     * noRollbackFor 保证调用方捕获后能在同一事务里把异常单与订单异常状态提交落库。
     */
    @Transactional(readOnly = true, noRollbackFor = ValidationFailure.class)
    public ValidationResult validate(Long tenantId, OutboundOrder order, List<OutboundLine> lines) {
        Optional<ChannelCoverageSource.Segment> matched = matchSegment(tenantId, order);
        if (matched.isEmpty()) {
            throw new ValidationFailure("分区称重校验：收件邮编超出物流渠道的分区范围");
        }
        ChannelCoverageSource.Segment segment = matched.get();
        BigDecimal billingWeight = BigDecimal.ZERO;
        for (OutboundLine line : lines) {
            Product product = productRepository.findByTenantIdAndId(tenantId, line.getProductId())
                    .orElseThrow(() -> new ValidationFailure("分区称重校验：产品不存在 " + line.getProductId()));
            billingWeight = billingWeight.add(unitBillingWeight(product, segment.volumetricDivisor())
                    .multiply(BigDecimal.valueOf(line.getConfirmedQty())));
        }
        billingWeight = billingWeight.setScale(3, RoundingMode.HALF_UP);
        if (segment.maxBillingWeightKg() != null
                && billingWeight.compareTo(segment.maxBillingWeightKg()) > 0) {
            throw new ValidationFailure("分区称重校验：计费重 " + billingWeight.toPlainString()
                    + "kg 超出物流渠道重量段上限 " + segment.maxBillingWeightKg().toPlainString() + "kg");
        }
        return new ValidationResult(billingWeight, segment);
    }

    /**
     * 订单体积重合计（称重后重算计费重用，TC-WP05-009）：Σ 单件体积重 × 成单量；
     * 除数取收件邮编命中段的渠道除数，未命中时用默认 5000（称重本身不做分区判定）。
     */
    @Transactional(readOnly = true)
    public BigDecimal volumetricWeightTotal(Long tenantId, OutboundOrder order, List<OutboundLine> lines) {
        int divisor = matchSegment(tenantId, order)
                .map(ChannelCoverageSource.Segment::volumetricDivisor)
                .orElse(5000);
        BigDecimal total = BigDecimal.ZERO;
        for (OutboundLine line : lines) {
            Product product = productRepository.findByTenantIdAndId(tenantId, line.getProductId()).orElse(null);
            if (product == null) {
                continue;
            }
            BigDecimal length = firstNonNull(product.getMeasuredLengthCm(), product.getLengthCm());
            BigDecimal width = firstNonNull(product.getMeasuredWidthCm(), product.getWidthCm());
            BigDecimal height = firstNonNull(product.getMeasuredHeightCm(), product.getHeightCm());
            if (length == null || width == null || height == null) {
                continue;
            }
            BigDecimal volumetric = length.multiply(width).multiply(height)
                    .divide(BigDecimal.valueOf(divisor), 3, RoundingMode.HALF_UP);
            total = total.add(volumetric.multiply(BigDecimal.valueOf(line.getConfirmedQty())));
        }
        return total.setScale(3, RoundingMode.HALF_UP);
    }

    /** 命中段：全部覆盖段中包含邮编且段宽最小（最具体）者。 */
    private Optional<ChannelCoverageSource.Segment> matchSegment(Long tenantId, OutboundOrder order) {
        String zip = order.getRecipientZip();
        return coverageSource.segments(tenantId, order.getChannelCode()).stream()
                .filter(s -> s.contains(zip))
                .min(Comparator.comparing(OutboundValidationService::segmentWidth));
    }

    private static BigDecimal segmentWidth(ChannelCoverageSource.Segment segment) {
        try {
            return new BigDecimal(segment.zipTo()).subtract(new BigDecimal(segment.zipFrom()));
        } catch (NumberFormatException | NullPointerException e) {
            return BigDecimal.valueOf(Long.MAX_VALUE);
        }
    }

    /** 单件计费重 = max(实重, 体积重)；尺寸/重量取实测优先、申报兜底（与计费变量取大口径一致）。 */
    public BigDecimal unitBillingWeight(Product product, int volumetricDivisor) {
        BigDecimal weight = firstNonNull(product.getMeasuredWeightKg(), product.getWeightKg());
        BigDecimal length = firstNonNull(product.getMeasuredLengthCm(), product.getLengthCm());
        BigDecimal width = firstNonNull(product.getMeasuredWidthCm(), product.getWidthCm());
        BigDecimal height = firstNonNull(product.getMeasuredHeightCm(), product.getHeightCm());
        BigDecimal actual = weight == null ? BigDecimal.ZERO : weight;
        if (length == null || width == null || height == null || volumetricDivisor <= 0) {
            return actual;
        }
        BigDecimal volumetric = length.multiply(width).multiply(height)
                .divide(BigDecimal.valueOf(volumetricDivisor), 3, RoundingMode.HALF_UP);
        return actual.max(volumetric);
    }

    private BigDecimal firstNonNull(BigDecimal a, BigDecimal b) {
        return a != null ? a : b;
    }
}
