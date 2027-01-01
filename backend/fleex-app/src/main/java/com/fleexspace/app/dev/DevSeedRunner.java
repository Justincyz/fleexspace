package com.fleexspace.app.dev;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightZoneRow;
import com.fleexspace.billing.freight.domain.PlanFreight;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.repo.FreightBandRepository;
import com.fleexspace.billing.freight.repo.FreightRepository;
import com.fleexspace.billing.freight.repo.FreightZoneRowRepository;
import com.fleexspace.billing.freight.repo.PlanFreightRepository;
import com.fleexspace.billing.service.BalanceWarningService;
import com.fleexspace.billing.service.CustomerCreditService;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.billing.service.PricingPlanService;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.domain.TrustedDevice;
import com.fleexspace.platform.repo.OmsAccountRepository;
import com.fleexspace.platform.repo.TenantRepository;
import com.fleexspace.platform.repo.TrustedDeviceRepository;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.masterdata.service.CustomerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * 联调演示种子（联调轮 2026-12-07）：仅在 devseed profile 下激活（scripts/dev-up.sh --seed）。
 *
 * 数据集定义见 database/seed/dev-demo-dataset.md。全部经正式服务层/仓储层落库
 * （与 WP-09 黄金锚点同源构成：QS 式方案——物流费段价 5/8/12/20 + 续重 2/kg、
 * 燃油 10%、出库操作费 $1/件），不写裸 SQL、不混入黄金数据集（AGENTS.md §7）。
 *
 * 幂等：以租户 code FLEEXDEV 为锚——已存在则整包跳过（种子面向空库一次成型，
 * 增量补种不在本轮范围；重跑 dev 前先用 scripts/dev-db.sh reset 清库）。
 * 产物：把联调所需的关键 ID 写到 ${FLEEX_SEED_ENV_FILE:/tmp/fleex-dev-seed.env}，
 * 供 scripts/dev-smoke.sh 与前端联调取用。
 *
 * 深挖八十七轮 D-176-02：方案有效期与授信到期改相对日期生成
 * （装载日 -1 年 ~ +5 年 / 授信 +5 年），不再写死日历日期——
 * 写死 2026-12-31 跨年即全线试算无生效方案（QA176 实证）。
 */
