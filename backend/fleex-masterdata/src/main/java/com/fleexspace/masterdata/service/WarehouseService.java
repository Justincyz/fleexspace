// 文件说明：仓库/库区/库位主数据服务（WP-02）。用途：仓库建改、库区库位建删列、
// 停用仓守卫、库位目录与质量映射；★字段创建后不可改、系统虚拟对象受保护。
// 来源：规格 §4.1 与领星批次实测；关联 WarehouseController（OMP REST 面）。
// 2026-12-31 矩阵四批 A 组黑盒发现：listZones/listLocations 对不存在父级静默回空表，
// 与 billDocuments/listLocationDirectory「不存在明示 404」口径不一致，改为先校验父级。
package com.fleexspace.masterdata.service;

import com.fleexspace.common.domain.CurrencyCodes;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.beans.factory.ObjectProvider;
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
    private final ObjectProvider<LocationReferenceChecker> locationReferenceChecker;

    public WarehouseService(WarehouseRepository warehouseRepository,
                            ZoneRepository zoneRepository,
                            LocationRepository locationRepository,
                            AuditService auditService,
                            ObjectProvider<LocationReferenceChecker> locationReferenceChecker) {
        this.warehouseRepository = warehouseRepository;
        this.zoneRepository = zoneRepository;
        this.locationRepository = locationRepository;
        this.auditService = auditService;
        this.locationReferenceChecker = locationReferenceChecker;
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
        w.setCurrency(CurrencyCodes.normalize(currency));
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
        if (currency != null && !CurrencyCodes.normalize(currency).equals(w.getCurrency())) {
            throw new BizException(ErrorCode.IMMUTABLE_FIELD, "仓库结算币种创建后不可改: " + w.getCurrency());
        }
        // 深挖二十轮：仓库更新（含启停）此前零审计，与创建/库区库位删除不对称
        java.util.List<String> changed = new java.util.ArrayList<>();
        boolean prevEnabled = w.isEnabled();
        if (name != null) {
            w.setName(name);
            changed.add("name");
        }
        if (timezone != null) {
            w.setTimezone(timezone);
            changed.add("timezone");
        }
        if (address != null) {
            w.setAddress(address);
            changed.add("address");
        }
        if (enabled != null) {
            w.setEnabled(enabled);
            changed.add("enabled");
        }
        w.setUpdatedBy(operator);
        Warehouse saved = warehouseRepository.save(w);
        auditService.record(tenantId, "EMPLOYEE", operator, "WAREHOUSE_UPDATED",
                "Warehouse", String.valueOf(warehouseId),
                "code=" + w.getCode() + " fields=" + String.join(",", changed)
                        + (enabled != null ? " enabled=" + prevEnabled + "->" + enabled : ""));
        return saved;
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
        return createZone(tenantId, warehouseId, code, type, false, operator);
    }

    @Transactional
    public Zone createZone(Long tenantId, Long warehouseId, String code, Zone.ZoneType type,
                           boolean systemVirtual, String operator) {
        // D-20-01 同类排查：库区类型落 md_zone.type NOT NULL 列且决定库存质量归属
        // （正品/次品），无「常规缺省」口径——省略须明示拦截，不许直传 null 落库回 500，
        // 更不许静默默认成正品区（次品区误建为正品区的运营风险）。
        if (type == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "库区类型不能为空（POSITIVE 正品区 / DEFECTIVE 次品区）");
        }
        getWarehouse(tenantId, warehouseId);
        if (zoneRepository.existsByTenantIdAndWarehouseIdAndCode(tenantId, warehouseId, code)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "库区编码在该仓库内已存在: " + code);
        }
        Zone zone = new Zone();
        zone.setTenantId(tenantId);
        zone.setWarehouseId(warehouseId);
        zone.setCode(code);
        zone.setType(type);
        zone.setSystemVirtual(systemVirtual);
        zone.setCreatedBy(operator);
        Zone saved = zoneRepository.save(zone);
        // 深挖二十轮：库区创建此前零审计（删除有审计，不对称）
        auditService.record(tenantId, "EMPLOYEE", operator, "ZONE_CREATED",
                "Zone", String.valueOf(saved.getId()),
                "warehouseId=" + warehouseId + " code=" + code + " type=" + type);
        return saved;
    }

    /**
     * 停用仓服务端守卫（TC-WP02-001 服务端腿，总控裁定 2026-12-08）：新建业务单据
     * （入库单 / 出库单 / 转运单 / 人工建退件单）引用仓库时调用——仓库不存在回
     * NOT_FOUND（getWarehouse 口径）；已停用回 WAREHOUSE_DISABLED 明示拦截，
     * 不许仅靠前端下拉过滤（B9 探针实测：停用仓经 OMS 建入库单曾 200 建单成功）。
     * 历史单据的后续作业（收货/上架/出库处理等）不走本守卫：停用仓内既有单据与
     * 库存仍须可出清（异常必有落点），守卫只拦「新建引用」。
     */
    // 深挖五十三轮：noRollbackFor 使池放行 savepoint 内的守卫拒绝不毒化
    // 外层事务，RELEASE_HELD 落点可随外层提交（同 InPoolTx 口径）
    @Transactional(readOnly = true, noRollbackFor = BizException.class)
    public Warehouse assertWarehouseEnabled(Long tenantId, Long warehouseId) {
        Warehouse w = getWarehouse(tenantId, warehouseId);
        if (!w.isEnabled()) {
            throw new BizException(ErrorCode.WAREHOUSE_DISABLED,
                    "仓库已停用，不可新建业务单据: " + w.getCode());
        }
        return w;
    }

    /**
     * 业务下拉数据源（TC-WP02-001）：仅启用仓——停用仓不得进业务下拉与 OMS 建单页；
     * 历史单据查全量走 listWarehouses（含停用）。
     */
    @Transactional(readOnly = true)
    public List<Warehouse> listBusinessWarehouses(Long tenantId) {
        return warehouseRepository.findByTenantId(tenantId).stream()
                .filter(Warehouse::isEnabled)
                .toList();
    }

    /**
     * 删除库区：系统虚拟库区受保护、不可删（TC-WP02-009）；
     * 下有库位须先清空（D-102-01，与 UI 删除确认文案「库区下库位须先清空」一致）——
     * md_location 无 FK，直删会孤儿化库位（按区回读不再呈现，无落点无队列），明示拦截。
     */
    @Transactional
    public void deleteZone(Long tenantId, Long zoneId, String operator) {
        Zone zone = zoneRepository.findByTenantIdAndId(tenantId, zoneId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库区不存在: " + zoneId));
        if (zone.isSystemVirtual()) {
            throw new BizException(ErrorCode.SYSTEM_OBJECT_PROTECTED,
                    "系统虚拟库区不可删除: " + zone.getCode());
        }
        long locationCount = locationRepository.countByTenantIdAndZoneId(tenantId, zoneId);
        if (locationCount > 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "库区下尚有库位，须先清空库位再删除库区: " + zone.getCode()
                            + "（" + locationCount + " 个库位）");
        }
        zoneRepository.delete(zone);
        auditService.record(tenantId, "EMPLOYEE", operator, "ZONE_DELETED",
                "Zone", String.valueOf(zoneId), "code=" + zone.getCode());
    }

    /**
     * 删除库位：系统虚拟库位受保护、不可删（TC-WP02-009）；
     * 已被库存账本引用不可删（D-102-01 同类删除面排查，SPI 判定同产品/箱型口径）——
     * 直删会孤儿化账本行（location_id 无 FK），明示拦截。
     */
    @Transactional
    public void deleteLocation(Long tenantId, Long locationId, String operator) {
        Location loc = locationRepository.findByTenantIdAndId(tenantId, locationId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库位不存在: " + locationId));
        if (loc.isSystemVirtual()) {
            throw new BizException(ErrorCode.SYSTEM_OBJECT_PROTECTED,
                    "系统虚拟库位不可删除: " + loc.getCode());
        }
        LocationReferenceChecker checker = locationReferenceChecker.getIfAvailable();
        if (checker != null && checker.isReferenced(tenantId, locationId)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "库位已被库存账本引用，不可删除: " + loc.getCode());
        }
        locationRepository.delete(loc);
        auditService.record(tenantId, "EMPLOYEE", operator, "LOCATION_DELETED",
                "Location", String.valueOf(locationId), "code=" + loc.getCode());
    }

    /**
     * 业务可选库位：排除系统虚拟库位——虚拟位是异常/暂存落点，只能由系统流程写入，
     * 不得被业务单据误选（TC-WP02-009）。
     */
    @Transactional(readOnly = true)
    public List<Location> listLocationsForBusiness(Long tenantId, Long zoneId) {
        return locationRepository.findByTenantIdAndZoneId(tenantId, zoneId).stream()
                .filter(l -> !l.isSystemVirtual())
                .toList();
    }

    /**
     * 库位的质量映射（TC-WP02-009）：库位质量由所属库区类型决定——
     * 正品区库位 ↔ 正品、次品区库位 ↔ 次品，次品只能入次品区即由此映射保证。
     */
    @Transactional(readOnly = true)
    public Zone.ZoneType zoneTypeOfLocation(Long tenantId, Long locationId) {
        Location loc = locationRepository.findByTenantIdAndId(tenantId, locationId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库位不存在: " + locationId));
        Zone zone = zoneRepository.findByTenantIdAndId(tenantId, loc.getZoneId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库区不存在: " + loc.getZoneId()));
        return zone.getType();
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
        Location saved = locationRepository.save(loc);
        // 深挖二十轮：库位创建此前零审计（删除有审计，不对称）
        auditService.record(tenantId, "EMPLOYEE", operator, "LOCATION_CREATED",
                "Location", String.valueOf(saved.getId()),
                "zoneId=" + zone.getId() + " code=" + code);
        return saved;
    }

    @Transactional(readOnly = true)
    public List<Zone> listZones(Long tenantId, Long warehouseId) {
        getWarehouse(tenantId, warehouseId); // 矩阵四批：仓不存在明示 404，不静默回空表冒充无库区
        return zoneRepository.findByTenantIdAndWarehouseId(tenantId, warehouseId);
    }

    @Transactional(readOnly = true)
    public List<Location> listLocations(Long tenantId, Long zoneId) {
        zoneRepository.findByTenantIdAndId(tenantId, zoneId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库区不存在: " + zoneId));
        return locationRepository.findByTenantIdAndZoneId(tenantId, zoneId);
    }

    /**
     * 库位目录条目（目录/列表端点补齐包）：把库位 id 解析为代码呈现所需的扁平字段——
     * 库位代码 + 所属库区代码/类型 + 所属仓库，一次下发免页面逐级拼装。
     */
    public record LocationDirectoryEntry(Long id, String code, Long zoneId, String zoneCode,
                                         Zone.ZoneType zoneType, Long warehouseId, boolean enabled,
                                         boolean systemVirtual) {
    }

    /**
     * 库位目录·WMS（按仓）：含系统虚拟库位——目录的职责是 id→code 全量解析
     * （异常队列等页面的 Virtual_Location 落点也须能回显代码），与业务可选口径
     * （listLocationsForBusiness 排除虚拟位）分工不同，虚拟位以 systemVirtual 标记区分。
     * 仓库不存在/跨租户回 NOT_FOUND（getWarehouse 口径）；按库区代码、库位代码升序。
     */
    @Transactional(readOnly = true)
    public List<LocationDirectoryEntry> listLocationDirectory(Long tenantId, Long warehouseId) {
        getWarehouse(tenantId, warehouseId);
        List<LocationDirectoryEntry> out = new java.util.ArrayList<>();
        for (Zone zone : listZones(tenantId, warehouseId)) {
            for (Location loc : locationRepository.findByTenantIdAndZoneId(tenantId, zone.getId())) {
                out.add(new LocationDirectoryEntry(loc.getId(), loc.getCode(), zone.getId(), zone.getCode(),
                        zone.getType(), warehouseId, loc.isEnabled(), loc.isSystemVirtual()));
            }
        }
        out.sort(java.util.Comparator.comparing(LocationDirectoryEntry::zoneCode)
                .thenComparing(LocationDirectoryEntry::code));
        return out;
    }
}
