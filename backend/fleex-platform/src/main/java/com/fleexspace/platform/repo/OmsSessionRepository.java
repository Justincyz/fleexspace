package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.OmsSession;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface OmsSessionRepository extends JpaRepository<OmsSession, Long> {

    Optional<OmsSession> findByTenantIdAndToken(Long tenantId, String token);

    /** 同一员工全部活跃 SSO 会话（互斥挤下线用） */
    List<OmsSession> findByTenantIdAndSsoOperatorAndLoginTypeAndActiveTrue(
            Long tenantId, String ssoOperator, OmsSession.LoginType loginType);

    List<OmsSession> findByTenantIdAndAccountIdAndActiveTrue(Long tenantId, Long accountId);
}
