package com.fleexspace.masterdata.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.platform.domain.AuthSession;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.repo.AuthSessionRepository;
import com.fleexspace.platform.repo.EmployeeRepository;
import com.fleexspace.platform.repo.OmsAccountRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/**
 * REST 令牌鉴权底座（安全轮 2026-12-07，总控设计口径）：
 * 不透明服务端会话令牌——登录签发 → 服务端存会话（只存 SHA-256 哈希，不存明文）→
 * 请求带 Authorization: Bearer → 解析出员工/账号、租户、数据范围。
 * 不引入 JWT：OMS 的 SSO 互斥、停用即时失效都要求服务端可即时吊销的会话，与无状态令牌冲突。
 *
 * <p>解析时复查主体状态（与 {@link OmsSessionService#requireActiveSession} 同口径）：
 * 员工被停用 / OMS 账号被停用 / 客户被停用 → 立即失效该令牌并以停用口径明确提示；
 * 令牌过期 → 失效并 SESSION_INVALID。失效动作走 REQUIRES_NEW 独立事务提交——
 * 调用方随后抛出的异常回滚其自身事务时，不得把失效一并回滚（TC-WP01-010 实测教训）。
 */
@Service
public class AuthTokenService {

    private static final SecureRandom RANDOM = new SecureRandom();

    /** 签发结果：rawToken 只在此刻出现（响应回给登录者），服务端只留哈希。 */
    public record IssuedToken(String rawToken, Instant expiresAt, AuthSession session) {
    }

    /** 解析出的请求身份：租户与范围一律以此为准，不再信任 X-Tenant-Id 头与 account 参数。 */
    public record AuthPrincipal(Long tenantId, AuthSession.PrincipalType principalType, Long principalId,
                                String account, Long customerId, AuthSession.ClientEnd clientEnd, Long sessionId) {
    }

    private final AuthSessionRepository sessionRepository;
    private final EmployeeRepository employeeRepository;
    private final OmsAccountRepository omsAccountRepository;
    private final CustomerRepository customerRepository;
    private final AuditService auditService;
    private final TransactionTemplate requiresNewTx;
    private final Duration tokenTtl;

    public AuthTokenService(AuthSessionRepository sessionRepository,
                            EmployeeRepository employeeRepository,
                            OmsAccountRepository omsAccountRepository,
                            CustomerRepository customerRepository,
                            AuditService auditService,
                            PlatformTransactionManager transactionManager,
                            @Value("${fleex.security.token-ttl-hours:12}") long tokenTtlHours) {
        this.sessionRepository = sessionRepository;
        this.employeeRepository = employeeRepository;
        this.omsAccountRepository = omsAccountRepository;
        this.customerRepository = customerRepository;
        this.auditService = auditService;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.tokenTtl = Duration.ofHours(tokenTtlHours);
    }

    // ---------------------------------------------------------------- 签发

    @Transactional
    public IssuedToken issueForEmployee(Long tenantId, Employee employee, AuthSession.ClientEnd end, String deviceId) {
        return issue(tenantId, AuthSession.PrincipalType.EMPLOYEE, employee.getId(),
                employee.getAccount(), null, end, deviceId);
    }

    @Transactional
    public IssuedToken issueForOmsAccount(Long tenantId, OmsAccount account, String deviceId) {
        return issue(tenantId, AuthSession.PrincipalType.OMS_ACCOUNT, account.getId(),
                account.getAccount(), account.getCustomerId(), AuthSession.ClientEnd.OMS, deviceId);
    }

    private IssuedToken issue(Long tenantId, AuthSession.PrincipalType type, Long principalId,
                              String account, Long customerId, AuthSession.ClientEnd end, String deviceId) {
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        AuthSession session = new AuthSession();
        session.setTenantId(tenantId);
        session.setTokenHash(sha256Hex(rawToken));
        session.setPrincipalType(type);
        session.setPrincipalId(principalId);
        session.setAccount(account);
        session.setCustomerId(customerId);
        session.setClientEnd(end);
        session.setExpiresAt(Instant.now().plus(tokenTtl));
        session.setActive(true);
        session.setDeviceId(deviceId);
        session.setCreatedBy(account);
        AuthSession saved = sessionRepository.save(session);
        auditService.record(tenantId, type.name(), account, "AUTH_TOKEN_ISSUED",
                "AuthSession", String.valueOf(saved.getId()), "end=" + end);
        return new IssuedToken(rawToken, saved.getExpiresAt(), saved);
    }

