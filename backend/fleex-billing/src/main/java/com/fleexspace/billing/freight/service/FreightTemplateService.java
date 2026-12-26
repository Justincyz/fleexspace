package com.fleexspace.billing.freight.service;

import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightTemplate;
import com.fleexspace.billing.freight.domain.VolumetricTriggerMode;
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
                                Integer divisor, boolean weightCarry, Long zoneSchemeId,
                                BigDecimal overageUnitPrice, BigDecimal overageMaxWeight,
                                VolumetricTriggerMode volumetricTriggerMode,
                                BigDecimal volumetricVolumeThreshold, BigDecimal volumetricMultipleThreshold,
                                BigDecimal volumetricActualThreshold,
                                BigDecimal carryStep, BigDecimal minBillingWeight) {

        /** WP-08 兼容构造（P0005 管线参数取默认：触发 = 总是、无步长覆盖、无最低计费重）。 */
        public TemplateInput(String name, FreightMethod method, WeightUnit unitSystem,
                             Integer divisor, boolean weightCarry, Long zoneSchemeId,
                             BigDecimal overageUnitPrice, BigDecimal overageMaxWeight) {
            this(name, method, unitSystem, divisor, weightCarry, zoneSchemeId,
                    overageUnitPrice, overageMaxWeight, null, null, null, null, null, null);
        }
    }

    private final FreightTemplateRepository templateRepository;

    public FreightTemplateService(FreightTemplateRepository templateRepository) {
        this.templateRepository = templateRepository;
    }

    @Transactional
    public FreightTemplate save(Long tenantId, Long templateId, TemplateInput input, String operator) {
        // 深挖二十九轮：更新锁模板行——模板是段表/分区参数整表替换与 upsert 的共同父行，
        // 与 BandImportService/saveZoneParam 同锁串行化。
        FreightTemplate template = templateId == null ? new FreightTemplate()
                : templateRepository.findByTenantIdAndIdLocked(tenantId, templateId)
                        .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "运费模板不存在"));
        template.setTenantId(tenantId);
        template.setName(input.name());
        // D-20-01 同类排查：method/unitSystem 落 NOT NULL 列——省略时不覆盖（新建保实体
        // 缺省 BAND_TOTAL/KG，更新保既有值），与下方 volumetricTriggerMode 及
        // FreightController.createDirect 的空值守卫同口径，不许直传 null 落库回 500。
        if (input.method() != null) {
            template.setMethod(input.method());
        }
        if (input.unitSystem() != null) {
            template.setUnitSystem(input.unitSystem());
        }
        // 深挖二十三轮：divisor 省略保留缺省/既有（此前 primitive int 省略即 0
        // 覆盖缺省 5000，体积重静默归 0）；数值校验统一收口
        FreightParamValidator.validatePipelineParams("运费模板「" + input.name() + "」",
                input.divisor(), input.overageUnitPrice(), input.overageMaxWeight(),
                input.volumetricVolumeThreshold(), input.volumetricMultipleThreshold(),
                input.volumetricActualThreshold(), input.carryStep(), input.minBillingWeight());
        if (input.divisor() != null) {
            template.setDivisor(input.divisor());
        }
        template.setWeightCarry(input.weightCarry());
        template.setZoneSchemeId(input.zoneSchemeId());
        template.setOverageUnitPrice(input.overageUnitPrice());
        template.setOverageMaxWeight(input.overageMaxWeight());
        if (input.volumetricTriggerMode() != null) {
            template.setVolumetricTriggerMode(input.volumetricTriggerMode());
        }
        template.setVolumetricVolumeThreshold(input.volumetricVolumeThreshold());
        template.setVolumetricMultipleThreshold(input.volumetricMultipleThreshold());
        template.setVolumetricActualThreshold(input.volumetricActualThreshold());
        template.setCarryStep(input.carryStep());
        template.setMinBillingWeight(input.minBillingWeight());
        template.setCreatedBy(operator);
        template.setUpdatedBy(operator);
        return templateRepository.save(template);
    }

    /** 运费模板列表（契约缺口三面，frontend §103）：租户维度、id 升序，段表/分区参数走既有子面。 */
    @Transactional(readOnly = true)
    public java.util.List<FreightTemplate> listTemplates(Long tenantId) {
        return templateRepository.findByTenantIdOrderByIdAsc(tenantId);
    }

    @Transactional(readOnly = true)
    public FreightTemplate get(Long tenantId, Long templateId) {
        return templateRepository.findByTenantIdAndId(tenantId, templateId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "运费模板不存在"));
    }
}
