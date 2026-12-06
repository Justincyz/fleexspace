package com.fleexspace.masterdata.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** 仓库 / 库区 / 库位（WP-02）：★ 字段（code、currency）创建后不可改，服务层硬校验。 */
@Service
public class WarehouseService {

    private final WarehouseRepository warehouseRepository;
    private final ZoneRepository zoneRepository;
    private final LocationRepository locationRepository;
    private final AuditService auditService;

    public WarehouseService(WarehouseRepository warehouseRepository,
                            ZoneRepository zoneRepository,
                            LocationRepository locationRepository,
                            AuditService auditService) {
        this.warehouseRepository = warehouseRepository;
        this.zoneRepository = zoneRepository;
        this.locationRepository = locationRepository;
        this.auditService = auditService;
    }

    @Transactional
    public Warehouse createWarehouse(Long tenantId, String code, String name, String currency,
                                     String timezone, String address, String operator) {
        if (warehouseRepository.existsByTenantIdAndCode(tenantId, code)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "仓库编码已存在: " + code);
        }
        Warehouse w = new Warehouse();
        w.setTenantId(tenantId);
        w.setCode(code);
        w.setName(name);
        w.setCurrency(currency);
        w.setTimezone(timezone);
        w.setAddress(address);
        w.setCreatedBy(operator);
        Warehouse saved = warehouseRepository.save(w);
        auditService.record(tenantId, "EMPLOYEE", operator, "WAREHOUSE_CREATED",
                "Warehouse", String.valueOf(saved.getId()), "code=" + code);
        return saved;
    }

    /**
     * 更新仓库：name/timezone/address/enabled 可改；
     * 请求中携带与现值不同的 code 或 currency → 直接拒绝（★ 不可改，规格 §4.1 / WP-02 验收）。
     */
    @Transactional
    public Warehouse updateWarehouse(Long tenantId, Long warehouseId, String code, String name,
                                     String currency, String timezone, String address,
                                     Boolean enabled, String operator) {
        Warehouse w = getWarehouse(tenantId, warehouseId);
        if (code != null && !code.equals(w.getCode())) {
            throw new BizException(ErrorCode.IMMUTABLE_FIELD, "仓库编码创建后不可改: " + w.getCode());
        }
        if (currency != null && !currency.equals(w.getCurrency())) {
            throw new BizException(ErrorCode.IMMUTABLE_FIELD, "仓库结算币种创建后不可改: " + w.getCurrency());
        }
        if (name != null) {
            w.setName(name);
        }
        if (timezone != null) {
            w.setTimezone(timezone);
        }
        if (address != null) {
            w.setAddress(address);
        }
        if (enabled != null) {
            w.setEnabled(enabled);
        }
        w.setUpdatedBy(operator);
        return warehouseRepository.save(w);
    }

    @Transactional(readOnly = true)
    public Warehouse getWarehouse(Long tenantId, Long warehouseId) {
        Warehouse w = warehouseRepository.findById(warehouseId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "仓库不存在: " + warehouseId));
        if (!w.getTenantId().equals(tenantId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在: " + warehouseId);
        }
        return w;
    }

    @Transactional(readOnly = true)
    public List<Warehouse> listWarehouses(Long tenantId) {
        return warehouseRepository.findByTenantId(tenantId);
    }

    @Transactional
    public Zone createZone(Long tenantId, Long warehouseId, String code, Zone.ZoneType type, String operator) {
        getWarehouse(tenantId, warehouseId);
        if (zoneRepository.existsByTenantIdAndWarehouseIdAndCode(tenantId, warehouseId, code)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "库区编码在该仓库内已存在: " + code);
        }
        Zone zone = new Zone();
        zone.setTenantId(tenantId);
        zone.setWarehouseId(warehouseId);
        zone.setCode(code);
        zone.setType(type);
        zone.setCreatedBy(operator);
        return zoneRepository.save(zone);
    }

    @Transactional
    public Location createLocation(Long tenantId, Long zoneId, String code, boolean systemVirtual, String operator) {
        Zone zone = zoneRepository.findById(zoneId)
                .filter(z -> z.getTenantId().equals(tenantId))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库区不存在: " + zoneId));
        if (locationRepository.existsByTenantIdAndZoneIdAndCode(tenantId, zone.getId(), code)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "库位编码在该库区内已存在: " + code);
        }
        Location loc = new Location();
        loc.setTenantId(tenantId);
        loc.setZoneId(zone.getId());
        loc.setCode(code);
        loc.setSystemVirtual(systemVirtual);
        loc.setCreatedBy(operator);
        return locationRepository.save(loc);
    }

    @Transactional(readOnly = true)
    public List<Zone> listZones(Long tenantId, Long warehouseId) {
        return zoneRepository.findByTenantIdAndWarehouseId(tenantId, warehouseId);
    }

    @Transactional(readOnly = true)
    public List<Location> listLocations(Long tenantId, Long zoneId) {
        return locationRepository.findByTenantIdAndZoneId(tenantId, zoneId);
    }
}
