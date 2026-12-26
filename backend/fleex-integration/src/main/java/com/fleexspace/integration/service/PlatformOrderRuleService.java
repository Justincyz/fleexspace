package com.fleexspace.integration.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.integration.domain.OrderPoolEntry;
import com.fleexspace.integration.domain.PlatformOrderRule;
import com.fleexspace.integration.repo.PlatformOrderRuleRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 平台订单规则引擎（TC-WP10-012 / 规格 §11.1.5，批次 W §二实测模型）：
 * 客户级规则按列表序首命中即止（规格推定口径）；条件维度全集见
 * {@link Conditions}；动作仅三件套——发货仓库 + 物流渠道（三类面单
 * 页签）+ 自动审核，无拦截/暂扣动作。延时生效 0–24h：摄入命中先
 * 留痕（matchedRuleId/ruleDueAt），到期由 applyDueRules 运行动作，
 * 平台硬时限不被规则延时覆盖（§11.1.5.5 两类计时器分层——确认类
 * 动作在适配器层先行，本引擎只管分仓/分物流/自动审核）。
 * 规则变更只影响新摄入订单，不改已提交仓库的单。
 */
@Service
public class PlatformOrderRuleService {

    /**
     * 条件组（规格 §11.1.5.2 全集；空集合/空值 = 该维度不限）：
     * 基础（平台 44 代码含 ERP 来源与 metro/站点/店铺）、仓储物流
     * （收货国家、省州/城市/邮编开头匹配多行）、订单信息（产品/
     * 估算重量 kg 双向阈值/跟踪号开头·包含/订单标签）、平台专属
     * （平台承运商、TikTok 仓库代码、Temu/Shein 仓库名称）。
     * 行数上限：省州/城市/平台仓 ≤200、邮编 ≤2000、跟踪号 ≤100。
     */
    public record Conditions(
            List<String> platformCodes, List<String> siteCodes, List<String> storeCodes,
            List<String> recipientCountries, List<String> recipientStates,
            List<String> recipientCities, List<String> recipientZips,
            List<String> skus, BigDecimal weightGtKg, BigDecimal weightLtKg,
            List<String> trackingNoPrefixes, List<String> trackingNoContains,
            List<String> orderTags, List<String> platformCarrierCodes,
            List<String> tiktokWarehouseCodes, List<String> temuWarehouseNames,
            List<String> sheinWarehouseNames) {

        public static Conditions empty() {
            return new Conditions(null, null, null, null, null, null, null, null,
                    null, null, null, null, null, null, null, null, null);
        }
    }

    /** 匹配上下文：摄入订单事实（平台专属事实经 extAttrs 标准键透传）。 */
    public record MatchContext(
            String platformCode, String siteCode, String storeCode,
            String recipientCountry, String recipientState, String recipientCity,
            String recipientZip, Set<String> skus, BigDecimal estimatedWeightKg,
            String trackingNo, Set<String> orderTags,
            String platformCarrierCode, String platformWarehouseCode) {
    }

    public record RuleCommand(Long customerId, String name, Boolean enabled, Integer delayHours,
                              PlatformOrderRule.ApplyScope applyScope, Conditions conditions,
                              PlatformOrderRule.DeliveryMode deliveryMode, Long warehouseId,
                              String channelCode, PlatformOrderRule.LabelType labelType,
                              Boolean autoAudit) {
    }

    private final PlatformOrderRuleRepository ruleRepository;
    private final WarehouseRepository warehouseRepository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public PlatformOrderRuleService(PlatformOrderRuleRepository ruleRepository,
                                    WarehouseRepository warehouseRepository,
                                    AuditService auditService) {
        this.ruleRepository = ruleRepository;
        this.warehouseRepository = warehouseRepository;
        this.auditService = auditService;
    }

    // ------------------------------------------------------------ CRUD

    @Transactional(readOnly = true)
    public List<PlatformOrderRule> list(Long tenantId, Long customerId) {
        return ruleRepository.findByTenantIdAndCustomerIdOrderByPriorityAscIdAsc(
                tenantId, customerId);
    }

