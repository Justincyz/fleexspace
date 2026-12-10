package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.ExceptionParcel;
import com.fleexspace.inbound.domain.ExceptionParcelAction;
import com.fleexspace.inbound.repo.ExceptionParcelActionRepository;
import com.fleexspace.inbound.repo.ExceptionParcelRepository;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.service.OmsAccountService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * OMS 异常件只读可见面（规格 §10.1「异常件（破损/缺货）」行：落点 = 异常区库位，
 * 队列 = WMS 异常件队列 + OMS 可见，出清路径 = 确认异常处置 / 移除异常恢复）。
 *
 * <p>范围口径：§10.1 三行中认领（入库认领列表双端）与收货差异（差异待确认队列
 * OMS+OMP）在 OMS 已有各自的双端面，本服务只补现场登记异常件（ExceptionParcel）
 * 缺失的 OMS 可见腿。客户范围由登录账号归属决定（OmsAccountService.getAccount，
 * 与 OMS 入库列表同口径）——不接受客户端自报 customerId 扩权；无主件
 * （customerId 为空）不对任何客户可见（其出清走认领链）。</p>
 *
 * <p>呈现口径与 WMS 面一致：列表行复用 ExceptionParcelService.QueueItem 同一归一
 * 映射（类型/状态/责任队列/落点库位 id + 编码），物理落点不得为空（登记时落点
 * 必填、移入异常区时落点转系统虚拟库位，行上恒有落点）。本服务只有读方法：
 * 处置/认领/销毁等写动作仍走 WMS/OMP 既有链，OMS 面不提供任何写入口。</p>
 */
@Service
public class ExceptionParcelQueryService {

    /** 分页响应（与 InboundOrderPage 同形）：items 为本页队列行，total 为同口径总数。 */
    public record ExceptionParcelPage(List<ExceptionParcelService.QueueItem> items, long total,
                                      int page, int size) {
    }

    /**
     * OMS 异常件详情：单据本体 + 当前落点编码 + 转次品入账落点编码（有才回）+ 全部
     * 处置留痕（ExceptionParcelAction，id 升序——谁/何时/动作/状态迁移/细节）。
     */
    public record ExceptionParcelCustomerDetail(ExceptionParcel parcel, String locationCode,
                                                String defectiveLocationCode,
                                                List<ExceptionParcelAction> actions) {
    }

    private final ExceptionParcelRepository parcelRepository;
    private final ExceptionParcelActionRepository actionRepository;
    private final LocationRepository locationRepository;
    private final OmsAccountService omsAccountService;

    public ExceptionParcelQueryService(ExceptionParcelRepository parcelRepository,
                                       ExceptionParcelActionRepository actionRepository,
                                       LocationRepository locationRepository,
                                       OmsAccountService omsAccountService) {
        this.parcelRepository = parcelRepository;
        this.actionRepository = actionRepository;
        this.locationRepository = locationRepository;
        this.omsAccountService = omsAccountService;
    }

    /**
     * OMS 异常件列表（客户维度，契约 OMS v1.0.16 新增）：账号定归属客户，客户只能见
     * 自己的异常件；status（来源实体状态原文）/ type（归一类型，与 WMS 队列同值）/
     * warehouseId 可选筛选，创建时间窗 [createdFrom, createdTo] 双闭（未给一端哨兵
     * 收口，from 晚于 to 直接拒绝不静默）；分页口径与 OMS 入库列表一致（page 0 起、
     * size 1~200，非法直接拒绝）。按 id 降序，只回队列行（单头），行级走详情端点。
     */
    @Transactional(readOnly = true)
    public ExceptionParcelPage pageForCustomer(Long tenantId, String account, ExceptionParcel.Status status,
                                               ExceptionParcel.Type type, Long warehouseId,
                                               Instant createdFrom, Instant createdTo, int page, int size) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        if (page < 0 || size < 1 || size > 200) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "分页参数非法：page 须 ≥ 0、size 须在 1~200 之间（收到 page=" + page + ", size=" + size + "）");
        }
        if (createdFrom != null && createdTo != null && createdFrom.isAfter(createdTo)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "创建时间窗非法：createdFrom 须不晚于 createdTo（收到 from=" + createdFrom
                            + ", to=" + createdTo + "）");
        }
        Instant fromBound = createdFrom == null ? Instant.EPOCH : createdFrom;
        Instant toBound = createdTo == null ? Instant.parse("9999-12-31T23:59:59Z") : createdTo;
        Page<ExceptionParcel> result = parcelRepository.pageForCustomer(
                tenantId, acc.getCustomerId(), status, type, warehouseId,
                fromBound, toBound, PageRequest.of(page, size));
        List<ExceptionParcelService.QueueItem> items = result.getContent().stream()
                .map(p -> ExceptionParcelService.queueItemOf(p, locationCode(tenantId, p.getLocationId())))
                .toList();
        return new ExceptionParcelPage(items, result.getTotalElements(), page, size);
    }

    /**
     * OMS 异常件详情（客户维度，契约 OMS v1.0.16 新增）：范围守卫与列表同口径
     * （账号定归属客户）；异常件不存在、属他人客户、或为无主件，一律按不存在处理
     * （NOT_FOUND，不泄露存在性——与 OMS 入库详情同口径）。回单据本体 + 落点编码
     * + 全部处置留痕。
     */
    @Transactional(readOnly = true)
    public ExceptionParcelCustomerDetail getDetailForCustomer(Long tenantId, String account, Long parcelId) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        ExceptionParcel parcel = parcelRepository.findByTenantIdAndId(tenantId, parcelId)
                .filter(p -> acc.getCustomerId().equals(p.getCustomerId()))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "异常件不存在: " + parcelId));
        return new ExceptionParcelCustomerDetail(parcel,
                locationCode(tenantId, parcel.getLocationId()),
                parcel.getDefectiveLocationId() == null
                        ? null : locationCode(tenantId, parcel.getDefectiveLocationId()),
                actionRepository.findByTenantIdAndParcelIdOrderByIdAsc(tenantId, parcelId));
    }

    private String locationCode(Long tenantId, Long locationId) {
        if (locationId == null) {
            return null;
        }
        return locationRepository.findByTenantIdAndId(tenantId, locationId)
                .map(com.fleexspace.masterdata.domain.Location::getCode).orElse(null);
    }
}
