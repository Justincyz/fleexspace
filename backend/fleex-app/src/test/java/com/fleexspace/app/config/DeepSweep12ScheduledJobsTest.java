package com.fleexspace.app.config;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖十二轮调度复核：链式任务逐 步隔离——一步抛错不得跳过同租户后续步
 * （此前 syncShipped 失败连 outbox 冲刷一并停摆整轮），计数求和口径不变。
 */
class DeepSweep12ScheduledJobsTest {

    @Test
    void failingStepDoesNotBlockLaterSteps() {
        AtomicBoolean laterRan = new AtomicBoolean(false);
        int total = ScheduledJobs.runSteps("integration-dispatch", 1L, List.of(
                new ScheduledJobs.Step("sync-shipped", id -> {
                    throw new IllegalStateException("boom");
                }),
                new ScheduledJobs.Step("outbox-dispatch", id -> {
                    laterRan.set(true);
                    return 3;
                }),
                new ScheduledJobs.Step("tail", id -> 2)));
        assertTrue(laterRan.get(), "前置步失败后后续步必须照常执行");
        assertEquals(5, total, "失败步计 0、其余步计数求和不变");
    }
}
