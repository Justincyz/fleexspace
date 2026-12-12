package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.billing.domain.GenericFeeRecord;
import com.fleexspace.billing.service.GenericFeeRecordService;
import com.fleexspace.common.api.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * OMP：应收结算 · 业务费用 · 通用费用记录（决策 D0003 / P0012 项三 c /
 * 规格 §7.8，契约 OMP v1.0.24 新增）。头程等未结构化费用独立记账：
 * 创建只记账不扣款，随账单汇集出账时过账（账单面见 BillController）。
 * 权限挂点（权限树实测节点）：创建 = 创建补入费用 OMP-10.1.7；列表/详情
 * = 搜索 OMP-10.1.1；作废 = OMP-10.1.7 或手动调整费用 OMP-10.1.5。
 * 无删除操作——作废即终态（仿公告口径）。过渡期无令牌为系统管理员全通，
 * 与员工责任面同口径。
 */
@RestController
@RequestMapping("/api/omp/generic-fee-records")
public class GenericFeeRecordController {

    private final GenericFeeRecordService service;
    private final OmpActorResolver actorResolver;

    public GenericFeeRecordController(GenericFeeRecordService service, OmpActorResolver actorResolver) {
        this.service = service;
        this.actorResolver = actorResolver;
    }

    public record GenericFeeRecordView(Long id, String docNo, Long customerId, BigDecimal amount,
                                       String currency, String remark, String relatedDocType,
                                       String relatedDocNo, LocalDate businessDate, String status,
                                       Long billId, String createdBy, Instant createdAt, Instant updatedAt,
                                       String voidedBy, Instant voidedAt, String voidReason) {

        static GenericFeeRecordView of(GenericFeeRecord r) {
            return new GenericFeeRecordView(r.getId(), r.getDocNo(), r.getCustomerId(), r.getAmount(),
                    r.getCurrency(), r.getRemark(),
                    r.getRelatedDocType() == null ? null : r.getRelatedDocType().name(),
                    r.getRelatedDocNo(), r.getBusinessDate(), r.getStatus().name(), r.getBillId(),
                    r.getCreatedBy(), r.getCreatedAt(), r.getUpdatedAt(),
                    r.getVoidedBy(), r.getVoidedAt(), r.getVoidReason());
        }
    }

    public record CreateGenericFeeRecordRequest(
            @NotNull(message = "客户不能为空") Long customerId,
            @NotNull(message = "金额不能为空") BigDecimal amount,
            String currency, String remark,
            GenericFeeRecord.RelatedDocType relatedDocType, String relatedDocNo,
            LocalDate businessDate) {
    }

    public record VoidGenericFeeRecordRequest(String reason) {
    }

    @PostMapping
    public ApiResponse<GenericFeeRecordView> create(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody CreateGenericFeeRecordRequest req) {
        OmpActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("OMP-10.1.7"), "无创建补入费用权限");
        return ApiResponse.ok(GenericFeeRecordView.of(service.create(tenantId,
                new GenericFeeRecordService.CreateCommand(req.customerId(), req.amount(), req.currency(),
                        req.remark(), req.relatedDocType(), req.relatedDocNo(), req.businessDate()),
                actor.account())));
    }

    @GetMapping
    public ApiResponse<List<GenericFeeRecordView>> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam Long customerId,
            @RequestParam(required = false) GenericFeeRecord.Status status) {
        OmpActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("OMP-10.1.1"), "无业务费用搜索权限");
        return ApiResponse.ok(service.list(tenantId, customerId, status).stream()
                .map(GenericFeeRecordView::of).toList());
    }

    @GetMapping("/{id}")
    public ApiResponse<GenericFeeRecordView> get(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        OmpActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("OMP-10.1.1"), "无业务费用搜索权限");
        return ApiResponse.ok(GenericFeeRecordView.of(service.get(tenantId, id)));
    }

    @PostMapping("/{id}/void")
    public ApiResponse<GenericFeeRecordView> voidRecord(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id,
            @Valid @RequestBody(required = false) VoidGenericFeeRecordRequest req) {
        OmpActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("OMP-10.1.7") || actor.covers("OMP-10.1.5"),
                "无通用费用作废权限（须创建补入费用或手动调整费用权限）");
        return ApiResponse.ok(GenericFeeRecordView.of(service.voidRecord(
                tenantId, id, req == null ? null : req.reason(), actor.account())));
    }
}
