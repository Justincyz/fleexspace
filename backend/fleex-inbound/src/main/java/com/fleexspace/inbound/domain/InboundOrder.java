package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 入库单（规格 §5.2 状态机）。生命周期：
 * DRAFT → PENDING_REVIEW →（审核）SUBMITTED →（收货）RECEIVING → RECEIVED
 * → PUTAWAY_IN_PROGRESS → COMPLETED；驳回 REJECTED 可改后重提；
 * 取消为 CANCELLING → CANCELLED 两段式（领星异步取消约 15s，复刻无定时器、由显式完成步推进）。
 *
 * <p>新品门：行内产品未完成 WMS 新品维护时，收货被拦，单据停在 SUBMITTED 并在 blockedReason 留痕。</p>
 */
@Entity
@Table(name = "in_inbound_order")
public class InboundOrder extends BaseEntity {

    public enum Status {
        DRAFT, PENDING_REVIEW, REJECTED, SUBMITTED, RECEIVING, RECEIVED,
        PUTAWAY_IN_PROGRESS, COMPLETED, CANCELLING, CANCELLED
    }

    /** 到仓方式（规格 §4.3）：快递包裹 / 散货（纸箱到仓，非柜非托）/ 整柜 20GP·40HQ·45HQ（45HQ 口径见批次 I 方案，45GP 不存在）。 */
    public enum ArrivalType { EXPRESS_PARCEL, CARTON, FCL_20GP, FCL_40GP, FCL_40HQ, FCL_45HQ }

    /**
     * 装柜方式（WP-07 补录入字段）：打板 / 地堆。
     * 领星整柜卸货费 8 条规则全部以「到仓方式 AND 装柜方式」为条件，但装柜方式在领星三端无录入入口、
     * AND 永假成为死规则（批次 K 定论，规格 §10.2 #7）——复刻必须让条件变量与单据可录入字段一一对应，
     * 故本字段在入库单上可录入，费用项保存时按此校验条件可达性（TC-WP07-011）。
     */
    public enum LoadingType { PALLETIZED, FLOOR_LOADED }

    @Column(nullable = false, length = 32)
    private String docNo;

    @Column(nullable = false)
    private Long customerId;

    @Column(nullable = false)
    private Long warehouseId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private ArrivalType arrivalType;

    @Column(length = 64)
    private String trackingNo;

    /**
     * 预计到达日期（盘点 B11/A25）：入库预报时客户/ERP 申报的预计到仓日历日，
     * 服务端落库、三端同源呈现（此前 OMS 会话内呈现、刷新即失）。可空：
     * 省略 = 未申报（null），不以创建时间等任何日期伪造。
     */
    @Column(name = "expected_arrival_date")
    private java.time.LocalDate expectedArrivalDate;

    /** 收货暂存库位（已收货未上架的物理落点，规格 §6.1 在途口径的落点之一）。 */
    @Column
    private Long stagingLocationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Status status = Status.DRAFT;

    /** 是否存在差异/异常（少收、超收等，批次 A 修正口径：差异必须落单据与队列）。 */
    @Column(nullable = false)
    private boolean hasAbnormal;

    /** 阻塞原因（如新品未维护），页面与队列共用此字段留痕。 */
    @Column(length = 255)
    private String blockedReason;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public ArrivalType getArrivalType() { return arrivalType; }
    public void setArrivalType(ArrivalType v) { this.arrivalType = v; }

    /** 装柜方式（整柜卸货费的条件变量，录入字段——见 LoadingType 注释，TC-WP07-011）。 */
    @Enumerated(EnumType.STRING)
    @Column(length = 24)
    private LoadingType loadingType;

    public LoadingType getLoadingType() { return loadingType; }
    public void setLoadingType(LoadingType v) { this.loadingType = v; }
    public String getTrackingNo() { return trackingNo; }
    public void setTrackingNo(String v) { this.trackingNo = v; }
    public java.time.LocalDate getExpectedArrivalDate() { return expectedArrivalDate; }
    public void setExpectedArrivalDate(java.time.LocalDate v) { this.expectedArrivalDate = v; }
    public Long getStagingLocationId() { return stagingLocationId; }
    public void setStagingLocationId(Long v) { this.stagingLocationId = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public boolean isHasAbnormal() { return hasAbnormal; }
    public void setHasAbnormal(boolean v) { this.hasAbnormal = v; }
    public String getBlockedReason() { return blockedReason; }
    public void setBlockedReason(String v) { this.blockedReason = v; }
}
