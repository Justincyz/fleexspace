package com.fleexspace.platform.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.WarningConditionSpec;

import java.util.List;

/**
 * 规则条件集 JSON 编解码（WarningRule.conditions 列）：形态 [{code, thresholdHours}]。
 * 写入口径由 WarningRuleService 先行校验（条件全集/阈值形态），本类只做序列化与解析；
 * 解析失败一律按数据损坏明示 VALIDATION_FAILED，不静默吞成空集（防规则哑火无落点）。
 */
public final class WarningConditionsCodec {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<List<WarningConditionSpec>> LIST_TYPE = new TypeReference<>() {
    };

    private WarningConditionsCodec() {
    }

    public static String encode(List<WarningConditionSpec> conditions) {
        try {
            return MAPPER.writeValueAsString(conditions == null ? List.of() : conditions);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "预警条件集序列化失败: " + e.getOriginalMessage());
        }
    }

    public static List<WarningConditionSpec> decode(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return MAPPER.readValue(json, LIST_TYPE);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "预警条件集解析失败: " + e.getOriginalMessage());
        }
    }
}
