package com.example.vstock.global.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class StreamTicketServiceTest {

    private Instant now = Instant.parse("2026-12-27T00:00:00Z");
    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    };
    private final StreamTicketService service = new StreamTicketService(clock);

    @Test
    void 티켓은_한_번만_쓸_수_있다() {
        String ticket = service.issue(7L);

        assertThat(ticket).hasSizeGreaterThanOrEqualTo(43).matches("[A-Za-z0-9_-]+");
        assertThat(service.consume(ticket)).contains(7L);
        assertThat(service.consume(ticket)).isEmpty();
    }

    @Test
    void 만료된_티켓과_모르는_티켓은_쓸_수_없다() {
        String ticket = service.issue(7L);
        now = now.plus(StreamTicketService.TTL);

        assertThat(service.consume(ticket)).isEmpty();
        assertThat(service.consume("unknown")).isEmpty();
        assertThat(service.consume(null)).isEmpty();
    }

    @Test
    void 티켓마다_값이_다르다() {
        assertThat(service.issue(1L)).isNotEqualTo(service.issue(1L));
    }
}