    @Transactional(readOnly = true)
    public PlatformOrderRule getOwned(Long tenantId, Long customerId, Long ruleId) {
        PlatformOrderRule rule = ruleRepository.findByTenantIdAndId(tenantId, ruleId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "订单规则不存在: " + ruleId));
        if (!rule.getCustomerId().equals(customerId)) {
            // 客户范围守卫：不属该客户回 404，不泄露存在性（同店铺面口径）
            throw new BizException(ErrorCode.NOT_FOUND, "订单规则不存在: " + ruleId);
        }
        return rule;
    }

    /**
     * 深挖二十九轮：调用方事务内锁规则行重读（到期应用复检 enabled/发货仓）。
     * 无事务注解参与调用方事务；规则不存在或不属该客户以空返回由调用方落点。
     */
    public java.util.Optional<PlatformOrderRule> findLocked(Long tenantId, Long customerId,
                                                            Long ruleId) {
        return ruleRepository.findByTenantIdAndIdLocked(tenantId, ruleId)
                .filter(r -> r.getCustomerId().equals(customerId));
    }

    @Transactional
    public PlatformOrderRule create(Long tenantId, RuleCommand cmd, String operator) {
        validate(tenantId, cmd);
        PlatformOrderRule rule = new PlatformOrderRule();
        rule.setTenantId(tenantId);
        rule.setCustomerId(cmd.customerId());
        int next = list(tenantId, cmd.customerId()).stream()
                .mapToInt(PlatformOrderRule::getPriority).max().orElse(0) + 1;
        rule.setPriority(next);
        applyCommand(rule, cmd);
        rule.setCreatedBy(operator);
        rule.setUpdatedBy(operator);
        rule = ruleRepository.save(rule);
        audit(tenantId, operator, "PLATFORM_ORDER_RULE_CREATED", rule);
        return rule;
    }

    @Transactional
    public PlatformOrderRule update(Long tenantId, Long ruleId, RuleCommand cmd,
                                    String operator) {
        PlatformOrderRule rule = getOwned(tenantId, cmd.customerId(), ruleId);
        validate(tenantId, cmd);
        applyCommand(rule, cmd);
        rule.setUpdatedBy(operator);
        rule = ruleRepository.save(rule);
        audit(tenantId, operator, "PLATFORM_ORDER_RULE_UPDATED", rule);
        return rule;
    }

    @Transactional
    public void delete(Long tenantId, Long customerId, Long ruleId, String operator) {
        PlatformOrderRule rule = getOwned(tenantId, customerId, ruleId);
        ruleRepository.delete(rule);
        audit(tenantId, operator, "PLATFORM_ORDER_RULE_DELETED", rule);
    }

    /** 批量启用/禁用（列表页实测面）；逐条客户守卫，任一不属该客户整批拒绝。 */
    @Transactional
    public List<PlatformOrderRule> batchStatus(Long tenantId, Long customerId,
                                               List<Long> ruleIds, boolean enabled,
                                               String operator) {
        List<PlatformOrderRule> rules = ownedAll(tenantId, customerId, ruleIds);
        for (PlatformOrderRule rule : rules) {
            rule.setEnabled(enabled);
            rule.setUpdatedBy(operator);
            ruleRepository.save(rule);
            audit(tenantId, operator,
                    enabled ? "PLATFORM_ORDER_RULE_ENABLED" : "PLATFORM_ORDER_RULE_DISABLED",
                    rule);
        }
        return rules;
    }

    /** 批量删除（列表页实测面，正确文案「删除规则」不照抄错位文案 F8）。 */
    @Transactional
    public int batchDelete(Long tenantId, Long customerId, List<Long> ruleIds,
                           String operator) {
        List<PlatformOrderRule> rules = ownedAll(tenantId, customerId, ruleIds);
        for (PlatformOrderRule rule : rules) {
            ruleRepository.delete(rule);
            audit(tenantId, operator, "PLATFORM_ORDER_RULE_DELETED", rule);
        }
        return rules.size();
    }

    /**
     * 拖拽重排：给定序为新列表序（越靠上优先级越高）；未列入的规则
     * 按原序排在其后，优先级整体改写为 1..n。
     */
    @Transactional
    public List<PlatformOrderRule> reorder(Long tenantId, Long customerId,
                                           List<Long> ruleIds, String operator) {
        List<PlatformOrderRule> listed = ownedAll(tenantId, customerId, ruleIds);
        List<PlatformOrderRule> all = new ArrayList<>(listed);
        for (PlatformOrderRule rule : list(tenantId, customerId)) {
            if (!ruleIds.contains(rule.getId())) {
                all.add(rule);
            }
        }
        int priority = 1;
        for (PlatformOrderRule rule : all) {
            rule.setPriority(priority++);
            rule.setUpdatedBy(operator);
            ruleRepository.save(rule);
        }
        auditService.record(tenantId, "OMS_ACCOUNT", operator,
                "PLATFORM_ORDER_RULE_REORDERED", "PlatformOrderRule",
                String.valueOf(customerId), "order=" + ruleIds);
        return list(tenantId, customerId);
    }

    private List<PlatformOrderRule> ownedAll(Long tenantId, Long customerId,
                                             List<Long> ruleIds) {
        if (ruleIds == null || ruleIds.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "ruleIds 不能为空");
        }
        List<PlatformOrderRule> rules = new ArrayList<>();
        for (Long id : ruleIds) {
            rules.add(getOwned(tenantId, customerId, id));
        }
        return rules;
    }

    private void applyCommand(PlatformOrderRule rule, RuleCommand cmd) {
        rule.setName(cmd.name().trim());
        rule.setEnabled(cmd.enabled() == null || cmd.enabled());
        rule.setDelayHours(cmd.delayHours() == null ? 0 : cmd.delayHours());
        rule.setApplyScope(cmd.applyScope() == null
                ? PlatformOrderRule.ApplyScope.CONDITIONS : cmd.applyScope());
        rule.setConditionsJson(writeConditions(cmd.conditions()));
        rule.setDeliveryMode(cmd.deliveryMode() == null
                ? PlatformOrderRule.DeliveryMode.DROP_SHIPPING : cmd.deliveryMode());
        rule.setWarehouseId(cmd.warehouseId());
        rule.setChannelCode(cmd.channelCode().trim());
        rule.setLabelType(cmd.labelType() == null
                ? PlatformOrderRule.LabelType.WAREHOUSE_LABEL : cmd.labelType());
        rule.setAutoAudit(cmd.autoAudit() != null && cmd.autoAudit());
    }

    private void validate(Long tenantId, RuleCommand cmd) {
        if (cmd.customerId() == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "customerId 不能为空");
        }
        if (cmd.name() == null || cmd.name().isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "规则名称必填");
        }
        int delay = cmd.delayHours() == null ? 0 : cmd.delayHours();
        if (delay < 0 || delay > 24) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "延时生效时间须在 0–24 小时: " + delay);
        }
        if (cmd.warehouseId() == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "发货仓库必填");
        }
        warehouseRepository.findByTenantIdAndId(tenantId, cmd.warehouseId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "发货仓库不存在: " + cmd.warehouseId()));
        if (cmd.channelCode() == null || cmd.channelCode().isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "物流渠道必填");
        }
        Conditions c = cmd.conditions() == null ? Conditions.empty() : cmd.conditions();
        cap("收货省/州", c.recipientStates(), 200);
        cap("收货城市", c.recipientCities(), 200);
        cap("收货邮编", c.recipientZips(), 2000);
        cap("物流跟踪号开头", c.trackingNoPrefixes(), 100);
        cap("物流跟踪号包含", c.trackingNoContains(), 100);
        cap("TikTok 仓库代码", c.tiktokWarehouseCodes(), 200);
        cap("Temu 仓库名称", c.temuWarehouseNames(), 200);
        cap("Shein 仓库名称", c.sheinWarehouseNames(), 200);
        if (c.weightGtKg() != null && c.weightLtKg() != null
                && c.weightGtKg().compareTo(c.weightLtKg()) >= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "估算重量下限须小于上限: >" + c.weightGtKg() + "kg 且 <"
                            + c.weightLtKg() + "kg");
        }
    }

    private static void cap(String label, List<String> values, int max) {
        if (values != null && values.size() > max) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    label + "多行上限 " + max + " 行，实际 " + values.size() + " 行");
        }
    }

    // ------------------------------------------------------------ 匹配与应用

    /** 按列表序首命中即止（仅启用规则）；无命中返回 null，未命中停待处理等人工。 */
    @Transactional(readOnly = true)
    public PlatformOrderRule firstMatch(Long tenantId, Long customerId, MatchContext ctx) {
        for (PlatformOrderRule rule : list(tenantId, customerId)) {
            if (rule.isEnabled() && matches(rule, ctx)) {
                return rule;
            }
        }
        return null;
    }

    public boolean matches(PlatformOrderRule rule, MatchContext ctx) {
        if (rule.getApplyScope() == PlatformOrderRule.ApplyScope.ALL) {
            return true;
        }
        Conditions c = readConditions(rule);
        return inList(c.platformCodes(), ctx.platformCode())
                && inList(c.siteCodes(), ctx.siteCode())
                && inList(c.storeCodes(), ctx.storeCode())
                && inList(c.recipientCountries(), ctx.recipientCountry())
                && prefixAny(c.recipientStates(), ctx.recipientState())
                && prefixAny(c.recipientCities(), ctx.recipientCity())
                && prefixAny(c.recipientZips(), ctx.recipientZip())
                && anyIn(c.skus(), ctx.skus())
                && weightMatches(c, ctx.estimatedWeightKg())
                && prefixAny(c.trackingNoPrefixes(), ctx.trackingNo())
                && containsAny(c.trackingNoContains(), ctx.trackingNo())
                && anyIn(c.orderTags(), ctx.orderTags())
                && inList(c.platformCarrierCodes(), ctx.platformCarrierCode())
                && platformWarehouseMatches(c, ctx.platformWarehouseCode());
    }

    /** 动作三件套落池单：分仓 + 分物流（含面单类型）+ 自动审核快照。 */
    public void applyActions(OrderPoolEntry pool, PlatformOrderRule rule) {
        applyActionSnapshot(pool, actionSnapshotOf(rule));
    }

    /**
     * 摄入动作快照（深挖三十二轮动作漂移口径）：命中时刻的动作三件套
     * 定版落池单 rule_action_snapshot_json，延时到期按快照落动作——
     * 摄入后客户改规则仓/渠道/面单/自动审核不静默改道已摄入单
     * （与条件快照复检同源的摄入定版原则）；规则停用/删除、条件
     * 漂移、快照仓不在连接范围仍由到期面拦截（安全阀不随快照失效）。
     */
    public record ActionSnapshot(Long warehouseId, String channelCode,
                                 String labelType, boolean autoAudit) {
    }

    public ActionSnapshot actionSnapshotOf(PlatformOrderRule rule) {
        return new ActionSnapshot(rule.getWarehouseId(), rule.getChannelCode(),
                rule.getLabelType().name(), rule.isAutoAudit());
    }

    public String writeActionSnapshot(PlatformOrderRule rule) {
        try {
            return objectMapper.writeValueAsString(actionSnapshotOf(rule));
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "规则动作快照不可序列化");
        }
    }

    /** 动作快照反序列化：空回 null（存量单），损坏抛错由调用方落点。 */
    public ActionSnapshot readActionSnapshot(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, ActionSnapshot.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("规则动作快照损坏", e);
        }
    }

    /** 按动作快照落池单（到期面用；即时命中与现行规则同值）。 */
    public void applyActionSnapshot(OrderPoolEntry pool, ActionSnapshot snapshot) {
        pool.setWarehouseId(snapshot.warehouseId());
        pool.setChannelCode(snapshot.channelCode());
        pool.setLabelType(snapshot.labelType());
        pool.setRuleAutoAudit(snapshot.autoAudit());
        pool.setRuleAppliedAt(Instant.now());
    }

    /**
     * 深挖三十一轮：摄入 MatchContext 快照序列化（集合排序保确定性），
     * 落池单 rule_match_context_json 供延时到期条件复检。
     */
    public String writeMatchContext(MatchContext ctx) {
        if (ctx == null) {
            return null;
        }
        MatchContext sorted = new MatchContext(ctx.platformCode(), ctx.siteCode(),
                ctx.storeCode(), ctx.recipientCountry(), ctx.recipientState(),
                ctx.recipientCity(), ctx.recipientZip(),
                ctx.skus() == null ? null : new java.util.TreeSet<>(ctx.skus()),
                ctx.estimatedWeightKg(), ctx.trackingNo(),
                ctx.orderTags() == null ? null : new java.util.TreeSet<>(ctx.orderTags()),
                ctx.platformCarrierCode(), ctx.platformWarehouseCode());
        try {
            return objectMapper.writeValueAsString(sorted);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "规则匹配快照不可序列化");
        }
    }

    /** 快照反序列化：空回 null（存量单），损坏抛错由调用方落点。 */
    public MatchContext readMatchContext(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, MatchContext.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("规则匹配快照损坏", e);
        }
    }

    public Conditions readConditions(PlatformOrderRule rule) {
        if (rule.getConditionsJson() == null || rule.getConditionsJson().isBlank()) {
            return Conditions.empty();
        }
        try {
            return objectMapper.readValue(rule.getConditionsJson(), Conditions.class);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "规则条件组损坏: " + rule.getId());
        }
    }

    private String writeConditions(Conditions conditions) {
        try {
            return objectMapper.writeValueAsString(
                    conditions == null ? Conditions.empty() : conditions);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "规则条件组不可序列化");
        }
    }

    private void audit(Long tenantId, String operator, String action, PlatformOrderRule rule) {
        auditService.record(tenantId, "OMS_ACCOUNT", operator, action,
                "PlatformOrderRule", String.valueOf(rule.getId()),
                "customerId=" + rule.getCustomerId() + " name=" + rule.getName()
                        + " priority=" + rule.getPriority());
    }

    // ------------------------------------------------------------ 条件原语

    private static boolean inList(List<String> values, String actual) {
        if (values == null || values.isEmpty()) {
            return true;
        }
        if (actual == null || actual.isBlank()) {
            return false;
        }
        String a = actual.trim().toLowerCase(Locale.ROOT);
        return values.stream().anyMatch(v -> v != null
                && v.trim().toLowerCase(Locale.ROOT).equals(a));
    }

    private static boolean prefixAny(List<String> prefixes, String actual) {
        if (prefixes == null || prefixes.isEmpty()) {
            return true;
        }
        if (actual == null || actual.isBlank()) {
            return false;
        }
        String a = actual.trim().toLowerCase(Locale.ROOT);
        return prefixes.stream().anyMatch(p -> p != null && !p.isBlank()
                && a.startsWith(p.trim().toLowerCase(Locale.ROOT)));
    }

    private static boolean containsAny(List<String> needles, String actual) {
        if (needles == null || needles.isEmpty()) {
            return true;
        }
        if (actual == null || actual.isBlank()) {
            return false;
        }
        String a = actual.trim().toLowerCase(Locale.ROOT);
        return needles.stream().anyMatch(n -> n != null && !n.isBlank()
                && a.contains(n.trim().toLowerCase(Locale.ROOT)));
    }

    private static boolean anyIn(List<String> values, Set<String> actuals) {
        if (values == null || values.isEmpty()) {
            return true;
        }
        if (actuals == null || actuals.isEmpty()) {
            return false;
        }
        Set<String> lowered = new java.util.HashSet<>();
        actuals.forEach(a -> {
            if (a != null) {
                lowered.add(a.trim().toLowerCase(Locale.ROOT));
            }
        });
        return values.stream().anyMatch(v -> v != null
                && lowered.contains(v.trim().toLowerCase(Locale.ROOT)));
    }

    private static boolean weightMatches(Conditions c, BigDecimal estimatedKg) {
        if (c.weightGtKg() == null && c.weightLtKg() == null) {
            return true;
        }
        if (estimatedKg == null) {
            // 估算重量未知（明细未申报重量）不命中重量条件，不臆造
            return false;
        }
        if (c.weightGtKg() != null && estimatedKg.compareTo(c.weightGtKg()) <= 0) {
            return false;
        }
        return c.weightLtKg() == null || estimatedKg.compareTo(c.weightLtKg()) < 0;
    }

    private static boolean platformWarehouseMatches(Conditions c, String actual) {
        boolean anyConfigured = notEmpty(c.tiktokWarehouseCodes())
                || notEmpty(c.temuWarehouseNames()) || notEmpty(c.sheinWarehouseNames());
        if (!anyConfigured) {
            return true;
        }
        // 平台仓标识以代码或名称呈现（§11.1.5.4），三组任一命中
        return inList(c.tiktokWarehouseCodes(), actual)
                && inList(c.temuWarehouseNames(), actual)
                && inList(c.sheinWarehouseNames(), actual)
                && (containsValue(c.tiktokWarehouseCodes(), actual)
                || containsValue(c.temuWarehouseNames(), actual)
                || containsValue(c.sheinWarehouseNames(), actual));
    }

    private static boolean notEmpty(List<String> values) {
        return values != null && !values.isEmpty();
    }

    private static boolean containsValue(List<String> values, String actual) {
        return notEmpty(values) && inList(values, actual);
    }
}
