package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.VerificationChallenge;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface VerificationChallengeRepository extends JpaRepository<VerificationChallenge, Long> {

    Optional<VerificationChallenge> findByTenantIdAndId(Long tenantId, Long id);

    List<VerificationChallenge> findByTenantIdAndAccountId(Long tenantId, Long accountId);
}
