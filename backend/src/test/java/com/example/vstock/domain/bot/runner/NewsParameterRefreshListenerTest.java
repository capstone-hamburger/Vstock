package com.example.vstock.domain.bot.runner;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.event.event.NewsPublishedEvent;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.repository.StockRepository;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NewsParameterRefreshListenerTest {

    private final MarketSession marketSession = mock(MarketSession.class);
    private final StockRepository stockRepository = mock(StockRepository.class);
    private final NewsParameterRefreshListener listener = new NewsParameterRefreshListener(marketSession, stockRepository);

    @BeforeEach
    void setUp() {
        when(stockRepository.findAll()).thenReturn(List.of(new Stock("브이스톡", Sector.IT, 10_000L)));
    }

    @Test
    void 상장_종목_업종이나_시장_전체_뉴스가_공개되면_봇_파라미터를_다시_정한다() {
        listener.onNewsPublished(news(1L, Sector.IT));
        listener.onNewsPublished(news(2L, null));

        verify(marketSession).requestParameterRefresh("뉴스 공개 eventId=1");
        verify(marketSession).requestParameterRefresh("뉴스 공개 eventId=2");
    }

    @Test
    void 상장_종목과_상관없는_업종_뉴스는_무시한다() {
        listener.onNewsPublished(news(3L, Sector.MEDICAL));

        verify(marketSession, never()).requestParameterRefresh(anyString());
    }

    @Test
    void 요청에_실패해도_예외를_밖으로_던지지_않는다() {
        when(stockRepository.findAll()).thenThrow(new IllegalStateException("db down"));

        listener.onNewsPublished(news(4L, Sector.IT));
    }

    private static NewsPublishedEvent news(long id, Sector sector) {
        return new NewsPublishedEvent(id, "뉴스", "정부 정책", sector, sector == null ? null : sector.getDescription());
    }
}
