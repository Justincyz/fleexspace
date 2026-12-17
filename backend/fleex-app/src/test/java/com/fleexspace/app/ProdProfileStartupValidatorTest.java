package com.fleexspace.app;

import com.fleexspace.app.config.ProdProfileStartupValidator;
import com.fleexspace.integration.service.CredentialCipher;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

import java.util.Base64;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * prod profile 预备（2026-12-17 Infra，生产部署就绪清单推荐默认）：
 * application-prod.yml 口径钉住 + 启动校验违规拒绝（不回显秘密原文）。
 * 纯单测，不起 Spring 上下文/数据库；部署拍板项（环境/调度开启时点/
 * 密钥保管人等）不在本类断言范围，见 application-prod.yml 头注。
 */
class ProdProfileStartupValidatorTest {

    /** 测试用真实形态密钥（32 字节 base64，非生产密钥）。 */
    private static final String TEST_KEY_B64 =
            Base64.getEncoder().encodeToString(new byte[32]);

    private MockEnvironment validProdEnv() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        env.setProperty("fleex.security.legacy-header-mode", "false");
        env.setProperty("spring.jpa.hibernate.ddl-auto", "validate");
        env.setProperty("spring.flyway.enabled", "true");
        env.setProperty("fleex.integration.credential-key", TEST_KEY_B64);
        env.setProperty("spring.datasource.url", "jdbc:postgresql://localhost:5432/fleex_prod");
        env.setProperty("spring.datasource.username", "fleex_prod_app");
        env.setProperty("spring.datasource.password", "test-only-password");
        env.setProperty("fleex.announcement.attachment.scan.provider", "clamav");
        env.setProperty("fleex.announcement.attachment.require-scan", "true");
        env.setProperty("fleex.announcement.attachment.storage-root",
                "/var/lib/fleexspace/announcement-attachments");
        return env;
    }

    @Test
    void validProdConfig_passes() {
        new ProdProfileStartupValidator(validProdEnv()).afterPropertiesSet();
    }

    @Test
    void placeholderOrBlankCredentialKey_rejected() {
        MockEnvironment placeholder = validProdEnv();
        placeholder.setProperty("fleex.integration.credential-key",
                CredentialCipher.DEV_PLACEHOLDER_KEY_B64);
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new ProdProfileStartupValidator(placeholder).afterPropertiesSet());
        assertTrue(e.getMessage().contains("占位"), e.getMessage());

        MockEnvironment blank = validProdEnv();
        blank.setProperty("fleex.integration.credential-key", "  ");
        assertThrows(IllegalStateException.class,
                () -> new ProdProfileStartupValidator(blank).afterPropertiesSet());

        MockEnvironment malformed = validProdEnv();
        malformed.setProperty("fleex.integration.credential-key", "not-base64-32-bytes!!");
        assertThrows(IllegalStateException.class,
                () -> new ProdProfileStartupValidator(malformed).afterPropertiesSet());
    }

    @Test
    void legacyDevProfileAndDdlViolations_rejected() {
        MockEnvironment legacy = validProdEnv();
        legacy.setProperty("fleex.security.legacy-header-mode", "true");
        assertThrows(IllegalStateException.class,
                () -> new ProdProfileStartupValidator(legacy).afterPropertiesSet());

        MockEnvironment devSeed = validProdEnv();
        devSeed.setActiveProfiles("prod", "devseed");
        assertThrows(IllegalStateException.class,
                () -> new ProdProfileStartupValidator(devSeed).afterPropertiesSet());

        MockEnvironment ddl = validProdEnv();
        ddl.setProperty("spring.jpa.hibernate.ddl-auto", "update");
        ddl.setProperty("spring.flyway.enabled", "false");
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new ProdProfileStartupValidator(ddl).afterPropertiesSet());
        // 违规聚合明示：两项同报，不逐项挤牙膏
        assertTrue(e.getMessage().contains("ddl-auto"), e.getMessage());
        assertTrue(e.getMessage().contains("flyway"), e.getMessage());
    }

    @Test
    void scanAndStorageAndDatasourceViolations_rejectedWithoutSecretEcho() {
        MockEnvironment env = validProdEnv();
        env.setProperty("fleex.announcement.attachment.scan.provider", "noop");
        env.setProperty("fleex.announcement.attachment.require-scan", "false");
        env.setProperty("fleex.announcement.attachment.storage-root",
                "./data/announcement-attachments");
        env.setProperty("spring.datasource.url", "jdbc:postgresql://localhost:5432/fleex_dev");
        env.setProperty("spring.datasource.password", "fleex");
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new ProdProfileStartupValidator(env).afterPropertiesSet());
        assertTrue(e.getMessage().contains("clamav"), e.getMessage());
        assertTrue(e.getMessage().contains("require-scan"), e.getMessage());
        assertTrue(e.getMessage().contains("storage-root"), e.getMessage());
        assertTrue(e.getMessage().contains("fleex_dev"), e.getMessage());
        // 口令原文不回显（开发默认口令字面量不出现在违规信息中）
        assertFalse(e.getMessage().contains("password 为 fleex"), e.getMessage());
    }

    @Test
    void prodYaml_pinsChecklistDefaults() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application-prod.yml"));
        Properties props = yaml.getObject();
        assertEquals("validate", props.getProperty("spring.jpa.hibernate.ddl-auto"));
        assertEquals("true", props.getProperty("spring.flyway.enabled"));
        assertEquals("true", props.getProperty("spring.flyway.validate-on-migrate"));
        assertEquals("false", props.getProperty("spring.flyway.baseline-on-migrate"));
        assertEquals("false", props.getProperty("fleex.security.legacy-header-mode"));
        assertEquals("clamav",
                props.getProperty("fleex.announcement.attachment.scan.provider"));
        assertEquals("true",
                props.getProperty("fleex.announcement.attachment.require-scan"));
        // 调度开关 env 化、默认关（开启时点待 Justin 拍板）
        assertEquals("${FLEEX_SCHEDULING_ENABLED:false}",
                props.getProperty("fleex.scheduling.enabled"));
        // 密钥/数据源/附件根无默认值：缺失环境注入即启动失败，不回落开发口径
        assertEquals("${FLEEX_INTEGRATION_CREDENTIAL_KEY}",
                props.getProperty("fleex.integration.credential-key"));
        assertEquals("${DB_URL}", props.getProperty("spring.datasource.url"));
        assertEquals("${DB_USERNAME}", props.getProperty("spring.datasource.username"));
        assertEquals("${DB_PASSWORD}", props.getProperty("spring.datasource.password"));
        assertEquals("${FLEEX_ANNOUNCEMENT_ATTACHMENT_ROOT}",
                props.getProperty("fleex.announcement.attachment.storage-root"));
        assertEquals("never", props.getProperty("management.endpoint.health.show-details"));
    }

    @Test
    void validatorOnlyAssembledUnderProdProfile() {
        // 非 prod 环境不装配校验器：开发占位口径不受影响（注解口径钉住）
        org.springframework.context.annotation.Profile profile =
                ProdProfileStartupValidator.class.getAnnotation(
                        org.springframework.context.annotation.Profile.class);
        assertEquals(1, profile.value().length);
        assertEquals("prod", profile.value()[0]);
        // StandardEnvironment 无 prod 时校验器 bean 不存在由 Spring 按注解保证，
        // 此处仅确认类可由 Environment 构造（装配签名稳定）
        new ProdProfileStartupValidator(new StandardEnvironment());
    }
}
