package com.fleexspace.common.jpa;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import org.aspectj.lang.annotation.AfterReturning;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Optional;

/**
 * 行锁查询刷新（D-99-01，QA 第 99 轮 R99-01 实锤）。
 *
 * <p>问题：悲观行锁查询（{@code @Lock(PESSIMISTIC_WRITE)}，仓储方法名以
 * {@code Locked} / {@code ForUpdate} 结尾）只保证 SQL 层
 * {@code SELECT ... FOR UPDATE} 串行化；若同一事务此前已把该实体载入
 * 持久化上下文（如 OMS 归属守卫 requireOwnedByAccount 先普通查询定界、
 * 入库收货先探针预载单与行、波次候选先列表预载），Hibernate 行锁查询
 * 返回的仍是一级缓存中的陈旧托管实例，字段不刷新——后到者锁等待后
 * 状态复检读到的是锁前旧状态，状态机双跳（并发双提交双锁库存）。
 * {@code jakarta.persistence.cache.storeMode=REFRESH} 提示只作用于
 * 二级缓存，实测不刷新一级缓存，故不用。
 *
 * <p>修复：一切行锁仓储查询返回后，对结果实体逐个
 * {@code EntityManager.refresh(entity, PESSIMISTIC_WRITE)}——在已持有
 * 行锁的前提下按库内最新行状态重载字段，状态复检才真正成立。
 * 覆盖全部现行行锁入口（出库/入库/账单/库存/客户余额/序号等）及
 * 未来新增的同命名行锁查询，不靠每个调用点自觉避免预载。
 *
 * <p>安全性：JPQL 查询执行前 Hibernate 自动 flush 本事务待写变更，
 * refresh 读回的是含本事务已 flush 变更的库内状态，不丢本事务修改；
 * 结果实体必为托管态（行锁查询在事务内执行），非托管/标量结果跳过。
 */
@Aspect
@Component
public class LockedQueryRefreshAspect {

    @PersistenceContext
    private EntityManager entityManager;

    @AfterReturning(
            pointcut = "execution(* com.fleexspace..repo.*.*Locked(..))"
                    + " || execution(* com.fleexspace..repo.*.*ForUpdate(..))",
            returning = "result")
    public void refreshLockedResult(Object result) {
        if (result instanceof Optional<?> optional) {
            optional.ifPresent(this::refreshIfManaged);
        } else if (result instanceof Collection<?> collection) {
            collection.forEach(this::refreshIfManaged);
        } else {
            refreshIfManaged(result);
        }
    }

    private void refreshIfManaged(Object entity) {
        if (entity != null && entityManager.contains(entity)) {
            entityManager.refresh(entity, LockModeType.PESSIMISTIC_WRITE);
        }
    }
}
