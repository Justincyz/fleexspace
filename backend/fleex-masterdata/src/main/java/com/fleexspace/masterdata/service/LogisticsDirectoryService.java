package com.fleexspace.masterdata.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.LogisticsCarrier;
import com.fleexspace.masterdata.domain.LogisticsChannel;
import com.fleexspace.masterdata.repo.LogisticsCarrierRepository;
import com.fleexspace.masterdata.repo.LogisticsChannelRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 物流商/渠道目录（深挖三十四轮，frontend §125 real 假成功余面补面）：
 * 此前两面恒演示数据、无实体无端点。编码租户内唯一（撞码 DUPLICATE_CODE
 * 不落库撞约束）；渠道至少绑一仓且仓库编码须真实存在、物流商渠道须绑
 * 已登记物流商；无删除面，停用即下线（OMS 目录只下发启用渠道）。
 * freightId 存在性由 API 层以物流费服务校验（跨模块不反向依赖计费）。
 */
@Service
public class LogisticsDirectoryService {

    private final LogisticsCarrierRepository carrierRepository;
    private final LogisticsChannelRepository channelRepository;
    private final WarehouseRepository warehouseRepository;
    private final AuditService auditService;

    public LogisticsDirectoryService(LogisticsCarrierRepository carrierRepository,
                                     LogisticsChannelRepository channelRepository,
                                     WarehouseRepository warehouseRepository,
                                     AuditService auditService) {
        this.carrierRepository = carrierRepository;
        this.channelRepository = channelRepository;
        this.warehouseRepository = warehouseRepository;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<LogisticsCarrier> listCarriers(Long tenantId) {
        return carrierRepository.findByTenantIdOrderByIdAsc(tenantId);
    }

    @Transactional
    public LogisticsCarrier createCarrier(Long tenantId, String code, String name,
                                          LogisticsCarrier.Kind kind, Boolean enabled,
                                          String operator) {
        String c = requireText(code, "物流商编码不能为空");
        String n = requireText(name, "物流商名称不能为空");
        if (carrierRepository.existsByTenantIdAndCode(tenantId, c)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "物流商编码已存在: " + c);
        }
        LogisticsCarrier carrier = new LogisticsCarrier();
        carrier.setTenantId(tenantId);
        carrier.setCode(c);
        carrier.setName(n);
        carrier.setKind(kind == null ? LogisticsCarrier.Kind.CUSTOM : kind);
        carrier.setEnabled(enabled == null || enabled);
        carrier.setCreatedBy(operator);
        carrier.setUpdatedBy(operator);
        LogisticsCarrier saved = carrierRepository.save(carrier);
        auditService.record(tenantId, "OMP_ACCOUNT", operator, "LOGISTICS_CARRIER_CREATED",
                "LogisticsCarrier", String.valueOf(saved.getId()), "code=" + c);
        return saved;
    }

