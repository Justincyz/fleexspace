package com.fleexspace.platform.service.attachment;

import org.springframework.stereotype.Component;

import java.io.InputStream;

/**
 * 未配置扫描服务时的默认实现：不读文件体、如实回 NOT_SCANNED 并明示原因。
 * 接入 ClamAV/厂商扫描时以真实实现替换本 bean（@Primary 或条件装配），
 * 附件状态机与发布复检口径不变。
 */
@Component
public class NoOpAttachmentVirusScanner implements AttachmentVirusScanner {

    @Override
    public ScanResult scan(String fileName, InputStream in) {
        return ScanResult.notScanned("未配置病毒扫描服务，未扫描");
    }
}
