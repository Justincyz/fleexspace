package com.fleexspace.common.error;

/**
 * 业务错误码。口径来源：《飞思博物流管理体系 · 完整开发规格》§4 与批次实测证据。
 */
public enum ErrorCode {

    /** 通用参数/状态错误 */
    VALIDATION_FAILED("VALIDATION_FAILED", "参数校验失败"),
    NOT_FOUND("NOT_FOUND", "对象不存在"),
    DUPLICATE_CODE("DUPLICATE_CODE", "编码已存在"),
    IMMUTABLE_FIELD("IMMUTABLE_FIELD", "创建后不可改字段不允许修改"),
    ILLEGAL_STATE_TRANSITION("ILLEGAL_STATE_TRANSITION", "状态流转不合法"),

    /** 子账号建号时未绑角色：提示原文照用例 TC-WP01-003 期望 */
    ROLE_REQUIRED("ROLE_REQUIRED", "角色不能为空"),
    /** 密码不符合强制改密规则（规格 §8.3：12–20 位、大小写+数字+特殊符号、不含账号名、无连续段） */
    PASSWORD_POLICY_VIOLATION("PASSWORD_POLICY_VIOLATION", "密码不符合规则"),
    /** 重置后首次登录必须先完成强制改密（规格 §8.3） */
    MUST_CHANGE_PASSWORD("MUST_CHANGE_PASSWORD", "密码已重置，请先修改密码"),
    /** 二次验证失败（验证码错误/已过期/已使用） */
    VERIFICATION_FAILED("VERIFICATION_FAILED", "验证码错误或已失效"),
    /** 会话不存在或已失效（刷新/互斥挤下线/登出） */
    SESSION_INVALID("SESSION_INVALID", "会话已失效，请重新登录"),
    /** 系统内置对象（虚拟库区/库位）受保护，不可删除（规格 §4.1） */
    SYSTEM_OBJECT_PROTECTED("SYSTEM_OBJECT_PROTECTED", "系统内置对象不可删除"),
    /** 停用仓服务端守卫：停用仓不得被新建业务单据引用（TC-WP02-001 服务端腿，总控裁定 2026-12-08） */
    WAREHOUSE_DISABLED("WAREHOUSE_DISABLED", "仓库已停用，不可新建业务单据"),
    /** 员工停用拦截（P0011）：唯一可见人/转交目标不可达/兜底未指定等，结构化明细走停用预览 */
    EMPLOYEE_DISABLE_BLOCKED("EMPLOYEE_DISABLE_BLOCKED", "员工停用被拦截，请先处理预览中的拦截项"),

    /** 账号与登录（OMS 口径见开发文档 §33 定论） */
    AUTH_FAILED("AUTH_FAILED", "账号或密码错误"),
    /** 停用拦截：发生在密码校验之后、二步验证之前，提示原文照实测 */
    ACCOUNT_DISABLED("ACCOUNT_DISABLED", "账号已经被停用，请联系WMS管理员"),
    ACCOUNT_PENDING_ACTIVATION("ACCOUNT_PENDING_ACTIVATION", "账号待激活，请先完成激活"),
    ACCOUNT_NOT_FOUND("ACCOUNT_NOT_FOUND", "账号不存在"),

    /** 权限：菜单隐藏 != 权限，服务端必须拦截（规格 §8.2） */
    FORBIDDEN("FORBIDDEN", "无权限"),

    /** 库存（规格 §6）：可用库存不足（含次品/冻结行不可被出库锁定） */
    INSUFFICIENT_STOCK("INSUFFICIENT_STOCK", "可用库存不足"),
    /** 盘点冻结：盘点范围内的库存冻结出库（规格 §5.8，复刻正置口径） */
    INVENTORY_FROZEN("INVENTORY_FROZEN", "库存处于盘点冻结中，不可出库"),

    /** 入库链（规格 §5.1 / §5.4 / §5.6，WP-04） */
    /** 新品未维护：首入仓产品未确认实测尺寸重量，收货阻塞（批次 O 实测卡点） */
    NEW_PRODUCT_MAINTENANCE_REQUIRED("NEW_PRODUCT_MAINTENANCE_REQUIRED", "产品未完成新品维护，不可收货"),
    /** 超收须显式确认（批次 A：领星输入框直接放行为缺陷，复刻须确认 + 异常标记） */
    OVER_RECEIPT_CONFIRMATION_REQUIRED("OVER_RECEIPT_CONFIRMATION_REQUIRED", "超收须显式确认后方可收货"),
    /** 服务商退件为系统自动归类，无人工建单入口（批次 L 定论） */
    MANUAL_CREATE_FORBIDDEN("MANUAL_CREATE_FORBIDDEN", "该类型由系统自动归类，无人工建单入口"),
    /** 销毁须二次确认 + 审批（规格 §10.2 #10：领星一键销毁无确认无审批为缺陷） */
    DESTRUCTION_APPROVAL_REQUIRED("DESTRUCTION_APPROVAL_REQUIRED", "销毁须经二次确认与审批后方可执行"),

    /** 出库链（规格 §5.2 / §10.1，WP-05） */
    /** 可下单金额（余额+授信）<= 0 时提交出库单被拦，原因须明确（批次 J10 补验定论：出库门槛唯一口径） */
    ORDERABLE_INSUFFICIENT("ORDERABLE_INSUFFICIENT", "可下单金额不足，无法提交出库单"),
    /** 包裹未复核不得出库（用例 TC-WP05-007 复刻修正：领星未复核照样出库为缺陷） */
    PARCEL_NOT_REVIEWED("PARCEL_NOT_REVIEWED", "包裹未复核，不可出库"),
    /** 本单金额超过客户限制下单金额：提交拦截 + 扣费环节二次复核落异常（D0007 / TC-WP06-004；领星双不生效为缺陷口径，不复刻） */
    ORDER_LIMIT_EXCEEDED("ORDER_LIMIT_EXCEEDED", "本单金额超过限制下单金额"),

    /** 计费基础（规格 §7，WP-07） */
    /** 同客户 × 同仓 × 同时段只允许一份同类型总报价方案（规格 §7.1 硬约束，批次 C 实测） */
    PLAN_OVERLAP("PLAN_OVERLAP", "该客户在该仓库同时段已存在同类型报价方案"),
    /** 配置期二次确认：方案调整（乘百分比）/ 废弃 / 缩短有效期等有计费影响的操作须明示结果并确认（TC-WP07-005/002/017） */
    CONFIRMATION_REQUIRED("CONFIRMATION_REQUIRED", "该操作有计费影响，须确认后执行"),

    /** 外部对接限流（盘点 A1，架构设计 §2.10）：per-connection 令牌桶超限，带重试指引，不静默丢单 */
    RATE_LIMITED("RATE_LIMITED", "请求过于频繁，已触发连接限流，请稍后重试"),

    /** 平台应用凭证未配置（D0017 B2）：开发者申请/凭证注入未完成时发起授权等动作明示拒绝，非 500 */
    PLATFORM_NOT_CONFIGURED("PLATFORM_NOT_CONFIGURED", "平台应用凭证未配置，请完成开发者申请并注入凭证后重试");

    private final String code;
    private final String defaultMessage;

    ErrorCode(String code, String defaultMessage) {
        this.code = code;
        this.defaultMessage = defaultMessage;
    }

    public String code() {
        return code;
    }

    public String defaultMessage() {
        return defaultMessage;
    }
}
