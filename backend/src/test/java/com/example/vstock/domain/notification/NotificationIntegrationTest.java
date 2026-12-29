package com.example.vstock.domain.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.event.entity.DependencyType;
import com.example.vstock.domain.event.entity.Event;
import com.example.vstock.domain.event.entity.EventCategory;
import com.example.vstock.domain.event.service.EventScheduleService;
import com.example.vstock.domain.notification.repository.NotificationRepository;
import com.example.vstock.domain.notification.service.NotificationService;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.trade.event.TradeSettledEvent;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.global.security.JwtTokenProvider;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDateTime;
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
class NotificationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EntityManager em;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private EventScheduleService eventScheduleService;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private NotificationRepository notificationRepository;

    private User me;
    private User other;
    private Stock stock;

    @BeforeEach
    void setUp() {
        me = new User("알림받는회원", "notify-me@test.com", "hash", 1_000_000L, 1_000_000L);
        other = new User("다른회원", "notify-other@test.com", "hash", 1_000_000L, 1_000_000L);
        stock = new Stock("알림종목", Sector.IT, 10_000L);
        em.persist(me);
        em.persist(other);
        em.persist(stock);
        em.flush();
    }

    @Test
    void 로그인해야_알림을_볼_수_있다() throws Exception {
        mockMvc.perform(get("/users/me/notifications")).andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/users/me/notifications")).andExpect(status().isUnauthorized());
    }

    @Test
    void 예정된_뉴스가_공개되면_모든_회원에게_알림이_간다() throws Exception {
        LocalDateTime now = LocalDateTime.of(2030, 1, 2, 9, 0);
        Event news = new Event(DependencyType.INDEPENDENT, EventCategory.TECHNOLOGY, "알림종목, 신기술 공개", "본문",
                Sector.IT, 3, 2, now.minusMinutes(1));
        Event later = new Event(DependencyType.INDEPENDENT, EventCategory.POLICY, "아직 예정", "본문",
                null, 2, 2, now.plusHours(1));
        em.persist(news);
        em.persist(later);
        em.flush();

        eventScheduleService.updateEventStatuses(now);

        mockMvc.perform(get("/users/me/notifications").header(HttpHeaders.AUTHORIZATION, bearer(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(1))
                .andExpect(jsonPath("$.notifications[0].type").value("NEWS"))
                .andExpect(jsonPath("$.notifications[0].title").value("새 뉴스 · 기술 변화 · IT"))
                .andExpect(jsonPath("$.notifications[0].message").value("알림종목, 신기술 공개"))
                .andExpect(jsonPath("$.notifications[0].targetId").value(news.getEventId()))
                .andExpect(jsonPath("$.notifications[0].createdAt").isString());
        assertThat(notificationRepository.countByUserId(other.getUserId())).isEqualTo(1);

        // 이미 공개된 뉴스는 다시 알리지 않는다
        eventScheduleService.updateEventStatuses(now.plusMinutes(1));
        assertThat(notificationRepository.countByUserId(me.getUserId())).isEqualTo(1);
    }

    @Test
    void 내_주문이_체결되면_나에게만_알림이_가고_봇끼리_체결은_알리지_않는다() throws Exception {
        notificationService.onTradeSettled(trade(1, "USER#" + me.getUserId(), null, "가치봇", Persona.CONSERVATIVE, 12_340L, 1_500));
        notificationService.onTradeSettled(trade(2, "공격봇", Persona.AGGRESSIVE, "안정봇", Persona.CONSERVATIVE, 12_350L, 3));

        mockMvc.perform(get("/users/me/notifications").header(HttpHeaders.AUTHORIZATION, bearer(me)))
                .andExpect(jsonPath("$.unreadCount").value(1))
                .andExpect(jsonPath("$.notifications[0].type").value("TRADE"))
                .andExpect(jsonPath("$.notifications[0].title").value("알림종목 매수 체결"))
                .andExpect(jsonPath("$.notifications[0].message").value("1,500주 · 12,340원"))
                .andExpect(jsonPath("$.notifications[0].targetId").value(101))
                .andExpect(jsonPath("$.notifications[0].stockId").value(stock.getStockId()));
        assertThat(notificationRepository.countByUserId(other.getUserId())).isZero();

        // 회원끼리 체결되면 양쪽 모두 받는다
        notificationService.onTradeSettled(trade(3, "USER#" + me.getUserId(), null, "USER#" + other.getUserId(), null, 12_000L, 1));
        mockMvc.perform(get("/users/me/notifications").header(HttpHeaders.AUTHORIZATION, bearer(other)))
                .andExpect(jsonPath("$.notifications[0].title").value("알림종목 매도 체결"))
                .andExpect(jsonPath("$.notifications[0].targetId").value(302));
    }

    @Test
    void 최근_20개만_보여_주고_읽은_것까지만_지운다() throws Exception {
        for (int i = 1; i <= 25; i++) {
            notificationService.onTradeSettled(trade(i, "USER#" + me.getUserId(), null, "봇", Persona.MOMENTUM, 10_000L + i * 10, i));
        }
        String json = mockMvc.perform(get("/users/me/notifications").header(HttpHeaders.AUTHORIZATION, bearer(me)))
                .andExpect(jsonPath("$.unreadCount").value(25))
                .andExpect(jsonPath("$.notifications.length()").value(20))
                .andExpect(jsonPath("$.notifications[0].message").value("25주 · 10,250원"))
                .andReturn().getResponse().getContentAsString();
        long newest = Long.parseLong(json.replaceAll("(?s).*?\"notificationId\":(\\d+).*", "$1"));

        // 읽는 사이에 새 알림이 오면 그건 남는다
        notificationService.onTradeSettled(trade(26, "USER#" + me.getUserId(), null, "봇", Persona.MOMENTUM, 9_990L, 7));
        mockMvc.perform(delete("/users/me/notifications").param("upTo", String.valueOf(newest))
                        .header(HttpHeaders.AUTHORIZATION, bearer(me)))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/users/me/notifications").header(HttpHeaders.AUTHORIZATION, bearer(me)))
                .andExpect(jsonPath("$.unreadCount").value(1))
                .andExpect(jsonPath("$.notifications[0].message").value("7주 · 9,990원"));

        // 다른 회원의 알림은 지우지 않고, upTo가 없으면 내 알림을 모두 지운다
        notificationService.onTradeSettled(trade(27, "USER#" + other.getUserId(), null, "봇", Persona.MOMENTUM, 9_990L, 1));
        mockMvc.perform(delete("/users/me/notifications").header(HttpHeaders.AUTHORIZATION, bearer(me)))
                .andExpect(status().isNoContent());
        assertThat(notificationRepository.countByUserId(me.getUserId())).isZero();
        assertThat(notificationRepository.countByUserId(other.getUserId())).isEqualTo(1);
    }

    private TradeSettledEvent trade(long id, String buyer, Persona buyerPersona, String seller, Persona sellerPersona,
                                    long price, long quantity) {
        return new TradeSettledEvent(id, stock.getStockId(), price, quantity, Instant.now(), id * 100 + 1, buyer,
                buyerPersona, id * 100 + 2, seller, sellerPersona);
    }

    private String bearer(User user) {
        return "Bearer " + jwtTokenProvider.createAccessToken(user.getUserId(), user.getEmail()).value();
    }
}
