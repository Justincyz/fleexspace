package com.fleexspace.inbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.ClaimOrder;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.ClaimOrderRepository;
import com.fleexspace.inbound.service.ArrivalScanService;
import com.fleexspace.inbound.service.ClaimService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-04 认领链用例：TC-WP04-014（无预报到仓建认领单）/ 015（到期行为与时区口径）。
 * 到期行为在领星从未观测到，按规格 §5.6 复刻要求成例：到期转异常区 + 客户可见提醒 + 已转单不得到期。
 */
class ClaimChainTest extends AbstractInboundTest {

    @Autowired
    private ClaimService claimService;
    @Autowired
    private ArrivalScanService scanService;
    @Autowired
    private ClaimOrderRepository claimRepository;

    private static final ZoneId LA = ZoneId.of("America/Los_Angeles");

    // ---------------------------------------------------------------- TC-WP04-014 建认领单

    @Test
    void tc014_unknownArrivalScanCanCreateClaimWithThirtyDayExpiry() {
        WarehouseFixture fx = newWarehouseFixture("W424");
        Customer customer = newCustomer();

        // 到仓扫描无预报跟踪号 → 未找到 + 可建认领单
        ArrivalScanService.ScanResult scan = scanService.scan(TENANT, fx.warehouse().getId(), "UNKNOWN-424", OPERATOR);
        assertTrue(!scan.found() && scan.canCreateClaim());

        ClaimOrder claim = claimService.createClaim(TENANT, new ClaimService.CreateClaimCommand(
                fx.warehouse().getId(), "UNKNOWN-424", ClaimOrder.OperationType.UNPACK_COUNT,
                customer.getId(), fx.virtualLocation().getId(), "外箱破损", List.of("img1.jpg", "img2.jpg"),
                null), OPERATOR);
        assertEquals(ClaimOrder.Status.PENDING_CLAIM, claim.getStatus());
        assertEquals("UNKNOWN-424", claim.getTrackingNo());
        // 失效日期 = 建单日（仓库时区）+30 天，系统固定
        assertEquals(LocalDate.now(LA).plusDays(30), claim.getExpiryDate());

        // 图片上限 10 张
        BizException ex = assertThrows(BizException.class, () -> claimService.createClaim(TENANT,
                new ClaimService.CreateClaimCommand(fx.warehouse().getId(), "UNKNOWN-425",
                        ClaimOrder.OperationType.DIRECT_CREATE, customer.getId(), fx.virtualLocation().getId(),
                        null, List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11"), null), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());

        // 认领本身不收费：不产生任何费用单（费用断言以 ClaimOrder 无费用关联为准，此处验状态机入口）
        ClaimOrder claimed = claimService.claim(TENANT, claim.getId(), customer.getId(), OMS_OPERATOR);
        assertEquals(ClaimOrder.Status.CLAIMED, claimed.getStatus());
    }

    // ---------------------------------------------------------------- TC-WP04-015 到期行为

    @Test
    void tc015_expiredClaimMovesToAbnormalAreaWithCustomerReminderConvertedNeverExpires() {
        WarehouseFixture fx = newWarehouseFixture("W425");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU425-1");
        LocalDate yesterdayInLa = LocalDate.now(LA).minusDays(1);

        // 深挖十六轮：失效日入参校验后缩比造景改走仓储直改日期（生产 API 不再
        // 接受过去失效日）；认领/转单先行，再把失效日改到昨日模拟时间流逝。
        ClaimOrder a = claimService.createClaim(TENANT, new ClaimService.CreateClaimCommand(
                fx.warehouse().getId(), "EXP-425-A", ClaimOrder.OperationType.DIRECT_CREATE,
                customer.getId(), fx.virtualLocation().getId(), null, List.of(), null), OPERATOR);
        // 单 B：已认领并转退件单（即使日期已过也不得到期）
        ClaimOrder b = claimService.createClaim(TENANT, new ClaimService.CreateClaimCommand(
                fx.warehouse().getId(), "EXP-425-B", ClaimOrder.OperationType.DIRECT_CREATE,
                customer.getId(), fx.virtualLocation().getId(), null, List.of(), null), OPERATOR);
        claimService.claim(TENANT, b.getId(), customer.getId(), OMS_OPERATOR);
        ReturnOrder converted = claimService.convertToReturnOrder(TENANT, b.getId(), OPERATOR);
        assertEquals("EXP-425-B", converted.getTrackingNo());
        // 单 C：已认领未转单（客户已认领的包裹不进到期清理）
        ClaimOrder c = claimService.createClaim(TENANT, new ClaimService.CreateClaimCommand(
                fx.warehouse().getId(), "EXP-425-C", ClaimOrder.OperationType.DIRECT_CREATE,
                customer.getId(), fx.virtualLocation().getId(), null, List.of(), null), OPERATOR);
        claimService.claim(TENANT, c.getId(), customer.getId(), OMS_OPERATOR);
        for (ClaimOrder x : List.of(a, b, c)) {
            ClaimOrder stored = claimRepository.findByTenantIdAndId(TENANT, x.getId()).orElseThrow();
            stored.setExpiryDate(yesterdayInLa);
            claimRepository.save(stored);
        }
        // 单 D：未到期
        ClaimOrder d = claimService.createClaim(TENANT, new ClaimService.CreateClaimCommand(
                fx.warehouse().getId(), "EXP-425-D", ClaimOrder.OperationType.DIRECT_CREATE,
                customer.getId(), fx.virtualLocation().getId(), null, List.of(),
                LocalDate.now(LA).plusDays(1)), OPERATOR);

        int expired = claimService.expireClaims(TENANT, OPERATOR);
        assertEquals(1, expired, "只有待认领且过期的单 A 到期");

        ClaimOrder aAfter = claimRepository.findByTenantIdAndId(TENANT, a.getId()).orElseThrow();
        assertEquals(ClaimOrder.Status.EXPIRED, aAfter.getStatus());
        assertEquals(fx.virtualLocation().getId(), aAfter.getAbnormalLocationId(), "到期包裹落点=异常区（系统虚拟库位）");
        assertTrue(aAfter.getExpiredAt() != null);
        // 客户可见提醒：客户名下到期单可查
        assertTrue(claimService.listForCustomer(TENANT, customer.getId()).stream()
                .anyMatch(x -> x.getId().equals(a.getId()) && x.getStatus() == ClaimOrder.Status.EXPIRED));

        assertEquals(ClaimOrder.Status.CONVERTED,
                claimRepository.findByTenantIdAndId(TENANT, b.getId()).orElseThrow().getStatus());
        assertEquals(ClaimOrder.Status.CLAIMED,
                claimRepository.findByTenantIdAndId(TENANT, c.getId()).orElseThrow().getStatus());
        assertEquals(ClaimOrder.Status.PENDING_CLAIM,
                claimRepository.findByTenantIdAndId(TENANT, d.getId()).orElseThrow().getStatus());
        // 失效日期三端同源：存的是仓库时区日历日，OMS/WMS 读同一字段（无 ±1 天漂移的结构性保证）
        assertEquals(yesterdayInLa, aAfter.getExpiryDate());
    }
}
