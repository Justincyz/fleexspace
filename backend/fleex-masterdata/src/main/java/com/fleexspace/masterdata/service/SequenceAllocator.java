package com.fleexspace.masterdata.service;

import com.fleexspace.masterdata.domain.SequenceCounter;
import com.fleexspace.masterdata.repo.SequenceCounterRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 序列表统一分配（深挖四十四轮，§149 登记单号碰撞）：既有行行锁串行化；
 * 无行首创此前先查后插无锁，并发首创撞 (tenant,seq) 唯一约束整事务
 * 500（新租户首单/新单据类型首发）。advisory 事务锁按租户+序列名
 * 串行化首创，锁内复查，单号永不碰撞。调用方事务内执行（锁随事务释放）。
 */
@Component
public class SequenceAllocator {

    private final SequenceCounterRepository sequenceRepository;

    @PersistenceContext
    private EntityManager entityManager;

    public SequenceAllocator(SequenceCounterRepository sequenceRepository) {
        this.sequenceRepository = sequenceRepository;
    }

    @Transactional
    public long next(Long tenantId, String seqName) {
        entityManager.createNativeQuery("select pg_advisory_xact_lock(hashtextextended(:k, 0))")
                .setParameter("k", "seq:" + tenantId + ":" + seqName)
                .getSingleResult();
        SequenceCounter counter = sequenceRepository.findForUpdate(tenantId, seqName)
                .orElseGet(() -> {
                    SequenceCounter created = new SequenceCounter();
                    created.setTenantId(tenantId);
                    created.setSeqName(seqName);
                    created.setCurrentValue(0L);
                    return sequenceRepository.saveAndFlush(created);
                });
        long value = counter.getCurrentValue() + 1;
        counter.setCurrentValue(value);
        sequenceRepository.save(counter);
        return value;
    }
}
