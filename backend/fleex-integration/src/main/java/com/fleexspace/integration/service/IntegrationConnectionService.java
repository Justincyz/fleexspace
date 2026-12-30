package com.fleexspace.integration.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.common.security.OutboundUrlGuard;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.IntegrationConnectionWarehouse;
import com.fleexspace.integration.repo.IntegrationConnectionRepository;
import com.fleexspace.integration.repo.IntegrationConnectionWarehouseRepository;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 连接注册表（架构设计 §1.4/§2.9）：运营审核开通（定案③，不自助注册）、
 * 凭证签发/轮换、推单鉴权（AppKey + HMAC-SHA256 签名 + 时间戳新鲜度）。
 * 连接身份是独立身份类型，动作审计与人工操作同等留痕并区分来源。
 */
@Service
public class IntegrationConnectionService {

    /** 签名时间戳新鲜度窗口（防重放）。 */
    static final Duration SIGNATURE_WINDOW = Duration.ofMinutes(5);

    public record CreateConnectionCommand(Long customerId, String sourceSystemCode,
                                          IntegrationCanonical.Environment environment,
                                          List<Long> warehouseIds, boolean directRelease,
                                          String callbackUrl, String remark) {
    }

    /** 开通/轮换回执：secret 明文仅此一次出现，落库为密文。 */
    public record CredentialIssued(IntegrationConnection connection, String appKey,
                                   String secret, String callbackSecret) {
    }

    private final IntegrationConnectionRepository connectionRepository;
    private final IntegrationConnectionWarehouseRepository scopeRepository;
    private final CustomerRepository customerRepository;
    private final WarehouseRepository warehouseRepository;
    private final CredentialCipher cipher;
    private final AuditService auditService;
    private final ConnectionRateLimiter rateLimiter;

    public IntegrationConnectionService(IntegrationConnectionRepository connectionRepository,
                                        IntegrationConnectionWarehouseRepository scopeRepository,
                                        CustomerRepository customerRepository,
                                        WarehouseRepository warehouseRepository,
                                        CredentialCipher cipher,
                                        AuditService auditService,
                                        ConnectionRateLimiter rateLimiter) {
        this.connectionRepository = connectionRepository;
        this.scopeRepository = scopeRepository;
        this.customerRepository = customerRepository;
        this.warehouseRepository = warehouseRepository;
        this.cipher = cipher;
        this.auditService = auditService;
        this.rateLimiter = rateLimiter;
    }

