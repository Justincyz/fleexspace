package com.fleexspace.common.jpa;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Component;

/**
 * advisory 事务锁（深挖五十五轮统一收口）：配置类 upsert「先查后插」
 * 首创无行可锁，并发首存撞唯一约束整事务 500（同处置种子 §169/
 * 单号首创 §164 形态）。按业务键串行化，输家等赢家提交后复查
 * 命中既有行更新。调用方事务内执行，锁随事务释放。
 */
@Component
public class AdvisoryLock {

    @PersistenceContext
    private EntityManager entityManager;

    public void lock(String key) {
        entityManager.createNativeQuery("select pg_advisory_xact_lock(hashtextextended(:k, 0))")
                .setParameter("k", key)
                .getSingleResult();
    }
}
