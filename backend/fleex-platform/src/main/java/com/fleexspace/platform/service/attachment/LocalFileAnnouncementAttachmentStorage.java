package com.fleexspace.platform.service.attachment;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/**
 * 本地文件系统适配器（首发形态，Justin 2026-12-13 批准）：文件体落应用专用
 * 持久卷目录 {@code fleex.announcement.attachment.storage-root}（环境变量
 * FLEEX_ANNOUNCEMENT_ATTACHMENT_ROOT 注入），不得放在代码目录/容器临时层/
 * 无备份的系统临时目录；备份须与数据库同一恢复点（Infra 包落实卷与演练）。
 *
 * <p>落盘形态：先写根目录下 .tmp 临时文件（流式计数 + SHA-256），完整接收后
 * 原子改名到 {@code <key前两位>/<key>} 分片路径；失败/超限清理临时文件，
 * 不留半成品对象。存储键为随机 UUID 去横线（32 位 hex），与原始文件名无关；
 * 键解析做路径穿越守卫（规范化后必须位于根目录内）。
 */
@Component
public class LocalFileAnnouncementAttachmentStorage implements AnnouncementAttachmentStorage {

    public static final String PROVIDER = "LOCAL_FS";

    private final Path root;

    public LocalFileAnnouncementAttachmentStorage(
            @Value("${fleex.announcement.attachment.storage-root:./data/announcement-attachments}")
            String storageRoot) {
        this.root = Path.of(storageRoot).toAbsolutePath().normalize();
    }

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public StoredObject store(InputStream in, long maxBytes) throws IOException {
        Path tmpDir = root.resolve(".tmp");
        Files.createDirectories(tmpDir);
        Path tmp = Files.createTempFile(tmpDir, "upload-", ".part");
        MessageDigest digest = sha256();
        long total = 0;
        byte[] buffer = new byte[64 * 1024];
        try (OutputStream out = Files.newOutputStream(tmp)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new AttachmentTooLargeException(maxBytes);
                }
                digest.update(buffer, 0, read);
                out.write(buffer, 0, read);
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(tmp);
            throw e;
        }
        String key = UUID.randomUUID().toString().replace("-", "");
        Path target = resolve(key);
        Files.createDirectories(target.getParent());
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target);
        }
        return new StoredObject(key, total, HexFormat.of().formatHex(digest.digest()));
    }

    @Override
    public InputStream open(String storageKey) throws IOException {
        return Files.newInputStream(resolve(storageKey));
    }

    @Override
    public boolean exists(String storageKey) {
        return storageKey != null && Files.isRegularFile(resolve(storageKey));
    }

    @Override
    public void delete(String storageKey) throws IOException {
        if (storageKey != null) {
            Files.deleteIfExists(resolve(storageKey));
        }
    }

    /** 存储键 → 分片路径；键形态与穿越守卫（键只应由本适配器生成，防御纵深）。 */
    private Path resolve(String storageKey) {
        if (storageKey == null || !storageKey.matches("[0-9a-f]{32}")) {
            throw new IllegalArgumentException("非法存储键");
        }
        Path path = root.resolve(storageKey.substring(0, 2)).resolve(storageKey).normalize();
        if (!path.startsWith(root)) {
            throw new IllegalArgumentException("非法存储键");
        }
        return path;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
