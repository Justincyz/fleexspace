package com.fleexspace.app;

import com.fleexspace.app.dev.DevSeedRunner;
import com.fleexspace.billing.freight.repo.FreightBandRepository;
import com.fleexspace.billing.freight.repo.FreightRepository;
import com.fleexspace.billing.freight.repo.FreightZoneRowRepository;
import com.fleexspace.billing.freight.repo.PlanFreightRepository;
import com.fleexspace.billing.service.BalanceWarningService;
import com.fleexspace.billing.service.CustomerCreditService;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.billing.service.PricingPlanService;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.masterdata.service.OmsSessionService;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.repo.OmsAccountRepository;
import com.fleexspace.platform.repo.TenantRepository;
import com.fleexspace.platform.repo.TrustedDeviceRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * dev 种子设备信任断言（backend/README §23.4 方案②的落地守卫，2026-12-07）：
 * 手动装配 DevSeedRunner 在空库跑一遍种子后，三个 OMS 演示账号（含 TC-WP06-005
 * 夹具账号 devcust3）应已预置
 * AUTOMATION_DEVICE_ID 的设备信任——带该 deviceId 单步 beginLogin 回 SUCCESS
 * 并签发正式令牌；不带 deviceId / 异 deviceId 仍回 VERIFICATION_REQUIRED
 * （种子信任不外溢，真实账号登录链口径不变）。
 * 同类种子守卫：TC-WP05-002 夹具产品 DEV-SKU-DEFECT 的仅次品库存断言
 * （seededDefectiveOnlyProduct_*，QA 自动化 B2 登记缺口销项）。
 */
class DevSeedDeviceTrustTest extends AbstractIntegrationTest {

    @Autowired
    ApplicationContext ctx;
    @Autowired
    TenantRepository tenantRepository;
    @Autowired
    OmsAccountRepository omsAccountRepository;
    @Autowired
    TrustedDeviceRepository trustedDeviceRepository;
    @Autowired
    OmsSessionService omsSessionService;

    /** 手动装配并执行一遍种子（与既有设备信任守卫共用同一装配口径）。 */
    private void runSeed() throws Exception {
        DevSeedRunner runner = new DevSeedRunner(
                ctx.getBean(TenantRepository.class), ctx.getBean(TenantService.class),
                ctx.getBean(WarehouseRepository.class), ctx.getBean(ZoneRepository.class),
                ctx.getBean(LocationRepository.class), ctx.getBean(CustomerRepository.class),
                ctx.getBean(CustomerService.class), ctx.getBean(CustomerCreditService.class),
                ctx.getBean(BalanceWarningService.class), ctx.getBean(ProductRepository.class),
                ctx.getBean(PricingPlanService.class), ctx.getBean(FeeItemService.class),
                ctx.getBean(FreightRepository.class), ctx.getBean(FreightZoneRowRepository.class),
                ctx.getBean(FreightBandRepository.class), ctx.getBean(PlanFreightRepository.class),
                ctx.getBean(InventoryService.class), ctx.getBean(InboundService.class),
                ctx.getBean(OmsAccountRepository.class), ctx.getBean(TrustedDeviceRepository.class));
        runner.run(null);
    }

    @Test
    void seededAutomationDevice_loginDirectSuccess_andTrustDoesNotSpill() throws Exception {
        runSeed();

        Tenant tenant = tenantRepository.findByCode(DevSeedRunner.TENANT_CODE).orElseThrow();
        Long tid = tenant.getId();

        // 三个演示账号均已落信任行（经 TrustedDeviceRepository 口径）
        for (String account : List.of(DevSeedRunner.OMS_ACCOUNT, DevSeedRunner.OMS_ACCOUNT_2,
                DevSeedRunner.OMS_ACCOUNT_3)) {
            OmsAccount acc = omsAccountRepository.findByTenantIdAndAccount(tid, account).orElseThrow();
            assertTrue(trustedDeviceRepository.existsByTenantIdAndAccountIdAndDeviceId(
                    tid, acc.getId(), DevSeedRunner.AUTOMATION_DEVICE_ID), account + " 应预置设备信任");
        }

        // 带预置 deviceId：单步直达 SUCCESS + 正式令牌
        var ok = omsSessionService.beginLogin(tid, DevSeedRunner.OMS_ACCOUNT,
                DevSeedRunner.OMS_PASSWORD, DevSeedRunner.AUTOMATION_DEVICE_ID);
        assertEquals(OmsSessionService.LoginStage.SUCCESS, ok.stage());
        assertNotNull(ok.bearerToken());

        var ok2 = omsSessionService.beginLogin(tid, DevSeedRunner.OMS_ACCOUNT_2,
                DevSeedRunner.OMS_PASSWORD_2, DevSeedRunner.AUTOMATION_DEVICE_ID);
        assertEquals(OmsSessionService.LoginStage.SUCCESS, ok2.stage());
        assertNotNull(ok2.bearerToken());

        // 夹具账号 devcust3（TC-WP06-005）：同样带预置 deviceId 单步直达 SUCCESS
        var ok3 = omsSessionService.beginLogin(tid, DevSeedRunner.OMS_ACCOUNT_3,
                DevSeedRunner.OMS_PASSWORD_3, DevSeedRunner.AUTOMATION_DEVICE_ID);
        assertEquals(OmsSessionService.LoginStage.SUCCESS, ok3.stage());
        assertNotNull(ok3.bearerToken());

        // 不带 deviceId：仍走二次验证（信任不外溢）
        var noDevice = omsSessionService.beginLogin(tid, DevSeedRunner.OMS_ACCOUNT,
                DevSeedRunner.OMS_PASSWORD, null);
        assertEquals(OmsSessionService.LoginStage.VERIFICATION_REQUIRED, noDevice.stage());
        assertNull(noDevice.bearerToken());

        // 异 deviceId：同样未信任
        var otherDevice = omsSessionService.beginLogin(tid, DevSeedRunner.OMS_ACCOUNT,
                DevSeedRunner.OMS_PASSWORD, "some-other-device");
        assertEquals(OmsSessionService.LoginStage.VERIFICATION_REQUIRED, otherDevice.stage());
        assertNull(otherDevice.bearerToken());
    }

