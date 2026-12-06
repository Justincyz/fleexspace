package com.fleexspace.billing.freight.service;

import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightTemplate;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.repo.FreightTemplateRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

/**
 * 运费模板维护（规格 §7.4）：模板是物流费的来源快照源——模板改动**不传播**到已生成的物流费
 * （TC-WP08-009），物流费侧通过差异提示 + 一键同步显式对齐（FreightService）。
 */
@Service
public class FreightTemplateService {

    public record TemplateInput(String name, FreightMethod method, WeightUnit unitSystem,
                                int divisor, boolean weightCarry, Long zoneSchemeId,
                                BigDecimal overageUnitPrice, BigDecimal overageMaxWeight) {
    }

    private final FreightTemplateRepository templateRepository;

    public FreightTemplateService(FreightTemplateRepository templateRepository) {
        this.templateRepository = templateRepository;
    }

    @Transactional
    public FreightTemplate save(Long tenantId, Long templateId, TemplateInput input, String operator) {
        FreightTemplate template = templateId == null ? new FreightTemplate()
                : templateRepository.findByTenantIdAndId(tenantId, templateId)
                        .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "运费模板不存在"));
        template.setTenantId(tenantId);
        template.setName(input.name());
        template.setMethod(input.method());
        template.setUnitSystem(input.unitSystem());
        template.setDivisor(input.divisor());
        template.setWeightCarry(input.weightCarry());
        template.setZoneSchemeId(input.zoneSchemeId());
        template.setOverageUnitPrice(input.overageUnitPrice());
        template.setOverageMaxWeight(input.overageMaxWeight());
        template.setCreatedBy(operator);
        template.setUpdatedBy(operator);
        return templateRepository.save(template);
    }

    @Transactional(readOnly = true)
    public FreightTemplate get(Long tenantId, Long templateId) {
        return templateRepository.findByTenantIdAndId(tenantId, templateId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "运费模板不存在"));
    }
}
