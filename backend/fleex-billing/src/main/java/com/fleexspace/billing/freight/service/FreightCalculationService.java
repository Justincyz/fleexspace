package com.fleexspace.billing.freight.service;

import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightSurcharge;
import com.fleexspace.billing.freight.domain.FreightZoneParam;
import com.fleexspace.billing.freight.domain.FreightZoneRow;
import com.fleexspace.billing.freight.domain.FuelRateRow;
import com.fleexspace.billing.freight.domain.PlanFreight;
import com.fleexspace.billing.freight.domain.SurchargeProvinceRate;
import com.fleexspace.billing.freight.domain.SurchargeWindow;
import com.fleexspace.billing.freight.repo.FreightBandRepository;
import com.fleexspace.billing.freight.repo.FreightRepository;
import com.fleexspace.billing.freight.repo.FreightSurchargeRepository;
import com.fleexspace.billing.freight.repo.FreightZoneParamRepository;
import com.fleexspace.billing.freight.repo.FreightZoneRowRepository;
import com.fleexspace.billing.freight.repo.PlanFreightRepository;
import com.fleexspace.billing.freight.repo.SurchargeProvinceRateRepository;
import com.fleexspace.billing.freight.repo.SurchargeWindowRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 物流费引擎（规格 §7.4/§7.5）：给定方案与计费事实，按方案挂载的渠道物流费逐包裹算基础运费，
 * 再按「一般附加费 → 互斥裁决 → 燃油 → 税费」时序叠加，产出与费用单行同构的计算行与全程 calc_trace。
 * 试算与实扣同源：试算走同一入口、同一口径（§7.6），本服务无副作用（只读）。
 *
 * <p>口径要点：
 * - 分区三方式（区间/前缀/清单）+ 最具体优先、无范围行不通配（ZoneMatcher，P0005）；未分区 → UNZONED（试算 $0 不拦截、提交落异常在校验层）；
 * - 计费重走物流费级管线（P0005）：触发模式判定取大 → 最低计费重 → 进位步长（BillingWeights#pipeline）；
 *   附加费携带的最低计费重以**金额层裁决胜出项**为准：先按物流费级最低计费重算一遍定胜出项，
 *   胜出项携带值更高时按改写后计费重整体重算（金额层与计费重层互不改写对方结果，规格 §7.4 注）；
 * - 计费方式三选一（P0001）：段总价（含超段续重）/ 公式型 max(基础费 + 单价×计费重, 最低收费) / 首续重；
 * - 燃油基数由费用类型决定：「运费（含附加费）」= 基础运费 + 全部其他附加费（批次 V 实证）；
 *   方案级燃油 % 与附加费式燃油二选一（附加费式优先，避免双重计收）；
 * - 金额逐行 4 位小数 HALF_UP；金额偏差容忍度 0（AGENTS.md §1.4）。
 */
@Service
public class FreightCalculationService {

    public enum Status { OK, NO_FREIGHT, UNZONED, OVERWEIGHT }

    public enum LineKind { FREIGHT, SURCHARGE, FUEL, TAX }

    public record CalcLine(String name, LineKind kind, int qty, BigDecimal unitPrice,
                           BigDecimal amount, String calcTrace) {
    }

    public record ParcelCalc(BigDecimal actualWeight, BigDecimal volumetricWeight, BigDecimal billingWeight,
                             String bandDesc, BigDecimal amount) {
    }

    public record FreightResult(Status status, Freight freight, String zoneCode, List<CalcLine> lines,
                                BigDecimal baseFreight, BigDecimal surchargeTotal, BigDecimal fuelTotal,
                                BigDecimal taxTotal, BigDecimal total, List<ParcelCalc> parcelCalcs,
                                List<String> warnings, String trace) {
        public FreightResult {
            lines = lines == null ? List.of() : List.copyOf(lines);
            parcelCalcs = parcelCalcs == null ? List.of() : List.copyOf(parcelCalcs);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }

        static FreightResult empty(Status status, Freight freight, String zoneCode,
                                   List<String> warnings, String trace) {
            return new FreightResult(status, freight, zoneCode, List.of(), BigDecimal.ZERO, BigDecimal.ZERO,
                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, List.of(), warnings, trace);
        }
    }

    private final PlanFreightRepository planFreightRepository;
    private final FreightRepository freightRepository;
    private final FreightZoneRowRepository zoneRowRepository;
    private final FreightBandRepository bandRepository;
    private final FreightZoneParamRepository paramRepository;
    private final FreightSurchargeRepository surchargeRepository;
    private final SurchargeWindowRepository windowRepository;
    private final SurchargeProvinceRateRepository provinceRateRepository;
    private final FuelRateTableService fuelRateTableService;