    /**
     * TC-WP05-002 夹具守卫（QA 自动化 B2 登记的种子夹具缺口销项）：主客户应有
     * 一个「仅次品库存」产品 DEV-SKU-DEFECT——经库存内核 putaway 以 DEFECTIVE
     * 质量入次品区库位 DEVWH01-KW02 ×5，且不存在任何正品库存行（正品可用恒 0），
     * 钉「次品不可出库」口径的夹具基线（QA 补转断言见 wp05 feature 头部）。
     */
    @Test
    void seededDefectiveOnlyProduct_defectiveFiveAtKw02_positiveZero() throws Exception {
        runSeed();

        Tenant tenant = tenantRepository.findByCode(DevSeedRunner.TENANT_CODE).orElseThrow();
        Long tid = tenant.getId();
        ProductRepository productRepository = ctx.getBean(ProductRepository.class);
        CustomerRepository customerRepository = ctx.getBean(CustomerRepository.class);
        LocationRepository locationRepository = ctx.getBean(LocationRepository.class);
        InventoryRepository inventoryRepository = ctx.getBean(InventoryRepository.class);

        // 主客户 = OMS 管理员账号 devcust 所属客户
        OmsAccount mainAccount = omsAccountRepository
                .findByTenantIdAndAccount(tid, DevSeedRunner.OMS_ACCOUNT).orElseThrow();
        Customer mainCustomer = customerRepository
                .findByTenantIdAndId(tid, mainAccount.getCustomerId()).orElseThrow();

        Product defect = productRepository.findByTenantIdAndCustomerId(tid, mainCustomer.getId()).stream()
                .filter(p -> "DEV-SKU-DEFECT".equals(p.getSku()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("主客户应有夹具产品 DEV-SKU-DEFECT"));

        Long warehouseId = ctx.getBean(WarehouseRepository.class)
                .findByTenantIdAndCode(tid, DevSeedRunner.WAREHOUSE_CODE).orElseThrow().getId();
        List<Inventory> rows = inventoryRepository.findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                tid, mainCustomer.getId(), warehouseId, defect.getId());

        // 次品行：恰一行，总量 = 可用 = 5，落在次品区库位 DEVWH01-KW02
        List<Inventory> defectiveRows = rows.stream()
                .filter(r -> r.getQuality() == Inventory.Quality.DEFECTIVE).toList();
        assertEquals(1, defectiveRows.size(), "次品库存应恰一行（单库位单批次 putaway）");
        Inventory defective = defectiveRows.get(0);
        assertEquals(5, defective.getQtyTotal(), "次品总量应为 5");
        assertEquals(5, defective.getQtyAvailable(), "次品可用应为 5（次品本身在账，只是不可出库）");
        Location kw02 = locationRepository.findByTenantIdAndId(tid, defective.getLocationId()).orElseThrow();
        assertEquals(DevSeedRunner.WAREHOUSE_CODE + "-KW02", kw02.getCode(), "次品应落在次品区库位 KW02");

        // 正品行：不存在——正品可用恒 0（TC-WP05-002 的夹具本质）
        assertTrue(rows.stream().noneMatch(r -> r.getQuality() == Inventory.Quality.POSITIVE),
                "DEV-SKU-DEFECT 不得有任何正品库存行");
    }
}
