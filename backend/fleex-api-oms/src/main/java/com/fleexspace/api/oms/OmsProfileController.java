package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.platform.service.OmsAccountService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
* OMS：个人中心（F5 定案）——回显的联系方式。
* 骨架期以 account 参数标识当前账号；正式鉴权接入后改为从令牌取账号。
*/
@RestController
@RequestMapping("/api/oms/profile")
public class OmsProfileController {

private final OmsAccountService accountService;

public OmsProfileController(OmsAccountService accountService) {
this.accountService = accountService;
}

@GetMapping
public ApiResponse<OmsAccountService.ProfileView> profile(@RequestHeader("X-Tenant-Id") Long tenantId,
@RequestParam String account) {
return ApiResponse.ok(accountService.getProfile(tenantId, account));
}
}
