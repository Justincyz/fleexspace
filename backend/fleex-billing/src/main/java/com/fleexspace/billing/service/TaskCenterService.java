package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.AsyncTask;
import com.fleexspace.billing.repo.AsyncTaskRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 任务中心（规格 §9.1 / TC-WP09-015，WP-09）：导出与重新计费的任务记录同源本服务——
 * 「重新计费任务」页签 = type=RECALCULATION 过滤，「任务列表」页签 = 全部。
 * 失败任务必须留记录与原因（TC-WP09-006），故失败经 recordFailure 落库而非只抛异常。
 */
@Service
public class TaskCenterService {

    private final AsyncTaskRepository taskRepository;

    public TaskCenterService(AsyncTaskRepository taskRepository) {
        this.taskRepository = taskRepository;
    }

    @Transactional
    public AsyncTask record(Long tenantId, AsyncTask.Type type, AsyncTask.Status status, String dataSource,
                            int docCount, int successCount, int failureCount, String failureReason,
                            String fileName, byte[] fileContent, String operator) {
        AsyncTask task = new AsyncTask();
        task.setTenantId(tenantId);
        task.setType(type);
        task.setStatus(status);
        task.setDataSource(dataSource);
        task.setDocCount(docCount);
        task.setSuccessCount(successCount);
        task.setFailureCount(failureCount);
        task.setFailureReason(failureReason);
        task.setFileName(fileName);
        task.setFileContent(fileContent);
        task.setCreatedBy(operator);
        task.setUpdatedBy(operator);
        return taskRepository.save(task);
    }

    @Transactional(readOnly = true)
    public AsyncTask getTask(Long tenantId, Long taskId) {
        return taskRepository.findByTenantIdAndId(tenantId, taskId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "任务不存在: " + taskId));
    }

    /** 任务列表页签（全部任务，最新在前）。 */
    @Transactional(readOnly = true)
    public List<AsyncTask> listTasks(Long tenantId) {
        return taskRepository.findByTenantIdOrderByIdDesc(tenantId);
    }

    /** 按类型页签（如重新计费任务）。 */
    @Transactional(readOnly = true)
    public List<AsyncTask> listTasks(Long tenantId, AsyncTask.Type type) {
        return taskRepository.findByTenantIdAndTypeOrderByIdDesc(tenantId, type);
    }
}
