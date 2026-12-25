package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.ClaimOrder;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.ClaimOrderRepository;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * 入库认领（规格 §5.6，TC-WP04-014/015）：无预报包裹到仓建认领单，图片 ≤10 张；
 * 失效日期 = 建单日（仓库时区）+30 天系统固定。到期只作用于待认领单：转 EXPIRED、
 * 包裹落点转异常区（系统虚拟库位）、客户可见；已认领/已转单永不到期。
 * 转单：认领后可转退件单或 FBA 入库单（草稿），转单后状态 CONVERTED 锁定。
 * 建单缺省口径（D-20-01 / O-20-01）：operationType 省略默认 DIRECT_CREATE；
 * stagingLocationId 省略默认落本仓异常区虚拟库位（落点永不为空）。
 */
@Service
public class ClaimService {

    public static final int EXPIRY_DAYS = 30;
    public static final int MAX_IMAGES = 10;

    public record CreateClaimCommand(Long warehouseId, String trackingNo, ClaimOrder.OperationType operationType,
                                     Long customerId, Long stagingLocationId, String remark,
                                     List<String> imageUrls, LocalDate expiryDate) {
    }

    private final ClaimOrderRepository claimRepository;
    private final ReturnService returnService;
    private final InboundService inboundService;
    private final WarehouseRepository warehouseRepository;
    private final ZoneRepository zoneRepository;
    private final LocationRepository locationRepository;
    private final InboundDocNoGenerator docNoGenerator;

    @PersistenceContext
    private EntityManager entityManager;

    public ClaimService(ClaimOrderRepository claimRepository, ReturnService returnService,
                        InboundService inboundService, WarehouseRepository warehouseRepository,
                        ZoneRepository zoneRepository, LocationRepository locationRepository,
                        InboundDocNoGenerator docNoGenerator) {
        this.claimRepository = claimRepository;
        this.returnService = returnService;
        this.inboundService = inboundService;
        this.warehouseRepository = warehouseRepository;
        this.zoneRepository = zoneRepository;
        this.locationRepository = locationRepository;
        this.docNoGenerator = docNoGenerator;
    }

