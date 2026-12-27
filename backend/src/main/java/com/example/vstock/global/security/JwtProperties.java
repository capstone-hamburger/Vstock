package com.example.vstock.global.security;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * JWT 설정 ({@code vstock.jwt.*}).
 *
 * <p>값이 잘못되면 생성자에서 예외를 던져 앱이 기동되지 않는다.
 *
 * @param secret              HS256 서명 키. 환경변수 {@code JWT_SECRET}로 주입하고 32바이트 이상이어야 한다.
 * @param accessTokenValidity 액세스 토큰 유효 시간
 */
@ConfigurationProperties("vstock.jwt")
public record JwtProperties(String secret, @DefaultValue("1h") Duration accessTokenValidity) {

    private static final int MIN_SECRET_BYTES = 32;

    public JwtProperties {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalArgumentException("vstock.jwt.secret(JWT_SECRET)는 32바이트 이상이어야 합니다.");
        }
        if (accessTokenValidity == null || accessTokenValidity.isNegative() || accessTokenValidity.isZero()) {
            throw new IllegalArgumentException("vstock.jwt.access-token-validity는 0보다 커야 합니다.");
        }
    }

    SecretKey secretKey() {
        return new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    @Override
    public String toString() {
        return "JwtProperties[secret=****, accessTokenValidity=" + accessTokenValidity + "]";
    }
}
