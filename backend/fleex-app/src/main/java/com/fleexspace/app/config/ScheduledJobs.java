package com.fleexspace.app.config;

import com.fleexspace.billing.service.AttachmentOrphanReconcileService;
import com.fleexspace.billing.service.CustomerCreditService;
import com.fleexspace.billing.service.PricingPlanService;
import com.fleexspace.billing.service.RentService;
import com.fleexspace.billing.service.VoucherRetentionService;
import com.fleexspace.masterdata.service.PdaDeviceService;
import com.fleexspace.billing.service.WarningTimeoutScanService;
import com.fleexspace.inbound.service.ClaimService;
import com.fleexspace.integration.service.IntegrationOutboxService;
import com.fleexspace.integration.service.OrderPoolService;
import com.fleexspace.integration.service.ForecastPoolService;
import com.fleexspace.integration.service.PlatformAutoConfirmService;
import com.fleexspace.integration.service.PlatformInventoryAutoPushService;
import com.fleexspace.integration.service.PlatformHealthService;
import com.fleexspace.integration.service.PlatformSyncService;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.repo.TenantRepository;
import com.fleexspace.platform.service.AttachmentCapacityService;
import com.fleexspace.platform.service.WarningPushService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.function.ToIntFunction;

/**
 * 定时任务装配（WP-10，承接 WP-04/WP-07 的调度接续点）：各业务包只落了服务入口
 * （expireClaims / expirePlans / expireCreditLimits / generateDailyRent），调度在此统一接线。
 *
 * <p>开关口径：总开关 fleex.scheduling.enabled（默认 false，部署时开启）决定本类是否注册；
 * 每个任务另有子开关 fleex.scheduling.jobs.&lt;name&gt;.enabled（默认 true）与 cron 配置
 * （fleex.scheduling.jobs.&lt;name&gt;.cron）。任务按租户逐个执行，单租户失败只记日志、
 * 不中断其余租户（与「调度归 Infra/总控排期」的接续约定一致，执行口径不变）。
 */
@Component
@ConditionalOnProperty(prefix = "fleex.scheduling", name = "enabled", havingValue = "true")
public class ScheduledJobs {

    private static final Logger log = LoggerFactory.getLogger(ScheduledJobs.class);
    private static final String OPERATOR = "scheduler";

    private final TenantRepository tenantRepository;
    private final ClaimService claimService;
    private final PricingPlanService pricingPlanService;
    private final CustomerCreditService customerCreditService;
    private final RentService rentService;
    private final WarningTimeoutScanService warningTimeoutScanService;
    private final WarningPushService warningPushService;
    private final OrderPoolService orderPoolService;
    private final IntegrationOutboxService integrationOutboxService;
    private final PlatformSyncService platformSyncService;
    private final PlatformAutoConfirmService platformAutoConfirmService;
    private final ForecastPoolService forecastPoolService;
    private final PlatformInventoryAutoPushService platformInventoryAutoPushService;
    private final PlatformHealthService platformHealthService;
    private final AttachmentCapacityService attachmentCapacityService;
    private final AttachmentOrphanReconcileService attachmentOrphanReconcileService;
    private final VoucherRetentionService voucherRetentionService;
    private final PdaDeviceService pdaDeviceService;

    @Value("${fleex.scheduling.jobs.claim-expiry.enabled:true}")
    private boolean claimExpiryEnabled;
    @Value("${fleex.scheduling.jobs.plan-expiry.enabled:true}")
    private boolean planExpiryEnabled;
    @Value("${fleex.scheduling.jobs.credit-expiry.enabled:true}")
    private boolean creditExpiryEnabled;
    @Value("${fleex.scheduling.jobs.daily-rent.enabled:true}")
    private boolean dailyRentEnabled;
    @Value("${fleex.scheduling.jobs.warning-scan.enabled:true}")
    private boolean warningScanEnabled;
    @Value("${fleex.scheduling.jobs.integration-dispatch.enabled:true}")
    private boolean integrationDispatchEnabled;
    @Value("${fleex.scheduling.jobs.platform-sync.enabled:true}")
    private boolean platformSyncEnabled;
    @Value("${fleex.scheduling.jobs.platform-health.enabled:true}")
    private boolean platformHealthEnabled;
    @Value("${fleex.scheduling.jobs.attachment-capacity.enabled:true}")
    private boolean attachmentCapacityEnabled;
    @Value("${fleex.scheduling.jobs.attachment-orphan-reconcile.enabled:true}")
    private boolean attachmentOrphanReconcileEnabled;
    @Value("${fleex.scheduling.jobs.platform-order-rules.enabled:true}")
    private boolean platformOrderRulesEnabled;
    @Value("${fleex.scheduling.jobs.voucher-retention.enabled:true}")
    private boolean voucherRetentionEnabled;
    @Value("${fleex.scheduling.jobs.pda-bind-token-cleanup.enabled:true}")
    private boolean pdaBindTokenCleanupEnabled;