    /** 登记连接（待审核）：不发凭证，审核通过才开通。 */
    @Transactional
    public IntegrationConnection create(Long tenantId, CreateConnectionCommand cmd, String operator) {
        if (cmd.customerId() == null || cmd.sourceSystemCode() == null
                || cmd.sourceSystemCode().isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "客户与来源系统编码不能为空");
        }
        customerRepository.findByTenantIdAndId(tenantId, cmd.customerId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "客户不存在: " + cmd.customerId()));
        IntegrationCanonical.Environment env = cmd.environment() == null
                ? IntegrationCanonical.Environment.PRODUCTION : cmd.environment();
        if (connectionRepository.existsByTenantIdAndCustomerIdAndSourceSystemCodeAndEnvironment(
                tenantId, cmd.customerId(), cmd.sourceSystemCode().trim(), env)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE,
                    "该客户在此来源系统下已有连接（同环境）: " + cmd.sourceSystemCode());
        }
        List<Long> warehouseIds = cmd.warehouseIds() == null ? List.of() : cmd.warehouseIds();
        if (warehouseIds.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "连接必须声明仓库范围（至少一个仓库）");
        }
        for (Long warehouseId : warehouseIds) {
            warehouseRepository.findByTenantIdAndId(tenantId, warehouseId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                            "仓库不存在: " + warehouseId));
        }
        IntegrationConnection conn = new IntegrationConnection();
        conn.setTenantId(tenantId);
        conn.setCustomerId(cmd.customerId());
        conn.setSourceSystemCode(cmd.sourceSystemCode().trim());
        conn.setEnvironment(env);
        conn.setDirectRelease(cmd.directRelease());
        // 深挖四十三轮（§149 登记 callbackUrl SSRF）：保存期拒私网字面目标，发送期 DNS 复检
        OutboundUrlGuard.assertConfigurable(cmd.callbackUrl(), "callbackUrl");
        conn.setCallbackUrl(blankToNull(cmd.callbackUrl()));
        conn.setRemark(cmd.remark());
        conn.setCapabilityJson(capabilityJson());
        conn.setCreatedBy(operator);
        conn.setUpdatedBy(operator);
        conn = connectionRepository.save(conn);
        replaceScope(tenantId, conn.getId(), warehouseIds, operator);
        auditService.record(tenantId, "EMPLOYEE", operator, "INTEGRATION_CONNECTION_CREATED",
                "IntegrationConnection", String.valueOf(conn.getId()),
                "customerId=" + cmd.customerId() + " source=" + conn.getSourceSystemCode());
        return conn;
    }

    /**
     * 平台店铺 backing 连接（D0017 B2）：订单池管道身份，authType=OAUTH，
     * 不签发可披露 AppKey/Secret（平台令牌在 int_platform_connection 保险库）；
     * 登记即 PENDING_REVIEW，平台授权完成才转 ACTIVE（activatePlatformBacking）。
     * sourceSystemCode=平台:店铺 使 (客户,来源,环境) 唯一约束容纳多店。
     */
    @Transactional
    public IntegrationConnection createPlatformBacking(Long tenantId, Long customerId,
                                                       String platformCode, String shopCode,
                                                       List<Long> warehouseIds, boolean directRelease,
                                                       String operator) {
        String source = platformCode + ":" + shopCode;
        if (connectionRepository.existsByTenantIdAndCustomerIdAndSourceSystemCodeAndEnvironment(
                tenantId, customerId, source, IntegrationCanonical.Environment.PRODUCTION)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "该店铺已有平台连接: " + source);
        }
        if (warehouseIds == null || warehouseIds.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "平台连接必须声明仓库范围（至少一个仓库）");
        }
        for (Long warehouseId : warehouseIds) {
            warehouseRepository.findByTenantIdAndId(tenantId, warehouseId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "仓库不存在: " + warehouseId));
        }
        IntegrationConnection conn = new IntegrationConnection();
        conn.setTenantId(tenantId);
        conn.setCustomerId(customerId);
        conn.setSourceSystemCode(source);
        conn.setAdapterId(platformCode + "-source");
        conn.setAuthType(IntegrationCanonical.AuthType.OAUTH);
        conn.setDirectRelease(directRelease);
        conn.setCapabilityJson(platformCapabilityJson());
        conn.setCreatedBy(operator);
        conn.setUpdatedBy(operator);
        conn = connectionRepository.save(conn);
        replaceScope(tenantId, conn.getId(), warehouseIds, operator);
        auditService.record(tenantId, "EMPLOYEE", operator, "PLATFORM_CONNECTION_CREATED",
                "IntegrationConnection", String.valueOf(conn.getId()), "source=" + source);
        return conn;
    }

    /**
     * 平台授权完成/解绑时同步 backing 连接状态。
     *
     * <p>深挖五十二轮 / D-141-01：此前转 ACTIVE 只填审核留痕，app_key /
     * secret_cipher 恒空，撞真库 ck_int_connection_shape（ACTIVE/SUSPENDED
     * 须凭证 + 审核成对）整事务失败——custom token 录入与 OAuth 回调两条
     * 授权成功路从未在真库跑通（集成测试 create-drop 无迁移 CHECK 未暴露）。
     * 修复：首次转 ACTIVE 时签发不披露的内部凭证补齐形状（secret 随机生成
     * 后只以密文落库、明文从不回显/审计，推单鉴权无人能签）；重授权不轮换。
     * 解绑转 DISABLED 保留凭证+审核，合约束的第二种停用形态。</p>
     */
    @Transactional
    public IntegrationConnection setPlatformBackingStatus(Long tenantId, Long connectionId,
                                                          IntegrationConnection.Status target, String operator) {
        IntegrationConnection conn = getForUpdate(tenantId, connectionId);
        conn.setStatus(target);
        if (target == IntegrationConnection.Status.ACTIVE) {
            if (conn.getAppKey() == null) {
                conn.setAppKey(CredentialCipher.newAppKey());
                conn.setSecretCipher(cipher.encrypt(CredentialCipher.newSecret()));
            }
            if (conn.getApprovedAt() == null) {
                conn.setApprovedBy(operator);
                conn.setApprovedAt(Instant.now());
            }
        }
        conn.setUpdatedBy(operator);
        return connectionRepository.save(conn);
    }

    /**
     * 平台 backing 连接（authType=OAUTH）生命周期归平台连接（授权/解绑），
     * 不可经 ERP 连接面审核开通/轮换凭证/改状态：审核与轮换会签发可披露
     * 凭证，使 backing 可冒充 ERP 源推单；改状态会与平台授权态脱节。
     */
    private static void assertNotPlatformBacking(IntegrationConnection conn, String action) {
        if (conn.getAuthType() == IntegrationCanonical.AuthType.OAUTH) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "平台店铺 backing 连接不可" + action + "，其状态随平台连接授权/解绑同步: "
                            + conn.getSourceSystemCode());
        }
    }

    private static String platformCapabilityJson() {
        return renderCapability(
                com.fleexspace.integration.canonical.PlatformCanonical.platformChannel());
    }

    /** 能力矩阵渲染（确定性排序，存量刷新比对同源）。 */
    private static String renderCapability(IntegrationCanonical.CapabilityMatrix cap) {
        return "{\"documentTypes\":" + cap.documentTypes().stream().sorted()
                .map(t -> "\"" + t + "\"").toList()
                + ",\"parcelLevelTracking\":" + cap.parcelLevelTracking()
                + ",\"actualWeightDims\":" + cap.actualWeightDims()
                + ",\"structuredExceptions\":" + cap.structuredExceptions()
                + ",\"inventorySyncMode\":\"" + cap.inventorySyncMode() + "\""
                + ",\"feeDataForm\":\"" + cap.feeDataForm() + "\""
                + ",\"callbackSupported\":" + cap.callbackSupported()
                + ",\"idempotencyKeySupported\":" + cap.idempotencyKeySupported()
                + ",\"rateLimitPerMinute\":" + cap.rateLimitPerMinute() + "}";
    }

    /** 连接现行能力声明：平台 backing（OAUTH）走平台矩阵，其余 ERP 矩阵。 */
    private static String currentCapabilityJson(IntegrationConnection conn) {
        return conn.getAuthType() == IntegrationCanonical.AuthType.OAUTH
                ? platformCapabilityJson() : capabilityJson();
    }

    /** 运营审核开通：签发 AppKey/Secret + 回调签名密钥（明文仅回执一次）。 */
    @Transactional
    public CredentialIssued approve(Long tenantId, Long connectionId, String operator) {
        IntegrationConnection conn = getForUpdate(tenantId, connectionId);
        assertNotPlatformBacking(conn, "经 ERP 连接面审核开通");
        if (conn.getStatus() != IntegrationConnection.Status.PENDING_REVIEW) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "只有待审核连接可开通，当前状态: " + conn.getStatus());
        }
        String appKey = CredentialCipher.newAppKey();
        String secret = CredentialCipher.newSecret();
        String callbackSecret = CredentialCipher.newSecret();
        conn.setAppKey(appKey);
        conn.setSecretCipher(cipher.encrypt(secret));
        conn.setCallbackSecretCipher(cipher.encrypt(callbackSecret));
        conn.setStatus(IntegrationConnection.Status.ACTIVE);
        conn.setApprovedBy(operator);
        conn.setApprovedAt(Instant.now());
        conn.setUpdatedBy(operator);
        conn = connectionRepository.save(conn);
        auditService.record(tenantId, "EMPLOYEE", operator, "INTEGRATION_CONNECTION_APPROVED",
                "IntegrationConnection", String.valueOf(conn.getId()),
                "appKey=" + appKey + " source=" + conn.getSourceSystemCode());
        return new CredentialIssued(conn, appKey, secret, callbackSecret);
    }

    /** 轮换 secret：新旧并存过渡不支持时旧 secret 立即失效，须通知对方更新（§2.9）。 */
    @Transactional
    public CredentialIssued rotateSecret(Long tenantId, Long connectionId, String operator) {
        IntegrationConnection conn = getForUpdate(tenantId, connectionId);
        assertNotPlatformBacking(conn, "轮换凭证");
        if (conn.getStatus() == IntegrationConnection.Status.PENDING_REVIEW
                || conn.getStatus() == IntegrationConnection.Status.DISABLED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "当前状态不可轮换凭证: " + conn.getStatus());
        }
        String secret = CredentialCipher.newSecret();
        String callbackSecret = CredentialCipher.newSecret();
        conn.setSecretCipher(cipher.encrypt(secret));
        conn.setCallbackSecretCipher(cipher.encrypt(callbackSecret));
        conn.setUpdatedBy(operator);
        conn = connectionRepository.save(conn);
        auditService.record(tenantId, "EMPLOYEE", operator, "INTEGRATION_CONNECTION_SECRET_ROTATED",
                "IntegrationConnection", String.valueOf(conn.getId()), "appKey=" + conn.getAppKey());
        return new CredentialIssued(conn, conn.getAppKey(), secret, callbackSecret);
    }

    @Transactional
    public IntegrationConnection changeStatus(Long tenantId, Long connectionId,
                                              IntegrationConnection.Status target, String operator) {
        IntegrationConnection conn = getForUpdate(tenantId, connectionId);
        assertNotPlatformBacking(conn, "经 ERP 连接面改状态");
        boolean allowed = switch (conn.getStatus()) {
            case PENDING_REVIEW -> target == IntegrationConnection.Status.DISABLED;
            case ACTIVE -> target == IntegrationConnection.Status.SUSPENDED
                    || target == IntegrationConnection.Status.DISABLED;
            case SUSPENDED -> target == IntegrationConnection.Status.ACTIVE
                    || target == IntegrationConnection.Status.DISABLED;
            case DISABLED -> false;
        };
        if (!allowed) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "连接状态不可由 " + conn.getStatus() + " 转为 " + target);
        }
        conn.setStatus(target);
        conn.setUpdatedBy(operator);
        conn = connectionRepository.save(conn);
        auditService.record(tenantId, "EMPLOYEE", operator, "INTEGRATION_CONNECTION_STATUS",
                "IntegrationConnection", String.valueOf(conn.getId()), "status=" + target);
        return conn;
    }

    /** 运营调整：直通规则/回调地址/仓库范围。 */
    @Transactional
    public IntegrationConnection updateSettings(Long tenantId, Long connectionId, Boolean directRelease,
                                                String callbackUrl, List<Long> warehouseIds,
                                                String operator) {
        IntegrationConnection conn = getForUpdate(tenantId, connectionId);
        if (directRelease != null) {
            conn.setDirectRelease(directRelease);
        }
        if (callbackUrl != null) {
            OutboundUrlGuard.assertConfigurable(callbackUrl, "callbackUrl");
            conn.setCallbackUrl(blankToNull(callbackUrl));
        }
        if (warehouseIds != null) {
            if (warehouseIds.isEmpty()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "仓库范围不能为空");
            }
            for (Long warehouseId : warehouseIds) {
                warehouseRepository.findByTenantIdAndId(tenantId, warehouseId)
                        .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                                "仓库不存在: " + warehouseId));
            }
            replaceScope(tenantId, connectionId, warehouseIds, operator);
        }
        conn.setUpdatedBy(operator);
        conn = connectionRepository.save(conn);
        auditService.record(tenantId, "EMPLOYEE", operator,
                "INTEGRATION_CONNECTION_SETTINGS_UPDATED", "IntegrationConnection",
                String.valueOf(conn.getId()), "directRelease=" + conn.isDirectRelease()
                        + ",callbackUrlConfigured=" + (conn.getCallbackUrl() != null)
                        + ",warehouseIds=" + warehouseScope(tenantId, connectionId));
        return conn;
    }

    /**
     * 推单鉴权：AppKey 定位连接 → 状态须 ACTIVE → 时间戳新鲜度 → HMAC 验签。
     * 验签失败不进业务队列（§2.9 边缘验签），只回结构化错误。
     */
    @Transactional(readOnly = true)
    public IntegrationConnection authenticate(String appKey, String timestamp, String signature,
                                              String body) {
        if (appKey == null || appKey.isBlank() || timestamp == null || signature == null) {
            throw new BizException(ErrorCode.AUTH_FAILED,
                    "缺少鉴权头（X-App-Key / X-Timestamp / X-Signature）");
        }
        IntegrationConnection conn = connectionRepository.findByAppKey(appKey.trim())
                .orElseThrow(() -> new BizException(ErrorCode.AUTH_FAILED, "AppKey 无效"));
        if (conn.getStatus() != IntegrationConnection.Status.ACTIVE) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "连接未开通或已暂停/停用，当前状态: " + conn.getStatus());
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp.trim());
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.AUTH_FAILED, "X-Timestamp 须为 epoch 秒");
        }
        long now = Instant.now().getEpochSecond();
        if (Math.abs(now - ts) > SIGNATURE_WINDOW.toSeconds()) {
            throw new BizException(ErrorCode.AUTH_FAILED, "签名时间戳超出新鲜度窗口（±5 分钟）");
        }
        String secret = cipher.decrypt(conn.getSecretCipher());
        String expected = CredentialCipher.sign(secret, timestamp.trim(), body == null ? "" : body);
        if (!CredentialCipher.constantTimeEquals(expected, signature.trim().toLowerCase())) {
            throw new BizException(ErrorCode.AUTH_FAILED, "签名校验失败");
        }
        // 入站背压（盘点 A1，架构设计 §2.10）：验签通过后按连接令牌桶限流，
        // 超限回 429 + 重试指引，不静默丢单；未鉴权流量不耗连接配额。
        ConnectionRateLimiter.Decision decision =
                rateLimiter.tryAcquire(conn.getId(), conn.getCapabilityJson());
        if (!decision.allowed()) {
            throw new BizException(ErrorCode.RATE_LIMITED,
                    "连接请求超过限流上限 " + decision.limitPerMinute()
                            + " 次/分钟，请在 " + decision.retryAfterSeconds() + " 秒后重试");
        }
        return conn;
    }

    @Transactional(readOnly = true)
    public IntegrationConnection get(Long tenantId, Long connectionId) {
        return connectionRepository.findByTenantIdAndId(tenantId, connectionId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "对接连接不存在: " + connectionId));
    }

    /**
     * 连接列表（§85/§86 登记清扫）：存量 capabilityJson 与现行能力矩阵
     * 不一致时同事务刷新落库 + 审计留痕——能力扩容（预报推单/费用回传）
     * 后旧声明不再长期挂账；行为面本就不依赖声明值，刷新只正声明。
     */
    @Transactional
    public List<IntegrationConnection> list(Long tenantId) {
        List<IntegrationConnection> conns =
                connectionRepository.findByTenantIdOrderByIdDesc(tenantId);
        for (IntegrationConnection conn : conns) {
            if (currentCapabilityJson(conn).equals(conn.getCapabilityJson())) {
                continue;
            }
            // 深挖二十九轮：能力刷新此前拿列表快照全实体 save，可覆盖期间的
            // 状态/凭证/设置变更；改锁行重读后按现行 authType 复算再刷新，
            // 与变更面同锁串行化。锁后已一致则不写不审计（只认真刷新）。
            IntegrationConnection fresh;
            try {
                fresh = getForUpdate(tenantId, conn.getId());
            } catch (BizException e) {
                continue;
            }
            String current = currentCapabilityJson(fresh);
            if (!current.equals(fresh.getCapabilityJson())) {
                fresh.setCapabilityJson(current);
                fresh.setUpdatedBy("system");
                connectionRepository.save(fresh);
                auditService.record(tenantId, "SYSTEM", "system",
                        "INTEGRATION_CAPABILITY_REFRESHED", "IntegrationConnection",
                        String.valueOf(fresh.getId()),
                        "source=" + fresh.getSourceSystemCode());
            }
        }
        return conns;
    }

    /** 深挖二十九轮：变更面统一行锁入口（Locked 命名纳入行锁刷新切面）。 */
    private IntegrationConnection getForUpdate(Long tenantId, Long connectionId) {
        return connectionRepository.findByTenantIdAndIdLocked(tenantId, connectionId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "对接连接不存在: " + connectionId));
    }

    /**
     * 深挖二十九轮：调用方事务内锁连接行（规则到期复检仓库范围与
     * updateSettings 收窄范围同锁串行化）。无事务注解——参与调用方事务，
     * 连接缺失以空返回由调用方落点，不毒化调用方事务。
     */
    public java.util.Optional<IntegrationConnection> findLocked(Long tenantId,
                                                                Long connectionId) {
        return connectionRepository.findByTenantIdAndIdLocked(tenantId, connectionId);
    }

    @Transactional(readOnly = true)
    public List<Long> warehouseScope(Long tenantId, Long connectionId) {
        return scopeRepository.findByTenantIdAndConnectionId(tenantId, connectionId).stream()
                .map(IntegrationConnectionWarehouse::getWarehouseId).toList();
    }

    @Transactional(readOnly = true)
    public boolean warehouseInScope(Long tenantId, Long connectionId, Long warehouseId) {
        return scopeRepository.existsByTenantIdAndConnectionIdAndWarehouseId(
                tenantId, connectionId, warehouseId);
    }

    /** 回调签名密钥明文（仅管道层发送回调时内部取用，不出 API）。 */
    public String callbackSecret(IntegrationConnection conn) {
        return conn.getCallbackSecretCipher() == null ? null
                : cipher.decrypt(conn.getCallbackSecretCipher());
    }

    private void replaceScope(Long tenantId, Long connectionId, List<Long> warehouseIds,
                              String operator) {
        scopeRepository.deleteByTenantIdAndConnectionId(tenantId, connectionId);
        scopeRepository.flush();
        for (Long warehouseId : warehouseIds.stream().distinct().toList()) {
            IntegrationConnectionWarehouse row = new IntegrationConnectionWarehouse();
            row.setTenantId(tenantId);
            row.setConnectionId(connectionId);
            row.setWarehouseId(warehouseId);
            row.setCreatedBy(operator);
            row.setUpdatedBy(operator);
            scopeRepository.save(row);
        }
    }

    private static String capabilityJson() {
        return renderCapability(IntegrationCanonical.CapabilityMatrix.erpPushInbound());
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }
}
