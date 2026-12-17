package com.fleexspace.app.config;

import com.fleexspace.integration.service.CredentialCipher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * prod profile 启动校验（2026-12-17 Infra 预备，依据
 * 开发文档/生产部署就绪清单-20261216.md 推荐默认第 1/2/5/8 项）。
 *
 * <p>只在 prod profile 下装配：配置违规聚合后一次性明示并拒绝启动，
 * 不静默回落开发口径。校验项：
 * <ul>
 *   <li>不得与 dev/devseed profile 同开（演示种子/过渡口径不入生产）；</li>
 *   <li>legacy-header-mode 必须关（清单第 2 项）；</li>
 *   <li>ddl-auto 必须 validate、Flyway 必须开（清单第 2 项）；</li>
 *   <li>连接凭证密钥必须经环境注入真实密钥：空白/开发占位/非 base64
 *       32 字节均拒绝（清单第 5 项）；</li>
 *   <li>数据源不得用开发默认口令/开发库名、账号口令不得空白；</li>
 *   <li>公告附件扫描 provider 必须 clamav 且 require-scan 开
 *       （清单第 8 项 / D0017 B4），附件根须为绝对路径（持久卷）；</li>
 * </ul>
 * 调度主开关只 env 化、默认关，开启时点待 Justin 拍板（清单第 1 项），
 * 本校验不强制开启，仅记录当前状态。违规信息只写配置项名与口径，
 * 永不回显密钥/口令原文。
 */
@Component
@Profile("prod")
public class ProdProfileStartupValidator implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(ProdProfileStartupValidator.class);

    private final Environment env;

    public ProdProfileStartupValidator(Environment env) {
        this.env = env;
    }

    @Override
    public void afterPropertiesSet() {
        List<String> violations = validate();
        if (!violations.isEmpty()) {
            throw new IllegalStateException("prod profile 启动校验未通过，拒绝启动："
                    + String.join("；", violations));
        }
        log.info("prod profile 启动校验通过（validate + Flyway 开 + legacy 关 + ClamAV 强制扫描；"
                + "调度主开关 fleex.scheduling.enabled={}，开启时点待拍板）",
                env.getProperty("fleex.scheduling.enabled", "false"));
    }

    /** 收集全部违规（空列表 = 通过）；包级可见供单测直调。 */
    List<String> validate() {
        List<String> violations = new ArrayList<>();

        for (String profile : env.getActiveProfiles()) {
            if ("dev".equals(profile) || "devseed".equals(profile)) {
                violations.add("prod 不得与 " + profile + " profile 同开");
            }
        }
        if (env.getProperty("fleex.security.legacy-header-mode", Boolean.class, false)) {
            violations.add("fleex.security.legacy-header-mode 必须为 false（过渡口径不入生产）");
        }
        String ddlAuto = env.getProperty("spring.jpa.hibernate.ddl-auto", "");
        if (!"validate".equalsIgnoreCase(ddlAuto.trim())) {
            violations.add("spring.jpa.hibernate.ddl-auto 必须为 validate（当前口径不合规，update 不带入生产）");
        }
        if (!env.getProperty("spring.flyway.enabled", Boolean.class, false)) {
            violations.add("spring.flyway.enabled 必须为 true（迁移为唯一结构变更通道）");
        }

        String credentialKey = env.getProperty("fleex.integration.credential-key", "");
        if (credentialKey.isBlank()) {
            violations.add("fleex.integration.credential-key 未注入（须经环境变量注入 base64 32 字节真实密钥）");
        } else if (CredentialCipher.DEV_PLACEHOLDER_KEY_B64.equals(credentialKey.trim())) {
            violations.add("fleex.integration.credential-key 为开发占位密钥（生产须注入真实密钥）");
        } else if (!isBase64Key32(credentialKey.trim())) {
            violations.add("fleex.integration.credential-key 须为 base64 编码的 32 字节密钥");
        }

        String dbUrl = env.getProperty("spring.datasource.url", "");
        if (dbUrl.isBlank()) {
            violations.add("spring.datasource.url 未注入（DB_URL）");
        } else if (dbUrl.contains("fleex_dev")) {
            violations.add("spring.datasource.url 指向开发库 fleex_dev（生产库名待部署定案）");
        }
        if (env.getProperty("spring.datasource.username", "").isBlank()) {
            violations.add("spring.datasource.username 未注入（DB_USERNAME）");
        }
        String dbPassword = env.getProperty("spring.datasource.password", "");
        if (dbPassword.isBlank()) {
            violations.add("spring.datasource.password 未注入（DB_PASSWORD）");
        } else if ("fleex".equals(dbPassword)) {
            violations.add("spring.datasource.password 为开发默认口令（生产须经环境注入真实口令）");
        }

        String scanProvider = env.getProperty("fleex.announcement.attachment.scan.provider", "");
        if (!"clamav".equalsIgnoreCase(scanProvider.trim())) {
            violations.add("fleex.announcement.attachment.scan.provider 必须为 clamav"
                    + "（D0017 B4，附件不以未扫描状态上线）");
        }
        if (!env.getProperty("fleex.announcement.attachment.require-scan", Boolean.class, false)) {
            violations.add("fleex.announcement.attachment.require-scan 必须为 true");
        }
        String storageRoot = env.getProperty("fleex.announcement.attachment.storage-root", "");
        if (storageRoot.isBlank() || !Path.of(storageRoot.trim()).isAbsolute()) {
            violations.add("fleex.announcement.attachment.storage-root 须为持久卷绝对路径"
                    + "（FLEEX_ANNOUNCEMENT_ATTACHMENT_ROOT，不得用代码目录/容器临时层）");
        }

        return violations;
    }

    private static boolean isBase64Key32(String value) {
        try {
            return Base64.getDecoder().decode(value).length == 32;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
