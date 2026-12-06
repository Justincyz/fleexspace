package com.fleexspace.masterdata.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/** 业务编码序列计数器（如客户代码 5PAE001 的序号部分），按租户 + 序列名独立递增。 */
@Entity
@Table(name = "md_sequence_counter",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "seq_name"}))
public class SequenceCounter {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "tenant_id", nullable = false)
    private Long tenantId;

    @Column(name = "seq_name", nullable = false, length = 32)
    private String seqName;

    @Column(name = "current_value", nullable = false)
    private long currentValue = 0;

    public Long getId() { return id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getSeqName() { return seqName; }
    public void setSeqName(String seqName) { this.seqName = seqName; }
    public long getCurrentValue() { return currentValue; }
    public void setCurrentValue(long currentValue) { this.currentValue = currentValue; }
}
