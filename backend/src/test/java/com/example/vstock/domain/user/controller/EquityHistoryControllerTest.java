package com.example.vstock.domain.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.vstock.domain.bot.event.MarketClosedEvent;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.service.LatestPriceStore;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.user.entity.UserAssetSnapshot;
import com.example.vstock.domain.user.service.AssetSnapshotService;
import com.example.vstock.domain.userstock.entity.UserStock;
import com.example.vstock.global.security.JwtTokenProvider;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class EquityHistoryControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EntityManager em;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private LatestPriceStore latestPriceStore;

    @Autowired
    private AssetSnapshotService assetSnapshotService;

    @Autowired
    private ApplicationEventPublisher events;

    @Autowired
    private Clock clock;

    private User user;
    private User other;
    private Stock stock;

    @BeforeEach
    void setUp() {
        user = new User("기록회원", "history@test.com", "hash", 900_000L, 1_000_000L);
        other = new User("다른회원", "history-other@test.com", "hash", 1_000_000L, 1_000_000L);
        stock = new Stock("기록종목", Sector.IT, 10_000L);
        em.persist(user);
        em.persist(other);
        em.persist(stock);
        em.persist(new UserStock(user, stock, 10, 10_000L));
        em.flush();
    }

    @Test
    void 폐장_이벤트를_받으면_회원마다_종가로_평가한_자산을_기록한다() {
        LocalDate today = LocalDate.now(clock);
        latestPriceStore.update(stock.getStockId(), 12_000L, Instant.now());

        events.publishEvent(new MarketClosedEvent(today, stock.getStockId(), 12_000L));
        em.flush();
        em.clear();

        UserAssetSnapshot mine = snapshotOf(user, today);
        assertThat(mine.getBalance()).isEqualTo(900_000L);
        assertThat(mine.getStockValuation()).isEqualTo(120_000L);
        assertThat(mine.getTotalAsset()).isEqualTo(1_020_000L);
        assertThat(snapshotOf(other, today).getStockValuation()).isZero();
    }

    @Test
    void 같은_날_다시_기록하면_덮어쓴다() {
        LocalDate today = LocalDate.now(clock);
        latestPriceStore.update(stock.getStockId(), 11_000L, Instant.now());
        assetSnapshotService.createDailySnapshots(today);
        latestPriceStore.update(stock.getStockId(), 9_000L, Instant.now());
        assetSnapshotService.createDailySnapshots(today);
        em.flush();
        em.clear();

        Long count = em.createQuery("select count(s) from UserAssetSnapshot s where s.user.userId = :id", Long.class)
                .setParameter("id", user.getUserId()).getSingleResult();
        assertThat(count).isEqualTo(1L);
        assertThat(snapshotOf(user, today).getStockValuation()).isEqualTo(90_000L);
    }

    @Test
    void 내_기록을_기간_안에서_날짜_오름차순으로_수익률과_함께_반환한다() throws Exception {
        LocalDate today = LocalDate.now(clock);
        em.persist(new UserAssetSnapshot(user, today.minusDays(40), 1_000_000L, 0L, 1_000_000L));
        em.persist(new UserAssetSnapshot(user, today.minusDays(1), 900_000L, 150_000L, 1_000_000L));
        em.persist(new UserAssetSnapshot(user, today.minusDays(2), 1_000_000L, 0L, 1_000_000L));
        em.persist(new UserAssetSnapshot(other, today.minusDays(1), 500_000L, 0L, 1_000_000L));
        em.flush();

        mockMvc.perform(authorized(get("/users/me/equity-history")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.history.length()").value(2))
                .andExpect(jsonPath("$.history[0].date").value(today.minusDays(2).toString()))
                .andExpect(jsonPath("$.history[1].totalAsset").value(1_050_000))
                .andExpect(jsonPath("$.history[1].profit").value(50_000))
                .andExpect(jsonPath("$.history[1].returnRate").value(5.0));
        mockMvc.perform(authorized(get("/users/me/equity-history").param("days", "60")))
                .andExpect(jsonPath("$.history.length()").value(3));
        mockMvc.perform(authorized(get("/users/me/equity-history").param("days", "0")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/users/me/equity-history")).andExpect(status().isUnauthorized());
    }

    private UserAssetSnapshot snapshotOf(User owner, LocalDate date) {
        return em.createQuery("select s from UserAssetSnapshot s where s.user.userId = :id and s.snapshotDate = :d",
                        UserAssetSnapshot.class)
                .setParameter("id", owner.getUserId()).setParameter("d", date).getSingleResult();
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder request) {
        String token = jwtTokenProvider.createAccessToken(user.getUserId(), user.getEmail()).value();
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }
}
