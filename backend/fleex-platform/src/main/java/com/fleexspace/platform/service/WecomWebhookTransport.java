package com.fleexspace.platform.service;

/**
 * 企业微信群机器人 webhook 传输 SPI（D0011 第 2 条）：向 webhook 地址 POST 一段 JSON，
 * 返回响应体原文。成败判定（解析 errcode）归 WarningPushService，本接口只负责传输，
 * 以便测试以桩实现替换真实网络（真实实现 HttpWecomWebhookTransport 走 JDK HttpClient）。
 *
 * <p>实现纪律：webhook 地址即凭证——任何实现不得把完整地址写入日志/异常消息。
 */
public interface WecomWebhookTransport {

    /**
     * POST jsonBody 到 webhookUrl，返回响应体文本。
     *
     * @throws WebhookTransportException 传输层失败（网络/超时/非 2xx）；消息中不得包含 webhookUrl
     */
    String post(String webhookUrl, String jsonBody);
}