    @Transactional
    public ClaimOrder createClaim(Long tenantId, CreateClaimCommand cmd, String operator) {
        List<String> images = cmd.imageUrls() == null ? List.of() : cmd.imageUrls();
        if (images.size() > MAX_IMAGES) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "认领单图片最多 " + MAX_IMAGES + " 张，当前 " + images.size() + " 张");
        }
        // 深挖十六轮：失效日校验 + 同跟踪号活跃单查重。失效日系统口径为建单日
        // （仓库时区）+30 天，入参显式给定时须落在 [今日, 今日+30]，过去日期
        // 出生即过期、远期日期绕过 30 天留置口径，均明示拒绝。
        LocalDate warehouseToday = warehouseToday(tenantId, cmd.warehouseId());
        if (cmd.expiryDate() != null && (cmd.expiryDate().isBefore(warehouseToday)
                || cmd.expiryDate().isAfter(warehouseToday.plusDays(EXPIRY_DAYS)))) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "认领单失效日期须在建单日与建单日+" + EXPIRY_DAYS + " 天之间: " + cmd.expiryDate());
        }
        String trackingNo = cmd.trackingNo() == null ? null : cmd.trackingNo().trim();
        if (trackingNo == null || trackingNo.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "认领单跟踪号不能为空");
        }
        // 深挖二十七轮：同跟踪号防重此前先查后插无锁，并发可建双活跃单双转单；
        // 租户+仓+规范化跟踪号 advisory 事务锁串行化复查（同容量服务手法）。
        entityManager.createNativeQuery("select pg_advisory_xact_lock(hashtextextended(:k, 0))")
                .setParameter("k", "claim:" + tenantId + ":" + cmd.warehouseId() + ":"
                        + trackingNo.toLowerCase(java.util.Locale.ROOT))
                .getSingleResult();
        // 同一物理包裹同仓只许一张活跃认领单（待认领/已认领），防双客户分别认领
        // 转单双生库存费用；终态（已到期/已转单）后同号再建放行（承运商复用号）。
        List<ClaimOrder> active = claimRepository.findActiveByWarehouseAndTrackingNo(tenantId,
                cmd.warehouseId(), trackingNo.toLowerCase(java.util.Locale.ROOT),
                List.of(ClaimOrder.Status.PENDING_CLAIM, ClaimOrder.Status.CLAIMED));
        if (!active.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "该跟踪号在本仓已有活跃认领单 " + active.get(0).getDocNo() + "，不可重复建单");
        }
        ClaimOrder claim = new ClaimOrder();
        claim.setTenantId(tenantId);
        claim.setDocNo(docNoGenerator.docNo(tenantId, "CLAIM", "IC"));
        claim.setWarehouseId(cmd.warehouseId());
        claim.setTrackingNo(trackingNo);
        // D-20-01：契约 operationType 可空（nullable），省略时服务层设默认——常规建单类型
        // DIRECT_CREATE（批次 T 实测两类中的常规建单路径；UNPACK_COUNT 为拆包清点专用途，须显式传）。
        claim.setOperationType(cmd.operationType() != null ? cmd.operationType()
                : ClaimOrder.OperationType.DIRECT_CREATE);
        claim.setCustomerId(cmd.customerId());
        // O-20-01（总控裁定）：未带暂存库位的认领单创建时即默认落异常区虚拟库位——
        // 「异常必有落点」，包裹必有物理去处，异常队列不许出现无落点行。
        claim.setStagingLocationId(cmd.stagingLocationId() != null ? cmd.stagingLocationId()
                : virtualLocationId(tenantId, cmd.warehouseId()));
        claim.setRemark(cmd.remark());
        claim.setImageUrls(new java.util.ArrayList<>(images));
        claim.setExpiryDate(cmd.expiryDate() != null ? cmd.expiryDate()
                : warehouseToday.plusDays(EXPIRY_DAYS));
        claim.setStatus(ClaimOrder.Status.PENDING_CLAIM);
        claim.setCreatedBy(operator);
        claim.setUpdatedBy(operator);
        return claimRepository.save(claim);
    }

    @Transactional
    public ClaimOrder claim(Long tenantId, Long claimId, Long customerId, String operator) {
        ClaimOrder claim = getForUpdate(tenantId, claimId);
        if (claim.getStatus() != ClaimOrder.Status.PENDING_CLAIM) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "认领单不在待认领状态，不可认领");
        }
        if (claim.getCustomerId() != null && !claim.getCustomerId().equals(customerId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "该包裹已指定其他客户，不可认领");
        }
        // 深挖十六轮：已过失效日（到期任务未跑）不可认领，失效语义不依赖调度时点
        if (warehouseToday(tenantId, claim.getWarehouseId()).isAfter(claim.getExpiryDate())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "认领单已过失效日期 " + claim.getExpiryDate() + "，不可认领");
        }
        claim.setCustomerId(customerId);
        claim.setStatus(ClaimOrder.Status.CLAIMED);
        claim.setUpdatedBy(operator);
        return claimRepository.save(claim);
    }

    @Transactional
    public ReturnOrder convertToReturnOrder(Long tenantId, Long claimId, String operator) {
        ClaimOrder claim = requireClaimed(tenantId, claimId);
        ReturnOrder order = returnService.createReturn(tenantId, new ReturnService.CreateReturnCommand(
                ReturnOrder.Type.BUYER, claim.getCustomerId(), claim.getWarehouseId(), claim.getTrackingNo(),
                null, false, List.of()), operator);
        claim.setStatus(ClaimOrder.Status.CONVERTED);
        claim.setConvertedDocNo(order.getDocNo());
        claim.setUpdatedBy(operator);
        claimRepository.save(claim);
        return order;
    }

    @Transactional
    public InboundOrder convertToFbaInbound(Long tenantId, Long claimId, String operator) {
        ClaimOrder claim = requireClaimed(tenantId, claimId);
        InboundOrder order = inboundService.createOrder(tenantId, new InboundService.CreateInboundCommand(
                claim.getCustomerId(), claim.getWarehouseId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                claim.getTrackingNo(), claim.getStagingLocationId(), List.of()), operator);
        claim.setStatus(ClaimOrder.Status.CONVERTED);
        claim.setConvertedDocNo(order.getDocNo());
        claim.setUpdatedBy(operator);
        claimRepository.save(claim);
        return order;
    }

    /**
     * 到期处理（定时任务/手动触发）：仅 PENDING_CLAIM 且仓库时区今日已过失效日的单据到期。
     * 返回本次到期单数。已认领（CLAIMED）与已转单（CONVERTED）不在处理范围。
     */
    @Transactional
    public int expireClaims(Long tenantId, String operator) {
        int expired = 0;
        for (ClaimOrder candidate : claimRepository.findByTenantIdAndStatus(tenantId, ClaimOrder.Status.PENDING_CLAIM)) {
            // 深挖十轮：逐单行锁复检——到期扫描 vs 并发认领串行化，已认领者不被误到期
            ClaimOrder claim = getForUpdate(tenantId, candidate.getId());
            if (claim.getStatus() != ClaimOrder.Status.PENDING_CLAIM) {
                continue;
            }
            LocalDate today = warehouseToday(tenantId, claim.getWarehouseId());
            if (today.isAfter(claim.getExpiryDate())) {
                claim.setStatus(ClaimOrder.Status.EXPIRED);
                claim.setAbnormalLocationId(virtualLocationId(tenantId, claim));
                claim.setExpiredAt(Instant.now());
                claim.setUpdatedBy(operator);
                claimRepository.save(claim);
                expired++;
            }
        }
        return expired;
    }

    /** 客户侧认领单清单（含到期提醒：EXPIRED 单同源可见）。 */
    @Transactional(readOnly = true)
    public List<ClaimOrder> listForCustomer(Long tenantId, Long customerId) {
        return claimRepository.findByTenantIdAndCustomerId(tenantId, customerId);
    }

    @Transactional(readOnly = true)
    public ClaimOrder get(Long tenantId, Long claimId) {
        return claimRepository.findByTenantIdAndId(tenantId, claimId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "认领单不存在: " + claimId));
    }

    private ClaimOrder getForUpdate(Long tenantId, Long claimId) {
        // 深挖十轮：认领单行锁——并发双认领/认领 vs 到期/双转单串行化
        return claimRepository.findByTenantIdAndIdLocked(tenantId, claimId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "认领单不存在: " + claimId));
    }

    private ClaimOrder requireClaimed(Long tenantId, Long claimId) {
        ClaimOrder claim = getForUpdate(tenantId, claimId);
        if (claim.getStatus() != ClaimOrder.Status.CLAIMED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "认领单未被认领，不可转单");
        }
        return claim;
    }

    /** 仓库的系统虚拟库位（异常区落点）；缺失时回退到认领单的暂存库位，落点永不为空。 */
    private Long virtualLocationId(Long tenantId, ClaimOrder claim) {
        Long virtual = virtualLocationId(tenantId, claim.getWarehouseId());
        return virtual != null ? virtual : claim.getStagingLocationId();
    }

    /** 仓库的系统虚拟库位 id（异常区落点）；仓库未建虚拟库位时返回 null。 */
    private Long virtualLocationId(Long tenantId, Long warehouseId) {
        return zoneRepository.findByTenantIdAndWarehouseId(tenantId, warehouseId).stream()
                .flatMap(zone -> locationRepository.findByTenantIdAndZoneId(tenantId, zone.getId()).stream())
                .filter(Location::isSystemVirtual)
                .map(Location::getId)
                .findFirst()
                .orElse(null);
    }

    private LocalDate warehouseToday(Long tenantId, Long warehouseId) {
        Warehouse warehouse = warehouseRepository.findByTenantIdAndId(tenantId, warehouseId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "仓库不存在: " + warehouseId));
        return LocalDate.now(ZoneId.of(warehouse.getTimezone()));
    }
}
