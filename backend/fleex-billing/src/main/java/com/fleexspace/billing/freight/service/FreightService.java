// 文件说明：物流费维护服务（规格 §7.4/§7.5，模板深拷贝快照与一键同步）。
// 用途：物流费建/改、分区行替换、同步状态、段表/分区参数/附加费回读与保存；
// 关联 FreightController 物流费面。
package com.fleexspace.billing.freight.service;

import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightSurcharge;
import com.fleexspace.billing.freight.domain.FreightTemplate;
import com.fleexspace.billing.freight.domain.FreightZoneParam;
import com.fleexspace.billing.freight.domain.FreightZoneRow;
import com.fleexspace.billing.freight.domain.PlanFreight;
import com.fleexspace.billing.freight.domain.ZoneRow;
import com.fleexspace.billing.freight.domain.ZoneScheme;
import com.fleexspace.billing.freight.repo.FreightBandRepository;
import com.fleexspace.billing.freight.repo.FuelRateTableRepository;
import com.fleexspace.billing.freight.repo.FreightRepository;
import com.fleexspace.billing.freight.repo.FreightSurchargeRepository;
import com.fleexspace.billing.freight.repo.FreightTemplateRepository;
import com.fleexspace.billing.freight.repo.FreightZoneParamRepository;
import com.fleexspace.billing.freight.repo.FreightZoneRowRepository;
import com.fleexspace.billing.freight.repo.PlanFreightRepository;
import com.fleexspace.billing.freight.repo.SurchargeProvinceRateRepository;
import com.fleexspace.billing.freight.repo.SurchargeWindowRepository;
import com.fleexspace.billing.freight.repo.ZoneRowRepository;
import com.fleexspace.billing.freight.repo.ZoneSchemeRepository;
import com.fleexspace.billing.repo.PricingPlanRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 物流费维护（规格 §7.4/§7.5）：模板 → 物流费**深拷贝快照**（分区行 + 段表/参数一并拷贝，
 * 模板后续改动不传播）；物流费变更后返回引用它的方案清单（保存提示方案同步）；
 * 附加费保存校验含「计算燃油」前置（TC-WP08-025：物流费无燃油规则时勾选计算燃油保存失败）。
 */
@Service
public class FreightService {

    public enum SyncStatus { SYNCED, OUT_OF_SYNC, NO_TEMPLATE }

    public record SyncReport(SyncStatus status, String summary) {
    }

    /** 物流费保存结果：变更后受影响的方案（前端据此提示「方案需同步」）。 */
    public record SaveOutcome(Freight freight, List<String> affectedPlanCodes) {
    }

    /** 附加费回读装配（物流费端点补齐包）：附加费本体 + 生效窗口 + 省州费率子行。 */
    public record SurchargeView(FreightSurcharge surcharge,
                                List<com.fleexspace.billing.freight.domain.SurchargeWindow> windows,
                                List<com.fleexspace.billing.freight.domain.SurchargeProvinceRate> provinceRates) {
    }

    private final FreightRepository freightRepository;
    private final FreightTemplateRepository templateRepository;
    private final ZoneSchemeRepository schemeRepository;
    private final ZoneRowRepository schemeRowRepository;
    private final FreightZoneRowRepository freightRowRepository;
    private final FreightBandRepository bandRepository;
    private final FreightZoneParamRepository paramRepository;
    private final FreightSurchargeRepository surchargeRepository;
    private final SurchargeWindowRepository windowRepository;
    private final SurchargeProvinceRateRepository provinceRateRepository;
    private final PlanFreightRepository planFreightRepository;
    private final PricingPlanRepository planRepository;
    private final FuelRateTableRepository fuelRateTableRepository;
    private final AuditService auditService;

    public FreightService(FreightRepository freightRepository, FreightTemplateRepository templateRepository,
                          ZoneSchemeRepository schemeRepository, ZoneRowRepository schemeRowRepository,
                          FreightZoneRowRepository freightRowRepository, FreightBandRepository bandRepository,
                          FreightZoneParamRepository paramRepository, FreightSurchargeRepository surchargeRepository,
                          SurchargeWindowRepository windowRepository,
                          SurchargeProvinceRateRepository provinceRateRepository,
                          PlanFreightRepository planFreightRepository, PricingPlanRepository planRepository,
                          FuelRateTableRepository fuelRateTableRepository,
                          AuditService auditService) {
        this.freightRepository = freightRepository;
        this.templateRepository = templateRepository;
        this.schemeRepository = schemeRepository;
        this.schemeRowRepository = schemeRowRepository;
        this.freightRowRepository = freightRowRepository;
        this.bandRepository = bandRepository;
        this.paramRepository = paramRepository;
        this.surchargeRepository = surchargeRepository;
        this.windowRepository = windowRepository;
        this.provinceRateRepository = provinceRateRepository;
        this.planFreightRepository = planFreightRepository;
        this.planRepository = planRepository;
        this.fuelRateTableRepository = fuelRateTableRepository;
        this.auditService = auditService;
    }

