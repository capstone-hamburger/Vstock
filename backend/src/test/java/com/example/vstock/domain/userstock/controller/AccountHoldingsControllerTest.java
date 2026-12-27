package com.example.vstock.domain.userstock.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.service.LatestPriceStore;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.userstock.entity.UserStock;
import com.example.vstock.global.security.JwtTokenProvider;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AccountHoldingsControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EntityManager em;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private LatestPriceStore latestPriceStore;

    private User user;
    private Stock held;
    private Stock other;

    @BeforeEach
    void setUp() {
        user = new User("자산회원", "asset@test.com", "hash", 1_000_000L, 1_000_000L);
        held = new Stock("자산보유종목", Sector.IT, 10_000L);
        other = new Stock("자산다른종목", Sector.FINANCE, 5_000L);
        em.persist(user);
        em.persist(held);
        em.persist(other);
        em.persist(new UserStock(user, held, 10, 9_000L));
        em.persist(new UserStock(user, other, 0, 5_000L));
        em.flush();
        latestPriceStore.update(held.getStockId(), 11_000L, Instant.now());
    }

    @Test
    void 보유_종목은_수량이_남은_종목만_평가_손익과_매도_가능_수량을_함께_반환한다() throws Exception {
        persistOrder(user, held, OrderType.SELL, 4, 1);
        persistCanceledSell(user, held, 5);

        mockMvc.perform(authorized(get("/users/me/stocks")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stocks.length()").value(1))
                .andExpect(jsonPath("$.stocks[0].stockId").value(held.getStockId()))
                .andExpect(jsonPath("$.stocks[0].stockName").value("자산보유종목"))
                .andExpect(jsonPath("$.stocks[0].quantity").value(10))
                .andExpect(jsonPath("$.stocks[0].reservedQuantity").value(3))
                .andExpect(jsonPath("$.stocks[0].availableQuantity").value(7))
                .andExpect(jsonPath("$.stocks[0].averagePrice").value(9_000))
                .andExpect(jsonPath("$.stocks[0].currentPrice").value(11_000))
                .andExpect(jsonPath("$.stocks[0].purchaseAmount").value(90_000))
                .andExpect(jsonPath("$.stocks[0].valuation").value(110_000))
                .andExpect(jsonPath("$.stocks[0].profit").value(20_000))
                .andExpect(jsonPath("$.stocks[0].returnRate").value(22.22));
    }

    @Test
    void 계좌는_미체결_매수에_묶인_금액과_총자산_수익률을_반환한다() throws Exception {
        persistOrder(user, held, OrderType.BUY, 3, 1);
        persistOrder(user, other, OrderType.BUY, 2, 0);
        User stranger = new User("남", "asset-stranger@test.com", "hash", 1L, 1L);
        em.persist(stranger);
        persistOrder(stranger, held, OrderType.BUY, 5, 0);

        // 묶인 금액 = 10,000 × (3-1) + 5,000 × 2 = 30,000
        mockMvc.perform(authorized(get("/users/me/account")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(1_000_000))
                .andExpect(jsonPath("$.reservedCash").value(30_000))
                .andExpect(jsonPath("$.availableCash").value(970_000))
                .andExpect(jsonPath("$.stockValuation").value(110_000))
                .andExpect(jsonPath("$.totalAsset").value(1_110_000))
                .andExpect(jsonPath("$.investment").value(1_000_000))
                .andExpect(jsonPath("$.profit").value(110_000))
                .andExpect(jsonPath("$.returnRate").value(11.0));
    }

    @Test
    void 주문과_보유_주식이_없으면_0으로_채운다() throws Exception {
        User empty = new User("빈회원", "asset-empty@test.com", "hash", 500L, 0L);
        em.persist(empty);
        em.flush();
        String token = jwtTokenProvider.createAccessToken(empty.getUserId(), empty.getEmail()).value();

        mockMvc.perform(get("/users/me/stocks").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stocks.length()").value(0));
        mockMvc.perform(get("/users/me/account").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reservedCash").value(0))
                .andExpect(jsonPath("$.availableCash").value(500))
                .andExpect(jsonPath("$.stockValuation").value(0))
                .andExpect(jsonPath("$.returnRate").value(0.0));
    }

    @Test
    void 로그인하지_않으면_조회할_수_없다() throws Exception {
        mockMvc.perform(get("/users/me/stocks")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/users/me/account")).andExpect(status().isUnauthorized());
    }

    private void persistOrder(User owner, Stock stock, OrderType type, int quantity, int filled) {
        Order order = Order.ofUser(owner, stock, type, quantity, stock.getCurrentPrice());
        if (filled > 0) {
            order.applyFill(filled);
        }
        em.persist(order);
        em.flush();
    }

    private void persistCanceledSell(User owner, Stock stock, int quantity) {
        Order order = Order.ofUser(owner, stock, OrderType.SELL, quantity, stock.getCurrentPrice());
        order.updateStatusToCanceled();
        em.persist(order);
        em.flush();
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder request) {
        String token = jwtTokenProvider.createAccessToken(user.getUserId(), user.getEmail()).value();
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }
}
