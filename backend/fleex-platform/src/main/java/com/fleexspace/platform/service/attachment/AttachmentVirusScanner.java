package com.fleexspace.platform.service.attachment;

import com.fleexspace.platform.domain.AnnouncementAttachment;

import java.io.IOException;
import java.io.InputStream;

/**
 * 公告附件病毒扫描接口（评估 §3.4）：附件会从运营方分发给全部或指定客户，
 * 扫描是分发前的安全门。自建 ClamAV 已定案（D0014 §6、D0017 B4）：
 * provider=clamav 装配 ClamAvAttachmentVirusScanner（fail-closed，
 * 不可用拒收）；未配置时 NoOp 如实回 NOT_SCANNED，绝不伪造 PASSED；
 * 是否允许未扫描附件发布由配置
 * {@code fleex.announcement.attachment.require-scan} 控制（默认 false =
 * 允许但状态明示；true = fail-closed，未扫描/扫描不可用一律不可发布）。
 * 扫描命中（INFECTED）恒隔离：不可发布、不可下载，与配置无关。
 */
public interface AttachmentVirusScanner {

    ScanResult scan(String fileName, InputStream in) throws IOException;

    record ScanResult(AnnouncementAttachment.ScanStatus status, String detail) {

        public static ScanResult notScanned(String detail) {
            return new ScanResult(AnnouncementAttachment.ScanStatus.NOT_SCANNED, detail);
        }

        public static ScanResult passed(String detail) {
            return new ScanResult(AnnouncementAttachment.ScanStatus.PASSED, detail);
        }

        public static ScanResult infected(String detail) {
            return new ScanResult(AnnouncementAttachment.ScanStatus.INFECTED, detail);
        }
    }
}
