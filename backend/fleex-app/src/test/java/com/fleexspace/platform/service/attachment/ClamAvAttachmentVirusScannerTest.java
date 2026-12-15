package com.fleexspace.platform.service.attachment;

import com.fleexspace.platform.domain.AnnouncementAttachment;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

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

    @Test
    void clamdUnreachable_failClosedThrows() {
        IOException e = assertThrows(IOException.class,
                () -> new ClamAvAttachmentVirusScanner("127.0.0.1", 1, 1000)
                        .scan("a.pdf", new ByteArrayInputStream(new byte[]{1})));
        assertTrue(e.getMessage().contains("fail-closed"));
    }
}
