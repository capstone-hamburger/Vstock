package com.example.vstock.domain.order.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.order.dto.CreateOrderRequest;
import com.example.vstock.domain.order.dto.OrderResponse;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.order.repository.OrderRepository;
import com.example.vstock.domain.order.service.OrderService;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.trade.entity.Trade;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.userstock.entity.UserStock;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import org.hibernate.SessionEventListener;
import org.hibernate.engine.spi.SessionImplementor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class OrderControllerTest {

    private static final String PASSWORD = "order-test-password";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EntityManager em;

    @Autowired
    private OrderService orderService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private SessionCsrf signedIn;
    private User user;
    private Stock stock;

    @BeforeEach
    void setUp() throws Exception {
        user = new User("주문테스트", "order-api@test.com", passwordEncoder.encode(PASSWORD), 100_000L, 0L);
        stock = new Stock("주문테스트종목", Sector.IT, 10_000L);
        em.persist(user);
        em.persist(stock);
        em.persist(new UserStock(user, stock, 10, 9_000L));
        em.flush();
        signedIn = signIn(user.getEmail());
    }

    @Test
    void 주문과_체결_내역은_로그인해야_조회할_수_있다() throws Exception {
        mockMvc.perform(get("/users/me/orders")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/users/me/orders/{orderId}/trades", 1L)).andExpect(status().isUnauthorized());
    }

    @Test
    void 상태와_종목을_함께_필터링한다() throws Exception {
        Order pending = persistBuyOrder(stock);
        Order completed = persistBuyOrder(stock);
        completed.applyFill(10);
        Order canceled = persistBuyOrder(stock);
        canceled.updateStatusToCanceled();
        Order rejected = persistBuyOrder(stock);
        rejected.updateStatusToRejected();
        Stock otherStock = new Stock("주문조회다른종목", Sector.IT, 10_000L);
        em.persist(otherStock);
        persistBuyOrder(otherStock);

        mockMvc.perform(get("/users/me/orders").session(signedIn.session())
                        .param("status", "PENDING,COMPLETE").param("stockId", stock.getStockId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders.length()").value(2))
                .andExpect(jsonPath("$.orders[0].orderId").value(completed.getOrderId()))
                .andExpect(jsonPath("$.orders[0].remainingQuantity").value(0))
                .andExpect(jsonPath("$.orders[1].orderId").value(pending.getOrderId()))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
        mockMvc.perform(get("/users/me/orders").session(signedIn.session()).param("status", "CANCELED,REJECTED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders.length()").value(2))
                .andExpect(jsonPath("$.orders[0].orderId").value(rejected.getOrderId()))
                .andExpect(jsonPath("$.orders[1].orderId").value(canceled.getOrderId()));
    }

    @Test
    void 마지막으로_반환한_주문의_다음부터_빠짐없이_조회한다() throws Exception {
        Order oldest = persistBuyOrder(stock);
        Order middle = persistBuyOrder(stock);
        Order latest = persistBuyOrder(stock);

        mockMvc.perform(get("/users/me/orders").session(signedIn.session()).param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders.length()").value(2))
                .andExpect(jsonPath("$.orders[0].orderId").value(latest.getOrderId()))
                .andExpect(jsonPath("$.orders[1].orderId").value(middle.getOrderId()))
                .andExpect(jsonPath("$.nextCursor").value(middle.getOrderId()));

        persistBuyOrder(stock);
        mockMvc.perform(get("/users/me/orders").session(signedIn.session())
                        .param("size", "1").param("cursor", middle.getOrderId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders.length()").value(1))
                .andExpect(jsonPath("$.orders[0].orderId").value(oldest.getOrderId()))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
        mockMvc.perform(get("/users/me/orders").session(signedIn.session()).param("cursor", oldest.getOrderId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders").isEmpty())
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
    }

    @Test
    void 기본_페이지는_스무_건이고_백_건까지_요청할_수_있다() throws Exception {
        persistBuyOrder(stock);
        Order secondOldest = persistBuyOrder(stock);
        for (int i = 0; i < 19; i++) {
            persistBuyOrder(stock);
        }
        mockMvc.perform(get("/users/me/orders").session(signedIn.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders.length()").value(20))
                .andExpect(jsonPath("$.nextCursor").value(secondOldest.getOrderId()));
        mockMvc.perform(get("/users/me/orders").session(signedIn.session()).param("size", "100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders.length()").value(21))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
    }

    @ParameterizedTest
    @CsvSource({
            "status, UNKNOWN", "status, ''", "status, 'PENDING,'", "status, 'PENDING,,COMPLETE'",
            "size, ''", "size, 0", "size, 101", "size, 2.5",
            "cursor, -1", "cursor, 9223372036854775808", "stockId, 0", "stockId, 0x1"
    })
    void 잘못된_주문_필터는_메시지와_함께_거절한다(String param, String value) throws Exception {
        mockMvc.perform(get("/users/me/orders").session(signedIn.session()).param(param, value))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    @Test
    void 다른_회원과_봇의_주문은_목록과_체결_조회에_노출하지_않는다() throws Exception {
        Order own = persistBuyOrder(stock);
        User other = new User("다른회원", "order-history-other@test.com", user.getPassword(), 100_000L, 0L);
        em.persist(other);
        Order otherOrder = Order.ofUser(other, stock, OrderType.BUY, 10, 10_000L);
        em.persist(otherOrder);
        Bot bot = em.createQuery("select b from Bot b", Bot.class).setMaxResults(1).getSingleResult();
        Order botOrder = Order.ofBot(bot, stock, OrderType.SELL, 10, 10_000L);
        em.persist(botOrder);

        mockMvc.perform(get("/users/me/orders").session(signedIn.session()).param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders.length()").value(1))
                .andExpect(jsonPath("$.orders[0].orderId").value(own.getOrderId()))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
        for (Long hiddenOrderId : new Long[] {otherOrder.getOrderId(), botOrder.getOrderId(), Long.MAX_VALUE}) {
            mockMvc.perform(get("/users/me/orders/{orderId}/trades", hiddenOrderId).session(signedIn.session()))
                    .andExpect(status().isNotFound());
        }
        mockMvc.perform(get("/users/me/orders/{orderId}/trades", own.getOrderId()).session(signedIn.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(own.getOrderId()))
                .andExpect(jsonPath("$.trades").isEmpty());
    }

    @Test
    void 부분체결_평균가는_체결수량으로_가중평균하고_원_단위로_반올림한다() throws Exception {
        Order pending = persistBuyOrder(stock);
        pending.updateEngineSyncToSynced();
        pending.applyFill(4);
        Order canceled = Order.ofUser(user, stock, OrderType.SELL, 10, 9_998L);
        em.persist(canceled);
        canceled.updateEngineSyncToSynced();
        canceled.applyFill(4);
        canceled.updateStatusToCanceled();
        Order queued = persistBuyOrder(stock);
        queued.updateEngineSyncToQueued();
        Instant executedAt = Instant.parse("2026-12-08T00:01:02.120Z");
        em.persist(Trade.of(stock, 9_998L, 1L, executedAt, pending.getOrderId(), canceled.getOrderId(), null, 1L));
        em.persist(Trade.of(stock, 10_000L, 3L, executedAt, pending.getOrderId(), canceled.getOrderId(), null, 2L));

        mockMvc.perform(get("/users/me/orders").session(signedIn.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders[0].averageFilledPrice").value(nullValue()))
                .andExpect(jsonPath("$.orders[0].remainingQuantity").value(10))
                .andExpect(jsonPath("$.orders[0].cancelable").value(false))
                .andExpect(jsonPath("$.orders[1].averageFilledPrice").value(10_000))
                .andExpect(jsonPath("$.orders[1].remainingQuantity").value(0))
                .andExpect(jsonPath("$.orders[1].cancelable").value(false))
                .andExpect(jsonPath("$.orders[2].stockName").value(stock.getName()))
                .andExpect(jsonPath("$.orders[2].averageFilledPrice").value(10_000))
                .andExpect(jsonPath("$.orders[2].filledQuantity").value(4))
                .andExpect(jsonPath("$.orders[2].remainingQuantity").value(6))
                .andExpect(jsonPath("$.orders[2].cancelable").value(true))
                .andExpect(jsonPath("$.orders[2].engineSyncStatus").doesNotExist());
    }

    @Test
    void 체결은_시각과_ID순으로_정렬하고_상대_주문_정보는_제외한다() throws Exception {
        Order own = persistBuyOrder(stock);
        Bot bot = em.createQuery("select b from Bot b", Bot.class).setMaxResults(1).getSingleResult();
        Order seller = Order.ofBot(bot, stock, OrderType.SELL, 10, 9_000L);
        em.persist(seller);
        Instant executedAt = Instant.parse("2026-12-08T00:01:02.120Z");
        Trade later = Trade.of(stock, 9_003L, 1L, executedAt.plusSeconds(1),
                own.getOrderId(), seller.getOrderId(), null, 3L);
        Trade first = Trade.of(stock, 9_001L, 2L, executedAt, own.getOrderId(), seller.getOrderId(), null, 2L);
        Trade second = Trade.of(stock, 9_002L, 3L, executedAt, own.getOrderId(), seller.getOrderId(), null, 1L);
        em.persist(later);
        em.persist(first);
        em.persist(second);
        em.flush();
        em.clear();

        mockMvc.perform(get("/users/me/orders/{orderId}/trades", own.getOrderId()).session(signedIn.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(own.getOrderId()))
                .andExpect(jsonPath("$.trades.length()").value(3))
                .andExpect(jsonPath("$.trades[0].tradeId").value(first.getTradeId()))
                .andExpect(jsonPath("$.trades[0].price").value(9_001))
                .andExpect(jsonPath("$.trades[0].quantity").value(2))
                .andExpect(jsonPath("$.trades[0].executedAt").value("2026-12-08T09:01:02.120"))
                .andExpect(jsonPath("$.trades[1].tradeId").value(second.getTradeId()))
                .andExpect(jsonPath("$.trades[2].tradeId").value(later.getTradeId()))
                .andExpect(jsonPath("$.trades[0].length()").value(4));
    }

    @Test
    void 여러_종목의_주문과_체결_평균가는_SQL_두_번으로_조회한다() throws Exception {
        for (int i = 0; i < 3; i++) {
            Stock distinct = new Stock("다중주문종목" + i, Sector.IT, 10_000L);
            em.persist(distinct);
            Order order = persistBuyOrder(distinct);
            order.applyFill(1);
            em.persist(Trade.of(distinct, 10_000L, 1L, Instant.parse("2026-12-08T00:01:02Z"),
                    order.getOrderId(), Long.MAX_VALUE, null, 1L));
        }
        em.flush();
        em.clear();
        AtomicInteger statements = new AtomicInteger();
        em.unwrap(SessionImplementor.class).getEventListenerManager().addListener(new SessionEventListener() {
            @Override
            public void jdbcPrepareStatementStart() {
                statements.incrementAndGet();
            }
        });

        mockMvc.perform(get("/users/me/orders").session(signedIn.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders.length()").value(3))
                .andExpect(jsonPath("$.orders[0].stockName").value("다중주문종목2"))
                .andExpect(jsonPath("$.orders[0].averageFilledPrice").value(10_000));
        assertThat(statements.get()).isEqualTo(2);
    }

    private Order persistBuyOrder(Stock orderStock) {
        Order order = Order.ofUser(user, orderStock, OrderType.BUY, 10, 10_000L);
        em.persist(order);
        return order;
    }

    @Test
    void 매수_요청은_대기_주문을_생성하고_잔고와_현재가를_바꾸지_않는다() throws Exception {
        mockMvc.perform(createRequest("\"type\":\"BUY\",\"quantity\":5,\"price\":11000"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orderId").isNumber())
                .andExpect(jsonPath("$.userId").value(user.getUserId()))
                .andExpect(jsonPath("$.stockId").value(stock.getStockId()))
                .andExpect(jsonPath("$.type").value("BUY"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.filledQuantity").value(0))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.user").doesNotExist());

        em.flush();
        em.clear();
        assertThat(em.find(User.class, user.getUserId()).getBalance()).isEqualTo(100_000L);
        assertThat(em.find(Stock.class, stock.getStockId()).getCurrentPrice()).isEqualTo(10_000L);
    }

    @Test
    void 매도_요청은_보유_수량을_즉시_차감하지_않는다() throws Exception {
        mockMvc.perform(createRequest("\"type\":\"SELL\",\"quantity\":7,\"price\":10000"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("SELL"));

        em.flush();
        em.clear();
        assertThat(em.createQuery("select h.quantity from UserStock h where h.user.userId = :id", Integer.class)
                .setParameter("id", user.getUserId()).getSingleResult()).isEqualTo(10);
    }

    @Test
    void 주문_응답_유실_뒤_같은_키로_재시도하면_취소_전_응답을_그대로_반환한다() throws Exception {
        String original = mockMvc.perform(createRequest("\"type\":\"BUY\",\"quantity\":10,\"price\":10000")
                        .header("Idempotency-Key", "retry-after-lost-response"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        Number orderId = JsonPath.read(original, "$.orderId");
        mockMvc.perform(signedIn.withSession(delete("/orders/{orderId}", orderId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELED"));
        em.flush();
        em.clear();

        String replay = mockMvc.perform(createRequest("\"type\":\"BUY\",\"quantity\":1,\"price\":10000")
                        .header("Idempotency-Key", "retry-after-lost-response"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();

        assertThat(replay).isEqualTo(original);
        assertThat(orderRepository.findAllByUserAndTypeAndStatus(user, OrderType.BUY, OrderStatus.PENDING)).isEmpty();
    }

    @Test
    void 같은_키로_잔고_부족을_재시도하면_예약이_풀렸어도_첫_실패를_반환한다() throws Exception {
        OrderResponse reserved = createOrder(OrderType.BUY, 10);
        String fields = "\"type\":\"BUY\",\"quantity\":1,\"price\":10000";
        String original = mockMvc.perform(createRequest(fields).header("Idempotency-Key", "insufficient-balance"))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        orderService.deleteOrder(user.getUserId(), reserved.getOrderId());

        String replay = mockMvc.perform(createRequest(fields).header("Idempotency-Key", "insufficient-balance"))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(replay).isEqualTo(original);
        assertThat(orderRepository.findAllByUserAndTypeAndStatus(user, OrderType.BUY, OrderStatus.PENDING)).isEmpty();
    }

    @Test
    void 멱등_키는_회원별로_분리하고_대소문자를_구분한다() throws Exception {
        String fields = "\"type\":\"BUY\",\"quantity\":1,\"price\":10000";
        User other = new User("다른회원", "other-order@test.com", user.getPassword(), 100_000L, 0L);
        em.persist(other);
        SessionCsrf otherSession = signIn(other.getEmail());

        mockMvc.perform(createRequest(fields).header("Idempotency-Key", "Shared"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.userId").value(user.getUserId()));
        mockMvc.perform(createRequest(fields).header("Idempotency-Key", "shared"))
                .andExpect(status().isCreated());
        mockMvc.perform(otherSession.withSession(post("/orders")).contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody(fields)).header("Idempotency-Key", "Shared"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.userId").value(other.getUserId()));

        assertThat(orderRepository.findAllByUserAndTypeAndStatus(user, OrderType.BUY, OrderStatus.PENDING)).hasSize(2);
        assertThat(orderRepository.findAllByUserAndTypeAndStatus(other, OrderType.BUY, OrderStatus.PENDING)).hasSize(1);
    }

    @Test
    void 형식에_맞지_않는_멱등_키는_주문을_생성하지_않는다() throws Exception {
        mockMvc.perform(createRequest("\"type\":\"BUY\",\"quantity\":1,\"price\":10000")
                        .header("Idempotency-Key", "a".repeat(129)))
                .andExpect(status().isBadRequest());
        assertThat(orderRepository.findAllByUserAndTypeAndStatus(user, OrderType.BUY, OrderStatus.PENDING)).isEmpty();
    }

    @Test
    void 세션이_다른_회원으로_바뀌면_이전_회원의_주문_생성과_취소를_차단한다() throws Exception {
        User other = new User("다른회원", "other-order@test.com", user.getPassword(), 100_000L, 0L);
        em.persist(other);
        String fields = "\"type\":\"BUY\",\"quantity\":1,\"price\":10000";
        OrderResponse resting = createOrder(OrderType.BUY, 1);
        String expectedUser = other.getUserId().toString();

        mockMvc.perform(createRequest(fields).header("X-Expected-User-Id", expectedUser)
                        .header("Idempotency-Key", "stale-session"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("USER_MISMATCH"));
        mockMvc.perform(signedIn.withSession(delete("/orders/{orderId}", resting.getOrderId()))
                        .header("X-Expected-User-Id", expectedUser))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("USER_MISMATCH"));
        assertThat(orderRepository.findAllByUserAndTypeAndStatus(user, OrderType.BUY, OrderStatus.PENDING))
                .extracting(Order::getOrderId).containsExactly(resting.getOrderId());

        mockMvc.perform(createRequest(fields).header("X-Expected-User-Id", user.getUserId().toString())
                        .header("Idempotency-Key", "stale-session"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.userId").value(user.getUserId()));
    }

    @Test
    void csrf_조회는_토큰과_현재_세션의_회원_정보를_반환한다() throws Exception {
        mockMvc.perform(get("/auth/csrf"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.userId").value(nullValue()))
                .andExpect(jsonPath("$.email").value(nullValue()));
        mockMvc.perform(get("/auth/csrf").session(signedIn.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.userId").value(user.getUserId()))
                .andExpect(jsonPath("$.email").value(user.getEmail()))
                .andExpect(jsonPath("$.token").isString()).andExpect(jsonPath("$.headerName").isString())
                .andExpect(jsonPath("$.parameterName").isString());
    }

    @Test
    void 매수_예약은_다른_종목의_미체결_주문까지_합산한다() throws Exception {
        createOrder(OrderType.BUY, 7);
        Stock other = new Stock("다른종목", Sector.FINANCE, 10_000L);
        em.persist(other);

        mockMvc.perform(signedIn.withSession(post("/orders"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"stockId\":%d,\"type\":\"BUY\",\"quantity\":4,\"price\":10000}"
                                .formatted(other.getStockId())))
                .andExpect(status().isConflict());
    }

    @Test
    void 매수_취소_후에는_예약_금액만큼_다시_주문할_수_있다() throws Exception {
        OrderResponse order = createOrder(OrderType.BUY, 10);
        mockMvc.perform(createRequest("\"type\":\"BUY\",\"quantity\":1,\"price\":10000"))
                .andExpect(status().isConflict());

        mockMvc.perform(signedIn.withSession(delete("/orders/{orderId}", order.getOrderId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELED"));

        mockMvc.perform(createRequest("\"type\":\"BUY\",\"quantity\":10,\"price\":10000"))
                .andExpect(status().isCreated());
        assertThat(user.getBalance()).isEqualTo(100_000L);
    }

    @Test
    void 매도_취소_후에는_예약_수량만큼_다시_주문할_수_있다() throws Exception {
        OrderResponse order = createOrder(OrderType.SELL, 10);
        mockMvc.perform(createRequest("\"type\":\"SELL\",\"quantity\":1,\"price\":10000"))
                .andExpect(status().isConflict());

        mockMvc.perform(signedIn.withSession(delete("/orders/{orderId}", order.getOrderId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELED"));

        mockMvc.perform(createRequest("\"type\":\"SELL\",\"quantity\":10,\"price\":10000"))
                .andExpect(status().isCreated());
    }

    @Test
    void 보유하지_않은_종목은_매도할_수_없다() throws Exception {
        Stock other = new Stock("미보유종목", Sector.MEDICAL, 10_000L);
        em.persist(other);

        mockMvc.perform(signedIn.withSession(post("/orders"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"stockId\":%d,\"type\":\"SELL\",\"quantity\":1,\"price\":10000}"
                                .formatted(other.getStockId())))
                .andExpect(status().isConflict());
    }

    @Test
    void 부분_체결된_매수는_남은_금액만_예약한다() throws Exception {
        Order order = Order.ofUser(user, stock, OrderType.BUY, 10, 10_000L);
        ReflectionTestUtils.setField(order, "filledQuantity", 4);
        em.persist(order);

        mockMvc.perform(createRequest("\"type\":\"BUY\",\"quantity\":4,\"price\":10000"))
                .andExpect(status().isCreated());
        mockMvc.perform(createRequest("\"type\":\"BUY\",\"quantity\":1,\"price\":10000"))
                .andExpect(status().isConflict());
    }

    @Test
    void 부분_체결된_매도는_남은_수량만_예약한다() throws Exception {
        Order order = Order.ofUser(user, stock, OrderType.SELL, 10, 10_000L);
        ReflectionTestUtils.setField(order, "filledQuantity", 4);
        em.persist(order);

        mockMvc.perform(createRequest("\"type\":\"SELL\",\"quantity\":4,\"price\":10000"))
                .andExpect(status().isCreated());
        mockMvc.perform(createRequest("\"type\":\"SELL\",\"quantity\":1,\"price\":10000"))
                .andExpect(status().isConflict());
    }

    @Test
    void 일부_체결된_주문을_취소해도_체결_내역은_유지된다() throws Exception {
        Order order = Order.ofUser(user, stock, OrderType.BUY, 10, 10_000L);
        ReflectionTestUtils.setField(order, "filledQuantity", 3);
        em.persist(order);

        mockMvc.perform(signedIn.withSession(delete("/orders/{orderId}", order.getOrderId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELED"))
                .andExpect(jsonPath("$.filledQuantity").value(3));

        em.flush();
        em.clear();
        assertThat(orderRepository.findById(order.getOrderId()).orElseThrow().getFilledQuantity()).isEqualTo(3);
    }

    @Test
    void 다른_회원의_주문은_취소할_수_없다() throws Exception {
        OrderResponse order = createOrder(OrderType.BUY, 1);
        User other = new User("다른회원", "other-order@test.com", user.getPassword(), 100_000L, 0L);
        em.persist(other);

        SessionCsrf otherSession = signIn(other.getEmail());
        mockMvc.perform(otherSession.withSession(delete("/orders/{orderId}", order.getOrderId())))
                .andExpect(status().isNotFound());
        assertThat(orderRepository.findById(order.getOrderId()).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.PENDING);
    }

    @Test
    void 봇_주문은_회원_취소_API로_취소할_수_없다() throws Exception {
        Bot bot = em.createQuery("select b from Bot b", Bot.class).setMaxResults(1).getSingleResult();
        Order order = Order.ofBot(bot, stock, OrderType.SELL, 1, 10_000L);
        em.persist(order);

        mockMvc.perform(signedIn.withSession(delete("/orders/{orderId}", order.getOrderId())))
                .andExpect(status().isNotFound());
    }

    @Test
    void 체결_완료나_취소된_주문은_취소할_수_없다() throws Exception {
        Order order = Order.ofUser(user, stock, OrderType.BUY, 1, 10_000L);
        ReflectionTestUtils.setField(order, "status", OrderStatus.COMPLETE);
        ReflectionTestUtils.setField(order, "filledQuantity", 1);
        em.persist(order);

        mockMvc.perform(signedIn.withSession(delete("/orders/{orderId}", order.getOrderId())))
                .andExpect(status().isConflict());

        OrderResponse pending = createOrder(OrderType.BUY, 1);
        orderService.deleteOrder(user.getUserId(), pending.getOrderId());
        mockMvc.perform(signedIn.withSession(delete("/orders/{orderId}", pending.getOrderId())))
                .andExpect(status().isConflict());
    }

    @Test
    void 존재하지_않는_종목과_주문은_404를_반환한다() throws Exception {
        mockMvc.perform(signedIn.withSession(post("/orders"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"stockId\":9223372036854775807,\"type\":\"BUY\",\"quantity\":1,\"price\":10000}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(signedIn.withSession(delete("/orders/{orderId}", Long.MAX_VALUE)))
                .andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"type\":null,\"quantity\":1,\"price\":10000",
            "\"type\":\"INVALID\",\"quantity\":1,\"price\":10000",
            "\"type\":0,\"quantity\":1,\"price\":10000",
            "\"type\":\"0\",\"quantity\":1,\"price\":10000",
            "\"type\":\"BUY\",\"quantity\":null,\"price\":10000",
            "\"type\":\"BUY\",\"quantity\":0,\"price\":10000",
            "\"type\":\"BUY\",\"quantity\":-1,\"price\":10000",
            "\"type\":\"BUY\",\"quantity\":1.5,\"price\":10000",
            "\"type\":\"BUY\",\"quantity\":2147483648,\"price\":10000",
            "\"type\":\"BUY\",\"quantity\":1,\"price\":null",
            "\"type\":\"BUY\",\"quantity\":1,\"price\":0",
            "\"type\":\"BUY\",\"quantity\":1,\"price\":-1",
            "\"type\":\"BUY\",\"quantity\":1,\"price\":10000.5",
            "\"type\":\"BUY\",\"quantity\":2,\"price\":9223372036854775807"
    })
    void 잘못된_주문은_400을_반환하고_저장하지_않는다(String fields) throws Exception {
        mockMvc.perform(createRequest(fields)).andExpect(status().isBadRequest());
        assertThat(orderRepository.findAllByUserAndTypeAndStatus(user, OrderType.BUY, OrderStatus.PENDING))
                .isEmpty();
    }

    @Test
    void 필수_종목과_본문이_없으면_400을_반환한다() throws Exception {
        mockMvc.perform(signedIn.withSession(post("/orders"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"BUY\",\"quantity\":1,\"price\":10000}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(signedIn.withSession(post("/orders"))
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 로그인하지_않으면_주문_생성과_취소가_거절된다() throws Exception {
        OrderResponse order = createOrder(OrderType.BUY, 1);
        SessionCsrf anonymous = findCsrf(null);

        mockMvc.perform(anonymous.withSession(post("/orders"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody("\"type\":\"BUY\",\"quantity\":1,\"price\":10000")))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(anonymous.withSession(delete("/orders/{orderId}", order.getOrderId())))
                .andExpect(status().isUnauthorized());

        assertThat(orderRepository.findAllByUserAndTypeAndStatus(user, OrderType.BUY, OrderStatus.PENDING))
                .extracting(Order::getOrderId)
                .containsExactly(order.getOrderId());
    }

    @Test
    void 요청의_회원_ID와_상관없이_로그인한_회원의_주문으로_저장한다() throws Exception {
        User other = new User("다른회원", "other-order@test.com", user.getPassword(), 100_000L, 0L);
        em.persist(other);

        mockMvc.perform(createRequest("\"type\":\"BUY\",\"quantity\":1,\"price\":10000,\"userId\":"
                        + other.getUserId())
                        .queryParam("userId", other.getUserId().toString()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.userId").value(user.getUserId()));

        assertThat(orderRepository.findAllByUserAndTypeAndStatus(user, OrderType.BUY, OrderStatus.PENDING))
                .hasSize(1);
        assertThat(orderRepository.findAllByUserAndTypeAndStatus(other, OrderType.BUY, OrderStatus.PENDING))
                .isEmpty();
    }

    @Test
    void 로그인했어도_CSRF_토큰이_없으면_주문_생성과_취소를_거절한다() throws Exception {
        OrderResponse order = createOrder(OrderType.BUY, 1);

        mockMvc.perform(post("/orders").session(signedIn.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody("\"type\":\"BUY\",\"quantity\":1,\"price\":10000")))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/orders/{orderId}", order.getOrderId()).session(signedIn.session()))
                .andExpect(status().isForbidden());
        assertThat(orderRepository.findAllByUserAndTypeAndStatus(user, OrderType.BUY, OrderStatus.PENDING))
                .extracting(Order::getOrderId)
                .containsExactly(order.getOrderId());
    }

    @Test
    void 틀린_비밀번호로는_로그인할_수_없다() throws Exception {
        SessionCsrf anonymous = findCsrf(null);
        mockMvc.perform(loginRequest(anonymous, user.getEmail(), "incorrect-password"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(anonymous.withSession(delete("/orders/{orderId}", 1)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void UTF8로_정확히_72바이트인_비밀번호로_로그인할_수_있다() throws Exception {
        String password = "한".repeat(24);
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(72);
        User boundaryUser = new User("경계값회원", "boundary-order@test.com",
                passwordEncoder.encode(password), 100_000L, 0L);
        em.persist(boundaryUser);

        mockMvc.perform(loginRequest(findCsrf(null), boundaryUser.getEmail(), password))
                .andExpect(status().isNoContent());
    }

    @Test
    void UTF8로_73바이트인_비밀번호는_거절하고_로그인하지_않는다() throws Exception {
        String password = "가".repeat(23) + "abcd";
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(73);
        SessionCsrf anonymous = findCsrf(null);

        mockMvc.perform(loginRequest(anonymous, user.getEmail(), password))
                .andExpect(status().isBadRequest());
        mockMvc.perform(anonymous.withSession(delete("/orders/{orderId}", 1)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 로그인_URL의_쿼리는_폼_본문이_있어도_거절한다() throws Exception {
        SessionCsrf anonymous = findCsrf(null);

        mockMvc.perform(anonymous.withSession(post("/auth/login"))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .queryParam("email", "query-only@example.test")
                        .queryParam("password", "query-only"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(loginRequest(anonymous, user.getEmail(), PASSWORD)
                        .queryParam("email", "query-mixed@example.test"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(anonymous.withSession(delete("/orders/{orderId}", 1)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 로그인은_URL_인코딩_폼_본문만_받는다() throws Exception {
        mockMvc.perform(findCsrf(null).withSession(post("/auth/login"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"order-api@test.com\",\"password\":\"unused\"}"))
                .andExpect(status().isUnsupportedMediaType());
    }

    @Test
    void 로그아웃하면_기존_세션이_무효화된다() throws Exception {
        mockMvc.perform(signedIn.withSession(post("/auth/logout")))
                .andExpect(status().isNoContent());
        assertThat(signedIn.session().isInvalid()).isTrue();
    }

    @Test
    void 기존_회원_ID_경로는_주문을_생성할_수_없다() throws Exception {
        mockMvc.perform(signedIn.withSession(post("/users/{userId}/orders", user.getUserId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody("\"type\":\"BUY\",\"quantity\":1,\"price\":10000")))
                .andExpect(status().isNotFound());
        assertThat(orderRepository.findAllByUserAndTypeAndStatus(user, OrderType.BUY, OrderStatus.PENDING))
                .isEmpty();
    }

    private SessionCsrf signIn(String email) throws Exception {
        SessionCsrf anonymous = findCsrf(null);
        MvcResult result = mockMvc.perform(loginRequest(anonymous, email, PASSWORD))
                .andExpect(status().isNoContent())
                .andReturn();
        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        return findCsrf(session);
    }

    private MockHttpServletRequestBuilder loginRequest(SessionCsrf csrf, String email, String password) {
        return csrf.withSession(post("/auth/login"))
                .characterEncoding(StandardCharsets.UTF_8)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("email", email)
                .formField("password", password);
    }

    private SessionCsrf findCsrf(MockHttpSession session) throws Exception {
        MockHttpServletRequestBuilder request = get("/auth/csrf");
        if (session != null) {
            request.session(session);
        }
        MvcResult result = mockMvc.perform(request).andExpect(status().isOk()).andReturn();
        String response = result.getResponse().getContentAsString();
        return new SessionCsrf((MockHttpSession) result.getRequest().getSession(false),
                JsonPath.read(response, "$.headerName"), JsonPath.read(response, "$.token"));
    }

    private OrderResponse createOrder(OrderType type, int quantity) {
        return orderService.createOrder(user.getUserId(),
                new CreateOrderRequest(stock.getStockId(), type, quantity, 10_000L));
    }

    private MockHttpServletRequestBuilder createRequest(String fields) {
        return signedIn.withSession(post("/orders"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(orderBody(fields));
    }

    private String orderBody(String fields) {
        return "{\"stockId\":" + stock.getStockId() + "," + fields + "}";
    }

    private record SessionCsrf(MockHttpSession session, String csrfHeader, String csrfToken) {

        MockHttpServletRequestBuilder withSession(MockHttpServletRequestBuilder request) {
            return request.session(session).header(csrfHeader, csrfToken);
        }
    }
}
