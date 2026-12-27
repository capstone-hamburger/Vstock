package com.example.vstock.domain.stock.dto;

import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;

/**
 * 종목 기본 정보와 현재가.
 *
 * @param symbol       종목 코드. 정하지 않은 종목은 null
 * @param currentPrice 가장 최근 체결가. 서버가 켜진 뒤 체결이 한 번도 없었다면 DB에 저장된 값이다.
 * @param basePrice    기준가. 장중에는 직전 폐장의 종가(전일 종가)이고 가격제한폭(±30%)의 기준이다.
 *                     폐장하면 그날 종가로 바뀌므로, 폐장 뒤에는 현재가와 같아진다.
 */
public record StockResponse(Long stockId, String name, String symbol, Sector sector, long currentPrice,
                            long basePrice) {

    public static StockResponse of(Stock stock, long currentPrice) {
        return new StockResponse(stock.getStockId(), stock.getName(), stock.getSymbol(), stock.getSector(), currentPrice,
                stock.getBasePrice());
    }
}
