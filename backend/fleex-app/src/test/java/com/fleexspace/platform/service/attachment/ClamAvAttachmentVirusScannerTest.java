package com.fleexspace.platform.service.attachment;

import com.fleexspace.platform.domain.AnnouncementAttachment;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ClamAV INSTREAM 客户端单测（D0017 B4）：假 Socket 注入钉帧格式与
 * 回包解析——OK→PASSED、FOUND→INFECTED（服务层落 QUARANTINED）、
 * ERROR/不可达→IOException fail-closed 拒收，绝不降级 NOT_SCANNED。
 * （surefire 沙箱重置 loopback TCP，真实往返以真 clamd + EICAR
 * 真服务验证，见 database/README Infra 进度 ClamAV 节。）
 */
class ClamAvAttachmentVirusScannerTest {

    /** 假 clamd 连接：预载回包、捕获请求帧。 */
    private static final class FakeSocket extends Socket {
        private final ByteArrayInputStream in;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        FakeSocket(String response) {
            this.in = new ByteArrayInputStream((response + "\0").getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public InputStream getInputStream() {
            return in;
        }

        @Override
        public OutputStream getOutputStream() {
            return out;
        }
    }

    private ClamAvAttachmentVirusScanner scannerReturning(String response, FakeSocket[] holder) {
        return new ClamAvAttachmentVirusScanner("127.0.0.1", 3310, 5000) {
            @Override
            Socket connect() {
                holder[0] = new FakeSocket(response);
                return holder[0];
            }
        };
    }

    @Test
    void okResponse_passed_andInstreamFramingExact() throws Exception {
        FakeSocket[] holder = new FakeSocket[1];
        byte[] body = "%PDF-1.7 clean".getBytes(StandardCharsets.UTF_8);
        AttachmentVirusScanner.ScanResult r = scannerReturning("stream: OK", holder)
                .scan("a.pdf", new ByteArrayInputStream(body));
        assertEquals(AnnouncementAttachment.ScanStatus.PASSED, r.status());
        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        expected.write("zINSTREAM\0".getBytes(StandardCharsets.UTF_8));
        expected.write(new byte[]{0, 0, 0, (byte) body.length});
        expected.write(body);
        expected.write(new byte[]{0, 0, 0, 0});
        assertArrayEquals(expected.toByteArray(), holder[0].out.toByteArray());
    }

    @Test
    void foundResponse_infectedWithSignature() throws Exception {
        AttachmentVirusScanner.ScanResult r =
                scannerReturning("stream: Eicar-Test-Signature FOUND", new FakeSocket[1])
                        .scan("eicar.pdf", new ByteArrayInputStream(new byte[]{1, 2, 3}));
        assertEquals(AnnouncementAttachment.ScanStatus.INFECTED, r.status());
        assertTrue(r.detail().contains("Eicar-Test-Signature"));
    }

    @Test
    void errorResponse_failClosedThrows() {
        IOException e = assertThrows(IOException.class,
                () -> scannerReturning("stream: INSTREAM size limit exceeded ERROR", new FakeSocket[1])
                        .scan("a.pdf", new ByteArrayInputStream(new byte[]{1})));
        assertTrue(e.getMessage().contains("fail-closed"));
    }

    /** D-TE-01：同机部署走 clamd Unix socket（LocalSocket），不经 TCP——
     *  沙箱 other_tcp 拦截 Java 出站 TCP 时 INSTREAM 仍通（真 clamd 复验
     *  见 backend/README §138）。假 clamd 以 AF_UNIX 服务端钉帧与回包。 */
    private AttachmentVirusScanner.ScanResult scanViaUnixSocket(String response, byte[] body)
            throws Exception {
        Path dir = Files.createTempDirectory("clamav-unix-test");
        Path sock = dir.resolve("clamd.sock");
        try (ServerSocketChannel server = ServerSocketChannel.open(
                java.net.StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(sock));
            ExecutorService exec = Executors.newSingleThreadExecutor();
            Future<byte[]> received = exec.submit(() -> {
                try (SocketChannel ch = server.accept();
                     InputStream in = Channels.newInputStream(ch);
                     OutputStream out = Channels.newOutputStream(ch)) {
                    ByteArrayOutputStream acc = new ByteArrayOutputStream();
                    // 读 zINSTREAM\0 + 长度帧至 0 长度收尾
                    int b;
                    while ((b = in.read()) != -1 && b != 0) {
                        acc.write(b);
                    }
                    acc.write(0);
                    while (true) {
                        byte[] len = in.readNBytes(4);
                        acc.write(len);
                        int n = ((len[0] & 0xff) << 24) | ((len[1] & 0xff) << 16)
                                | ((len[2] & 0xff) << 8) | (len[3] & 0xff);
                        if (n == 0) {
                            break;
                        }
                        acc.write(in.readNBytes(n));
                    }
                    out.write((response + "\0").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    return acc.toByteArray();
                }
            });
            AttachmentVirusScanner.ScanResult r = new ClamAvAttachmentVirusScanner(
                    "127.0.0.1", 3310, 5000, sock.toString())
                    .scan("a.pdf", new ByteArrayInputStream(body));
            byte[] frame = received.get(10, TimeUnit.SECONDS);
            exec.shutdownNow();
            ByteArrayOutputStream expected = new ByteArrayOutputStream();
            expected.write("zINSTREAM\0".getBytes(StandardCharsets.UTF_8));
            expected.write(new byte[]{0, 0, 0, (byte) body.length});
            expected.write(body);
            expected.write(new byte[]{0, 0, 0, 0});
            assertArrayEquals(expected.toByteArray(), frame);
            return r;
        } finally {
            Files.deleteIfExists(sock);
            Files.deleteIfExists(dir);
        }
    }

    @Test
    void unixSocket_okResponse_passed() throws Exception {
        AttachmentVirusScanner.ScanResult r = scanViaUnixSocket(
                "stream: OK", "%PDF-1.7 clean".getBytes(StandardCharsets.UTF_8));
        assertEquals(AnnouncementAttachment.ScanStatus.PASSED, r.status());
    }

    @Test
    void unixSocket_foundResponse_infected() throws Exception {
        AttachmentVirusScanner.ScanResult r = scanViaUnixSocket(
                "stream: Eicar-Test-Signature FOUND", new byte[]{1, 2, 3});
        assertEquals(AnnouncementAttachment.ScanStatus.INFECTED, r.status());
    }

    @Test
    void unixSocket_missing_failClosedThrows() {
        IOException e = assertThrows(IOException.class,
                () -> new ClamAvAttachmentVirusScanner(
                        "127.0.0.1", 3310, 1000, "/tmp/no-such-clamd-d-te-01.sock")
                        .scan("a.pdf", new ByteArrayInputStream(new byte[]{1})));
        assertTrue(e.getMessage().contains("fail-closed"));
    }

    @Test
    void clamdUnreachable_failClosedThrows() {
        IOException e = assertThrows(IOException.class,
                () -> new ClamAvAttachmentVirusScanner("127.0.0.1", 1, 1000)
                        .scan("a.pdf", new ByteArrayInputStream(new byte[]{1})));
        assertTrue(e.getMessage().contains("fail-closed"));
    }
}
