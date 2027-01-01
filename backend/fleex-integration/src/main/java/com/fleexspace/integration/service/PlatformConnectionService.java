package com.fleexspace.integration.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.integration.canonical.PlatformCanonical;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.IntegrationPairing;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.domain.PlatformLocationMapping;
import com.fleexspace.integration.domain.PlatformSkuMapping;
import com.fleexspace.integration.repo.PlatformConnectionRepository;
import com.fleexspace.integration.repo.PlatformLocationMappingRepository;
import com.fleexspace.integration.repo.PlatformSkuMappingRepository;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.domain.Store;
import com.fleexspace.platform.repo.StoreRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 平台连接与授权生命周期（D0017 B2 / 规格 §11.1.2.3）：
 * 登记（建 backing 订单池连接）→ 发起授权（state 哈希落库）→
 * 回调换令牌（密文落库、backing 转 ACTIVE、店铺授权状态同步）→
 * 刷新（轮换整对原子替换，失败置 AUTH_EXPIRED + 异常落点）→
 * 解绑（清令牌、停新同步，已生成单据不受影响）。
 */
@Service
public class PlatformConnectionService {

    static final Duration STATE_TTL = Duration.ofMinutes(15);
    /** access token 提前刷新窗口。 */
    static final Duration REFRESH_AHEAD = Duration.ofMinutes(5);

    public record CreateCommand(Long customerId, String platformCode, String shopCode,
                                String shopName, Long storeId, List<Long> warehouseIds,
                                boolean directRelease, String defaultChannelCode, String remark) {
    }

    private final PlatformConnectionRepository connectionRepository;
    private final PlatformSkuMappingRepository skuMappingRepository;
    private final PlatformLocationMappingRepository locationMappingRepository;
    private final IntegrationConnectionService backingService;
    private final IntegrationSupportService supportService;
    private final PlatformAdapterRegistry registry;
    private final CredentialCipher cipher;
    private final CustomerRepository customerRepository;
    private final WarehouseRepository warehouseRepository;
    private final ProductRepository productRepository;
    private final StoreRepository storeRepository;
    private final AuditService auditService;

    public PlatformConnectionService(PlatformConnectionRepository connectionRepository,
                                     PlatformSkuMappingRepository skuMappingRepository,
                                     PlatformLocationMappingRepository locationMappingRepository,
                                     IntegrationConnectionService backingService,
                                     IntegrationSupportService supportService,
                                     PlatformAdapterRegistry registry,
                                     CredentialCipher cipher,
                                     CustomerRepository customerRepository,
                                     WarehouseRepository warehouseRepository,
                                     ProductRepository productRepository,
                                     StoreRepository storeRepository,
                                     AuditService auditService) {
        this.connectionRepository = connectionRepository;
        this.skuMappingRepository = skuMappingRepository;
        this.locationMappingRepository = locationMappingRepository;
        this.backingService = backingService;
        this.supportService = supportService;
        this.registry = registry;
        this.cipher = cipher;
        this.customerRepository = customerRepository;
        this.warehouseRepository = warehouseRepository;
        this.productRepository = productRepository;
        this.storeRepository = storeRepository;
        this.auditService = auditService;
    }

