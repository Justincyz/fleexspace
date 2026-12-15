package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.GenericFeeRecord;
import com.fleexspace.billing.repo.GenericFeeRecordRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 首页自定义区间单量/费用汇总（WP-10 盘点 #6/#7）。
 *
 * <p>Justin 2026-12-14 裁定原文：
 * 「1. 首页都可以自定义。暂时不用考虑跨时区的问题（但是你后台要记录当地时间）。
 * 2. 分开单列不同的币种，按照已产生的计算（后台保留已结算的方式，
 * 因为不知道客户未来是否会需要）3. 暂时可以不做」
 *
 * <p>落法：区间可自定义、默认近 7 日；出/入库双值按单据创建时间；
 * 当前按服务端日期归日（{@code dayAttribution=SERVER_DATE}），同时逐仓
 * 回仓库时区、区间边界与最新单据创建时间的仓库当地时间换算，单据
 * createdAt（UTC Instant）与仓库 timezone 原值本已落库，未来切换
 * 仓库时区归日无需补数据。费用按 businessDate 落区间、逐币种单列
 * 不折算；默认已产生（已计价/已出账费用单 + 未作废通用费用），
 * {@code feeCaliber=SETTLED} 保留已结算（已出账）口径。通用费用无
 * 仓库归属，WMS 当前仓口径不计；OMS 子账号仓库范围收窄时同理不计，
 * 避免无归属费用越过仓库数据范围。人效/出库效率本期不做（裁定 3）。
 */
@Service
public class HomeRangeSummaryService {

    public enum FeeCaliber { INCURRED, SETTLED }

    public record FeeByCurrency(String currency, BigDecimal amount, long documentCount) {
    }

    public record WarehouseBreakdown(
            Long warehouseId,
            String warehouseTimezone,
            long inboundOrderCount,
            long outboundOrderCount,
            LocalDateTime rangeStartWarehouseLocalTime,
            LocalDateTime rangeEndWarehouseLocalTime,
            LocalDateTime latestOrderCreatedAtWarehouseLocalTime) {
    }

    public record HomeRangeSummary(
            String scope,
            Long warehouseId,
            Long customerId,
            LocalDate from,
            LocalDate to,
            String serverTimezone,
            String dayAttribution,
            long inboundOrderCount,
            long outboundOrderCount,
            FeeCaliber feeCaliber,
            String feeCaliberLabel,
            List<FeeByCurrency> feesByCurrency,
            List<WarehouseBreakdown> warehouseBreakdowns) {
    }

    private static final int MAX_RANGE_DAYS = 366;
    private static final Set<Long> NO_WAREHOUSE_FILTER = Set.of(-1L);

    private final InboundOrderRepository inboundOrderRepository;
    private final OutboundOrderRepository outboundOrderRepository;
    private final FeeDocumentRepository feeDocumentRepository;
    private final GenericFeeRecordRepository genericFeeRecordRepository;
    private final WarehouseRepository warehouseRepository;

    public HomeRangeSummaryService(InboundOrderRepository inboundOrderRepository,
                                   OutboundOrderRepository outboundOrderRepository,
                                   FeeDocumentRepository feeDocumentRepository,
                                   GenericFeeRecordRepository genericFeeRecordRepository,
                                   WarehouseRepository warehouseRepository) {
        this.inboundOrderRepository = inboundOrderRepository;
        this.outboundOrderRepository = outboundOrderRepository;
        this.feeDocumentRepository = feeDocumentRepository;
        this.genericFeeRecordRepository = genericFeeRecordRepository;
        this.warehouseRepository = warehouseRepository;
    }

    /** OMP：全租户。 */
    @Transactional(readOnly = true)
    public HomeRangeSummary forTenant(Long tenantId, LocalDate from, LocalDate to, FeeCaliber feeCaliber) {
        return summarize(tenantId, "ALL_TENANT", null, null, null, true, from, to, feeCaliber);
    }

