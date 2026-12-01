package com.example.vstock.infra.engine.repository;

import com.example.vstock.infra.engine.entity.EngineResult;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EngineResultRepository extends JpaRepository<EngineResult, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from EngineResult r where r.engineResultId = :id")
    Optional<EngineResult> findByIdForUpdate(@Param("id") Long id);

    List<EngineResult> findTop100ByProcessedFalseAndAttemptsLessThanOrderByEngineResultIdAsc(int maxAttempts);

    List<EngineResult> findTop100ByStockIdAndProcessedFalseAndAttemptsLessThanOrderByEngineResultIdAsc(
            Long stockId, int maxAttempts);
}
