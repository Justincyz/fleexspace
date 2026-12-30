package com.fleexspace.platform.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.AuthSession;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.domain.OmsSession;
import com.fleexspace.platform.domain.VerificationChallenge;
import com.fleexspace.platform.repo.AuthSessionRepository;
import com.fleexspace.platform.repo.OmsAccountRepository;
import com.fleexspace.platform.repo.OmsRoleRepository;
import com.fleexspace.platform.repo.OmsSessionRepository;
import com.fleexspace.platform.repo.VerificationChallengeRepository;
import com.fleexspace.platform.security.PasswordPolicy;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.Set;

/**
 * OMS 账号（WP-01）：管理员账号与子账号的创建、个人资料口径、密码重置/改密。
 * F5 定案：个人中心回显联系方式 —— profile 只读账号自身字段，永不回落主账号。
 * 验证码投递路由与显示口径分离：本人有电话投本人、无则回落同客户管理员账号（规格 §4.1）。
 */
@Service
public class OmsAccountService {

    private final OmsAccountRepository repository;
    private final OmsRoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final PasswordPolicy passwordPolicy;
    private final AuditService auditService;
    private final AuthSessionRepository authSessionRepository;
    private final OmsSessionRepository omsSessionRepository;
    private final VerificationChallengeRepository challengeRepository;

    public OmsAccountService(OmsAccountRepository repository,
                             OmsRoleRepository roleRepository,
                             PasswordEncoder passwordEncoder,
                             PasswordPolicy passwordPolicy,
                             AuditService auditService,
                             AuthSessionRepository authSessionRepository,
                             OmsSessionRepository omsSessionRepository,
                             VerificationChallengeRepository challengeRepository) {
        this.repository = repository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
        this.passwordPolicy = passwordPolicy;
        this.auditService = auditService;
        this.authSessionRepository = authSessionRepository;
        this.omsSessionRepository = omsSessionRepository;
        this.challengeRepository = challengeRepository;
    }

    /**
     * 深挖二十九轮：重置/改密同事务吊销该账号全部存量凭证——REST 令牌
     * （AuthSession）、OMS 会话（OmsSession）置 active=false，未决二次验证
     * 挑战置 EXPIRED。此前改密后旧令牌/旧挑战在有效期内仍可用，
     * 「重置密码踢下线」不成立。只动目标账号自身，不连带同客户其他账号。
     */
    private void revokeAllCredentials(Long tenantId, OmsAccount acc) {
        for (AuthSession session : authSessionRepository
                .findByTenantIdAndPrincipalTypeAndPrincipalIdAndActiveTrue(
                        tenantId, AuthSession.PrincipalType.OMS_ACCOUNT, acc.getId())) {
            session.setActive(false);
            authSessionRepository.save(session);
        }
        for (OmsSession session : omsSessionRepository
                .findByTenantIdAndAccountIdAndActiveTrue(tenantId, acc.getId())) {
            session.setActive(false);
            omsSessionRepository.save(session);
        }
        for (VerificationChallenge challenge : challengeRepository
                .findByTenantIdAndAccountId(tenantId, acc.getId())) {
            if (challenge.getStatus() == VerificationChallenge.Status.PENDING) {
                challenge.setStatus(VerificationChallenge.Status.EXPIRED);
                challengeRepository.save(challenge);
            }
        }
    }

    /** 个人中心视图：字段全部来自账号本人（F5）。 */
    public record ProfileView(String account, String type, String email, String phone) {
    }

    @Transactional
    public OmsAccount createAdminAccount(Long tenantId, Long customerId, String account,
                                         String rawPassword, String email, String phone) {
        assertAccountFree(tenantId, account);
        OmsAccount acc = new OmsAccount();
        acc.setTenantId(tenantId);
        acc.setCustomerId(customerId);
        acc.setAccount(account);
        acc.setPasswordHash(passwordEncoder.encode(rawPassword));
        acc.setType(OmsAccount.Type.ADMIN);
        acc.setEmail(email);
        acc.setPhone(phone);
        acc.setWarehouseScopeAll(true);
        OmsAccount saved = repository.save(acc);
        auditService.record(tenantId, "OMS_ACCOUNT", account, "OMS_ADMIN_CREATED",
                "Customer", String.valueOf(customerId), null);
        return saved;
    }

