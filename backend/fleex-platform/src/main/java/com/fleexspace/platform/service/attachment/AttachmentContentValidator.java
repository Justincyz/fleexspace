package com.fleexspace.platform.service.attachment;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.service.AnnouncementService;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/**
 * 公告附件内容校验（评估 §3.4）：扩展名白名单只是第一道门，服务端以实际
 * 字节为准——文件名规范化、双扩展名伪装拦截、文件头签名与扩展名一致、
 * xlsx/docx 须为 Office Open XML 容器（有界目录检查、不解压）、加密
 * zip 拒绝（无法完整扫描）。内容类型由服务端探测落值，不采信客户端声明。
 */
public final class AttachmentContentValidator {

    /** 内层扩展名黑名单：a.exe.pdf 一类双扩展名伪装拒绝。 */
    private static final Set<String> DANGEROUS_INNER_EXTENSIONS = Set.of(
            "exe", "dll", "com", "bat", "cmd", "sh", "ps1", "msi", "jar", "class",
            "js", "vbs", "scr", "html", "htm", "svg", "php", "jsp", "asp", "aspx");

    private static final int MAX_ZIP_ENTRIES_SCANNED = 1024;

    private AttachmentContentValidator() {
    }

    /** 校验结果：规范化展示名 + 小写扩展名。 */
    public record FileNameCheck(String fileName, String extension) {
    }

