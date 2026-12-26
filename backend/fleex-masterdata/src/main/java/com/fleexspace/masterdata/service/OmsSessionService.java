package com.fleexspace.masterdata.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.domain.OmsSession;
import com.fleexspace.platform.domain.TrustedDevice;
import com.fleexspace.platform.domain.VerificationChallenge;
import com.fleexspace.platform.repo.OmsAccountRepository;
import com.fleexspace.platform.repo.OmsSessionRepository;
import com.fleexspace.platform.repo.TrustedDeviceRepository;
import com.fleexspace.platform.repo.VerificationChallengeRepository;
import com.fleexspace.platform.service.AuditService;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.VerificationCodeSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * OMS 登录会话流（规格 §8.3 全链）：密码校验 →（重置过则强制改密）→ 新设备二次验证 → 设备信任免验；
 * OMP「跳转OMS登录」SSO（免密免验证、多客户互斥）；会话有效性复查（客户停用即失效且明确提示）。
 *
 * <p>拦截顺序（§33 定论 + TC-WP01-010）：密码先验；客户停用在密码之后、<b>二次验证发起之前</b>拦截——
 * 停用客户登录绝不产生验证挑战。已登录会话在客户被停用后，下一次会话校验即失效，
 * 并以停用原文明确提示（领星静默掉线为缺陷，复刻修正）。
 */
@Service
public class OmsSessionService {

    private static final Duration CHALLENGE_TTL = Duration.ofMinutes(10);
    private static final SecureRandom RANDOM = new SecureRandom();

    public enum LoginStage {
        /** 登录完成，会话已签发 */
        SUCCESS,
        /** 密码已重置，须先完成强制改密 */
        MUST_CHANGE_PASSWORD,
        /** 新设备，须完成二次验证 */
        VERIFICATION_REQUIRED
    }

    /**
     * 登录推进结果：SUCCESS 时 sessionToken 非空；VERIFICATION_REQUIRED 时 challengeId 非空。
     * bearerToken（安全轮 2026-12-07）：SUCCESS 时同步签发的 REST 令牌（platform_auth_session），
     * 签发接在既有链末端 issueSession——密码/强制改密/二次验证/SSO 四条路径共用此落点，不重写登录链。
     */
    public record LoginOutcome(LoginStage stage, String sessionToken, Long challengeId, String account,
                               String bearerToken) {
    }

    private final OmsAccountRepository accountRepository;
    private final CustomerRepository customerRepository;
    private final OmsSessionRepository sessionRepository;
    private final TrustedDeviceRepository trustedDeviceRepository;
    private final VerificationChallengeRepository challengeRepository;
    private final OmsAccountService accountService;
    private final AuthTokenService authTokenService;
    private final PasswordEncoder passwordEncoder;
    private final VerificationCodeSender codeSender;
    private final AuditService auditService;
    private final TransactionTemplate requiresNewTx;

