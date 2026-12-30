package com.example.vstock.domain.user.service;

import com.example.vstock.domain.user.dto.CreateUserRequest;
import com.example.vstock.domain.user.dto.EmailAvailabilityResponse;
import com.example.vstock.domain.user.dto.UserResponse;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class UserService {

    /** 회원가입 시 지급하는 초기 잔고(100만 원). 투자 원금도 같은 값으로 시작한다. */
    public static final long INITIAL_BALANCE = 1_000_000L;
    /** BCrypt는 72바이트까지만 비교하므로 그보다 긴 비밀번호는 받지 않는다. */
    public static final int MAX_PASSWORD_BYTES = 72;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    @Transactional
    public UserResponse createUser(CreateUserRequest request) {
        if (request.password().getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "비밀번호는 UTF-8 기준 72바이트 이하여야 합니다.");
        }
        String email = normalizeEmail(request.email());
        if (userRepository.existsByEmail(email)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 가입된 이메일입니다.");
        }
        User user = new User(request.name().strip(), email, passwordEncoder.encode(request.password()),
                INITIAL_BALANCE, INITIAL_BALANCE);
        try {
            userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            // 동시에 같은 이메일로 가입하면 unique 제약에서 걸린다
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 가입된 이메일입니다.");
        }
        return UserResponse.from(user);
    }

    @Transactional(readOnly = true)
    public UserResponse findUserById(Long userId) {
        return userRepository.findById(userId)
                .map(UserResponse::from)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다."));
    }

    @Transactional(readOnly = true)
    public EmailAvailabilityResponse findEmailAvailability(String email) {
        return new EmailAvailabilityResponse(!userRepository.existsByEmail(normalizeEmail(email)));
    }

    /** 이메일은 앞뒤 공백을 지우고 소문자로 저장·비교한다. */
    public static String normalizeEmail(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }
}