    @Transactional
    public PlatformConnection create(Long tenantId, CreateCommand cmd, String operator) {
        if (cmd.customerId() == null || blank(cmd.platformCode()) || blank(cmd.shopCode())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "客户、平台编码与店铺标识不能为空");
        }
        registry.require(cmd.platformCode().trim());
        customerRepository.findByTenantIdAndId(tenantId, cmd.customerId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "客户不存在: " + cmd.customerId()));
        String platform = cmd.platformCode().trim();
        String shop = cmd.shopCode().trim().toLowerCase();
        if (connectionRepository.existsByTenantIdAndCustomerIdAndPlatformCodeAndShopCode(
                tenantId, cmd.customerId(), platform, shop)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "该客户在此平台下已有此店铺连接: " + shop);
        }
        // 深挖二十七轮：webhook/OAuth 按（平台,店铺）全局路由，唯一约束却含客户维度，
        // 两客户同店登记后订单进错客户池/定位多行崩溃；创建期全局查重明示拒绝。
        if (connectionRepository.existsByTenantIdAndPlatformCodeAndShopCode(tenantId, platform, shop)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE,
                    "该平台店铺已被其他客户登记，店铺全局唯一不可跨客户重复登记: " + shop);
        }
        IntegrationConnection backing = backingService.createPlatformBacking(tenantId, cmd.customerId(),
                platform, shop, cmd.warehouseIds(), cmd.directRelease(), operator);
        PlatformConnection conn = new PlatformConnection();
        conn.setTenantId(tenantId);
        conn.setCustomerId(cmd.customerId());
        conn.setPlatformCode(platform);
        conn.setShopCode(shop);
        conn.setShopName(cmd.shopName());
        conn.setStoreId(cmd.storeId());
        conn.setIntegrationConnectionId(backing.getId());
        conn.setDefaultChannelCode(blankToNull(cmd.defaultChannelCode()));
        conn.setRemark(cmd.remark());
        conn.setCreatedBy(operator);
        conn.setUpdatedBy(operator);
        try {
            // 深挖三十一轮：跨客户同店 DB 全局唯一兜底，并发双登记
            // 后到者撞约束回 DUPLICATE_CODE 业务原文而非 500
            conn = connectionRepository.saveAndFlush(conn);
        } catch (org.springframework.dao.DataIntegrityViolationException dup) {
            throw new BizException(ErrorCode.DUPLICATE_CODE,
                    "该平台店铺已被登记，店铺全局唯一不可重复登记: " + shop);
        }
        auditService.record(tenantId, "EMPLOYEE", operator, "PLATFORM_CONNECTION_REGISTERED",
                "PlatformConnection", String.valueOf(conn.getId()),
                "platform=" + platform + " shop=" + shop);
        return conn;
    }

    /** 发起授权：生成 state（哈希落库、15 分钟有效），回跳转 URL。 */
    @Transactional
    public PlatformCanonical.AuthorizationStart beginAuthorization(Long tenantId, Long id,
                                                                   String operator) {
        PlatformConnection conn = getForUpdate(tenantId, id);
        if (conn.getStatus() == PlatformConnection.Status.DISABLED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "已解绑连接不可再授权，须重新登记");
        }
        if (conn.getAuthMethod() == PlatformConnection.AuthMethod.CUSTOM_TOKEN
                && conn.getStatus() == PlatformConnection.Status.AUTHORIZED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "该连接已以 custom app token 接入并授权；换 token 直接重新录入，"
                            + "改走 OAuth 须先解绑重新登记");
        }
        // 深挖二十轮：授权发起此前零审计——已授权连接重发起会打回 AUTHORIZING
        // （期间令牌全拒），属可用性变更须留痕；detail 不记 state 原文
        PlatformConnection.Status prevStatus = conn.getStatus();
        String state = CredentialCipher.newSecret();
        conn.setOauthStateHash(CredentialCipher.fingerprint(state));
        conn.setOauthStateExpiresAt(Instant.now().plus(STATE_TTL));
        conn.setStatus(PlatformConnection.Status.AUTHORIZING);
        conn.setUpdatedBy(operator);
        connectionRepository.save(conn);
        auditService.record(tenantId, "EMPLOYEE", operator, "PLATFORM_AUTHORIZATION_STARTED",
                "PlatformConnection", String.valueOf(conn.getId()),
                "platform=" + conn.getPlatformCode() + " shop=" + conn.getShopCode()
                        + " prevStatus=" + prevStatus
                        + " stateExpiresAt=" + conn.getOauthStateExpiresAt());
        String url = registry.require(conn.getPlatformCode())
                .buildAuthorizeUrl(shopRef(conn), state);
        return new PlatformCanonical.AuthorizationStart(url, state, conn.getOauthStateExpiresAt());
    }

    /** 授权回调：验 state → 换令牌 → 密文落库 → backing ACTIVE。 */
    @Transactional
    public PlatformConnection completeAuthorization(String platformCode, String shopCode,
                                                    String code, String state) {
        // 深挖二十三轮：行锁串行化回调，同 code/state 并发双放只成一（state 校验后即清）
        PlatformConnection conn = connectionRepository
                .findByPlatformCodeAndShopCodeLocked(platformCode, shopCode.toLowerCase())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "平台连接不存在: " + platformCode + "/" + shopCode));
        if (conn.getOauthStateHash() == null || state == null
                || !CredentialCipher.constantTimeEquals(conn.getOauthStateHash(),
                        CredentialCipher.fingerprint(state))
                || conn.getOauthStateExpiresAt() == null
                || conn.getOauthStateExpiresAt().isBefore(Instant.now())) {
            throw new BizException(ErrorCode.AUTH_FAILED, "OAuth state 校验失败或已过期，请重新发起授权");
        }
        PlatformCanonical.OAuthTokens tokens = registry.require(platformCode)
                .exchangeCode(shopRef(conn), code);
        applyTokens(conn, tokens);
        conn.setAuthMethod(PlatformConnection.AuthMethod.OAUTH);
        conn.setWebhookSecretCipher(null);
        conn.setOauthStateHash(null);
        conn.setOauthStateExpiresAt(null);
        conn.setStatus(PlatformConnection.Status.AUTHORIZED);
        conn.setAuthorizedAt(Instant.now());
        if (conn.getOrderWatermark() == null) {
            // 首次同步窗口（规格 §11.1.4.1：授权当天同步 5 天内，系统参数口径先行常量）
            conn.setOrderWatermark(Instant.now().minus(Duration.ofDays(5)));
        }
        conn.setUpdatedBy("platform-oauth");
        conn = connectionRepository.save(conn);
        backingService.setPlatformBackingStatus(conn.getTenantId(),
                conn.getIntegrationConnectionId(), IntegrationConnection.Status.ACTIVE,
                "platform-oauth");
        syncStoreAuth(conn, Store.AuthStatus.AUTHORIZED);
        auditService.record(conn.getTenantId(), "INTEGRATION", "platform:" + platformCode,
                "PLATFORM_AUTHORIZED", "PlatformConnection", String.valueOf(conn.getId()),
                "shop=" + conn.getShopCode());
        return conn;
    }

    /**
     * custom app token 录入接入（Justin 2026-12-15 定案：不是 public
     * app，只取客户 Shopify 发货信息）：客户在自己店铺建 custom app
     * 交付 Admin API access token（+ webhook app secret），运营录入。
     * 先以 token 回读店铺档案校验连通与店铺一致，校验失败明示拒绝、
     * token 不落库、异常绑 backing 连接落点；校验通过即 AUTHORIZED
     * （token/secret AES-GCM 密文落库、永不回显，无 refresh 不过期）。
     * 与 OAuth 并存：连接级二选一，已授权连接重新录入即换 token。
     */
    @Transactional
    public PlatformConnection connectCustomToken(Long tenantId, Long id, String accessToken,
                                                 String webhookSecret, String operator) {
        PlatformConnection conn = getForUpdate(tenantId, id);
        if (conn.getStatus() == PlatformConnection.Status.DISABLED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "已解绑连接不可录入 token，须重新登记");
        }
        if (blank(accessToken)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "custom app access token 不能为空");
        }
        var adapter = registry.require(conn.getPlatformCode());
        if (!adapter.supportsCustomToken()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    conn.getPlatformCode() + " 不支持 custom app token 接入，请走 OAuth 授权");
        }
        PlatformCanonical.ShopProfile profile;
        try {
            profile = adapter.verifyCustomToken(shopRef(conn), accessToken.trim());
        } catch (RuntimeException e) {
            // 校验失败：token 不落库、状态不动，异常走独立事务落点（同 D-64-01 口径）
            supportService.raiseIndependent(tenantId, conn.getIntegrationConnectionId(), null, null,
                    IntegrationExceptionRecord.Type.VALIDATION_FAILED,
                    "平台 custom app token 校验失败（" + conn.getPlatformCode() + "/"
                            + conn.getShopCode() + "）: " + e.getMessage()
                            + "；出清：核对客户 custom app token 与店铺后重新录入",
                    operator);
            throw new BizException(ErrorCode.AUTH_FAILED,
                    "custom app token 校验失败，未接入: " + e.getMessage());
        }
        conn.setAuthMethod(PlatformConnection.AuthMethod.CUSTOM_TOKEN);
        conn.setAccessTokenCipher(cipher.encrypt(accessToken.trim()));
        conn.setRefreshTokenCipher(null);
        conn.setTokenExpiresAt(null);
        conn.setRefreshExpiresAt(null);
        conn.setWebhookSecretCipher(blank(webhookSecret) ? null
                : cipher.encrypt(webhookSecret.trim()));
        conn.setOauthStateHash(null);
        conn.setOauthStateExpiresAt(null);
        if (profile.scopes() != null) {
            conn.setScopes(profile.scopes());
        }
        if (blank(conn.getShopName()) && profile.shopName() != null) {
            conn.setShopName(profile.shopName());
        }
        conn.setStatus(PlatformConnection.Status.AUTHORIZED);
        conn.setAuthorizedAt(Instant.now());
        if (conn.getOrderWatermark() == null) {
            conn.setOrderWatermark(Instant.now().minus(Duration.ofDays(5)));
        }
        conn.setUpdatedBy(operator);
        conn = connectionRepository.save(conn);
        backingService.setPlatformBackingStatus(tenantId, conn.getIntegrationConnectionId(),
                IntegrationConnection.Status.ACTIVE, operator);
        syncStoreAuth(conn, Store.AuthStatus.AUTHORIZED);
        auditService.record(tenantId, "EMPLOYEE", operator, "PLATFORM_CUSTOM_TOKEN_CONNECTED",
                "PlatformConnection", String.valueOf(conn.getId()),
                "platform=" + conn.getPlatformCode() + " shop=" + conn.getShopCode()
                        + " scopes=" + conn.getScopes());
        return conn;
    }

    /** 连接级 webhook secret 明文（仅验签内部使用，永不回显）；未配置回 null。 */
    @Transactional(readOnly = true)
    public String webhookSecret(PlatformConnection conn) {
        return conn.getWebhookSecretCipher() == null ? null
                : cipher.decrypt(conn.getWebhookSecretCipher());
    }

    /**
     * 取可用 access token：临期自动刷新（轮换整对原子替换）；
     * 刷新失败置 AUTH_EXPIRED + 异常落点并抛错，不拿旧令牌硬闯。
     * custom app token 无 refresh 不过期，直接解密使用。
     */
    // noRollbackFor（D-68-01）：未授权/刷新失败抛 BizException 时不得毒化调用方
    // 事务（rollbackOnly 会连调用方已写的重试消息/异常落点一并回滚成孤儿）；
    // AUTH_EXPIRED 标记本身也须随抛错持久化。深挖二十五轮 REQUIRES_NEW：
    // 自动确认改事务外调用后，afterCommit 同步尚绑定时 REQUIRED 会误 join
    // 无事务同步致锁查询失败；独立事务亦使连接行锁只持有取令牌/刷新段，
    // 不再跨平台调用持有（令牌轮换独立提交本就是正确语义）。
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW,
            noRollbackFor = BizException.class)
    public String accessToken(PlatformConnection conn) {
        // 深挖二十三轮：锁行重读状态——并发刷新赢家已换令牌时输家直接用新令牌，
        // 不再拿旧 refresh token 二次刷新（轮换型平台作废旧令牌后输家会把
        // 赢家新令牌状态覆盖成 AUTH_EXPIRED）；解绑后并发取令牌亦在此拦截。
        conn = getForUpdate(conn.getTenantId(), conn.getId());
        if (conn.getStatus() != PlatformConnection.Status.AUTHORIZED) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "平台连接未授权或已暂停，当前状态: " + conn.getStatus());
        }
        boolean expiring = conn.getAuthMethod() != PlatformConnection.AuthMethod.CUSTOM_TOKEN
                && conn.getTokenExpiresAt() != null
                && conn.getTokenExpiresAt().isBefore(Instant.now().plus(REFRESH_AHEAD));
        if (!expiring) {
            return cipher.decrypt(conn.getAccessTokenCipher());
        }
        return refresh(conn, "platform-refresh").accessToken();
    }

    @Transactional(noRollbackFor = BizException.class)
    public PlatformCanonical.OAuthTokens refresh(PlatformConnection conn, String operator) {
        String snapshotRefreshCipher = conn.getRefreshTokenCipher();
        conn = getForUpdate(conn.getTenantId(), conn.getId());
        if (conn.getStatus() != PlatformConnection.Status.AUTHORIZED) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "平台连接未授权或已暂停，当前状态: " + conn.getStatus());
        }
        if (snapshotRefreshCipher != null
                && !snapshotRefreshCipher.equals(conn.getRefreshTokenCipher())
                && conn.getTokenExpiresAt() != null
                && !conn.getTokenExpiresAt().isBefore(Instant.now().plus(REFRESH_AHEAD))) {
            // 并发刷新赢家已轮换：回现行令牌，不二次刷新
            return new PlatformCanonical.OAuthTokens(cipher.decrypt(conn.getAccessTokenCipher()),
                    null, conn.getTokenExpiresAt(), conn.getRefreshExpiresAt(), conn.getScopes());
        }
        if (conn.getRefreshTokenCipher() == null) {
            markAuthExpired(conn, "NO_REFRESH_TOKEN", "无 refresh token，须重新授权", operator);
            throw new BizException(ErrorCode.AUTH_FAILED, "平台令牌已过期且无 refresh token，请重新授权");
        }
        PlatformCanonical.OAuthTokens tokens;
        try {
            tokens = registry.require(conn.getPlatformCode())
                    .refreshTokens(shopRef(conn), cipher.decrypt(conn.getRefreshTokenCipher()));
        } catch (RuntimeException e) {
            markAuthExpired(conn, "REFRESH_FAILED", "令牌刷新失败: " + e.getMessage(), operator);
            throw new BizException(ErrorCode.AUTH_FAILED, "平台令牌刷新失败，已置授权异常: " + e.getMessage());
        }
        applyTokens(conn, tokens);
        conn.setStatus(PlatformConnection.Status.AUTHORIZED);
        conn.setUpdatedBy(operator);
        connectionRepository.save(conn);
        // 深挖二十轮：令牌刷新轮换此前零审计；detail 只记到期时刻，不记任何令牌
        auditService.record(conn.getTenantId(), "INTEGRATION", operator,
                "PLATFORM_TOKEN_REFRESHED", "PlatformConnection", String.valueOf(conn.getId()),
                "platform=" + conn.getPlatformCode() + " shop=" + conn.getShopCode()
                        + " tokenExpiresAt=" + conn.getTokenExpiresAt());
        return tokens;
    }

    /** 解绑/卸载：清令牌、backing 停用；存量池单/出库单不受影响。 */
    @Transactional
    public PlatformConnection disconnect(Long tenantId, Long id, String operator, String reason) {
        PlatformConnection conn = getForUpdate(tenantId, id);
        conn.setAccessTokenCipher(null);
        conn.setRefreshTokenCipher(null);
        conn.setWebhookSecretCipher(null);
        conn.setTokenExpiresAt(null);
        conn.setRefreshExpiresAt(null);
        conn.setOauthStateHash(null);
        conn.setOauthStateExpiresAt(null);
        conn.setStatus(PlatformConnection.Status.DISABLED);
        conn.setUpdatedBy(operator);
        conn = connectionRepository.save(conn);
        backingService.setPlatformBackingStatus(tenantId, conn.getIntegrationConnectionId(),
                IntegrationConnection.Status.DISABLED, operator);
        syncStoreAuth(conn, Store.AuthStatus.UNAUTHORIZED);
        // 深挖二十轮：解绑 reason 此前原文落审计（自由文本可能含 PII）——只记是否填写
        auditService.record(tenantId, "EMPLOYEE", operator, "PLATFORM_DISCONNECTED",
                "PlatformConnection", String.valueOf(conn.getId()),
                "platform=" + conn.getPlatformCode() + " shop=" + conn.getShopCode()
                        + " reasonConfigured=" + (reason != null && !reason.isBlank()));
        return conn;
    }

    @Transactional
    public PlatformConnection changeSyncSettings(Long tenantId, Long id, Boolean inventorySyncEnabled,
                                                 PlatformConnection.InventoryMode mode,
                                                 Integer ratioPercent, Integer fixedQty,
                                                 Integer thresholdQty,
                                                 PlatformConnection.ThresholdAction thresholdAction,
                                                 String defaultChannelCode, String operator) {
        PlatformConnection conn = getForUpdate(tenantId, id);
        if (inventorySyncEnabled != null) conn.setInventorySyncEnabled(inventorySyncEnabled);
        if (mode != null) conn.setInventoryMode(mode);
        if (ratioPercent != null) {
            if (ratioPercent < 0 || ratioPercent > 1000) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "同步比例须在 0–1000% 之间");
            }
            conn.setSyncRatioPercent(ratioPercent);
        }
        if (fixedQty != null) conn.setFixedQty(Math.max(0, fixedQty));
        if (thresholdQty != null) conn.setThresholdQty(Math.max(0, thresholdQty));
        if (thresholdAction != null) conn.setThresholdAction(thresholdAction);
        if (defaultChannelCode != null) conn.setDefaultChannelCode(blankToNull(defaultChannelCode));
        conn.setUpdatedBy(operator);
        conn = connectionRepository.save(conn);
        auditService.record(tenantId, "EMPLOYEE", operator,
                "PLATFORM_CONNECTION_SYNC_SETTINGS_UPDATED", "PlatformConnection",
                String.valueOf(conn.getId()), "inventorySyncEnabled=" + conn.isInventorySyncEnabled()
                        + ",inventoryMode=" + conn.getInventoryMode()
                        + ",syncRatioPercent=" + conn.getSyncRatioPercent()
                        + ",fixedQty=" + conn.getFixedQty()
                        + ",thresholdQty=" + conn.getThresholdQty()
                        + ",thresholdAction=" + conn.getThresholdAction()
                        + ",defaultChannelCode=" + conn.getDefaultChannelCode());
        return conn;
    }

    // ------------------------------------------------------------ 映射维护

    @Transactional
    public PlatformSkuMapping upsertSkuMapping(Long tenantId, Long connectionId, String platformSku,
                                               String platformProductId, String platformVariantId,
                                               String platformInventoryItemId, Long productId,
                                               String operator) {
        // 深挖二十九轮：先锁平台连接行再查插映射——并发同 SKU upsert 此前
        // 双查空双插撞唯一约束 500，现串行化后到者命中存量行更新。
        PlatformConnection conn = getForUpdate(tenantId, connectionId);
        if (blank(platformSku)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "平台 SKU 不能为空");
        }
        Product product = null;
        if (productId != null) {
            product = productRepository.findByTenantIdAndId(tenantId, productId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "产品不存在: " + productId));
            if (!product.getCustomerId().equals(conn.getCustomerId())) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "产品不属于该店铺客户");
            }
        }
        PlatformSkuMapping mapping = skuMappingRepository
                .findByTenantIdAndPlatformConnectionIdAndPlatformSku(tenantId, connectionId,
                        platformSku.trim())
                .orElseGet(PlatformSkuMapping::new);
        mapping.setTenantId(tenantId);
        mapping.setPlatformConnectionId(connectionId);
        mapping.setPlatformSku(platformSku.trim());
        mapping.setPlatformProductId(blankToNull(platformProductId));
        mapping.setPlatformVariantId(blankToNull(platformVariantId));
        mapping.setPlatformInventoryItemId(blankToNull(platformInventoryItemId));
        mapping.setProductId(product == null ? null : product.getId());
        mapping.setSystemSku(product == null ? null : product.getSku());
        mapping.setStatus(product == null ? PlatformSkuMapping.Status.PENDING_REVIEW
                : PlatformSkuMapping.Status.ACTIVE);
        mapping.setCreatedBy(mapping.getCreatedBy() == null ? operator : mapping.getCreatedBy());
        mapping.setUpdatedBy(operator);
        mapping = skuMappingRepository.save(mapping);
        auditService.record(tenantId, "EMPLOYEE", operator,
                "PLATFORM_SKU_MAPPING_UPDATED", "PlatformConnection",
                String.valueOf(connectionId), "platformSku=" + mapping.getPlatformSku()
                        + ",productId=" + mapping.getProductId()
                        + ",status=" + mapping.getStatus());
        if (product != null) {
            // 订单池 SKU 解析同源：配对中心同步 upsert
            supportService.upsertPairing(tenantId, conn.getIntegrationConnectionId(),
                    IntegrationPairing.PairingType.SKU, platformSku.trim(),
                    product.getId(), product.getSku(), operator);
        }
        return mapping;
    }

    @Transactional
    public PlatformLocationMapping upsertLocationMapping(Long tenantId, Long connectionId,
                                                         String platformLocationId,
                                                         String platformLocationCode,
                                                         Long warehouseId, String operator) {
        // 深挖二十九轮：同 SKU 映射，先锁平台连接行再查插位置映射。
        PlatformConnection conn = getForUpdate(tenantId, connectionId);
        if (blank(platformLocationId) || warehouseId == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "平台位置标识与系统仓不能为空");
        }
        var warehouse = warehouseRepository.findByTenantIdAndId(tenantId, warehouseId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "仓库不存在: " + warehouseId));
        PlatformLocationMapping mapping = locationMappingRepository
                .findByTenantIdAndPlatformConnectionIdAndPlatformLocationId(tenantId, connectionId,
                        platformLocationId.trim())
                .orElseGet(PlatformLocationMapping::new);
        mapping.setTenantId(tenantId);
        mapping.setPlatformConnectionId(connectionId);
        mapping.setPlatformLocationId(platformLocationId.trim());
        mapping.setPlatformLocationCode(blankToNull(platformLocationCode));
        mapping.setWarehouseId(warehouseId);
        mapping.setStatus(PlatformLocationMapping.Status.ACTIVE);
        mapping.setCreatedBy(mapping.getCreatedBy() == null ? operator : mapping.getCreatedBy());
        mapping.setUpdatedBy(operator);
        mapping = locationMappingRepository.save(mapping);
        auditService.record(tenantId, "EMPLOYEE", operator,
                "PLATFORM_LOCATION_MAPPING_UPDATED", "PlatformConnection",
                String.valueOf(connectionId), "platformLocationId="
                        + mapping.getPlatformLocationId() + ",warehouseId=" + warehouseId);
        supportService.upsertPairing(tenantId, conn.getIntegrationConnectionId(),
                IntegrationPairing.PairingType.WAREHOUSE, platformLocationId.trim(),
                warehouseId, warehouse.getCode(), operator);
        return mapping;
    }

    @Transactional(readOnly = true)
    public PlatformConnection get(Long tenantId, Long id) {
        return connectionRepository.findByTenantIdAndId(tenantId, id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "平台连接不存在: " + id));
    }

    @Transactional(readOnly = true)
    public List<PlatformConnection> list(Long tenantId) {
        return connectionRepository.findByTenantIdOrderByIdDesc(tenantId);
    }

    @Transactional(readOnly = true)
    public List<PlatformSkuMapping> skuMappings(Long tenantId, Long connectionId) {
        get(tenantId, connectionId); // 不存在连接明示 404，不静默回空清单（矩阵四批 B 组实测）
        return skuMappingRepository.findByTenantIdAndPlatformConnectionId(tenantId, connectionId);
    }

    @Transactional(readOnly = true)
    public List<PlatformLocationMapping> locationMappings(Long tenantId, Long connectionId) {
        get(tenantId, connectionId); // 不存在连接明示 404，不静默回空清单（矩阵四批 B 组实测）
        return locationMappingRepository.findByTenantIdAndPlatformConnectionId(tenantId, connectionId);
    }

    /** 深挖二十三轮：变更面统一行锁入口（Locked 命名纳入行锁刷新切面）。 */
    private PlatformConnection getForUpdate(Long tenantId, Long id) {
        return connectionRepository.findByTenantIdAndIdLocked(tenantId, id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "平台连接不存在: " + id));
    }

    public static PlatformCanonical.ShopRef shopRef(PlatformConnection conn) {
        return new PlatformCanonical.ShopRef(conn.getPlatformCode(), conn.getShopCode(),
                conn.getShopName());
    }

    private void applyTokens(PlatformConnection conn, PlatformCanonical.OAuthTokens tokens) {
        conn.setAccessTokenCipher(cipher.encrypt(tokens.accessToken()));
        // 深挖二十轮：刷新响应无新 refresh_token 时保留存量（Amazon/Shopify 路径），
        // 此前清 null 使下次到期必 AUTH_EXPIRED；首次授权无存量时仍为 null
        if (tokens.refreshToken() != null) {
            conn.setRefreshTokenCipher(cipher.encrypt(tokens.refreshToken()));
            conn.setRefreshExpiresAt(tokens.refreshExpiresAt());
        }
        conn.setTokenExpiresAt(tokens.accessExpiresAt());
        if (tokens.scopes() != null) {
            conn.setScopes(tokens.scopes());
        }
    }

    private void markAuthExpired(PlatformConnection conn, String reasonCode, String reason,
                                 String operator) {
        conn.setStatus(PlatformConnection.Status.AUTH_EXPIRED);
        conn.setUpdatedBy(operator);
        connectionRepository.save(conn);
        // 深挖二十轮：授权过期此前只有异常队列落点、无审计行；detail 只记固定
        // 原因码，不拼异常原文（可能含 URL/令牌，脱敏正则兜不住自由文本）
        auditService.record(conn.getTenantId(), "INTEGRATION", operator,
                "PLATFORM_AUTH_EXPIRED", "PlatformConnection", String.valueOf(conn.getId()),
                "platform=" + conn.getPlatformCode() + " shop=" + conn.getShopCode()
                        + " reason=" + reasonCode);
        supportService.raise(conn.getTenantId(), conn.getIntegrationConnectionId(), null, null,
                IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                "平台授权异常（" + conn.getPlatformCode() + "/" + conn.getShopCode() + "）: " + reason
                        + "；出清：重新授权",
                operator);
        syncStoreAuth(conn, Store.AuthStatus.EXPIRED);
    }

    private void syncStoreAuth(PlatformConnection conn, Store.AuthStatus status) {
        if (conn.getStoreId() == null) {
            return;
        }
        storeRepository.findByTenantIdAndId(conn.getTenantId(), conn.getStoreId()).ifPresent(store -> {
            store.setAuthStatus(status);
            store.setConnectionId(String.valueOf(conn.getId()));
            store.setCredentialRef("int_platform_connection:" + conn.getId());
            storeRepository.save(store);
        });
    }

    private static boolean blank(String v) { return v == null || v.isBlank(); }
    private static String blankToNull(String v) { return blank(v) ? null : v.trim(); }
}
