package com.fleexspace.integration.service;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * per-connection 令牌桶限流执行层（盘点 A1，架构设计 §2.10 入站背压）：
 * 桶容量与补充速率来自连接能力矩阵声明 {@code rateLimitPerMinute}
 * （适配器声明、管道层执行，不写死在业务代码）；超限由调用方回明确
 * 限流响应（429 + 重试指引），不静默丢单。单连接洪泛只耗自身配额，
 * 不饿死其他连接（per-connection 公平）。
 * 进程内实现：多实例部署时各实例独立计数（有效上限 = 声明值 × 实例数），
 * 分布式限流（共享存储）随部署形态另行升级，口径在此明示不冒充全局精确。
 */
@Component
public class ConnectionRateLimiter {

    /** 能力矩阵未声明/声明非法时的回落上限（与 erpPushInbound 声明一致）。 */
    static final int DEFAULT_RATE_PER_MINUTE = 600;

    private static final Pattern RATE_PATTERN =
            Pattern.compile("\"rateLimitPerMinute\"\\s*:\\s*(\\d+)");

    private final Clock clock;
    private final Map<Long, Bucket> buckets = new ConcurrentHashMap<>();

    public ConnectionRateLimiter() {
        this(Clock.systemUTC());
    }

    ConnectionRateLimiter(Clock clock) {
        this.clock = clock;
    }

    /** 限流判定结果：allowed=false 时 retryAfterSeconds 为建议重试等待秒数（≥1）。 */
    public record Decision(boolean allowed, int limitPerMinute, long retryAfterSeconds) {
    }

    /** 从连接能力矩阵 JSON 解析声明上限；缺失/非法/非正数回落默认值。 */
    static int ratePerMinuteOf(String capabilityJson) {
        if (capabilityJson != null) {
            Matcher m = RATE_PATTERN.matcher(capabilityJson);
            if (m.find()) {
                try {
                    int v = Integer.parseInt(m.group(1));
                    if (v > 0) {
                        return v;
                    }
                } catch (NumberFormatException ignored) {
                    // 落回默认值
                }
            }
        }
        return DEFAULT_RATE_PER_MINUTE;
    }

    /**
     * 尝试消费一个令牌：桶容量 = 每分钟上限（允许一分钟量级突发），
     * 按上限/60 每秒匀速补充。声明上限变更时桶按新容量收敛（存量令牌不超新容量）。
     */
    public Decision tryAcquire(Long connectionId, String capabilityJson) {
        int limit = ratePerMinuteOf(capabilityJson);
        Bucket bucket = buckets.computeIfAbsent(connectionId,
                id -> new Bucket(limit, clock.millis()));
        return bucket.tryAcquire(limit, clock.millis());
    }

    private static final class Bucket {
        private double tokens;
        private long lastRefillMillis;

        Bucket(int capacity, long nowMillis) {
            this.tokens = capacity;
            this.lastRefillMillis = nowMillis;
        }

        synchronized Decision tryAcquire(int limitPerMinute, long nowMillis) {
            double refillPerMillis = limitPerMinute / 60_000.0;
            long elapsed = Math.max(0, nowMillis - lastRefillMillis);
            tokens = Math.min(limitPerMinute, tokens + elapsed * refillPerMillis);
            lastRefillMillis = nowMillis;
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return new Decision(true, limitPerMinute, 0);
            }
            double deficitMillis = (1.0 - tokens) / refillPerMillis;
            long retryAfter = Math.max(1L, (long) Math.ceil(deficitMillis / 1000.0));
            return new Decision(false, limitPerMinute, retryAfter);
        }
    }
}
