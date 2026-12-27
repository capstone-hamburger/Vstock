package com.example.vstock.domain.order.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.user.entity.User;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class OrderBookControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EntityManager em;

    private User user;
    private Bot bot;
    private Stock stock;

    @BeforeEach
    void setUp() {
        user = new User("호가회원", "orderbook@test.com", "hash", 10_000_000L, 0L);
        stock = new Stock("호가종목", Sector.IT, 10_000L);
        em.persist(user);
        em.persist(stock);
        bot = em.createQuery("select b from Bot b", Bot.class).setMaxResults(1).getSingleResult();
    }

    @Test
    void 미체결_주문의_남은_수량을_가격별로_합쳐_최우선부터_다섯_단계씩_반환한다() throws Exception {
        // 매도: 10,010 ~ 10,060 여섯 단계 → 낮은 가격부터 다섯 단계
        for (int i = 1; i <= 6; i++) {
            persistUserOrder(OrderType.SELL, 10_000L + i * 10, i, 0);
        }
        persistBotOrder(OrderType.SELL, 10_010L, 4);
        // 매수: 회원 + 봇 같은 가격 합산, 일부 체결은 남은 수량만
        persistUserOrder(OrderType.BUY, 9_990L, 5, 2);
        persistBotOrder(OrderType.BUY, 9_990L, 7);
        persistUserOrder(OrderType.BUY, 9_980L, 2, 0);
        // 취소된 주문과 다른 종목은 빠진다
        Order canceled = Order.ofUser(user, stock, OrderType.BUY, 100, 9_995L);
        canceled.updateStatusToCanceled();
        em.persist(canceled);
        Stock other = new Stock("호가다른종목", Sector.IT, 10_000L);
        em.persist(other);
        em.persist(Order.ofUser(user, other, OrderType.BUY, 100, 9_999L));
        em.flush();

        mockMvc.perform(get("/stocks/{stockId}/orderbook", stock.getStockId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stockId").value(stock.getStockId()))
                .andExpect(jsonPath("$.asks.length()").value(5))
                .andExpect(jsonPath("$.asks[0].price").value(10_010))
                .andExpect(jsonPath("$.asks[0].quantity").value(5))
                .andExpect(jsonPath("$.asks[4].price").value(10_050))
                .andExpect(jsonPath("$.bids.length()").value(2))
                .andExpect(jsonPath("$.bids[0].price").value(9_990))
                .andExpect(jsonPath("$.bids[0].quantity").value(10))
                .andExpect(jsonPath("$.bids[1].price").value(9_980))
                .andExpect(jsonPath("$.bids[1].quantity").value(2));
    }

    @Test
    void 미체결_주문이_없으면_빈_호가를_반환하고_없는_종목은_404다() throws Exception {
        mockMvc.perform(get("/stocks/{stockId}/orderbook", stock.getStockId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.asks.length()").value(0))
                .andExpect(jsonPath("$.bids.length()").value(0));
        mockMvc.perform(get("/stocks/{stockId}/orderbook", Long.MAX_VALUE)).andExpect(status().isNotFound());
    }

    private void persistUserOrder(OrderType type, long price, int quantity, int filled) {
        Order order = Order.ofUser(user, stock, type, quantity, price);
        if (filled > 0) {
            order.applyFill(filled);
        }
        em.persist(order);
    }

    private void persistBotOrder(OrderType type, long price, int quantity) {
        em.persist(Order.ofBot(bot, stock, type, quantity, price));
    }
}
