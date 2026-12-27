package com.example.vstock.domain.stock.dto;

import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;

/**
 * 기업 소개. 모든 종목은 교육용 가상 기업이다.
 *
 * @param sectorName  섹터의 한글 이름
 * @param description 소개 문구. 아직 정하지 않았으면 null
 */
public record StockProfileResponse(Long stockId, String name, String symbol, Sector sector, String sectorName,
                                   String description) {

    public static StockProfileResponse from(Stock stock) {
        return new StockProfileResponse(stock.getStockId(), stock.getName(), stock.getSymbol(), stock.getSector(),
                stock.getSector().getDescription(), stock.getDescription());
    }
}
