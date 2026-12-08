package com.fleexspace.app;

import jakarta.validation.Valid;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * D-21-01 防回归结构守卫（机械核查）：三端全部 @RestController 的每个 @RequestBody
 * 参数必须同时带 @Valid——DTO 上的 @NotNull/@NotBlank 只有经 @Valid 触发才在 REST 层
 * 生效，漏标即重演 D-21-01（契约 required 字段省略穿透落库回 500）。
 * 本测试不启 Spring 上下文，纯反射扫描 com.fleexspace.api 三个包，新端点漏标直接红灯。
 */
class RestValidationGuardTest {

    @Test
    void allRequestBodyParametersCarryValid() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<String> violations = new ArrayList<>();
        int controllers = 0;
        int bodyParams = 0;
        for (BeanDefinition bd : scanner.findCandidateComponents("com.fleexspace.api")) {
            Class<?> clazz = Class.forName(bd.getBeanClassName());
            controllers++;
            for (Method m : clazz.getDeclaredMethods()) {
                for (Parameter p : m.getParameters()) {
                    if (p.isAnnotationPresent(RequestBody.class)) {
                        bodyParams++;
                        if (!p.isAnnotationPresent(Valid.class)) {
                            violations.add(clazz.getSimpleName() + "." + m.getName()
                                    + "(" + p.getType().getSimpleName() + ")");
                        }
                    }
                }
            }
        }
        assertTrue(controllers > 0, "未扫描到任何控制器，守卫失效");
        assertTrue(bodyParams > 0, "未扫描到任何 @RequestBody 参数，守卫失效");
        if (!violations.isEmpty()) {
            fail("@RequestBody 参数缺 @Valid（D-21-01 防回归）：" + String.join("、", violations));
        }
    }
}