    public ScheduledJobs(TenantRepository tenantRepository,
                         ClaimService claimService,
                         PricingPlanService pricingPlanService,
                         CustomerCreditService customerCreditService,
                         RentService rentService,
                         WarningTimeoutScanService warningTimeoutScanService,
                         WarningPushService warningPushService,
                         OrderPoolService orderPoolService,
                         IntegrationOutboxService integrationOutboxService,
                         PlatformSyncService platformSyncService,
                         PlatformAutoConfirmService platformAutoConfirmService,
                         ForecastPoolService forecastPoolService,
                         PlatformInventoryAutoPushService platformInventoryAutoPushService,
                         PlatformHealthService platformHealthService,
                         AttachmentCapacityService attachmentCapacityService,
                         AttachmentOrphanReconcileService attachmentOrphanReconcileService,
                         VoucherRetentionService voucherRetentionService,
                         PdaDeviceService pdaDeviceService) {
        this.tenantRepository = tenantRepository;
        this.claimService = claimService;
        this.pricingPlanService = pricingPlanService;
        this.customerCreditService = customerCreditService;
        this.rentService = rentService;
        this.warningTimeoutScanService = warningTimeoutScanService;
        this.warningPushService = warningPushService;
        this.orderPoolService = orderPoolService;
        this.integrationOutboxService = integrationOutboxService;
        this.platformSyncService = platformSyncService;
        this.platformAutoConfirmService = platformAutoConfirmService;
        this.forecastPoolService = forecastPoolService;
        this.platformInventoryAutoPushService = platformInventoryAutoPushService;
        this.platformHealthService = platformHealthService;
        this.attachmentCapacityService = attachmentCapacityService;
        this.attachmentOrphanReconcileService = attachmentOrphanReconcileService;
        this.voucherRetentionService = voucherRetentionService;
        this.pdaDeviceService = pdaDeviceService;
    }

    /** 认领单到期（创建 +30 天，WP-04 接续点）：每日 03:10 逐租户过期处理。 */
    @Scheduled(cron = "${fleex.scheduling.jobs.claim-expiry.cron:0 10 3 * * *}")
    public void expireClaims() {
        if (!claimExpiryEnabled) {
            return;
        }
        runPerTenant("claim-expiry", tenantId -> claimService.expireClaims(tenantId, OPERATOR));
    }

    /** 报价方案到期流转（WP-07 接续点）：每日 00:05 逐租户处理。 */
    @Scheduled(cron = "${fleex.scheduling.jobs.plan-expiry.cron:0 5 0 * * *}")
    public void expirePlans() {
        if (!planExpiryEnabled) {
            return;
        }
        LocalDate today = LocalDate.now();
        runPerTenant("plan-expiry", tenantId -> pricingPlanService.expirePlans(tenantId, today, OPERATOR));
    }

    /** 授信额度到期清零（WP-07 接续点）：每日 00:10 逐租户处理。 */
    @Scheduled(cron = "${fleex.scheduling.jobs.credit-expiry.cron:0 10 0 * * *}")
    public void expireCreditLimits() {
        if (!creditExpiryEnabled) {
            return;
        }
        LocalDate today = LocalDate.now();
        runPerTenant("credit-expiry",
                tenantId -> customerCreditService.expireCreditLimits(tenantId, today, OPERATOR));
    }

