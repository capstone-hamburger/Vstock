package com.example.vstock.infra.engine;

import java.net.ConnectException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 테스트용 엔진. 실제 엔진(stock-matching-engine develop ad4a54f)의 JSON 명세와 매칭 규칙
 * (가격-시간 우선, 체결가는 대기 주문 가격, 잔량 전체 취소, 실패 사유 검사 순서)을 따라 메모리에서 동작한다.
 *
 * <p>실제 엔진으로는 만들기 어려운 장애를 끼워 넣는다: 연결 거부, 응답 유실 후 연결 끊김, 요청 미처리 후 끊김,
 * 엔진 재시작, 내부 오류 응답.
 */
public class FakeMatchingEngine implements EngineTransport.Factory {

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final List<Connection> connections = new CopyOnWriteArrayList<>();
    private final AtomicInteger loseResponses = new AtomicInteger();
    private final AtomicInteger dropRequests = new AtomicInteger();
    private final AtomicInteger internalErrors = new AtomicInteger();
    private final List<String> received = new CopyOnWriteArrayList<>();

    private volatile boolean available = true;
    private State state = new State();

    @Override
    public EngineTransport create() {
        return new Connection();
    }

    // ---- 장애 주입 ----

    public void setAvailable(boolean available) {
        this.available = available;
        if (!available) {
            disconnectAll();
        }
    }

    /** 다음 요청 n개는 처리하되 응답을 보내지 않고 연결을 끊는다(응답 유실). */
    public void loseNextResponses(int count) {
        loseResponses.set(count);
    }

    /** 다음 요청 n개는 처리하지 않고 연결을 끊는다(요청 유실). */
    public void dropNextRequests(int count) {
        dropRequests.set(count);
    }

    /** 다음 요청 n개는 처리한 뒤 INTERNAL_ERROR로 응답한다. */
    public void internalErrorAfterProcessing(int count) {
        internalErrors.set(count);
    }

    /** 엔진 프로세스 재시작: 호가창, 주문, 체결 ID를 모두 잃고 연결도 끊긴다. */
    public void restart() {
        synchronized (this) {
            state = new State();
        }
        disconnectAll();
    }

    public void disconnectAll() {
        for (Connection connection : connections) {
            connection.closeFromServer();
        }
    }

    public List<String> receivedMessages() {
        return received;
    }

    public synchronized int restingQuantity(long orderId) {
        EngineOrder order = state.orders.get(orderId);
        return order == null || order.status != Status.OPEN ? 0 : (int) order.remaining;
    }

    public synchronized void updateLastPrice(Long price) {
        state.lastPrice = price;
    }

    // ---- 처리 ----

    private synchronized String handle(String text) {
        JsonNode req = mapper.readTree(text);
        String type = req.get("type").stringValue();
        return switch (type) {
            case "BUY", "SELL" -> submit(req, type);
            case "CANCEL_ORDER" -> cancel(req);
            case "GET_CURRENT_PRICE" -> json(map("event", "CURRENT_PRICE", "stockId", req.get("stockId").longValue(),
                    "price", state.lastPrice));
            case "SUBSCRIBE_ORDER_BOOK" -> json(map("event", "ORDER_BOOK_SNAPSHOT",
                    "stockId", req.get("stockId").longValue(), "bids", levels(state.bids, Comparator.reverseOrder()),
                    "asks", levels(state.asks, Comparator.naturalOrder())));
            default -> json(map("event", "ERROR", "code", "INVALID_ORDER", "message", "unsupported"));
        };
    }

    private List<Map<String, Object>> levels(List<EngineOrder> orders, Comparator<Long> direction) {
        Map<Long, Long> quantities = new TreeMap<>(direction);
        orders.forEach(order -> quantities.merge(order.price, order.remaining, Long::sum));
        return quantities.entrySet().stream().limit(5)
                .map(level -> map("price", level.getKey(), "quantity", level.getValue())).toList();
    }

    private String submit(JsonNode req, String type) {
        long stockId = req.get("stockId").longValue();
        long orderId = req.get("orderId").longValue();
        long userId = req.get("userId").longValue();
        long price = req.get("price").longValue();
        long quantity = req.get("quantity").longValue();
        if (req.size() != 7 || !"PENDING".equals(req.get("status").stringValue())) {
            return json(map("event", "ERROR", "code", "INVALID_ORDER", "message", "fields"));
        }
        if (state.orders.containsKey(orderId)) {
            return orderResult(orderId, stockId, false, null, "REJECTED", "DUPLICATE_ORDER_ID", 0, 0, List.of());
        }
        EngineOrder incoming = new EngineOrder(orderId, userId, "BUY".equals(type), price, quantity);
        state.orders.put(orderId, incoming);
        List<Map<String, Object>> trades = new ArrayList<>();
        List<EngineOrder> book = incoming.buy ? state.asks : state.bids;
        while (incoming.remaining > 0 && !book.isEmpty()) {
            EngineOrder best = best(book, !incoming.buy);
            boolean crosses = incoming.buy ? best.price <= incoming.price : best.price >= incoming.price;
            if (!crosses) {
                break;
            }
            long qty = Math.min(best.remaining, incoming.remaining);
            best.remaining -= qty;
            incoming.remaining -= qty;
            state.lastPrice = best.price;
            trades.add(map("tradeId", ++state.tradeSeq,
                    "buyOrderId", incoming.buy ? incoming.orderId : best.orderId,
                    "sellOrderId", incoming.buy ? best.orderId : incoming.orderId,
                    "price", best.price, "quantity", qty, "executedAt", System.currentTimeMillis()));
            if (best.remaining == 0) {
                best.status = Status.FILLED;
                book.remove(best);
            }
        }
        long filled = quantity - incoming.remaining;
        String engineStatus;
        if (incoming.remaining == 0) {
            incoming.status = Status.FILLED;
            engineStatus = "FILLED";
        } else {
            (incoming.buy ? state.bids : state.asks).add(incoming);
            engineStatus = filled > 0 ? "PARTIALLY_FILLED" : "OPEN";
        }
        return orderResult(orderId, stockId, true, incoming.remaining == 0 ? "COMPLETE" : "PENDING", engineStatus,
                "NONE", filled, incoming.remaining, trades);
    }

