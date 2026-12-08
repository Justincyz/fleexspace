package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.AuthSession;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AuthSessionRepository extends JpaRepository<AuthSession, Long> {

    Optional<AuthSession> findByTokenHash(String tokenHash);

    List<AuthSession> findByTenantIdAndPrincipalTypeAndPrincipalIdAndActiveTrue(
            Long tenantId, AuthSession.PrincipalType principalType, Long principalId);
}
