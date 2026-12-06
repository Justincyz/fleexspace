package com.fleexspace.common.api;

/**
 * 三端统一响应结构：{ code, message, data }。
 * code = "0" 表示成功；业务错误码见 {@link com.fleexspace.common.error.ErrorCode}。
 */
public record ApiResponse<T>(String code, String message, T data) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>("0", "OK", data);
    }

    public static <T> ApiResponse<T> ok() {
        return new ApiResponse<>("0", "OK", null);
    }

    public static <T> ApiResponse<T> error(String code, String message) {
        return new ApiResponse<>(code, message, null);
    }
}
