package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.ResponsibilityVacuumTodo;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ResponsibilityVacuumTodoRepository extends JpaRepository<ResponsibilityVacuumTodo, Long> {
    Optional<ResponsibilityVacuumTodo> findByTenantIdAndId(Long tenantId, Long id);

    List<ResponsibilityVacuumTodo> findByTenantIdOrderByIdDesc(Long tenantId);

    List<ResponsibilityVacuumTodo> findByTenantIdAndStatusOrderByIdDesc(
            Long tenantId, ResponsibilityVacuumTodo.Status status);

    List<ResponsibilityVacuumTodo> findByTenantIdAndEmployeeIdOrderByIdDesc(Long tenantId, Long employeeId);

    List<ResponsibilityVacuumTodo> findByTenantIdAndEmployeeIdAndStatusOrderByIdDesc(
            Long tenantId, Long employeeId, ResponsibilityVacuumTodo.Status status);
}
