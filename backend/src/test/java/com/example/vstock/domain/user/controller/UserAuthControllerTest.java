package com.example.vstock.domain.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.user.repository.UserRepository;
import com.example.vstock.domain.user.service.UserService;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class UserAuthControllerTest {

    private static final String EMAIL = "signup@test.com";
    private static final String PASSWORD = "signup-password";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private EntityManager em;

    @Test
    void 회원가입하면_초기_잔고를_지급하고_비밀번호를_해시로_저장한다() throws Exception {
        signUp("SignUp@Test.com", PASSWORD, "가입자")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.userId").isNumber())
                .andExpect(jsonPath("$.email").value(EMAIL))
                .andExpect(jsonPath("$.name").value("가입자"))
                .andExpect(jsonPath("$.balance").value(UserService.INITIAL_BALANCE))
                .andExpect(jsonPath("$.investment").value(UserService.INITIAL_BALANCE))
                .andExpect(jsonPath("$.password").doesNotExist());

        User saved = userRepository.findByEmail(EMAIL).orElseThrow();
        assertThat(saved.getPassword()).isNotEqualTo(PASSWORD);
        assertThat(passwordEncoder.matches(PASSWORD, saved.getPassword())).isTrue();
    }

    @Test
    void 이미_가입한_이메일은_대소문자가_달라도_409를_반환한다() throws Exception {
        signUp(EMAIL, PASSWORD, "가입자").andExpect(status().isCreated());

        signUp("SIGNUP@test.com", PASSWORD, "다른사람").andExpect(status().isConflict());
        assertThat(userRepository.findByEmail(EMAIL).orElseThrow().getName()).isEqualTo("가입자");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"email\":\"not-an-email\",\"password\":\"signup-password\",\"name\":\"가입자\"}",
            "{\"email\":\"\",\"password\":\"signup-password\",\"name\":\"가입자\"}",
            "{\"email\":\"signup@test.com\",\"password\":\"short\",\"name\":\"가입자\"}",
            "{\"email\":\"signup@test.com\",\"password\":\"signup-password\",\"name\":\" \"}",
            "{\"email\":\"signup@test.com\",\"password\":\"signup-password\",\"name\":\"123456789012345678901\"}",
            "{\"email\":\"signup@test.com\",\"name\":\"가입자\"}"
    })
    void 잘못된_회원가입_요청은_400을_반환하고_저장하지_않는다(String body) throws Exception {
        mockMvc.perform(post("/users").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        assertThat(userRepository.existsByEmail(EMAIL)).isFalse();
    }

    @Test
    void UTF8로_72바이트를_넘는_비밀번호로는_가입할_수_없다() throws Exception {
        String password = "가".repeat(23) + "abcd";
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(73);

        signUp(EMAIL, password, "가입자").andExpect(status().isBadRequest());
        assertThat(userRepository.existsByEmail(EMAIL)).isFalse();
    }

    @Test
    void 이메일_사용_가능_여부를_조회한다() throws Exception {
        mockMvc.perform(get("/users/emails/{email}/availability", EMAIL))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available").value(true));
        signUp(EMAIL, PASSWORD, "가입자").andExpect(status().isCreated());

        mockMvc.perform(get("/users/emails/{email}/availability", "SignUp@Test.com"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false));
    }

    @Test
    void 로그인하면_액세스_토큰을_발급하고_그_토큰으로_내_정보를_조회한다() throws Exception {
        signUp(EMAIL, PASSWORD, "가입자").andExpect(status().isCreated());

        String response = login("SIGNUP@test.com", PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(3600))
                .andExpect(jsonPath("$.email").value(EMAIL))
                .andReturn().getResponse().getContentAsString();
        String token = JsonPath.read(response, "$.accessToken");

        mockMvc.perform(get("/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(EMAIL))
                .andExpect(jsonPath("$.name").value("가입자"))
                .andExpect(jsonPath("$.balance").value(UserService.INITIAL_BALANCE))
                .andExpect(jsonPath("$.password").doesNotExist());
    }

    @Test
    void UTF8로_정확히_72바이트인_비밀번호로_가입하고_로그인할_수_있다() throws Exception {
        String password = "한".repeat(24);
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(72);

        signUp(EMAIL, password, "경계값").andExpect(status().isCreated());
        login(EMAIL, password).andExpect(status().isOk());
    }

    @Test
    void 이메일이나_비밀번호가_틀리면_같은_401을_반환한다() throws Exception {
        signUp(EMAIL, PASSWORD, "가입자").andExpect(status().isCreated());

        login(EMAIL, "incorrect-password").andExpect(status().isUnauthorized());
        login("nobody@test.com", PASSWORD).andExpect(status().isUnauthorized());
        login(EMAIL, "가".repeat(23) + "abcd").andExpect(status().isUnauthorized());
    }

    @Test
    void 로그인은_JSON_본문만_받는다() throws Exception {
        mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("email", EMAIL).formField("password", PASSWORD))
                .andExpect(status().isUnsupportedMediaType());
        mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + EMAIL + "\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 토큰이_없거나_잘못되면_내_정보_조회를_거절한다() throws Exception {
        mockMvc.perform(get("/users/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().exists(HttpHeaders.WWW_AUTHENTICATE));
        mockMvc.perform(get("/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 만료되거나_다른_키로_서명한_토큰은_거절한다() throws Exception {
        User user = persistUser();
        Instant now = Instant.now();
        String expired = encode(JwtClaimsSet.builder().issuer("vstock").subject(user.getUserId().toString())
                .claim("email", user.getEmail()).issuedAt(now.minusSeconds(7200)).expiresAt(now.minusSeconds(3600)).build());
        mockMvc.perform(get("/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + expired))
                .andExpect(status().isUnauthorized());

        String otherIssuer = encode(JwtClaimsSet.builder().issuer("someone-else").subject(user.getUserId().toString())
                .claim("email", user.getEmail()).issuedAt(now).expiresAt(now.plusSeconds(3600)).build());
        mockMvc.perform(get("/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + otherIssuer))
                .andExpect(status().isUnauthorized());

        String valid = encode(JwtClaimsSet.builder().issuer("vstock").subject(user.getUserId().toString())
                .claim("email", user.getEmail()).issuedAt(now).expiresAt(now.plusSeconds(3600)).build());
        String[] parts = valid.split("\\.");
        String tampered = parts[0] + "." + parts[1] + "." + new StringBuilder(parts[2]).reverse();
        mockMvc.perform(get("/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + tampered))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + valid))
                .andExpect(status().isOk());
    }

    @Test
    void 토큰의_회원_ID가_다른_이메일의_회원이면_거절한다() throws Exception {
        // DB를 다시 만든 뒤 같은 ID를 다른 회원이 쓰게 된 경우
        User user = persistUser();
        Instant now = Instant.now();
        String stale = encode(JwtClaimsSet.builder().issuer("vstock").subject(user.getUserId().toString())
                .claim("email", "previous-owner@test.com").issuedAt(now).expiresAt(now.plusSeconds(3600)).build());

        mockMvc.perform(get("/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + stale))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/users/me/orders").header(HttpHeaders.AUTHORIZATION, "Bearer " + stale))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 인증이_필요_없는_API는_토큰_없이_호출할_수_있다() throws Exception {
        mockMvc.perform(get("/stocks/{stockId}", Long.MAX_VALUE)).andExpect(status().isNotFound());
    }

    private User persistUser() {
        User user = new User("토큰회원", "token@test.com", passwordEncoder.encode(PASSWORD), 1_000L, 0L);
        em.persist(user);
        em.flush();
        return user;
    }

    private String encode(JwtClaimsSet claims) {
        return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private ResultActions signUp(String email, String password, String name) throws Exception {
        return mockMvc.perform(post("/users").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"%s\",\"name\":\"%s\"}".formatted(email, password, name)));
    }

    private ResultActions login(String email, String password) throws Exception {
        return mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password)));
    }
}
