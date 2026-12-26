package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightSurcharge;
import com.fleexspace.billing.freight.domain.FreightTemplate;
import com.fleexspace.billing.freight.domain.FreightZoneParam;
import com.fleexspace.billing.freight.domain.SurchargeProvinceRate;
import com.fleexspace.billing.freight.domain.SurchargeWindow;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.domain.ZoneRow;
import com.fleexspace.billing.freight.service.BandImportService;
import com.fleexspace.billing.freight.service.FreightFacts;
import com.fleexspace.billing.freight.service.FreightService;
import com.fleexspace.billing.freight.service.FreightTemplateService;
import com.fleexspace.billing.freight.service.FuelRateTableService;
import com.fleexspace.billing.freight.service.ZoneSchemeService;
import com.fleexspace.billing.freight.service.BillingTrialService;
import com.fleexspace.billing.service.FeeFacts;
import com.fleexspace.common.api.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * OMP：物流费引擎配置面（WP-08 服务层，WP-10 契约轮次落 REST）——分区方案 / 运费模板 /
 * 物流费（快照）/ 段表导入 / 附加费 / 外挂燃油费率表 / 费用试算。
 * 模板→物流费为快照口径：改模板不传播，同步状态与一键同步走 FreightService；
 * 段表重导入须 overwriteConfirmed（服务层 CONFIRMATION_REQUIRED 拦截未确认覆盖）。
 */
@RestController
@RequestMapping("/api/omp/freight")
public class FreightController {

    private final ZoneSchemeService zoneSchemeService;
    private final FreightTemplateService templateService;
    private final FreightService freightService;
    private final BandImportService bandImportService;
    private final FuelRateTableService fuelRateTableService;
    private final BillingTrialService trialService;
    private final OmpActorResolver actorResolver;

    public FreightController(ZoneSchemeService zoneSchemeService, FreightTemplateService templateService,
                             FreightService freightService, BandImportService bandImportService,
                             FuelRateTableService fuelRateTableService, BillingTrialService trialService, OmpActorResolver actorResolver) {
        this.zoneSchemeService = zoneSchemeService;
        this.templateService = templateService;
        this.freightService = freightService;
        this.bandImportService = bandImportService;
        this.fuelRateTableService = fuelRateTableService;
        this.trialService = trialService;
        this.actorResolver = actorResolver;
    }

    // ---------------------------------------------------------- 分区方案

    /** 分区行请求（P0005 三方式）：RANGE 用 zipFrom/zipTo；PREFIX 时 zipFrom = 前缀；LIST 时 listValues = 邮编枚举。 */
    public record ZoneRowRequest(String zoneCode, String zipFrom, String zipTo,
                                 com.fleexspace.billing.freight.domain.ZoneMatchType matchType,
                                 List<String> listValues) {
    }

    public record SaveZoneSchemeRequest(Long schemeId, @NotBlank(message = "分区方案名称不能为空") String name, String country,
                                        List<ZoneRowRequest> rows) {
    }

    /** 分区方案列表（契约缺口三面，frontend §103）：租户维度、id 升序。 */
    @GetMapping("/zone-schemes")
    public ApiResponse<List<com.fleexspace.billing.freight.domain.ZoneScheme>> listZoneSchemes(
            @RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(zoneSchemeService.listSchemes(tenantId));
    }

    @PostMapping("/zone-schemes")
    public ApiResponse<ZoneSchemeService.SaveResult> saveZoneScheme(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                    @RequestHeader(value = "Authorization", required = false) String authorization,
                                                                    @Valid @RequestBody SaveZoneSchemeRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(zoneSchemeService.saveScheme(tenantId, req.schemeId(), req.name(), req.country(),
                toRowInputs(req.rows()), operator));
    }

    @PostMapping("/zone-schemes/quick-import")
    public ApiResponse<ZoneSchemeService.SaveResult> quickImportZoneScheme(
            @RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @Valid @RequestBody SaveZoneSchemeRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(zoneSchemeService.quickImport(tenantId, req.schemeId(), req.name(), req.country(),
                req.rows() == null ? "" : req.rows().stream()
                        .map(r -> r.zoneCode() + "," + nz(r.zipFrom()) + "," + nz(r.zipTo()))
                        .reduce((a, b) -> a + "\n" + b).orElse(""),
                operator));
    }

