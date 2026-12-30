package com.fleexspace.outbound.service;

import com.fleexspace.common.jpa.AdvisoryLock;
import org.springframework.beans.factory.annotation.Autowired;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.outbound.domain.CarrierZoneRule;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.WarehouseRoutingConfig;
import com.fleexspace.outbound.repo.CarrierZoneRuleRepository;
import com.fleexspace.outbound.repo.WarehouseRoutingConfigRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 多仓选仓引擎（决策 D0018 / 规格 §5.9，第一阶段配置化）：
 * 消费者下单 → 有货仓集合（客户可用仓中、启用且正品可用量满足整单的仓）
 * → 按配置承运商比较各有货仓到收件邮编的 zone → zone 更小者发货，
 * 同 zone 按配置仓库优先级定序。选仓在库存锁定之前完成（OutboundService.submit
 * 接线），结果落出库单发货仓 + 留痕（有货仓集合/各仓 zone/选中依据）。
 *
 * <p>异常落点：无有货仓、无 zone 数据均抛 {@link RoutingFailure}，由提交面
 * 落 ROUTING_FAILED 异常单 + OMS 异常状态，不锁库存、不静默回落指定仓。
 * 待定四项（拆单/跨仓调拨/zone 表来源/库存预留时点）按 D0018 登记不臆造：
 * 单仓货不齐即无有货仓（不拆单）、不触发调拨、zone 数据运营维护导入、
 * 选仓不预留（锁定仍在提交同步时点，§5.2）。
 */
@Service
public class WarehouseRoutingService {

    @Autowired AdvisoryLock advisoryLock;

    public record ConfigCommand(boolean enabled, String carrierCode, List<Long> priorityWarehouseIds) {
    }

    public record ConfigView(Long customerId, boolean enabled, String carrierCode,
                             List<Long> priorityWarehouseIds) {
    }

    public record ZoneCommand(Long warehouseId, String carrierCode, String zipFrom, String zipTo, int zone) {
    }

    public record ZoneRow(String zipFrom, String zipTo, int zone) {
    }

    /** 选仓结果：选中仓 + 承运商 + zone + 全候选留痕。 */
    public record RoutingResult(Long warehouseId, String warehouseCode, String carrierCode,
                                int zone, String trace) {
    }

    /** 选仓失败（无有货仓/无 zone 数据）：提交面落异常单，不锁定。 */
    public static class RoutingFailure extends RuntimeException {
        public RoutingFailure(String message) {
            super(message);
        }
    }

    private final WarehouseRoutingConfigRepository configRepository;
    private final CarrierZoneRuleRepository zoneRepository;
    private final WarehouseRepository warehouseRepository;
    private final CustomerRepository customerRepository;
    private final InventoryRepository inventoryRepository;
    private final AuditService auditService;

    public WarehouseRoutingService(WarehouseRoutingConfigRepository configRepository,
                                   CarrierZoneRuleRepository zoneRepository,
                                   WarehouseRepository warehouseRepository,
                                   CustomerRepository customerRepository,
                                   InventoryRepository inventoryRepository,
                                   AuditService auditService) {
        this.configRepository = configRepository;
        this.zoneRepository = zoneRepository;
        this.warehouseRepository = warehouseRepository;
        this.customerRepository = customerRepository;
        this.inventoryRepository = inventoryRepository;
        this.auditService = auditService;
    }

    // ---------------------------------------------------------------- 配置面

    @Transactional(readOnly = true)
    public Optional<ConfigView> getConfig(Long tenantId, Long customerId) {
        return configRepository.findByTenantIdAndCustomerId(tenantId, customerId)
                .map(c -> new ConfigView(c.getCustomerId(), c.isEnabled(), c.getCarrierCode(),
                        parsePriorities(c.getPriorityWarehouseIds())));
    }

