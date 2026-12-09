package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.BoxType;
import com.fleexspace.masterdata.service.BoxTypeService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/**
 * OMS：箱型主数据（TC-WP02-008，主数据 REST 面补齐包，契约 OMS v1.0.13）——
 * 此前 BoxTypeService 服务层完整但无任何控制器（B9 缺口②）。箱型是客户自有主数据
 * （服务层审计主体 OMS_ACCOUNT），归 OMS 客户面：建 / 改 / 删 / 列表全动作。
 * 条码客户内唯一（撞码回 409 DUPLICATE_CODE 原文）；被入库单引用删除回 400 拦截原文。
 * 按 id 的改/删先过客户范围守卫：箱型不属该客户回 404，不泄露存在性。
 */
@RestController
@RequestMapping("/api/oms/box-types")
public class OmsBoxTypeController {

    private final BoxTypeService boxTypeService;

    public OmsBoxTypeController(BoxTypeService boxTypeService) {
        this.boxTypeService = boxTypeService;
    }

    public record CreateBoxTypeRequest(@NotBlank(message = "箱型条码不能为空") String barcode, @NotBlank(message = "箱型名称不能为空") String name,
                                       BigDecimal lengthCm, BigDecimal widthCm, BigDecimal heightCm,
                                       BigDecimal weightKg) {
    }

    public record UpdateBoxTypeRequest(String barcode, String name,
                                       BigDecimal lengthCm, BigDecimal widthCm, BigDecimal heightCm,
                                       BigDecimal weightKg) {
    }

    @PostMapping
    public ApiResponse<BoxType> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                       @RequestParam Long customerId,
                                       @RequestParam String account,
                                       @Valid @RequestBody CreateBoxTypeRequest req) {
        return ApiResponse.ok(boxTypeService.createBoxType(tenantId, customerId, req.barcode(), req.name(),
                req.lengthCm(), req.widthCm(), req.heightCm(), req.weightKg(), account));
    }

    @GetMapping
    public ApiResponse<List<BoxType>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                           @RequestParam Long customerId) {
        return ApiResponse.ok(boxTypeService.listByCustomer(tenantId, customerId));
    }

    /** 更新箱型：改条码撞同客户已有条码回 409（服务层与建同口径）。 */
    @PutMapping("/{id}")
    public ApiResponse<BoxType> update(@RequestHeader("X-Tenant-Id") Long tenantId,
                                       @PathVariable Long id,
                                       @RequestParam Long customerId,
                                       @RequestParam String account,
                                       @Valid @RequestBody UpdateBoxTypeRequest req) {
        assertScope(tenantId, customerId, id);
        return ApiResponse.ok(boxTypeService.updateBoxType(tenantId, id, req.barcode(), req.name(),
                req.lengthCm(), req.widthCm(), req.heightCm(), req.weightKg(), account));
    }

    /** 删除箱型：被入库单引用回 400 拦截原文（服务层 SPI 口径）。 */
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@RequestHeader("X-Tenant-Id") Long tenantId,
                                    @PathVariable Long id,
                                    @RequestParam Long customerId,
                                    @RequestParam String account) {
        assertScope(tenantId, customerId, id);
        boxTypeService.deleteBoxType(tenantId, id, account);
        return ApiResponse.ok(null);
    }

    private void assertScope(Long tenantId, Long customerId, Long boxTypeId) {
        BoxType box = boxTypeService.getBoxType(tenantId, boxTypeId);
        if (!box.getCustomerId().equals(customerId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "箱型不存在: " + boxTypeId);
        }
    }
}