    @GetMapping("/zone-schemes/{id}/rows")
    public ApiResponse<List<ZoneRow>> zoneRows(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(zoneSchemeService.rows(tenantId, id));
    }

    // ---------------------------------------------------------- 运费模板

    public record SaveTemplateRequest(Long templateId, @NotBlank(message = "模板名称不能为空") String name, FreightMethod method,
                                      WeightUnit unitSystem, Integer divisor, boolean weightCarry,
                                      Long zoneSchemeId, BigDecimal overageUnitPrice,
                                      BigDecimal overageMaxWeight,
                                      com.fleexspace.billing.freight.domain.VolumetricTriggerMode volumetricTriggerMode,
                                      BigDecimal volumetricVolumeThreshold, BigDecimal volumetricMultipleThreshold,
                                      BigDecimal volumetricActualThreshold,
                                      BigDecimal carryStep, BigDecimal minBillingWeight) {
    }

    /** 运费模板列表（契约缺口三面，frontend §103）：租户维度、id 升序。 */
    @GetMapping("/templates")
    public ApiResponse<List<FreightTemplate>> listTemplates(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(templateService.listTemplates(tenantId));
    }

    @PostMapping("/templates")
    public ApiResponse<FreightTemplate> saveTemplate(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @RequestHeader(value = "Authorization", required = false) String authorization,
                                                     @Valid @RequestBody SaveTemplateRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        FreightTemplateService.TemplateInput input = new FreightTemplateService.TemplateInput(
                req.name(), req.method(), req.unitSystem(), req.divisor(), req.weightCarry(),
                req.zoneSchemeId(), req.overageUnitPrice(), req.overageMaxWeight(),
                req.volumetricTriggerMode(), req.volumetricVolumeThreshold(), req.volumetricMultipleThreshold(),
                req.volumetricActualThreshold(), req.carryStep(), req.minBillingWeight());
        return ApiResponse.ok(templateService.save(tenantId, req.templateId(), input, operator));
    }

    @GetMapping("/templates/{id}")
    public ApiResponse<FreightTemplate> getTemplate(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                    @PathVariable Long id) {
        return ApiResponse.ok(templateService.get(tenantId, id));
    }

    // ---------------------------------------------------------- 物流费

    public record CreateFromTemplateRequest(@NotNull(message = "模板不能为空") Long templateId, @NotBlank(message = "物流费名称不能为空") String name,
                                            @NotBlank(message = "渠道编码不能为空") String channelCode) {
    }

    public record CreateFreightRequest(@NotBlank(message = "物流费名称不能为空") String name, @NotBlank(message = "渠道编码不能为空") String channelCode,
                                       FreightMethod method, WeightUnit unitSystem,
                                       Integer divisor, Boolean weightCarry, BigDecimal overageUnitPrice,
                                       BigDecimal overageMaxWeight,
                                       com.fleexspace.billing.freight.domain.VolumetricTriggerMode volumetricTriggerMode,
                                       BigDecimal volumetricVolumeThreshold, BigDecimal volumetricMultipleThreshold,
                                       BigDecimal volumetricActualThreshold,
                                       BigDecimal carryStep, BigDecimal minBillingWeight) {
    }

    @PostMapping("/freights/from-template")
    public ApiResponse<Freight> createFromTemplate(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                   @RequestHeader(value = "Authorization", required = false) String authorization,
                                                   @Valid @RequestBody CreateFromTemplateRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(freightService.createFromTemplate(tenantId, req.templateId(), req.name(),
                req.channelCode(), operator));
    }

    @PostMapping("/freights")
    public ApiResponse<Freight> createDirect(@RequestHeader("X-Tenant-Id") Long tenantId,
                                             @RequestHeader(value = "Authorization", required = false) String authorization,
                                             @Valid @RequestBody CreateFreightRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        Freight freight = new Freight();
        freight.setName(req.name());
        freight.setChannelCode(req.channelCode());
        if (req.method() != null) {
            freight.setMethod(req.method());
        }
        if (req.unitSystem() != null) {
            freight.setUnitSystem(req.unitSystem());
        }
        if (req.divisor() != null) {
            freight.setDivisor(req.divisor());
        }
        if (req.weightCarry() != null) {
            freight.setWeightCarry(req.weightCarry());
        }
        freight.setOverageUnitPrice(req.overageUnitPrice());
        freight.setOverageMaxWeight(req.overageMaxWeight());
        if (req.volumetricTriggerMode() != null) {
            freight.setVolumetricTriggerMode(req.volumetricTriggerMode());
        }
        freight.setVolumetricVolumeThreshold(req.volumetricVolumeThreshold());
        freight.setVolumetricMultipleThreshold(req.volumetricMultipleThreshold());
        freight.setVolumetricActualThreshold(req.volumetricActualThreshold());
        freight.setCarryStep(req.carryStep());
        freight.setMinBillingWeight(req.minBillingWeight());
        return ApiResponse.ok(freightService.createDirect(tenantId, freight, operator));
    }

