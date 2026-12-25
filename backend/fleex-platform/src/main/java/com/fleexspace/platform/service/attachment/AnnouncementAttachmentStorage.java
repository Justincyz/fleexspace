package com.fleexspace.platform.service.attachment;

import java.io.IOException;
import java.io.InputStream;

/**
 * 公告附件文件体存储抽象（评估推荐形态）：领域模型与 API 按对象存储形态设计
 * （稳定附件 ID + 不透明 storage_key），首发适配器为本地文件系统持久卷；
 * 迁 S3 兼容对象存储时新增适配器并按校验和搬迁，不改公告 API 与附件 ID。
 * storage_key 永不回前端、不拼原始文件名/客户名/公告标题。
 */
public interface AnnouncementAttachmentStorage {

    /** 存储提供方标识，落附件行 storage_provider。 */
    String provider();

    /**
     * 流式存入：边收边计数与计算 SHA-256，超过 maxBytes 立即终止并清理
     * 临时对象，抛 {@link AttachmentTooLargeException}。
     */
    StoredObject store(InputStream in, long maxBytes) throws IOException;

    /** 按存储键打开文件体流（调用方负责关闭）；对象缺失抛 IOException。 */
    InputStream open(String storageKey) throws IOException;

    /** 对象是否存在（发布复检用）。 */
    boolean exists(String storageKey);

    /** 删除文件体（草稿移除/校验失败清理）；不存在视为已删除。 */
    void delete(String storageKey) throws IOException;

    /**
     * 枚举卷上全部对象（深挖二十三轮孤儿对账）：正式对象（key 形态合法）、
     * 临时文件（落盘中断残留）、未知文件（形态不合规，只报不删）。
     * {@code deleteKey} 为可传回 {@link #delete} 的键，未知文件为 null。
     */
    java.util.List<StoredObjectInfo> listObjects() throws IOException;

    record StoredObject(String storageKey, long sizeBytes, String sha256) {
    }

    enum ObjectKind { OBJECT, TEMPORARY, UNKNOWN }

    record StoredObjectInfo(String key, String deleteKey, ObjectKind kind,
                            long sizeBytes, java.time.Instant lastModified) {
    }

    /** 流式接收超限（实际字节数口径，不采信客户端声明大小）。 */
    class AttachmentTooLargeException extends IOException {
        public AttachmentTooLargeException(long maxBytes) {
            super("附件大小超过上限 " + maxBytes + " 字节");
        }
    }
}
