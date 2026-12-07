package com.example.vstock.infra.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.trade.entity.Trade;
import com.example.vstock.infra.engine.dto.EngineCancelRequest;
import com.example.vstock.infra.engine.dto.EngineCancelResult;
import com.example.vstock.infra.engine.dto.EngineErrorReply;
import com.example.vstock.infra.engine.dto.EngineOrderRequest;
import com.example.vstock.infra.engine.dto.EngineOrderResult;
import com.example.vstock.infra.engine.dto.EngineTrade;
import java.time.Instant;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** 엔진 명세(docs/backend-json-api.md, develop ad4a54f)의 예시 JSON을 그대로 사용한다. */
class EngineJsonCodecTest {

    private final EngineJsonCodec codec = new EngineJsonCodec();

    @Test
    void 신규_주문과_취소_요청은_명세의_필드만_순서대로_보낸다() {
        assertThat(codec.toJson(new EngineOrderRequest("SELL", 1001, 2001, 20, 10_100, 7))).isEqualTo(
                "{\"type\":\"SELL\",\"stockId\":1001,\"orderId\":2001,\"userId\":20,\"status\":\"PENDING\","
                        + "\"price\":10100,\"quantity\":7}");
        assertThat(codec.toJson(new EngineCancelRequest(1001, 2001, 20))).isEqualTo(
                "{\"type\":\"CANCEL_ORDER\",\"stockId\":1001,\"orderId\":2001,\"userId\":20}");
    }

    @Test
    void 엔진_범위를_넘는_가격과_수량은_보내지_않는다() {
        assertThatThrownBy(() -> new EngineOrderRequest("BUY", 1, 1, 1, 2_147_483_648L, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EngineOrderRequest("HOLD", 1, 1, 1, 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 체결_응답을_trades_순서대로_읽는다() {
        EngineOrderResult result = (EngineOrderResult) codec.parseReply("""
                {"event":"ORDER_RESULT","orderId":1001,"stockId":1001,"accepted":true,"status":"COMPLETE",
                 "engineStatus":"FILLED","rejectionReason":"NONE","filledQuantity":3,"remainingQuantity":0,
                 "trades":[{"tradeId":1,"buyOrderId":1001,"sellOrderId":2001,"price":10100,"quantity":3,
                            "executedAt":1793923200123}]}
                """).orElseThrow();
        assertThat(result.accepted()).isTrue();
        assertThat(result.trades()).containsExactly(new EngineTrade(1, 1001, 2001, 10_100, 3, 1_793_923_200_123L));
    }

    @Test
    void executedAt은_UTC_epoch_밀리초이고_DB에는_서울_시각으로_저장된다() {
        // 명세: 1793923200123 = 2026-11-06T00:00:00.123Z
        assertThat(Instant.ofEpochMilli(1_793_923_200_123L)).isEqualTo(Instant.parse("2026-11-06T00:00:00.123Z"));
        Trade trade = Trade.of(new Stock("s", Sector.IT, 1L), 10_100, 3, Instant.ofEpochMilli(1_793_923_200_123L), 1L, 2L, "session", 1L);
        assertThat(trade.getExecutedAt()).isEqualTo(LocalDateTime.of(2026, 11, 6, 9, 0, 0, 123_000_000));
    }

    @Test
    void 거절과_취소_결과와_오류를_읽고_호가_스냅샷은_요청_응답이_아니다() {
        EngineOrderResult rejected = (EngineOrderResult) codec.parseReply("""
                {"event":"ORDER_RESULT","orderId":1001,"stockId":1001,"accepted":false,"status":null,
                 "engineStatus":"REJECTED","rejectionReason":"DUPLICATE_ORDER_ID","filledQuantity":0,
                 "remainingQuantity":0,"trades":[]}
                """).orElseThrow();
        assertThat(rejected.rejectionReason()).isEqualTo(EngineOrderResult.DUPLICATE_ORDER_ID);

        assertThat(codec.parseReply("""
                {"event":"CANCEL_RESULT","orderId":2001,"stockId":1001,"success":true,"canceledQuantity":4,
                 "failureReason":"NONE"}
                """)).contains(new EngineCancelResult(2001, 1001, true, 4, "NONE"));
        assertThat(codec.parseReply("""
                {"event":"ERROR","code":"UNKNOWN_STOCK","message":"No engine registered for stockId"}
                """)).contains(new EngineErrorReply("UNKNOWN_STOCK", "No engine registered for stockId"));
        assertThat(codec.parseReply("""
                {"event":"ORDER_BOOK_SNAPSHOT","stockId":1001,"bids":[],"asks":[]}
                """)).isEmpty();
    }

    @Test
    void 숫자가_정수가_아니면_명세_위반으로_거절한다() {
        assertThatThrownBy(() -> codec.parseReply("""
                {"event":"CANCEL_RESULT","orderId":"2001","stockId":1001,"success":true,"canceledQuantity":4,
                 "failureReason":"NONE"}
                """)).isInstanceOf(EngineProtocolException.class);
        assertThatThrownBy(() -> codec.parseReply("not json")).isInstanceOf(EngineProtocolException.class);
    }
}
