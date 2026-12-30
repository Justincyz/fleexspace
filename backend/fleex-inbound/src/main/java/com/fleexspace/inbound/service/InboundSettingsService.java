package com.fleexspace.inbound.service;

import com.fleexspace.common.jpa.AdvisoryLock;
import org.springframework.beans.factory.annotation.Autowired;

import com.fleexspace.inbound.domain.InboundWarehouseSettings;
import com.fleexspace.inbound.repo.InboundWarehouseSettingsRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 仓库级入库设置（超收开关等）。默认关闭超收，与领星 WMS 设置默认口径一致。 */
@Service
public class InboundSettingsService {

    @Autowired AdvisoryLock advisoryLock;

    private final InboundWarehouseSettingsRepository repository;

    public InboundSettingsService(InboundWarehouseSettingsRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public InboundWarehouseSettings setAllowOverReceipt(Long tenantId, Long warehouseId, boolean allow,
                                                        String operator) {
        InboundWarehouseSettings settings = getOrCreate(tenantId, warehouseId, operator);
        settings.setAllowOverReceipt(allow);
        settings.setUpdatedBy(operator);
        return repository.save(settings);
    }

    @Transactional(readOnly = true)
    public boolean isOverReceiptAllowed(Long tenantId, Long warehouseId) {
        return repository.findByTenantIdAndWarehouseId(tenantId, warehouseId)
                .map(InboundWarehouseSettings::isAllowOverReceipt)
                .orElse(false);
    }

    private InboundWarehouseSettings getOrCreate(Long tenantId, Long warehouseId, String operator) {
        advisoryLock.lock("inbound-settings:" + tenantId + ":" + warehouseId); // 深挖五十五
        return repository.findByTenantIdAndWarehouseId(tenantId, warehouseId)
                .orElseGet(() -> {
                    InboundWarehouseSettings created = new InboundWarehouseSettings();
                    created.setTenantId(tenantId);
                    created.setWarehouseId(warehouseId);
                    created.setCreatedBy(operator);
                    created.setUpdatedBy(operator);
                    return repository.save(created);
                });
    }
}
