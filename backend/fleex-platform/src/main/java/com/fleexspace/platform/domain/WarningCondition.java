package com.fleexspace.platform.domain;

/**
 * 预警条件全集（P0009 §一.2，批次X §一实测枚举）：规则的推送条件只能取本枚举，
 * 不许自创。分三类——入库类（上架超时为阈值型、破损/差异为事件型）、出库超时类
 * （均为「作业节点 + ＞N 小时阈值」形态）、异常类（事件型、无阈值）。
 *
 * <p>超时起算点与去重口径为 P0009 §四开放项：本枚举只定条件身份与形态，
 * 起算/去重的暂行口径见 WarningEvaluationService / WarningTimeoutScanService 的类注释。
 */
public enum WarningCondition {

    // ---- 入库类 ----
    /** 入库上架超时（＞N 小时，阈值型）。 */
    INBOUND_PUTAWAY_TIMEOUT("入库上架超时", true),
    /** 入库破损异常（事件型）。 */
    INBOUND_DAMAGE("入库破损异常", false),
    /** 入库差异异常（事件型）。 */
    INBOUND_DISCREPANCY("入库差异异常", false),

    // ---- 出库超时类·一件代发（阈值型） ----
    DROPSHIP_WAVE_TIMEOUT("一件代发-生成波次超时", true),
    DROPSHIP_PICKING_TIMEOUT("一件代发-拣货超时", true),
    DROPSHIP_OUTBOUND_TIMEOUT("一件代发-出库超时", true),
    DROPSHIP_INTERCEPT_TIMEOUT("一件代发-截单处理超时", true),
    DROPSHIP_COLLECTION_TIMEOUT("一件代发-揽收超时", true),
    DROPSHIP_SIGNING_TIMEOUT("一件代发-签收超时", true),
    DROPSHIP_RETENTION_TIMEOUT("一件代发-滞留超时", true),
    DROPSHIP_RETURN_SIGNING_TIMEOUT("一件代发-退件签收超时", true),
    /** 波次单拣货超时（阈值型；波次跨客户、无单一客户落点，扫描暂行口径见扫描服务）。 */
    WAVE_PICKING_TIMEOUT("波次单拣货超时", true),

    // ---- 出库超时类·备货中转（阈值型） ----
    TRANSFER_OUTBOUND_TIMEOUT("备货中转-出库超时", true),
    TRANSFER_INTERCEPT_TIMEOUT("备货中转-截单处理超时", true),
    TRANSFER_COLLECTION_TIMEOUT("备货中转-揽收超时", true),
    TRANSFER_SIGNING_TIMEOUT("备货中转-签收超时", true),
    TRANSFER_RETENTION_TIMEOUT("备货中转-滞留超时", true),
    TRANSFER_RETURN_SIGNING_TIMEOUT("备货中转-退件签收超时", true),

    // ---- 异常类（事件型、无阈值） ----
    ORDER_EXCEPTION_DROPSHIP("订单异常（一件代发）", false),
    ORDER_EXCEPTION_TRANSFER("订单异常（备货中转）", false),
    SHIPMENT_FAILURE_DROPSHIP("发货失败（一件代发）", false),
    SHIPMENT_FAILURE_TRANSFER("发货失败（备货中转）", false),
    ORDER_CANCEL_FAILURE("订单取消失败", false),
    /** 物流渠道审核超时：批次X 归异常类复选组、无小时阈值字段，按事件型登记。 */
    CHANNEL_AUDIT_TIMEOUT("物流渠道审核超时", false);

    private final String label;
    private final boolean thresholdRequired;

    WarningCondition(String label, boolean thresholdRequired) {
        this.label = label;
        this.thresholdRequired = thresholdRequired;
    }

    public String label() {
        return label;
    }

    /** true = 阈值型（必须配 thresholdHours＞0）；false = 事件型（阈值必须为空）。 */
    public boolean isThresholdRequired() {
        return thresholdRequired;
    }
}
