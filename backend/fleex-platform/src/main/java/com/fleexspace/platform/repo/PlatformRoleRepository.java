package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.PlatformRole;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PlatformRoleRepository extends JpaRepository<PlatformRole, Long> {
    Optional<PlatformRole> findByTenantIdAndName(Long tenantId, String name);
    boolean existsByTenantIdAndName(Long tenantId, String name);
    Optional<PlatformRole> findByTenantIdAndId(Long tenantId, Long id);
    List<PlatformRole> findByTenantIdOrderByIdAsc(Long tenantId);
}