    // ---------------------------------------------------------------- 解析与失效

    /**
     * 解析 Bearer 令牌 → 身份。任何无效情形抛 BizException：
     * 不存在/已失效/已过期 → SESSION_INVALID（401 口径）；主体被停用 → ACCOUNT_DISABLED（403，原文口径）。
     */
    @Transactional
    public AuthPrincipal resolve(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new BizException(ErrorCode.SESSION_INVALID);
        }
        AuthSession session = sessionRepository.findByTokenHash(sha256Hex(rawToken))
                .filter(AuthSession::isActive)
                .orElseThrow(() -> new BizException(ErrorCode.SESSION_INVALID));
        if (session.getExpiresAt().isBefore(Instant.now())) {
            deactivate(session.getId());
            throw new BizException(ErrorCode.SESSION_INVALID, "令牌已过期，请重新登录");
        }
        assertPrincipalStillValid(session);
        return new AuthPrincipal(session.getTenantId(), session.getPrincipalType(), session.getPrincipalId(),
                session.getAccount(), session.getCustomerId(), session.getClientEnd(), session.getId());
    }

    private void assertPrincipalStillValid(AuthSession session) {
        Long tenantId = session.getTenantId();
        switch (session.getPrincipalType()) {
            case EMPLOYEE -> {
                Employee employee = employeeRepository.findById(session.getPrincipalId())
                        .filter(e -> e.getTenantId().equals(tenantId))
                        .orElseThrow(() -> new BizException(ErrorCode.SESSION_INVALID));
                if (employee.getStatus() == Employee.Status.DISABLED) {
                    deactivate(session.getId());
                    throw new BizException(ErrorCode.ACCOUNT_DISABLED);
                }
            }
            case OMS_ACCOUNT -> {
                OmsAccount acc = omsAccountRepository.findById(session.getPrincipalId())
                        .filter(a -> a.getTenantId().equals(tenantId))
                        .orElseThrow(() -> new BizException(ErrorCode.SESSION_INVALID));
                if (!acc.isEnabled()) {
                    deactivate(session.getId());
                    throw new BizException(ErrorCode.ACCOUNT_DISABLED);
                }
                Customer customer = customerRepository.findByTenantIdAndId(tenantId, acc.getCustomerId())
                        .orElseThrow(() -> new BizException(ErrorCode.SESSION_INVALID));
                // 深挖二十七轮：软删客户旧令牌一并失效（同停用口径）
                if (customer.isDeleted() || customer.getStatus() == Customer.Status.DISABLED) {
                    deactivate(session.getId());
                    throw new BizException(ErrorCode.ACCOUNT_DISABLED,
                            "账号已经被停用，请联系WMS管理员");
                }
            }
        }
    }

    /** 登出：令牌立即失效（幂等，未知令牌静默）。 */
    @Transactional
    public void logout(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return;
        }
        sessionRepository.findByTokenHash(sha256Hex(rawToken)).ifPresent(s -> {
            if (s.isActive()) {
                s.setActive(false);
                sessionRepository.save(s);
                auditService.record(s.getTenantId(), s.getPrincipalType().name(), s.getAccount(),
                        "AUTH_TOKEN_LOGOUT", "AuthSession", String.valueOf(s.getId()), null);
            }
        });
    }

    /** 吊销某主体的全部活跃令牌（停用处置等场景的服务端入口）。 */
    @Transactional
    public void revokeAll(Long tenantId, AuthSession.PrincipalType type, Long principalId) {
        List<AuthSession> sessions = sessionRepository
                .findByTenantIdAndPrincipalTypeAndPrincipalIdAndActiveTrue(tenantId, type, principalId);
        for (AuthSession s : sessions) {
            s.setActive(false);
            sessionRepository.save(s);
        }
    }

    /** 失效必须独立提交（见类注释）：与随后抛出的业务异常分属两笔事务。 */
    private void deactivate(Long sessionId) {
        requiresNewTx.executeWithoutResult(status ->
                sessionRepository.findById(sessionId).ifPresent(s -> {
                    s.setActive(false);
                    sessionRepository.save(s);
                }));
    }

    static String sha256Hex(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
