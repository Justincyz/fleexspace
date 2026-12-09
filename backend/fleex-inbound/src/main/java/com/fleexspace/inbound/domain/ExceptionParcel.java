package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 仓库现场异常件登记（规格 §10.1「异常件（破损/缺货）」行）：落点 = 异常区库位，
 * 队列 = WMS 异常件队列（+ OMS 可见），出清路径 = 确认异常处置（转次品/销毁/退回）/ 移除异常恢复。
 *
 * <p>与既有异常载体的分工：入库认领单（ClaimOrder）管无主包裹、出库异常单（OutboundException）
 * 是 OMS 单据级异常、收货差异（InboundDiscrepancy）是入库行级数量差异——本实体只管
 * 「仓库现场发现的、需要物理落点与处置闭环的包裹级异常件」（收货/清点/巡检时登记的破损件、缺货件），
 * 三者在异常件队列端点汇集展示，各自的处置动作仍走各自既有流程。</p>
 *
 * <p>核心原则「异常必有落点」在本实体的落地：登记时 locationId 必填（包裹物理落点永不为空）；
 * 关闭必须有去向——dispositionCode 指向处置状态配置集（D0010 同一模型，EXCEPTION_PARCEL 面，
 * 异常件处置数据驱动化包由原写死枚举 Disposition 改为数据驱动）或转认领单
 * （convertedClaimDocNo），无去向的关闭在服务层不存在入口。销毁走二次确认 + 审批
 * （规格 §10.2 #10 修正口径，同 DestructionAudit 口径），不设一键销毁。</p>
 */
@Entity
@Table(name = "in_exception_parcel")
public class ExceptionParcel extends BaseEntity {

    /** 异常类型（规格 §10.1 原文：破损/缺货）。 */
    public enum Type { DAMAGED, SHORTAGE }

    public enum Status { PENDING, DESTRUCTION_PENDING, CLOSED }

    @Column(nullable = false, length = 32)
    private String docNo;

    @Column(nullable = false)
    private Long warehouseId;

    /** 货主客户；无主/未明时可为空（转认领后由认领单承接）。 */
    @Column
    private Long customerId;

    @Column(length = 64)
    private String trackingNo;

    @Column
    private Long productId;

    @Column(nullable = false)
    private int qty = 1;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Type type;

    /** 关联单据号（来源入库单/退件单/出库单号，登记时录入，仅作追溯引用）。 */
    @Column(length = 32)
    private String sourceDocNo;

    /** 当前物理落点库位（登记必填；移入异常区时更新为系统虚拟库位）。 */
    @Column(nullable = false)
    private Long locationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status = Status.PENDING;

    /**
     * 关闭去向 = 处置状态配置集中的状态代码（DispositionState.code，EXCEPTION_PARCEL 面；
     * 取值由配置集治理、不写死枚举——异常件处置数据驱动化包，口径同 in_return_line 处置列数据化）。
     * 转认领关闭时为空（去向为 convertedClaimDocNo）。
     */
    @Column(length = 32)
    private String dispositionCode;

    /** 处置去向留痕（状态要求留去向或操作员填写时记录，如退回目的地；异常必有落点）。 */
    @Column(length = 128)
    private String dispositionDestination;

    /** 转次品时的入账库位（次品区库位）。 */
    @Column
    private Long defectiveLocationId;

    /** 转认领关闭时的认领单号（去向凭证）。 */
    @Column(length = 32)
    private String convertedClaimDocNo;

    @Column(length = 255)
    private String remark;

    @Column
    private Instant closedAt;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public String getTrackingNo() { return trackingNo; }
    public void setTrackingNo(String v) { this.trackingNo = v; }
    public Long getProductId() { return productId; }
    public void setProductId(Long v) { this.productId = v; }
    public int getQty() { return qty; }
    public void setQty(int v) { this.qty = v; }
    public Type getType() { return type; }
    public void setType(Type v) { this.type = v; }
    public String getSourceDocNo() { return sourceDocNo; }
    public void setSourceDocNo(String v) { this.sourceDocNo = v; }
    public Long getLocationId() { return locationId; }
    public void setLocationId(Long v) { this.locationId = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public String getDispositionCode() { return dispositionCode; }
    public void setDispositionCode(String v) { this.dispositionCode = v; }
    public String getDispositionDestination() { return dispositionDestination; }
    public void setDispositionDestination(String v) { this.dispositionDestination = v; }
    public Long getDefectiveLocationId() { return defectiveLocationId; }
    public void setDefectiveLocationId(Long v) { this.defectiveLocationId = v; }
    public String getConvertedClaimDocNo() { return convertedClaimDocNo; }
    public void setConvertedClaimDocNo(String v) { this.convertedClaimDocNo = v; }
    public String getRemark() { return remark; }
    public void setRemark(String v) { this.remark = v; }
    public Instant getClosedAt() { return closedAt; }
    public void setClosedAt(Instant v) { this.closedAt = v; }
}
