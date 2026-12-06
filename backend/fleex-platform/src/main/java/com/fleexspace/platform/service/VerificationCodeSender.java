package com.fleexspace.platform.service;

import com.fleexspace.platform.domain.VerificationChallenge;

/**
 * 验证码投递通道（规格 §8.3）：短信 / 邮箱由实现方接入真实网关。
 * 骨架期默认实现只记日志（见 LoggingVerificationCodeSender）；
 * 测试可替换为捕获实现以驱动完整验证链（TC-WP01-008）。
 */
public interface VerificationCodeSender {

    void send(VerificationChallenge.Channel channel, String target, String plainCode);
}