    /** 更新：null 维度不变（编码不可改，与渠道/店铺编码口径一致）。 */
    @Transactional
    public LogisticsCarrier updateCarrier(Long tenantId, Long id, String name,
                                          LogisticsCarrier.Kind kind, Boolean enabled,
                                          String operator) {
        LogisticsCarrier carrier = carrierRepository.findByTenantIdAndId(tenantId, id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "物流商不存在: " + id));
        if (name != null) {
            carrier.setName(requireText(name, "物流商名称不能为空"));
        }
        if (kind != null) {
            carrier.setKind(kind);
        }
        if (enabled != null) {
            carrier.setEnabled(enabled);
        }
        carrier.setUpdatedBy(operator);
        LogisticsCarrier saved = carrierRepository.save(carrier);
        auditService.record(tenantId, "OMP_ACCOUNT", operator, "LOGISTICS_CARRIER_UPDATED",
                "LogisticsCarrier", String.valueOf(saved.getId()), "code=" + saved.getCode());
        return saved;
    }

    @Transactional(readOnly = true)
    public List<LogisticsChannel> listChannels(Long tenantId) {
        return channelRepository.findByTenantIdOrderByIdAsc(tenantId);
    }

    /** OMS 渠道目录：只下发启用渠道，可按仓库编码收窄（改渠道重提真实目录）。 */
    @Transactional(readOnly = true)
    public List<LogisticsChannel> catalogForOms(Long tenantId, String warehouseCode) {
        List<LogisticsChannel> enabled =
                channelRepository.findByTenantIdAndEnabledTrueOrderByIdAsc(tenantId);
        if (warehouseCode == null || warehouseCode.isBlank()) {
            return enabled;
        }
        String wh = warehouseCode.trim();
        return enabled.stream()
                .filter(ch -> ch.getWarehouseCodes().contains(wh))
                .toList();
    }

    @Transactional
    public LogisticsChannel createChannel(Long tenantId, String code, String name,
                                          String carrierCode, LogisticsChannel.Kind kind,
                                          List<String> warehouseCodes, Long freightId,
                                          Boolean enabled, String operator) {
        String c = requireText(code, "渠道编码不能为空");
        if (channelRepository.existsByTenantIdAndCode(tenantId, c)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "渠道编码已存在: " + c);
        }
        LogisticsChannel channel = new LogisticsChannel();
        channel.setTenantId(tenantId);
        channel.setCode(c);
        applyChannelFields(tenantId, channel, name, carrierCode, kind, warehouseCodes,
                freightId, enabled, true);
        channel.setCreatedBy(operator);
        channel.setUpdatedBy(operator);
        LogisticsChannel saved = channelRepository.save(channel);
        auditService.record(tenantId, "OMP_ACCOUNT", operator, "LOGISTICS_CHANNEL_CREATED",
                "LogisticsChannel", String.valueOf(saved.getId()), "code=" + c);
        return saved;
    }

    /** 更新：null 维度不变；warehouseCodes 非 null 时整体替换并复检。 */
    @Transactional
    public LogisticsChannel updateChannel(Long tenantId, Long id, String name,
                                          String carrierCode, LogisticsChannel.Kind kind,
                                          List<String> warehouseCodes, Long freightId,
                                          Boolean clearFreight, Boolean enabled,
                                          String operator) {
        LogisticsChannel channel = channelRepository.findByTenantIdAndId(tenantId, id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "物流渠道不存在: " + id));
        applyChannelFields(tenantId, channel, name, carrierCode, kind, warehouseCodes,
                freightId, enabled, false);
        if (Boolean.TRUE.equals(clearFreight)) {
            channel.setFreightId(null);
        }
        channel.setUpdatedBy(operator);
        LogisticsChannel saved = channelRepository.save(channel);
        auditService.record(tenantId, "OMP_ACCOUNT", operator, "LOGISTICS_CHANNEL_UPDATED",
                "LogisticsChannel", String.valueOf(saved.getId()), "code=" + saved.getCode());
        return saved;
    }

    private void applyChannelFields(Long tenantId, LogisticsChannel channel, String name,
                                    String carrierCode, LogisticsChannel.Kind kind,
                                    List<String> warehouseCodes, Long freightId,
                                    Boolean enabled, boolean creating) {
        if (creating || name != null) {
            channel.setName(requireText(name, "渠道名称不能为空"));
        }
        if (kind != null) {
            channel.setKind(kind);
        }
        if (creating || carrierCode != null) {
            channel.setCarrierCode(carrierCode == null || carrierCode.isBlank()
                    ? null : carrierCode.trim());
        }
        if (channel.getKind() == LogisticsChannel.Kind.CARRIER) {
            if (channel.getCarrierCode() == null) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "物流商渠道须绑定物流商");
            }
            if (carrierRepository.findByTenantIdAndCode(tenantId, channel.getCarrierCode())
                    .isEmpty()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "物流商不存在: " + channel.getCarrierCode());
            }
        }
        if (creating || warehouseCodes != null) {
            channel.setWarehouseCodes(validateWarehouses(tenantId, warehouseCodes));
        }
        if (freightId != null) {
            channel.setFreightId(freightId);
        }
        if (enabled != null) {
            channel.setEnabled(enabled);
        }
    }

    private List<String> validateWarehouses(Long tenantId, List<String> warehouseCodes) {
        if (warehouseCodes == null || warehouseCodes.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "渠道至少绑定一个仓库");
        }
        List<String> codes = new ArrayList<>(new LinkedHashSet<>(
                warehouseCodes.stream()
                        .map(w -> w == null ? "" : w.trim())
                        .filter(w -> !w.isEmpty())
                        .toList()));
        if (codes.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "渠道至少绑定一个仓库");
        }
        for (String code : codes) {
            if (warehouseRepository.findByTenantIdAndCode(tenantId, code).isEmpty()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "仓库不存在: " + code);
            }
        }
        return codes;
    }

    private static String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, message);
        }
        return value.trim();
    }
}
