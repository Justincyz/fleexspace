package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 任务中心任务（规格 §9.1 / TC-WP09-015，WP-09）：导出与重新计费一律走任务记录——
 * 两页签同源本表按 type 区分（重新计费任务 / 任务列表）。字段对齐实测列：
 * 任务 ID（id）/ 数据来源 / 状态 / 单据数 / 成功数 / 失败数 / 失败原因 / 时间 / 创建人。
 * 本包执行为同步落记录（任务在调用内完成并定格状态）；文件内容随任务保存供下载
 * （账单导出 xlsx 字节）——异步执行器接入属 WP-10 装配事项，任务口径不变。
 */
@Entity
@Table(name = "bl_async_task")
public class AsyncTask extends BaseEntity {

    public enum Type { BILL_EXPORT, RECALCULATION }

    public enum Status { SUCCESS, FAILED }

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Type type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private Status status;

    /** 数据来源（如「账单导出」「费用单重新计费」+ 关联单号）。 */
    @Column(length = 128)
    private String dataSource;

    @Column(nullable = false)
    private int docCount;

    @Column(nullable = false)
    private int successCount;

    @Column(nullable = false)
    private int failureCount;

    /** 失败原因（失败任务必须可查，TC-WP09-006/015；如「未找到对应的方案」）。 */
    @Column(length = 512)
    private String failureReason;

    @Column(length = 128)
    private String fileName;

    /**
     * 导出文件字节落 bytea（总控裁定 2026-12-07：以迁移 V20261206190036 的 bytea 为准）。
     * 不用 @Lob——@Lob byte[] 在 Hibernate 6 + PG 下期望 oid 大对象（Types#BLOB），
     * 与 bytea 列（Types#BINARY）在 ddl-auto=validate 时口径冲突；显式 BINARY 映射
     * 与迁移实建的 bytea 列一致，读写语义不变（仍为整段字节存取）。
     */
    @JdbcTypeCode(SqlTypes.BINARY)
    @Column
    private byte[] fileContent;

    public Type getType() { return type; }
    public void setType(Type v) { this.type = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public String getDataSource() { return dataSource; }
    public void setDataSource(String v) { this.dataSource = v; }
    public int getDocCount() { return docCount; }
    public void setDocCount(int v) { this.docCount = v; }
    public int getSuccessCount() { return successCount; }
    public void setSuccessCount(int v) { this.successCount = v; }
    public int getFailureCount() { return failureCount; }
    public void setFailureCount(int v) { this.failureCount = v; }
    public String getFailureReason() { return failureReason; }
    public void setFailureReason(String v) { this.failureReason = v; }
    public String getFileName() { return fileName; }
    public void setFileName(String v) { this.fileName = v; }
    public byte[] getFileContent() { return fileContent; }
    public void setFileContent(byte[] v) { this.fileContent = v; }
}