    /** WMS：当前仓库。 */
    @Transactional(readOnly = true)
    public HomeRangeSummary forWarehouse(Long tenantId, Long warehouseId,
                                         LocalDate from, LocalDate to, FeeCaliber feeCaliber) {
        if (warehouseId == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "warehouseId 不能为空");
        }
        return summarize(tenantId, "WAREHOUSE", warehouseId, null, Set.of(warehouseId), false,
                from, to, feeCaliber);
    }

    /**
     * OMS：本客户。warehouseIds=null 不限仓（账号生效范围为全部）；
     * 非空集合按生效仓库收窄；空集合为无可见仓，单量/费用恒 0。
     */
    @Transactional(readOnly = true)
    public HomeRangeSummary forCustomer(Long tenantId, Long customerId, Collection<Long> warehouseIds,
                                        LocalDate from, LocalDate to, FeeCaliber feeCaliber) {
        return summarize(tenantId, "CUSTOMER", null, customerId, warehouseIds,
                warehouseIds == null, from, to, feeCaliber);
    }

    private HomeRangeSummary summarize(Long tenantId, String scope, Long warehouseId, Long customerId,
                                       Collection<Long> warehouseIds, boolean includeGenericFees,
                                       LocalDate requestedFrom, LocalDate requestedTo,
                                       FeeCaliber requestedFeeCaliber) {
        ZoneId serverZone = ZoneId.systemDefault();
        LocalDate[] range = resolveRange(requestedFrom, requestedTo, serverZone);
        LocalDate from = range[0];
        LocalDate to = range[1];
        FeeCaliber feeCaliber = requestedFeeCaliber == null ? FeeCaliber.INCURRED : requestedFeeCaliber;
        Instant fromInstant = from.atStartOfDay(serverZone).toInstant();
        Instant toExclusiveInstant = to.plusDays(1).atStartOfDay(serverZone).toInstant();

        boolean restrictWarehouses = warehouseIds != null;
        Collection<Long> warehouseFilter = restrictWarehouses && !warehouseIds.isEmpty()
                ? warehouseIds : NO_WAREHOUSE_FILTER;
        boolean noVisibleWarehouse = restrictWarehouses && warehouseIds.isEmpty();

        Map<Long, WarehouseAccumulator> byWarehouse = new LinkedHashMap<>();
        if (warehouseId != null) {
            byWarehouse.put(warehouseId, new WarehouseAccumulator());
        }
        if (!noVisibleWarehouse) {
            accumulateOrders(byWarehouse, inboundOrderRepository.homeRangeCountsByWarehouse(
                    tenantId, customerId, restrictWarehouses, warehouseFilter, fromInstant, toExclusiveInstant), true);
            accumulateOrders(byWarehouse, outboundOrderRepository.homeRangeCountsByWarehouse(
                    tenantId, customerId, restrictWarehouses, warehouseFilter, fromInstant, toExclusiveInstant), false);
        }

        List<FeeByCurrency> fees = noVisibleWarehouse ? List.of()
                : feesByCurrency(tenantId, customerId, restrictWarehouses, warehouseFilter,
                        includeGenericFees, feeCaliber, from, to);

        Map<Long, Warehouse> warehouses = new LinkedHashMap<>();
        if (!byWarehouse.isEmpty()) {
            warehouseRepository.findAllById(byWarehouse.keySet()).stream()
                    .filter(w -> tenantId.equals(w.getTenantId()))
                    .forEach(w -> warehouses.put(w.getId(), w));
        }
        List<WarehouseBreakdown> breakdowns = new ArrayList<>();
        long inboundTotal = 0;
        long outboundTotal = 0;
        for (Map.Entry<Long, WarehouseAccumulator> entry : byWarehouse.entrySet()) {
            WarehouseAccumulator acc = entry.getValue();
            inboundTotal += acc.inboundCount;
            outboundTotal += acc.outboundCount;
            Warehouse warehouse = warehouses.get(entry.getKey());
            String timezone = warehouse == null ? "UTC" : warehouse.getTimezone();
            ZoneId warehouseZone = zoneOrUtc(timezone);
            breakdowns.add(new WarehouseBreakdown(
                    entry.getKey(),
                    timezone,
                    acc.inboundCount,
                    acc.outboundCount,
                    LocalDateTime.ofInstant(fromInstant, warehouseZone),
                    LocalDateTime.ofInstant(toExclusiveInstant, warehouseZone),
                    acc.latestCreatedAt == null ? null
                            : LocalDateTime.ofInstant(acc.latestCreatedAt, warehouseZone)));
        }
        breakdowns.sort(Comparator.comparing(WarehouseBreakdown::warehouseId));

        return new HomeRangeSummary(
                scope, warehouseId, customerId, from, to,
                serverZone.getId(), "SERVER_DATE",
                inboundTotal, outboundTotal,
                feeCaliber,
                feeCaliber == FeeCaliber.SETTLED ? "已结算费用（已出账）" : "已产生费用",
                fees, breakdowns);
    }

    private LocalDate[] resolveRange(LocalDate from, LocalDate to, ZoneId serverZone) {
        LocalDate today = LocalDate.now(serverZone);
        LocalDate resolvedFrom = from;
        LocalDate resolvedTo = to;
        if (resolvedFrom == null && resolvedTo == null) {
            resolvedTo = today;
            resolvedFrom = today.minusDays(6);
        } else if (resolvedFrom == null) {
            resolvedFrom = resolvedTo.minusDays(6);
        } else if (resolvedTo == null) {
            resolvedTo = resolvedFrom.plusDays(6);
        }
        if (resolvedTo.isBefore(resolvedFrom)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "区间结束日期不能早于起始日期");
        }
        if (ChronoUnit.DAYS.between(resolvedFrom, resolvedTo) + 1 > MAX_RANGE_DAYS) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "自定义区间最长 " + MAX_RANGE_DAYS + " 日");
        }
        return new LocalDate[]{resolvedFrom, resolvedTo};
    }

    private void accumulateOrders(Map<Long, WarehouseAccumulator> byWarehouse,
                                  List<Object[]> rows, boolean inbound) {
        for (Object[] row : rows) {
            Long warehouseId = ((Number) row[0]).longValue();
            long count = ((Number) row[1]).longValue();
            Instant latest = (Instant) row[2];
            WarehouseAccumulator acc = byWarehouse.computeIfAbsent(
                    warehouseId, ignored -> new WarehouseAccumulator());
            if (inbound) {
                acc.inboundCount += count;
            } else {
                acc.outboundCount += count;
            }
            if (latest != null && (acc.latestCreatedAt == null || latest.isAfter(acc.latestCreatedAt))) {
                acc.latestCreatedAt = latest;
            }
        }
    }

    private List<FeeByCurrency> feesByCurrency(Long tenantId, Long customerId,
                                               boolean restrictWarehouses,
                                               Collection<Long> warehouseFilter,
                                               boolean includeGenericFees,
                                               FeeCaliber feeCaliber,
                                               LocalDate from, LocalDate to) {
        boolean settled = feeCaliber == FeeCaliber.SETTLED;
        Map<String, FeeAccumulator> byCurrency = new TreeMap<>();
        List<FeeDocument.Status> feeStatuses = settled
                ? List.of(FeeDocument.Status.POSTED)
                : List.of(FeeDocument.Status.BILLED, FeeDocument.Status.POSTED);
        accumulateFees(byCurrency, feeDocumentRepository.homeRangeFeesByCurrency(
                tenantId, customerId, restrictWarehouses, warehouseFilter, feeStatuses, settled, from, to));
        if (includeGenericFees) {
            List<GenericFeeRecord.Status> genericStatuses = settled
                    ? List.of(GenericFeeRecord.Status.BILLED)
                    : List.of(GenericFeeRecord.Status.UNBILLED, GenericFeeRecord.Status.BILLED);
            accumulateFees(byCurrency, genericFeeRecordRepository.homeRangeFeesByCurrency(
                    tenantId, customerId, genericStatuses, from, to));
        }
        return byCurrency.entrySet().stream()
                .map(e -> new FeeByCurrency(e.getKey(),
                        e.getValue().amount.setScale(4, RoundingMode.HALF_UP),
                        e.getValue().documentCount))
                .toList();
    }

    private void accumulateFees(Map<String, FeeAccumulator> byCurrency, List<Object[]> rows) {
        for (Object[] row : rows) {
            String currency = (String) row[0];
            BigDecimal amount = row[1] == null ? BigDecimal.ZERO : (BigDecimal) row[1];
            long count = ((Number) row[2]).longValue();
            FeeAccumulator acc = byCurrency.computeIfAbsent(currency, ignored -> new FeeAccumulator());
            acc.amount = acc.amount.add(amount);
            acc.documentCount += count;
        }
    }

    private ZoneId zoneOrUtc(String timezone) {
        if (timezone == null || timezone.isBlank()) {
            return ZoneId.of("UTC");
        }
        try {
            return ZoneId.of(timezone);
        } catch (DateTimeException e) {
            // 仓库时区原值仍随响应留痕；换算回落 UTC，不因脏时区打挂首页。
            return ZoneId.of("UTC");
        }
    }

    private static final class WarehouseAccumulator {
        private long inboundCount;
        private long outboundCount;
        private Instant latestCreatedAt;
    }

    private static final class FeeAccumulator {
        private BigDecimal amount = BigDecimal.ZERO;
        private long documentCount;
    }
}
