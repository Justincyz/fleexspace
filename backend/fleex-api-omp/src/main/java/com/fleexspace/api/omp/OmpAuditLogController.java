package com.fleexspace.api.omp;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.platform.service.AuditService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * OMP：审计日志只读查询（OMS 账号/角色管理 REST 面补齐包，契约 OMP v1.0.45）。
 * QA 自动化 B8 缺口⑥（TC-WP01-015 操作日志腿）与 B7 缺口③（TC-WP09-008 费用单调整
 * 操作日志腿）为同一缺口：审计日志此前只落库、无查询端点，QA 只能 DbTool 只读回读。
 * 本端点开只读查询面：按对象（targetType/targetId）、动作（action）、操作者
 * （actorAccount）与时间窗筛选，分页口径与客户列表一致（page 0 起、size 1~200，
 * 非法回 400 明示）。审计日志只增不改，本面无任何写入口。
 */
@RestController
@RequestMapping("/api/omp/audit-logs")
public class OmpAuditLogController {

    private final AuditService auditService;

    public OmpAuditLogController(AuditService auditService) {
        this.auditService = auditService;
    }

    @GetMapping
    public ApiResponse<AuditService.AuditLogPage> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @RequestParam(required = false) String targetType,
                                                       @RequestParam(required = false) String targetId,
                                                       @RequestParam(required = false) String action,
                                                       @RequestParam(required = false) String actorAccount,
                                                       @RequestParam(required = false) String category,
                                                       @RequestParam(required = false) String actorType,
                                                       @RequestParam(required = false) String keyword,
                                                       @RequestParam(required = false) Instant from,
                                                       @RequestParam(required = false) Instant to,
                                                       @RequestParam(defaultValue = "0") int page,
                                                       @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(auditService.pageLogs(tenantId, category, actorType, keyword,
                targetType, targetId, action, actorAccount, from, to, page, size));
    }
}