    /**
     * 建子账号（TC-WP01-003）：未绑角色必须拦截并提示「角色不能为空」；
     * 角色须存在且属于同一客户。子账号密码独立于主账号（各自哈希、互不影响）。
     */
    @Transactional
    public OmsAccount createSubAccount(Long tenantId, Long customerId, String account,
                                       String rawPassword, Long omsRoleId,
                                       String email, String phone,
                                       boolean warehouseScopeAll, Set<Long> warehouseIds) {
        if (omsRoleId == null) {
            throw new BizException(ErrorCode.ROLE_REQUIRED, "角色不能为空");
        }
        OmsRole role = roleRepository.findById(omsRoleId)
                .filter(r -> r.getTenantId().equals(tenantId) && r.getCustomerId().equals(customerId))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "角色不存在或不属于该客户: " + omsRoleId));
        assertAccountFree(tenantId, account);
        OmsAccount acc = new OmsAccount();
        acc.setTenantId(tenantId);
        acc.setCustomerId(customerId);
        acc.setAccount(account);
        acc.setPasswordHash(passwordEncoder.encode(rawPassword));
        acc.setType(OmsAccount.Type.SUB);
        acc.setOmsRoleId(role.getId());
        acc.setEmail(email);
        acc.setPhone(phone);
        acc.setWarehouseScopeAll(warehouseScopeAll);
        if (warehouseIds != null) {
            // 防御性拷贝：不可变集合落实体集合字段会在 merge 时炸（同 EmployeeService 口径）
            acc.setWarehouseIds(new HashSet<>(warehouseIds));
        }
        OmsAccount saved = repository.save(acc);
        auditService.record(tenantId, "OMS_ACCOUNT", account, "OMS_SUB_CREATED",
                "Customer", String.valueOf(customerId), null);
        return saved;
    }

    private void assertAccountFree(Long tenantId, String account) {
        if (repository.existsByTenantIdAndAccount(tenantId, account)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "OMS 账号已存在: " + account);
        }
    }

    @Transactional(readOnly = true)
    public OmsAccount getAccount(Long tenantId, String account) {
        return repository.findByTenantIdAndAccount(tenantId, account)
                .orElseThrow(() -> new BizException(ErrorCode.ACCOUNT_NOT_FOUND, "账号不存在: " + account));
    }

    /**
     * 深挖四十九轮（§149 账号变更无行锁销项）：变更入口统一经此锁账号行——
     * 无锁时停用与重置密码并发各读旧行整行回写，丢更新可复活已停用账号
     * 或回滚新密码哈希/强制改密标记。
     */
    private OmsAccount getAccountLocked(Long tenantId, String account) {
        return repository.findByTenantIdAndAccountLocked(tenantId, account)
                .orElseThrow(() -> new BizException(ErrorCode.ACCOUNT_NOT_FOUND, "账号不存在: " + account));
    }

    /** 客户内全部账号（管理员 + 子账号，账号管理面列表）：仓储层按创建序返回。 */
    @Transactional(readOnly = true)
    public java.util.List<OmsAccount> listAccounts(Long tenantId, Long customerId) {
        return repository.findByTenantIdAndCustomerId(tenantId, customerId);
    }

    /**
     * 停用/启用账号（账号管理面）：只落 enabled 标记——「停用即失效」由既有会话校验链
     * 在每次请求时复查本标记并失效会话（AuthTokenService.resolve 与
     * OmsSessionService.requireActiveSession 同口径，与客户停用一致），不在此另建吊销通道。
     * 停用/启用均写审计（TC-WP01-015 关键动作留痕）。
     */
    @Transactional
    public OmsAccount setEnabled(Long tenantId, String account, boolean enabled, String operator) {
        OmsAccount acc = getAccountLocked(tenantId, account);
        acc.setEnabled(enabled);
        OmsAccount saved = repository.save(acc);
        auditService.record(tenantId, "OMS_ACCOUNT", operator,
                enabled ? "OMS_ACCOUNT_ENABLED" : "OMS_ACCOUNT_DISABLED",
                "OmsAccount", String.valueOf(saved.getId()), "account=" + account);
        return saved;
    }

    /** 个人中心：回显本人 email/phone（F5 定案，禁止回显主账号）。 */
    @Transactional(readOnly = true)
    public ProfileView getProfile(Long tenantId, String account) {
        OmsAccount acc = getAccount(tenantId, account);
        return new ProfileView(acc.getAccount(), acc.getType().name(), acc.getEmail(), acc.getPhone());
    }

    /** 本人修改本人联系方式。 */
    @Transactional
    public void updateOwnContact(Long tenantId, String account, String email, String phone) {
        OmsAccount acc = getAccountLocked(tenantId, account);
        acc.setEmail(email);
        acc.setPhone(phone);
        repository.save(acc);
    }

    /**
     * 密码重置（TC-WP01-008 / §8.3）：OMP 重置客户/子账号密码、OMS 账号管理重置子账号密码共用此入口。
     * 重置 = 换哈希 + 置强制改密标记，一次生效、不存在「报成功但密码未生效」；
     * 只动目标账号自身，绝不连带其他账号（主/子密码独立性，TC-WP01-003）。重置写审计（TC-WP01-015）。
     */
    @Transactional
    public void resetPassword(Long tenantId, String account, String newRawPassword, String operator) {
        OmsAccount acc = getAccountLocked(tenantId, account);
        acc.setPasswordHash(passwordEncoder.encode(newRawPassword));
        acc.setMustChangePassword(true);
        repository.save(acc);
        revokeAllCredentials(tenantId, acc);
        auditService.record(tenantId, "OMS_ACCOUNT", operator, "OMS_PASSWORD_RESET",
                "OmsAccount", String.valueOf(acc.getId()), "account=" + account);
    }

    /**
     * 强制改密/本人改密：先验旧密码，再按密码规则（§8.3）校验新密码，
     * 成功后清除强制改密标记。返回更新后的账号。
     */
    @Transactional
    public OmsAccount changePassword(Long tenantId, String account, String oldRawPassword,
                                     String newRawPassword) {
        OmsAccount acc = getAccountLocked(tenantId, account);
        if (!passwordEncoder.matches(oldRawPassword, acc.getPasswordHash())) {
            throw new BizException(ErrorCode.AUTH_FAILED);
        }
        passwordPolicy.validate(account, newRawPassword);
        acc.setPasswordHash(passwordEncoder.encode(newRawPassword));
        acc.setMustChangePassword(false);
        OmsAccount saved = repository.save(acc);
        revokeAllCredentials(tenantId, acc);
        auditService.record(tenantId, "OMS_ACCOUNT", account, "OMS_PASSWORD_CHANGED",
                "OmsAccount", String.valueOf(acc.getId()), null);
        return saved;
    }

    /**
     * 调整子账号仓库数据范围（TC-WP01-004）：只改数据口径，不动角色与菜单（规格 §8.2）。
     * scopeAll=true 恢复全部可用仓；false 时以 warehouseIds 为准。
     */
    @Transactional
    public void updateWarehouseScope(Long tenantId, String account, boolean scopeAll,
                                     Set<Long> warehouseIds, String operator) {
        OmsAccount acc = getAccountLocked(tenantId, account);
        acc.setWarehouseScopeAll(scopeAll);
        acc.setWarehouseIds(warehouseIds == null ? new HashSet<>() : new HashSet<>(warehouseIds));
        repository.save(acc);
        auditService.record(tenantId, "OMS_ACCOUNT", operator, "OMS_WAREHOUSE_SCOPE_CHANGED",
                "OmsAccount", String.valueOf(acc.getId()), "scopeAll=" + scopeAll);
    }

    /**
     * 验证码投递目标（与显示口径分离，规格 §4.1）：
     * 本人有电话 → 本人电话；本人无电话 → 同客户管理员账号电话；都没有 → null（无可用通道）。
     */
    @Transactional(readOnly = true)
    public String resolveVerificationPhone(Long tenantId, String account) {
        OmsAccount acc = getAccount(tenantId, account);
        if (acc.getPhone() != null && !acc.getPhone().isBlank()) {
            return acc.getPhone();
        }
        return repository.findByTenantIdAndCustomerIdAndType(tenantId, acc.getCustomerId(), OmsAccount.Type.ADMIN)
                .map(OmsAccount::getPhone)
                .orElse(null);
    }
}
