package com.example.vstock.infra.engine;

import com.example.vstock.infra.engine.dto.EngineCancelRequest;
import com.example.vstock.infra.engine.dto.EngineCancelResult;
import com.example.vstock.infra.engine.dto.EngineCurrentPrice;
import com.example.vstock.infra.engine.dto.EngineCurrentPriceRequest;
import com.example.vstock.infra.engine.dto.EngineErrorReply;
import com.example.vstock.infra.engine.dto.EngineOrderBook;
import com.example.vstock.infra.engine.dto.EngineOrderRequest;
import com.example.vstock.infra.engine.dto.EngineOrderResult;
import com.example.vstock.infra.engine.dto.EngineReply;
import com.example.vstock.infra.engine.dto.EngineRequest;
import com.example.vstock.infra.engine.dto.EngineTrade;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 매칭 엔진 WebSocket JSON 변환. 형식은 stock-matching-engine 저장소의
 * {@code docs/backend-json-api.md}(develop ad4a54f 기준)를 따른다.
 *
 * <p>요청은 명세가 정한 필드만 보낸다(추가 필드는 엔진이 거절한다). 응답의 ID·가격·수량은 JSON 정수만 받는다.
 */
@Component
public class EngineJsonCodec {

    private final JsonMapper mapper = JsonMapper.builder().build();

    public String toJson(EngineRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        switch (request) {
            case EngineOrderRequest order -> {
                body.put("type", order.type());
                body.put("stockId", order.stockId());
                body.put("orderId", order.orderId());
                body.put("userId", order.userId());
                body.put("status", "PENDING");
                body.put("price", order.price());
                body.put("quantity", order.quantity());
            }
            case EngineCancelRequest cancel -> {
                body.put("type", "CANCEL_ORDER");
                body.put("stockId", cancel.stockId());
                body.put("orderId", cancel.orderId());
                body.put("userId", cancel.userId());
            }
            case EngineCurrentPriceRequest price -> {
                body.put("type", "GET_CURRENT_PRICE");
                body.put("stockId", price.stockId());
            }
        }
        return mapper.writeValueAsString(body);
    }

    /**
     * 요청에 대한 응답이면 값을, 호가 스냅샷·구독 확인처럼 요청과 짝이 없는 메시지면 빈 값을 돌려준다.
     *
     * @throws EngineProtocolException 명세와 다른 메시지
     */
    public Optional<EngineReply> parseReply(String text) {
        JsonNode root;
        try {
            root = mapper.readTree(text);
        } catch (JacksonException e) {
            throw new EngineProtocolException("엔진 응답이 JSON이 아닙니다: " + abbreviate(text), e);
        }
        if (root == null || !root.isObject()) {
            throw new EngineProtocolException("엔진 응답이 JSON 객체가 아닙니다: " + abbreviate(text));
        }
        String event = string(root, "event");
        return switch (event) {
            case "ORDER_RESULT" -> Optional.of(new EngineOrderResult(
                    integer(root, "orderId"), integer(root, "stockId"), bool(root, "accepted"),
                    string(root, "engineStatus"), string(root, "rejectionReason"),
                    integer(root, "filledQuantity"), integer(root, "remainingQuantity"), trades(root)));
            case "CANCEL_RESULT" -> Optional.of(new EngineCancelResult(
                    integer(root, "orderId"), integer(root, "stockId"), bool(root, "success"),
                    integer(root, "canceledQuantity"), string(root, "failureReason")));
            case "ERROR" -> Optional.of(new EngineErrorReply(string(root, "code"), optionalString(root, "message")));
            case "CURRENT_PRICE" -> Optional.of(new EngineCurrentPrice(integer(root, "stockId"),
                    root.path("price").isNull() ? null : integer(root, "price")));
            case "ORDER_BOOK_SNAPSHOT", "ORDER_BOOK_SUBSCRIBED", "ORDER_BOOK_UNSUBSCRIBED" -> Optional.empty();
            default -> throw new EngineProtocolException("알 수 없는 엔진 이벤트: " + event);
        };
    }

    Optional<EngineOrderBook> findOrderBook(String text, long stockId) {
        JsonNode root = mapper.readTree(text);
        if (integer(root, "stockId") != stockId) {
            throw new EngineProtocolException("호가 종목 불일치 stockId=" + stockId);
        }
        return switch (string(root, "event")) {
            case "ORDER_BOOK_SUBSCRIBED" -> Optional.empty();
            case "ORDER_BOOK_SNAPSHOT" -> Optional.of(new EngineOrderBook(
                    levels(root.path("bids")), levels(root.path("asks"))));
            default -> throw new EngineProtocolException("호가 구독 실패 stockId=" + stockId);
        };
    }

    private Map<Long, Long> levels(JsonNode levels) {
        if (!levels.isArray() || levels.size() > 5) {
            throw new EngineProtocolException("호가 배열 오류");
        }
        Map<Long, Long> result = new LinkedHashMap<>();
        for (JsonNode level : levels) {
            long price = integer(level, "price");
            long quantity = integer(level, "quantity");
            if (price <= 0 || quantity <= 0 || result.put(price, quantity) != null) {
                throw new EngineProtocolException("호가 가격 또는 잔량 오류");
            }
        }
        return result;
    }

    private List<EngineTrade> trades(JsonNode root) {
        JsonNode array = root.get("trades");
        if (array == null || !array.isArray()) {
            throw new EngineProtocolException("trades 배열이 없습니다.");
        }
        List<EngineTrade> trades = new ArrayList<>(array.size());
        for (JsonNode trade : array) {
            trades.add(new EngineTrade(integer(trade, "tradeId"), integer(trade, "buyOrderId"),
                    integer(trade, "sellOrderId"), integer(trade, "price"), integer(trade, "quantity"),
                    integer(trade, "executedAt")));
        }
        return trades;
    }

    private static long integer(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            throw new EngineProtocolException(field + "가 int64 정수가 아닙니다.");
        }
        return value.longValue();
    }

    private static boolean bool(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isBoolean()) {
            throw new EngineProtocolException(field + "가 불리언이 아닙니다.");
        }
        return value.booleanValue();
    }

    private static String string(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isString()) {
            throw new EngineProtocolException(field + "가 문자열이 아닙니다.");
        }
        return value.stringValue();
    }

    private static String optionalString(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || !value.isString() ? null : value.stringValue();
    }

    private static String abbreviate(String text) {
        return text == null || text.length() <= 200 ? text : text.substring(0, 200) + "...";
    }
}
