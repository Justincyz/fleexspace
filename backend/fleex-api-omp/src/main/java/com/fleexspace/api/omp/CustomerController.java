package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.billing.service.CustomerCreditService;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.CustomerCreditLimit;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.masterdata.service.OmsSessionService;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.service.OmsAccountService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * OMP：客户管理（WP-02）——创建（系统生成代码 + 管理员账号）、状态流转、列表。
 * 计费侧端点补齐包（契约 OMP v1.0.10）新增：预警余额设置面（TC-WP07-023）与
 * 客户授信行读写（TC-WP07-024，授信服务层 CustomerCreditService 此前无 REST 面）。
 * 建客户 DTO 不补 warningBalance 字段：与限制下单金额（orderLimitAmount）先例一致，
 * 运营阈值类标量一律走建后专用维护端点，不进建客户命令。
 * OMS 账号/角色管理 REST 面补齐包（契约 OMP v1.0.12）续增：客户软删（TC-WP01-012）、
 * OMP 代管重置 OMS 账号密码（TC-WP01-008 的 OMP 路径）、跳转 OMS 登录 SSO 发起
 * （TC-WP01-009）——三者服务层（softDeleteCustomer / OmsAccountService.resetPassword /
 * OmsSessionService.ssoLogin）此前均无 REST 面。
 */
@RestController
@RequestMapping("/api/omp/customers")
public class CustomerController {

    private final CustomerService customerService;
    private final CustomerCreditService creditService;
    private final OmsAccountService omsAccountService;
    private final OmsSessionService omsSessionService;
    private final OmpActorResolver actorResolver;

    public CustomerController(CustomerService customerService, CustomerCreditService creditService,
                              OmsAccountService omsAccountService, OmsSessionService omsSessionService,
                              OmpActorResolver actorResolver) {
        this.customerService = customerService;
        this.creditService = creditService;
        this.omsAccountService = omsAccountService;
        this.omsSessionService = omsSessionService;
        this.actorResolver = actorResolver;
    }

    public record CreateCustomerRequest(@NotBlank(message = "客户名称不能为空") String name, String company, String country,
                                        @NotBlank(message = "管理员账号不能为空") String adminAccount, @NotBlank(message = "管理员密码不能为空") String adminPassword,
                                        String adminEmail, String adminPhone,
                                        boolean productReviewExempt, Set<Long> usableWarehouseIds,
                                        String contactEmail, String contactPhone) {
    }

    public record ChangeStatusRequest(Customer.Status target) {
    }

    /** 预警余额设置入参：warningBalance 传 null = 清除为未配置（不预警），见 CustomerService 口径。 */
    public record SetWarningBalanceRequest(BigDecimal warningBalance) {
    }

    /** 授信行设定入参（客户 × 币种一行，D0006）：limitAmount 省略 = 0（服务层既有口径），expiryDate 可空 = 无到期日。 */
    public record SetCreditLimitRequest(@NotBlank(message = "币种不能为空") String currency, @PositiveOrZero(message = "信用额度不得为负") BigDecimal limitAmount,
                                        LocalDate expiryDate) {
    }

