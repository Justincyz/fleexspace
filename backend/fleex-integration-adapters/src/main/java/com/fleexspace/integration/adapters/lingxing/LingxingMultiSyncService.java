package com.fleexspace.integration.adapters.lingxing;

import com.fleexspace.integration.service.OrderPoolService.PushOrderCommand;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 领星多客户逐连接同步（深挖六十五轮）：OMS API v1 为客户级凭证，
 * 每个 LINGXING 连接（客户）用自己的 AppKey/Secret 逐个同步，
 * 不再只取首个连接。单连接失败隔离：失败落该连接异常队列
 * （调用方 exceptionSink 绑连接/责任人，异常必有落点），
 * 不阻断其余连接；无凭证连接明示 SKIPPED_NO_CREDENTIALS。
 * 不接真实账号：凭证经安全填写入保险库后由装配层逐连接注入。
 *
 * 深挖六十六轮（D-155-01）：exceptionSink 本身抛错（异常落点
 * 写库失败）不得穿透 runAll 击穿失败隔离——sink 调用统一经
 * safeSink 隔离，失败登记在 ConnectionResult.sinkFailure 并记
 * 日志，其余连接照常执行；拒绝/截断落点同口径隔离。
 */
public class LingxingMultiSyncService {

    /** 一个连接的同步目标：凭证/传输/入池/异常落点全部按连接隔离。 */
    public record ConnectionTarget(long connectionId, long customerId,
                                   Supplier<Optional<LingxingCredentials>> credentials,
                                   LingxingTransport transport,
                                   LongSupplier epochSeconds,
                                   Function<PushOrderCommand, Boolean> orderSink,
                                   Consumer<String> exceptionSink) {}

    /**
     * 单连接结果：succeeded=false 时 result 为 null，失败因已落
     * 异常队列；sinkFailure 非 null 表示异常落点本身失败（已隔离
     * 登记，未阻断其余连接，调用方须据此告警补落）。
     */
    public record ConnectionResult(long connectionId, boolean succeeded,
                                   LingxingSyncService.SyncResult result,
                                   String sinkFailure) {}

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(LingxingMultiSyncService.class);

    private final LingxingSyncService.Config config;

    public LingxingMultiSyncService(LingxingSyncService.Config config) {
        this.config = config;
    }

    public List<ConnectionResult> runAll(List<ConnectionTarget> targets,
                                         Instant windowStart, Instant windowEnd) {
        List<ConnectionResult> results = new ArrayList<>();
        for (ConnectionTarget target : targets) {
            StringBuilder sinkFailure = new StringBuilder();
            Consumer<String> safeSink = msg -> {
                try {
                    target.exceptionSink().accept(msg);
                } catch (RuntimeException sinkError) {
                    // D-155-01：落点自身失败只登记不穿透，隔离保后续连接。
                    if (sinkFailure.length() > 0) sinkFailure.append("; ");
                    sinkFailure.append(sinkError.getMessage());
                    log.error("领星同步连接 {} 异常落点失败（已隔离登记）: {}",
                            target.connectionId(), sinkError.getMessage());
                }
            };
            try {
                LingxingSyncService service = new LingxingSyncService(config,
                        target.credentials(), target.transport(), target.epochSeconds(),
                        target.orderSink(), safeSink);
                results.add(new ConnectionResult(target.connectionId(), true,
                        service.runOnce(windowStart, windowEnd),
                        sinkFailure.length() == 0 ? null : sinkFailure.toString()));
            } catch (RuntimeException e) {
                // 隔离失败：落本连接异常队列后继续其余连接。
                // message 已由传输/客户端脱敏，不含 secret（D-149-02）。
                safeSink.accept("领星同步连接 " + target.connectionId()
                        + "（客户 " + target.customerId() + "）失败: " + e.getMessage());
                results.add(new ConnectionResult(target.connectionId(), false, null,
                        sinkFailure.length() == 0 ? null : sinkFailure.toString()));
            }
        }
        return results;
    }
}
