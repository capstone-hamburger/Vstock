package com.example.vstock.domain.userstock.repository;

import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.userstock.entity.UserStock;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserStockRepository extends JpaRepository<UserStock, Long> {

    Optional<UserStock> findByUserAndStock(User user, Stock stock);

    /** 수량이 남은 보유 종목. 종목을 함께 읽는다. */
    @Query("""
            select us from UserStock us join fetch us.stock s
            where us.user.userId = :userId and us.quantity > 0
            order by s.stockId asc
            """)
    List<UserStock> findAllHoldingsByUserId(@Param("userId") Long userId);

    /** 모든 회원의 수량이 남은 보유 종목. 회원·종목을 함께 읽는다. */
    @Query("select us from UserStock us join fetch us.user join fetch us.stock where us.quantity > 0")
    List<UserStock> findAllHoldings();
}
