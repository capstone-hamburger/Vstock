package com.example.vstock.global.security;

import com.example.vstock.domain.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.stereotype.Component;

/**
 * 검증된 JWT를 {@link CustomUserDetails} 인증 주체로 바꾼다.
 *
 * <p>DB를 다시 만들면 회원 ID가 1부터 다시 쓰이므로, 토큰의 ID와 이메일이 지금 회원과 모두 맞을 때만 인증한다.
 * 맞지 않으면 401을 반환한다.
 */
@Component
@RequiredArgsConstructor
class UserJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final UserRepository userRepository;

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        Long userId = parseUserId(jwt.getSubject());
        String email = jwt.getClaimAsString(JwtTokenProvider.EMAIL_CLAIM);
        boolean matches = email != null && userRepository.findById(userId)
                .map(user -> user.getEmail().equals(email))
                .orElse(false);
        if (!matches) {
            throw new InvalidBearerTokenException("토큰의 회원을 찾을 수 없습니다.");
        }
        return new UsernamePasswordAuthenticationToken(new CustomUserDetails(userId, email), null,
                AuthorityUtils.createAuthorityList("ROLE_USER"));
    }

    private static Long parseUserId(String subject) {
        try {
            long userId = Long.parseLong(subject);
            if (userId > 0) {
                return userId;
            }
        } catch (NumberFormatException e) {
            // 아래에서 같은 예외로 처리한다
        }
        throw new InvalidBearerTokenException("토큰의 회원 ID가 올바르지 않습니다.");
    }
}
