package com.fleexspace.platform.service;

import com.fleexspace.platform.domain.VerificationChallenge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 骨架期默认投递实现：只记日志（含目标与通道，不落库明文）；真实短信/邮件网关接入后替换。 */
@Component
public class LoggingVerificationCodeSender implements VerificationCodeSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingVerificationCodeSender.class);

    @Override
    public void send(VerificationChallenge.Channel channel, String target, String plainCode) {
        log.info("二次验证验证码投递 channel={} target={} code={}", channel, target, plainCode);
    }
}