@Component
@Profile("devseed")
public class DevSeedRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DevSeedRunner.class);

    public static final String TENANT_CODE = "FLEEXDEV";
    /** A6 独立沙盒租户（盘点 A6）：与演示租户完全隔离，供 SANDBOX 环境连接联调。 */
    public static final String SANDBOX_TENANT_CODE = "FLEEXSANDBOX";
    public static final String SANDBOX_WAREHOUSE_CODE = "SBXWH01";
    public static final String SANDBOX_OMS_ACCOUNT = "sandboxcust";
    public static final String WAREHOUSE_CODE = "DEVWH01";
    public static final String PLAN_CODE = "DEV-QS-001";
    public static final String OMS_ACCOUNT = "devcust";
    /** 演示账号密码（仅本机 dev 库，切勿用于任何真实环境；数据集文档同步登记）。 */
    public static final String OMS_PASSWORD = "DevCust!2345";
    public static final String PLAN_CODE_2 = "DEV-QS-002";
    public static final String OMS_ACCOUNT_2 = "devcust2";
    public static final String OMS_PASSWORD_2 = "DevCust!2345";
    public static final String OMS_ACCOUNT_3 = "devcust3";
    public static final String OMS_PASSWORD_3 = "DevCust!2345";
    /**
     * QA automation 专用受信任设备 ID（dev 种子口径，backend/README §23.4 方案②，总控确认）：
     * 为两个 OMS 演示账号预置该 deviceId 的设备信任，automation 的 loginOms 带同一
     * deviceId 调 /login 即 stage=SUCCESS 直达。仅 devseed 演示数据，不改变任何
     * 真实账号的登录链口径（不带 / 异 deviceId 仍走二次验证）。
     */
    public static final String AUTOMATION_DEVICE_ID = "dev-automation-device";
    private static final String OPERATOR = "dev-seed";

    private final TenantRepository tenantRepository;
    private final TenantService tenantService;
    private final WarehouseRepository warehouseRepository;
    private final ZoneRepository zoneRepository;
    private final LocationRepository locationRepository;
    private final CustomerRepository customerRepository;
    private final CustomerService customerService;
    private final CustomerCreditService creditService;
    private final BalanceWarningService balanceWarningService;
    private final ProductRepository productRepository;
    private final PricingPlanService planService;
    private final FeeItemService feeItemService;
    private final FreightRepository freightRepository;
    private final FreightZoneRowRepository zoneRowRepository;
    private final FreightBandRepository bandRepository;
    private final PlanFreightRepository planFreightRepository;
    private final InventoryService inventoryService;
    private final InboundService inboundService;
    private final OmsAccountRepository omsAccountRepository;
    private final TrustedDeviceRepository trustedDeviceRepository;

    public DevSeedRunner(TenantRepository tenantRepository, TenantService tenantService,
                         WarehouseRepository warehouseRepository, ZoneRepository zoneRepository,
                         LocationRepository locationRepository, CustomerRepository customerRepository,
                         CustomerService customerService, CustomerCreditService creditService,
                         BalanceWarningService balanceWarningService, ProductRepository productRepository,
                         PricingPlanService planService, FeeItemService feeItemService,
                         FreightRepository freightRepository, FreightZoneRowRepository zoneRowRepository,
                         FreightBandRepository bandRepository, PlanFreightRepository planFreightRepository,
                         InventoryService inventoryService, InboundService inboundService,
                         OmsAccountRepository omsAccountRepository,
                         TrustedDeviceRepository trustedDeviceRepository) {
        this.tenantRepository = tenantRepository;
        this.tenantService = tenantService;
        this.warehouseRepository = warehouseRepository;
        this.zoneRepository = zoneRepository;
        this.locationRepository = locationRepository;
        this.customerRepository = customerRepository;
        this.customerService = customerService;
        this.creditService = creditService;
        this.balanceWarningService = balanceWarningService;
        this.productRepository = productRepository;
        this.planService = planService;
        this.feeItemService = feeItemService;
        this.freightRepository = freightRepository;
        this.zoneRowRepository = zoneRowRepository;
        this.bandRepository = bandRepository;
        this.planFreightRepository = planFreightRepository;
        this.inventoryService = inventoryService;
        this.inboundService = inboundService;
        this.omsAccountRepository = omsAccountRepository;
        this.trustedDeviceRepository = trustedDeviceRepository;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        seedSandboxTenant();
        if (tenantRepository.existsByCode(TENANT_CODE)) {
            log.info("[devseed] 租户 {} 已存在，种子整包跳过（如需重种：scripts/dev-db.sh reset 后再启动）", TENANT_CODE);
            return;
        }
        log.info("[devseed] 开始装载联调演示数据 …");

        Tenant tenant = tenantService.createTenant(TENANT_CODE, "飞思博联调演示租户", "5PAE");
        Long tid = tenant.getId();

        // ---------- 仓库 / 库区 / 库位 ----------
        Warehouse warehouse = new Warehouse();
        warehouse.setTenantId(tid);
        warehouse.setCode(WAREHOUSE_CODE);
        warehouse.setName("联调演示仓（洛杉矶）");
        warehouse.setCurrency("USD");
        warehouse.setTimezone("America/Los_Angeles");
        warehouse.setAddress("Los Angeles, CA 90001");
        warehouse.setEnabled(true);
        warehouse = warehouseRepository.save(warehouse);

        Zone positiveZone = saveZone(tid, warehouse.getId(), WAREHOUSE_CODE + "-ZP", Zone.ZoneType.POSITIVE);
        Location positiveLocation = saveLocation(tid, positiveZone.getId(), WAREHOUSE_CODE + "-KW01", false);
        Zone defectiveZone = saveZone(tid, warehouse.getId(), WAREHOUSE_CODE + "-ZC", Zone.ZoneType.DEFECTIVE);
        Location defectiveLocation = saveLocation(tid, defectiveZone.getId(), WAREHOUSE_CODE + "-KW02", false);
        saveLocation(tid, positiveZone.getId(), "Virtual_Location", true);

        // ---------- 客户（余额 / 授信 / 预警） ----------
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "联调演示客户", "Demo Trading Co.", "US", OMS_ACCOUNT, OMS_PASSWORD,
                "devcust@example.com", "18900000001", true,
                Set.of(warehouse.getId()), "devcust@example.com", "18900000001"), OPERATOR);
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, OPERATOR);
        customerService.updateBalance(tid, customer.getId(), "USD", bd("100"), OPERATOR);
        // 限制下单金额 100（有意设置，D0007 联调演示坐标）：SKU×1 试算 6.5 可过；
        // HEAVY×2 试算 112 触发 ORDER_LIMIT_EXCEEDED；HEAVY×4 试算 268 触发 ORDERABLE_INSUFFICIENT
        customerService.updateOrderLimitAmount(tid, customer.getId(), bd("100"), OPERATOR);
        creditService.setCreditLimit(tid, customer.getId(), "USD", bd("50"),
                LocalDate.now().plusYears(5), OPERATOR);
        // 预警余额 200 > 可下单 150（余额 100 + 授信 50）：evaluate 落一条真实 BALANCE 预警，供 OMP 预警列表联调
        Customer c = customerRepository.findByTenantIdAndId(tid, customer.getId()).orElseThrow();
        c.setWarningBalance(bd("200"));
        customerRepository.save(c);
        balanceWarningService.evaluate(tid, customer.getId());
        // automation 专用设备信任预置（§23.4 方案②，仅 dev 种子口径）
        seedAutomationDeviceTrust(tid, OMS_ACCOUNT);

        // ---------- 产品 ----------
        Product sku = saveProduct(tid, customer.getId(), "DEV-SKU-001", "0.5", "10", "8", "5");
        Product heavy = saveProduct(tid, customer.getId(), "DEV-SKU-HEAVY", "35", "50", "40", "30");
        // QA 自动化夹具产品（TC-WP05-002 专用）：仅次品库存（见下方 putaway），正品可用恒 0，
        // 钉「次品不可出库」口径——可选品目录不含该产品、提交走截断确认且可用为 0、
        // 确认后回 INSUFFICIENT_STOCK。仅 devseed 演示数据，不动真实口径。
        Product defect = saveProduct(tid, customer.getId(), "DEV-SKU-DEFECT", "0.5", "10", "8", "5");

        // ---------- 已审核报价方案（QS 式：燃油 10% + 出库操作费 $1/件 + 物流费段价） ----------
        PricingPlan plan = buildQsPlan(tid, customer, warehouse.getId(), PLAN_CODE);

        // ---------- 库存（经库存内核上架口入账） ----------
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                customer.getId(), warehouse.getId(), sku.getId(), positiveLocation.getId(),
                LocalDate.now(), null, Inventory.Quality.POSITIVE, 20, "SEED", "DEV-SEED-001"), OPERATOR);
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                customer.getId(), warehouse.getId(), heavy.getId(), positiveLocation.getId(),
                LocalDate.now(), null, Inventory.Quality.POSITIVE, 10, "SEED", "DEV-SEED-002"), OPERATOR);
        // TC-WP05-002 夹具库存：DEV-SKU-DEFECT 仅次品 ×5 入次品区库位 KW02（经库存内核
        // putaway 以 DEFECTIVE 质量入账，有流水可重演对账，不直插账本）；无任何正品行。
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                customer.getId(), warehouse.getId(), defect.getId(), defectiveLocation.getId(),
                LocalDate.now(), null, Inventory.Quality.DEFECTIVE, 5, "SEED", "DEV-SEED-005"), OPERATOR);

        // ---------- 客户二（低余额，D0007 可下单拦截演示坐标） ----------
        // 余额 10、无授信、无限制下单金额；同构成方案 DEV-QS-002 + HEAVY 库存：
        // HEAVY×1 试算 34（运费 30 + 燃油 3 + 操作费 1）> 可下单 10 → ORDERABLE_INSUFFICIENT。
        // 注：主客户造 140kg 单会先撞称重校验（计费重 > 渠道上限 70kg → 异常单落点，
        // F1 先校验后试算），到不了试算门，故可下单拦截须用本客户演示（见数据集文档）。
        Customer customer2 = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "联调演示客户二（低余额）", "Demo Low Balance Co.", "US", OMS_ACCOUNT_2, OMS_PASSWORD_2,
                "devcust2@example.com", "18900000002", true,
                Set.of(warehouse.getId()), "devcust2@example.com", "18900000002"), OPERATOR);
        customerService.changeStatus(tid, customer2.getId(), Customer.Status.ACTIVE, OPERATOR);
        customerService.updateBalance(tid, customer2.getId(), "USD", bd("10"), OPERATOR);
        Product heavy2 = saveProduct(tid, customer2.getId(), "DEV-SKU-HEAVY", "35", "50", "40", "30");
        buildQsPlan(tid, customer2, warehouse.getId(), PLAN_CODE_2);
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                customer2.getId(), warehouse.getId(), heavy2.getId(), positiveLocation.getId(),
                LocalDate.now(), null, Inventory.Quality.POSITIVE, 5, "SEED", "DEV-SEED-003"), OPERATOR);
        seedAutomationDeviceTrust(tid, OMS_ACCOUNT_2);

        // ---------- 客户三（QA 自动化夹具客户，TC-WP06-005 专用） ----------
        // 无报价方案客户：不配任何方案、无授信、无限制下单金额；余额基线 -0.1200
        // → 可下单金额 = -0.12 ≤ 0（用例 (a) 段口径，源出批次 J10 补验）：
        // 提交出库在门槛第一步即抛 ORDERABLE_INSUFFICIENT「可下单金额不足」；
        // (b) 段由 QA 在运行时授信 10 使可下单 = 9.88 后重提（无方案试算 0 → 放行）。
        // 产品/库存与服务级定论 tc005 同构：0.5kg 产品 ×5 在库，渠道 USPS + ZIP 90210
        // 的分区覆盖由租户内 DEV-USPS 物流费分区行派生（校验覆盖并集口径，与客户方案无关）。
        Customer customer3 = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "联调夹具客户（无报价方案）", "Demo No-Plan Fixture Co.", "US", OMS_ACCOUNT_3, OMS_PASSWORD_3,
                "devcust3@example.com", "18900000003", true,
                Set.of(warehouse.getId()), "devcust3@example.com", "18900000003"), OPERATOR);
        customerService.changeStatus(tid, customer3.getId(), Customer.Status.ACTIVE, OPERATOR);
        customerService.updateBalance(tid, customer3.getId(), "USD", bd("-0.1200"), OPERATOR);
        Product sku3 = saveProduct(tid, customer3.getId(), "DEV-SKU-001", "0.5", "10", "8", "5");
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                customer3.getId(), warehouse.getId(), sku3.getId(), positiveLocation.getId(),
                LocalDate.now(), null, Inventory.Quality.POSITIVE, 5, "SEED", "DEV-SEED-004"), OPERATOR);
        seedAutomationDeviceTrust(tid, OMS_ACCOUNT_3);

        // ---------- 一张已提交入库单（WMS 入库列表 / 上架链联调用） ----------
        InboundOrder inbound = inboundService.createOrder(tid, new InboundService.CreateInboundCommand(
                customer.getId(), warehouse.getId(), InboundOrder.ArrivalType.CARTON, "DEV-TRK-001", null,
                List.of(new InboundService.LineSpec(sku.getId(), 5))), OPERATOR);
        inboundService.submit(tid, inbound.getId(), OPERATOR);

        // ---------- 联调坐标输出 ----------
        String env = """
                TENANT_ID=%d
                CUSTOMER_ID=%d
                CUSTOMER_CODE=%s
                CUSTOMER2_ID=%d
                CUSTOMER2_CODE=%s
                PRODUCT_ID_HEAVY2=%d
                CUSTOMER3_ID=%d
                CUSTOMER3_CODE=%s
                PRODUCT_ID_SKU3=%d
                WAREHOUSE_ID=%d
                PRODUCT_ID_SKU=%d
                PRODUCT_ID_HEAVY=%d
                PRODUCT_ID_DEFECT=%d
                INBOUND_ID=%d
                OMS_ACCOUNT=%s
                OMS_ACCOUNT2=%s
                OMS_ACCOUNT3=%s
                OMS_DEVICE_ID=%s
                """.formatted(tid, customer.getId(), customer.getCode(), customer2.getId(), customer2.getCode(),
                heavy2.getId(), customer3.getId(), customer3.getCode(), sku3.getId(), warehouse.getId(),
                sku.getId(), heavy.getId(), defect.getId(), inbound.getId(), OMS_ACCOUNT, OMS_ACCOUNT_2, OMS_ACCOUNT_3,
                AUTOMATION_DEVICE_ID);
        Path envFile = Path.of(System.getenv().getOrDefault("FLEEX_SEED_ENV_FILE", "/tmp/fleex-dev-seed.env"));
        Files.writeString(envFile, env, StandardCharsets.UTF_8);
        log.info("[devseed] 装载完成：tenant={} customer={}({}) customer2={}({}) customer3={}({}) warehouse={} plan={} inbound={} defect={}，坐标已写 {}",
                tid, customer.getCode(), customer.getId(), customer2.getCode(), customer2.getId(),
                customer3.getCode(), customer3.getId(),
                warehouse.getId(), PLAN_CODE, inbound.getId(), defect.getId(), envFile);
    }

    /**
     * 为 OMS 演示账号预置 automation 专用设备信任（§23.4 方案②）：落点与登录链
     * verifyChallenge 登记信任时完全一致——TrustedDevice 实体（tenantId/accountId/
     * deviceId）经 TrustedDeviceRepository 落库，不直拼表、不改登录链任何口径。
     */
    private void seedAutomationDeviceTrust(Long tid, String accountName) {
        OmsAccount acc = omsAccountRepository.findByTenantIdAndAccount(tid, accountName).orElseThrow();
        if (trustedDeviceRepository.existsByTenantIdAndAccountIdAndDeviceId(
                tid, acc.getId(), AUTOMATION_DEVICE_ID)) {
            return;
        }
        TrustedDevice device = new TrustedDevice();
        device.setTenantId(tid);
        device.setAccountId(acc.getId());
        device.setDeviceId(AUTOMATION_DEVICE_ID);
        trustedDeviceRepository.save(device);
    }

    /** QS 式应收方案：燃油 10%（方案级）+ 出库操作费 $1/件（全渠道）+ USPS 物流费段价，创建后即审核。 */
    private PricingPlan buildQsPlan(Long tid, Customer customer, Long warehouseId, String planCode) {
        PricingPlan plan = new PricingPlan();
        plan.setCode(planCode);
        plan.setName("联调演示总报价方案");
        plan.setType(PricingPlan.Type.RECEIVABLE);
        plan.setCustomerId(customer.getId());
        plan.setWarehouseId(warehouseId);
        plan.setCurrency("USD");
        plan.setValidFrom(LocalDate.now().minusYears(1));
        plan.setValidTo(LocalDate.now().plusYears(5));
        plan.setFuelPct(bd("10"));
        plan = planService.createPlan(tid, plan, OPERATOR);
        plan = planService.approvePlan(tid, plan.getId(), OPERATOR);

        FeeItem opFee = new FeeItem();
        opFee.setName("出库操作费");
        opFee.setCategory(FeeItem.Category.OUTBOUND_OPERATION);
        opFee.setCalcVariable(FeeItem.CalcVariable.QTY);
        opFee.setApplicableChannels(Set.of(FeeItem.ALL_CHANNELS));
        opFee = feeItemService.createFeeItem(tid, opFee,
                List.of(new FeeItemService.RuleDraft(List.of(),
                        List.of(new FeeItemService.TierDraft(null, null, bd("1"))))), OPERATOR);
        planService.attachFeeItem(tid, plan.getId(), opFee.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);

        Freight freight = new Freight();
        freight.setTenantId(tid);
        freight.setName("DEV-USPS物流费");
        freight.setChannelCode("USPS");
        freight.setMethod(FreightMethod.BAND_TOTAL);
        freight.setUnitSystem(WeightUnit.KG);
        freight.setDivisor(5000);
        freight.setOverageUnitPrice(bd("2"));
        freight.setOverageMaxWeight(bd("70"));
        freight.setCreatedBy(OPERATOR);
        freight.setUpdatedBy(OPERATOR);
        freight = freightRepository.save(freight);
        PlanFreight link = new PlanFreight();
        link.setTenantId(tid);
        link.setPlanId(plan.getId());
        link.setFreightId(freight.getId());
        link.setCreatedBy(OPERATOR);
        link.setUpdatedBy(OPERATOR);
        planFreightRepository.save(link);
        FreightZoneRow row = new FreightZoneRow();
        row.setTenantId(tid);
        row.setFreightId(freight.getId());
        row.setZoneCode("Z1");
        row.setZipFrom("90000");
        row.setZipTo("99999");
        row.setCreatedBy(OPERATOR);
        row.setUpdatedBy(OPERATOR);
        zoneRowRepository.save(row);
        saveBand(tid, freight.getId(), "1", "5");
        saveBand(tid, freight.getId(), "5", "8");
        saveBand(tid, freight.getId(), "10", "12");
        saveBand(tid, freight.getId(), "30", "20");
        return plan;
    }


    /** A6：独立沙盒租户种子（幂等）：租户 + 沙盒仓 + 沙盒客户，与 FLEEXDEV 数据零共享。 */
    private void seedSandboxTenant() {
        if (tenantRepository.existsByCode(SANDBOX_TENANT_CODE)) {
            return;
        }
        Tenant tenant = tenantService.createTenant(SANDBOX_TENANT_CODE, "飞思博沙盒租户", "5SBX");
        Long tid = tenant.getId();
        Warehouse warehouse = new Warehouse();
        warehouse.setTenantId(tid);
        warehouse.setCode(SANDBOX_WAREHOUSE_CODE);
        warehouse.setName("沙盒仓（洛杉矶）");
        warehouse.setCurrency("USD");
        warehouse.setTimezone("America/Los_Angeles");
        warehouse.setAddress("Los Angeles, CA 90001");
        warehouse.setEnabled(true);
        warehouse = warehouseRepository.save(warehouse);
        Zone zone = saveZone(tid, warehouse.getId(), SANDBOX_WAREHOUSE_CODE + "-ZP", Zone.ZoneType.POSITIVE);
        saveLocation(tid, zone.getId(), SANDBOX_WAREHOUSE_CODE + "-KW01", false);
        saveLocation(tid, zone.getId(), "Virtual_Location", true);
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "沙盒客户", "Sandbox Trading Co.", "US", SANDBOX_OMS_ACCOUNT, OMS_PASSWORD,
                "sandboxcust@example.com", "18900000009", true,
                Set.of(warehouse.getId()), "sandboxcust@example.com", "18900000009"), OPERATOR);
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, OPERATOR);
        customerService.updateBalance(tid, customer.getId(), "USD", bd("1000"), OPERATOR);
        log.info("[devseed] 沙盒租户 {} 装载完成（仓 {} / 客户 {}）", SANDBOX_TENANT_CODE, SANDBOX_WAREHOUSE_CODE, customer.getCode());
    }

    private Zone saveZone(Long tid, Long warehouseId, String code, Zone.ZoneType type) {
        Zone z = new Zone();
        z.setTenantId(tid);
        z.setWarehouseId(warehouseId);
        z.setCode(code);
        z.setType(type);
        z.setEnabled(true);
        return zoneRepository.save(z);
    }

    private Location saveLocation(Long tid, Long zoneId, String code, boolean systemVirtual) {
        Location l = new Location();
        l.setTenantId(tid);
        l.setZoneId(zoneId);
        l.setCode(code);
        l.setEnabled(true);
        l.setSystemVirtual(systemVirtual);
        return locationRepository.save(l);
    }

    private Product saveProduct(Long tid, Long customerId, String sku, String weightKg,
                                String lengthCm, String widthCm, String heightCm) {
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customerId);
        p.setSku(sku);
        p.setName(sku + " 演示产品");
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p.setWeightKg(bd(weightKg));
        p.setLengthCm(bd(lengthCm));
        p.setWidthCm(bd(widthCm));
        p.setHeightCm(bd(heightCm));
        return productRepository.save(p);
    }

    private void saveBand(Long tid, Long freightId, String endWeight, String price) {
        FreightBand b = new FreightBand();
        b.setTenantId(tid);
        b.setOwnerType(FreightBand.OwnerType.FREIGHT);
        b.setOwnerId(freightId);
        b.setZoneCode("Z1");
        b.setEndWeight(bd(endWeight));
        b.setPrice(bd(price));
        b.setCreatedBy(OPERATOR);
        b.setUpdatedBy(OPERATOR);
        bandRepository.save(b);
    }

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }
}
