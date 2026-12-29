package com.example.vstock.domain.order.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.vstock.domain.user.entity.User;
import com.example.vstock.global.security.JwtTokenProvider;
import com.example.vstock.global.security.StreamTicketService;
import jakarta.persistence.EntityManager;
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
class OrderStreamControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EntityManager em;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private StreamTicketService ticketService;

    private User user;

    @BeforeEach
    void setUp() {
        user = new User("알림회원", "stream@test.com", "hash", 1_000_000L, 1_000_000L);
        em.persist(user);
        em.flush();
    }

    @Test
    void 티켓은_로그인한_회원만_받는다() throws Exception {
        mockMvc.perform(post("/users/me/stream-tickets")).andExpect(status().isUnauthorized());

        String token = jwtTokenProvider.createAccessToken(user.getUserId(), user.getEmail()).value();
        mockMvc.perform(post("/users/me/stream-tickets").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.ticket").isString())
                .andExpect(jsonPath("$.expiresIn").value(30));
    }

    @Test
    void 티켓으로_한_번_연결하고_다시_쓰거나_없으면_401이다() throws Exception {
        String ticket = ticketService.issue(user.getUserId());

        mockMvc.perform(get("/stream").param("ticket", ticket)).andExpect(request().asyncStarted());
        mockMvc.perform(get("/stream").param("ticket", ticket)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/stream").param("ticket", "")).andExpect(status().isUnauthorized());
        // 티켓이 없으면 기존 시세 스트림 그대로다
        mockMvc.perform(get("/stream").param("topics", "price:1")).andExpect(request().asyncStarted());
    }

    @Test
    void 탈퇴했거나_없는_회원의_티켓은_401이다() throws Exception {
        String ticket = ticketService.issue(Long.MAX_VALUE);

        mockMvc.perform(get("/stream").param("ticket", ticket)).andExpect(status().isUnauthorized());
    }

    @Test
    void 일반_스트림으로는_주문_토픽을_구독할_수_없다() throws Exception {
        mockMvc.perform(get("/stream").param("topics", "orders:" + user.getUserId()))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/stream").param("topics", "notifications:" + user.getUserId()))
                .andExpect(status().isBadRequest());
    }
}
