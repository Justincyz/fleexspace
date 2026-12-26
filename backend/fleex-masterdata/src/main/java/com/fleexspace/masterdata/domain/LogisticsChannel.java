package com.fleexspace.masterdata.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.util.ArrayList;
import java.util.List;

/**
 * 物流渠道（规格 §4.4 Channel，深挖三十四轮补实体面）：绑物流商
 * （carrierCode）、绑仓（warehouseCodes 至少一仓）、绑物流费
 * （freightId，上传面单/无需物流服务可空）。渠道编码是既有计费面
 * （Freight.channelCode / FeeItem.applicableChannels / 订单 channelCode）
 * 的目录真相源；OMS 渠道目录只下发启用渠道。
 */
@Entity
@Table(name = "md_logistics_channel",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "code"}))
public class LogisticsChannel extends BaseEntity {

    public enum Kind {
        /** 物流商渠道（仓库面单/承运商服务） */
        CARRIER,
        /** 上传物流面单（客户自备面单） */
        UPLOAD_LABEL,
        /** 无需物流服务 */
        NO_LOGISTICS
    }

    @Column(nullable = false, length = 64)
    private String code;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(name = "carrier_code", length = 64)
    private String carrierCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Kind kind = Kind.CARRIER;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "md_logistics_channel_warehouse",
            joinColumns = @JoinColumn(name = "channel_id"))
    @Column(name = "warehouse_code", length = 64, nullable = false)
    private List<String> warehouseCodes = new ArrayList<>();

    @Column(name = "freight_id")
    private Long freightId;

    @Column(nullable = false)
    private boolean enabled = true;

    public String getCode() { return code; }
    public void setCode(String v) { this.code = v; }
    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public String getCarrierCode() { return carrierCode; }
    public void setCarrierCode(String v) { this.carrierCode = v; }
    public Kind getKind() { return kind; }
    public void setKind(Kind v) { this.kind = v; }
    public List<String> getWarehouseCodes() { return warehouseCodes; }
    public void setWarehouseCodes(List<String> v) { this.warehouseCodes = v; }
    public Long getFreightId() { return freightId; }
    public void setFreightId(Long v) { this.freightId = v; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean v) { this.enabled = v; }
}