    /** 物流费列表（QA B6 注记小项：此前无列表端点，场景只能凭回执 id 逐个回读）。 */
    @GetMapping("/freights")
    public ApiResponse<List<Freight>> listFreights(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(freightService.listFreights(tenantId));
    }

    public record UpdateFreightRequest(String name, String channelCode, FreightMethod method,
                                       WeightUnit unitSystem, Integer divisor, Boolean weightCarry,
                                       BigDecimal overageUnitPrice, BigDecimal overageMaxWeight,
                                       com.fleexspace.billing.freight.domain.VolumetricTriggerMode volumetricTriggerMode,
                                       BigDecimal volumetricVolumeThreshold,
                                       BigDecimal volumetricMultipleThreshold,
                                       BigDecimal volumetricActualThreshold,
                                       BigDecimal carryStep, BigDecimal minBillingWeight,
                                       Boolean clearThresholds) {
    }

    /**
     * 深挖三十四轮：物流费本体/计费重管线更新（null 维度不变，阈值清零须
     * clearThresholds 显式；divisor/weightCarry 原语以现值回填防省略误改）。
     */
    @PostMapping("/freights/{id}")
    public ApiResponse<Freight> updateFreight(@RequestHeader("X-Tenant-Id") Long tenantId,
                                              @RequestHeader(value = "Authorization", required = false) String authorization,
                                              @PathVariable Long id,
                                              @Valid @RequestBody UpdateFreightRequest req) {
        Freight current = freightService.get(tenantId, id);
        Freight input = new Freight();
        input.setName(req.name());
        input.setChannelCode(req.channelCode());
        input.setMethod(req.method());
        input.setUnitSystem(req.unitSystem());
        input.setDivisor(req.divisor() == null ? current.getDivisor() : req.divisor());
        input.setWeightCarry(req.weightCarry() == null ? current.isWeightCarry() : req.weightCarry());
        input.setOverageUnitPrice(req.overageUnitPrice());
        input.setOverageMaxWeight(req.overageMaxWeight());
        input.setVolumetricTriggerMode(req.volumetricTriggerMode());
        input.setVolumetricVolumeThreshold(req.volumetricVolumeThreshold());
        input.setVolumetricMultipleThreshold(req.volumetricMultipleThreshold());
        input.setVolumetricActualThreshold(req.volumetricActualThreshold());
        input.setCarryStep(req.carryStep());
        input.setMinBillingWeight(req.minBillingWeight());
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(freightService.updateFreight(tenantId, id, input,
                Boolean.TRUE.equals(req.clearThresholds()), operator));
    }

    @GetMapping("/freights/{id}")
    public ApiResponse<Freight> getFreight(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(freightService.get(tenantId, id));
    }

    /** 附加费回读（QA B6 注记小项：此前保存回执为唯一确认面）：本体 + 生效窗口 + 省州费率装配。 */
    @GetMapping("/freights/{id}/surcharges")
    public ApiResponse<List<FreightService.SurchargeView>> freightSurcharges(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(freightService.surchargesOf(tenantId, id));
    }

