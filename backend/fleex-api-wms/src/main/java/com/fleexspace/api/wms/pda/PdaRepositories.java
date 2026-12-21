package com.fleexspace.api.wms.pda;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/** PDA 扫码动作仓储（设备/绑定令牌仓储在主数据层，OMP 设备管理面共用）。 */
interface PdaScanActionRepository extends JpaRepository<PdaScanAction, Long> {
    Optional<PdaScanAction> findByTenantIdAndDeviceIdAndClientActionId(
            Long tenantId, Long deviceId, String clientActionId);
}