    /** 仓租日结（WP-07 接续点）：每日 11:00 生成前一日仓租单（领星实测出单时点口径）。 */
    @Scheduled(cron = "${fleex.scheduling.jobs.daily-rent.cron:0 0 11 * * *}")
    public void generateDailyRent() {
        if (!dailyRentEnabled) {
            return;
        }
        LocalDate rentDate = LocalDate.now().minusDays(1);
        runPerTenant("daily-rent", tenantId -> rentService.generateDailyRent(tenantId, rentDate, OPERATOR));
    }

    /**
     * 预警超时扫描 + 待推送冲刷（P0009）：默认每 5 分钟逐租户扫描超时候选并生成消息，
     * 同轮冲刷限流窗口内滞留的待推送消息（间隔可配：fleex.scheduling.jobs.warning-scan.cron）。
     */
    @Scheduled(cron = "${fleex.scheduling.jobs.warning-scan.cron:0 */5 * * * *}")
    public void scanWarnings() {
        if (!warningScanEnabled) {
            return;
        }
        java.time.Instant now = java.time.Instant.now();
        runPerTenant("warning-scan", tenantId -> runSteps("warning-scan", tenantId, java.util.List.of(
                new Step("scan", id -> warningTimeoutScanService.scanTenant(id, now)),
                new Step("flush", id -> warningPushService.flushPending(id)))));
    }

    /**
     * 对接回传冲刷 + 出库状态同步（对接一期）：默认每 5 分钟逐租户先同步
     * 已出库池单（回传 ORDER_SHIPPED 入队）再冲刷到期 outbox（退避/死信
     * 口径在 IntegrationOutboxService）。
     */
    @Scheduled(cron = "${fleex.scheduling.jobs.integration-dispatch.cron:0 */5 * * * *}")
    public void dispatchIntegration() {
        if (!integrationDispatchEnabled) {
            return;
        }
        runPerTenant("integration-dispatch", tenantId -> runSteps("integration-dispatch", tenantId,
                java.util.List.of(
                        new Step("sync-shipped", id -> orderPoolService.syncShipped(id, OPERATOR)),
                        new Step("sync-fee-details", id -> orderPoolService.syncFeeDetails(id, OPERATOR)),
                        new Step("sync-forecast-fee-details",
                                id -> forecastPoolService.syncForecastFeeDetails(id, OPERATOR)),
                        new Step("platform-auto-confirm",
                                id -> platformAutoConfirmService.dispatchDueConfirmations(id, OPERATOR)),
                        new Step("platform-inventory-push",
                                id -> platformInventoryAutoPushService.dispatchDueInventoryPushes(id, OPERATOR)),
                        new Step("outbox-dispatch",
                                id -> integrationOutboxService.dispatchDue(id, OPERATOR).sent()))));
    }

    /**
     * 平台层同步（D0017 B2）：默认每 10 分钟逐租户对已授权店铺
     * 水位拉单进订单池 + 库存回写（webhook 快路径的对账兜底）。
     */
    @Scheduled(cron = "${fleex.scheduling.jobs.platform-sync.cron:0 */10 * * * *}")
    public void syncPlatforms() {
        if (!platformSyncEnabled) {
            return;
        }
        runPerTenant("platform-sync", tenantId -> platformSyncService.syncTenant(tenantId, OPERATOR));
    }

    /** 平台连接健康巡检：默认每日 08:30 逐租户巡检令牌临期/过期落异常队列。 */
    @Scheduled(cron = "${fleex.scheduling.jobs.platform-health.cron:0 30 8 * * *}")
    public void patrolPlatformHealth() {
        if (!platformHealthEnabled) {
            return;
        }
        runPerTenant("platform-health", tenantId ->
                platformHealthService.patrol(tenantId, OPERATOR).exceptionsRaised());
    }

    /** 附件卷容量水位巡检：默认每日 08:40 逐租户巡检，达 80% 落审计告警。 */
    @Scheduled(cron = "${fleex.scheduling.jobs.attachment-capacity.cron:0 40 8 * * *}")
    public void patrolAttachmentCapacity() {
        if (!attachmentCapacityEnabled) {
            return;
        }
        runPerTenant("attachment-capacity", tenantId ->
                attachmentCapacityService.patrol(tenantId, OPERATOR).alertRaised() ? 1 : 0);
    }

