package com.example.vstock.domain.user.service;

import com.example.vstock.domain.user.dto.LoginRequest;
import com.example.vstock.domain.user.dto.LoginResponse;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.user.repository.UserRepository;
import com.example.vstock.global.security.JwtTokenProvider;
import com.example.vstock.global.security.JwtTokenProvider.AccessToken;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    // 없는 이메일도 비밀번호 비교 시간을 같게 만들어, 응답 시간으로 가입 여부를 알 수 없게 한다
    private final String dummyPasswordHash;

    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder,
                       JwtTokenProvider jwtTokenProvider) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
        this.dummyPasswordHash = passwordEncoder.encode("vstock-dummy-password");
    }

    /** 이메일과 비밀번호가 맞으면 액세스 토큰을 발급한다. 어느 쪽이 틀렸는지는 구분하지 않고 401을 반환한다. */
    @Transactional(readOnly = true)
    public LoginResponse login(LoginRequest request) {
        if (request.password().getBytes(StandardCharsets.UTF_8).length > UserService.MAX_PASSWORD_BYTES) {
            throw loginFailed();
        }
        Optional<User> found = userRepository.findByEmail(UserService.normalizeEmail(request.email()));
        String hash = found.map(User::getPassword).orElse(dummyPasswordHash);
        boolean matches = passwordEncoder.matches(request.password(), hash);
        User user = found.filter(ignored -> matches).orElseThrow(AuthService::loginFailed);

        AccessToken token = jwtTokenProvider.createAccessToken(user.getUserId(), user.getEmail());
        return new LoginResponse(token.value(), LoginResponse.BEARER, token.expiresIn(), user.getUserId(),
                user.getEmail());
    }

    private static ResponseStatusException loginFailed() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "이메일 또는 비밀번호가 올바르지 않습니다.");
    }
}
