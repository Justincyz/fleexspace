package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.SequenceCounter;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface SequenceCounterRepository extends JpaRepository<SequenceCounter, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from SequenceCounter s where s.tenantId = :tenantId and s.seqName = :seqName")
    Optional<SequenceCounter> findForUpdate(@Param("tenantId") Long tenantId, @Param("seqName") String seqName);
}
