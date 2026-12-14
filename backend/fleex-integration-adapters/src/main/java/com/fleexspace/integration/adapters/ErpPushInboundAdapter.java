package com.fleexspace.integration.adapters;

import com.fleexspace.integration.canonical.IntegrationCanonical;
import org.springframework.stereotype.Component;

/**
 * erp-push-inbound 适配器描述符（架构设计 §1.4）：我方对外推单 API 的摄入端，
 * 非厂商适配器。摄入协议/签名/字段口径由 contracts/integration.openapi.yaml 定版，
 * 管道层实现摄入；本类只声明能力矩阵，供连接开通时落能力集与前端降级标注。
 *
 * <p>新厂商适配器（领星/店小秘/易仓等）二期起按「厂商×角色」在本模块逐个新增：
 * 只依赖 fleex-integration SPI，禁止依赖核心域（编译期隔离，见本模块 pom）。
 * 接入验收五条见架构设计 §1.5。
 */
@Component
public class ErpPushInboundAdapter implements IntegrationCanonical.SourceAdapter {

    public static final String ADAPTER_ID = "erp-push-inbound";

    @Override
    public String adapterId() {
        return ADAPTER_ID;
    }

    @Override
    public IntegrationCanonical.CapabilityMatrix capabilities() {
        return IntegrationCanonical.CapabilityMatrix.erpPushInbound();
    }
}
