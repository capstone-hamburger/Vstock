package com.example.vstock.domain.bot.runner;

import com.example.vstock.domain.event.event.NewsPublishedEvent;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.repository.StockRepository;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 장중에 뉴스가 공개되면 봇 파라미터를 다시 정하게 한다. 시장 전체 뉴스이거나 상장 종목의 업종 뉴스일 때만이다.
 * 재계산은 장 운영 스레드에서 하므로 뉴스 공개(상태 전이)를 기다리게 하지 않는다. 장이 닫혀 있으면 그 스레드에서 건너뛴다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NewsParameterRefreshListener {

    private final MarketSession marketSession;
    private final StockRepository stockRepository;

    @EventListener
    public void onNewsPublished(NewsPublishedEvent event) {
        try {
            if (event.sector() != null && !listedSectors().contains(event.sector())) {
                return;
            }
            marketSession.requestParameterRefresh("뉴스 공개 eventId=" + event.eventId());
        } catch (RuntimeException e) {
            log.error("뉴스 공개 후 봇 파라미터 재계산 요청 실패 eventId={}", event.eventId(), e);
        }
    }

    private Set<Sector> listedSectors() {
        return stockRepository.findAll().stream().map(stock -> stock.getSector()).collect(Collectors.toSet());
    }
}
