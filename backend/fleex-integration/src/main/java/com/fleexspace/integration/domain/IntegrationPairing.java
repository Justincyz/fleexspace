package com.fleexspace.integration.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * 配对中心（架构设计 §1.3：一等公民）：仓库配对、渠道配对、SKU 配对三件套，
 * 配对不上推单即结构化报错。适配器只查配对、不自带映射逻辑。
 *
 * <p>SKU 映射演进预留（§3.7）：mappingType 带 1:1/组合/拆分类型位 + 生效期，
 * 一期只实现 ONE_TO_ONE，结构容纳演进；组合装库存扣减是未来功能。
 */
@Entity
@Table(name = "int_pairing",
        uniqueConstraints = @UniqueConstraint(name = "uq_int_pairing_external",
                columnNames = {"tenant_id", "connection_id", "pairing_type", "external_code"}))
public class IntegrationPairing extends BaseEntity {

    public enum PairingType { WAREHOUSE, CHANNEL, SKU }

    /** 映射类型位（§3.7）：一期仅 ONE_TO_ONE 生效，其余登记结构位。 */
    public enum MappingType { ONE_TO_ONE, COMBO, SPLIT }

    public enum Status {
        ACTIVE,
        /** 自动建档待审核（定案②：未知 SKU 建档挂起，审核通过后转 ACTIVE） */
        PENDING_REVIEW,
        DISABLED
    }

    @Column(name = "connection_id", nullable = false)
    private Long connectionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "pairing_type", nullable = false, length = 16)
    private PairingType pairingType;

    /** 对方标识（ERP 仓码/渠道码/SKU）。 */
    @Column(name = "external_code", nullable = false, length = 128)
    private String externalCode;

    /** 我方对象 ID（仓库/产品；渠道配对为 null，internalCode 承载渠道编码）。 */
    @Column(name = "internal_ref_id")
    private Long internalRefId;

    /** 我方编码（仓库 code/渠道 code/系统 SKU）。 */
    @Column(name = "internal_code", length = 128)
    private String internalCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "mapping_type", nullable = false, length = 16)
    private MappingType mappingType = MappingType.ONE_TO_ONE;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Status status = Status.ACTIVE;

    @Column(name = "effective_from")
    private Instant effectiveFrom;

    @Column(name = "effective_to")
    private Instant effectiveTo;

    public Long getConnectionId() { return connectionId; }
    public void setConnectionId(Long v) { this.connectionId = v; }
    public PairingType getPairingType() { return pairingType; }
    public void setPairingType(PairingType v) { this.pairingType = v; }
    public String getExternalCode() { return externalCode; }
    public void setExternalCode(String v) { this.externalCode = v; }
    public Long getInternalRefId() { return internalRefId; }
    public void setInternalRefId(Long v) { this.internalRefId = v; }
    public String getInternalCode() { return internalCode; }
    public void setInternalCode(String v) { this.internalCode = v; }
    public MappingType getMappingType() { return mappingType; }
    public void setMappingType(MappingType v) { this.mappingType = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public Instant getEffectiveFrom() { return effectiveFrom; }
    public void setEffectiveFrom(Instant v) { this.effectiveFrom = v; }
    public Instant getEffectiveTo() { return effectiveTo; }
    public void setEffectiveTo(Instant v) { this.effectiveTo = v; }
}
