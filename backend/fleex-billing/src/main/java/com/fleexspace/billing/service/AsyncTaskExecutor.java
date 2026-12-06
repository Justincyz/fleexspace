package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.AsyncTask;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * 任务中心异步执行器（WP-10 装配轮次，承接 WP-09 §13 接续点）：
 * WP-09 的任务执行为「调用内同步完成并落记录」；本执行器把执行搬到受管线程池
 * （fleex-app 装配的 fleexTaskExecutor），任务的字段口径与终态口径（SUCCESS/FAILED +
 * 失败原因落记录）与 WP-09 完全一致——变的只是执行线程与调度方式，不变的是记录语义。
 *
 * <p>装配口径：按名注入 fleexTaskExecutor；模块独立上下文（计费包自测、无应用装配）下
 * 该 Bean 不存在时回落同步执行器，保证模块上下文可独立启动、行为等价（同步完成）。
 */
@Service
public class AsyncTaskExecutor {

    private final TaskExecutor taskExecutor;

    public AsyncTaskExecutor(@Qualifier("fleexTaskExecutor") ObjectProvider<TaskExecutor> executorProvider) {
        this.taskExecutor = executorProvider.getIfAvailable(SyncTaskExecutor::new);
    }

    /**
     * 提交一项任务执行并返回 Future：job 内部完成实际工作并落终态记录
     * （如 BillService.exportBill / FeeDocumentRecalculationService.recalculate），
     * 其返回的 AsyncTask 即任务中心记录。job 抛出的业务异常在 Future 中透传，
     * 由调用方（REST 层）按统一异常口径处理。
     */
    public CompletableFuture<AsyncTask> submit(Supplier<AsyncTask> job) {
        return CompletableFuture.supplyAsync(job, taskExecutor);
    }

    /** 当前执行器是否为受管线程池（装配核验用：应用上下文应为 true，模块独立上下文为 false）。 */
    public boolean isPooled() {
        return !(taskExecutor instanceof SyncTaskExecutor);
    }
}