    /** 从模板生成物流费：全量深拷贝（计费参数 + 分区行 + 段表 + 分区参数）。 */
    @Transactional
    public Freight createFromTemplate(Long tenantId, Long templateId, String name, String channelCode,
                                      String operator) {
        FreightTemplate template = templateRepository.findByTenantIdAndId(tenantId, templateId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "运费模板不存在"));
        Freight freight = new Freight();
        freight.setTenantId(tenantId);
        freight.setName(name);
        freight.setChannelCode(channelCode);
        freight.setMethod(template.getMethod());
        freight.setUnitSystem(template.getUnitSystem());
        freight.setDivisor(template.getDivisor());
        freight.setWeightCarry(template.isWeightCarry());
        copyPipelineParams(template, freight);
        freight.setOverageUnitPrice(template.getOverageUnitPrice());
        freight.setOverageMaxWeight(template.getOverageMaxWeight());
        freight.setSourceTemplateId(template.getId());
        freight.setSourceZoneSchemeId(template.getZoneSchemeId());
        freight.setCreatedBy(operator);
        freight.setUpdatedBy(operator);
        freight = freightRepository.save(freight);
        copyZoneRows(tenantId, template.getZoneSchemeId(), freight.getId(), operator);
        copyBands(tenantId, FreightBand.OwnerType.TEMPLATE, template.getId(),
                FreightBand.OwnerType.FREIGHT, freight.getId(), operator);
        copyParams(tenantId, FreightBand.OwnerType.TEMPLATE, template.getId(),
                FreightBand.OwnerType.FREIGHT, freight.getId(), operator);
        return freight;
    }

    /** 无模板直建物流费（分区行/段表后续单独维护）。 */
    @Transactional
    public Freight createDirect(Long tenantId, Freight freight, String operator) {
        // 深挖二十三轮：管线参数数值校验（divisor≤0 体积重静默归 0、负值改写计费）
        FreightParamValidator.validatePipelineParams("物流费「" + freight.getName() + "」",
                freight.getDivisor(), freight.getOverageUnitPrice(), freight.getOverageMaxWeight(),
                freight.getVolumetricVolumeThreshold(), freight.getVolumetricMultipleThreshold(),
                freight.getVolumetricActualThreshold(), freight.getCarryStep(),
                freight.getMinBillingWeight());
        freight.setTenantId(tenantId);
        freight.setCreatedBy(operator);
        freight.setUpdatedBy(operator);
        return freightRepository.save(freight);
    }

    /**
     * 深挖三十四轮：物流费本体/计费重管线更新面（此前只有直建/模板建，
     * 物流费页签管线编辑无端点）——input 非 null 维度覆盖，阈值类可空参数
     * 以 clearThresholds 显式清；保存前整组复检管线数值（与直建同校验），
     * 父行锁串行化（与分区行替换同锁）。
     */
    @Transactional
    public Freight updateFreight(Long tenantId, Long freightId, Freight input,
                                 boolean clearThresholds, String operator) {
        Freight freight = getLocked(tenantId, freightId);
        if (input.getName() != null && !input.getName().isBlank()) {
            freight.setName(input.getName().trim());
        }
        if (input.getChannelCode() != null && !input.getChannelCode().isBlank()) {
            freight.setChannelCode(input.getChannelCode().trim());
        }
        if (input.getMethod() != null) {
            freight.setMethod(input.getMethod());
        }
        if (input.getUnitSystem() != null) {
            freight.setUnitSystem(input.getUnitSystem());
        }
        freight.setDivisor(input.getDivisor());
        freight.setWeightCarry(input.isWeightCarry());
        if (input.getVolumetricTriggerMode() != null) {
            freight.setVolumetricTriggerMode(input.getVolumetricTriggerMode());
        }
        if (clearThresholds) {
            freight.setVolumetricVolumeThreshold(null);
            freight.setVolumetricMultipleThreshold(null);
            freight.setVolumetricActualThreshold(null);
            freight.setCarryStep(null);
            freight.setMinBillingWeight(null);
            freight.setOverageUnitPrice(null);
            freight.setOverageMaxWeight(null);
        } else {
            if (input.getVolumetricVolumeThreshold() != null) {
                freight.setVolumetricVolumeThreshold(input.getVolumetricVolumeThreshold());
            }
            if (input.getVolumetricMultipleThreshold() != null) {
                freight.setVolumetricMultipleThreshold(input.getVolumetricMultipleThreshold());
            }
            if (input.getVolumetricActualThreshold() != null) {
                freight.setVolumetricActualThreshold(input.getVolumetricActualThreshold());
            }
            if (input.getCarryStep() != null) {
                freight.setCarryStep(input.getCarryStep());
            }
            if (input.getMinBillingWeight() != null) {
                freight.setMinBillingWeight(input.getMinBillingWeight());
            }
            if (input.getOverageUnitPrice() != null) {
                freight.setOverageUnitPrice(input.getOverageUnitPrice());
            }
            if (input.getOverageMaxWeight() != null) {
                freight.setOverageMaxWeight(input.getOverageMaxWeight());
            }
        }
        FreightParamValidator.validatePipelineParams("物流费「" + freight.getName() + "」",
                freight.getDivisor(), freight.getOverageUnitPrice(), freight.getOverageMaxWeight(),
                freight.getVolumetricVolumeThreshold(), freight.getVolumetricMultipleThreshold(),
                freight.getVolumetricActualThreshold(), freight.getCarryStep(),
                freight.getMinBillingWeight());
        freight.setUpdatedBy(operator);
        Freight saved = freightRepository.save(freight);
        auditService.record(tenantId, "EMPLOYEE", operator, "FREIGHT_UPDATED",
                "Freight", String.valueOf(saved.getId()),
                "name=" + saved.getName() + " channelCode=" + saved.getChannelCode());
        return saved;
    }

    /** 替换物流费的分区行快照（物流费内维护分区，不回写分区方案）。 */
    @Transactional
    public SaveOutcome replaceZoneRows(Long tenantId, Long freightId,
                                       List<ZoneSchemeService.RowInput> rows, String operator) {
        // 深挖二十九轮：分区行整表替换先锁物流费父行，防两路删旧写新并集/撞删。
        Freight freight = getLocked(tenantId, freightId);
        // 矩阵三批黑盒：删旧行前整批校验（与分区方案保存同口径）——空分区编码
        // 此前撞库只回通用完整性文案、邮编起止倒置静默落行不参与匹配。
        for (ZoneSchemeService.RowInput input : rows) {
            if (input.zoneCode() == null || input.zoneCode().isBlank()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "分区行分区编码不能为空");
            }
            String zipFrom = blankToNull(input.zipFrom());
            String zipTo = blankToNull(input.zipTo());
            if (input.matchType() == com.fleexspace.billing.freight.domain.ZoneMatchType.RANGE
                    && zipFrom != null && zipTo != null
                    && ZoneMatcher.compareZip(zipFrom, zipTo) > 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "分区行 " + input.zoneCode() + " 邮编起止倒置：" + zipFrom + " > " + zipTo);
            }
        }
        freightRowRepository.deleteByTenantIdAndFreightId(tenantId, freightId);
        int sort = 0;
        for (ZoneSchemeService.RowInput input : rows) {
            FreightZoneRow row = new FreightZoneRow();
            row.setTenantId(tenantId);
            row.setFreightId(freightId);
            row.setZoneCode(input.zoneCode());
            row.setMatchType(input.matchType());
            switch (input.matchType()) {
                case RANGE -> {
                    row.setZipFrom(blankToNull(input.zipFrom()));
                    row.setZipTo(blankToNull(input.zipTo()));
                }
                case PREFIX -> row.setZipFrom(blankToNull(input.zipFrom()));
                case LIST -> row.setListValues(input.listValues());
            }
            row.setSortOrder(sort++);
            row.setCreatedBy(operator);
            row.setUpdatedBy(operator);
            freightRowRepository.save(row);
        }
        freight.setUpdatedBy(operator);
        freightRepository.save(freight);
        // 深挖四十八轮（§149 计价配置审计缺口销项）：分区行整表替换此前零审计。
        auditService.record(tenantId, "EMPLOYEE", operator, "FREIGHT_ZONE_ROWS_REPLACED",
                "Freight", String.valueOf(freightId), "rows=" + rows.size());
        return outcome(freight);
    }

    /** 同步状态：与来源模板逐项比对（计费参数 + 分区行数 + 段表条数），任一不一致即未同步。 */
    @Transactional(readOnly = true)
    public SyncReport syncStatus(Long tenantId, Long freightId) {
        Freight freight = get(tenantId, freightId);
        if (freight.getSourceTemplateId() == null) {
            return new SyncReport(SyncStatus.NO_TEMPLATE, "无来源模板");
        }
        FreightTemplate template = templateRepository.findByTenantIdAndId(tenantId, freight.getSourceTemplateId())
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "来源模板不存在"));
        List<String> diffs = new ArrayList<>();
        if (freight.getMethod() != template.getMethod()) {
            diffs.add("计费方式");
        }
        if (freight.getDivisor() != template.getDivisor()) {
            diffs.add("体积除数");
        }
        if (freight.isWeightCarry() != template.isWeightCarry()) {
            diffs.add("重量进位");
        }
        if (freight.getVolumetricTriggerMode() != template.getVolumetricTriggerMode()
                || !eq(freight.getVolumetricVolumeThreshold(), template.getVolumetricVolumeThreshold())
                || !eq(freight.getVolumetricMultipleThreshold(), template.getVolumetricMultipleThreshold())
                || !eq(freight.getVolumetricActualThreshold(), template.getVolumetricActualThreshold())) {
            diffs.add("体积重触发模式");
        }
        if (!eq(BillingWeights.effectiveCarryStep(freight.isWeightCarry(), freight.getCarryStep()),
                BillingWeights.effectiveCarryStep(template.isWeightCarry(), template.getCarryStep()))) {
            diffs.add("进位步长");
        }
        if (!eq(freight.getMinBillingWeight(), template.getMinBillingWeight())) {
            diffs.add("最低计费重");
        }
        if (freight.getUnitSystem() != template.getUnitSystem()) {
            diffs.add("单位制");
        }
        long templateZones = schemeRowRepository.countByTenantIdAndSchemeId(tenantId, template.getZoneSchemeId());
        long freightZones = freightRowRepository.countByTenantIdAndFreightId(tenantId, freightId);
        if (templateZones != freightZones) {
            diffs.add("分区行 " + freightZones + "≠模板 " + templateZones);
        }
        long templateBands = bandRepository.countByTenantIdAndOwnerTypeAndOwnerId(
                tenantId, FreightBand.OwnerType.TEMPLATE, template.getId());
        long freightBands = bandRepository.countByTenantIdAndOwnerTypeAndOwnerId(
                tenantId, FreightBand.OwnerType.FREIGHT, freightId);
        if (templateBands != freightBands) {
            diffs.add("重量段 " + freightBands + "≠模板 " + templateBands);
        }
        return diffs.isEmpty()
                ? new SyncReport(SyncStatus.SYNCED, "与模板一致")
                : new SyncReport(SyncStatus.OUT_OF_SYNC, "未同步：" + String.join("、", diffs));
    }

    /** 一键同步：以模板当前内容整体覆盖物流费快照（分区行与段表对称处理）。 */
    @Transactional
    public SaveOutcome syncFromTemplate(Long tenantId, Long freightId, String operator) {
        // 深挖二十九轮：整体覆盖快照（分区行+段表+参数）先锁物流费父行串行化。
        Freight freight = getLocked(tenantId, freightId);
        if (freight.getSourceTemplateId() == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "物流费无来源模板，无法同步");
        }
        FreightTemplate template = templateRepository.findByTenantIdAndId(tenantId, freight.getSourceTemplateId())
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "来源模板不存在"));
        freight.setMethod(template.getMethod());
        freight.setUnitSystem(template.getUnitSystem());
        freight.setDivisor(template.getDivisor());
        freight.setWeightCarry(template.isWeightCarry());
        copyPipelineParams(template, freight);
        freight.setSourceZoneSchemeId(template.getZoneSchemeId());
        freight.setOverageUnitPrice(template.getOverageUnitPrice());
        freight.setOverageMaxWeight(template.getOverageMaxWeight());
        freight.setUpdatedBy(operator);
        freight = freightRepository.save(freight);
        freightRowRepository.deleteByTenantIdAndFreightId(tenantId, freightId);
        bandRepository.deleteByTenantIdAndOwnerTypeAndOwnerId(tenantId, FreightBand.OwnerType.FREIGHT, freightId);
        paramRepository.deleteByTenantIdAndOwnerTypeAndOwnerId(tenantId, FreightBand.OwnerType.FREIGHT, freightId);
        // D-45-01：段表与分区参数均有同键唯一约束，派生删除默认排在新行插入
        // 之后冲刷；三类旧快照先统一删除并 flush，再拷贝模板新快照，避免
        // 同段界/同分区同步被误判为重复。分区行无业务唯一键，一并同序处理。
        bandRepository.flush();
        copyZoneRows(tenantId, template.getZoneSchemeId(), freightId, operator);
        copyBands(tenantId, FreightBand.OwnerType.TEMPLATE, template.getId(),
                FreightBand.OwnerType.FREIGHT, freightId, operator);
        copyParams(tenantId, FreightBand.OwnerType.TEMPLATE, template.getId(),
                FreightBand.OwnerType.FREIGHT, freightId, operator);
        // 深挖四十八轮（§149 计价配置审计缺口销项）：模板整体覆盖此前零审计。
        auditService.record(tenantId, "EMPLOYEE", operator, "FREIGHT_SYNCED_FROM_TEMPLATE",
                "Freight", String.valueOf(freightId),
                "templateId=" + template.getId());
        return outcome(freight);
    }

    /** 保存附加费（含窗口/省州表子行）：calcFuel 前置校验（TC-WP08-025）。 */
    @Transactional
    public SaveOutcome saveSurcharge(Long tenantId, FreightSurcharge surcharge,
                                     List<com.fleexspace.billing.freight.domain.SurchargeWindow> windows,
                                     List<com.fleexspace.billing.freight.domain.SurchargeProvinceRate> provinceRates,
                                     String operator) {
        // 深挖二十九轮：锁物流费父行后校验（互斥组模式/calcFuel 前置均为查存量
        // check-then-act）再插入，防两路同查空窗双落冲突附加费。
        Freight freight = getLocked(tenantId, surcharge.getFreightId());
        validateSurcharge(tenantId, freight, surcharge, windows, provinceRates, null);
        surcharge.setTenantId(tenantId);
        surcharge.setCreatedBy(operator);
        surcharge.setUpdatedBy(operator);
        surcharge = surchargeRepository.save(surcharge);
        replaceSurchargeSubRows(tenantId, surcharge.getId(), windows, provinceRates, operator);
        // 深挖十八轮审计完整性：运费定价整包此前零审计，改价无从追责
        auditService.record(tenantId, "EMPLOYEE", operator, "FREIGHT_SURCHARGE_CREATED",
                "Freight", String.valueOf(freight.getId()),
                "新增附加费「" + surcharge.getName() + "」物流费=" + freight.getName());
        return outcome(freight);
    }

    /** 附加费按 id 回读（剩余契约面补齐）：本体 + 窗口 + 省州费率装配，不存在/他租户回 400 明示。 */
    @Transactional(readOnly = true)
    public SurchargeView surchargeView(Long tenantId, Long surchargeId) {
        FreightSurcharge surcharge = surchargeRepository.findByTenantIdAndId(tenantId, surchargeId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "附加费不存在"));
        return new SurchargeView(surcharge,
                windowRepository.findByTenantIdAndSurchargeId(tenantId, surcharge.getId()),
                provinceRateRepository.findByTenantIdAndSurchargeId(tenantId, surcharge.getId()));
    }

    /**
     * 附加费按 id 编辑（剩余契约面补齐，frontend §104 登记）：原地更新不新建，
     * freightId 须与原挂载一致（迁挂异物流费明示拒绝、原行不动）；窗口/省州
     * 子行全量替换；calcFuel 前置校验排除自身（TC-WP08-025 口径不变）；
     * 行锁串行化并发编辑（§131 口径，Locked 命名纳入行锁刷新切面）。
     */
    @Transactional
    public SaveOutcome updateSurcharge(Long tenantId, Long surchargeId, FreightSurcharge input,
                                       List<com.fleexspace.billing.freight.domain.SurchargeWindow> windows,
                                       List<com.fleexspace.billing.freight.domain.SurchargeProvinceRate> provinceRates,
                                       String operator) {
        FreightSurcharge surcharge = surchargeRepository.findByTenantIdAndIdLocked(tenantId, surchargeId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "附加费不存在"));
        if (!surcharge.getFreightId().equals(input.getFreightId())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "附加费「" + surcharge.getName() + "」已挂载物流费不可迁挂，编辑的 freightId 须与原挂载一致");
        }
        // 深挖二十九轮：附加费行锁只串行化同一行编辑；互斥组/calcFuel 校验查的是
        // 同物流费全部附加费，须补锁物流费父行与 saveSurcharge 同锁串行化后再校验，
        // 否则编辑×新增并发仍可双过校验落出模式冲突组。
        Freight freight = getLocked(tenantId, surcharge.getFreightId());
        validateSurcharge(tenantId, freight, input, windows, provinceRates, surchargeId);
        surcharge.setName(input.getName());
        surcharge.setCategory(input.getCategory());
        surcharge.setCalcType(input.getCalcType());
        surcharge.setAmount(input.getAmount());
        surcharge.setRatePct(input.getRatePct());
        surcharge.setPctBase(input.getPctBase());
        surcharge.setConditionType(input.getConditionType());
        surcharge.setResidentialAmount(input.getResidentialAmount());
        surcharge.setCommercialAmount(input.getCommercialAmount());
        surcharge.setCalcFuel(input.isCalcFuel());
        surcharge.setMutexGroup(input.getMutexGroup());
        surcharge.setMutexSeq(input.getMutexSeq());
        surcharge.setMutexMode(input.getMutexMode());
        surcharge.setRateSource(input.getRateSource());
        surcharge.setRateTableId(input.getRateTableId());
        surcharge.setDiscountFactor(input.getDiscountFactor());
        surcharge.setMinBillingWeight(input.getMinBillingWeight());
        surcharge.setSortOrder(input.getSortOrder());
        surcharge.setEnabled(input.isEnabled());
        surcharge.setUpdatedBy(operator);
        surchargeRepository.save(surcharge);
        replaceSurchargeSubRows(tenantId, surcharge.getId(), windows, provinceRates, operator);
        auditService.record(tenantId, "EMPLOYEE", operator, "FREIGHT_SURCHARGE_UPDATED",
                "Freight", String.valueOf(freight.getId()),
                "编辑附加费「" + surcharge.getName() + "」物流费=" + freight.getName());
        return outcome(freight);
    }

    /** 分区参数六字段符号校验（深挖二十三轮）：负值落负运费行；按方式必填不做
     * （参数可先于方式切换预配，缺失时引擎回 OVERWEIGHT 明示）。 */
    private void validateZoneParam(FreightZoneParam param) {
        String owner = "分区参数「" + param.getZoneCode() + "」";
        FreightParamValidator.requireNonNegative(owner, "基础费", param.getBaseFee());
        FreightParamValidator.requireNonNegative(owner, "单价", param.getUnitPrice());
        FreightParamValidator.requireNonNegative(owner, "最低收费", param.getMinCharge());
        FreightParamValidator.requireNonNegative(owner, "首重", param.getFirstWeight());
        FreightParamValidator.requireNonNegative(owner, "首重价", param.getFirstPrice());
        FreightParamValidator.requireNonNegative(owner, "续重单价", param.getContinuedUnitPrice());
    }

    /**
     * 附加费数值矩阵校验（深挖二十三轮，§145 登记）：按 category×calcType×
     * conditionType 必填+非负——此前 PER_WEIGHT amount=null 计费 NPE、FIXED
     * amount=null 静默不收、PERCENT/TAX ratePct=null 静默按 0 落行、负额
     * 冲减应收、EXTERNAL 燃油无表静默 0 且抑制方案级燃油。保险基数死规则：
     * 保险金额无单据录入字段、实扣恒 0，启用保存明示拒绝（停用保存放行，
     * 存量可编辑关闭；枚举与试算路径保留，字段落地后放开）；pctBase 类目
     * 白名单外组合引擎静默按基础运费算，保存期拒绝不静默改义。
     */
    private void validateSurchargeNumbers(Long tenantId, FreightSurcharge s) {
        String owner = "附加费「" + s.getName() + "」";
        FreightSurcharge.Category category = s.getCategory() == null
                ? FreightSurcharge.Category.GENERAL : s.getCategory();
        FreightSurcharge.CalcType calcType = s.getCalcType() == null
                ? FreightSurcharge.CalcType.FIXED : s.getCalcType();
        FreightParamValidator.requireNonNegative(owner, "金额", s.getAmount());
        FreightParamValidator.requireNonNegative(owner, "比例", s.getRatePct());
        FreightParamValidator.requireNonNegative(owner, "住宅额", s.getResidentialAmount());
        FreightParamValidator.requireNonNegative(owner, "商业额", s.getCommercialAmount());
        FreightParamValidator.requireNonNegative(owner, "折扣系数", s.getDiscountFactor());
        FreightParamValidator.requireNonNegative(owner, "最低计费重", s.getMinBillingWeight());
        // 深挖二十七轮：ADDRESS_TYPE 仅 GENERAL 地址定价；FUEL/TAX 引擎忽略地址额
        // 只用比例/费率表，此前存成死配置实扣恒 0 且抑制方案级燃油。
        if (s.getConditionType() == FreightSurcharge.ConditionType.ADDRESS_TYPE
                && category != FreightSurcharge.Category.GENERAL) {
            throw FreightParamValidator.invalid(owner + "地址类型条件仅适用于一般附加费，"
                    + category + " 类目引擎不消费住宅/商业额（死配置），保存拒绝");
        }
        if (s.getConditionType() == FreightSurcharge.ConditionType.ADDRESS_TYPE) {
            FreightParamValidator.requirePresentNonNegative(owner, "住宅额", s.getResidentialAmount());
            FreightParamValidator.requirePresentNonNegative(owner, "商业额", s.getCommercialAmount());
        } else if (category == FreightSurcharge.Category.FUEL
                && s.getRateSource() == FreightSurcharge.RateSource.EXTERNAL) {
            if (s.getRateTableId() == null) {
                throw FreightParamValidator.invalid(owner + "外挂燃油费率表不能为空");
            }
            fuelRateTableRepository.findByTenantIdAndId(tenantId, s.getRateTableId())
                    .orElseThrow(() -> FreightParamValidator.invalid(
                            owner + "外挂燃油费率表不存在: " + s.getRateTableId()));
        } else if (calcType == FreightSurcharge.CalcType.PERCENT
                || category == FreightSurcharge.Category.TAX
                || category == FreightSurcharge.Category.FUEL) {
            FreightParamValidator.requirePresentNonNegative(owner, "比例", s.getRatePct());
        } else {
            FreightParamValidator.requirePresentNonNegative(owner, "金额", s.getAmount());
        }
        if (s.getPctBase() != null) {
            boolean allowed = switch (category) {
                case GENERAL, FUEL -> s.getPctBase() == FreightSurcharge.PercentBase.BASE_FREIGHT
                        || s.getPctBase() == FreightSurcharge.PercentBase.FREIGHT_INCL_SURCHARGES;
                case TAX -> s.getPctBase() == FreightSurcharge.PercentBase.BASE_FREIGHT
                        || s.getPctBase() == FreightSurcharge.PercentBase.FREIGHT_INCL_SURCHARGES_AND_FUEL
                        || s.getPctBase() == FreightSurcharge.PercentBase.INSURED_AMOUNT;
            };
            if (!allowed) {
                throw FreightParamValidator.invalid(owner + "百分比基数与类目不匹配: "
                        + category + "/" + s.getPctBase() + "（引擎将静默按基础运费计，保存拒绝）");
            }
            if (s.getPctBase() == FreightSurcharge.PercentBase.INSURED_AMOUNT && s.isEnabled()) {
                throw FreightParamValidator.invalid(owner
                        + "保险金额基数无单据录入字段、实扣恒为 0，暂禁止保存启用（字段落地后放开）");
            }
        }
    }

    /** 附加费保存/编辑共用校验：子行必填与省州重复、calcFuel 前置（excludeId 为编辑自身，校验时不计）。 */
    private void validateSurcharge(Long tenantId, Freight freight, FreightSurcharge surcharge,
                                   List<com.fleexspace.billing.freight.domain.SurchargeWindow> windows,
                                   List<com.fleexspace.billing.freight.domain.SurchargeProvinceRate> provinceRates,
                                   Long excludeId) {
        validateSurchargeNumbers(tenantId, surcharge);
        // D-20-01 同类排查：生效窗口起止、省州费率的省份/费率均落 NOT NULL 列且无自然
        // 缺省——省略须明示拦截（400），不许直传 null 落库回 500。
        for (var w : windows == null ? List.<com.fleexspace.billing.freight.domain.SurchargeWindow>of() : windows) {
            if (w.getFromDate() == null || w.getToDate() == null) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "附加费「" + surcharge.getName() + "」生效窗口起止日期不能为空");
            }
        }
        java.util.Set<String> seenProvinces = new java.util.HashSet<>();
        for (var r : provinceRates == null ? List.<com.fleexspace.billing.freight.domain.SurchargeProvinceRate>of() : provinceRates) {
            if (r.getProvince() == null || r.getProvince().isBlank() || r.getRatePct() == null) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "附加费「" + surcharge.getName() + "」省州费率的省份与费率不能为空");
            }
            // 请求内省份重复前置拦截（第十九支 DB 兜底 uq_bl_surcharge_province_rate 的
            // 服务层配合）：同省两行计费命中不确定，保存前明示 400，不许落库撞约束回 500。
            // 精确等值口径与 DB 唯一约束及计费命中 String.equals 一致，不做大小写/空白归一。
            // 深挖二十三轮：省州费率负值落负税行，保存期拦截
            FreightParamValidator.requireNonNegative(
                    "附加费「" + surcharge.getName() + "」", "省州费率", r.getRatePct());
            if (!seenProvinces.add(r.getProvince())) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "附加费「" + surcharge.getName() + "」省州费率省份重复: " + r.getProvince()
                                + "（同一附加费下同省州只允许一行费率）");
            }
        }
        // 深挖十四轮：互斥组模式一致性——同物流费同组模式不一致时裁决取首命中项模式，
        // 结果随排序漂移（§137 登记）；保存期明示拦截，组内模式须统一。
        if (surcharge.getMutexGroup() != null && !surcharge.getMutexGroup().isBlank()
                && surcharge.getMutexMode() != null) {
            boolean mismatch = surchargeRepository
                    .findByTenantIdAndFreightIdOrderBySortOrderAsc(tenantId, freight.getId()).stream()
                    .filter(s -> surcharge.getMutexGroup().equals(s.getMutexGroup())
                            && !s.getId().equals(excludeId)
                            && s.getMutexMode() != null)
                    .anyMatch(s -> s.getMutexMode() != surcharge.getMutexMode());
            if (mismatch) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "附加费「" + surcharge.getName() + "」互斥组「" + surcharge.getMutexGroup()
                                + "」内已有不同裁决模式（取大/优先级），同组模式须统一，保存失败");
            }
        }
        if (surcharge.isCalcFuel()) {
            boolean hasFuelRule = surchargeRepository
                    .findByTenantIdAndFreightIdOrderBySortOrderAsc(tenantId, freight.getId()).stream()
                    .anyMatch(s -> s.getCategory() == FreightSurcharge.Category.FUEL && s.isEnabled()
                            && !s.getId().equals(excludeId));
            if (!hasFuelRule) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "附加费勾选了「计算燃油」但物流费「" + freight.getName()
                                + "」尚无燃油附加费规则，保存失败：请先为该物流费添加燃油规则（TC-WP08-025）");
            }
        }
    }

    /** 窗口/省州子行全量替换（保存与按 id 编辑共用）：先删 flush 再写，防唯一约束撞序（D-45-01）。 */
    private void replaceSurchargeSubRows(Long tenantId, Long surchargeId,
                                         List<com.fleexspace.billing.freight.domain.SurchargeWindow> windows,
                                         List<com.fleexspace.billing.freight.domain.SurchargeProvinceRate> provinceRates,
                                         String operator) {
        windowRepository.deleteByTenantIdAndSurchargeId(tenantId, surchargeId);
        provinceRateRepository.deleteByTenantIdAndSurchargeId(tenantId, surchargeId);
        // D-45-01 同族：REST 现恒新建附加费、删除面为空集，但服务层接受既有
        // 附加费时同省州替换也会因 INSERT 先于 DELETE 撞唯一约束；统一先删并
        // flush，再写窗口与省州行。窗口无业务唯一键，一并保持同一替换顺序。
        provinceRateRepository.flush();
        for (var w : windows == null ? List.<com.fleexspace.billing.freight.domain.SurchargeWindow>of() : windows) {
            w.setTenantId(tenantId);
            w.setSurchargeId(surchargeId);
            w.setCreatedBy(operator);
            w.setUpdatedBy(operator);
            windowRepository.save(w);
        }
        for (var r : provinceRates == null ? List.<com.fleexspace.billing.freight.domain.SurchargeProvinceRate>of() : provinceRates) {
            r.setTenantId(tenantId);
            r.setSurchargeId(surchargeId);
            r.setCreatedBy(operator);
            r.setUpdatedBy(operator);
            provinceRateRepository.save(r);
        }
    }

    /** 方案挂载物流费（一个方案可挂多条，一渠道一条；同渠道重复挂载拦截；同一物流费重复挂载亦拦截——
     *  bl_plan_freight 唯一约束 (tenant, plan, freight) 的显式守卫，禁止撞库回 500）。 */
    @Transactional
    public PlanFreight attachToPlan(Long tenantId, Long planId, Long freightId, String operator) {
        // 深挖二十九轮：先锁方案行再查挂载集——同渠道一条是 check-then-act，
        // 无锁两路同查空集双挂同渠道两条物流费。
        PricingPlan plan = planRepository.findByTenantIdAndIdLocked(tenantId, planId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "报价方案不存在"));
        Freight freight = get(tenantId, freightId);
        for (PlanFreight link : planFreightRepository.findByTenantIdAndPlanId(tenantId, planId)) {
            if (link.getFreightId().equals(freightId)) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "方案已挂载物流费「" + freight.getName() + "」，请勿重复挂载");
            }
            Freight other = freightRepository.findByTenantIdAndId(tenantId, link.getFreightId()).orElse(null);
            if (other != null && other.getChannelCode().equals(freight.getChannelCode())
                    && !other.getId().equals(freightId)) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "方案已挂载渠道 " + freight.getChannelCode() + " 的物流费「" + other.getName()
                                + "」，一渠道一条，请先解绑");
            }
        }
        PlanFreight link = new PlanFreight();
        link.setTenantId(tenantId);
        link.setPlanId(plan.getId());
        link.setFreightId(freightId);
        link.setCreatedBy(operator);
        link.setUpdatedBy(operator);
        link = planFreightRepository.save(link);
        auditService.record(tenantId, "EMPLOYEE", operator, "FREIGHT_ATTACHED_TO_PLAN",
                "PricingPlan", String.valueOf(planId),
                "方案挂载物流费「" + freight.getName() + "」渠道=" + freight.getChannelCode());
        return link;
    }

    /**
     * 方案解绑物流费（物流费端点补齐包）：仓储层 deleteByTenantIdAndPlanIdAndFreightId 已有实物，
     * 本方法补服务层入口——方案/物流费不存在与未挂载均明示 400，不静默成功。
     * 返回被解绑的挂载行（删除前快照，供回执呈现）。
     */
    @Transactional
    public PlanFreight detachFromPlan(Long tenantId, Long planId, Long freightId, String operator) {
        // 深挖二十九轮：与 attachToPlan 同锁方案行，解绑×挂载并发不交错出双挂/误删。
        planRepository.findByTenantIdAndIdLocked(tenantId, planId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "报价方案不存在"));
        get(tenantId, freightId);
        PlanFreight link = planFreightRepository.findByTenantIdAndPlanId(tenantId, planId).stream()
                .filter(l -> l.getFreightId().equals(freightId))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "方案未挂载该物流费，无法解绑"));
        planFreightRepository.deleteByTenantIdAndPlanIdAndFreightId(tenantId, planId, freightId);
        auditService.record(tenantId, "EMPLOYEE", operator, "FREIGHT_DETACHED_FROM_PLAN",
                "PricingPlan", String.valueOf(planId), "方案解绑物流费 freightId=" + freightId);
        return link;
    }

    /** 方案已挂载物流费清单（回读面）：方案不存在回 400 明示，不以空列冒充。 */
    @Transactional(readOnly = true)
    public List<PlanFreight> planFreights(Long tenantId, Long planId) {
        planRepository.findByTenantIdAndId(tenantId, planId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "报价方案不存在"));
        return planFreightRepository.findByTenantIdAndPlanId(tenantId, planId);
    }

    /** 物流费列表（回读面，租户维度、按 id 升序）。 */
    @Transactional(readOnly = true)
    public List<Freight> listFreights(Long tenantId) {
        return freightRepository.findByTenantIdOrderByIdAsc(tenantId);
    }

    /** 附加费回读（本体 + 窗口 + 省州费率装配）：物流费不存在回 400 明示（get 口径）。 */
    @Transactional(readOnly = true)
    public List<SurchargeView> surchargesOf(Long tenantId, Long freightId) {
        get(tenantId, freightId);
        List<SurchargeView> views = new ArrayList<>();
        for (FreightSurcharge surcharge : surchargeRepository
                .findByTenantIdAndFreightIdOrderBySortOrderAsc(tenantId, freightId)) {
            views.add(new SurchargeView(surcharge,
                    windowRepository.findByTenantIdAndSurchargeId(tenantId, surcharge.getId()),
                    provinceRateRepository.findByTenantIdAndSurchargeId(tenantId, surcharge.getId())));
        }
        return views;
    }

    /**
     * 分区参数保存（REST 面，物流费端点补齐包）：按 (归属, 分区) upsert——同分区重复保存更新既有行，
     * 不产生重复行（计算面按分区单行读取，重复行会破坏读取口径）；归属（模板/物流费）不存在回 400 明示。
     */
    @Transactional
    public FreightZoneParam saveZoneParam(Long tenantId, FreightBand.OwnerType ownerType, Long ownerId,
                                          FreightZoneParam input, String operator) {
        validateZoneParam(input);
        // 深挖二十九轮：锁 owner 父行（模板/物流费）后 find-or-create——无锁两路
        // 同查无行双建同分区参数行，计算面按单行读取口径被破坏。
        assertParamOwnerLocked(tenantId, ownerType, ownerId);
        FreightZoneParam param = paramRepository
                .findByTenantIdAndOwnerTypeAndOwnerIdAndZoneCode(tenantId, ownerType, ownerId, input.getZoneCode())
                .orElseGet(FreightZoneParam::new);
        param.setTenantId(tenantId);
        param.setOwnerType(ownerType);
        param.setOwnerId(ownerId);
        param.setZoneCode(input.getZoneCode());
        param.setBaseFee(input.getBaseFee());
        param.setUnitPrice(input.getUnitPrice());
        param.setMinCharge(input.getMinCharge());
        param.setFirstWeight(input.getFirstWeight());
        param.setFirstPrice(input.getFirstPrice());
        param.setContinuedUnitPrice(input.getContinuedUnitPrice());
        param.setCreatedBy(operator);
        param.setUpdatedBy(operator);
        return paramRepository.save(param);
    }

    /** 分区参数回读（归属不存在回 400 明示）。 */
    @Transactional(readOnly = true)
    public List<FreightZoneParam> zoneParamsOf(Long tenantId, FreightBand.OwnerType ownerType, Long ownerId) {
        assertParamOwner(tenantId, ownerType, ownerId);
        return paramRepository.findByTenantIdAndOwnerTypeAndOwnerId(tenantId, ownerType, ownerId);
    }

    private void assertParamOwner(Long tenantId, FreightBand.OwnerType ownerType, Long ownerId) {
        switch (ownerType) {
            case TEMPLATE -> templateRepository.findByTenantIdAndId(tenantId, ownerId)
                    .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "运费模板不存在"));
            case FREIGHT -> get(tenantId, ownerId);
        }
    }

    /** 深挖二十九轮：assertParamOwner 的行锁版（写路径用，错误口径不变）。 */
    private void assertParamOwnerLocked(Long tenantId, FreightBand.OwnerType ownerType, Long ownerId) {
        switch (ownerType) {
            case TEMPLATE -> templateRepository.findByTenantIdAndIdLocked(tenantId, ownerId)
                    .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "运费模板不存在"));
            case FREIGHT -> getLocked(tenantId, ownerId);
        }
    }

    @Transactional(readOnly = true)
    public Freight get(Long tenantId, Long freightId) {
        return freightRepository.findByTenantIdAndId(tenantId, freightId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "物流费不存在"));
    }

    /**
     * 深挖二十九轮：锁物流费父行——分区行/段表/分区参数整表替换与附加费
     * check-then-act 的共同串行化点（Locked 命名纳入行锁刷新切面）。
     */
    private Freight getLocked(Long tenantId, Long freightId) {
        return freightRepository.findByTenantIdAndIdLocked(tenantId, freightId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "物流费不存在"));
    }

    private SaveOutcome outcome(Freight freight) {
        List<String> planCodes = planFreightRepository.findByTenantIdAndFreightId(freight.getTenantId(), freight.getId())
                .stream()
                .map(link -> planRepository.findByTenantIdAndId(freight.getTenantId(), link.getPlanId()).orElse(null))
                .filter(p -> p != null)
                .map(PricingPlan::getCode)
                .collect(Collectors.toList());
        return new SaveOutcome(freight, planCodes);
    }

    private void copyZoneRows(Long tenantId, Long schemeId, Long freightId, String operator) {
        if (schemeId == null) {
            return;
        }
        ZoneScheme scheme = schemeRepository.findByTenantIdAndId(tenantId, schemeId).orElse(null);
        if (scheme == null) {
            return;
        }
        for (ZoneRow source : schemeRowRepository.findByTenantIdAndSchemeIdOrderBySortOrderAsc(tenantId, schemeId)) {
            FreightZoneRow row = new FreightZoneRow();
            row.setTenantId(tenantId);
            row.setFreightId(freightId);
            row.setZoneCode(source.getZoneCode());
            row.setZipFrom(source.getZipFrom());
            row.setZipTo(source.getZipTo());
            row.setMatchType(source.getMatchType());
            row.setMatchValues(source.getMatchValues());
            row.setSortOrder(source.getSortOrder());
            row.setCreatedBy(operator);
            row.setUpdatedBy(operator);
            freightRowRepository.save(row);
        }
    }

    /** P0005 计费重管线参数的模板 → 物流费拷贝（触发模式/三阈值/进位步长/最低计费重）。 */
    private static void copyPipelineParams(FreightTemplate template, Freight freight) {
        freight.setVolumetricTriggerMode(template.getVolumetricTriggerMode());
        freight.setVolumetricVolumeThreshold(template.getVolumetricVolumeThreshold());
        freight.setVolumetricMultipleThreshold(template.getVolumetricMultipleThreshold());
        freight.setVolumetricActualThreshold(template.getVolumetricActualThreshold());
        freight.setCarryStep(template.getCarryStep());
        freight.setMinBillingWeight(template.getMinBillingWeight());
    }

    private static boolean eq(java.math.BigDecimal a, java.math.BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private void copyBands(Long tenantId, FreightBand.OwnerType fromType, Long fromId,
                           FreightBand.OwnerType toType, Long toId, String operator) {
        for (FreightBand source : bandRepository.findByTenantIdAndOwnerTypeAndOwnerId(tenantId, fromType, fromId)) {
            FreightBand band = new FreightBand();
            band.setTenantId(tenantId);
            band.setOwnerType(toType);
            band.setOwnerId(toId);
            band.setZoneCode(source.getZoneCode());
            band.setEndWeight(source.getEndWeight());
            band.setPrice(source.getPrice());
            band.setCreatedBy(operator);
            band.setUpdatedBy(operator);
            bandRepository.save(band);
        }
    }

    private void copyParams(Long tenantId, FreightBand.OwnerType fromType, Long fromId,
                            FreightBand.OwnerType toType, Long toId, String operator) {
        for (FreightZoneParam source : paramRepository.findByTenantIdAndOwnerTypeAndOwnerId(tenantId, fromType, fromId)) {
            FreightZoneParam param = new FreightZoneParam();
            param.setTenantId(tenantId);
            param.setOwnerType(toType);
            param.setOwnerId(toId);
            param.setZoneCode(source.getZoneCode());
            param.setBaseFee(source.getBaseFee());
            param.setUnitPrice(source.getUnitPrice());
            param.setMinCharge(source.getMinCharge());
            param.setFirstWeight(source.getFirstWeight());
            param.setFirstPrice(source.getFirstPrice());
            param.setContinuedUnitPrice(source.getContinuedUnitPrice());
            param.setCreatedBy(operator);
            param.setUpdatedBy(operator);
            paramRepository.save(param);
        }
    }

    /** 供段表/参数直写（公式型/首续重参数维护走此入口，段表导入走 BandImportService）。 */
    @Transactional
    public void saveZoneParam(Long tenantId, FreightZoneParam param, String operator) {
        validateZoneParam(param);
        param.setTenantId(tenantId);
        param.setCreatedBy(operator);
        param.setUpdatedBy(operator);
        paramRepository.save(param);
    }

    /**
     * 段表回读（剩余契约面补齐，frontend §104 登记）：模板/物流费同面按分区聚合，
     * 组内按段末重量升序、分区键升序确定性输出；归属不存在/他租户回 400 明示
     * （与分区参数回读同口径），不以空聚合冒充无段。
     */
    @Transactional(readOnly = true)
    public Map<String, List<FreightBand>> bandsOf(Long tenantId, FreightBand.OwnerType type, Long ownerId) {
        assertParamOwner(tenantId, type, ownerId);
        return bandRepository.findByTenantIdAndOwnerTypeAndOwnerId(tenantId, type, ownerId).stream()
                .sorted(java.util.Comparator.comparing(FreightBand::getZoneCode)
                        .thenComparing(FreightBand::getEndWeight))
                .collect(Collectors.groupingBy(FreightBand::getZoneCode,
                        java.util.LinkedHashMap::new, Collectors.toList()));
    }
}
