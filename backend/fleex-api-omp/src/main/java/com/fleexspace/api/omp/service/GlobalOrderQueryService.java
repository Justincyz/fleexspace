package com.fleexspace.api.omp.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.ReturnOrderRepository;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.domain.WorkTicket;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.WorkTicketRepository;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.TransshipmentOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.repo.TransshipmentOrderRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * OMP 全局订单非认领监管读面（深挖三十五轮，承接 frontend §125/§126 登记
 * 「全局订单非认领面仍待后端」）：到货通知（ARRIVAL）/ 一件代发出库
 * （OUTBOUND）/ 备货中转（STOCKING）/ 退件（RETURNS）四类单据统一行形
 * 租户维度分页 + 详情，只读监管、无写入口。认领页签已有专面（A25）不在此；
 * 工单页签（TICKET）自深挖三十六轮工单实体立项后接通真实行
 * （secondaryStatus=工单类别、trackingNo=关联单号、routingTrace=标题）。
 *
 * <p>状态口径：出库行 status=OMS 状态、secondaryStatus=WMS 状态（双状态机
 * 三端同源呈现）；其余三类 secondaryStatus 为 null。status 筛选按各类自身
 * 状态枚举解析，非法值明示拒绝不静默空结果。keyword 命中单号（到货/退件
 * 另含跟踪号），大小写不敏感子串、LIKE 通配转义（D-84-01）。客户/仓库
 * 代码经目录回填，目录缺失时代码为 null 不伪造。</p>
 */
@Service
public class GlobalOrderQueryService {

    public enum Kind { ARRIVAL, OUTBOUND, STOCKING, RETURNS, TICKET }

    public record GlobalOrderRow(Kind kind, Long id, String docNo, Long customerId, String customerCode,
                                 Long warehouseId, String warehouseCode, String status, String secondaryStatus,
                                 String trackingNo, String routingCarrier, Integer routingZone,
                                 String routingTrace, Instant createdAt, Instant updatedAt) {
    }

    public record GlobalOrderPage(List<GlobalOrderRow> items, long total, int page, int size) {
    }

    private final InboundOrderRepository inboundRepository;
    private final OutboundOrderRepository outboundRepository;
    private final TransshipmentOrderRepository transshipmentRepository;
    private final ReturnOrderRepository returnRepository;
    private final WorkTicketRepository ticketRepository;
    private final CustomerRepository customerRepository;
    private final WarehouseRepository warehouseRepository;

    public GlobalOrderQueryService(InboundOrderRepository inboundRepository,
                                   OutboundOrderRepository outboundRepository,
                                   TransshipmentOrderRepository transshipmentRepository,
                                   ReturnOrderRepository returnRepository,
                                   WorkTicketRepository ticketRepository,
                                   CustomerRepository customerRepository,
                                   WarehouseRepository warehouseRepository) {
        this.inboundRepository = inboundRepository;
        this.outboundRepository = outboundRepository;
        this.transshipmentRepository = transshipmentRepository;
        this.returnRepository = returnRepository;
        this.ticketRepository = ticketRepository;
        this.customerRepository = customerRepository;
        this.warehouseRepository = warehouseRepository;
    }

