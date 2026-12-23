package com.example.vstock.domain.bot.repository;

import com.example.vstock.domain.bot.entity.BotHolding;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.stock.entity.Stock;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface BotHoldingRepository extends JpaRepository<BotHolding, Long> {

    /** 잠그지 않는 조회. 의사결정 때 매도 가능 수량을 볼 때 쓴다. */
    Optional<BotHolding> findByPersonaAndStock(Persona persona, Stock stock);

    /** 수량을 바꿀 때 쓰는 잠금 조회. 같은 페르소나의 매수·매도 봇과 체결 반영이 동시에 고치지 못하게 한다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from BotHolding h where h.persona = :persona and h.stock = :stock")
    Optional<BotHolding> findForUpdateByPersonaAndStock(@Param("persona") Persona persona, @Param("stock") Stock stock);

    /** 종목의 봇 보유 수량 합 (검증 지표). 보유 행이 없으면 0. */
    @Query("select coalesce(sum(h.quantity), 0L) from BotHolding h where h.stock = :stock")
    long sumQuantityByStock(@Param("stock") Stock stock);
}
