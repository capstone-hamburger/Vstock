package com.example.vstock.global.log;

import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 주문·체결을 한 줄씩 남기는 실시간 거래 로그. 로거 이름은 {@code vstock.trade}이고
 * {@code logging.level.vstock.trade}로 켜고 끈다(INFO 켜짐 / WARN 꺼짐).
 *
 * <pre>
 * 매수 |  9,920원 x   3주 | 봇   CONSERVATIVE_BUYER  #150    | 의향가 11,438 → 범위로 조정
 * 매도 |  9,860원 x   1주 | 봇   MOMENTUM_SELLER     #151    | 의향가  9,860
 * 매수 | 10,050원 x  10주 | 회원 USER#3              #102
 * 체결 |  9,920원 x   1주 | CONSERVATIVE_BUYER  #150    ← MOMENTUM_SELLER     #151    | #1
 * 체결 | 10,120원 x 123주 | MOMENTUM_BUYER      #100234 ← MOMENTUM_SELLER     #94     | #1043 | 자기체결
 * </pre>
 *
 * <p>좁은 창에서도 한눈에 보이도록 모든 줄이 종류(매수/매도/체결) → 가격 × 수량 순으로 시작하고, 이 두 열은
 * 줄 종류와 상관없이 위치가 같다. 터미널에서 한글은 두 칸을 차지하므로 길이가 바뀌는 값(이름·가격·번호)은
 * 영문·숫자만 쓰고, 한글은 너비가 같은 고정 라벨에만 쓴다.
 */
public final class TradeLog {

    public static final String LOGGER_NAME = "vstock.trade";

    private static final Logger log = LoggerFactory.getLogger(LOGGER_NAME);

    // 종류 라벨은 모두 터미널 기준 4칸, 주문자 라벨은 5칸 (한글 1자 = 2칸)
    private static final String BUY_LABEL = "매수";
    private static final String SELL_LABEL = "매도";
    private static final String FILL_LABEL = "체결";
    private static final String BOT_LABEL = "봇   ";
    private static final String USER_LABEL = "회원 ";

    private static final int NAME_WIDTH = 19;     // 가장 긴 봇 이름 CONSERVATIVE_SELLER
    private static final int PRICE_WIDTH = 6;     // 13,000
    private static final int QUANTITY_WIDTH = 3;
    private static final int ORDER_ID_WIDTH = 7;  // #123456

    private TradeLog() {
    }

    public static void botOrder(String botName, boolean buy, long price, int quantity, long orderId,
                                long intendedPrice, boolean adjusted) {
        if (log.isInfoEnabled()) {
            log.info(formatBotOrder(botName, buy, price, quantity, orderId, intendedPrice, adjusted));
        }
    }

    public static void userOrder(long userId, boolean buy, long price, int quantity, long orderId) {
        if (log.isInfoEnabled()) {
            log.info(formatUserOrder(userId, buy, price, quantity, orderId));
        }
    }

    public static void fill(long sequence, long price, long quantity, String buyerName, long buyOrderId,
                            String sellerName, long sellOrderId, boolean selfTrade) {
        if (log.isInfoEnabled()) {
            log.info(formatFill(sequence, price, quantity, buyerName, buyOrderId, sellerName, sellOrderId, selfTrade));
        }
    }

    /** 거래 로그·체결 이벤트에서 쓰는 회원 표시 이름. 영문·숫자만 쓴다. */
    public static String userName(long userId) {
        return "USER#" + userId;
    }

    static String formatBotOrder(String botName, boolean buy, long price, int quantity, long orderId,
                                 long intendedPrice, boolean adjusted) {
        return String.join(" | ", kind(buy), amount(price, quantity), BOT_LABEL + trader(botName, orderId),
                "의향가 " + won(intendedPrice) + (adjusted ? " → 범위로 조정" : ""));
    }

    static String formatUserOrder(long userId, boolean buy, long price, int quantity, long orderId) {
        return String.join(" | ", kind(buy), amount(price, quantity),
                USER_LABEL + trader(userName(userId), orderId).stripTrailing());
    }

    static String formatFill(long sequence, long price, long quantity, String buyerName, long buyOrderId,
                             String sellerName, long sellOrderId, boolean selfTrade) {
        String line = String.join(" | ", FILL_LABEL, amount(price, quantity),
                trader(buyerName, buyOrderId) + " ← " + trader(sellerName, sellOrderId), "#" + sequence);
        return selfTrade ? line + " | 자기체결" : line;
    }

    private static String kind(boolean buy) {
        return buy ? BUY_LABEL : SELL_LABEL;
    }

    // 이름과 주문번호를 고정 너비로 붙인다
    private static String trader(String name, long orderId) {
        return String.format(Locale.ROOT, "%-" + NAME_WIDTH + "s", name) + " "
                + String.format(Locale.ROOT, "%-" + ORDER_ID_WIDTH + "s", "#" + orderId);
    }

    private static String amount(long price, long quantity) {
        return String.format(Locale.ROOT, "%" + PRICE_WIDTH + "s원 x %" + QUANTITY_WIDTH + "d주", won(price), quantity);
    }

    private static String won(long value) {
        return String.format(Locale.ROOT, "%," + PRICE_WIDTH + "d", value);
    }
}