    /**
     * 文件名校验与规范化：去路径成分（只取末段）、控制字符拒绝、长度上限、
     * 扩展名白名单、双扩展名伪装拒绝。展示名保留原名（去路径后）。
     */
    public static FileNameCheck checkFileName(String rawFileName) {
        if (rawFileName == null || rawFileName.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "附件文件名不能为空");
        }
        String name = rawFileName.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).trim();
        if (name.isEmpty() || name.length() > 256
                || name.chars().anyMatch(c -> c < 0x20 || c == 0x7F)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "附件文件名非法: " + rawFileName);
        }
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "附件文件名缺少扩展名: " + name);
        }
        String extension = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!AnnouncementService.ATTACHMENT_EXTENSIONS.contains(extension)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "附件扩展名不支持: " + extension);
        }
        String stem = name.substring(0, dot);
        int innerDot = stem.lastIndexOf('.');
        if (innerDot > 0) {
            String inner = stem.substring(innerDot + 1).toLowerCase(Locale.ROOT);
            if (DANGEROUS_INNER_EXTENSIONS.contains(inner)) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "附件文件名疑似双扩展名伪装: " + name);
            }
        }
        return new FileNameCheck(name, extension);
    }

    /** 扩展名 → 服务端探测内容类型（下载 Content-Type 以此为准）。 */
    public static String contentTypeOf(String extension) {
        return switch (extension) {
            case "zip" -> "application/zip";
            case "rar" -> "application/vnd.rar";
            case "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "pdf" -> "application/pdf";
            case "png" -> "image/png";
            case "jpeg", "jpg" -> "image/jpeg";
            case "mp4" -> "video/mp4";
            default -> "application/octet-stream";
        };
    }

    /**
     * 文件体校验：空文件拒绝；文件头签名须与扩展名一致（改名伪装拒绝）；
     * xlsx/docx 另做 OOXML 容器有界目录检查；zip/xlsx/docx 加密条目拒绝。
     * 入参为可重开的流工厂语义——本方法只读一遍，调用方传存储对象新开的流。
     */
    public static void checkContent(String extension, long sizeBytes, InputStream in) throws IOException {
        if (sizeBytes <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "附件文件为空");
        }
        byte[] head = in.readNBytes(16);
        if (!signatureMatches(extension, head)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "附件内容与扩展名不一致（疑似改名伪装）: " + extension);
        }
        if (extension.equals("zip") || extension.equals("xlsx") || extension.equals("docx")) {
            checkZipContainer(extension, head, in);
        }
    }

    private static boolean signatureMatches(String extension, byte[] head) {
        return switch (extension) {
            case "zip", "xlsx", "docx" -> startsWith(head, 0x50, 0x4B, 0x03, 0x04)
                    || startsWith(head, 0x50, 0x4B, 0x05, 0x06)
                    || startsWith(head, 0x50, 0x4B, 0x07, 0x08);
            case "rar" -> startsWith(head, 0x52, 0x61, 0x72, 0x21, 0x1A, 0x07);
            case "pdf" -> startsWith(head, '%', 'P', 'D', 'F', '-');
            case "png" -> startsWith(head, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A);
            case "jpeg", "jpg" -> startsWith(head, 0xFF, 0xD8, 0xFF);
            case "mp4" -> head.length >= 8
                    && head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p';
            default -> false;
        };
    }

    private static boolean startsWith(byte[] head, int... signature) {
        if (head.length < signature.length) {
            return false;
        }
        for (int i = 0; i < signature.length; i++) {
            if ((head[i] & 0xFF) != signature[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * zip 容器有界检查：解析中央目录（文件已由流式接收限在 10MB 内，
     * 整读有界）——任一条目通用标志加密位（bit0）置位即拒绝（加密包无法
     * 完整扫描，评估推荐首发拒绝）；xlsx/docx 另须含 [Content_Types].xml
     * 与 xl/（xlsx）或 word/（docx）目录条目。只读目录、不解压文件体，
     * 无解压炸弹/路径穿越面。head 为已读出的前 16 字节，与 in 拼回整流。
     */
    private static void checkZipContainer(String extension, byte[] head, InputStream rest)
            throws IOException {
        byte[] tail = rest.readAllBytes();
        byte[] all = new byte[head.length + tail.length];
        System.arraycopy(head, 0, all, 0, head.length);
        System.arraycopy(tail, 0, all, head.length, tail.length);
        int eocd = findEndOfCentralDirectory(all);
        if (eocd < 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "附件压缩容器损坏或不可读: " + extension);
        }
        int entries = u16(all, eocd + 10);
        // 深挖二十七轮：此前只扫前 1024 条目，加密条目藏 1025 条后绕过扫描
        if (entries > MAX_ZIP_ENTRIES_SCANNED) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "附件压缩包条目数 " + entries + " 超过可完整扫描上限 "
                            + MAX_ZIP_ENTRIES_SCANNED + "，无法完整扫描不支持: " + extension);
        }
        long cdOffset = u32(all, eocd + 16);
        boolean hasContentTypes = false;
        boolean hasOfficeDir = false;
        long pos = cdOffset;
        for (int i = 0; i < Math.min(entries, MAX_ZIP_ENTRIES_SCANNED); i++) {
            if (pos + 46 > all.length || u32(all, (int) pos) != 0x02014B50L) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "附件压缩容器损坏或不可读: " + extension);
            }
            int flags = u16(all, (int) pos + 8);
            if ((flags & 0x0001) != 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "加密压缩包无法完整扫描，首发不支持: " + extension);
            }
            int nameLen = u16(all, (int) pos + 28);
            int extraLen = u16(all, (int) pos + 30);
            int commentLen = u16(all, (int) pos + 32);
            if (pos + 46 + nameLen > all.length) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "附件压缩容器损坏或不可读: " + extension);
            }
            String entryName = new String(all, (int) pos + 46, nameLen, StandardCharsets.UTF_8);
            if (entryName.equals("[Content_Types].xml")) {
                hasContentTypes = true;
            }
            if (extension.equals("xlsx") && entryName.startsWith("xl/")) {
                hasOfficeDir = true;
            }
            if (extension.equals("docx") && entryName.startsWith("word/")) {
                hasOfficeDir = true;
            }
            pos += 46L + nameLen + extraLen + commentLen;
        }
        if ((extension.equals("xlsx") || extension.equals("docx"))
                && !(hasContentTypes && hasOfficeDir)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "附件内容与扩展名不一致（非 Office Open XML 容器）: " + extension);
        }
    }

    /** EOCD 定位：自尾向前找签名 0x06054B50（注释最长 64KB，有界扫描）。 */
    private static int findEndOfCentralDirectory(byte[] all) {
        int min = Math.max(0, all.length - 22 - 0xFFFF);
        for (int i = all.length - 22; i >= min; i--) {
            if (u32(all, i) == 0x06054B50L && i + 22 + u16(all, i + 20) == all.length) {
                return i;
            }
        }
        return -1;
    }

    private static int u16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long u32(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }
}
