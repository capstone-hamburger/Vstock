package com.example.vstock.infra.engine;

import com.example.vstock.infra.engine.dto.EngineResponse;
import com.example.vstock.infra.engine.entity.EngineRequestType;
import com.example.vstock.infra.engine.entity.EngineResult;
import com.example.vstock.infra.engine.repository.EngineResultRepository;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 수신함 저장·실패 기록. 정산 트랜잭션과 분리하려고 항상 새 트랜잭션에서 실행한다. */
@Service
@RequiredArgsConstructor
public class EngineResultService {

    private final EngineResultRepository engineResultRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long createEngineResult(long stockId, long orderId, EngineRequestType type, EngineResponse response) {
        return engineResultRepository.save(new EngineResult(response.engineSessionId(), stockId, orderId, type,
                response.payload())).getEngineResultId();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int updateEngineResultFailure(Long engineResultId, Throwable error) {
        return engineResultRepository.findByIdForUpdate(engineResultId).filter(result -> !result.isProcessed())
                .map(result -> {
                    result.updateFailure(error.getClass().getSimpleName() + ": " + error.getMessage());
                    return result.getAttempts();
                }).orElse(0);
    }

    @Transactional(readOnly = true)
    public Optional<EngineResult> findFirstUnprocessed(Long stockId) {
        return engineResultRepository.findFirstByStockIdAndProcessedFalseOrderByEngineResultIdAsc(stockId);
    }

    public Long findLastTradePrice(long stockId) {
        return engineResultRepository.findLastTradePrice(stockId);
    }
}
