package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.ClaimOrder;
import com.fleexspace.inbound.repo.ClaimOrderRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 认领单监管读面（盘点 A25，QA 第 65 轮未覆盖登记）：此前认领单只有 WMS 建单/
 * 详情、OMS 客户清单，OMP 无读面——运营监管待认领/已认领/到期单无从取数，
 * TC-WP10-001 残腿黑盒不可达。本服务补租户维度列表（筛选 + 分页）与详情，
 * 口径与 OMP 入库单列表（InboundQueryService.pageForTenant）一致。
 */
@Service
public class ClaimQueryService {

    private final ClaimOrderRepository claimRepository;

    public ClaimQueryService(ClaimOrderRepository claimRepository) {
        this.claimRepository = claimRepository;
    }

    /** 分页响应（与 InboundOrderPage 同形）：items 为本页单头，total 为同口径总数。 */
    public record ClaimOrderPage(List<ClaimOrder> items, long total, int page, int size) {
    }

    /**
     * OMP 认领单列表（租户维度监管）：status / customerId / warehouseId 可选筛选
     * （null = 不过滤），keyword 命中单号（docNo）或跟踪号（trackingNo、大小写
     * 不敏感子串），按 id 降序服务端分页；page 0 起、size 1~200，参数非法直接
     * 拒绝不静默钳制。只回单头，行级数据走详情端点。
     */
    @Transactional(readOnly = true)
    public ClaimOrderPage pageForTenant(Long tenantId, ClaimOrder.Status status, Long customerId,
                                        Long warehouseId, String keyword, int page, int size) {
        if (page < 0 || size < 1 || size > 200) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "分页参数非法：page 须 ≥ 0、size 须在 1~200 之间（收到 page=" + page + ", size=" + size + "）");
        }
        String keywordPattern = keyword == null || keyword.isBlank()
                ? null : "%" + escapeLike(keyword.trim().toLowerCase()) + "%";
        Page<ClaimOrder> result = claimRepository.pageForTenant(
                tenantId, status, customerId, warehouseId, keywordPattern, PageRequest.of(page, size));
        return new ClaimOrderPage(result.getContent(), result.getTotalElements(), page, size);
    }

    /** OMP 认领单详情：单据不存在或属其他租户一律 NOT_FOUND（不泄露存在性）。 */
    @Transactional(readOnly = true)
    public ClaimOrder getForTenant(Long tenantId, Long claimId) {
        return claimRepository.findByTenantIdAndId(tenantId, claimId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "认领单不存在: " + claimId));
    }

    /** LIKE 通配符转义（深挖 §118，同 AuditService 口径）：%/_/\ 按字面匹配。 */
    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
