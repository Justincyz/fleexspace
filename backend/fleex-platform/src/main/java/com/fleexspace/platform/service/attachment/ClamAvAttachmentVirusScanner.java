package com.fleexspace.platform.service.attachment;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * 自建 ClamAV 扫描实现（D0014 §6 默认、D0017 B4 定案）：经 clamd 的
 * INSTREAM 协议流式送文件体（不落共享路径、不依赖 clamd 读应用文件系统），
 * 附件上限 10MB 远低于 clamd StreamMaxLength 默认 25MB。
 *
 * <p>装配：{@code fleex.announcement.attachment.scan.provider=clamav} 时
 * 本 bean 生效并取代 NoOp；provider=clamav 同时使 require-scan 强制生效
 * （见 AnnouncementAttachmentService），未扫描附件不可发布。
 *
 * <p>fail-closed（D0014 §6）：clamd 不可达、超时、协议异常或回 ERROR 时
 * 抛 IOException，上传被拒收且已存对象被清理、不留行——绝不降级为
 * NOT_SCANNED 放行。命中（FOUND）回 INFECTED，附件落 QUARANTINED
 * 隔离、不可发布/下载（状态机口径不变）。
 */
@Component
@ConditionalOnProperty(name = "fleex.announcement.attachment.scan.provider",
        havingValue = "clamav")
public class ClamAvAttachmentVirusScanner implements AttachmentVirusScanner {

    private static final Logger log = LoggerFactory.getLogger(ClamAvAttachmentVirusScanner.class);

    /** INSTREAM 分块大小（clamd 逐块收 4 字节大端长度 + 数据，0 长度收尾）。 */
    private static final int CHUNK_BYTES = 8192;

    private final String host;
    private final int port;
    private final int timeoutMs;

    public ClamAvAttachmentVirusScanner(
            @Value("${fleex.announcement.attachment.scan.clamav.host:127.0.0.1}") String host,
            @Value("${fleex.announcement.attachment.scan.clamav.port:3310}") int port,
            @Value("${fleex.announcement.attachment.scan.clamav.timeout-ms:30000}") int timeoutMs) {
        this.host = host;
        this.port = port;
        this.timeoutMs = timeoutMs;
    }

    @Override
    public ScanResult scan(String fileName, InputStream in) throws IOException {
        String response;
        try (Socket socket = connect()) {
            OutputStream out = socket.getOutputStream();
            out.write("zINSTREAM\0".getBytes(StandardCharsets.UTF_8));
            byte[] buf = new byte[CHUNK_BYTES];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(new byte[]{
                        (byte) (n >>> 24), (byte) (n >>> 16), (byte) (n >>> 8), (byte) n});
                out.write(buf, 0, n);
            }
            out.write(new byte[]{0, 0, 0, 0});
            out.flush();
            response = readResponse(socket.getInputStream());
        } catch (IOException e) {
            // fail-closed：扫描器不可用/超时不放行，上传拒收（服务层清理对象）
            log.warn("ClamAV 扫描失败（fail-closed 拒收）fileName={} clamd={}:{} cause={}",
                    fileName, host, port, e.toString());
            throw new IOException("病毒扫描服务不可用，附件拒收（fail-closed）: " + e.getMessage(), e);
        }
        return parse(response);
    }

    /** 建连（包内可见供单测注入假 Socket：surefire 沙箱重置 loopback TCP，
     *  真实往返以真 clamd 服务验证，见 database/README ClamAV 节）。 */
    Socket connect() throws IOException {
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), timeoutMs);
        socket.setSoTimeout(timeoutMs);
        return socket;
    }

    /** clamd z 前缀命令以 NUL 结尾回包；读到 NUL 或流结束为止。 */
    private static String readResponse(InputStream in) throws IOException {
        ByteArrayOutputStream acc = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == 0) {
                break;
            }
            acc.write(b);
            if (acc.size() > 4096) {
                throw new IOException("clamd 回包异常过长");
            }
        }
        return acc.toString(StandardCharsets.UTF_8).trim();
    }

    /** 回包形态：{@code stream: OK} / {@code stream: <签名> FOUND} / {@code ... ERROR}。 */
    static ScanResult parse(String response) throws IOException {
        if (response.endsWith("OK")) {
            return ScanResult.passed("ClamAV 扫描通过: " + response);
        }
        if (response.endsWith("FOUND")) {
            return ScanResult.infected("ClamAV 命中: " + response);
        }
        throw new IOException("病毒扫描未完成，附件拒收（fail-closed）: " + response);
    }
}
