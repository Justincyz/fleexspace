package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.repo.ProductRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * WMS 新品维护（TC-WP04-007）：新产品首入仓时收货被门挡下，产品进本队列；
 * 维护实测尺寸/重量后门放行——放行判定以产品 newPending 标志为准（InboundService 收货时复检），
 * 入库单上的阻塞原因留痕在下一次收货成功时清除。
 */
@Service
public class NewProductMaintenanceService {

    private final InboundOrderRepository orderRepository;
    private final InboundLineRepository lineRepository;
    private final ProductRepository productRepository;

    public NewProductMaintenanceService(InboundOrderRepository orderRepository,
                                        InboundLineRepository lineRepository,
                                        ProductRepository productRepository) {
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.productRepository = productRepository;
    }

    /** 待维护队列：出现在本仓待入库/收货中入库单行内、且仍未维护的产品。 */
    @Transactional(readOnly = true)
    public List<Product> listPendingQueue(Long tenantId, Long warehouseId) {
        Set<Long> productIds = new LinkedHashSet<>();
        for (InboundOrder order : orderRepository.findByTenantIdAndWarehouseIdAndStatusIn(tenantId, warehouseId,
                List.of(InboundOrder.Status.SUBMITTED, InboundOrder.Status.RECEIVING))) {
            lineRepository.findByTenantIdAndInboundOrderId(tenantId, order.getId())
                    .forEach(line -> productIds.add(line.getProductId()));
        }
        return productIds.stream()
                .map(id -> productRepository.findByTenantIdAndId(tenantId, id).orElse(null))
                .filter(p -> p != null && p.isNewPending())
                .toList();
    }

    @Transactional
    public Product maintain(Long tenantId, Long productId, BigDecimal lengthCm, BigDecimal widthCm,
                            BigDecimal heightCm, BigDecimal weightKg, String operator) {
        // 矩阵四批 C 组实测修复：实测尺寸/重量非正此前照单全收并清 newPending 放行收货，
        // 零/负尺寸进计费基数成无落点异常；维护前整组校验明示拒绝且不放行。
        if (lengthCm == null || widthCm == null || heightCm == null || weightKg == null
                || lengthCm.signum() <= 0 || widthCm.signum() <= 0
                || heightCm.signum() <= 0 || weightKg.signum() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "新品维护实测尺寸与重量必须为正: 长" + lengthCm + " 宽" + widthCm
                            + " 高" + heightCm + " 重" + weightKg);
        }
        Product product = productRepository.findByTenantIdAndId(tenantId, productId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "产品不存在: " + productId));
        product.setMeasuredLengthCm(lengthCm);
        product.setMeasuredWidthCm(widthCm);
        product.setMeasuredHeightCm(heightCm);
        product.setMeasuredWeightKg(weightKg);
        product.setNewPending(false);
        product.setUpdatedBy(operator);
        return productRepository.save(product);
    }
}
