package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.ReturnLine;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.ReturnLineRepository;
import com.fleexspace.inbound.repo.ReturnOrderRepository;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.service.OmsAccountService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * OMS 退件客户维度查询面（契约 OMS v1.0.19 新增/收口）：补 frontend/README §40
 * 登记的两项后端缺口——退件列表端点缺失（real 模式只能 ID 直查）、详情/lines
 * 为租户维度未按客户定界。
 *
 * <p>范围口径与 OMS 入库列表（InboundQueryService §55）、OMS 异常件面
 * （ExceptionParcelQueryService §60）一致：客户范围由登录账号归属决定
 * （OmsAccountService.getAccount）——不接受客户端自报 customerId 扩权；账号
 * 不存在抛 ACCOUNT_NOT_FOUND；单据不存在或属他人客户一律按不存在处理
 * （NOT_FOUND「退件单不存在」，不泄露存在性）。本服务只有读方法；申请退货
 * 出库的客户定界写腿在 ReturnService.requestReturnOutboundForCustomer
 * （定界先于业务守卫）。</p>
 */
@Service
public class ReturnQueryService {

    /** 分页响应（与 InboundOrderPage 同形）：items 为本页单头，total 为同口径总数。 */
    public record ReturnOrderPage(List<ReturnOrder> items, long total, int page, int size) {
    }

    private final ReturnOrderRepository orderRepository;
    private final ReturnLineRepository lineRepository;
    private final OmsAccountService omsAccountService;

    public ReturnQueryService(ReturnOrderRepository orderRepository, ReturnLineRepository lineRepository,
                              OmsAccountService omsAccountService) {
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.omsAccountService = omsAccountService;
    }

    /**
     * OMS 退件单列表（客户维度，契约 OMS v1.0.19 新增）：账号定归属客户，客户只能
     * 见自己的退件单。筛选面与前端退货出库页 mock 列表逐项对齐（frontend/README
     * §40）：status / requested（退货出库申请标记）/ warehouseId 可选，keyword
     * 命中单号（docNo）或跟踪号（trackingNo、大小写不敏感子串），创建时间窗
     * [createdFrom, createdTo] 双闭（未给的一端以哨兵收口）；from 晚于 to 直接
     * 拒绝不静默。分页口径与 OMS 入库列表一致（page 0 起、size 1~200，非法
     * 直接拒绝）。只回单头，明细行走 lines 端点。
     */
    @Transactional(readOnly = true)
    public ReturnOrderPage pageForCustomer(Long tenantId, String account, ReturnOrder.Status status,
                                           Boolean requested, Long warehouseId, String keyword,
                                           Instant createdFrom, Instant createdTo, int page, int size) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        if (page < 0 || size < 1 || size > 200) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "分页参数非法：page 须 ≥ 0、size 须在 1~200 之间（收到 page=" + page + ", size=" + size + "）");
        }
        if (createdFrom != null && createdTo != null && createdFrom.isAfter(createdTo)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "创建时间窗非法：createdFrom 须不晚于 createdTo（收到 from=" + createdFrom
                            + ", to=" + createdTo + "）");
        }
        String keywordPattern = keyword == null || keyword.isBlank()
                ? null : "%" + escapeLike(keyword.trim().toLowerCase()) + "%";
        Instant fromBound = createdFrom == null ? Instant.EPOCH : createdFrom;
        Instant toBound = createdTo == null ? Instant.parse("9999-12-31T23:59:59Z") : createdTo;
        Page<ReturnOrder> result = orderRepository.pageForCustomer(
                tenantId, acc.getCustomerId(), status, requested, warehouseId, keywordPattern,
                fromBound, toBound, PageRequest.of(page, size));
        return new ReturnOrderPage(result.getContent(), result.getTotalElements(), page, size);
    }

    /**
     * OMS 退件单详情（客户维度，契约 OMS v1.0.19 定界收口）：范围守卫与列表同
     * 口径（账号定归属客户）；单据不存在、或单据属他人客户，一律按不存在处理
     * （NOT_FOUND，不泄露他客户单据存在性——与 §55/§60 同口径）。此前本面为
     * 租户维度（仅 tenantId 收口），本包收口后与 OMS 其余客户面一致。
     */
    @Transactional(readOnly = true)
    public ReturnOrder getForCustomer(Long tenantId, String account, Long returnId) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        return orderRepository.findByTenantIdAndId(tenantId, returnId)
                .filter(o -> o.getCustomerId().equals(acc.getCustomerId()))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退件单不存在: " + returnId));
    }

    /** OMS 退件单明细行（客户维度）：先按 getForCustomer 定界（他人单 404），再回行集。 */
    @Transactional(readOnly = true)
    public List<ReturnLine> listLinesForCustomer(Long tenantId, String account, Long returnId) {
        getForCustomer(tenantId, account, returnId);
        return lineRepository.findByTenantIdAndReturnOrderId(tenantId, returnId);
    }

    /** 深挖三十四轮：WMS 退件详情（单头 + 明细行，作业台三页签数据源）。 */
    public record ReturnOrderDetail(ReturnOrder order, List<ReturnLine> lines) {
    }

    /**
     * 深挖三十四轮：WMS 退件列表（仓库维度）——此前 WMS 只有动作端点、
     * 无列表/详情读面，前三页签 real 恒演示数据。分页口径与 OMS 面一致
     * （page 0 起、size 1~200 非法明示），keyword 命中单号/跟踪号字面子串。
     */
    @Transactional(readOnly = true)
    public ReturnOrderPage pageForWarehouse(Long tenantId, Long warehouseId,
                                            ReturnOrder.Status status, String keyword,
                                            int page, int size) {
        if (page < 0 || size < 1 || size > 200) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "分页参数非法：page 须 ≥ 0、size 须在 1~200 之间（收到 page=" + page + ", size=" + size + "）");
        }
        String keywordPattern = keyword == null || keyword.isBlank()
                ? null : "%" + escapeLike(keyword.trim().toLowerCase()) + "%";
        Page<ReturnOrder> result = orderRepository.pageForWarehouse(
                tenantId, warehouseId, status, keywordPattern, PageRequest.of(page, size));
        return new ReturnOrderPage(result.getContent(), result.getTotalElements(), page, size);
    }

    /** 深挖三十四轮：WMS 退件详情（租户维度，不存在 404 明示）。 */
    @Transactional(readOnly = true)
    public ReturnOrderDetail detailForTenant(Long tenantId, Long returnId) {
        ReturnOrder order = orderRepository.findByTenantIdAndId(tenantId, returnId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退件单不存在: " + returnId));
        return new ReturnOrderDetail(order,
                lineRepository.findByTenantIdAndReturnOrderId(tenantId, returnId));
    }

    /** LIKE 通配符转义（深挖 §118，同 AuditService 口径）：%/_/\ 按字面匹配。 */
    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