    @Transactional(readOnly = true)
    public GlobalOrderPage page(Long tenantId, Kind kind, String status, Long customerId,
                                Long warehouseId, String keyword, int page, int size) {
        if (page < 0 || size < 1 || size > 200) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "分页参数非法：page 须 ≥ 0、size 须在 1~200 之间（收到 page=" + page + ", size=" + size + "）");
        }
        String pattern = keyword == null || keyword.isBlank()
                ? null : "%" + escapeLike(keyword.trim().toLowerCase()) + "%";
        PageRequest pageable = PageRequest.of(page, size);
        return switch (kind) {
            case ARRIVAL -> toPage(inboundRepository.pageForGlobalOrders(tenantId,
                    parseStatus(InboundOrder.Status.class, status, kind), customerId, warehouseId,
                    pattern, pageable), o -> row(tenantId, kind, o.getId(), o.getDocNo(), o.getCustomerId(),
                    o.getWarehouseId(), o.getStatus().name(), null, o.getTrackingNo(), null, null, null,
                    o.getCreatedAt(), o.getUpdatedAt()));
            case OUTBOUND -> toPage(outboundRepository.pageForGlobalOrders(tenantId,
                    parseStatus(OutboundOrder.OmsStatus.class, status, kind), customerId, warehouseId,
                    pattern, pageable), o -> outboundRow(tenantId, o));
            case STOCKING -> toPage(transshipmentRepository.pageForGlobalOrders(tenantId,
                    parseStatus(TransshipmentOrder.Status.class, status, kind), customerId, warehouseId,
                    pattern, pageable), o -> row(tenantId, kind, o.getId(), o.getDocNo(), o.getCustomerId(),
                    o.getWarehouseId(), o.getStatus().name(), null, null, null, null, null,
                    o.getCreatedAt(), o.getUpdatedAt()));
            case RETURNS -> toPage(returnRepository.pageForGlobalOrders(tenantId,
                    parseStatus(ReturnOrder.Status.class, status, kind), customerId, warehouseId,
                    pattern, pageable), o -> row(tenantId, kind, o.getId(), o.getDocNo(), o.getCustomerId(),
                    o.getWarehouseId(), o.getStatus().name(), null, o.getTrackingNo(), null, null, null,
                    o.getCreatedAt(), o.getUpdatedAt()));
            case TICKET -> toPage(ticketRepository.pageTickets(tenantId,
                    parseStatus(WorkTicket.Status.class, status, kind), customerId, warehouseId,
                    pattern, pageable), o -> row(tenantId, kind, o.getId(), o.getDocNo(),
                    o.getCustomerId(), o.getWarehouseId(), o.getStatus().name(),
                    o.getCategory().name(), o.getRelatedDocNo(), null, null,
                    o.getTitle(), o.getCreatedAt(), o.getUpdatedAt()));
        };
    }

    @Transactional(readOnly = true)
    public GlobalOrderRow detail(Long tenantId, Kind kind, Long id) {
        return switch (kind) {
            case ARRIVAL -> inboundRepository.findByTenantIdAndId(tenantId, id)
                    .map(o -> row(tenantId, kind, o.getId(), o.getDocNo(), o.getCustomerId(),
                            o.getWarehouseId(), o.getStatus().name(), null, o.getTrackingNo(),
                            null, null, null, o.getCreatedAt(), o.getUpdatedAt()))
                    .orElseThrow(() -> notFound(kind, id));
            case OUTBOUND -> outboundRepository.findByTenantIdAndId(tenantId, id)
                    .map(o -> outboundRow(tenantId, o))
                    .orElseThrow(() -> notFound(kind, id));
            case STOCKING -> transshipmentRepository.findByTenantIdAndId(tenantId, id)
                    .map(o -> row(tenantId, kind, o.getId(), o.getDocNo(), o.getCustomerId(),
                            o.getWarehouseId(), o.getStatus().name(), null, null,
                            null, null, null, o.getCreatedAt(), o.getUpdatedAt()))
                    .orElseThrow(() -> notFound(kind, id));
            case RETURNS -> returnRepository.findByTenantIdAndId(tenantId, id)
                    .map(o -> row(tenantId, kind, o.getId(), o.getDocNo(), o.getCustomerId(),
                            o.getWarehouseId(), o.getStatus().name(), null, o.getTrackingNo(),
                            null, null, null, o.getCreatedAt(), o.getUpdatedAt()))
                    .orElseThrow(() -> notFound(kind, id));
            case TICKET -> ticketRepository.findByTenantIdAndId(tenantId, id)
                    .map(o -> row(tenantId, kind, o.getId(), o.getDocNo(), o.getCustomerId(),
                            o.getWarehouseId(), o.getStatus().name(), o.getCategory().name(),
                            o.getRelatedDocNo(), null, null, o.getTitle(),
                            o.getCreatedAt(), o.getUpdatedAt()))
                    .orElseThrow(() -> notFound(kind, id));
        };
    }

    private GlobalOrderRow outboundRow(Long tenantId, OutboundOrder o) {
        return row(tenantId, Kind.OUTBOUND, o.getId(), o.getDocNo(), o.getCustomerId(),
                o.getWarehouseId(), o.getOmsStatus().name(), o.getWmsStatus().name(), null,
                o.getRoutingCarrier(), o.getRoutingZone(), o.getRoutingTrace(),
                o.getCreatedAt(), o.getUpdatedAt());
    }

    private GlobalOrderRow row(Long tenantId, Kind kind, Long id, String docNo, Long customerId,
                               Long warehouseId, String status, String secondaryStatus, String trackingNo,
                               String routingCarrier, Integer routingZone, String routingTrace,
                               Instant createdAt, Instant updatedAt) {
        return new GlobalOrderRow(kind, id, docNo, customerId,
                customerId == null ? null : customerRepository.findByTenantIdAndId(tenantId, customerId)
                        .map(c -> c.getCode()).orElse(null),
                warehouseId,
                warehouseId == null ? null : warehouseRepository.findByTenantIdAndId(tenantId, warehouseId)
                        .map(w -> w.getCode()).orElse(null),
                status, secondaryStatus, trackingNo, routingCarrier, routingZone, routingTrace,
                createdAt, updatedAt);
    }

    private <T> GlobalOrderPage toPage(Page<T> page, Function<T, GlobalOrderRow> mapper) {
        return new GlobalOrderPage(page.getContent().stream().map(mapper).collect(Collectors.toList()),
                page.getTotalElements(), page.getNumber(), page.getSize());
    }

    private <E extends Enum<E>> E parseStatus(Class<E> type, String status, Kind kind) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, status.trim());
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "全局订单状态非法（kind=" + kind + "）: " + status);
        }
    }

    private BizException notFound(Kind kind, Long id) {
        return new BizException(ErrorCode.NOT_FOUND, "全局订单不存在（kind=" + kind + ", id=" + id + "）");
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
