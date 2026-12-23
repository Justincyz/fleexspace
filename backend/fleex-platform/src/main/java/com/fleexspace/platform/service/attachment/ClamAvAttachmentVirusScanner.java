package com.fleexspace.platform.service.attachment;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
 *
 * <p>传输（D-TE-01）：默认 TCP host:port；配置
 * {@code fleex.announcement.attachment.scan.clamav.socket-path} 非空时改走
 * clamd Unix socket（LocalSocket）——单机部署（D0020 应用与 ClamAV 同机）
 * 优先此路，不经 TCP 栈。测试环境实证：沙箱 other_tcp 策略拦截 Java
 * 进程出站 TCP（回 muse 提示横幅后 reset），TCP 路恒 fail-closed 拒收，
 * AF_UNIX 路不受影响（backend/README §138）。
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
    private final String socketPath;

    @Autowired
    public ClamAvAttachmentVirusScanner(
            @Value("${fleex.announcement.attachment.scan.clamav.host:127.0.0.1}") String host,
            @Value("${fleex.announcement.attachment.scan.clamav.port:3310}") int port,
            @Value("${fleex.announcement.attachment.scan.clamav.timeout-ms:30000}") int timeoutMs,
            @Value("${fleex.announcement.attachment.scan.clamav.socket-path:}") String socketPath) {
        this.host = host;
        this.port = port;
        this.timeoutMs = timeoutMs;
        this.socketPath = socketPath == null ? "" : socketPath.trim();
    }

    /** TCP 路构造（单测假 Socket 注入用，socketPath 空 = TCP）。 */
    ClamAvAttachmentVirusScanner(String host, int port, int timeoutMs) {
        this(host, port, timeoutMs, "");
    }

    private String endpoint() {
        return socketPath.isEmpty() ? host + ":" + port : "unix:" + socketPath;
    }

    @Override
    public ScanResult scan(String fileName, InputStream in) throws IOException {
        String response;
        try {
            response = socketPath.isEmpty() ? scanViaTcp(in) : scanViaUnixSocket(in);
        } catch (IOException e) {
            // fail-closed：扫描器不可用/超时不放行，上传拒收（服务层清理对象）
            log.warn("ClamAV 扫描失败（fail-closed 拒收）fileName={} clamd={} cause={}",
                    fileName, endpoint(), e.toString());
            throw new IOException("病毒扫描服务不可用，附件拒收（fail-closed）: " + e.getMessage(), e);
        }
        return parse(response);
    }

    private String scanViaTcp(InputStream in) throws IOException {
        try (Socket socket = connect()) {
            writeInstream(socket.getOutputStream(), in);
            return readResponse(socket.getInputStream());
        }
    }

    private String scanViaUnixSocket(InputStream in) throws IOException {
        // AF_UNIX 通道不支持 SO_TIMEOUT：IO 放虚拟线程、Future 限时，
        // 超时关通道解阻塞后 fail-closed（与 TCP 路超时口径一致）。
        try (SocketChannel channel = SocketChannel.open(
                UnixDomainSocketAddress.of(socketPath));
             ExecutorService exec = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<String> future = exec.submit(() -> {
                writeInstream(Channels.newOutputStream(channel), in);
                return readResponse(Channels.newInputStream(channel));
            });
            try {
                return future.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                channel.close();
                throw new IOException("clamd Unix socket 扫描超时（" + timeoutMs + "ms）", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                channel.close();
                throw new IOException("clamd Unix socket 扫描被中断", e);
            } catch (ExecutionException e) {
                if (e.getCause() instanceof IOException io) {
                    throw io;
                }
                throw new IOException("clamd Unix socket 扫描异常", e.getCause());
            }
        }
    }

    private static void writeInstream(OutputStream out, InputStream in) throws IOException {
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