    public FreightCalculationService(PlanFreightRepository planFreightRepository,
                                     FreightRepository freightRepository,
                                     FreightZoneRowRepository zoneRowRepository,
                                     FreightBandRepository bandRepository,
                                     FreightZoneParamRepository paramRepository,
                                     FreightSurchargeRepository surchargeRepository,
                                     SurchargeWindowRepository windowRepository,
                                     SurchargeProvinceRateRepository provinceRateRepository,
                                     FuelRateTableService fuelRateTableService) {
        this.planFreightRepository = planFreightRepository;
        this.freightRepository = freightRepository;
        this.zoneRowRepository = zoneRowRepository;
        this.bandRepository = bandRepository;
        this.paramRepository = paramRepository;
        this.surchargeRepository = surchargeRepository;
        this.windowRepository = windowRepository;
        this.provinceRateRepository = provinceRateRepository;
        this.fuelRateTableService = fuelRateTableService;
    }

    /** 方案下与渠道匹配的物流费（一条物流费绑一个渠道）。 */
    @Transactional(readOnly = true)
    public Optional<Freight> findPlanFreight(Long tenantId, PricingPlan plan, String channelCode) {
        for (PlanFreight link : planFreightRepository.findByTenantIdAndPlanId(tenantId, plan.getId())) {
            Optional<Freight> freight = freightRepository.findByTenantIdAndId(tenantId, link.getFreightId());
            if (freight.isPresent() && freight.get().getChannelCode().equals(channelCode)) {
                return freight;
            }
        }
        return Optional.empty();
    }