    /**
     * 附件卷孤儿对账（深挖二十三轮）：默认每日 08:50 全局一轮（键空间全局，
     * 不逐租户）；dry-run 默认开，env 关闭后才真删超宽限期孤儿。
     */
    @Scheduled(cron = "${fleex.scheduling.jobs.attachment-orphan-reconcile.cron:0 50 8 * * *}")
    public void reconcileAttachmentOrphans() {
        if (!attachmentOrphanReconcileEnabled) {
            return;
        }
        try {
            attachmentOrphanReconcileService.reconcileConfigured(OPERATOR);
        } catch (RuntimeException e) {
            log.warn("附件孤儿对账失败", e);
        }
    }

    /**
     * 充值凭证保留期清理（深挖三十二轮）：默认每日 09:00 全局一轮；
     * 保留期默认 0=关、dry-run 默认开（数值待 Justin 定），调度主
     * 开关仍默认关（D0020）。
     */
    @Scheduled(cron = "${fleex.scheduling.jobs.voucher-retention.cron:0 0 9 * * *}")
    public void cleanupVoucherRetention() {
        if (!voucherRetentionEnabled) {
            return;
        }
        try {
            voucherRetentionService.cleanupConfigured(OPERATOR);
        } catch (RuntimeException e) {
            log.warn("凭证保留期清理失败", e);
        }
    }

    /**
     * PDA bind-token 过期件清理（深挖四十二轮，§161 登记）：默认每日
     * 09:10 逐租户；dry-run 默认开（配置见 PdaDeviceService），调度
     * 主开关仍默认关（D0020）。
     */
    @Scheduled(cron = "${fleex.scheduling.jobs.pda-bind-token-cleanup.cron:0 10 9 * * *}")
    public void cleanupPdaBindTokens() {
        if (!pdaBindTokenCleanupEnabled) {
            return;
        }
        runPerTenant("pda-bind-token-cleanup", tenantId ->
                (int) pdaDeviceService.cleanupConfigured(tenantId, OPERATOR).deleted());
    }

    /** 延时订单规则到期应用（TC-WP10-012）：默认每 10 分钟逐租户运行到期规则。 */
    @Scheduled(cron = "${fleex.scheduling.jobs.platform-order-rules.cron:0 */10 * * * *}")
    public void applyDueOrderRules() {
        if (!platformOrderRulesEnabled) {
            return;
        }
        runPerTenant("platform-order-rules", tenantId ->
                orderPoolService.applyDueRules(tenantId, null, OPERATOR).applied());
    }

    /** 逐租户执行并汇总：单租户异常隔离，不影响其余租户与下轮调度。 */
    private void runPerTenant(String jobName, ToIntFunction<Long> action) {
        int total = 0;
        int failedTenants = 0;
        for (Tenant tenant : tenantRepository.findAll()) {
            try {
                total += action.applyAsInt(tenant.getId());
            } catch (RuntimeException e) {
                failedTenants++;
                log.error("定时任务 {} 在租户 {} 执行失败", jobName, tenant.getId(), e);
            }
        }
        // 深挖十二轮：完成日志带失败租户数，避免「完成」掩盖整租户失败。
        if (failedTenants > 0) {
            log.warn("定时任务 {} 完成，处理计数 {}，失败租户 {} 个（逐租户根因见上）",
                    jobName, total, failedTenants);
        } else {
            log.info("定时任务 {} 完成，处理计数 {}", jobName, total);
        }
    }

    /** 调度链式步（深挖十二轮步隔离）。 */
    record Step(String name, ToIntFunction<Long> action) {
    }

    /**
     * 深挖十二轮实锤修复：链式任务（integration-dispatch 六步 / warning-scan 两步）
     * 此前同租户内一步抛错即跳过后续全部步——如 syncShipped 失败连 outbox 冲刷
     * 一并停摆整轮。步间无数据依赖，逐 步隔离：失败步记日志计 0，后续步照常，
     * 计数求和口径不变。
     */
    static int runSteps(String jobName, Long tenantId, java.util.List<Step> steps) {
        int total = 0;
        for (Step step : steps) {
            try {
                total += step.action().applyAsInt(tenantId);
            } catch (RuntimeException e) {
                log.error("定时任务 {} 租户 {} 步骤 {} 执行失败（后续步骤照常）",
                        jobName, tenantId, step.name(), e);
            }
        }
        return total;
    }
}