    @PostMapping
    public ApiResponse<Customer> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                        @RequestHeader(value = "Authorization", required = false) String authorization,
                                        @Valid @RequestBody CreateCustomerRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        CustomerService.CreateCustomerCommand cmd = new CustomerService.CreateCustomerCommand(
                req.name(), req.company(), req.country(), req.adminAccount(), req.adminPassword(),
                req.adminEmail(), req.adminPhone(), req.productReviewExempt(),
                req.usableWarehouseIds(), req.contactEmail(), req.contactPhone());
        return ApiResponse.ok(customerService.createCustomer(tenantId, cmd, operator));
    }

    /** 客户资料更新入参（深挖二十轮，契约 OMP v1.0.56）：null 维不改、空串清除可空维。 */
    public record UpdateCustomerRequest(String name, String company, String country,
                                        Boolean productReviewExempt, Set<Long> usableWarehouseIds,
                                        String contactEmail, String contactPhone) {
    }

    /**
     * 客户资料更新（承接 frontend §114 登记：编辑此前无更新端点、real 行按钮禁用）：
     * 只动资料维——code/adminAccount 不可改、status/预警/授信/限制下单各有专用面。
     * 操作人取令牌身份（无令牌过渡口径回落 omp-admin，同 SSO 先例），审计可追责到人。
     */
    @PostMapping("/{id}")
    public ApiResponse<Customer> update(@RequestHeader("X-Tenant-Id") Long tenantId,
                                        @RequestHeader(value = "Authorization", required = false)
                                        String authorization,
                                        @PathVariable Long id,
                                        @Valid @RequestBody UpdateCustomerRequest req) {
        CustomerService.UpdateCustomerCommand cmd = new CustomerService.UpdateCustomerCommand(
                req.name(), req.company(), req.country(), req.productReviewExempt(),
                req.usableWarehouseIds(), req.contactEmail(), req.contactPhone());
        return ApiResponse.ok(customerService.updateCustomer(
                tenantId, id, cmd, actorResolver.resolve(tenantId, authorization).account()));
    }

    @PostMapping("/{id}/status")
    public ApiResponse<Customer> changeStatus(@RequestHeader("X-Tenant-Id") Long tenantId,
                                              @RequestHeader(value = "Authorization", required = false) String authorization,
                                              @PathVariable Long id,
                                              @Valid @RequestBody ChangeStatusRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(customerService.changeStatus(tenantId, id, req.target(), operator));
    }

    @GetMapping
    public ApiResponse<List<Customer>> list(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(customerService.listCustomers(tenantId));
    }

    /**
     * 客户列表服务端分页（契约 OMP v1.0.4 新增）：page/size 成对提供时走本变体，
     * 响应 {items, total, page, size}；不带参数仍走上方全量列表，前端现行接法不变。
     */
    @GetMapping(params = {"page", "size"})
    public ApiResponse<CustomerService.CustomerPage> listPaged(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                               @RequestParam int page,
                                                               @RequestParam int size) {
        return ApiResponse.ok(customerService.pageCustomers(tenantId, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<Customer> get(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(customerService.getCustomer(tenantId, id));
    }

    /**
     * 预警余额设置（TC-WP07-023 设值腿）：读面即 GET /{id} 的 warningBalance 字段（客户实体直出）；
     * 本端点为写面——设置后 BalanceWarningService 在过账时点按新阈值判定。
     */
    @PostMapping("/{id}/warning-balance")
    public ApiResponse<Customer> setWarningBalance(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                   @RequestHeader(value = "Authorization", required = false) String authorization,
                                                   @PathVariable Long id,
                                                   @Valid @RequestBody SetWarningBalanceRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(customerService.updateWarningBalance(tenantId, id, req.warningBalance(), operator));
    }

    /** 客户授信矩阵查询（TC-WP07-024）：按币种逐行（D0006），客户不存在回 404（经授信服务校验）。 */
    @GetMapping("/{id}/credit-limits")
    public ApiResponse<List<CustomerCreditLimit>> creditLimits(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                               @PathVariable Long id) {
        customerService.getCustomer(tenantId, id);
        return ApiResponse.ok(creditService.listCreditLimits(tenantId, id));
    }

    /** 授信行设定（TC-WP07-024）：新增或覆盖该币种行，其他币种行不受影响；落操作日志（服务层）。 */
    @PostMapping("/{id}/credit-limits")
    public ApiResponse<CustomerCreditLimit> setCreditLimit(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                           @RequestHeader(value = "Authorization", required = false) String authorization,
                                                           @PathVariable Long id,
                                                           @Valid @RequestBody SetCreditLimitRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(creditService.setCreditLimit(tenantId, id, req.currency(),
                req.limitAmount(), req.expiryDate(), operator));
    }

    /** OMP 代管重置 OMS 账号密码入参（与 OMS 账号管理重置同服务入口）。 */
    public record ResetOmsPasswordRequest(@NotBlank(message = "新密码不能为空") String newPassword) {
    }

    /** SSO 跳转发起结果：目标客户管理员账号 + OMS 会话令牌 + REST 令牌（前端据此完成跳转）。 */
    public record SsoLoginView(String account, String sessionToken, String bearerToken, String stage) {
    }

    /**
     * 客户软删（TC-WP01-012 软删腿）：置 deleted 后业务列表不可见，客户代码永久保留、
     * 永不复用（序号单调，服务层既有口径）。响应回软删后的客户实体（deleted=true），
     * 软删状态亦可经 GET /{id} 回读（详情端点不按软删过滤）；重复删除幂等。
     */
    @DeleteMapping("/{id}")
    public ApiResponse<Customer> softDelete(@RequestHeader("X-Tenant-Id") Long tenantId,
                                            @RequestHeader(value = "Authorization", required = false) String authorization,
                                            @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        customerService.softDeleteCustomer(tenantId, id, operator);
        return ApiResponse.ok(customerService.getCustomer(tenantId, id));
    }

    /**
     * OMP 代管重置 OMS 账号密码（TC-WP01-008 的 OMP 路径）：与 OMS 系统设置→账号管理
     * 重置共用 OmsAccountService.resetPassword——换哈希 + 置强制改密标记，一次生效。
     * 目标账号须属路径客户：不属按账号不存在处理（404 ACCOUNT_NOT_FOUND），不跨客户重置。
     */
    @PostMapping("/{id}/oms-accounts/{account}/reset-password")
    public ApiResponse<Void> resetOmsPassword(@RequestHeader("X-Tenant-Id") Long tenantId,
                                              @RequestHeader(value = "Authorization", required = false) String authorization,
                                              @PathVariable Long id,
                                              @PathVariable String account,
                                              @Valid @RequestBody ResetOmsPasswordRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        customerService.getCustomer(tenantId, id);
        OmsAccount target = omsAccountService.getAccount(tenantId, account);
        if (!target.getCustomerId().equals(id)) {
            throw new BizException(ErrorCode.ACCOUNT_NOT_FOUND, "账号不存在: " + account);
        }
        omsAccountService.resetPassword(tenantId, account, req.newPassword(), operator);
        return ApiResponse.ok();
    }

    /**
     * 跳转 OMS 登录 SSO 发起（TC-WP01-009）：免密、免强制改密、免二次验证，直接签发
     * 客户管理员会话；同一员工对其他客户的既有 SSO 会话被挤下线（互斥，服务层既有口径）；
     * 停用客户拦截回 403 ACCOUNT_DISABLED 原文。发起人账号优先取令牌身份（SSO 互斥以
     * 发起人为键，须为真实员工账号）；无令牌的过渡口径经 OmpActorResolver
     * 回落 omp-admin（深挖二十五轮全仓统一）。
     */
    @PostMapping("/{id}/sso-login")
    public ApiResponse<SsoLoginView> ssoLogin(@RequestHeader("X-Tenant-Id") Long tenantId,
                                              @RequestHeader(value = "Authorization", required = false)
                                              String authorization,
                                              @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        OmsSessionService.LoginOutcome outcome = omsSessionService.ssoLogin(tenantId, id, operator);
        return ApiResponse.ok(new SsoLoginView(outcome.account(), outcome.sessionToken(),
                outcome.bearerToken(), outcome.stage().name()));
    }

}
