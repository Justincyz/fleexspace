package com.fleexspace.integration.adapters.lingxing;

import com.fleexspace.integration.service.OrderPoolService.PushOrderCommand;

import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 领星增量同步骨架（深挖六十四轮）：按时间窗分页拉出库单入订单池。
 * 主开关默认关（Config.enabled=false，调度主开关 fleex.scheduling.enabled
 * 之外再加本子开关，双关）；无凭证时明示 SKIPPED_NO_CREDENTIALS 跳过、
 * 不抛错不刷屏。拒绝单据（无身份键）与页上限截断经 exceptionSink
 * 落 int_exception（调用方绑连接/责任人，异常必有落点）。
 * 窗内同 identity key 去重；跨窗幂等靠订单池双键查重。
 * 不接真实账号：凭证经安全填写入保险库后由装配层注入。
 */
public class LingxingSyncService {

    public record Config(boolean enabled, String baseUrl, int pageSize, int maxPages) {
        public static Config defaults() {
            return new Config(false, "https://api.xlwms.com", 100, 50);
        }
    }

    public enum Outcome { SKIPPED_DISABLED, SKIPPED_NO_CREDENTIALS, COMPLETED, TRUNCATED_PAGE_CAP }

    public record SyncResult(Outcome outcome, int pages, int pushed,
                             int duplicatesInWindow, int rejected) {}

    private final Config config;
    private final Supplier<Optional<LingxingCredentials>> credentials;
    private final LingxingTransport transport;
    private final LongSupplier epochSeconds;
    /** 入池口：返回 true 表示订单池判定重复（跨窗幂等命中）。 */
    private final Function<PushOrderCommand, Boolean> orderSink;
    private final Consumer<String> exceptionSink;

    public LingxingSyncService(Config config,
                               Supplier<Optional<LingxingCredentials>> credentials,
                               LingxingTransport transport,
                               LongSupplier epochSeconds,
                               Function<PushOrderCommand, Boolean> orderSink,
                               Consumer<String> exceptionSink) {
        this.config = config;
        this.credentials = credentials;
        this.transport = transport;
        this.epochSeconds = epochSeconds;
        this.orderSink = orderSink;
        this.exceptionSink = exceptionSink;
    }

    public SyncResult runOnce(Instant windowStart, Instant windowEnd) {
        if (!config.enabled()) {
            return new SyncResult(Outcome.SKIPPED_DISABLED, 0, 0, 0, 0);
        }
        Optional<LingxingCredentials> creds = credentials.get()
                .filter(c -> c.appKey() != null && !c.appKey().isBlank()
                        && c.appSecret() != null && !c.appSecret().isBlank());
        if (creds.isEmpty()) {
            return new SyncResult(Outcome.SKIPPED_NO_CREDENTIALS, 0, 0, 0, 0);
        }
        LingxingOmsClient client = new LingxingOmsClient(transport, config.baseUrl(),
                creds.get(), epochSeconds,
                rejected -> exceptionSink.accept(
                        "领星同步拒绝单据（页内序号 " + rejected.index() + "）: " + rejected.reason()));
        Set<String> seen = new HashSet<>();
        int pushed = 0, duplicates = 0, rejectedTotal = 0, page = 0;
        while (page < config.maxPages()) {
            page++;
            var result = client.fetchOrderPageResult(page, config.pageSize(),
                    windowStart.getEpochSecond(), windowEnd.getEpochSecond());
            rejectedTotal += result.rejections().size();
            for (PushOrderCommand cmd : result.commands()) {
                if (!seen.add(cmd.businessIdentityKey())) {
                    duplicates++;
                    continue;
                }
                if (Boolean.TRUE.equals(orderSink.apply(cmd))) {
                    duplicates++;
                } else {
                    pushed++;
                }
            }
            int pageRows = result.commands().size() + result.rejections().size();
            if (pageRows < config.pageSize()) {
                return new SyncResult(Outcome.COMPLETED, page, pushed, duplicates, rejectedTotal);
            }
        }
        // 页上限截断不静默：落异常队列，运营缩小时间窗或调大上限后重跑（幂等）。
        exceptionSink.accept("领星同步达页上限 " + config.maxPages() + " 页（每页 "
                + config.pageSize() + "）仍有满页，时间窗 " + windowStart + "~" + windowEnd
                + " 未拉完，须缩小时间窗重跑");
        return new SyncResult(Outcome.TRUNCATED_PAGE_CAP, page, pushed, duplicates, rejectedTotal);
    }
}
