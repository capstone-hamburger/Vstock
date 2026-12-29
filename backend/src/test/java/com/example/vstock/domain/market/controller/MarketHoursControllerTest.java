package com.example.vstock.domain.market.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.vstock.domain.market.entity.MarketHoursSetting;
import com.example.vstock.domain.market.repository.MarketHoursSettingRepository;
import com.example.vstock.domain.market.service.MarketHoursService;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.global.security.JwtTokenProvider;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class MarketHoursControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EntityManager em;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private MarketHoursSettingRepository settingRepository;

    @Autowired
    private MarketHoursService marketHoursService;

    // DB는 롤백되지만 메모리 값은 남으므로 다시 읽게 비운다
    @BeforeEach
    @AfterEach
    void clearCache() {
        ReflectionTestUtils.setField(marketHoursService, "extended", null);
    }

    @Test
    void 장_시간은_로그인_없이_조회한다() throws Exception {
        mockMvc.perform(get("/stocks/market-hours"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.extended").value(false))
                .andExpect(jsonPath("$.openTime").value("09:00"))
                .andExpect(jsonPath("$.closeTime").value("17:00"));
    }

    @Test
    void 로그인한_회원이_켜고_끄면_DB에_저장된다() throws Exception {
        String token = token();

        update(token, "{\"extended\": true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.extended").value(true))
                .andExpect(jsonPath("$.openTime").value("04:00"))
                .andExpect(jsonPath("$.closeTime").value("23:59"));
        em.flush();
        em.clear();
        assertThat(settingRepository.findById(MarketHoursSetting.SINGLE_ID).orElseThrow().isExtended()).isTrue();

        update(token, "{\"extended\": false}").andExpect(jsonPath("$.extended").value(false));
        em.flush();
        em.clear();
        assertThat(settingRepository.findAll()).singleElement()
                .satisfies(setting -> assertThat(setting.isExtended()).isFalse());
    }

    @Test
    void 로그인하지_않으면_바꿀_수_없다() throws Exception {
        mockMvc.perform(put("/stocks/market-hours").contentType(MediaType.APPLICATION_JSON).content("{\"extended\": true}"))
                .andExpect(status().isUnauthorized());
        assertThat(marketHoursService.findMarketHours().extended()).isFalse();
    }

    @Test
    void 값이_없으면_400이다() throws Exception {
        update(token(), "{}").andExpect(status().isBadRequest());
    }

    private org.springframework.test.web.servlet.ResultActions update(String token, String body) throws Exception {
        return mockMvc.perform(put("/stocks/market-hours").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String token() {
        User user = new User("장시간회원", "market-hours@test.com", "hash", 1_000_000L, 1_000_000L);
        em.persist(user);
        em.flush();
        return jwtTokenProvider.createAccessToken(user.getUserId(), user.getEmail()).value();
    }
}
