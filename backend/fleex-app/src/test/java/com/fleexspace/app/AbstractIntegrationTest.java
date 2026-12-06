package com.fleexspace.app;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.time.Duration;

/**
 * 集成测试基类：启动真实 PostgreSQL（zonky 内嵌二进制，无需 Docker / 系统安装），
 * Hibernate 按实体建表（create-drop）。所有断言跑在真实 PG 语义上，无 H2 降级。
 *
 * 连接方式（本开发沙箱特有）：沙箱拦截 Java 进程的直连 TCP（仅放行出口代理），
 * pgjdbc 走 TCP 连本机 PG 会被注入拒绝报文。故固定端口并让 PG 在 /tmp 建 Unix socket，
 * JDBC 经 junixsocket 的 AFUNIXSocketFactory 走 Unix domain socket 连接。
 * 正常开发机无此限制，此写法仅存在于测试基类，不影响应用本身的数据源配置。
 */
@SpringBootTest
// 每个测试类自带一个内嵌 PG 实例（@BeforeAll 启动 / @AfterAll 关闭），上下文不得跨类缓存复用：
// 否则后跑的类会连到已关闭实例留下的空库（relation does not exist）。AFTER_CLASS 强制重建上下文 + create-drop。
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public abstract class AbstractIntegrationTest {

    /** 固定端口：Unix socket 路径由端口决定（/tmp/.s.PGSQL.<port>），必须预先可知。 */
    private static final int PG_PORT = 15439;
    private static final String SOCKET_PATH = "/tmp/.s.PGSQL." + PG_PORT;
    private static final String SOCKET_FACTORY = "org.newsclub.net.unix.AFUNIXSocketFactory$FactoryArg";

    private static EmbeddedPostgres postgres;

    private static EmbeddedPostgres startEmbedded() throws IOException {
        return EmbeddedPostgres.builder()
                .setPort(PG_PORT)
                .setServerConfig("unix_socket_directories", "/tmp")
                // 内嵌 PG 二进制未启用 SSL，JDBC 默认 sslmode=prefer 的 SSL 协商会卡住启动校验，必须显式关闭
                .setConnectConfig("sslmode", "disable")
                .setConnectConfig("socketFactory", SOCKET_FACTORY)
                .setConnectConfig("socketFactoryArg", SOCKET_PATH)
                // 共享小规格 VM 上首次 initdb 较慢，启动等待放宽到 120s（默认 10s 不够）
                .setPGStartupWait(Duration.ofSeconds(120))
                .start();
    }

    @BeforeAll
    static void startPostgres() throws IOException {
        if (postgres == null) {
            postgres = startEmbedded();
        }
    }

    @AfterAll
    static void stopPostgres() throws IOException {
        if (postgres != null) {
            postgres.close();
            postgres = null;
        }
    }

    @DynamicPropertySource
    static void datasourceProps(DynamicPropertyRegistry registry) throws IOException {
        if (postgres == null) {
            postgres = startEmbedded();
        }
        // 注意：zonky 的 getJdbcUrl 已自带 "?user=..."，追加参数必须用 '&'
        registry.add("spring.datasource.url", () -> postgres.getJdbcUrl("postgres", "postgres")
                + "&sslmode=disable&socketFactory=" + SOCKET_FACTORY + "&socketFactoryArg=" + SOCKET_PATH);
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
    }
}
