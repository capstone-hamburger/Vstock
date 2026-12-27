package com.example.vstock.domain.competition.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.user.entity.UserAssetSnapshot;
import com.example.vstock.domain.userstock.entity.UserStock;
import com.example.vstock.global.security.JwtTokenProvider;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class CompetitionControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EntityManager em;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private Clock clock;

    private LocalDate monthStart;
    private String monthly;
    private User leader;
    private User flat;
    private User newcomer;

    @BeforeEach
    void setUp() {
        LocalDate today = LocalDate.now(clock);
        monthStart = today.withDayOfMonth(1);
        monthly = "MONTHLY-" + monthStart;
        Stock stock = new Stock("대회종목", Sector.IT, 12_000L);
        em.persist(stock);

        // 전체기간 1: 시작 직전 거래일 총자산 1,000,000 → 지금 900,000 + 10주 × 12,000 = 1,020,000 (+2%)
        leader = user("선두", 900_000L, monthStart.minusDays(40));
        em.persist(new UserStock(leader, stock, 10, 10_000L));
        em.persist(new UserAssetSnapshot(leader, monthStart.minusDays(1), 1_000_000L, 0L, 1_000_000L));
        em.persist(new UserAssetSnapshot(leader, monthStart.minusDays(10), 500_000L, 0L, 1_000_000L));
        // 전체기간 2: 시작 전 기록 없음 → 원금 1,000,000 기준, 지금 1,000,000 (0%)
        flat = user("보합", 1_000_000L, monthStart.minusDays(5));
        // 중도 참가: 오늘 가입, 원금 1,000,000 기준, 지금 1,010,000 (+1%)
        newcomer = user("새내기", 1_010_000L, today);
        em.persist(new UserAssetSnapshot(newcomer, today, 1_010_000L, 0L, 1_000_000L));
        em.flush();
    }

    @Test
    void 진행_중인_대회를_주기가_짧은_순서로_돌려준다() throws Exception {
        mockMvc.perform(get("/competitions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.competitions.length()").value(4))
                .andExpect(jsonPath("$.competitions[0].competitionId").value(monthly))
                .andExpect(jsonPath("$.competitions[0].months").value(1))
                .andExpect(jsonPath("$.competitions[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.competitions[0].endDate").value(monthStart.plusMonths(1).minusDays(1).toString()))
                .andExpect(jsonPath("$.competitions[3].period").value("YEARLY"));
    }

    @Test
    void 전체기간_순위는_시작_직전_자산_대비_실시간_수익률_순이다() throws Exception {
        mockMvc.perform(get("/competitions/{id}/leaderboard", monthly))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cohort").value("OFFICIAL"))
                .andExpect(jsonPath("$.entries[0].name").value("선두"))
                .andExpect(jsonPath("$.entries[0].rank").value(1))
                .andExpect(jsonPath("$.entries[0].baseAsset").value(1_000_000))
                .andExpect(jsonPath("$.entries[0].totalAsset").value(1_020_000))
                .andExpect(jsonPath("$.entries[0].returnRate").value(2.0))
                .andExpect(jsonPath("$.entries[0].me").value(false))
                .andExpect(jsonPath("$.entries[?(@.name == '보합')].returnRate").value(0.0))
                .andExpect(jsonPath("$.entries[?(@.name == '새내기')]").isEmpty())
                .andExpect(jsonPath("$.me").doesNotExist());
    }

    @Test
    void 중도_참가는_따로_순위를_매기고_로그인하면_내_줄이_붙는다() throws Exception {
        String token = jwtTokenProvider.createAccessToken(newcomer.getUserId(), newcomer.getEmail()).value();

        mockMvc.perform(get("/competitions/{id}/leaderboard", monthly).param("cohort", "LATE")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entries[?(@.name == '새내기')].rank").value(1))
                .andExpect(jsonPath("$.entries[?(@.name == '새내기')].returnRate").value(1.0))
                .andExpect(jsonPath("$.entries[?(@.name == '새내기')].tradingDays").value(1))
                .andExpect(jsonPath("$.entries[?(@.name == '새내기')].me").value(true))
                .andExpect(jsonPath("$.me.name").value("새내기"))
                .andExpect(jsonPath("$.me.cohort").value("LATE"));
    }

    @Test
    void 끝난_대회는_종료일까지의_마지막_폐장_기록으로_계산한다() throws Exception {
        LocalDate lastStart = monthStart.minusMonths(1);
        LocalDate lastEnd = monthStart.minusDays(1);
        // 보합은 지난달 도중에 가입해 지난달 대회에선 중도 참가다. 종료일까지 마지막 기록 1,100,000, 원금 기준 +10%
        em.persist(new UserAssetSnapshot(flat, lastEnd.minusDays(1), 1_100_000L, 0L, 1_000_000L));
        em.flush();

        mockMvc.perform(get("/competitions/{id}/leaderboard", "MONTHLY-" + lastStart).param("cohort", "LATE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.competition.status").value("ENDED"))
                .andExpect(jsonPath("$.entries[?(@.name == '보합')].totalAsset").value(1_100_000))
                .andExpect(jsonPath("$.entries[?(@.name == '보합')].returnRate").value(10.0))
                .andExpect(jsonPath("$.entries[?(@.name == '새내기')]").isEmpty());
        // 선두는 지난달 시작 전에 가입(전체기간). 시작 전 기록이 없어 원금 기준, 종료일까지 마지막 기록 1,000,000
        mockMvc.perform(get("/competitions/{id}/leaderboard", "MONTHLY-" + lastStart))
                .andExpect(jsonPath("$.entries[?(@.name == '선두')].totalAsset").value(1_000_000))
                .andExpect(jsonPath("$.entries[?(@.name == '선두')].returnRate").value(0.0));
    }

    @Test
    void 없거나_아직_시작하지_않은_대회는_404이고_잘못된_요청은_400이다() throws Exception {
        mockMvc.perform(get("/competitions/{id}/leaderboard", "MONTHLY-" + monthStart.plusDays(1))).andExpect(status().isNotFound());
        mockMvc.perform(get("/competitions/{id}/leaderboard", "MONTHLY-" + monthStart.plusMonths(1))).andExpect(status().isNotFound());
        mockMvc.perform(get("/competitions/{id}/leaderboard", "WEEKLY-" + monthStart)).andExpect(status().isNotFound());
        mockMvc.perform(get("/competitions/{id}/leaderboard", "nonsense")).andExpect(status().isNotFound());
        mockMvc.perform(get("/competitions/{id}/leaderboard", monthly).param("size", "0")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/competitions/{id}/leaderboard", monthly).param("cohort", "ALL")).andExpect(status().isBadRequest());
    }

    private User user(String name, long balance, LocalDate joined) {
        User user = new User(name, name.hashCode() + "@competition.test", "hash", balance, 1_000_000L);
        em.persist(user);
        em.flush();
        em.createNativeQuery("update users set created_at = ? where user_id = ?")
                .setParameter(1, joined.atTime(12, 0)).setParameter(2, user.getUserId()).executeUpdate();
        em.refresh(user);
        return user;
    }
}