    @PostMapping("/freights/{id}/zone-rows")
    public ApiResponse<FreightService.SaveOutcome> replaceZoneRows(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                   @RequestHeader(value = "Authorization", required = false) String authorization,
                                                                   @PathVariable Long id,
                                                                   @Valid @RequestBody List<ZoneRowRequest> rows) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(freightService.replaceZoneRows(tenantId, id, toRowInputs(rows), operator));
    }

    @GetMapping("/freights/{id}/sync-status")
    public ApiResponse<FreightService.SyncReport> syncStatus(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                             @PathVariable Long id) {
        return ApiResponse.ok(freightService.syncStatus(tenantId, id));
    }

    @PostMapping("/freights/{id}/sync-from-template")
    public ApiResponse<FreightService.SaveOutcome> syncFromTemplate(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                    @RequestHeader(value = "Authorization", required = false) String authorization,
                                                                    @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(freightService.syncFromTemplate(tenantId, id, operator));
    }

    @GetMapping("/freights/{id}/bands")
    public ApiResponse<Map<String, List<FreightBand>>> freightBands(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                    @PathVariable Long id) {
        return ApiResponse.ok(freightService.bandsOf(tenantId, FreightBand.OwnerType.FREIGHT, id));
    }

    /** 模板段表回读（剩余契约面补齐，frontend §104 登记）：与物流费段表面同形，模板不存在回 400 明示。 */
    @GetMapping("/templates/{id}/bands")
    public ApiResponse<Map<String, List<FreightBand>>> templateBands(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                     @PathVariable Long id) {
        return ApiResponse.ok(freightService.bandsOf(tenantId, FreightBand.OwnerType.TEMPLATE, id));
    }

    // ---------------------------------------------------------- 分区参数（公式型 / 首续重，QA B6 缺口②）

    /**
     * 分区参数请求（规格 §7.4 P0001）：公式型用 baseFee（B）/ unitPrice（P）/ minCharge（M）；
     * 首续重用 firstWeight（F0）/ firstPrice / continuedUnitPrice。按分区 upsert，同分区重复保存更新既有行。
     */
    public record ZoneParamRequest(@NotBlank(message = "分区编码不能为空") String zoneCode, BigDecimal baseFee, BigDecimal unitPrice,
                                   BigDecimal minCharge, BigDecimal firstWeight, BigDecimal firstPrice,
                                   BigDecimal continuedUnitPrice) {
    }

    @PostMapping("/templates/{id}/zone-params")
    public ApiResponse<FreightZoneParam> saveTemplateZoneParam(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                               @RequestHeader(value = "Authorization", required = false) String authorization,
                                                               @PathVariable Long id,
                                                               @Valid @RequestBody ZoneParamRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(freightService.saveZoneParam(tenantId, FreightBand.OwnerType.TEMPLATE, id,
                toZoneParam(req), operator));
    }

    @GetMapping("/templates/{id}/zone-params")
    public ApiResponse<List<FreightZoneParam>> templateZoneParams(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                  @PathVariable Long id) {
        return ApiResponse.ok(freightService.zoneParamsOf(tenantId, FreightBand.OwnerType.TEMPLATE, id));
    }

    @PostMapping("/freights/{id}/zone-params")
    public ApiResponse<FreightZoneParam> saveFreightZoneParam(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                              @RequestHeader(value = "Authorization", required = false) String authorization,
                                                              @PathVariable Long id,
                                                              @Valid @RequestBody ZoneParamRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(freightService.saveZoneParam(tenantId, FreightBand.OwnerType.FREIGHT, id,
                toZoneParam(req), operator));
    }

    @GetMapping("/freights/{id}/zone-params")
    public ApiResponse<List<FreightZoneParam>> freightZoneParams(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                 @PathVariable Long id) {
        return ApiResponse.ok(freightService.zoneParamsOf(tenantId, FreightBand.OwnerType.FREIGHT, id));
    }

    private FreightZoneParam toZoneParam(ZoneParamRequest req) {
        FreightZoneParam param = new FreightZoneParam();
        param.setZoneCode(req.zoneCode());
        param.setBaseFee(req.baseFee());
        param.setUnitPrice(req.unitPrice());
        param.setMinCharge(req.minCharge());
        param.setFirstWeight(req.firstWeight());
        param.setFirstPrice(req.firstPrice());
        param.setContinuedUnitPrice(req.continuedUnitPrice());
        return param;
    }

    // ---------------------------------------------------------- 段表导入

    public record BandRowRequest(int rowNo, @NotNull(message = "截止重量不能为空") BigDecimal endWeight, BandImportService.RowUnit unit,
                                 Map<String, BigDecimal> priceByZone) {
    }

    public record ImportBandsRequest(@NotNull(message = "目标重量单位不能为空") WeightUnit targetUnit, boolean overwriteConfirmed,
                                     @NotNull(message = "段行不能为空") @Valid List<BandRowRequest> rows) {
    }

    @PostMapping("/freights/{id}/bands/import")
    public ApiResponse<BandImportService.ImportResult> importFreightBands(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                          @RequestHeader(value = "Authorization", required = false) String authorization,
                                                                          @PathVariable Long id,
                                                                          @Valid @RequestBody ImportBandsRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(bandImportService.importBands(tenantId, FreightBand.OwnerType.FREIGHT, id,
                req.targetUnit(), toImportRows(req), req.overwriteConfirmed(), operator));
    }

    @PostMapping("/templates/{id}/bands/import")
    public ApiResponse<BandImportService.ImportResult> importTemplateBands(
            @RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
            @Valid @RequestBody ImportBandsRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(bandImportService.importBands(tenantId, FreightBand.OwnerType.TEMPLATE, id,
                req.targetUnit(), toImportRows(req), req.overwriteConfirmed(), operator));
    }

    // ---------------------------------------------------------- 附加费

    public record SurchargeWindowRequest(LocalDate fromDate, LocalDate toDate) {
    }

    public record ProvinceRateRequest(String province, BigDecimal ratePct) {
    }

    public record SaveSurchargeRequest(@NotNull(message = "物流费不能为空") Long freightId, @NotBlank(message = "附加费名称不能为空") String name,
                                       FreightSurcharge.Category category, FreightSurcharge.CalcType calcType,
                                       BigDecimal amount, BigDecimal ratePct, FreightSurcharge.PercentBase pctBase,
                                       FreightSurcharge.ConditionType conditionType, BigDecimal residentialAmount,
                                       BigDecimal commercialAmount, boolean calcFuel, String mutexGroup,
                                       Integer mutexSeq, FreightSurcharge.MutexMode mutexMode,
                                       FreightSurcharge.RateSource rateSource, Long rateTableId,
                                       BigDecimal discountFactor, int sortOrder, Boolean enabled,
                                       BigDecimal minBillingWeight,
                                       List<SurchargeWindowRequest> windows,
                                       List<ProvinceRateRequest> provinceRates) {
    }

    @PostMapping("/surcharges")
    public ApiResponse<FreightService.SaveOutcome> saveSurcharge(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                 @RequestHeader(value = "Authorization", required = false) String authorization,
                                                                 @Valid @RequestBody SaveSurchargeRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(freightService.saveSurcharge(tenantId, toSurcharge(req),
                toWindows(req), toProvinceRates(req), operator));
    }

    /** 附加费按 id 回读（剩余契约面补齐）：本体 + 窗口 + 省州费率装配，不存在/他租户回 400 明示。 */
    @GetMapping("/surcharges/{id}")
    public ApiResponse<FreightService.SurchargeView> getSurcharge(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                  @PathVariable Long id) {
        return ApiResponse.ok(freightService.surchargeView(tenantId, id));
    }

    /** 附加费按 id 编辑（剩余契约面补齐）：原地更新不新建，freightId 不可迁挂，子行全量替换。 */
    @PostMapping("/surcharges/{id}")
    public ApiResponse<FreightService.SaveOutcome> updateSurcharge(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                   @RequestHeader(value = "Authorization", required = false) String authorization,
                                                                   @PathVariable Long id,
                                                                   @Valid @RequestBody SaveSurchargeRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(freightService.updateSurcharge(tenantId, id, toSurcharge(req),
                toWindows(req), toProvinceRates(req), operator));
    }

    private FreightSurcharge toSurcharge(SaveSurchargeRequest req) {
        FreightSurcharge surcharge = new FreightSurcharge();
        surcharge.setFreightId(req.freightId());
        surcharge.setName(req.name());
        if (req.category() != null) {
            surcharge.setCategory(req.category());
        }
        if (req.calcType() != null) {
            surcharge.setCalcType(req.calcType());
        }
        surcharge.setAmount(req.amount());
        surcharge.setRatePct(req.ratePct());
        surcharge.setPctBase(req.pctBase());
        if (req.conditionType() != null) {
            surcharge.setConditionType(req.conditionType());
        }
        surcharge.setResidentialAmount(req.residentialAmount());
        surcharge.setCommercialAmount(req.commercialAmount());
        surcharge.setCalcFuel(req.calcFuel());
        surcharge.setMutexGroup(req.mutexGroup());
        surcharge.setMutexSeq(req.mutexSeq());
        surcharge.setMutexMode(req.mutexMode());
        surcharge.setRateSource(req.rateSource());
        surcharge.setRateTableId(req.rateTableId());
        surcharge.setDiscountFactor(req.discountFactor());
        surcharge.setMinBillingWeight(req.minBillingWeight());
        surcharge.setSortOrder(req.sortOrder());
        if (req.enabled() != null) {
            surcharge.setEnabled(req.enabled());
        }
        return surcharge;
    }

    private List<SurchargeWindow> toWindows(SaveSurchargeRequest req) {
        return req.windows() == null ? List.of() : req.windows().stream()
                .map(w -> {
                    SurchargeWindow window = new SurchargeWindow();
                    window.setFromDate(w.fromDate());
                    window.setToDate(w.toDate());
                    return window;
                }).toList();
    }

    private List<SurchargeProvinceRate> toProvinceRates(SaveSurchargeRequest req) {
        return req.provinceRates() == null ? List.of() : req.provinceRates().stream()
                .map(r -> {
                    SurchargeProvinceRate rate = new SurchargeProvinceRate();
                    rate.setProvince(r.province());
                    rate.setRatePct(r.ratePct());
                    return rate;
                }).toList();
    }

    // ---------------------------------------------------------- 外挂燃油费率表

    public record CreateFuelTableRequest(@NotBlank(message = "来源编码不能为空") String sourceCode, @NotBlank(message = "燃油表名称不能为空") String name) {
    }

    public record AppendFuelRowRequest(@NotNull(message = "生效起始日期不能为空") LocalDate periodFrom, LocalDate periodTo,
                                       @NotNull(message = "燃油费率不能为空") BigDecimal ratePct) {
    }

    /** 燃油费率表列表（契约缺口三面，frontend §103）：租户维度、id 升序。 */
    @GetMapping("/fuel-rate-tables")
    public ApiResponse<List<com.fleexspace.billing.freight.domain.FuelRateTable>> listFuelTables(
            @RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(fuelRateTableService.listTables(tenantId));
    }

    @PostMapping("/fuel-rate-tables")
    public ApiResponse<com.fleexspace.billing.freight.domain.FuelRateTable> createFuelTable(
            @RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @Valid @RequestBody CreateFuelTableRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(fuelRateTableService.createTable(tenantId, req.sourceCode(), req.name(), operator));
    }

    @PostMapping("/fuel-rate-tables/{id}/rows")
    public ApiResponse<com.fleexspace.billing.freight.domain.FuelRateRow> appendFuelRow(
            @RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
            @Valid @RequestBody AppendFuelRowRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(fuelRateTableService.appendRow(tenantId, id, req.periodFrom(), req.periodTo(),
                req.ratePct(), operator));
    }

    @GetMapping("/fuel-rate-tables/{id}/rows")
    public ApiResponse<List<com.fleexspace.billing.freight.domain.FuelRateRow>> fuelRows(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(fuelRateTableService.rows(tenantId, id));
    }

    // ---------------------------------------------------------- 费用试算

    /** 试算请求：与实扣同源（BillingTrialService），入参为计费事实的 REST 形态（单包裹口径）。boxWeightsLb 为逐箱重量事实（lb，盘点 A12）：
     * ELIGIBLE_BOX_QTY 按 ≤ boxWeightLimitLb（含等于）数合格箱、BOX_QTY 取箱数；
     * 省略/null = 空箱集（合格箱数 0，与实扣无逐箱事实同口径）。 */
    public record TrialRequest(@NotNull(message = "客户不能为空") Long customerId, @NotNull(message = "仓库不能为空") Long warehouseId, @NotBlank(message = "渠道编码不能为空") String channelCode,
                               @NotNull(message = "业务日期不能为空") LocalDate businessDate, @NotNull(message = "实际重量不能为空") BigDecimal actualWeightKg,
                               BigDecimal lengthCm, BigDecimal widthCm, BigDecimal heightCm,
                               String recipientZip, String recipientCountry, String recipientState,
                               FreightFacts.AddressType addressType, int qty, @PositiveOrZero(message = "保险金额不能为负") BigDecimal insuredAmount,
                               List<@NotNull(message = "逐箱重量不能为空") @PositiveOrZero(message = "逐箱重量不能为负") BigDecimal> boxWeightsLb) {
    }

    @PostMapping("/trial")
    public ApiResponse<BillingTrialService.TrialResult> trial(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                              @Valid @RequestBody TrialRequest req) {
        BigDecimal volumeCm3 = req.lengthCm() == null || req.widthCm() == null || req.heightCm() == null
                ? BigDecimal.ZERO
                : req.lengthCm().multiply(req.widthCm()).multiply(req.heightCm());
        FeeFacts facts = FeeFacts.builder()
                .customerId(req.customerId())
                .warehouseId(req.warehouseId())
                .channelCode(req.channelCode())
                .businessDate(req.businessDate())
                .qty(req.qty())
                .boxQty(req.boxWeightsLb() == null ? 0 : req.boxWeightsLb().size())
                .boxWeightsLb(req.boxWeightsLb())
                .actualWeightKg(req.actualWeightKg())
                .totalVolumeCm3(volumeCm3)
                .build();
        FreightFacts freightFacts = FreightFacts.builder()
                .customerId(req.customerId())
                .warehouseId(req.warehouseId())
                .channelCode(req.channelCode())
                .businessDate(req.businessDate())
                .destinationZip(req.recipientZip())
                .destinationCountry(req.recipientCountry())
                .destinationState(req.recipientState())
                .addressType(req.addressType())
                .parcels(List.of(new FreightFacts.Parcel(req.actualWeightKg(), volumeCm3)))
                .insuredAmount(req.insuredAmount())
                .pieceQty(req.qty())
                .build();
        return ApiResponse.ok(trialService.trialOutbound(tenantId, facts, freightFacts));
    }

    /** 入库试算请求（§88 登记清扫）：入库操作费事实，无渠道/尾程面；
     * boxWeightsLb 逐箱事实同出库试算口径（省略=空箱集）。 */
    public record InboundTrialRequest(@NotNull(message = "客户不能为空") Long customerId,
                                      @NotNull(message = "仓库不能为空") Long warehouseId,
                                      @NotNull(message = "业务日期不能为空") LocalDate businessDate,
                                      @NotNull(message = "实际重量不能为空") BigDecimal actualWeightKg,
                                      BigDecimal lengthCm, BigDecimal widthCm, BigDecimal heightCm,
                                      int qty,
                                      List<@NotNull(message = "逐箱重量不能为空")
                                              @PositiveOrZero(message = "逐箱重量不能为负") BigDecimal> boxWeightsLb) {
    }

    @PostMapping("/trial-inbound")
    public ApiResponse<BillingTrialService.TrialResult> trialInbound(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @Valid @RequestBody InboundTrialRequest req) {
        BigDecimal volumeCm3 = req.lengthCm() == null || req.widthCm() == null
                || req.heightCm() == null
                ? BigDecimal.ZERO
                : req.lengthCm().multiply(req.widthCm()).multiply(req.heightCm());
        FeeFacts facts = FeeFacts.builder()
                .customerId(req.customerId())
                .warehouseId(req.warehouseId())
                .businessDate(req.businessDate())
                .qty(req.qty())
                .boxQty(req.boxWeightsLb() == null ? 0 : req.boxWeightsLb().size())
                .boxWeightsLb(req.boxWeightsLb())
                .actualWeightKg(req.actualWeightKg())
                .totalVolumeCm3(volumeCm3)
                .build();
        return ApiResponse.ok(trialService.trialInbound(tenantId, facts));
    }

    private List<ZoneSchemeService.RowInput> toRowInputs(List<ZoneRowRequest> rows) {
        if (rows == null) {
            return List.of();
        }
        return rows.stream()
                .map(r -> new ZoneSchemeService.RowInput(r.zoneCode(), r.zipFrom(), r.zipTo(),
                        r.matchType(), r.listValues()))
                .toList();
    }

    private List<BandImportService.ImportRow> toImportRows(ImportBandsRequest req) {
        if (req.rows() == null) {
            return List.of();
        }
        return req.rows().stream()
                .map(r -> new BandImportService.ImportRow(r.rowNo(), r.endWeight(), r.unit(), r.priceByZone()))
                .toList();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