    @Transactional(readOnly = true)
    public FreightResult calculate(Long tenantId, PricingPlan plan, FreightFacts facts) {
        Optional<Freight> freightOpt = findPlanFreight(tenantId, plan, facts.channelCode());
        if (freightOpt.isEmpty()) {
            return FreightResult.empty(Status.NO_FREIGHT, null, null, List.of(),
                    "方案未挂载渠道 " + facts.channelCode() + " 的物流费，物流费不计");
        }
        Freight freight = freightOpt.get();
        StringBuilder trace = new StringBuilder();
        List<String> warnings = new ArrayList<>();
        // 深挖十四轮：空包裹事实不计费——此前基础运费 0 但固定附加费照收，
        // 无包裹凭空产出附加费行；调用方虽恒造 ≥1 包裹，引擎层守卫防事实缺失误收。
        if (facts.parcels().isEmpty()) {
            warnings.add("无包裹事实，物流费与附加费均不计");
            trace.append("物流费「").append(freight.getName()).append("」无包裹事实，不计费");
            return FreightResult.empty(Status.OK, freight, null, warnings, trace.toString());
        }
        trace.append("物流费「").append(freight.getName()).append("」方式=").append(freight.getMethod())
                .append(" 单位=").append(freight.getUnitSystem()).append(" 除数=").append(freight.getDivisor())
                .append(" 进位=").append(freight.isWeightCarry() ? "开" : "关");
        BigDecimal carryStep = BillingWeights.effectiveCarryStep(freight.isWeightCarry(), freight.getCarryStep());
        trace.append("；计费重管线：触发模式=").append(freight.getVolumetricTriggerMode())
                .append(" 进位步长=").append(carryStep == null ? "不进位" : carryStep.toPlainString())
                .append(freight.getMinBillingWeight() != null
                        ? " 物流费级最低计费重=" + freight.getMinBillingWeight().toPlainString() : "");

        // ① 分区命中（三方式 + 最具体优先；trace 记录命中行、匹配方式与命中值）
        List<ZoneMatcher.RowView> rows = zoneRowRepository
                .findByTenantIdAndFreightIdOrderBySortOrderAsc(tenantId, freight.getId()).stream()
                .map(r -> new ZoneMatcher.RowView(r.getZoneCode(), r.getMatchType(), r.getZipFrom(), r.getZipTo(),
                        r.listValues(), r.getSortOrder()))
                .toList();
        Optional<ZoneMatcher.Match> zoneMatch = ZoneMatcher.matchDetail(rows, facts.destinationZip());
        if (zoneMatch.isEmpty()) {
            warnings.add("未匹配到分区：收件邮编 " + facts.destinationZip() + " 不在物流费分区范围内");
            trace.append("；未匹配到分区，运费 $0（试算不拦截，提交校验落异常）");
            return FreightResult.empty(Status.UNZONED, freight, null, warnings, trace.toString());
        }
        ZoneMatcher.RowView zoneHit = zoneMatch.get().row();
        String zone = zoneHit.zoneCode();
        trace.append("；命中分区 ").append(zone).append("（匹配方式=").append(zoneHit.matchType());
        switch (zoneHit.matchType()) {
            case RANGE -> trace.append("，段 ").append(zoneHit.zipFrom()).append('-').append(zoneHit.zipTo());
            case PREFIX -> trace.append("，前缀 ").append(zoneHit.prefix());
            case LIST -> trace.append("，命中值 ").append(zoneMatch.get().matchedValue());
        }
        trace.append('）');

        // ②③ 计费重管线 + 基础运费 + 一般附加费（含互斥裁决）：
        // 第一遍管线 ② 只用物流费级最低计费重；附加费携带的最低计费重以第一遍金额层裁决的胜出项为准，
        // 若其改写任一包裹计费重则回滚本段 trace、整体重算（规格 §7.4 最低计费重注：两层互不改写对方结果）。
        List<FreightBand> bands = freight.getMethod() == com.fleexspace.billing.freight.domain.FreightMethod.BAND_TOTAL
                ? bandRepository.findByTenantIdAndOwnerTypeAndOwnerIdAndZoneCodeOrderByEndWeightAsc(
                        tenantId, FreightBand.OwnerType.FREIGHT, freight.getId(), zone)
                : List.of();
        FreightZoneParam param = freight.getMethod() == com.fleexspace.billing.freight.domain.FreightMethod.BAND_TOTAL
                ? null
                : paramRepository.findByTenantIdAndOwnerTypeAndOwnerIdAndZoneCode(
                        tenantId, FreightBand.OwnerType.FREIGHT, freight.getId(), zone).orElse(null);
        List<FreightSurcharge> surcharges = surchargeRepository
                .findByTenantIdAndFreightIdOrderBySortOrderAsc(tenantId, freight.getId());
        int segmentMark = trace.length();
        BaseGeneral base = computeBaseAndGeneral(tenantId, freight, zone, bands, param, surcharges, facts,
                freight.getMinBillingWeight(),
                freight.getMinBillingWeight() == null ? null : "物流费级", trace);
        if (base.overweightBw() != null) {
            return overweight(freight, zone, base, warnings, trace);
        }
        BigDecimal surchargeMin = null;
        List<String> surchargeMinNames = new ArrayList<>();
        for (HitSurcharge winner : base.winners()) {
            BigDecimal carried = winner.surcharge().getMinBillingWeight();
            if (carried != null && (surchargeMin == null || carried.compareTo(surchargeMin) > 0)) {
                surchargeMin = carried;
            }
        }
        if (surchargeMin != null) {
            for (HitSurcharge winner : base.winners()) {
                if (surchargeMin.equals(winner.surcharge().getMinBillingWeight())) {
                    surchargeMinNames.add(winner.surcharge().getName());
                }
            }
            BigDecimal effectiveMin = freight.getMinBillingWeight() == null
                    ? surchargeMin : freight.getMinBillingWeight().max(surchargeMin);
            List<BillingWeights.PipelineResult> rewritten = pipelines(freight, facts, effectiveMin);
            boolean changed = false;
            for (int i = 0; i < rewritten.size(); i++) {
                if (rewritten.get(i).billingWeight().compareTo(base.pipes().get(i).billingWeight()) != 0) {
                    changed = true;
                    break;
                }
            }
            if (changed) {
                trace.setLength(segmentMark);
                trace.append("；最低计费重改写：附加费「").append(String.join("、", surchargeMinNames))
                        .append("」携带最低计费重 ").append(surchargeMin.toPlainString())
                        .append(freight.getUnitSystem()).append(" 在管线②生效，计费重与金额按改写后重算（改写前结果作废）");
                base = computeBaseAndGeneral(tenantId, freight, zone, bands, param, surcharges, facts,
                        effectiveMin, "附加费「" + String.join("、", surchargeMinNames) + "」", trace);
                if (base.overweightBw() != null) {
                    return overweight(freight, zone, base, warnings, trace);
                }
            }
        }
        List<ParcelCalc> parcelCalcs = base.parcelCalcs();
        BigDecimal baseFreight = base.baseFreight();
        BigDecimal surchargeTotal = base.surchargeTotal();
        List<CalcLine> lines = base.lines();

        // ④ 燃油（附加费式优先于方案级 %，二选一）
        BigDecimal fuelTotal = BigDecimal.ZERO;
        boolean fuelBySurcharge = false;
        for (FreightSurcharge s : surcharges) {
            if (!s.isEnabled() || s.getCategory() != FreightSurcharge.Category.FUEL) {
                continue;
            }
            fuelBySurcharge = true;
            BigDecimal amount = evalFuel(tenantId, s, facts, baseFreight, surchargeTotal, lines, trace);
            fuelTotal = fuelTotal.add(amount);
        }
        if (!fuelBySurcharge && plan.getFuelPct() != null) {
            BigDecimal amount = pctOf(baseFreight, plan.getFuelPct());
            fuelTotal = amount;
            String t = "方案级燃油 " + plan.getFuelPct().toPlainString() + "% × 基础运费（仅运费口径）"
                    + baseFreight.toPlainString() + " = " + amount.toPlainString();
            lines.add(new CalcLine("燃油附加费", LineKind.FUEL, 1, amount, amount, t));
            trace.append("；").append(t);
        } else if (fuelBySurcharge && plan.getFuelPct() != null) {
            // 深挖十四轮评估：燃油附加费全出窗/外挂缺行时方案级 % 维持抑制（防双收
            // 口径不变，§137 登记），但 trace 须明示本票燃油未实际计收，不误导排查。
            trace.append(fuelTotal.signum() == 0
                    ? "；附加费式燃油本票未实际计收（出窗/无当期费率），方案级燃油 % 仍不计（防双收二选一口径）"
                    : "；方案级燃油与附加费式燃油二选一，采用附加费式，方案级 % 不计");
        }
        fuelTotal = fuelTotal.setScale(4, RoundingMode.HALF_UP);

        // ⑤ 税费类目（附加费家族，D0005）
        BigDecimal taxTotal = BigDecimal.ZERO;
        for (FreightSurcharge s : surcharges) {
            if (!s.isEnabled() || s.getCategory() != FreightSurcharge.Category.TAX) {
                continue;
            }
            BigDecimal amount = evalTax(tenantId, s, facts, baseFreight, surchargeTotal, fuelTotal, lines, trace);
            taxTotal = taxTotal.add(amount);
        }
        taxTotal = taxTotal.setScale(4, RoundingMode.HALF_UP);

        BigDecimal total = baseFreight.add(surchargeTotal).add(fuelTotal).add(taxTotal)
                .setScale(4, RoundingMode.HALF_UP);
        trace.append("；总计=").append(total.toPlainString());
        return new FreightResult(Status.OK, freight, zone, lines, baseFreight, surchargeTotal,
                fuelTotal, taxTotal, total, parcelCalcs, warnings, trace.toString());
    }

