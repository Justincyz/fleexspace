package com.fleexspace.integration.service;

import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.repo.IntegrationExceptionRepository;
import com.fleexspace.integration.repo.PlatformConnectionRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 平台连接健康巡检与令牌过期预警（承接 §92–§103 七平台适配器）：
 * 健康状态面按连接派生（不落新表、不臆造平台探活——未接真实账号前
 * 只以本地令牌到期事实判定）；巡检对临期/过期连接落接口异常队列
 * （异常必有落点，绑 backing 连接 + 责任人，同连接同类 OPEN 异常
 * 去重不刷屏），过期且无 refresh 的连接置 AUTH_EXPIRED 停新同步。
 * custom token 无 refresh 不过期口径（§96）恒 HEALTHY_NO_EXPIRY，
 * 不误报。预警条件类型不新造（总控裁定），触达走异常队列既有面。
 */
@Service
public class PlatformHealthService {

    public enum Health {
        HEALTHY, HEALTHY_NO_EXPIRY, TOKEN_EXPIRING_SOON, TOKEN_EXPIRED,
        REFRESH_EXPIRING_SOON, REFRESH_EXPIRED,
        PENDING_AUTHORIZATION, AUTHORIZING, AUTH_EXPIRED, SUSPENDED, DISABLED
    }

    public record ConnectionHealth(Long connectionId, Long customerId, String platformCode,
                                   String shopCode, String status, String authMethod,
                                   String health, Instant tokenExpiresAt,
                                   Instant refreshExpiresAt, Long secondsToTokenExpiry,
                                   Long secondsToRefreshExpiry, String action) {
    }

    public record PatrolResult(int scanned, int expiringSoon, int expired,
                               int exceptionsRaised, int markedAuthExpired) {
    }

    private final PlatformConnectionRepository connectionRepository;
    private final IntegrationExceptionRepository exceptionRepository;
    private final IntegrationSupportService supportService;
    private final Duration tokenWarnAhead;
    private final Duration refreshWarnAhead;
    private final TransactionTemplate tx;

    public PlatformHealthService(PlatformConnectionRepository connectionRepository,
                                 IntegrationExceptionRepository exceptionRepository,
                                 IntegrationSupportService supportService,
                                 @Value("${fleex.platform.health.token-warn-ahead-days:1}")
                                 long tokenWarnAheadDays,
                                 @Value("${fleex.platform.health.refresh-warn-ahead-days:7}")
                                 long refreshWarnAheadDays,
                                 PlatformTransactionManager transactionManager) {
        this.connectionRepository = connectionRepository;
        this.exceptionRepository = exceptionRepository;
        this.supportService = supportService;
        this.tokenWarnAhead = Duration.ofDays(Math.max(0, tokenWarnAheadDays));
        this.refreshWarnAhead = Duration.ofDays(Math.max(0, refreshWarnAheadDays));
        this.tx = new TransactionTemplate(transactionManager);
    }

    @Transactional(readOnly = true)
    public List<ConnectionHealth> health(Long tenantId) {
        Instant now = Instant.now();
        return connectionRepository.findByTenantIdOrderByIdDesc(tenantId).stream()
                .map(c -> healthOf(c, now)).toList();
    }

    public ConnectionHealth healthOf(PlatformConnection c, Instant now) {
        Health health = classify(c, now);
        return new ConnectionHealth(c.getId(), c.getCustomerId(), c.getPlatformCode(),
                c.getShopCode(), c.getStatus().name(), c.getAuthMethod().name(),
                health.name(), c.getTokenExpiresAt(), c.getRefreshExpiresAt(),
                secondsTo(c.getTokenExpiresAt(), now),
                secondsTo(c.getRefreshExpiresAt(), now), actionOf(health));
    }

    Health classify(PlatformConnection c, Instant now) {
        return switch (c.getStatus()) {
            case PENDING_AUTHORIZATION -> Health.PENDING_AUTHORIZATION;
            case AUTHORIZING -> Health.AUTHORIZING;
            case AUTH_EXPIRED -> Health.AUTH_EXPIRED;
            case SUSPENDED -> Health.SUSPENDED;
            case DISABLED -> Health.DISABLED;
            case AUTHORIZED -> classifyAuthorized(c, now);
        };
    }

    private Health classifyAuthorized(PlatformConnection c, Instant now) {
        if (c.getAuthMethod() == PlatformConnection.AuthMethod.CUSTOM_TOKEN
                || (c.getTokenExpiresAt() == null && c.getRefreshExpiresAt() == null)) {
            return Health.HEALTHY_NO_EXPIRY;
        }
        if (c.getRefreshExpiresAt() != null && !c.getRefreshExpiresAt().isAfter(now)) {
            return Health.REFRESH_EXPIRED;
        }
        if (c.getTokenExpiresAt() != null && !c.getTokenExpiresAt().isAfter(now)
                && c.getRefreshTokenCipher() == null) {
            return Health.TOKEN_EXPIRED;
        }
        if (c.getRefreshExpiresAt() != null
                && c.getRefreshExpiresAt().isBefore(now.plus(refreshWarnAhead))) {
            return Health.REFRESH_EXPIRING_SOON;
        }
        if (c.getTokenExpiresAt() != null
                && c.getTokenExpiresAt().isBefore(now.plus(tokenWarnAhead))) {
            return Health.TOKEN_EXPIRING_SOON;
        }
        return Health.HEALTHY;
    }

