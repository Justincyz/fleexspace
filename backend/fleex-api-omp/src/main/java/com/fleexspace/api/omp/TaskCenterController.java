package com.fleexspace.api.omp;

import com.fleexspace.billing.domain.AsyncTask;
import com.fleexspace.billing.service.TaskCenterService;
import com.fleexspace.common.api.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * OMP：任务中心查询（WP-09 任务记录，WP-10 契约轮次落 REST）。
 * 导出/重算等异步任务在此查状态与结果；失败任务的 failureReason 为服务层明示文案原文。
 */
@RestController
@RequestMapping("/api/omp/tasks")
public class TaskCenterController {

    private final TaskCenterService taskCenterService;

    public TaskCenterController(TaskCenterService taskCenterService) {
        this.taskCenterService = taskCenterService;
    }

    @GetMapping
    public ApiResponse<List<AsyncTask>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                             @RequestParam(required = false) AsyncTask.Type type) {
        return ApiResponse.ok(type == null ? taskCenterService.listTasks(tenantId)
                : taskCenterService.listTasks(tenantId, type));
    }

    @GetMapping("/{id}")
    public ApiResponse<AsyncTask> get(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(taskCenterService.getTask(tenantId, id));
    }
}
