package com.example.vstock.infra.engine.repository;

import com.example.vstock.infra.engine.entity.EngineResult;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EngineResultRepository extends JpaRepository<EngineResult, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from EngineResult r where r.engineResultId = :id")
    Optional<EngineResult> findByIdForUpdate(@Param("id") Long id);

    Optional<EngineResult> findFirstByStockIdAndProcessedFalseOrderByEngineResultIdAsc(Long stockId);

    /** 봇 체결이 trades에서 정리된 뒤에도 수신 순서상 마지막 체결가를 확인한다. */
    @Query(value = """
            select cast(json_extract(payload, '$.trades[last].price') as signed)
            from engine_results
            where stock_id = :stockId and processed = true and json_length(payload, '$.trades') > 0
            order by engine_result_id desc limit 1
            """, nativeQuery = true)
    Long findLastTradePrice(@Param("stockId") Long stockId);

    @Query("""
            select count(r) > 0 from EngineResult r
            where r.stockId = :stockId and r.processed = false and r.engineResultId < :id
            """)
    boolean findEarlierUnprocessedPresent(@Param("stockId") Long stockId, @Param("id") Long engineResultId);
}