    /** 逐包裹跑计费重管线 ①②③（最低计费重为调用方已定的生效值，可空）。 */
    private List<BillingWeights.PipelineResult> pipelines(Freight freight, FreightFacts facts,
                                                          BigDecimal minBillingWeight) {
        List<BillingWeights.PipelineResult> pipes = new ArrayList<>();
        for (FreightFacts.Parcel parcel : facts.parcels()) {
            pipes.add(BillingWeights.pipeline(parcel.actualWeightKg(), parcel.volumeCm3(),
                    freight.getUnitSystem(), freight.getDivisor(), freight.getVolumetricTriggerMode(),
                    freight.getVolumetricVolumeThreshold(), freight.getVolumetricMultipleThreshold(),
                    freight.getVolumetricActualThreshold(), minBillingWeight,
                    freight.isWeightCarry(), freight.getCarryStep()));
        }
        return pipes;
    }

    /** 一遍计算的产出：基础运费 + 一般附加费（互斥裁决后）+ 逐包裹管线与落段；超段时 overweightBw 非空。 */
    private record BaseGeneral(List<BillingWeights.PipelineResult> pipes, List<ParcelCalc> parcelCalcs,
                               BigDecimal baseFreight, BigDecimal surchargeTotal, List<CalcLine> lines,
                               List<HitSurcharge> winners, BigDecimal overweightBw, String missingConfig) {
    }

    private FreightResult overweight(Freight freight, String zone, BaseGeneral base,
                                     List<String> warnings, StringBuilder trace) {
        // 无段表/无分区参数属配置缺失而非超段：警告明示缺什么（QA 第 27 轮实测注记①），
        // 不冒充「超出重量段范围」误导排查方向；状态仍 OVERWEIGHT（提交校验同源拦截口径不变）。
        warnings.add(base.missingConfig() != null ? base.missingConfig()
                : "计费重 " + base.overweightBw().toPlainString() + freight.getUnitSystem()
                        + " 超出物流费重量段范围");
        return new FreightResult(Status.OVERWEIGHT, freight, zone, List.of(), BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                base.parcelCalcs(), warnings, trace.toString());
    }