    public OmsSessionService(OmsAccountRepository accountRepository,
                             CustomerRepository customerRepository,
                             OmsSessionRepository sessionRepository,
                             TrustedDeviceRepository trustedDeviceRepository,
                             VerificationChallengeRepository challengeRepository,
                             OmsAccountService accountService,
                             AuthTokenService authTokenService,
                             PasswordEncoder passwordEncoder,
                             VerificationCodeSender codeSender,
                             AuditService auditService,
                             PlatformTransactionManager transactionManager) {
        this.accountRepository = accountRepository;
        this.customerRepository = customerRepository;
        this.sessionRepository = sessionRepository;
        this.trustedDeviceRepository = trustedDeviceRepository;
        this.challengeRepository = challengeRepository;
        this.accountService = accountService;
        this.authTokenService = authTokenService;
        this.passwordEncoder = passwordEncoder;
        this.codeSender = codeSender;
        this.auditService = auditService;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ---------------------------------------------------------------- 密码登录

    /**
     * 登录第一步：密码与状态校验（顺序见类注释）。
     * 通过后按账号状态推进：须改密 → MUST_CHANGE_PASSWORD；受信任设备 → 直接签发会话；
     * 新设备 → 发起二次验证挑战。
     */
    @Transactional
    public LoginOutcome beginLogin(Long tenantId, String account, String rawPassword, String deviceId) {
        OmsAccount acc = authenticate(tenantId, account, rawPassword);
        if (acc.isMustChangePassword()) {
            return new LoginOutcome(LoginStage.MUST_CHANGE_PASSWORD, null, null, account, null);
        }
        return proceedAfterPassword(tenantId, acc, deviceId);
    }

    /** 强制改密（重置链路的确定性落点，TC-WP01-008）：改密成功即清标记，随后按设备信任状态推进。 */
    @Transactional
    public LoginOutcome completeForcedChange(Long tenantId, String account, String oldRawPassword,
                                               String newRawPassword, String deviceId) {
        OmsAccount acc = accountService.changePassword(tenantId, account, oldRawPassword, newRawPassword);
        return proceedAfterPassword(tenantId, acc, deviceId);
    }

    /** 密码与客户状态校验：与 OmsAuthService 同一口径，停用拦截在验证发起之前。 */
    private OmsAccount authenticate(Long tenantId, String account, String rawPassword) {
        OmsAccount acc = accountRepository.findByTenantIdAndAccount(tenantId, account)
                .orElseThrow(() -> new BizException(ErrorCode.AUTH_FAILED));
        if (!passwordEncoder.matches(rawPassword, acc.getPasswordHash())) {
            throw new BizException(ErrorCode.AUTH_FAILED);
        }
        if (!acc.isEnabled()) {
            throw new BizException(ErrorCode.ACCOUNT_DISABLED);
        }
        Customer customer = loadCustomer(tenantId, acc.getCustomerId());
        assertCustomerLoginable(customer);
        return acc;
    }

    private void assertCustomerLoginable(Customer customer) {
        // 深挖二十七轮：软删客户此前只查 status，ACTIVE 被软删仍可登录
        if (customer.isDeleted()) {
            throw new BizException(ErrorCode.ACCOUNT_DISABLED, "账号已经被停用，请联系WMS管理员");
        }
        switch (customer.getStatus()) {
            case DISABLED -> throw new BizException(ErrorCode.ACCOUNT_DISABLED,
                    "账号已经被停用，请联系WMS管理员");
            case PENDING_ACTIVATION -> throw new BizException(ErrorCode.ACCOUNT_PENDING_ACTIVATION);
            case ACTIVE -> {
                // 放行
            }
        }
    }

    private LoginOutcome proceedAfterPassword(Long tenantId, OmsAccount acc, String deviceId) {
        // 深挖二十七轮：空白 deviceId 此前可登记为受信任设备免二次验证
        if (deviceId != null && deviceId.isBlank()) {
            deviceId = null;
        }
        if (deviceId != null && trustedDeviceRepository
                .existsByTenantIdAndAccountIdAndDeviceId(tenantId, acc.getId(), deviceId)) {
            OmsSession session = issueSession(tenantId, acc, OmsSession.LoginType.PASSWORD, null, deviceId);
            return successOutcome(tenantId, acc, session);
        }
        VerificationChallenge challenge = issueChallenge(tenantId, acc, deviceId);
        return new LoginOutcome(LoginStage.VERIFICATION_REQUIRED, null, challenge.getId(), acc.getAccount(), null);
    }

    private VerificationChallenge issueChallenge(Long tenantId, OmsAccount acc, String deviceId) {
        Customer customer = loadCustomer(tenantId, acc.getCustomerId());
        VerificationChallenge.Channel channel = customer.getSecondFactorChannel() == Customer.SecondFactorChannel.EMAIL
                ? VerificationChallenge.Channel.EMAIL
                : VerificationChallenge.Channel.SMS;
        // 投递目标：SMS 走验证码手机号路由（本人优先、回落主账号）；EMAIL 用账号本人邮箱
        String target = channel == VerificationChallenge.Channel.EMAIL
                ? acc.getEmail()
                : accountService.resolveVerificationPhone(tenantId, acc.getAccount());
        // 深挖二十九轮：新挑战作废同账号旧 PENDING——此前多次 begin 并存多枚
        // 有效码，任一枚对码即可登录，爆破面成倍放大。
        for (VerificationChallenge prior : challengeRepository
                .findByTenantIdAndAccountId(tenantId, acc.getId())) {
            if (prior.getStatus() == VerificationChallenge.Status.PENDING) {
                prior.setStatus(VerificationChallenge.Status.EXPIRED);
                challengeRepository.save(prior);
            }
        }
        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        VerificationChallenge challenge = new VerificationChallenge();
        challenge.setTenantId(tenantId);
        challenge.setAccountId(acc.getId());
        challenge.setDeviceId(deviceId);
        challenge.setChannel(channel);
        challenge.setTarget(target);
        challenge.setCodeHash(passwordEncoder.encode(code));
        challenge.setStatus(VerificationChallenge.Status.PENDING);
        challenge.setExpiresAt(Instant.now().plus(CHALLENGE_TTL));
        challenge.setCreatedBy(acc.getAccount());
        VerificationChallenge saved = challengeRepository.save(challenge);
        codeSender.send(channel, target, code);
        return saved;
    }

    /** 二次验证提交：码对 → 信任该设备并签发会话；码错/过期/已用 → VERIFICATION_FAILED。 */
    @Transactional
    public LoginOutcome verifyChallenge(Long tenantId, Long challengeId, String plainCode) {
        VerificationChallenge challenge = challengeRepository.findByTenantIdAndId(tenantId, challengeId)
                .orElseThrow(() -> new BizException(ErrorCode.VERIFICATION_FAILED, "验证已失效，请重新登录"));
        if (challenge.getStatus() != VerificationChallenge.Status.PENDING
                || challenge.getExpiresAt().isBefore(Instant.now())) {
            throw new BizException(ErrorCode.VERIFICATION_FAILED, "验证码已过期或已使用，请重新登录");
        }
        if (!passwordEncoder.matches(plainCode, challenge.getCodeHash())) {
            // 深挖二十九轮：错码计数走 REQUIRES_NEW 独立事务落库——本方法随后
            // 抛错回滚当前事务，同事务递增会被一并回滚、计数永不增长。
            // 达 5 次置 EXPIRED 锁定，6 位码不可在线爆破。
            requiresNewTx.executeWithoutResult(status ->
                    challengeRepository.findById(challenge.getId()).ifPresent(c -> {
                        if (c.getStatus() == VerificationChallenge.Status.PENDING) {
                            c.setAttemptCount(c.getAttemptCount() + 1);
                            if (c.getAttemptCount() >= 5) {
                                c.setStatus(VerificationChallenge.Status.EXPIRED);
                            }
                            challengeRepository.save(c);
                        }
                    }));
            throw new BizException(ErrorCode.VERIFICATION_FAILED, "验证码错误");
        }

        OmsAccount acc = accountRepository.findById(challenge.getAccountId())
                .filter(a -> a.getTenantId().equals(tenantId))
                .orElseThrow(() -> new BizException(ErrorCode.ACCOUNT_NOT_FOUND));
        // 深挖二十九轮：对码后、签发前复查账号/客户当前状态——挑战发出后账号
        // 被停用、客户被停用/软删、密码被重置（mustChangePassword）时，
        // 旧码不得再签发会话。复查不过则挑战独立事务置 EXPIRED 后抛错，
        // 不留「状态恢复后旧码复活」的口子。
        try {
            if (!acc.isEnabled()) {
                throw new BizException(ErrorCode.ACCOUNT_DISABLED);
            }
            assertCustomerLoginable(loadCustomer(tenantId, acc.getCustomerId()));
            if (acc.isMustChangePassword()) {
                throw new BizException(ErrorCode.MUST_CHANGE_PASSWORD);
            }
        } catch (BizException ex) {
            requiresNewTx.executeWithoutResult(status ->
                    challengeRepository.findById(challenge.getId()).ifPresent(c -> {
                        if (c.getStatus() == VerificationChallenge.Status.PENDING) {
                            c.setStatus(VerificationChallenge.Status.EXPIRED);
                            challengeRepository.save(c);
                        }
                    }));
            throw ex;
        }
        challenge.setStatus(VerificationChallenge.Status.USED);
        challengeRepository.save(challenge);
        // 验证通过 → 登记设备信任，此后该设备免验（§8.3）
        if (challenge.getDeviceId() != null && !trustedDeviceRepository
                .existsByTenantIdAndAccountIdAndDeviceId(tenantId, acc.getId(), challenge.getDeviceId())) {
            TrustedDevice device = new TrustedDevice();
            device.setTenantId(tenantId);
            device.setAccountId(acc.getId());
            device.setDeviceId(challenge.getDeviceId());
            trustedDeviceRepository.save(device);
        }
        OmsSession session = issueSession(tenantId, acc, OmsSession.LoginType.PASSWORD, null, challenge.getDeviceId());
        return successOutcome(tenantId, acc, session);
    }

    // ---------------------------------------------------------------- SSO

    /**
     * OMP「跳转OMS登录」（TC-WP01-009）：免密、免强制改密、免二次验证，直接签发客户管理员会话。
     * 互斥：同一员工已有的其他 SSO 会话全部挤下线（跳新客户即退出前一客户）。
     * 停用客户拦截（§8.3）：不给停用客户签发 SSO 会话。
     */
    @Transactional
    public LoginOutcome ssoLogin(Long tenantId, Long customerId, String operatorAccount) {
        Customer customer = loadCustomer(tenantId, customerId);
        assertCustomerLoginable(customer);
        OmsAccount admin = accountRepository
                .findByTenantIdAndCustomerIdAndType(tenantId, customerId, OmsAccount.Type.ADMIN)
                .orElseThrow(() -> new BizException(ErrorCode.ACCOUNT_NOT_FOUND, "客户管理员账号不存在"));
        // 互斥挤下线：该员工名下其余活跃 SSO 会话全部失效
        List<OmsSession> others = sessionRepository.findByTenantIdAndSsoOperatorAndLoginTypeAndActiveTrue(
                tenantId, operatorAccount, OmsSession.LoginType.SSO);
        for (OmsSession other : others) {
            other.setActive(false);
            sessionRepository.save(other);
        }
        OmsSession session = issueSession(tenantId, admin, OmsSession.LoginType.SSO, operatorAccount, null);
        auditService.record(tenantId, "EMPLOYEE", operatorAccount, "OMS_SSO_LOGIN",
                "Customer", String.valueOf(customerId), "admin=" + admin.getAccount());
        return successOutcome(tenantId, admin, session);
    }

    /** SUCCESS 落点：既有 OmsSession 之外同步签发 REST 令牌（安全轮），两套会话并行、各自失效口径不变。 */
    private LoginOutcome successOutcome(Long tenantId, OmsAccount acc, OmsSession session) {
        AuthTokenService.IssuedToken bearer = authTokenService.issueForOmsAccount(tenantId, acc, session.getDeviceId());
        return new LoginOutcome(LoginStage.SUCCESS, session.getToken(), null, acc.getAccount(), bearer.rawToken());
    }

    // ---------------------------------------------------------------- 会话校验

    /**
     * 会话有效性复查（页面刷新/接口调用时）：会话不存在或已失效 → SESSION_INVALID；
     * 客户在登录后被停用 → 立即失效该会话并以停用原文明确提示（TC-WP01-010，复刻修正领星静默掉线）。
     */
    @Transactional
    public OmsAccount requireActiveSession(Long tenantId, String token) {
        OmsSession session = sessionRepository.findByTenantIdAndToken(tenantId, token)
                .filter(OmsSession::isActive)
                .orElseThrow(() -> new BizException(ErrorCode.SESSION_INVALID));
        OmsAccount acc = accountRepository.findById(session.getAccountId())
                .filter(a -> a.getTenantId().equals(tenantId))
                .orElseThrow(() -> new BizException(ErrorCode.SESSION_INVALID));
        if (!acc.isEnabled()) {
            deactivateSession(session.getId());
            throw new BizException(ErrorCode.ACCOUNT_DISABLED);
        }
        Customer customer = loadCustomer(tenantId, acc.getCustomerId());
        if (customer.getStatus() == Customer.Status.DISABLED) {
            deactivateSession(session.getId());
            throw new BizException(ErrorCode.ACCOUNT_DISABLED, "账号已经被停用，请联系WMS管理员");
        }
        return acc;
    }

    /**
     * 注销会话必须独立提交：调用方随后抛出的 BizException 会回滚当前事务，
     * 若注销与抛错同事务，失效动作会被一并回滚（实测缺陷，TC-WP01-010 第二次校验须见 SESSION_INVALID）。
     */
    private void deactivateSession(Long sessionId) {
        requiresNewTx.executeWithoutResult(status ->
                sessionRepository.findById(sessionId).ifPresent(s -> {
                    s.setActive(false);
                    sessionRepository.save(s);
                }));
    }

    @Transactional
    public void logout(Long tenantId, String token) {
        sessionRepository.findByTenantIdAndToken(tenantId, token).ifPresent(s -> {
            s.setActive(false);
            sessionRepository.save(s);
        });
    }

    private OmsSession issueSession(Long tenantId, OmsAccount acc, OmsSession.LoginType type,
                                    String ssoOperator, String deviceId) {
        OmsSession session = new OmsSession();
        session.setTenantId(tenantId);
        session.setToken(UUID.randomUUID().toString());
        session.setAccountId(acc.getId());
        session.setCustomerId(acc.getCustomerId());
        session.setLoginType(type);
        session.setSsoOperator(ssoOperator);
        session.setDeviceId(deviceId);
        session.setActive(true);
        session.setCreatedBy(acc.getAccount());
        OmsSession saved = sessionRepository.save(session);
        auditService.record(tenantId, "OMS_ACCOUNT", acc.getAccount(), "OMS_LOGIN",
                "OmsAccount", String.valueOf(acc.getId()), "type=" + type);
        return saved;
    }

    private Customer loadCustomer(Long tenantId, Long customerId) {
        return customerRepository.findByTenantIdAndId(tenantId, customerId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "客户不存在: " + customerId));
    }
}
