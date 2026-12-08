package com.fleexspace.platform.service;

import com.fleexspace.platform.domain.VerificationChallenge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 骨架期默认投递实现：只记日志（通道 + 掩码目标），真实短信/邮件网关接入后替换。
 * 验证码明文绝不落日志（安全轮·鉴权缺口补齐收口：多阶段链经 REST 暴露后，
 * 本桩可被真实 HTTP 流触发，日志只留投递事实、不留码值）；目标按通道掩码，避免联系方式明文入日志。
 */
@Component
public class LoggingVerificationCodeSender implements VerificationCodeSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingVerificationCodeSender.class);

    @Override
    public void send(VerificationChallenge.Channel channel, String target, String plainCode) {
        log.info("二次验证验证码投递 channel={} target={}", channel, maskTarget(channel, target));
    }

    private static String maskTarget(VerificationChallenge.Channel channel, String target) {
        if (target == null || target.isBlank()) {
            return null;
        }
        if (channel == VerificationChallenge.Channel.EMAIL) {
            int at = target.indexOf('@');
            return at > 1 ? target.charAt(0) + "***" + target.substring(at) : "***";
        }
        return target.length() >= 8
                ? target.substring(0, 3) + "****" + target.substring(target.length() - 4)
                : "****";
    }
}
