package com.fleexspace.platform.security;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import org.springframework.stereotype.Component;

/**
 * 密码规则（规格 §8.3 强制改密口径，实测）：12–20 位；须含大写、小写、数字、特殊符号；
 * 不得包含账号名；不得含连续段（如 abc / 123 / cba / 321，长度 ≥ 3 的升序或降序串）。
 */
@Component
public class PasswordPolicy {

    public static final int MIN_LENGTH = 12;
    public static final int MAX_LENGTH = 20;

    /** 校验通过静默返回；任一条不满足抛 PASSWORD_POLICY_VIOLATION 并写明具体原因。 */
    public void validate(String account, String rawPassword) {
        if (rawPassword == null || rawPassword.length() < MIN_LENGTH || rawPassword.length() > MAX_LENGTH) {
            throw new BizException(ErrorCode.PASSWORD_POLICY_VIOLATION,
                    "密码长度须为 " + MIN_LENGTH + "–" + MAX_LENGTH + " 位");
        }
        boolean upper = false, lower = false, digit = false, special = false;
        for (char ch : rawPassword.toCharArray()) {
            if (Character.isUpperCase(ch)) {
                upper = true;
            } else if (Character.isLowerCase(ch)) {
                lower = true;
            } else if (Character.isDigit(ch)) {
                digit = true;
            } else {
                special = true;
            }
        }
        if (!upper || !lower || !digit || !special) {
            throw new BizException(ErrorCode.PASSWORD_POLICY_VIOLATION,
                    "密码须同时包含大写字母、小写字母、数字与特殊符号");
        }
        if (account != null && account.length() >= 3
                && rawPassword.toLowerCase().contains(account.toLowerCase())) {
            throw new BizException(ErrorCode.PASSWORD_POLICY_VIOLATION, "密码不得包含账号名");
        }
        if (hasSequentialRun(rawPassword)) {
            throw new BizException(ErrorCode.PASSWORD_POLICY_VIOLATION, "密码不得包含连续字符段");
        }
    }

    /** 任意 3 个连续字符构成字母/数字的升序或降序串即命中（大小写不敏感）。 */
    private boolean hasSequentialRun(String s) {
        String lower = s.toLowerCase();
        for (int i = 0; i + 2 < lower.length(); i++) {
            char a = lower.charAt(i), b = lower.charAt(i + 1), c = lower.charAt(i + 2);
            if (!Character.isLetterOrDigit(a) || !Character.isLetterOrDigit(b) || !Character.isLetterOrDigit(c)) {
                continue;
            }
            if (b - a == 1 && c - b == 1) {
                return true;
            }
            if (a - b == 1 && b - c == 1) {
                return true;
            }
        }
        return false;
    }
}
