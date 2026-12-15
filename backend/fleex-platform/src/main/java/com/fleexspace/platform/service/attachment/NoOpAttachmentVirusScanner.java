package com.fleexspace.platform.service.attachment;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.InputStream;

/**
 * 未配置扫描服务时的默认实现：不读文件体、如实回 NOT_SCANNED 并明示原因。
 * provider=clamav 时由 ClamAvAttachmentVirusScanner 条件装配取代本 bean（D0017 B4），
 * 附件状态机与发布复检口径不变。
 */
@Component
@ConditionalOnProperty(name = "fleex.announcement.attachment.scan.provider",
        havingValue = "noop", matchIfMissing = true)
public class NoOpAttachmentVirusScanner implements AttachmentVirusScanner {

    @Override
    public ScanResult scan(String fileName, InputStream in) {
        return ScanResult.notScanned("未配置病毒扫描服务，未扫描");
    }
}
