package com.example.vstock.global.sse;

import com.example.vstock.domain.stock.entity.CandleInterval;

/**
 * SSE 스트림의 토픽 이름. 문자열은 여기서만 만들고 기능 코드에서 하드코딩하지 않는다.
 *
 * <p>토픽 이름은 그대로 SSE의 {@code event:} 이름이 된다. 클라이언트는 {@code /stream?topics=...}에
 * 받고 싶은 토픽을 쉼표로 나열하고, 같은 이름의 이벤트로 수신한다.
 *
 * <ul>
 *   <li>{@code price:{stockId}} — 최신 체결가</li>
 *   <li>{@code orderbook:{stockId}} — 호가 변동</li>
 *   <li>{@code candles:{stockId}:{interval}} — 봉 갱신 (interval은 {@code 1m, 10m, 1h, 1d, 1M})</li>
 * </ul>
 */
public final class StreamTopic {

    private StreamTopic() {
    }

    /** 종목의 최신 체결가 토픽. */
    public static String stockPrice(Long stockId) {
        return "price:" + requireId(stockId);
    }

    /** 종목의 호가 변동 토픽. */
    public static String stockOrderbook(Long stockId) {
        return "orderbook:" + requireId(stockId);
    }

    /** 종목의 봉 갱신 토픽. intervalCode는 {@code 1m}, {@code 10m}, {@code 1h}, {@code 1d}, {@code 1M} 중 하나다. */
    /** {@code orders:} 토픽의 접두어. 회원 본인 주문 알림이라 {@link #parse}로는 구독할 수 없고 스트림 티켓으로만 연다. */
    public static final String USER_ORDERS_PREFIX = "orders:";

    /** 회원 본인의 주문 변경 알림 토픽. */
    public static String userOrders(Long userId) {
        if (userId == null || userId <= 0) {
            throw new IllegalArgumentException("userId은(는) 양수여야 합니다.");
        }
        return USER_ORDERS_PREFIX + userId;
    }

    /** {@code notifications:} 토픽의 접두어. 주문 알림처럼 스트림 티켓으로만 연다. */
    public static final String USER_NOTIFICATIONS_PREFIX = "notifications:";

    /** 회원 본인의 알림(뉴스 공개, 내 주문 체결) 토픽. */
    public static String userNotifications(Long userId) {
        if (userId == null || userId <= 0) {
            throw new IllegalArgumentException("userId은(는) 양수여야 합니다.");
        }
        return USER_NOTIFICATIONS_PREFIX + userId;
    }

    /** {@code orderbook:} 토픽의 접두어. */
    public static final String ORDERBOOK_PREFIX = "orderbook:";

    /** {@code orderbook:{stockId}} 토픽의 종목 ID. 형식이 다르면 예외. */
    public static long parseOrderbookStockId(String topic) {
        if (!topic.startsWith(ORDERBOOK_PREFIX)) {
            throw new IllegalArgumentException("호가 토픽이 아닙니다: " + topic);
        }
        return Long.parseLong(topic.substring(ORDERBOOK_PREFIX.length()));
    }

    public static String stockCandle(Long stockId, String intervalCode) {
        if (intervalCode == null || intervalCode.isBlank()) {
            throw new IllegalArgumentException("intervalCode은(는) 비어 있을 수 없습니다.");
        }
        return "candles:" + requireId(stockId) + ":" + intervalCode;
    }

    /**
     * 클라이언트가 요청한 토픽 문자열을 검증한다. 형식이 틀리면 {@link IllegalArgumentException}.
     * 지원하지 않는 종류나 간격을 구독으로 받아 두면 영원히 오지 않는 이벤트를 기다리게 되므로 연결 시점에 거절한다.
     */
    public static String parse(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("토픽이 비어 있습니다.");
        }
        String[] parts = raw.trim().split(":", -1);
        try {
            if (parts.length == 2 && parts[0].equals("price")) {
                return stockPrice(Long.parseLong(parts[1]));
            }
            if (parts.length == 2 && parts[0].equals("orderbook")) {
                return stockOrderbook(Long.parseLong(parts[1]));
            }
            if (parts.length == 3 && parts[0].equals("candles")) {
                return stockCandle(Long.parseLong(parts[1]), CandleInterval.fromCode(parts[2]).getCode());
            }
        } catch (NumberFormatException e) {
            // 아래에서 같은 메시지로 거절한다.
        }
        throw new IllegalArgumentException("지원하지 않는 토픽입니다. topic=" + raw);
    }

    private static long requireId(Long stockId) {
        if (stockId == null || stockId <= 0) {
            throw new IllegalArgumentException("stockId은(는) 양수여야 합니다.");
        }
        return stockId;
    }
}
