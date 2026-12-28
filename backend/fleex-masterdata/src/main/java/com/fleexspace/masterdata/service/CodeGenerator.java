package com.fleexspace.masterdata.service;

import com.fleexspace.platform.repo.TenantRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 客户代码生成：租户前缀 + 3 位序号（如 5PAE001），序号按租户独立递增、行锁防并发重号。 */
@Service
public class CodeGenerator {

    public static final String CUSTOMER_SEQ = "CUSTOMER";

    private final SequenceAllocator sequenceAllocator;
    private final TenantRepository tenantRepository;

    public CodeGenerator(SequenceAllocator sequenceAllocator, TenantRepository tenantRepository) {
        this.sequenceAllocator = sequenceAllocator;
        this.tenantRepository = tenantRepository;
    }

    @Transactional
    public String nextCustomerCode(Long tenantId) {
        long next = sequenceAllocator.next(tenantId, CUSTOMER_SEQ);
        String prefix = tenantRepository.findById(tenantId)
                .map(t -> t.getCustomerCodePrefix())
                .orElse("5PAE");
        return prefix + String.format("%03d", next);
    }
}
