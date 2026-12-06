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
    INVENTORY_FROZEN("INVENTORY_FROZEN", "库存处于盘点冻结中，不可出库");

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
