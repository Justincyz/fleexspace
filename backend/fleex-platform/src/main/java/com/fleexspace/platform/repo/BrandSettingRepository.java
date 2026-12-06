package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.BrandSetting;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface BrandSettingRepository extends JpaRepository<BrandSetting, Long> {

    Optional<BrandSetting> findByTenantId(Long tenantId);
}
