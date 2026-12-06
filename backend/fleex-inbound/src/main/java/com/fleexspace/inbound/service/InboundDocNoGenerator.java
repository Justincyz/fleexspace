package com.fleexspace.inbound.service;

import com.fleexspace.masterdata.domain.SequenceCounter;
import com.fleexspace.masterdata.repo.SequenceCounterRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * WP-04 单号生成：复用主数据序列表（行锁串行化）。
 * 费用单号沿用领星实测形态 TR#yyyyMMdd+5 位流水；其余单据为前缀 + 8 位流水。
 */
@Component
public class InboundDocNoGenerator {

    private final SequenceCounterRepository sequenceRepository;

    public InboundDocNoGenerator(SequenceCounterRepository sequenceRepository) {
        this.sequenceRepository = sequenceRepository;
    }

    @Transactional
    public long next(Long tenantId, String seqName) {
        SequenceCounter counter = sequenceRepository.findForUpdate(tenantId, seqName)
                .orElseGet(() -> {
                    SequenceCounter created = new SequenceCounter();
                    created.setTenantId(tenantId);
                    created.setSeqName(seqName);
                    created.setCurrentValue(0L);
                    return sequenceRepository.save(created);
                });
        long value = counter.getCurrentValue() + 1;
        counter.setCurrentValue(value);
        sequenceRepository.save(counter);
        return value;
    }

    @Transactional
    public String docNo(Long tenantId, String seqName, String prefix) {
        return prefix + String.format("%08d", next(tenantId, seqName));
    }

    /** 费用单号：TR# + 日期 + 5 位流水（领星实测 TR#20261122001020 形态）。 */
    @Transactional
    public String feeDocNo(Long tenantId) {
        long seq = next(tenantId, "FEE_DOC");
        return "TR#" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE)
                + String.format("%05d", seq % 100_000);
    }
}
