package com.example.vstock.global.log;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TradeLogTest {

    @Test
    void 봇_주문_줄() {
        assertThat(TradeLog.formatBotOrder("CONSERVATIVE_BUYER", true, 9_920, 3, 150, 11_438, true))
                .isEqualTo("매수 |  9,920원 x   3주 | 봇   CONSERVATIVE_BUYER  #150    | 의향가 11,438 → 범위로 조정");
        assertThat(TradeLog.formatBotOrder("MOMENTUM_SELLER", false, 9_860, 1, 151, 9_860, false))
                .isEqualTo("매도 |  9,860원 x   1주 | 봇   MOMENTUM_SELLER     #151    | 의향가  9,860");
    }

    @Test
    void 회원_주문_줄() {
        assertThat(TradeLog.formatUserOrder(3, true, 10_050, 10, 102))
                .isEqualTo("매수 | 10,050원 x  10주 | 회원 USER#3              #102");
    }

    @Test
    void 체결_줄() {
        assertThat(TradeLog.formatFill(1, 9_920, 1, "CONSERVATIVE_BUYER", 150, "MOMENTUM_SELLER", 151, false))
                .isEqualTo("체결 |  9,920원 x   1주 | CONSERVATIVE_BUYER  #150    ← MOMENTUM_SELLER     #151    | #1");
        assertThat(TradeLog.formatFill(1_043, 10_120, 123, "MOMENTUM_BUYER", 100_234, "MOMENTUM_SELLER", 94, true))
                .isEqualTo("체결 | 10,120원 x 123주 | MOMENTUM_BUYER      #100234 ← MOMENTUM_SELLER     #94     | #1043 | 자기체결");
    }

    @Test
    void 종류와_가격_수량_열은_줄_종류와_상관없이_표시_위치가_같다() {
        List<String> lines = List.of(
                TradeLog.formatBotOrder("CONSERVATIVE_SELLER", false, 13_000, 999, 1, 13_000, false),
                TradeLog.formatBotOrder("AGGRESSIVE_BUYER", true, 7_000, 1, 1_234_567, 6_543, true),
                TradeLog.formatUserOrder(12_345, false, 100, 50, 9),
                TradeLog.formatFill(7, 9_990, 2, "USER#1", 3, "AGGRESSIVE_SELLER", 4, false));

        for (String line : lines) {
            List<Integer> separators = separatorColumns(line);
            // 종류 라벨 4칸 뒤 " | ", 가격·수량 열 16칸("13,000원 x 999주") 뒤 " | "
            assertThat(separators.get(0)).as(line).isEqualTo(4);
            assertThat(separators.get(1)).as(line).isEqualTo(4 + 3 + displayWidth("13,000원 x 999주"));
            assertThat(displayWidth("13,000원 x 999주")).isEqualTo(16);
        }
    }

    @Test
    void 주문자_열은_이름과_번호_길이가_달라도_표시_위치가_같다() {
        String longest = TradeLog.formatBotOrder("CONSERVATIVE_SELLER", false, 9_000, 1, 1_234_56, 9_000, false);
        String shortest = TradeLog.formatBotOrder("A", true, 9_000, 1, 1, 9_000, false);
        assertThat(separatorColumns(longest).get(2)).isEqualTo(separatorColumns(shortest).get(2));

        String fill1 = TradeLog.formatFill(1, 9_000, 1, "CONSERVATIVE_SELLER", 123_456, "A", 1, false);
        String fill2 = TradeLog.formatFill(99_999, 9_000, 1, "USER#1", 1, "CONSERVATIVE_BUYER", 654_321, true);
        assertThat(displayWidth(fill1.substring(0, fill1.indexOf('←'))))
                .isEqualTo(displayWidth(fill2.substring(0, fill2.indexOf('←'))));
        assertThat(separatorColumns(fill1).get(2)).isEqualTo(separatorColumns(fill2).get(2));
    }

    // " | " 구분자가 시작하는 표시 칸 위치 (한글은 2칸)
    private static List<Integer> separatorColumns(String line) {
        List<Integer> columns = new ArrayList<>();
        int from = 0;
        int index;
        while ((index = line.indexOf(" | ", from)) >= 0) {
            columns.add(displayWidth(line.substring(0, index)));
            from = index + 3;
        }
        return columns;
    }

    private static int displayWidth(String text) {
        int width = 0;
        for (char c : text.toCharArray()) {
            width += (c >= '가' && c <= '힣') ? 2 : 1;
        }
        return width;
    }
}
