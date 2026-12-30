package com.fleexspace.app.config;

import com.fleexspace.integration.adapters.lingxing.HttpLingxingTransport;
import com.fleexspace.integration.adapters.lingxing.LingxingCredentials;
import com.fleexspace.integration.adapters.lingxing.LingxingMultiSyncService;
import com.fleexspace.integration.adapters.lingxing.LingxingSyncService;
import com.fleexspace.integration.service.CredentialCipher;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.repo.IntegrationConnectionRepository;
import com.fleexspace.integration.service.IntegrationSupportService;
import com.fleexspace.integration.service.OrderPoolService;
import com.fleexspace.platform.repo.TenantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 领星增量同步调度接线（深挖六十四轮骨架）：调度主开关
 * fleex.scheduling.enabled（默认关）+ 子开关 fleex.lingxing.sync.enabled
 * （默认关）双关；凭证 fleex.lingxing.app-key/app-secret 由部署注入
 * （保险库→环境），缺失时明示跳过只记一行 info、不报错刷屏。
 * 同步单入订单池（identity LINGXING:&lt;出库单号&gt; 幂等），拒绝/截断
 * 经 exceptionSink 落 int_exception（绑 LINGXING 连接 + scheduler 责任人）。
 * 深挖六十五轮：全部 ACTIVE 连接逐个同步、失败隔离（见 syncTenant）。
 * 不接真实账号：实操账号凭证到位、验签核实后才开子开关。
 */
@Component
@ConditionalOnProperty(prefix = "fleex.scheduling", name = "enabled", havingValue = "true")
public class LingxingSyncJob {

    private static final Logger log = LoggerFactory.getLogger(LingxingSyncJob.class);
    static final String SOURCE_SYSTEM = "LINGXING";

    private final TenantRepository tenantRepository;
    private final IntegrationConnectionRepository connectionRepository;
    private final OrderPoolService orderPoolService;
    private final IntegrationSupportService supportService;
    private final CredentialCipher credentialCipher;

    @Value("${fleex.lingxing.sync.enabled:false}")
    private boolean syncEnabled;
    @Value("${fleex.lingxing.base-url:https://api.xlwms.com}")
    private String baseUrl;
    @Value("${fleex.lingxing.app-key:}")
    private String appKey;
    @Value("${fleex.lingxing.app-secret:}")
    private String appSecret;
    @Value("${fleex.lingxing.sync.window-minutes:30}")
    private long windowMinutes;
    @Value("${fleex.lingxing.sync.page-size:100}")
    private int pageSize;
    @Value("${fleex.lingxing.sync.max-pages:50}")
    private int maxPages;

    public LingxingSyncJob(TenantRepository tenantRepository,
                           IntegrationConnectionRepository connectionRepository,
                           OrderPoolService orderPoolService,
                           IntegrationSupportService supportService,
                           CredentialCipher credentialCipher) {
        this.tenantRepository = tenantRepository;
        this.connectionRepository = connectionRepository;
        this.orderPoolService = orderPoolService;
        this.supportService = supportService;
        this.credentialCipher = credentialCipher;
    }

    @Scheduled(cron = "${fleex.lingxing.sync.cron:0 */15 * * * *}")
    public void syncLingxingOrders() {
        if (!syncEnabled) {
            return;
        }
        Instant end = Instant.now();
        Instant start = end.minusSeconds(windowMinutes * 60);
        tenantRepository.findAll().forEach(tenant -> {
            try {
                syncTenant(tenant.getId(), start, end);
            } catch (RuntimeException e) {
                // 单租户失败隔离；message 已由传输/客户端脱敏，不含 secret。
                log.error("领星同步租户 {} 失败: {}", tenant.getId(), e.getMessage());
            }
        });
    }

    void syncTenant(Long tenantId, Instant start, Instant end) {
        // 深挖六十五轮：全部 ACTIVE LINGXING 连接逐个同步（OMS v1 客户级凭证），
        // 不再只取首个；单连接失败隔离落其异常队列，不阻断其余连接。
        List<IntegrationConnection> conns = connectionRepository
                .findByTenantIdAndSourceSystemCodeOrderByIdAsc(tenantId, SOURCE_SYSTEM)
                .stream()
                .filter(c -> c.getStatus() == IntegrationConnection.Status.ACTIVE)
                .toList();
        if (conns.isEmpty()) {
            log.info("领星同步跳过：租户 {} 未开通 ACTIVE LINGXING 连接", tenantId);
            return;
        }
        boolean singleConnection = conns.size() == 1;
        List<LingxingMultiSyncService.ConnectionTarget> targets = conns.stream()
                .map(conn -> new LingxingMultiSyncService.ConnectionTarget(
                        conn.getId(), conn.getCustomerId(),
                        () -> credentialsFor(conn, singleConnection),
                        HttpLingxingTransport.production(),
                        () -> Instant.now().getEpochSecond(),
                        cmd -> orderPoolService.push(conn, cmd, cmd.businessIdentityKey()).duplicate(),
                        reason -> supportService.raiseIndependent(tenantId, conn.getId(), null, null,
                                IntegrationExceptionRecord.Type.VALIDATION_FAILED, reason, "scheduler")))
                .toList();
        var results = new LingxingMultiSyncService(
                new LingxingSyncService.Config(true, baseUrl, pageSize, maxPages))
                .runAll(targets, start, end);
        for (var r : results) {
            if (!r.succeeded()) {
                log.error("领星同步租户 {} 连接 {} 失败（已落异常队列）", tenantId, r.connectionId());
            } else if (r.result().outcome()
                    == LingxingSyncService.Outcome.SKIPPED_NO_CREDENTIALS) {
                log.info("领星同步跳过：租户 {} 连接 {} 凭证未注入", tenantId, r.connectionId());
            } else {
                log.info("领星同步租户 {} 连接 {} 结果 {} 页={} 入池={} 重复={} 拒绝={}",
                        tenantId, r.connectionId(), r.result().outcome(), r.result().pages(),
                        r.result().pushed(), r.result().duplicatesInWindow(),
                        r.result().rejected());
            }
        }
    }

    /**
     * 逐连接凭证：优先连接自身 appKey + 解密 secret_cipher（客户级）；
     * env 凭证仅在单连接时回落（多连接共用一份 env 凭证会串客户，禁止），
     * 多连接未配自身凭证者明示 SKIPPED_NO_CREDENTIALS。
     */
    private Optional<LingxingCredentials> credentialsFor(IntegrationConnection conn,
                                                         boolean singleConnection) {
        if (conn.getAppKey() != null && !conn.getAppKey().isBlank()
                && conn.getSecretCipher() != null && !conn.getSecretCipher().isBlank()) {
            return Optional.of(new LingxingCredentials(conn.getAppKey(),
                    credentialCipher.decrypt(conn.getSecretCipher())));
        }
        if (singleConnection && !appKey.isBlank() && !appSecret.isBlank()) {
            return Optional.of(new LingxingCredentials(appKey, appSecret));
        }
        return Optional.empty();
    }
}
