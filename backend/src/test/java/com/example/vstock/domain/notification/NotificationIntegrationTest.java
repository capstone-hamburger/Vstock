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
import com.example.vstock.domain.event.repository.EventRepository;
import com.example.vstock.domain.event.service.EventScheduleService;
import com.example.vstock.domain.notification.repository.NotificationRepository;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.repository.StockRepository;
import com.example.vstock.domain.trade.event.TradeSettledEvent;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.user.repository.UserRepository;
import com.example.vstock.global.security.JwtTokenProvider;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 실제 커밋을 거친다. 체결 알림은 체결 트랜잭션이 커밋된 뒤(AFTER_COMMIT)에 만들어지므로, 테스트 트랜잭션으로 감싸면
 * 운영과 다른 경로를 타 저장이 사라지는 문제를 놓친다. 그래서 @Transactional 없이 만들고 끝나면 지운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
class NotificationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private EventScheduleService eventScheduleService;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private StockRepository stockRepository;

    @Autowired
    private EventRepository eventRepository;

    @Autowired
    private ApplicationEventPublisher publisher;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private User me;
    private User other;
    private Stock stock;
    private final List<Event> events = new ArrayList<>();

    @BeforeEach
    void setUp() {
        long suffix = System.nanoTime();
        me = userRepository.save(new User("알림받는회원", "notify-me-" + suffix + "@test.com", "hash", 1_000_000L, 1_000_000L));
        other = userRepository.save(new User("다른회원", "notify-other-" + suffix + "@test.com", "hash", 1_000_000L, 1_000_000L));
        stock = stockRepository.save(new Stock("알림종목", Sector.IT, 10_000L));
    }

    @AfterEach
    void tearDown() {
        // 뉴스 알림은 모든 회원에게 가므로 이 테스트가 만든 사건의 알림은 회원과 상관없이 지운다
        notificationRepository.deleteAll(notificationRepository.findAll().stream()
                .filter(n -> n.getUserId().equals(me.getUserId()) || n.getUserId().equals(other.getUserId())
                        || events.stream().anyMatch(e -> e.getEventId().equals(n.getTargetId()) && n.getStockId() == null))
                .toList());
        eventRepository.deleteAll(events);
        userRepository.deleteAll(List.of(me, other));
        stockRepository.delete(stock);
    }

    @Test
    void 로그인해야_알림을_볼_수_있다() throws Exception {
        mockMvc.perform(get("/users/me/notifications")).andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/users/me/notifications")).andExpect(status().isUnauthorized());
    }

    @Test
    void 예정된_뉴스가_공개되면_모든_회원에게_알림이_간다() throws Exception {
        LocalDateTime now = LocalDateTime.of(2030, 1, 2, 9, 0);
        Event news = event(EventCategory.TECHNOLOGY, "알림종목, 신기술 공개", Sector.IT, now.minusMinutes(1));
        event(EventCategory.POLICY, "아직 예정", null, now.plusHours(1));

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
    void 체결이_커밋되면_회원_주문에만_알림이_가고_봇끼리_체결은_알리지_않는다() throws Exception {
        settle(trade(1, "USER#" + me.getUserId(), null, "가치봇", Persona.CONSERVATIVE, 12_340L, 1_500));
        settle(trade(2, "공격봇", Persona.AGGRESSIVE, "안정봇", Persona.CONSERVATIVE, 12_350L, 3));

        mockMvc.perform(get("/users/me/notifications").header(HttpHeaders.AUTHORIZATION, bearer(me)))
                .andExpect(jsonPath("$.unreadCount").value(1))
                .andExpect(jsonPath("$.notifications[0].type").value("TRADE"))
                .andExpect(jsonPath("$.notifications[0].title").value("알림종목 매수 체결"))
                .andExpect(jsonPath("$.notifications[0].message").value("1,500주 · 12,340원"))
                .andExpect(jsonPath("$.notifications[0].targetId").value(101))
                .andExpect(jsonPath("$.notifications[0].stockId").value(stock.getStockId()));
        assertThat(notificationRepository.countByUserId(other.getUserId())).isZero();

        // 회원끼리 체결되면 양쪽 모두 받는다
        settle(trade(3, "USER#" + me.getUserId(), null, "USER#" + other.getUserId(), null, 12_000L, 1));
        mockMvc.perform(get("/users/me/notifications").header(HttpHeaders.AUTHORIZATION, bearer(other)))
                .andExpect(jsonPath("$.notifications[0].title").value("알림종목 매도 체결"))
                .andExpect(jsonPath("$.notifications[0].targetId").value(302));
    }

    @Test
    void 롤백된_체결은_알리지_않는다() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.executeWithoutResult(status -> {
            publisher.publishEvent(trade(1, "USER#" + me.getUserId(), null, "봇", Persona.MOMENTUM, 10_000L, 1));
            status.setRollbackOnly();
        });

        assertThat(notificationRepository.countByUserId(me.getUserId())).isZero();
    }

    @Test
    void 최근_20개만_보여_주고_읽은_것까지만_지운다() throws Exception {
        for (int i = 1; i <= 25; i++) {
            settle(trade(i, "USER#" + me.getUserId(), null, "봇", Persona.MOMENTUM, 10_000L + i * 10, i));
        }
        String json = mockMvc.perform(get("/users/me/notifications").header(HttpHeaders.AUTHORIZATION, bearer(me)))
                .andExpect(jsonPath("$.unreadCount").value(25))
                .andExpect(jsonPath("$.notifications.length()").value(20))
                .andExpect(jsonPath("$.notifications[0].message").value("25주 · 10,250원"))
                .andReturn().getResponse().getContentAsString();
        long newest = Long.parseLong(json.replaceAll("(?s).*?\"notificationId\":(\\d+).*", "$1"));

        // 읽는 사이에 새 알림이 오면 그건 남는다
        settle(trade(26, "USER#" + me.getUserId(), null, "봇", Persona.MOMENTUM, 9_990L, 7));
        mockMvc.perform(delete("/users/me/notifications").param("upTo", String.valueOf(newest))
                        .header(HttpHeaders.AUTHORIZATION, bearer(me)))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/users/me/notifications").header(HttpHeaders.AUTHORIZATION, bearer(me)))
                .andExpect(jsonPath("$.unreadCount").value(1))
                .andExpect(jsonPath("$.notifications[0].message").value("7주 · 9,990원"));

        // 다른 회원의 알림은 지우지 않고, upTo가 없으면 내 알림을 모두 지운다
        settle(trade(27, "USER#" + other.getUserId(), null, "봇", Persona.MOMENTUM, 9_990L, 1));
        mockMvc.perform(delete("/users/me/notifications").header(HttpHeaders.AUTHORIZATION, bearer(me)))
                .andExpect(status().isNoContent());
        assertThat(notificationRepository.countByUserId(me.getUserId())).isZero();
        assertThat(notificationRepository.countByUserId(other.getUserId())).isEqualTo(1);
    }

    /** 체결 정산처럼 트랜잭션 안에서 발행하고 커밋한다. 알림은 커밋 뒤에 만들어진다. */
    private void settle(TradeSettledEvent event) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> publisher.publishEvent(event));
    }

    private Event event(EventCategory category, String title, Sector sector, LocalDateTime scheduledAt) {
        Event event = eventRepository.save(new Event(DependencyType.INDEPENDENT, category, title, "본문", sector, 3, 2,
                scheduledAt));
        events.add(event);
        return event;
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
