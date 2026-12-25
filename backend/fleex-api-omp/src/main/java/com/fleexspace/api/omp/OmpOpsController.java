package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.billing.service.CustomerCreditService;
import com.fleexspace.billing.service.RentService;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.service.ClaimService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * OMP：运维触发面（WP-04 缺口补齐包，契约 OMP v1.0.7 新增）——把只有定时任务驱动的
 * 服务层动作开一个手动触发口，供运营处置与到期口径验证；生产定时任务口径不变
 * （ScheduledJobs 仍按各自 cron 与开关运行，本控制器不改调度配置）。
 * 计费侧端点补齐包（契约 OMP v1.0.10）续增仓租日结与授信到期清零两个触发口，同口径。
 */
@RestController
@RequestMapping("/api/omp/ops")
public class OmpOpsController {

    private final ClaimService claimService;
    private final RentService rentService;
    private final CustomerCreditService creditService;
    private final OmpActorResolver actorResolver;

    public OmpOpsController(ClaimService claimService, RentService rentService,
                            CustomerCreditService creditService, OmpActorResolver actorResolver) {
        this.claimService = claimService;
        this.rentService = rentService;
        this.creditService = creditService;
        this.actorResolver = actorResolver;
    }

    /** 手动触发一次认领到期的返回体：本次到期单数。 */
    public record ClaimExpiryRunResult(int expiredCount) {
    }

    /** 手动触发一次仓租日结的入参：rentDate 可空——省略时与定时任务同口径（前一日，T+1）。 */
    public record RentSettlementRunRequest(LocalDate rentDate) {
    }

    /** 手动触发一次仓租日结的返回体：实际结算日 + 本次新生成的仓租费用单数。 */
    public record RentSettlementRunResult(LocalDate rentDate, int createdCount) {
    }

    /** 手动触发一次授信到期清零的返回体：本次清零的授信行数。 */
    public record CreditExpiryRunResult(int clearedCount) {
    }

    /**
     * 认领到期手动触发（TC-WP04-015 流转腿）：对当前租户执行一次 ClaimService.expireClaims——
     * 仅 PENDING_CLAIM 且仓库时区今日已过失效日的单据落 EXPIRED 并回落异常区虚拟库位，
     * 口径与定时任务完全一致；返回本次到期单数。
     */
    @PostMapping("/claim-expiry/run")
    public ApiResponse<ClaimExpiryRunResult> runClaimExpiry(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(new ClaimExpiryRunResult(claimService.expireClaims(tenantId, operator)));
    }

    /**
     * 仓租日结手动触发（TC-WP07-018~021 日结腿）：对当前租户执行一次 RentService.generateDailyRent——
     * 与定时任务同一 service 方法（遍历生效应收方案仓租表出单并过账，重复调用不重复出单）；
     * rentDate 省略时取前一日（与 ScheduledJobs 的 T+1 口径一致），显式传日期供运营补结/口径验证。
     */
    @PostMapping("/rent-settlement/run")
    public ApiResponse<RentSettlementRunResult> runRentSettlement(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                  @RequestHeader(value = "Authorization", required = false) String authorization,
                                                                  @Valid @RequestBody(required = false)
                                                                  RentSettlementRunRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        LocalDate rentDate = req == null || req.rentDate() == null
                ? LocalDate.now().minusDays(1) : req.rentDate();
        return ApiResponse.ok(new RentSettlementRunResult(rentDate,
                rentService.generateDailyRent(tenantId, rentDate, operator)));
    }

    /**
     * 授信到期清零手动触发（TC-WP07-024 到期腿）：对当前租户执行一次
     * CustomerCreditService.expireCreditLimits（今日口径）——与定时任务（每日 00:10）同一
     * service 方法：到期行逐币种清零并落操作日志，未到期行不动；返回本次清零行数。
     */
    @PostMapping("/credit-expiry/run")
    public ApiResponse<CreditExpiryRunResult> runCreditExpiry(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(new CreditExpiryRunResult(
                creditService.expireCreditLimits(tenantId, LocalDate.now(), operator)));
    }
}
