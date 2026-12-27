package com.example.vstock.global.config;

import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.bot.entity.BotHolding;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.repository.BotHoldingRepository;
import com.example.vstock.domain.bot.repository.BotRepository;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.repository.StockRepository;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * local 프로필 전용 시드 데이터. 테이블이 비어 있을 때만 삽입한다.
 */
@Slf4j
@Component
@Profile("local")
@RequiredArgsConstructor
public class LocalDataInitializer implements ApplicationRunner {

    // 임시값
    private static final String SEED_STOCK_NAME = "브이스톡";
    private static final String SEED_STOCK_SYMBOL = "VSTK";
    private static final String SEED_STOCK_DESCRIPTION = "브이스톡은 모의투자 플랫폼 Vstock의 교육용 가상 IT 기업입니다. "
            + "투자자들의 주문만으로 가격이 정해지는 시장을 운영하며, 실제 기업이나 실제 주가와는 관계가 없습니다.";
    private static final Sector SEED_STOCK_SECTOR = Sector.IT;
    // 초기 현재가이자 첫날 기준가
    private static final long INITIAL_STOCK_PRICE = 10_000L;

    private final StockRepository stockRepository;
    private final BotRepository botRepository;
    private final BotHoldingRepository botHoldingRepository;
    private final BotProperties botProperties;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        seedStock();
        seedBots();
        seedBotHoldings();
    }

    private void seedStock() {
        if (stockRepository.count() > 0) {
            log.info("시드 데이터: 종목이 이미 있어 건너뜁니다.");
            fillSeedStockProfile();
            return;
        }
        Stock stock = new Stock(SEED_STOCK_NAME, SEED_STOCK_SECTOR, INITIAL_STOCK_PRICE, INITIAL_STOCK_PRICE);
        stock.updateProfile(SEED_STOCK_SYMBOL, SEED_STOCK_DESCRIPTION);
        stockRepository.save(stock);
        log.info("시드 데이터: 종목 1개를 삽입했습니다.");
    }

    /** 종목 코드·소개 컬럼이 생기기 전에 만든 시드 종목(DB를 유지하는 환경)에 값을 채운다. 이미 정한 값은 두지 않는다. */
    private void fillSeedStockProfile() {
        List<Stock> stocks = stockRepository.findAll();
        if (stocks.stream().anyMatch(stock -> SEED_STOCK_SYMBOL.equals(stock.getSymbol()))) {
            return;
        }
        stocks.stream()
                .filter(stock -> SEED_STOCK_NAME.equals(stock.getName()) && stock.getSymbol() == null)
                .findFirst()
                .ifPresent(stock -> {
                    String description = stock.getDescription() == null ? SEED_STOCK_DESCRIPTION : stock.getDescription();
                    stock.updateProfile(SEED_STOCK_SYMBOL, description);
                    log.info("시드 데이터: 기존 시드 종목에 종목 코드와 소개를 채웠습니다.");
                });
    }

    private void seedBots() {
        if (botRepository.count() > 0) {
            log.info("시드 데이터: 봇이 이미 있어 건너뜁니다.");
            return;
        }
        List<Bot> bots = new ArrayList<>();
        for (Persona persona : Persona.values()) {
            for (BotSide side : BotSide.values()) {
                bots.add(new Bot(persona.name() + "_" + side.name(), persona, side));
            }
        }
        botRepository.saveAll(bots);
        log.info("시드 데이터: 봇 {}개를 삽입했습니다.", bots.size());
    }

    /** 종목마다 봇 보유 주식을 설정 비율(공격형 30 / 안정형 40 / 추세추종형 30)로 나눠 넣는다. */
    private void seedBotHoldings() {
        if (botHoldingRepository.count() > 0) {
            log.info("시드 데이터: 봇 보유 주식이 이미 있어 건너뜁니다.");
            return;
        }
        BotProperties.Holding holding = botProperties.holding();
        List<BotHolding> holdings = new ArrayList<>();
        for (Stock stock : stockRepository.findAll()) {
            for (Persona persona : Persona.values()) {
                holdings.add(new BotHolding(persona, stock, Math.toIntExact(holding.quantityOf(persona))));
            }
        }
        botHoldingRepository.saveAll(holdings);
        log.info("시드 데이터: 봇 보유 주식 {}행(종목당 {}주)을 삽입했습니다.", holdings.size(), holding.totalQuantity());
    }
}
