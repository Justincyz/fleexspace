package com.fleexspace.outbound.service;

import com.fleexspace.masterdata.service.SequenceAllocator;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * WP-05 单号生成：复用主数据序列表（行锁串行化），口径同 WP-04 InboundDocNoGenerator。
 * 出库单 OBS / 波次 WAV / 异常单 OEX / 转运单 TOO，前缀 + 8 位流水。
 */
@Component
public class OutboundDocNoGenerator {

    private final SequenceAllocator sequenceAllocator;

    public OutboundDocNoGenerator(SequenceAllocator sequenceAllocator) {
        this.sequenceAllocator = sequenceAllocator;
    }

    @Transactional
    public String docNo(Long tenantId, String seqName, String prefix) {
        return prefix + String.format("%08d", sequenceAllocator.next(tenantId, seqName));
    }
}
