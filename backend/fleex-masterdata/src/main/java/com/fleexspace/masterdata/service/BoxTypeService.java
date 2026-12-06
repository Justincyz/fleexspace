package com.fleexspace.masterdata.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.BoxType;
import com.fleexspace.masterdata.repo.BoxTypeRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/** 箱型主数据（TC-WP02-008）：自定义箱条码、客户内唯一、被引用删除拦截（SPI）。 */
@Service
public class BoxTypeService {

    private final BoxTypeRepository repository;
    private final CustomerService customerService;
    private final AuditService auditService;
    private final ObjectProvider<BoxTypeReferenceChecker> referenceChecker;

    public BoxTypeService(BoxTypeRepository repository,
                          CustomerService customerService,
                          AuditService auditService,
                          ObjectProvider<BoxTypeReferenceChecker> referenceChecker) {
        this.repository = repository;
        this.customerService = customerService;
        this.auditService = auditService;
        this.referenceChecker = referenceChecker;
    }

    @Transactional
    public BoxType createBoxType(Long tenantId, Long customerId, String barcode, String name,
                                 BigDecimal lengthCm, BigDecimal widthCm, BigDecimal heightCm,
                                 BigDecimal weightKg, String operator) {
        customerService.getCustomer(tenantId, customerId);
        if (repository.existsByTenantIdAndCustomerIdAndBarcode(tenantId, customerId, barcode)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "箱条码在该客户内已存在: " + barcode);
        }
        BoxType box = new BoxType();
        box.setTenantId(tenantId);
        box.setCustomerId(customerId);
        box.setBarcode(barcode);
        box.setName(name);
        box.setLengthCm(lengthCm);
        box.setWidthCm(widthCm);
        box.setHeightCm(heightCm);
        box.setWeightKg(weightKg);
        box.setCreatedBy(operator);
        BoxType saved = repository.save(box);
        auditService.record(tenantId, "OMS_ACCOUNT", operator, "BOX_TYPE_CREATED",
                "BoxType", String.valueOf(saved.getId()), "barcode=" + barcode);
        return saved;
    }

    /** 删除箱型：被入库单引用（WP-04 接入 SPI 后生效）→ 拦截；未引用 → 放行。 */
    @Transactional
    public void deleteBoxType(Long tenantId, Long boxTypeId, String operator) {
        BoxType box = repository.findByTenantIdAndId(tenantId, boxTypeId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "箱型不存在: " + boxTypeId));
        BoxTypeReferenceChecker checker = referenceChecker.getIfAvailable();
        if (checker != null && checker.isReferenced(tenantId, boxTypeId)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "箱型已被入库单引用，不可删除: " + box.getBarcode());
        }
        repository.delete(box);
        auditService.record(tenantId, "OMS_ACCOUNT", operator, "BOX_TYPE_DELETED",
                "BoxType", String.valueOf(boxTypeId), "barcode=" + box.getBarcode());
    }

    @Transactional(readOnly = true)
    public List<BoxType> listByCustomer(Long tenantId, Long customerId) {
        return repository.findByTenantIdAndCustomerId(tenantId, customerId);
    }
}
