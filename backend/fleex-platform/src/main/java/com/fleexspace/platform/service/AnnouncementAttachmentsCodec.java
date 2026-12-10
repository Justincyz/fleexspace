package com.fleexspace.platform.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;

import java.util.List;

/**
 * 公告附件元数据 JSON 编解码（Announcement.attachments 列）：形态
 * [{fileName, extension, sizeBytes}]。只存元数据——文件本体存储不在公告模块
 * 本包范围（见 AnnouncementService 类注）。规格校验（扩展名/大小/个数）在
 * AnnouncementService 写入口径先行，本类只做序列化与解析；解析失败按数据
 * 损坏明示 VALIDATION_FAILED，不静默吞成空集（同 WarningConditionsCodec 口径）。
 */
public final class AnnouncementAttachmentsCodec {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<List<AnnouncementService.Attachment>> LIST_TYPE = new TypeReference<>() {
    };

    private AnnouncementAttachmentsCodec() {
    }

    public static String encode(List<AnnouncementService.Attachment> attachments) {
        try {
            return MAPPER.writeValueAsString(attachments == null ? List.of() : attachments);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "公告附件序列化失败: " + e.getOriginalMessage());
        }
    }

    public static List<AnnouncementService.Attachment> decode(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return MAPPER.readValue(json, LIST_TYPE);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "公告附件解析失败: " + e.getOriginalMessage());
        }
    }
}
