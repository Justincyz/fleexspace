package com.fleexspace.masterdata.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * 工单（深挖三十六轮立项，承接 §155 登记「工单无实体维持空态」与规格
 * P0003 全局订单工单页签、P0007「次品处理收费走工单」）：客户/运营/仓库
 * 三方围绕一笔事项的处置单——必绑客户（责任落点），可绑仓库与关联单号
 * （物理落点），状态机 OPEN→IN_PROGRESS→WAITING_CUSTOMER→RESOLVED→
 * CLOSED（CANCELLED 为运营取消终态），回复线程见 {@link WorkTicketReply}。
 * 异常必有落点：解决须写结论，终态不可再流转/回复。
 */
@Entity
@Table(name = "md_work_ticket",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "doc_no"}))
public class WorkTicket extends BaseEntity {

    public enum Category { GENERAL, FEE, INVENTORY, LOGISTICS, RETURN, OTHER }
    public enum Priority { LOW, NORMAL, HIGH, URGENT }
    public enum Status { OPEN, IN_PROGRESS, WAITING_CUSTOMER, RESOLVED, CLOSED, CANCELLED }
    public enum Source { OMS, OMP }

    @Column(name = "doc_no", nullable = false, length = 32)
    private String docNo;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "warehouse_id")
    private Long warehouseId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Category category = Category.GENERAL;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Priority priority = Priority.NORMAL;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Status status = Status.OPEN;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private Source source = Source.OMS;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(length = 4000)
    private String description;

    @Column(name = "related_doc_no", length = 64)
    private String relatedDocNo;

    @Column(length = 64)
    private String assignee;

    @Column(length = 4000)
    private String resolution;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    /** 满意度评价（深挖三十七轮）：解决后客户一次评价 1~5 分，定版不可改。 */
    @Column(name = "satisfaction_score")
    private Integer satisfactionScore;

    @Column(name = "satisfaction_comment", length = 1000)
    private String satisfactionComment;

    @Column(name = "rated_at")
    private Instant ratedAt;

    @Column(name = "rated_by", length = 64)
    private String ratedBy;

    public boolean isTerminal() {
        return status == Status.CLOSED || status == Status.CANCELLED;
    }

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public Category getCategory() { return category; }
    public void setCategory(Category v) { this.category = v; }
    public Priority getPriority() { return priority; }
    public void setPriority(Priority v) { this.priority = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public Source getSource() { return source; }
    public void setSource(Source v) { this.source = v; }
    public String getTitle() { return title; }
    public void setTitle(String v) { this.title = v; }
    public String getDescription() { return description; }
    public void setDescription(String v) { this.description = v; }
    public String getRelatedDocNo() { return relatedDocNo; }
    public void setRelatedDocNo(String v) { this.relatedDocNo = v; }
    public String getAssignee() { return assignee; }
    public void setAssignee(String v) { this.assignee = v; }
    public String getResolution() { return resolution; }
    public void setResolution(String v) { this.resolution = v; }
    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant v) { this.resolvedAt = v; }
    public Instant getClosedAt() { return closedAt; }
    public void setClosedAt(Instant v) { this.closedAt = v; }
    public Integer getSatisfactionScore() { return satisfactionScore; }
    public void setSatisfactionScore(Integer v) { this.satisfactionScore = v; }
    public String getSatisfactionComment() { return satisfactionComment; }
    public void setSatisfactionComment(String v) { this.satisfactionComment = v; }
    public Instant getRatedAt() { return ratedAt; }
    public void setRatedAt(Instant v) { this.ratedAt = v; }
    public String getRatedBy() { return ratedBy; }
    public void setRatedBy(String v) { this.ratedBy = v; }
}
