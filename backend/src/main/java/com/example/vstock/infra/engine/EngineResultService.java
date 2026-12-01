package com.example.vstock.infra.engine;

import com.example.vstock.infra.engine.dto.EngineResponse;
import com.example.vstock.infra.engine.entity.EngineRequestType;
import com.example.vstock.infra.engine.entity.EngineResult;
import com.example.vstock.infra.engine.repository.EngineResultRepository;
import java.util.List;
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
    public void updateEngineResultFailure(Long engineResultId, Throwable error) {
        engineResultRepository.findById(engineResultId)
                .ifPresent(result -> result.updateFailure(error.getClass().getSimpleName() + ": " + error.getMessage()));
    }

    /** 아직 반영하지 못한 응답. 계속 실패한 행({@code maxAttempts} 이상)은 수동 확인 대상으로 남긴다. */
    @Transactional(readOnly = true)
    public List<Long> findUnprocessedIds(Long stockId, int maxAttempts) {
        List<EngineResult> rows = stockId == null
                ? engineResultRepository.findTop100ByProcessedFalseAndAttemptsLessThanOrderByEngineResultIdAsc(maxAttempts)
                : engineResultRepository.findTop100ByStockIdAndProcessedFalseAndAttemptsLessThanOrderByEngineResultIdAsc(
                        stockId, maxAttempts);
        return rows.stream().map(EngineResult::getEngineResultId).toList();
    }
}
