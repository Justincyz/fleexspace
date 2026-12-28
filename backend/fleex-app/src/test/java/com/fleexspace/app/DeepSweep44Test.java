package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.security.OutboundUrlGuard;
import com.fleexspace.inbound.service.InboundDocNoGenerator;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖四十四轮：① D-133-01 出站守卫运营者白名单（QA133 修复后端独立
 * 落地——默认空生产口径不变、精确主机名、仅 JVM 系统属性租户不可自助
 * 放行、发送期复检同受约束）；② 单号生成首创竞态（§149 登记单号碰撞
 * ——序列表无行时并发首创撞唯一约束整事务 500）。TDD 先红后绿。
 */
class DeepSweep44Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired TenantService tenantService;
    @Autowired InboundDocNoGenerator docNoGenerator;

    @AfterEach
    void clearAllowlist() {
        System.clearProperty("fleex.outbound.allowed-hosts");
    }

    @Test
    void outboundAllowlist_defaultEmptyAndExactHostOnly() {
        // 默认空：私网照拒（生产口径不变）
        assertThrows(BizException.class,
                () -> OutboundUrlGuard.assertConfigurable("http://127.0.0.1:9/hook", "回调地址"));
        // 运营者白名单精确主机：保存期与发送期均放行
        System.setProperty("fleex.outbound.allowed-hosts", "127.0.0.1");
        OutboundUrlGuard.assertConfigurable("http://127.0.0.1:9/hook", "回调地址");
        OutboundUrlGuard.assertResolvablePublic("http://127.0.0.1:9/hook", "回调地址");
        // 非白名单私网仍拒；子域/后缀不沾光（精确匹配）
        assertThrows(BizException.class,
                () -> OutboundUrlGuard.assertConfigurable("http://10.0.0.1/hook", "回调地址"));
        assertThrows(BizException.class,
                () -> OutboundUrlGuard.assertConfigurable("http://localhost/hook", "回调地址"));
        // 结构校验不因白名单跳过：userinfo 仍拒、文案不回显 URL
        BizException e = assertThrows(BizException.class,
                () -> OutboundUrlGuard.assertConfigurable("http://user:pass@127.0.0.1/hook?key=secret", "回调地址"));
        assertTrue(!e.getMessage().contains("secret"));
    }

    @Test
    void docNoFirstCreate_concurrentNoCollision() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D44-" + n, "深挖四十四租户" + n, "5PAE").getId();
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        Set<String> docNos = ConcurrentHashMap.newKeySet();
        java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                docNos.add(docNoGenerator.docNo(tid, "D44_SEQ", "D44"));
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        assertEquals(threads, docNos.size(), "并发首创单号不得碰撞/抛唯一约束: " + docNos);
    }
}