    @Transactional
    public ConfigView saveConfig(Long tenantId, Long customerId, ConfigCommand cmd, String operator) {
        customerRepository.findByTenantIdAndId(tenantId, customerId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "客户不存在: " + customerId));
        if (cmd.carrierCode() == null || cmd.carrierCode().isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "比较用承运商不能为空（如 USPS/UPS）");
        }
        List<Long> priorities = cmd.priorityWarehouseIds() == null ? List.of() : cmd.priorityWarehouseIds();
        for (Long warehouseId : priorities) {
            warehouseRepository.findByTenantIdAndId(tenantId, warehouseId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                            "优先级仓库不存在: " + warehouseId));
        }
        if (priorities.size() != priorities.stream().distinct().count()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "仓库优先级不能重复");
        }
        advisoryLock.lock("routing-config:" + tenantId + ":" + customerId); // 深挖五十五
        WarehouseRoutingConfig config = configRepository
                .findByTenantIdAndCustomerId(tenantId, customerId)
                .orElseGet(() -> {
                    WarehouseRoutingConfig c = new WarehouseRoutingConfig();
                    c.setTenantId(tenantId);
                    c.setCustomerId(customerId);
                    c.setCreatedBy(operator);
                    return c;
                });
        config.setEnabled(cmd.enabled());
        config.setCarrierCode(cmd.carrierCode().trim().toUpperCase());
        config.setPriorityWarehouseIds(priorities.isEmpty() ? null
                : String.join(",", priorities.stream().map(String::valueOf).toList()));
        config.setUpdatedBy(operator);
        configRepository.save(config);
        auditService.record(tenantId, "EMPLOYEE", operator,
                "WAREHOUSE_ROUTING_CONFIG_UPDATED", "WarehouseRoutingConfig",
                String.valueOf(customerId), "enabled=" + config.isEnabled()
                        + ",carrier=" + config.getCarrierCode()
                        + ",priorityWarehouseIds=" + priorities);
        return new ConfigView(customerId, config.isEnabled(), config.getCarrierCode(), priorities);
    }

    // ---------------------------------------------------------------- zone 数据维护面

    @Transactional(readOnly = true)
    public List<CarrierZoneRule> listZones(Long tenantId, Long warehouseId, String carrierCode) {
        return zoneRepository.findByTenantIdAndWarehouseIdAndCarrierCodeOrderByZipFromAsc(
                tenantId, warehouseId, normalizeCarrier(carrierCode));
    }

    @Transactional
    public CarrierZoneRule upsertZone(Long tenantId, ZoneCommand cmd, String operator) {
        warehouseRepository.findByTenantIdAndId(tenantId, cmd.warehouseId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "仓库不存在: " + cmd.warehouseId()));
        ZoneRow row = validateRow(new ZoneRow(cmd.zipFrom(), cmd.zipTo(), cmd.zone()));
        String carrier = normalizeCarrier(cmd.carrierCode());
        advisoryLock.lock("carrier-zone:" + tenantId + ":" + cmd.warehouseId() + ":" + carrier + ":" + row.zipFrom() + "-" + row.zipTo()); // 深挖五十五
        CarrierZoneRule rule = zoneRepository
                .findByTenantIdAndWarehouseIdAndCarrierCodeAndZipFromAndZipTo(
                        tenantId, cmd.warehouseId(), carrier, row.zipFrom(), row.zipTo())
                .orElseGet(() -> {
                    CarrierZoneRule r = new CarrierZoneRule();
                    r.setTenantId(tenantId);
                    r.setWarehouseId(cmd.warehouseId());
                    r.setCarrierCode(carrier);
                    r.setZipFrom(row.zipFrom());
                    r.setZipTo(row.zipTo());
                    r.setCreatedBy(operator);
                    return r;
                });
        rule.setZone(row.zone());
        rule.setUpdatedBy(operator);
        CarrierZoneRule saved = zoneRepository.save(rule);
        auditService.record(tenantId, "EMPLOYEE", operator,
                "CARRIER_ZONE_RULE_UPDATED", "CarrierZoneRule", String.valueOf(saved.getId()),
                "warehouseId=" + cmd.warehouseId() + ",carrier=" + carrier
                        + ",zip=" + row.zipFrom() + "-" + row.zipTo() + ",zone=" + row.zone());
        return saved;
    }

    /**
     * zone 表导入：同仓同承运商整表替换（承运商官方表更新口径），
     * 全行先校验后落库，任一行非法整批拒绝不落半表。
     */
    @Transactional
    public int importZones(Long tenantId, Long warehouseId, String carrierCode,
                           List<ZoneRow> rows, String operator) {
        warehouseRepository.findByTenantIdAndId(tenantId, warehouseId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "仓库不存在: " + warehouseId));
        if (rows == null || rows.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "zone 导入行不能为空");
        }
        String carrier = normalizeCarrier(carrierCode);
        List<ZoneRow> validated = rows.stream().map(this::validateRow).toList();
        zoneRepository.deleteByTenantIdAndWarehouseIdAndCarrierCode(tenantId, warehouseId, carrier);
        zoneRepository.flush();
        for (ZoneRow row : validated) {
            CarrierZoneRule rule = new CarrierZoneRule();
            rule.setTenantId(tenantId);
            rule.setWarehouseId(warehouseId);
            rule.setCarrierCode(carrier);
            rule.setZipFrom(row.zipFrom());
            rule.setZipTo(row.zipTo());
            rule.setZone(row.zone());
            rule.setCreatedBy(operator);
            rule.setUpdatedBy(operator);
            zoneRepository.save(rule);
        }
        auditService.record(tenantId, "EMPLOYEE", operator,
                "CARRIER_ZONE_RULES_IMPORTED", "CarrierZoneRule", String.valueOf(warehouseId),
                "carrier=" + carrier + ",rows=" + validated.size());
        return validated.size();
    }

    // ---------------------------------------------------------------- 选仓引擎

    /**
     * 对一单选仓。配置不存在/停用时返回 empty（回落指定仓口径）；
     * 启用时必须选出仓，否则 RoutingFailure 明示原因。
     *
     * @param requestedByProduct 产品 → 申请量（整单满足才算有货，不拆单）
     */
    @Transactional(readOnly = true, noRollbackFor = RoutingFailure.class)
    public Optional<RoutingResult> route(Long tenantId, OutboundOrder order,
                                         Map<Long, Integer> requestedByProduct) {
        // 第一阶段只做美国（Justin 2026-12-15：「是的，目前只有美国有这个需求」）：
        // 非美国订单维持指定仓发货、不进选仓逻辑。
        String country = order.getRecipientCountry();
        if (country == null || !(country.trim().equalsIgnoreCase("US")
                || country.trim().equalsIgnoreCase("USA"))) {
            return Optional.empty();
        }
        Optional<WarehouseRoutingConfig> maybeConfig =
                configRepository.findByTenantIdAndCustomerId(tenantId, order.getCustomerId());
        if (maybeConfig.isEmpty() || !maybeConfig.get().isEnabled()) {
            return Optional.empty();
        }
        WarehouseRoutingConfig config = maybeConfig.get();
        Customer customer = customerRepository.findByTenantIdAndId(tenantId, order.getCustomerId())
                .orElseThrow(() -> new RoutingFailure("选仓失败：客户不存在 " + order.getCustomerId()));
        List<Warehouse> scope = warehouseRepository.findByTenantId(tenantId).stream()
                .filter(Warehouse::isEnabled)
                .filter(w -> customer.getUsableWarehouseIds() == null
                        || customer.getUsableWarehouseIds().isEmpty()
                        || customer.getUsableWarehouseIds().contains(w.getId()))
                .toList();
        List<Warehouse> withStock = new ArrayList<>();
        for (Warehouse w : scope) {
            boolean enough = requestedByProduct.entrySet().stream().allMatch(e ->
                    availablePositiveQty(tenantId, order.getCustomerId(), w.getId(), e.getKey()) >= e.getValue());
            if (enough) {
                withStock.add(w);
            }
        }
        if (withStock.isEmpty()) {
            throw new RoutingFailure("多仓选仓失败：无有货仓（客户可用仓中无单仓满足整单库存，"
                    + "拆单口径待定 D0018，不跨仓拆单）");
        }
        String zip = normalizeZip(order.getRecipientZip());
        Map<Long, Integer> zoneByWarehouse = new LinkedHashMap<>();
        List<String> traceParts = new ArrayList<>();
        for (Warehouse w : withStock) {
            Optional<Integer> zone = zoneFor(tenantId, w.getId(), config.getCarrierCode(), zip);
            zone.ifPresent(z -> zoneByWarehouse.put(w.getId(), z));
            traceParts.add(w.getCode() + "(id=" + w.getId() + ") zone="
                    + zone.map(String::valueOf).orElse("无数据"));
        }
        if (zoneByWarehouse.isEmpty()) {
            throw new RoutingFailure("多仓选仓失败：有货仓均无承运商 " + config.getCarrierCode()
                    + " 到收件邮编 " + order.getRecipientZip() + " 的 zone 数据，"
                    + "请先维护 zone 表（候选：" + String.join("；", traceParts) + "）");
        }
        List<Long> priorities = parsePriorities(config.getPriorityWarehouseIds());
        Warehouse chosen = withStock.stream()
                .filter(w -> zoneByWarehouse.containsKey(w.getId()))
                .min(Comparator
                        .comparingInt((Warehouse w) -> zoneByWarehouse.get(w.getId()))
                        .thenComparingInt(w -> {
                            int idx = priorities.indexOf(w.getId());
                            return idx < 0 ? Integer.MAX_VALUE : idx;
                        })
                        .thenComparing(Warehouse::getId))
                .orElseThrow();
        int chosenZone = zoneByWarehouse.get(chosen.getId());
        String trace = "承运商=" + config.getCarrierCode() + " 收件邮编=" + order.getRecipientZip()
                + " 有货仓[" + String.join("；", traceParts) + "] 选中=" + chosen.getCode()
                + " zone=" + chosenZone + "（zone 更小优先，同 zone 按仓库优先级）";
        return Optional.of(new RoutingResult(chosen.getId(), chosen.getCode(),
                config.getCarrierCode(), chosenZone, trace));
    }

    private Optional<Integer> zoneFor(Long tenantId, Long warehouseId, String carrierCode, String zip) {
        if (zip == null || zip.isBlank()) {
            return Optional.empty();
        }
        return zoneRepository
                .findByTenantIdAndWarehouseIdAndCarrierCodeOrderByZipFromAsc(tenantId, warehouseId, carrierCode)
                .stream()
                .filter(r -> zip.compareTo(r.getZipFrom()) >= 0 && zip.compareTo(r.getZipTo()) <= 0)
                .map(CarrierZoneRule::getZone)
                .min(Integer::compareTo);
    }

    private int availablePositiveQty(Long tenantId, Long customerId, Long warehouseId, Long productId) {
        return inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(tenantId, customerId, warehouseId, productId)
                .stream()
                .filter(r -> r.getQuality() == Inventory.Quality.POSITIVE)
                .filter(r -> r.getStocktakeId() == null)
                .mapToInt(Inventory::getQtyAvailable)
                .sum();
    }

    private ZoneRow validateRow(ZoneRow row) {
        String from = normalizeZip(row.zipFrom());
        String to = normalizeZip(row.zipTo());
        if (from == null || from.isBlank() || to == null || to.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "zone 邮编段不能为空");
        }
        if (from.compareTo(to) > 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "zone 邮编段起止倒置: " + row.zipFrom() + " > " + row.zipTo());
        }
        if (row.zone() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "zone 必须为正整数: " + row.zone());
        }
        return new ZoneRow(from, to, row.zone());
    }

    private String normalizeCarrier(String carrierCode) {
        if (carrierCode == null || carrierCode.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "承运商不能为空（如 USPS/UPS）");
        }
        return carrierCode.trim().toUpperCase();
    }

    private String normalizeZip(String zip) {
        return zip == null ? null : zip.trim().toUpperCase().replace(" ", "");
    }

    private List<Long> parsePriorities(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        List<Long> result = new ArrayList<>();
        for (String part : csv.split(",")) {
            result.add(Long.parseLong(part.trim()));
        }
        return result;
    }
}
