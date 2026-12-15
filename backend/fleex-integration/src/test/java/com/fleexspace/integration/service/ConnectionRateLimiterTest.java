package com.fleexspace.integration.service;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * per-connection 令牌桶（盘点 A1，架构设计 §2.10）：容量=声明上限、
 * 匀速补充、超限带重试指引、连接间配额隔离、声明解析回落。
 */
class ConnectionRateLimiterTest {

    private static final class MutableClock extends Clock {
        private final AtomicLong millis = new AtomicLong(1_000_000L);

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }

        void advanceMillis(long ms) {
            millis.addAndGet(ms);
        }
    }

    private static String cap(int rate) {
        return "{\"rateLimitPerMinute\":" + rate + "}";
    }

    @Test
    void burstUpToLimitThenLimitedWithRetryAfterAndRefill() {
        MutableClock clock = new MutableClock();
        ConnectionRateLimiter limiter = new ConnectionRateLimiter(clock);
        // 上限 2/分钟：突发 2 次放行，第 3 次限流（重试等待约 30 秒）
        assertTrue(limiter.tryAcquire(1L, cap(2)).allowed());
        assertTrue(limiter.tryAcquire(1L, cap(2)).allowed());
        ConnectionRateLimiter.Decision denied = limiter.tryAcquire(1L, cap(2));
        assertFalse(denied.allowed());
        assertEquals(2, denied.limitPerMinute());
        assertEquals(30, denied.retryAfterSeconds());
        // 30 秒后补充 1 个令牌，放行一次后再次限流
        clock.advanceMillis(30_000);
        assertTrue(limiter.tryAcquire(1L, cap(2)).allowed());
        assertFalse(limiter.tryAcquire(1L, cap(2)).allowed());
        // 一分钟后桶回满至容量（不超容量累积）
        clock.advanceMillis(120_000);
        assertTrue(limiter.tryAcquire(1L, cap(2)).allowed());
        assertTrue(limiter.tryAcquire(1L, cap(2)).allowed());
        assertFalse(limiter.tryAcquire(1L, cap(2)).allowed());
    }

    @Test
    void connectionsAreIsolated() {
        MutableClock clock = new MutableClock();
        ConnectionRateLimiter limiter = new ConnectionRateLimiter(clock);
        assertTrue(limiter.tryAcquire(1L, cap(1)).allowed());
        assertFalse(limiter.tryAcquire(1L, cap(1)).allowed());
        // 单连接洪泛不饿死其他连接
        assertTrue(limiter.tryAcquire(2L, cap(1)).allowed());
    }

    @Test
    void missingOrInvalidDeclarationFallsBackToDefault() {
        MutableClock clock = new MutableClock();
        ConnectionRateLimiter limiter = new ConnectionRateLimiter(clock);
        assertEquals(600, limiter.tryAcquire(1L, null).limitPerMinute());
        assertEquals(600, limiter.tryAcquire(2L, "{}").limitPerMinute());
        assertEquals(600, limiter.tryAcquire(3L, cap(0)).limitPerMinute());
        assertEquals(600, limiter.tryAcquire(4L, "not-json").limitPerMinute());
    }
}
