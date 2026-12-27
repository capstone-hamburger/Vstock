package com.example.vstock.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.bot.repository.BotHoldingRepository;
import com.example.vstock.domain.bot.repository.BotRepository;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.repository.StockRepository;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LocalDataInitializerTest {

    private final StockRepository stockRepository = mock(StockRepository.class);
    private final BotRepository botRepository = mock(BotRepository.class);
    private final BotHoldingRepository botHoldingRepository = mock(BotHoldingRepository.class);
    private final LocalDataInitializer initializer = new LocalDataInitializer(stockRepository, botRepository,
            botHoldingRepository, mock(BotProperties.class));

    @BeforeEach
    void setUp() {
        when(stockRepository.count()).thenReturn(1L);
        when(botRepository.count()).thenReturn(1L);
        when(botHoldingRepository.count()).thenReturn(1L);
    }

    @Test
    void 코드가_없는_기존_시드_종목에_코드와_소개를_채운다() {
        Stock seed = new Stock("브이스톡", Sector.IT, 10_000L);
        when(stockRepository.findAll()).thenReturn(List.of(seed));

        initializer.run(null);

        assertThat(seed.getSymbol()).isEqualTo("VSTK");
        assertThat(seed.getDescription()).contains("가상");
    }

    @Test
    void 이미_정한_코드와_다른_종목은_건드리지_않는다() {
        Stock seed = new Stock("브이스톡", Sector.IT, 10_000L);
        seed.updateProfile("CUSTOM", "직접 쓴 소개");
        Stock other = new Stock("다른종목", Sector.IT, 10_000L);
        when(stockRepository.findAll()).thenReturn(List.of(seed, other));

        initializer.run(null);

        assertThat(seed.getSymbol()).isEqualTo("CUSTOM");
        assertThat(seed.getDescription()).isEqualTo("직접 쓴 소개");
        assertThat(other.getSymbol()).isNull();
    }
}
