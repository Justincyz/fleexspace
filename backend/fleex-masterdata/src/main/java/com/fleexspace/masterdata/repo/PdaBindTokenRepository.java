package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.PdaBindToken;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/** PDA 绑定令牌仓储（OMP 签发、WMS 注册消费）。 */
public interface PdaBindTokenRepository extends JpaRepository<PdaBindToken, Long> {
    Optional<PdaBindToken> findByTenantIdAndTokenHash(Long tenantId, String tokenHash);
}
