package com.fleexspace.outbound.service;

import com.fleexspace.masterdata.domain.SequenceCounter;
import com.fleexspace.masterdata.repo.SequenceCounterRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * WP-05 单号生成：复用主数据序列表（行锁串行化），口径同 WP-04 InboundDocNoGenerator。
 * 出库单 OBS / 波次 WAV / 异常单 OEX / 转运单 TOO，前缀 + 8 位流水。
 */
@Component
public class OutboundDocNoGenerator {

    private final SequenceCounterRepository sequenceRepository;

    public OutboundDocNoGenerator(SequenceCounterRepository sequenceRepository) {
        this.sequenceRepository = sequenceRepository;
    }

    @Transactional
    public String docNo(Long tenantId, String seqName, String prefix) {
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
        return prefix + String.format("%08d", value);
    }
}
