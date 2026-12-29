package com.example.vstock.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.vstock.domain.order.dto.CreateOrderRequest;
import com.example.vstock.domain.order.dto.OrderResponse;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.order.service.OrderService;
import com.example.vstock.domain.stock.event.TradeEvent;
import com.example.vstock.domain.trade.entity.Trade;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.userstock.entity.UserStock;
import com.example.vstock.infra.engine.EngineGateway;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 엔진을 켠 통합 테스트 공통 부분. 격리된 MySQL에 고정 ID 종목을 만들고, 테스트가 만든 회원·주문·체결을
 * 테스트가 끝나면 지운다. 엔진 호출이 DB 커밋 뒤에 일어나므로 테스트 트랜잭션을 쓰지 않는다.
 */
public abstract class EngineIntegrationSupport {

    @Autowired
    protected OrderService orderService;

    @Autowired
    protected EngineGateway gateway;

    @Autowired
    protected TransactionTemplate transactions;

    @Autowired
    protected EntityManager em;

    @Autowired
    protected TradeEventRecorder tradeEvents;

    private final List<Long> userIds = new ArrayList<>();

    protected abstract long stockId();

    protected void createStockIfAbsent() {
        transactions.executeWithoutResult(status -> em.createNativeQuery("""
                insert ignore into stocks (stock_id, name, sector, current_price, base_price, created_at, updated_at)
                values (:id, :name, 'IT', 10000, 10000, now(), now())
                """).setParameter("id", stockId()).setParameter("name", "엔진연동-" + stockId()).executeUpdate());
    }

    @AfterEach
    void cleanUpEngineData() {
        transactions.executeWithoutResult(status -> {
            em.createQuery("delete from OrderSubmission s where s.userId in :users")
                    .setParameter("users", userIds).executeUpdate();
            em.createNativeQuery("delete from trades where stock_id = :id").setParameter("id", stockId()).executeUpdate();
            em.createNativeQuery("delete from engine_results where stock_id = :id").setParameter("id", stockId())
                    .executeUpdate();
            em.createNativeQuery("delete from orders where stock_id = :id").setParameter("id", stockId()).executeUpdate();
            em.createNativeQuery("delete from bot_holdings where stock_id = :id").setParameter("id", stockId())
                    .executeUpdate();
            em.createNativeQuery("delete from user_stocks where stock_id = :id").setParameter("id", stockId())
                    .executeUpdate();
            for (Long userId : userIds) {
                em.createNativeQuery("delete from users where user_id = :id").setParameter("id", userId).executeUpdate();
            }
        });
        userIds.clear();
        tradeEvents.clear();
    }

    protected long createUser(long balance, int holding, long averagePrice) {
        Long userId = transactions.execute(status -> {
            User user = new User("엔진연동", UUID.randomUUID() + "@engine.test", "password", balance, 0L);
            em.persist(user);
            if (holding > 0) {
                em.persist(new UserStock(user, em.getReference(com.example.vstock.domain.stock.entity.Stock.class,
                        stockId()), holding, averagePrice));
            }
            return user.getUserId();
        });
        userIds.add(userId);
        return userId;
    }

    protected OrderResponse buy(long userId, int quantity, long price) {
        return orderService.createOrder(userId, new CreateOrderRequest(stockId(), OrderType.BUY, quantity, price));
    }

    protected OrderResponse sell(long userId, int quantity, long price) {
        return orderService.createOrder(userId, new CreateOrderRequest(stockId(), OrderType.SELL, quantity, price));
    }

    protected Order order(long orderId) {
        return transactions.execute(status -> {
            Order order = em.find(Order.class, orderId);
            em.detach(order);
            return order;
        });
    }

    protected long balance(long userId) {
        return transactions.execute(status -> em.find(User.class, userId).getBalance());
    }

    protected UserStock holding(long userId) {
        return transactions.execute(status -> em.createQuery(
                        "select h from UserStock h where h.user.userId = :u and h.stock.stockId = :s", UserStock.class)
                .setParameter("u", userId).setParameter("s", stockId())
                .getResultStream().findFirst().orElse(null));
    }

    protected int holdingQuantity(long userId) {
        UserStock holding = holding(userId);
        return holding == null ? 0 : holding.getQuantity();
    }

    protected List<Trade> trades() {
        return transactions.execute(status -> em.createQuery(
                        "select t from Trade t where t.stock.stockId = :s order by t.tradeId", Trade.class)
                .setParameter("s", stockId()).getResultList());
    }

    protected long filledBy(long orderId) {
        return trades().stream()
                .filter(t -> t.getBuyOrderId() == orderId || t.getSellOrderId() == orderId)
                .mapToLong(Trade::getQuantity).sum();
    }

    protected void awaitReady() {
        await("엔진 준비", () -> gateway.isReady(stockId()), Duration.ofSeconds(15));
    }

    protected static void await(String what, BooleanSupplier condition, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        assertThat(condition.getAsBoolean()).as(what).isTrue();
    }

    /** 커밋 후 발행된 체결 이벤트를 모은다. 시세·봉 리스너와 같은 시점(AFTER_COMMIT)이다. */
    public static class TradeEventRecorder {

        private final List<TradeEvent> events = new CopyOnWriteArrayList<>();

        @TransactionalEventListener(fallbackExecution = true)
        public void onTrade(TradeEvent event) {
            events.add(event);
        }

        public List<TradeEvent> forStock(long stockId) {
            return events.stream().filter(e -> e.stockId() == stockId).toList();
        }

        public void clear() {
            events.clear();
        }
    }

    @TestConfiguration
    public static class RecorderConfig {

        @Bean
        TradeEventRecorder tradeEventRecorder() {
            return new TradeEventRecorder();
        }
    }
}
