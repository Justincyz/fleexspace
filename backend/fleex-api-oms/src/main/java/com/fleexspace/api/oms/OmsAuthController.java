package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.service.OmsAuthService;
import com.fleexspace.platform.domain.OmsAccount;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** OMS：登录（停用拦截口径见 OmsAuthService / 开发文档 §33）。 */
@RestController
@RequestMapping("/api/oms/auth")
public class OmsAuthController {

    private final OmsAuthService authService;

    public OmsAuthController(OmsAuthService authService) {
        this.authService = authService;
    }

    public record LoginRequest(@NotBlank String account, @NotBlank String password) {
    }

    public record LoginView(String account, String type, Long customerId) {
    }

    @PostMapping("/login")
    public ApiResponse<LoginView> login(@RequestHeader("X-Tenant-Id") Long tenantId,
                                        @RequestBody LoginRequest req) {
        OmsAccount acc = authService.login(tenantId, req.account(), req.password());
        return ApiResponse.ok(new LoginView(acc.getAccount(), acc.getType().name(), acc.getCustomerId()));
    }
}