    private static String actionOf(Health health) {
        return switch (health) {
            case HEALTHY, HEALTHY_NO_EXPIRY -> "无";
            case TOKEN_EXPIRING_SOON -> "令牌临期，同步时将自动刷新；留意刷新失败异常";
            case REFRESH_EXPIRING_SOON -> "refresh 令牌临期，尽快重新授权以免同步中断";
            case TOKEN_EXPIRED, REFRESH_EXPIRED, AUTH_EXPIRED -> "重新授权（或重新录入 token）后恢复同步";
            case PENDING_AUTHORIZATION -> "发起授权或录入 token";
            case AUTHORIZING -> "等待授权回调，超时请重新发起";
            case SUSPENDED -> "运营恢复同步";
            case DISABLED -> "已解绑，如需恢复重新登记";
        };
    }

    /**
     * 巡检：临期/过期落异常队列（去重），过期无 refresh 置 AUTH_EXPIRED。
     * 返回计数供调度/手动触发面呈现。
     *
     * <p>深挖二十九轮：此前整租户单事务拿列表快照全实体 save——巡检期间
     * 刚刷新的令牌/刚解绑的状态会被陈旧快照覆盖回 AUTH_EXPIRED/旧令牌，
     * 并发双巡检双计数双落异常。现逐连接短事务：锁行重读后重新
     * classify，仍临期/过期才落异常/置 AUTH_EXPIRED（与令牌刷新/解绑
     * 同行锁串行化），计数只认本事务真动作；单连接失败隔离不连坐整轮。
     */
    public PatrolResult patrol(Long tenantId, String operator) {
        List<Long> ids = connectionRepository.findByTenantIdOrderByIdDesc(tenantId)
                .stream().map(PlatformConnection::getId).toList();
        int soon = 0, expired = 0, raised = 0, marked = 0;
        for (Long id : ids) {
            PatrolDelta delta;
            try {
                delta = tx.execute(s -> patrolOne(tenantId, id, operator));
            } catch (RuntimeException e) {
                continue;
            }
            if (delta == null) {
                continue;
            }
            soon += delta.soon();
            expired += delta.expired();
            raised += delta.raised();
            marked += delta.marked();
        }
        return new PatrolResult(ids.size(), soon, expired, raised, marked);
    }

    private record PatrolDelta(int soon, int expired, int raised, int marked) {
    }

    private PatrolDelta patrolOne(Long tenantId, Long id, String operator) {
        PlatformConnection c = connectionRepository.findByTenantIdAndIdLocked(tenantId, id)
                .orElse(null);
        if (c == null) {
            return null;
        }
        Health health = classify(c, Instant.now());
        return switch (health) {
            case TOKEN_EXPIRING_SOON, REFRESH_EXPIRING_SOON ->
                    new PatrolDelta(1, 0, raiseOnce(c, health, operator) ? 1 : 0, 0);
            case TOKEN_EXPIRED, REFRESH_EXPIRED -> {
                int raised = raiseOnce(c, health, operator) ? 1 : 0;
                c.setStatus(PlatformConnection.Status.AUTH_EXPIRED);
                c.setUpdatedBy(operator);
                connectionRepository.save(c);
                yield new PatrolDelta(0, 1, raised, 1);
            }
            default -> new PatrolDelta(0, 0, 0, 0);
        };
    }

    private boolean raiseOnce(PlatformConnection c, Health health, String operator) {
        String marker = "[platform-health:" + health.name() + ":" + c.getId() + "]";
        boolean open = exceptionRepository
                .findByTenantIdAndStatusOrderByIdDesc(c.getTenantId(),
                        IntegrationExceptionRecord.Status.OPEN).stream()
                .anyMatch(e -> e.getConnectionId() != null
                        && e.getConnectionId().equals(c.getIntegrationConnectionId())
                        && e.getReason() != null && e.getReason().contains(marker));
        if (open) {
            return false;
        }
        supportService.raise(c.getTenantId(), c.getIntegrationConnectionId(), null, null,
                IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                marker + " 平台连接健康巡检（" + c.getPlatformCode() + "/" + c.getShopCode()
                        + "）: " + health.name() + "，access 到期=" + c.getTokenExpiresAt()
                        + "，refresh 到期=" + c.getRefreshExpiresAt()
                        + "；出清：" + actionOf(health),
                operator);
        return true;
    }

    private static Long secondsTo(Instant at, Instant now) {
        return at == null ? null : Duration.between(now, at).getSeconds();
    }
}
