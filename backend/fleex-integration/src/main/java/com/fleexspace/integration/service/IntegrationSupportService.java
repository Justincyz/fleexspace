package com.fleexspace.integration.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.IntegrationPairing;
import com.fleexspace.integration.repo.IntegrationExceptionRepository;
import com.fleexspace.integration.repo.IntegrationPairingRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 配对中心维护 + 接口异常队列（架构设计 §1.3/§2.7）。 */
@Service
public class IntegrationSupportService {

    private final IntegrationPairingRepository pairingRepository;
    private final IntegrationExceptionRepository exceptionRepository;
    private final AuditService auditService;

    public IntegrationSupportService(IntegrationPairingRepository pairingRepository,
                                     IntegrationExceptionRepository exceptionRepository,
                                     AuditService auditService) {
        this.pairingRepository = pairingRepository;
        this.exceptionRepository = exceptionRepository;
        this.auditService = auditService;
    }

    // ------------------------------------------------------------ 配对

    @Transactional
    public IntegrationPairing upsertPairing(Long tenantId, Long connectionId,
                                            IntegrationPairing.PairingType type, String externalCode,
                                            Long internalRefId, String internalCode, String operator) {
        if (externalCode == null || externalCode.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "配对外部编码不能为空");
        }
        IntegrationPairing pairing = pairingRepository
                .findByTenantIdAndConnectionIdAndPairingTypeAndExternalCode(
                        tenantId, connectionId, type, externalCode.trim())
                .orElseGet(() -> {
                    IntegrationPairing p = new IntegrationPairing();
                    p.setTenantId(tenantId);
                    p.setConnectionId(connectionId);
                    p.setPairingType(type);
                    p.setExternalCode(externalCode.trim());
                    p.setCreatedBy(operator);
                    return p;
                });
        pairing.setInternalRefId(internalRefId);
        pairing.setInternalCode(internalCode);
        pairing.setStatus(IntegrationPairing.Status.ACTIVE);
        pairing.setUpdatedBy(operator);
        return pairingRepository.save(pairing);
    }

    @Transactional(readOnly = true)
    public Optional<IntegrationPairing> findPairing(Long tenantId, Long connectionId,
                                                    IntegrationPairing.PairingType type,
                                                    String externalCode) {
        if (externalCode == null || externalCode.isBlank()) {
            return Optional.empty();
        }
        return pairingRepository.findByTenantIdAndConnectionIdAndPairingTypeAndExternalCode(
                tenantId, connectionId, type, externalCode.trim());
    }

    @Transactional(readOnly = true)
    public List<IntegrationPairing> listPairings(Long tenantId, Long connectionId) {
        return pairingRepository
                .findByTenantIdAndConnectionIdOrderByPairingTypeAscExternalCodeAsc(tenantId, connectionId);
    }

    // ------------------------------------------------------------ 异常队列

    /** 异常落点：绑连接 + 单据/仓库 + 责任人，无主异常不产生（§2.7）。 */
    @Transactional
    public IntegrationExceptionRecord raise(Long tenantId, Long connectionId, Long poolEntryId,
                                            Long warehouseId, IntegrationExceptionRecord.Type type,
                                            String reason, String ownerAccount) {
        reason = truncateReason(reason);
        // 深挖六轮同因去重：调度周期性失败（库存回写/平台同步每轮重试）同键同因
        // OPEN 已存在时复用既有行不刷屏；出清后同因再发可再落（同健康巡检 marker 口径）。
        IntegrationExceptionRecord existing = findOpenDuplicate(tenantId, connectionId,
                poolEntryId, null, warehouseId, type, reason);
        if (existing != null) {
            return existing;
        }
        IntegrationExceptionRecord record = new IntegrationExceptionRecord();
        record.setTenantId(tenantId);
        record.setConnectionId(connectionId);
        record.setPoolEntryId(poolEntryId);
        record.setWarehouseId(warehouseId);
        record.setType(type);
        record.setReason(truncateReason(reason));
        record.setOwnerAccount(ownerAccount);
        record.setCreatedBy(ownerAccount);
        record.setUpdatedBy(ownerAccount);
        return exceptionRepository.save(record);
    }

    /**
     * 独立事务异常登记（D-64-01）：调用方登记后抛错拒绝（如 webhook 验签失败 401）
     * 时，登记不随调用方事务回滚——异常必有落点，拒绝行为不变。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public IntegrationExceptionRecord raiseIndependent(Long tenantId, Long connectionId,
                                                       Long poolEntryId, Long warehouseId,
                                                       IntegrationExceptionRecord.Type type,
                                                       String reason, String ownerAccount) {
        return raise(tenantId, connectionId, poolEntryId, warehouseId, type, reason, ownerAccount);
    }

    /** 深挖三十一轮：预报池异常独立事务登记（outbox 死信围栏回写后落点）。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public IntegrationExceptionRecord raiseForForecastIndependent(
            Long tenantId, Long connectionId, Long forecastPoolEntryId, Long warehouseId,
            IntegrationExceptionRecord.Type type, String reason, String ownerAccount) {
        return raiseForForecast(tenantId, connectionId, forecastPoolEntryId, warehouseId,
                type, reason, ownerAccount);
    }

    /** 预报池异常落点（盘点 A2）：绑连接 + 预报池条目/仓库 + 责任人，与订单池落点分开不混义。 */
    @Transactional
    public IntegrationExceptionRecord raiseForForecast(Long tenantId, Long connectionId,
                                                      Long forecastPoolEntryId, Long warehouseId,
                                                      IntegrationExceptionRecord.Type type,
                                                      String reason, String ownerAccount) {
        reason = truncateReason(reason);
        IntegrationExceptionRecord existing = findOpenDuplicate(tenantId, connectionId,
                null, forecastPoolEntryId, warehouseId, type, reason);
        if (existing != null) {
            return existing;
        }
        IntegrationExceptionRecord record = new IntegrationExceptionRecord();
        record.setTenantId(tenantId);
        record.setConnectionId(connectionId);
        record.setForecastPoolEntryId(forecastPoolEntryId);
        record.setWarehouseId(warehouseId);
        record.setType(type);
        record.setReason(truncateReason(reason));
        record.setOwnerAccount(ownerAccount);
        record.setCreatedBy(ownerAccount);
        record.setUpdatedBy(ownerAccount);
        return exceptionRepository.save(record);
    }

    /** 同键同因 OPEN 查重：连接+类型+订单池/预报池落点+仓库+原因逐项相等才算重复。 */
    private IntegrationExceptionRecord findOpenDuplicate(Long tenantId, Long connectionId,
                                                         Long poolEntryId, Long forecastPoolEntryId,
                                                         Long warehouseId,
                                                         IntegrationExceptionRecord.Type type,
                                                         String reason) {
        String normalized = reason == null ? "" : reason;
        for (IntegrationExceptionRecord e : exceptionRepository
                .findByTenantIdAndConnectionIdAndTypeAndStatus(tenantId, connectionId, type,
                        IntegrationExceptionRecord.Status.OPEN)) {
            if (java.util.Objects.equals(e.getPoolEntryId(), poolEntryId)
                    && java.util.Objects.equals(e.getForecastPoolEntryId(), forecastPoolEntryId)
                    && java.util.Objects.equals(e.getWarehouseId(), warehouseId)
                    && normalized.equals(e.getReason())) {
                return e;
            }
        }
        return null;
    }

    @Transactional
    public IntegrationExceptionRecord resolve(Long tenantId, Long exceptionId, String resolution,
                                              String operator) {
        IntegrationExceptionRecord record = exceptionRepository.findByTenantIdAndId(tenantId, exceptionId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "接口异常不存在: " + exceptionId));
        if (record.getStatus() == IntegrationExceptionRecord.Status.RESOLVED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "接口异常已出清，不可重复出清");
        }
        record.setStatus(IntegrationExceptionRecord.Status.RESOLVED);
        record.setResolvedBy(operator);
        record.setResolvedAt(Instant.now());
        record.setResolution(resolution);
        record.setUpdatedBy(operator);
        record = exceptionRepository.save(record);
        auditService.record(tenantId, "EMPLOYEE", operator, "INTEGRATION_EXCEPTION_RESOLVED",
                "IntegrationException", String.valueOf(exceptionId),
                "type=" + record.getType() + " resolution=" + resolution);
        return record;
    }

    /**
     * 订单池终态出清：池单被运营拒绝后，其名下 OPEN 异常随单出清
     * （异常落点随单据终态关闭，不留无主 OPEN 行；出清口径与 resolve 同源留痕）。
     */
    @Transactional
    public int resolveOpenForPoolEntry(Long tenantId, Long poolEntryId, String resolution,
                                       String operator) {
        List<IntegrationExceptionRecord> open = exceptionRepository
                .findByTenantIdAndPoolEntryIdAndStatus(tenantId, poolEntryId,
                        IntegrationExceptionRecord.Status.OPEN);
        for (IntegrationExceptionRecord record : open) {
            record.setStatus(IntegrationExceptionRecord.Status.RESOLVED);
            record.setResolvedBy(operator);
            record.setResolvedAt(Instant.now());
            record.setResolution(resolution);
            record.setUpdatedBy(operator);
            exceptionRepository.save(record);
        }
        if (!open.isEmpty()) {
            auditService.record(tenantId, "EMPLOYEE", operator, "INTEGRATION_EXCEPTION_RESOLVED",
                    "OrderPoolEntry", String.valueOf(poolEntryId),
                    "随订单池终态出清 " + open.size() + " 条 resolution=" + resolution);
        }
        return open.size();
    }

    /** 预报池终态出清（盘点 A2）：运营拒绝后名下 OPEN 异常随单出清，同订单池口径。 */
    @Transactional
    public int resolveOpenForForecastEntry(Long tenantId, Long forecastPoolEntryId,
                                           String resolution, String operator) {
        List<IntegrationExceptionRecord> open = exceptionRepository
                .findByTenantIdAndForecastPoolEntryIdAndStatus(tenantId, forecastPoolEntryId,
                        IntegrationExceptionRecord.Status.OPEN);
        for (IntegrationExceptionRecord record : open) {
            record.setStatus(IntegrationExceptionRecord.Status.RESOLVED);
            record.setResolvedBy(operator);
            record.setResolvedAt(Instant.now());
            record.setResolution(resolution);
            record.setUpdatedBy(operator);
            exceptionRepository.save(record);
        }
        if (!open.isEmpty()) {
            auditService.record(tenantId, "EMPLOYEE", operator, "INTEGRATION_EXCEPTION_RESOLVED",
                    "ForecastPoolEntry", String.valueOf(forecastPoolEntryId),
                    "随预报池终态出清 " + open.size() + " 条 resolution=" + resolution);
        }
        return open.size();
    }

    @Transactional(readOnly = true)
    public List<IntegrationExceptionRecord> listExceptions(Long tenantId,
                                                           IntegrationExceptionRecord.Status status) {
        return status == null
                ? exceptionRepository.findByTenantIdOrderByIdDesc(tenantId)
                : exceptionRepository.findByTenantIdAndStatusOrderByIdDesc(tenantId, status);
    }

    /** 深挖十二轮：reason 列长 1024，适配器超长错误报文不得让异常落点本身落库失败回滚。 */
    private static String truncateReason(String reason) {
        if (reason == null) {
            return "";
        }
        return reason.length() > 1000 ? reason.substring(0, 1000) : reason;
    }
}
