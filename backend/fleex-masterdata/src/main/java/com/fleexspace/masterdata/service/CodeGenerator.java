package com.fleexspace.masterdata.service;

import com.fleexspace.masterdata.domain.SequenceCounter;
import com.fleexspace.masterdata.repo.SequenceCounterRepository;
import com.fleexspace.platform.repo.TenantRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 客户代码生成：租户前缀 + 3 位序号（如 5PAE001），序号按租户独立递增、行锁防并发重号。 */
@Service
public class CodeGenerator {

    public static final String CUSTOMER_SEQ = "CUSTOMER";

    private final SequenceCounterRepository counterRepository;
    private final TenantRepository tenantRepository;

    public CodeGenerator(SequenceCounterRepository counterRepository, TenantRepository tenantRepository) {
        this.counterRepository = counterRepository;
        this.tenantRepository = tenantRepository;
    }

    @Transactional
    public String nextCustomerCode(Long tenantId) {
        SequenceCounter counter = counterRepository.findForUpdate(tenantId, CUSTOMER_SEQ)
                .orElseGet(() -> {
                    SequenceCounter c = new SequenceCounter();
                    c.setTenantId(tenantId);
                    c.setSeqName(CUSTOMER_SEQ);
                    c.setCurrentValue(0);
                    return counterRepository.saveAndFlush(c);
                });
        long next = counter.getCurrentValue() + 1;
        counter.setCurrentValue(next);
        counterRepository.save(counter);
        String prefix = tenantRepository.findById(tenantId)
                .map(t -> t.getCustomerCodePrefix())
                .orElse("5PAE");
        return prefix + String.format("%03d", next);
    }
}
