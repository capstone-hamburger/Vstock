package com.example.vstock.domain.order.event;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.order.service.OrderStreamPublisher;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.user.entity.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class OrderChangeListenerTest {

    private final OrderStreamPublisher publisher = mock(OrderStreamPublisher.class);
    private final OrderChangeListener listener = new OrderChangeListener(provider(publisher));
    private final Stock stock = new Stock("종목", Sector.IT, 10_000L);

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void 트랜잭션_안의_회원_주문_변경은_커밋한_뒤에만_알린다() {
        Order order = userOrder();
        TransactionSynchronizationManager.initSynchronization();

        listener.onChange(order);
        verify(publisher, never()).markChanged(7L, 11L);

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(publisher).markChanged(7L, 11L);
    }

    @Test
    void 롤백되면_알리지_않는다() {
        Order order = userOrder();
        TransactionSynchronizationManager.initSynchronization();

        listener.onChange(order);
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        verifyNoInteractions(publisher);
    }

    @Test
    void 봇_주문은_알리지_않는다() {
        Bot bot = mock(Bot.class);
        listener.onChange(Order.ofBot(bot, stock, OrderType.SELL, 1, 10_000L));

        verifyNoInteractions(publisher);
    }

    @Test
    void 발행기가_없는_컨텍스트에서는_아무것도_하지_않는다() {
        new OrderChangeListener(provider(null)).onChange(userOrder());

        verifyNoInteractions(publisher);
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<OrderStreamPublisher> provider(OrderStreamPublisher value) {
        ObjectProvider<OrderStreamPublisher> provider = mock(ObjectProvider.class);
        org.mockito.Mockito.when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    private Order userOrder() {
        User user = new User("회원", "listener@test.com", "hash", 1_000_000L, 1_000_000L);
        ReflectionTestUtils.setField(user, "userId", 7L);
        Order order = Order.ofUser(user, stock, OrderType.BUY, 1, 10_000L);
        ReflectionTestUtils.setField(order, "orderId", 11L);
        return order;
    }
}
