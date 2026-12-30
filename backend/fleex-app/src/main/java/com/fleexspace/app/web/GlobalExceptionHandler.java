package com.fleexspace.app.web;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.integration.canonical.PlatformCanonical;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** 三端统一异常转响应：业务异常 → ApiResponse + 语义化 HTTP 状态。 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Void>> handleBiz(BizException ex) {
        HttpStatus status = switch (ex.errorCode()) {
            case AUTH_FAILED, SESSION_INVALID -> HttpStatus.UNAUTHORIZED;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND, ACCOUNT_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case DUPLICATE_CODE, ILLEGAL_STATE_TRANSITION, EMPLOYEE_DISABLE_BLOCKED -> HttpStatus.CONFLICT;
            case ACCOUNT_DISABLED, ACCOUNT_PENDING_ACTIVATION -> HttpStatus.FORBIDDEN;
            case RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS;
            default -> HttpStatus.BAD_REQUEST;
        };
        return ResponseEntity.status(status)
                .body(ApiResponse.error(ex.errorCode().code(), ex.getMessage()));
    }

    /** 平台应用凭证未配置（D0017 B2）：明示业务错误，不漏 500（begin-authorization 等入口）。 */
    @ExceptionHandler(PlatformCanonical.PlatformNotConfiguredException.class)
    public ResponseEntity<ApiResponse<Void>> handlePlatformNotConfigured(
            PlatformCanonical.PlatformNotConfiguredException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(ErrorCode.PLATFORM_NOT_CONFIGURED.code(), ex.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException ex) {
        String msg = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(e -> e.getField() + ": " + e.getDefaultMessage())
                .orElse(ErrorCode.VALIDATION_FAILED.defaultMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(ErrorCode.VALIDATION_FAILED.code(), msg));
    }

    /** 缺必填请求头（如 X-Tenant-Id）：统一结构，不得漏出 Spring 默认错误体（实测缺口，2026-12-05 冒烟发现）。 */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingHeader(MissingRequestHeaderException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(ErrorCode.VALIDATION_FAILED.code(),
                        "缺少必填请求头: " + ex.getHeaderName()));
    }

    /**
     * 缺必填查询/表单参数（O-21-01 收口）：统一信封，不得漏出 Spring 原生错误体
     * （timestamp/status/error/path）。文案口径与缺请求头一致，明示参数名。
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingParam(MissingServletRequestParameterException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(ErrorCode.VALIDATION_FAILED.code(),
                        "缺少必填参数: " + ex.getParameterName()));
    }

    /**
     * 参数级约束违反（@Validated 控制器上的 @NotBlank/@NotNull 参数，如到仓扫描 barcode）：
     * 统一信封，明示参数名与原因，口径与请求体字段校验一致。
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleConstraintViolation(ConstraintViolationException ex) {
        String msg = ex.getConstraintViolations().stream()
                .findFirst()
                .map(GlobalExceptionHandler::violationMessage)
                .orElse(ErrorCode.VALIDATION_FAILED.defaultMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(ErrorCode.VALIDATION_FAILED.code(), msg));
    }

    /** multipart 容器上限超限（公告附件）：统一信封，文案与服务层实际字节校验一致。 */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleMaxUploadSize(MaxUploadSizeExceededException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(ErrorCode.VALIDATION_FAILED.code(), "附件大小超过上限 10MB"));
    }

    private static String violationMessage(ConstraintViolation<?> v) {
        String path = v.getPropertyPath().toString();
        int dot = path.lastIndexOf('.');
        String leaf = dot >= 0 ? path.substring(dot + 1) : path;
        return leaf + ": " + v.getMessage();
    }

    /**
     * DB 完整性约束兜底翻译（第十九支完整性兜底服务层配合包）：六条 DB 约束均有服务层
     * 前置校验为第一道防线，本层承接并发竞态残窗等漏网撞库——按约束名映射为业务原文，
     * 一律不回 500、不向前端泄露 SQL/约束名等底层细节；未知约束回通用校验文案。
     * 约束名提取：优先 Hibernate ConstraintViolationException#getConstraintName，
     * 其次在异常链消息中检索已知约束名（PG 驱动原文含约束名）。
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        IntegrityTranslation t = translateIntegrity(constraintNameOf(ex));
        return ResponseEntity.status(t.status())
                .body(ApiResponse.error(t.errorCode().code(), t.message()));
    }

    private record IntegrityTranslation(HttpStatus status, ErrorCode errorCode, String message) {
    }

    private static IntegrityTranslation translateIntegrity(String constraintName) {
        if (constraintName != null) {
            switch (constraintName) {
                case "uq_bl_pricing_plan_code":
                    return new IntegrityTranslation(HttpStatus.CONFLICT, ErrorCode.DUPLICATE_CODE,
                            "方案编码在该租户内已存在（同租户内方案编码须唯一）");
                case "uq_bl_plan_rent_table_plan_type":
                    return new IntegrityTranslation(HttpStatus.CONFLICT, ErrorCode.DUPLICATE_CODE,
                            "同方案同库存类型的仓租表已存在，请刷新后重试");
                case "uq_bl_plan_rent_tier_table_from":
                    return new IntegrityTranslation(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                            "仓租表库龄档起始天数重复（同表内各档起始天数须唯一）");
                case "uq_bl_freight_band_owner_zone_end":
                    return new IntegrityTranslation(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                            "重量段段界重复（同分区内段末重量须唯一）");
                case "uq_bl_surcharge_province_rate_surcharge_province":
                    return new IntegrityTranslation(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                            "附加费省州费率省份重复（同一附加费下同省州只允许一行费率）");
                case "uq_platform_employee_customer_binding_customer":
                    return new IntegrityTranslation(HttpStatus.CONFLICT, ErrorCode.DUPLICATE_CODE,
                            "该客户已绑定负责员工，请刷新后重试");
                case "ck_inv_stocktake_line_counted_qty_nonneg":
                    return new IntegrityTranslation(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                            "实盘数不得为负");
                default:
                    break;
            }
            // 深挖五十七轮：主数据/账号面唯一约束并发撞库同服务层查重口径
            // （DUPLICATE_CODE 409 明示），不再回通用 400 与串行口径不一致。
            String duplicateMessage = DUPLICATE_CONSTRAINT_MESSAGES.get(constraintName);
            if (duplicateMessage != null) {
                return new IntegrityTranslation(HttpStatus.CONFLICT, ErrorCode.DUPLICATE_CODE,
                        duplicateMessage);
            }
        }
        return new IntegrityTranslation(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                "数据完整性校验未通过，请检查输入后重试");
    }

    /** 深挖五十七轮：用户面唯一约束 → 与服务层查重一致的业务文案（约束名与迁移逐字对应）。 */
    private static final java.util.Map<String, String> DUPLICATE_CONSTRAINT_MESSAGES = java.util.Map.ofEntries(
            java.util.Map.entry("uq_md_warehouse_tenant_code", "仓库编码已存在，请刷新后重试"),
            java.util.Map.entry("uq_md_zone_tenant_warehouse_code", "库区编码在该仓库内已存在，请刷新后重试"),
            java.util.Map.entry("uq_md_location_tenant_zone_code", "库位编码在该库区内已存在，请刷新后重试"),
            java.util.Map.entry("uq_md_product_tenant_customer_sku", "SKU 在该客户内已存在，请刷新后重试"),
            java.util.Map.entry("uq_md_box_type_tenant_customer_barcode", "箱条码在该客户内已存在，请刷新后重试"),
            java.util.Map.entry("uq_md_customer_tenant_code", "客户代码已存在，请刷新后重试"),
            java.util.Map.entry("uq_md_customer_tenant_admin_account", "OMS 管理员账号已存在，请刷新后重试"),
            java.util.Map.entry("uq_md_logistics_carrier_code", "物流商编码已存在，请刷新后重试"),
            java.util.Map.entry("uq_md_logistics_channel_code", "渠道编码已存在，请刷新后重试"),
            java.util.Map.entry("uq_platform_employee_tenant_account", "员工账号已存在，请刷新后重试"),
            java.util.Map.entry("uq_platform_role_tenant_name", "角色名已存在，请刷新后重试"),
            java.util.Map.entry("uq_oms_account_tenant_account", "OMS 账号已存在，请刷新后重试"),
            java.util.Map.entry("uq_oms_role_tenant_customer_name", "角色名在该客户内已存在，请刷新后重试"),
            java.util.Map.entry("uq_platform_tenant_code", "租户编码已存在，请刷新后重试"),
            java.util.Map.entry("uq_platform_source_platform_tenant_code", "来源代码已存在，请刷新后重试"),
            java.util.Map.entry("uq_in_disposition_state_code", "处置状态代码已存在，请刷新后重试"),
            java.util.Map.entry("uq_int_platform_conn_shop", "该店铺已登记，请刷新后重试"),
            java.util.Map.entry("uq_platform_store_tenant_customer_source_shop", "该店铺已登记，请刷新后重试"));

    /** 已知约束名全集，供异常链消息检索回退（深挖五十七轮并入上表键集）。 */
    private static final java.util.List<String> KNOWN_CONSTRAINTS = java.util.stream.Stream.concat(
            java.util.stream.Stream.of(
                    "uq_bl_pricing_plan_code",
                    "uq_bl_plan_rent_table_plan_type",
                    "uq_bl_plan_rent_tier_table_from",
                    "uq_bl_freight_band_owner_zone_end",
                    "uq_bl_surcharge_province_rate_surcharge_province",
                    "ck_inv_stocktake_line_counted_qty_nonneg",
                    "uq_platform_employee_customer_binding_customer"),
            DUPLICATE_CONSTRAINT_MESSAGES.keySet().stream()).toList();

    private static String constraintNameOf(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof org.hibernate.exception.ConstraintViolationException hibernateViolation
                    && hibernateViolation.getConstraintName() != null) {
                return hibernateViolation.getConstraintName();
            }
        }
        StringBuilder messages = new StringBuilder();
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t.getMessage() != null) {
                messages.append(t.getMessage()).append('\n');
            }
        }
        for (String known : KNOWN_CONSTRAINTS) {
            if (messages.indexOf(known) >= 0) {
                return known;
            }
        }
        return null;
    }

    /** 未知路径（深挖八轮错误码一致性）：统一信封，不得漏 Spring 默认错误体。 */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResource(NoResourceFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResponse.error(ErrorCode.NOT_FOUND.code(), "接口不存在: " + ex.getResourcePath()));
    }

    /** 方法不支持（如无删除面 DELETE）：状态码维持 405，错误体统一信封。 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException ex) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(ApiResponse.error(ErrorCode.VALIDATION_FAILED.code(),
                        "请求方法不支持: " + ex.getMethod()));
    }

    /** 媒体类型不支持：状态码维持 415，错误体统一信封。 */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMediaTypeNotSupported(
            HttpMediaTypeNotSupportedException ex) {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(ApiResponse.error(ErrorCode.VALIDATION_FAILED.code(),
                        "媒体类型不支持: " + ex.getContentType()));
    }

    /** 请求体不可读（JSON 语法错误等）：统一结构。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadable(HttpMessageNotReadableException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(ErrorCode.VALIDATION_FAILED.code(), "请求体不可读"));
    }

    /** 路径/查询参数类型不匹配（如 id 传非数字）：统一结构。 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(ErrorCode.VALIDATION_FAILED.code(),
                        "参数类型不匹配: " + ex.getName()));
    }
}
