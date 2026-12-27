package com.example.vstock.global.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class JwtPropertiesTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";

    @Test
    void 서명_키가_없거나_32바이트보다_짧으면_기동하지_않는다() {
        assertThatThrownBy(() -> new JwtProperties(null, Duration.ofHours(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JwtProperties(SECRET.substring(1), Duration.ofHours(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> new JwtProperties(SECRET, Duration.ofHours(1))).doesNotThrowAnyException();
    }

    @Test
    void 유효_시간은_0보다_커야_한다() {
        assertThatThrownBy(() -> new JwtProperties(SECRET, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JwtProperties(SECRET, Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 문자열로_바꿔도_서명_키를_드러내지_않는다() {
        assertThat(new JwtProperties(SECRET, Duration.ofHours(1)).toString()).doesNotContain(SECRET);
    }
}