    /**
     * 一遍：逐包裹管线 trace → 落段/代入公式得基础运费 → 一般附加费求值 → 互斥裁决。
     * 管线 ② 的最低计费重与来源标签由调用方给定（第一遍 = 物流费级；改写重算遍 = 附加费携带）。
     */
    private BaseGeneral computeBaseAndGeneral(Long tenantId, Freight freight, String zone,
                                              List<FreightBand> bands,
                                              FreightZoneParam param, List<FreightSurcharge> surcharges,
                                              FreightFacts facts, BigDecimal minBillingWeight,
                                              String minSourceLabel, StringBuilder trace) {
        List<BillingWeights.PipelineResult> pipes = pipelines(freight, facts, minBillingWeight);
        List<ParcelCalc> parcelCalcs = new ArrayList<>();
        BigDecimal baseFreight = BigDecimal.ZERO;
        BigDecimal totalBillingWeight = BigDecimal.ZERO;
        for (int i = 0; i < facts.parcels().size(); i++) {
            BillingWeights.PipelineResult pipe = pipes.get(i);
            BigDecimal bw = pipe.billingWeight();
            totalBillingWeight = totalBillingWeight.add(bw);
            trace.append("；包裹#").append(i + 1).append(" 管线：实重 ").append(pipe.actual().toPlainString())
                    .append(" 体积重 ").append(pipe.volumetric().toPlainString())
                    .append(" →① ").append(pipe.triggerDesc()).append(" → ").append(pipe.afterTrigger().toPlainString())
                    .append(" →② 最低计费重 ").append(minBillingWeight == null
                            ? "未设" : minBillingWeight.toPlainString() + "（" + minSourceLabel + "）")
                    .append(" → ").append(pipe.afterMin().toPlainString())
                    .append(" →③ 进位步长 ").append(pipe.carryStepApplied() == null
                            ? "不进位" : pipe.carryStepApplied().toPlainString())
                    .append(" → 计费重 ").append(bw.toPlainString());
            ParcelBase parcelBase = parcelBaseFreight(freight, bands, param, bw, trace, i + 1);
            if (parcelBase == null) {
                String missing = missingConfigDesc(freight, zone, bands, param);
                trace.append("；包裹#").append(i + 1).append(" 计费重 ").append(bw.toPlainString())
                        .append(missing != null ? " " + missing : " 超段，无可用段价");
                return new BaseGeneral(pipes, parcelCalcs, BigDecimal.ZERO, BigDecimal.ZERO,
                        new ArrayList<>(), List.of(), bw, missing);
            }
            parcelCalcs.add(new ParcelCalc(pipe.actual(), pipe.volumetric(), bw,
                    parcelBase.desc(), parcelBase.amount()));
            baseFreight = baseFreight.add(parcelBase.amount());
        }
        baseFreight = baseFreight.setScale(4, RoundingMode.HALF_UP);
        List<CalcLine> lines = new ArrayList<>();
        String freightTrace = trace + "；基础运费合计=" + baseFreight.toPlainString();
        lines.add(new CalcLine(freight.getName(), LineKind.FREIGHT, facts.parcels().size(),
                facts.parcels().isEmpty() ? BigDecimal.ZERO : baseFreight, baseFreight, freightTrace));

        // 一般附加费（窗口 → 条件 → 金额），再互斥裁决
        List<HitSurcharge> generalHits = new ArrayList<>();
        for (FreightSurcharge s : surcharges) {
            if (!s.isEnabled() || s.getCategory() != FreightSurcharge.Category.GENERAL) {
                continue;
            }
            HitSurcharge hit = evalGeneralSurcharge(tenantId, s, facts, baseFreight, totalBillingWeight, trace);
            if (hit != null) {
                generalHits.add(hit);
            }
        }
        // PERCENT 型以「基础运费 + 全部非 PERCENT 命中」为基数（FREIGHT_INCL_SURCHARGES 时），须在非 PERCENT 命中定值后重算
        BigDecimal nonPercentSum = generalHits.stream()
                .filter(h -> h.surcharge().getCalcType() != FreightSurcharge.CalcType.PERCENT)
                .map(HitSurcharge::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        List<HitSurcharge> resolvedGeneral = new ArrayList<>();
        for (HitSurcharge h : generalHits) {
            if (h.surcharge().getCalcType() == FreightSurcharge.CalcType.PERCENT
                    && h.surcharge().getPctBase() == FreightSurcharge.PercentBase.FREIGHT_INCL_SURCHARGES) {
                BigDecimal amount = pctOf(baseFreight.add(nonPercentSum), h.surcharge().getRatePct());
                resolvedGeneral.add(new HitSurcharge(h.surcharge(), amount,
                        h.trace() + "（基数=基础运费+全部其他附加费 " + baseFreight.add(nonPercentSum).toPlainString() + "）"));
            } else {
                resolvedGeneral.add(h);
            }
        }
        BigDecimal surchargeTotal = BigDecimal.ZERO;
        List<HitSurcharge> winners = applyMutex(resolvedGeneral, trace);
        for (HitSurcharge winner : winners) {
            surchargeTotal = surchargeTotal.add(winner.amount());
            lines.add(new CalcLine(winner.surcharge().getName(), LineKind.SURCHARGE, 1,
                    winner.amount(), winner.amount(), winner.trace()));
        }
        surchargeTotal = surchargeTotal.setScale(4, RoundingMode.HALF_UP);
        return new BaseGeneral(pipes, parcelCalcs, baseFreight, surchargeTotal, lines, winners, null, null);
    }

    private record ParcelBase(BigDecimal amount, String desc) {
    }

    /**
     * 配置缺失判定（与真超段区分留痕）：段总价无段表 / 公式型无分区参数或单价 /
     * 首续重无分区参数或首重价时返回明示文案；配置齐全而落不进段（真超段）返回 null。
     */
    private String missingConfigDesc(Freight freight, String zone, List<FreightBand> bands,
                                     FreightZoneParam param) {
        return switch (freight.getMethod()) {
            case BAND_TOTAL -> bands.isEmpty()
                    ? "物流费「" + freight.getName() + "」分区 " + zone
                            + " 未配置重量段表（段总价无段表），运费无法计价按 0 计，请先维护段表"
                    : null;
            case FORMULA -> param == null || param.getUnitPrice() == null
                    ? "物流费「" + freight.getName() + "」分区 " + zone
                            + " 未配置公式型分区参数（单价），运费无法计价按 0 计，请先维护分区参数"
                    : null;
            case FIRST_CONTINUED -> param == null || param.getFirstPrice() == null
                    ? "物流费「" + freight.getName() + "」分区 " + zone
                            + " 未配置首续重分区参数（首重价），运费无法计价按 0 计，请先维护分区参数"
                    : null;
        };
    }

    /** 单包裹基础运费：三方式分派；段总价超最大段时走超段续重（配置了才有），否则返回 null 表示超段。 */
    private ParcelBase parcelBaseFreight(Freight freight, List<FreightBand> bands, FreightZoneParam param,
                                         BigDecimal bw, StringBuilder trace, int parcelNo) {
        return switch (freight.getMethod()) {
            case BAND_TOTAL -> {
                Optional<BandMatcher.Hit> hit = BandMatcher.match(bands, bw, freight.getUnitSystem());
                if (hit.isPresent()) {
                    FreightBand band = hit.get().band();
                    String desc = "(" + hit.get().bandStart().toPlainString() + "," + band.getEndWeight().toPlainString()
                            + "]" + freight.getUnitSystem();
                    trace.append("；包裹#").append(parcelNo).append(" 计费重 ").append(bw.toPlainString())
                            .append(" 落段 ").append(desc).append(" 段价 ").append(band.getPrice().toPlainString());
                    if (hit.get().bandStart().signum() == 0 && bw.compareTo(BigDecimal.ONE) < 0
                            && bands.stream().allMatch(b -> b.getEndWeight().compareTo(BigDecimal.ONE) >= 0)) {
                        trace.append("（段表无小于 1").append(freight.getUnitSystem()).append(" 的段，落入首段，TC-WP08-017 明示）");
                    }
                    yield new ParcelBase(band.getPrice().setScale(4, RoundingMode.HALF_UP), desc);
                }
                if (freight.getOverageUnitPrice() != null && !bands.isEmpty()) {
                    FreightBand last = bands.get(bands.size() - 1);
                    boolean within = freight.getOverageMaxWeight() == null
                            || bw.compareTo(freight.getOverageMaxWeight()) <= 0;
                    if (within) {
                        BigDecimal amount = last.getPrice()
                                .add(bw.subtract(last.getEndWeight()).multiply(freight.getOverageUnitPrice()))
                                .setScale(4, RoundingMode.HALF_UP);
                        trace.append("；包裹#").append(parcelNo).append(" 计费重 ").append(bw.toPlainString())
                                .append(" 超最大段 ").append(last.getEndWeight().toPlainString())
                                .append("，续重价 = 段封顶 ").append(last.getPrice().toPlainString())
                                .append(" + 超段 ").append(bw.subtract(last.getEndWeight()).toPlainString())
                                .append(" × ").append(freight.getOverageUnitPrice().toPlainString())
                                .append(" = ").append(amount.toPlainString());
                        yield new ParcelBase(amount, "超段续重（封顶 " + last.getEndWeight().toPlainString() + "）");
                    }
                }
                yield null;
            }
            case FORMULA -> {
                if (param == null || param.getUnitPrice() == null) {
                    yield null;
                }
                BigDecimal baseFee = param.getBaseFee() == null ? BigDecimal.ZERO : param.getBaseFee();
                BigDecimal raw = baseFee.add(param.getUnitPrice().multiply(bw));
                BigDecimal amount = param.getMinCharge() != null && raw.compareTo(param.getMinCharge()) < 0
                        ? param.getMinCharge() : raw;
                amount = amount.setScale(4, RoundingMode.HALF_UP);
                trace.append("；包裹#").append(parcelNo).append(" 公式型 max(基础费 ").append(baseFee.toPlainString())
                        .append(" + 单价 ").append(param.getUnitPrice().toPlainString())
                        .append(" × 计费重 ").append(bw.toPlainString())
                        .append(param.getMinCharge() != null ? "，最低收费 " + param.getMinCharge().toPlainString() : "")
                        .append(") = ").append(amount.toPlainString());
                yield new ParcelBase(amount, "公式型");
            }
            case FIRST_CONTINUED -> {
                if (param == null || param.getFirstPrice() == null) {
                    yield null;
                }
                BigDecimal firstWeight = param.getFirstWeight() == null ? BigDecimal.ZERO : param.getFirstWeight();
                BigDecimal over = bw.subtract(firstWeight).max(BigDecimal.ZERO);
                BigDecimal continued = param.getContinuedUnitPrice() == null ? BigDecimal.ZERO : param.getContinuedUnitPrice();
                BigDecimal amount = param.getFirstPrice().add(continued.multiply(over))
                        .setScale(4, RoundingMode.HALF_UP);
                trace.append("；包裹#").append(parcelNo).append(" 首续重 首重价 ").append(param.getFirstPrice().toPlainString())
                        .append(" + 续重 ").append(over.toPlainString()).append(" × ")
                        .append(continued.toPlainString()).append(" = ").append(amount.toPlainString());
                yield new ParcelBase(amount, "首续重");
            }
        };
    }

    private record HitSurcharge(FreightSurcharge surcharge, BigDecimal amount, String trace) {
    }

    /** 一般附加费求值：窗口 → 条件 → 金额；不命中返回 null 并在总 trace 留痕。 */
    private HitSurcharge evalGeneralSurcharge(Long tenantId, FreightSurcharge s, FreightFacts facts,
                                              BigDecimal baseFreight, BigDecimal totalBillingWeight,
                                              StringBuilder trace) {
        if (!inWindow(tenantId, s, facts.businessDate())) {
            trace.append("；附加费「").append(s.getName()).append("」不在生效窗，不计费");
            return null;
        }
        StringBuilder t = new StringBuilder("附加费「").append(s.getName()).append("」");
        BigDecimal amount;
        switch (s.getConditionType()) {
            case ALL -> {
                amount = generalAmount(s, baseFreight, totalBillingWeight, t);
            }
            case ADDRESS_TYPE -> {
                if (facts.addressType() == null) {
                    trace.append("；附加费「").append(s.getName()).append("」区分商业/住宅但订单无地址类型来源，未计（规格 §7.5）");
                    return null;
                }
                BigDecimal typed = facts.addressType() == FreightFacts.AddressType.RESIDENTIAL
                        ? s.getResidentialAmount() : s.getCommercialAmount();
                amount = typed == null ? BigDecimal.ZERO : typed;
                t.append(" 地址类型=").append(facts.addressType()).append(" 定价 ").append(amount.toPlainString());
            }
            default -> {
                return null;
            }
        }
        if (amount == null) {
            return null;
        }
        amount = amount.setScale(4, RoundingMode.HALF_UP);
        t.append(" 金额=").append(amount.toPlainString());
        return new HitSurcharge(s, amount, t.toString());
    }

    private BigDecimal generalAmount(FreightSurcharge s, BigDecimal baseFreight,
                                     BigDecimal totalBillingWeight, StringBuilder t) {
        return switch (s.getCalcType()) {
            case FIXED -> {
                t.append(" 固定金额/票 ").append(s.getAmount());
                yield s.getAmount();
            }
            case PER_WEIGHT -> {
                BigDecimal a = s.getAmount().multiply(totalBillingWeight);
                t.append(" 按重量 ").append(s.getAmount()).append(" × 计费重合计 ")
                        .append(totalBillingWeight.toPlainString()).append(" = ").append(a.toPlainString());
                yield a;
            }
            case PERCENT -> {
                // FREIGHT_INCL_SURCHARGES 基数在互斥裁决前由调用方重算（见 calculate ③）；此处先按基础运费占位
                BigDecimal a = pctOf(baseFreight, s.getRatePct());
                t.append(" 按比例 ").append(s.getRatePct()).append("% × ").append(baseFreight.toPlainString());
                yield a;
            }
        };
    }

    /** 互斥裁决：组内只留胜出项，被裁项在总 trace 留痕（项名、金额、裁决原因）；未入组照常。 */
    private List<HitSurcharge> applyMutex(List<HitSurcharge> hits, StringBuilder trace) {
        Map<String, List<HitSurcharge>> groups = new LinkedHashMap<>();
        List<HitSurcharge> winners = new ArrayList<>();
        for (HitSurcharge h : hits) {
            if (h.surcharge().getMutexGroup() == null || h.surcharge().getMutexGroup().isBlank()) {
                winners.add(h);
            } else {
                groups.computeIfAbsent(h.surcharge().getMutexGroup(), k -> new ArrayList<>()).add(h);
            }
        }
        for (Map.Entry<String, List<HitSurcharge>> e : groups.entrySet()) {
            List<HitSurcharge> group = e.getValue();
            if (group.size() == 1) {
                winners.add(group.get(0));
                continue;
            }
            FreightSurcharge.MutexMode mode = group.get(0).surcharge().getMutexMode();
            HitSurcharge winner;
            if (mode == FreightSurcharge.MutexMode.PRIORITY) {
                winner = group.stream()
                        .min(Comparator.comparing(h -> h.surcharge().getMutexSeq() == null
                                ? Integer.MAX_VALUE : h.surcharge().getMutexSeq()))
                        .orElseThrow();
            } else {
                winner = group.stream()
                        .max(Comparator.comparing(HitSurcharge::amount)
                                .thenComparing(h -> h.surcharge().getMutexSeq() == null
                                        ? Integer.MAX_VALUE : h.surcharge().getMutexSeq(),
                                        Comparator.reverseOrder()))
                        .orElseThrow();
            }
            winners.add(winner);
            for (HitSurcharge loser : group) {
                if (loser != winner) {
                    trace.append("；互斥组「").append(e.getKey()).append("」裁掉「")
                            .append(loser.surcharge().getName()).append("」金额 ")
                            .append(loser.amount().toPlainString()).append("，裁决原因=")
                            .append(mode == FreightSurcharge.MutexMode.PRIORITY ? "互斥优先级（序号最小者胜出）" : "互斥取大")
                            .append("，胜出「").append(winner.surcharge().getName()).append("」");
                }
            }
        }
        winners.sort(Comparator.comparingInt(h -> h.surcharge().getSortOrder()));
        return winners;
    }

    /** 燃油求值：费率（固定/外挂×折扣）× 基数（仅运费 / 运费+全部附加费）；命中才落行并返回金额。 */
    private BigDecimal evalFuel(Long tenantId, FreightSurcharge s, FreightFacts facts,
                                BigDecimal baseFreight, BigDecimal surchargeTotal,
                                List<CalcLine> lines, StringBuilder trace) {
        if (!inWindow(tenantId, s, facts.businessDate())) {
            trace.append("；燃油「").append(s.getName()).append("」不在生效窗，不计费");
            return BigDecimal.ZERO;
        }
        BigDecimal ratePct;
        String rateDesc;
        if (s.getRateSource() == FreightSurcharge.RateSource.EXTERNAL) {
            Optional<FuelRateRow> row = fuelRateTableService.rateFor(tenantId, s.getRateTableId(), facts.businessDate());
            if (row.isEmpty()) {
                trace.append("；燃油「").append(s.getName()).append("」外挂费率表无当期行，不计费");
                return BigDecimal.ZERO;
            }
            BigDecimal discount = s.getDiscountFactor() == null ? BigDecimal.ONE : s.getDiscountFactor();
            ratePct = row.get().getRatePct().multiply(discount);
            rateDesc = "外挂费率 " + row.get().getRatePct().toPlainString() + "% × 折扣 "
                    + discount.toPlainString() + " = " + ratePct.toPlainString() + "%（快照）";
        } else {
            ratePct = s.getRatePct() == null ? BigDecimal.ZERO : s.getRatePct();
            rateDesc = "固定费率 " + ratePct.toPlainString() + "%";
        }
        BigDecimal base = s.getPctBase() == FreightSurcharge.PercentBase.FREIGHT_INCL_SURCHARGES
                ? baseFreight.add(surchargeTotal) : baseFreight;
        BigDecimal amount = pctOf(base, ratePct);
        String t = "燃油「" + s.getName() + "」" + rateDesc + " × 基数 "
                + (s.getPctBase() == FreightSurcharge.PercentBase.FREIGHT_INCL_SURCHARGES
                        ? "运费（含附加费）" : "仅运费") + " " + base.toPlainString() + " = " + amount.toPlainString();
        lines.add(new CalcLine(s.getName(), LineKind.FUEL, 1, amount, amount, t));
        trace.append("；").append(t);
        return amount;
    }

    /** 税费求值：百分比 / 百分比+省州；三基数互不串扰；省州未命中回退默认比例并留痕。 */
    private BigDecimal evalTax(Long tenantId, FreightSurcharge s, FreightFacts facts,
                               BigDecimal baseFreight, BigDecimal surchargeTotal, BigDecimal fuelTotal,
                               List<CalcLine> lines, StringBuilder trace) {
        if (!inWindow(tenantId, s, facts.businessDate())) {
            trace.append("；税费「").append(s.getName()).append("」不在生效窗，不计费");
            return BigDecimal.ZERO;
        }
        BigDecimal ratePct = s.getRatePct() == null ? BigDecimal.ZERO : s.getRatePct();
        String rateDesc = "比例 " + ratePct.toPlainString() + "%";
        List<SurchargeProvinceRate> provinceRates = provinceRateRepository
                .findByTenantIdAndSurchargeId(tenantId, s.getId());
        if (!provinceRates.isEmpty()) {
            Optional<SurchargeProvinceRate> hit = provinceRates.stream()
                    .filter(r -> r.getProvince().equals(facts.destinationState()))
                    .findFirst();
            if (hit.isPresent()) {
                ratePct = hit.get().getRatePct();
                rateDesc = "省州「" + facts.destinationState() + "」比例 " + ratePct.toPlainString() + "%";
            } else {
                rateDesc = "省州「" + facts.destinationState() + "」不在省州表，回退默认比例 "
                        + ratePct.toPlainString() + "%（TC-WP08-041 留痕，不静默按 0 或最高档）";
            }
        }
        BigDecimal base;
        String baseDesc;
        if (s.getPctBase() == FreightSurcharge.PercentBase.INSURED_AMOUNT) {
            base = facts.insuredAmount();
            baseDesc = "保险金额";
        } else if (s.getPctBase() == FreightSurcharge.PercentBase.FREIGHT_INCL_SURCHARGES_AND_FUEL) {
            base = baseFreight.add(surchargeTotal).add(fuelTotal);
            baseDesc = "运费（含附加费+燃油）";
        } else {
            base = baseFreight;
            baseDesc = "基础运费";
        }
        BigDecimal amount = pctOf(base, ratePct);
        String t = "税费「" + s.getName() + "」" + rateDesc + " × 基数 " + baseDesc + " "
                + base.toPlainString() + " = " + amount.toPlainString();
        if (s.getPctBase() == FreightSurcharge.PercentBase.INSURED_AMOUNT
                && base.signum() == 0) {
            // 深挖三十三轮保险 D0005 评估落地：真实单据无保险金额录入
            // 字段（仅试算面可录），存量启用本基数时实扣恒 0——trace
            // 明示原因不静默（异常必有落点）；真接线口径待 Justin 定
            // （订单保险金额字段 vs 申报价聚合，后者申报价为报关口径、
            // 币种未定，聚合会静默改变计费，不擅自接）。
            t += "（保险金额为 0：真实单据无录入字段，本基数实扣恒 0，"
                    + "配置面已拦截新启用，见 backend/README §153）";
        }
        lines.add(new CalcLine(s.getName(), LineKind.TAX, 1, amount, amount, t));
        trace.append("；").append(t);
        return amount;
    }

    private boolean inWindow(Long tenantId, FreightSurcharge s, LocalDate billingDate) {
        List<SurchargeWindow> windows = windowRepository.findByTenantIdAndSurchargeId(tenantId, s.getId());
        if (windows.isEmpty()) {
            return true;
        }
        LocalDate date = billingDate == null ? LocalDate.now() : billingDate;
        return windows.stream().anyMatch(w -> w.contains(date));
    }


    private static BigDecimal pctOf(BigDecimal base, BigDecimal ratePct) {
        if (ratePct == null) {
            return BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        }
        return base.multiply(ratePct).divide(new BigDecimal("100"), 4, RoundingMode.HALF_UP);
    }

}
