package com.fleexspace.inbound.service;

import com.fleexspace.inbound.domain.FeeDocument;

/**
 * 费用单落库前增强接缝（WP-07 引入）：费用单在 FeeDocumentService 持久化前回调，
 * 供计费包补齐方案落痕（planId）与成本侧（应付方案计价、未计成本标注）。
 * 本模块内无默认实现——未装配计费包时费用单口径与 WP-04/WP-05 完全一致。
 */
public interface FeeDocumentEnricher {

    /** 在费用单（含应收行）保存前调用，可向单据追加成本行并回填 planId / costStatus 等字段。 */
    void enrich(FeeDocument document, String operator);
}
