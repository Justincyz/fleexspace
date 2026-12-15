package com.fleexspace.integration.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 平台同步运行记录（水位对账骨架）：订单拉取/库存回写/发货确认
 * 每次运行落一行——水位区间、计数、结果与错误明示；漂移差异
 * 只登记不自动抹平（架构设计 §2.8 对账口径）。
 */
@Entity
@Table(name = "int_platform_sync_run")
public class PlatformSyncRun extends BaseEntity {

    public enum RunType { ORDER_PULL, INVENTORY_PUSH, FULFILLMENT_CONFIRM, WEBHOOK }
    public enum Status { RUNNING, SUCCEEDED, PARTIAL, FAILED, SKIPPED }

    @Column(name = "platform_connection_id", nullable = false)
    private Long platformConnectionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "run_type", nullable = false, length = 24)
    private RunType runType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.RUNNING;

    @Column(name = "watermark_from")
    private Instant watermarkFrom;

    @Column(name = "watermark_to")
    private Instant watermarkTo;

    @Column(nullable = false)
    private int fetched = 0;

    @Column(nullable = false)
    private int accepted = 0;

    @Column(nullable = false)
    private int duplicates = 0;

    @Column(nullable = false)
    private int held = 0;

    @Column(nullable = false)
    private int rejected = 0;

    @Column(nullable = false)
    private int excluded = 0;

    @Column(name = "error_message", length = 1024)
    private String errorMessage;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt = Instant.now();

    @Column(name = "finished_at")
    private Instant finishedAt;

    public Long getPlatformConnectionId() { return platformConnectionId; }
    public void setPlatformConnectionId(Long v) { this.platformConnectionId = v; }
    public RunType getRunType() { return runType; }
    public void setRunType(RunType v) { this.runType = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public Instant getWatermarkFrom() { return watermarkFrom; }
    public void setWatermarkFrom(Instant v) { this.watermarkFrom = v; }
    public Instant getWatermarkTo() { return watermarkTo; }
    public void setWatermarkTo(Instant v) { this.watermarkTo = v; }
    public int getFetched() { return fetched; }
    public void setFetched(int v) { this.fetched = v; }
    public int getAccepted() { return accepted; }
    public void setAccepted(int v) { this.accepted = v; }
    public int getDuplicates() { return duplicates; }
    public void setDuplicates(int v) { this.duplicates = v; }
    public int getHeld() { return held; }
    public void setHeld(int v) { this.held = v; }
    public int getRejected() { return rejected; }
    public void setRejected(int v) { this.rejected = v; }
    public int getExcluded() { return excluded; }
    public void setExcluded(int v) { this.excluded = v; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String v) { this.errorMessage = v; }
    public Instant getStartedAt() { return startedAt; }
    public void setStartedAt(Instant v) { this.startedAt = v; }
    public Instant getFinishedAt() { return finishedAt; }
    public void setFinishedAt(Instant v) { this.finishedAt = v; }
}
