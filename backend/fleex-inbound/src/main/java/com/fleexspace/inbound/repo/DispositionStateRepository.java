package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.DispositionState;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DispositionStateRepository extends JpaRepository<DispositionState, Long> {

    List<DispositionState> findByTenantIdOrderBySortOrderAscIdAsc(Long tenantId);

    Optional<DispositionState> findByTenantIdAndCode(Long tenantId, String code);

    Optional<DispositionState> findByTenantIdAndId(Long tenantId, Long id);

    List<DispositionState> findByTenantIdAndActionType(Long tenantId, DispositionState.ActionType actionType);

    List<DispositionState> findByTenantIdAndScopeOrderBySortOrderAscIdAsc(Long tenantId, DispositionState.Scope scope);

    List<DispositionState> findByTenantIdAndActionTypeAndScope(Long tenantId, DispositionState.ActionType actionType,
                                                               DispositionState.Scope scope);
}
