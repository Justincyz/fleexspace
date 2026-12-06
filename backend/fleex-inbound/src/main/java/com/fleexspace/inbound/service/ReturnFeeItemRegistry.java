package com.fleexspace.inbound.service;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 退件计费项注册表（WP-04 占位接缝）：退件费用严格按客户报价方案的计费项生成（TC-WP04-018）——
 * 方案里没有的费用项一律不得补记。WP-07 计费引擎落地后，本注册表由方案查询实现替换，
 * 「无项即 0 元空单」的行为口径不变。默认空 = 无方案计费项。
 */
@Component
public class ReturnFeeItemRegistry {

    public record FeeItemDef(String name, BigDecimal amount) {
    }

    private final Map<String, List<FeeItemDef>> itemsByCustomer = new ConcurrentHashMap<>();

    public void setItems(Long tenantId, Long customerId, List<FeeItemDef> items) {
        itemsByCustomer.put(key(tenantId, customerId), List.copyOf(items));
    }

    public List<FeeItemDef> itemsFor(Long tenantId, Long customerId) {
        return itemsByCustomer.getOrDefault(key(tenantId, customerId), List.of());
    }

    public void clear(Long tenantId, Long customerId) {
        itemsByCustomer.remove(key(tenantId, customerId));
    }

    private String key(Long tenantId, Long customerId) {
        return tenantId + ":" + customerId;
    }
}
