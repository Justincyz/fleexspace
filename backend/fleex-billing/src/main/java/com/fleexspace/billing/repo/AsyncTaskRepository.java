package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.AsyncTask;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AsyncTaskRepository extends JpaRepository<AsyncTask, Long> {

    Optional<AsyncTask> findByTenantIdAndId(Long tenantId, Long id);

    /** 任务中心「任务列表」页签（全部类型）。 */
    List<AsyncTask> findByTenantIdOrderByIdDesc(Long tenantId);

    /** 任务中心「重新计费任务」页签（按类型过滤）。 */
    List<AsyncTask> findByTenantIdAndTypeOrderByIdDesc(Long tenantId, AsyncTask.Type type);
}