    // 가격 우선, 같은 가격이면 먼저 들어온 주문(리스트 앞쪽)
    private static EngineOrder best(List<EngineOrder> book, boolean highestFirst) {
        EngineOrder best = null;
        for (EngineOrder order : book) {
            if (best == null || (highestFirst ? order.price > best.price : order.price < best.price)) {
                best = order;
            }
        }
        return best;
    }

    private String cancel(JsonNode req) {
        long stockId = req.get("stockId").longValue();
        long orderId = req.get("orderId").longValue();
        long userId = req.get("userId").longValue();
        if (req.size() != 4) {
            return json(map("event", "ERROR", "code", "INVALID_REQUEST", "message", "fields"));
        }
        EngineOrder order = state.orders.get(orderId);
        String reason;
        long canceled = 0;
        if (order == null) {
            reason = "ORDER_NOT_FOUND";
        } else if (order.userId != userId) {
            reason = "NOT_OWNER";
        } else if (order.status == Status.FILLED) {
            reason = "ALREADY_FILLED";
        } else if (order.status == Status.CANCELED) {
            reason = "ALREADY_CANCELED";
        } else {
            reason = "NONE";
            canceled = order.remaining;
            order.remaining = 0;
            order.status = Status.CANCELED;
            state.bids.remove(order);
            state.asks.remove(order);
        }
        return json(map("event", "CANCEL_RESULT", "orderId", orderId, "stockId", stockId,
                "success", "NONE".equals(reason), "canceledQuantity", canceled, "failureReason", reason));
    }

    private String orderResult(long orderId, long stockId, boolean accepted, String status, String engineStatus,
                               String reason, long filled, long remaining, List<Map<String, Object>> trades) {
        return json(map("event", "ORDER_RESULT", "orderId", orderId, "stockId", stockId, "accepted", accepted,
                "status", status, "engineStatus", engineStatus, "rejectionReason", reason,
                "filledQuantity", filled, "remainingQuantity", remaining, "trades", trades));
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return map;
    }

    private String json(Object value) {
        return mapper.writeValueAsString(value);
    }

    private enum Status { OPEN, FILLED, CANCELED }

    private static final class EngineOrder {
        final long orderId;
        final long userId;
        final boolean buy;
        final long price;
        long remaining;
        Status status = Status.OPEN;

        EngineOrder(long orderId, long userId, boolean buy, long price, long quantity) {
            this.orderId = orderId;
            this.userId = userId;
            this.buy = buy;
            this.price = price;
            this.remaining = quantity;
        }
    }

    private static final class State {
        final Map<Long, EngineOrder> orders = new HashMap<>();
        final List<EngineOrder> bids = new ArrayList<>();
        final List<EngineOrder> asks = new ArrayList<>();
        long tradeSeq;
        Long lastPrice;
    }

    private final class Connection implements EngineTransport {

        private final ExecutorService delivery = Executors.newSingleThreadExecutor();
        private volatile Listener listener;
        private volatile boolean open;

        @Override
        public CompletableFuture<Void> connect(URI uri, Duration timeout, Listener listener) {
            if (!available) {
                return CompletableFuture.failedFuture(new ConnectException("refused"));
            }
            this.listener = listener;
            this.open = true;
            connections.add(this);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<Void> send(String text) {
            if (!open) {
                return CompletableFuture.failedFuture(new IllegalStateException("closed"));
            }
            received.add(text);
            if (dropRequests.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                delivery.execute(this::closeFromServer);
                return CompletableFuture.completedFuture(null);
            }
            String reply = handle(text);
            if (loseResponses.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                delivery.execute(this::closeFromServer);
                return CompletableFuture.completedFuture(null);
            }
            String toSend = internalErrors.getAndUpdate(n -> Math.max(0, n - 1)) > 0
                    ? json(map("event", "ERROR", "code", "INTERNAL_ERROR", "message", "boom"))
                    : reply;
            delivery.execute(() -> {
                if (open) {
                    if (text.contains("SUBSCRIBE_ORDER_BOOK")) {
                        listener.onMessage(json(map("event", "ORDER_BOOK_SUBSCRIBED",
                                "stockId", mapper.readTree(text).get("stockId").longValue())));
                    }
                    listener.onMessage(toSend);
                }
            });
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void close() {
            open = false;
            connections.remove(this);
            delivery.shutdown();
        }

        void closeFromServer() {
            if (open) {
                open = false;
                connections.remove(this);
                listener.onClosed(new IllegalStateException("server closed"));
            }
        }
    }
}
