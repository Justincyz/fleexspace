package com.fleexspace.integration.canonical;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

/**
 * Canonical 模型（架构设计 2026-12-13 §1.3）：核心域与适配器之间唯一的词汇表。
 * 厂商名/厂商字段/厂商状态/厂商签名只允许出现在适配器与配对数据里；
 * 本文件不得出现任何具体厂商概念（设计总纲 1：核心域不认识厂商）。
 */
public final class IntegrationCanonical {

    private IntegrationCanonical() {
    }

    /** 适配器角色（§1.4 按「厂商×角色」拆分；同一厂商多套对接面是多个适配器）。 */
    public enum AdapterRole {
        /** 来源侧：渠道直连 / ERP 推单摄入 / ERP 拉取 */
        SOURCE,
        /** 执行侧：自有 WMS / 第三方 WMS / 服务商货主身份接入 */
        EXECUTION
    }

    /** 单据来源标记（§1.3 source 组，与 execution 正交）。 */
    public enum SourceType {
        OMS_MANUAL, OMS_API, CHANNEL_STORE, ERP_CONNECTION
    }

    /** 单据执行标记（§1.3 execution 组，与 source 正交）。 */
    public enum ExecutionType {
        SELF_OPERATED_WAREHOUSE, THIRD_PARTY_WAREHOUSE
    }

    /**
     * 第三方仓定位双模式（§3.1 预留）：仓网成员统一结算 / 客户自带仓通道。
     * 一期恒为 PLATFORM_SETTLED 结构位，定位拍板可推迟到二期前（设计 §5 项 1）；
     * 计费触发/账单/异常责任三处未来读此配置分流，单据与费用单记录生效时快照。
     */
    public enum SettlementMode {
        PLATFORM_SETTLED, CUSTOMER_DIRECT
    }

    /** 连接授权形态（§2.9 分级 + §3.10 项 13 授权类型位）。 */
    public enum AuthType {
        /** 我方发 AppKey/Secret，运营审核开通（一期 ERP 推单） */
        ISSUED_KEY,
        /** 对方发凭证（大客户专线，准入需运营审核） */
        COUNTERPARTY_CREDENTIAL,
        /** OAuth 授权码（真授权，令牌生命周期走保险库接口） */
        OAUTH
    }

    /** 连接环境标记（§3.10 项 16：生产/沙盒，联调不拿生产单据试错）。 */
    public enum Environment {
        PRODUCTION, SANDBOX
    }

    /**
     * 标准事件集（§1.3）：执行侧回执与来源侧通知共用一套词汇。
     * 事件是事实陈述不是命令；终态不回退（§2.2）。
     * 一期只消费来源侧子集（ORDER_*），执行侧事件全集先定义、二期启用——
     * 保证二期第三方仓与自有仓走同一条计费/异常链时不出现双轨口径。
     */
    public enum IntegrationEventType {
        // 来源侧（一期）
        ORDER_PUSHED,
        ORDER_ACCEPTED_TO_POOL,
        ORDER_HELD,
        ORDER_RELEASED,
        ORDER_REJECTED,
        ORDER_CANCELLED,
        ORDER_SHIPPED,
        INVENTORY_QUERIED,
        // 预报来源侧（盘点 A2：入库预报/退件预报推单，与订单池同管道纪律）
        FORECAST_PUSHED,
        FORECAST_ACCEPTED_TO_POOL,
        FORECAST_HELD,
        FORECAST_RELEASED,
        FORECAST_REJECTED,
        FORECAST_CANCELLED,
        // 执行侧（二期启用，一期只定义词汇）
        EXECUTION_ACCEPTED,
        EXECUTION_REJECTED,
        GOODS_RECEIVED,
        PUTAWAY_CONFIRMED,
        PICKING_STARTED,
        SHIPPED,
        EXCEPTION_REPORTED,
        INVENTORY_SNAPSHOT,
        FEE_DETAIL_REPORTED,
        BILL_STATEMENT_RECEIVED,
        CANCELLATION_CONFIRMED,
        CANCELLATION_REJECTED
    }

    /**
     * 标准事件：事件 ID、单据引用、连接 ID、发生时间（对方时间）、
     * 接收时间（我方时间）、原始状态、载荷。
     * 禁止用接收时间冒充发生时间（§2.2）。
     */
    public record CanonicalEvent(String eventId, IntegrationEventType type, Long connectionId,
                                 String documentRef, String externalRef, String rawStatus,
                                 Instant occurredAt, Instant receivedAt,
                                 Map<String, Object> payload) {
    }

    /**
     * 能力矩阵（§1.4/总纲 4 能力声明制）：每个连接声明能做什么、回什么粒度。
     * 核心与前端按能力矩阵决定功能可用性与口径标注；不支持的能力明示降级，
     * 禁止用空值/零冒充对方没回的数据。
     */
    public record CapabilityMatrix(
            Set<String> documentTypes,
            boolean receiptGranularitySplit,
            boolean parcelLevelTracking,
            boolean actualWeightDims,
            boolean structuredExceptions,
            String inventorySyncMode,
            String feeDataForm,
            boolean callbackSupported,
            boolean idempotencyKeySupported,
            int rateLimitPerMinute) {

        /** ERP 推单摄入端能力声明（我方对外契约面，非厂商；盘点 A2 扩入库/退件预报）。 */
        public static CapabilityMatrix erpPushInbound() {
            return new CapabilityMatrix(
                    Set.of("OUTBOUND_ORDER", "INBOUND_FORECAST", "RETURN_FORECAST"),
                    false, true, true, true,
                    "QUERY_ON_DEMAND",
                    "FEE_DETAIL_CALLBACK",
                    true, true, 600);
        }
    }

    /** 错误墙分类（§1.2 第 3 道墙）：厂商错误在适配器内分类，管道层按类决定重试/死信/告警。 */
    public enum ErrorCategory {
        /** 可重试：限流/对方 5xx/超时 */
        RETRYABLE,
        /** 不可重试：参数错/配对缺失/业务拒绝 → 死信 + 异常队列 */
        NON_RETRYABLE,
        /** 需人工：鉴权失效/配额耗尽 → 停该连接下发 + 告警运营 */
        MANUAL_REQUIRED
    }

    /**
     * 适配器 SPI（§1.1）：适配器只发/只收 canonical 事件与指令，不碰核心表。
     * 新厂商接入验收五条见架构设计 §1.5；达不到 1/2 先补 canonical 模型，
     * 不许在核心里开厂商特例口子。
     */
    public interface IntegrationAdapter {
        String adapterId();

        AdapterRole role();

        CapabilityMatrix capabilities();
    }

    /** 来源适配器标记接口。 */
    public interface SourceAdapter extends IntegrationAdapter {
        @Override
        default AdapterRole role() {
            return AdapterRole.SOURCE;
        }
    }

    /** 执行适配器标记接口（二期第三方 WMS 逐厂商实现）。 */
    public interface ExecutionAdapter extends IntegrationAdapter {
        @Override
        default AdapterRole role() {
            return AdapterRole.EXECUTION;
        }
    }
}
