package com.example.vstock.domain.event.llm;

import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleRequest;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleResponse;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleResponse.EventItem;
import com.example.vstock.domain.event.llm.dto.DailyReactionRequest;
import com.example.vstock.domain.event.llm.dto.DailyReactionResponse;
import com.example.vstock.domain.event.llm.dto.DailyReactionResponse.ReactionItem;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 실제 LLM을 부르지 않고 고정 샘플을 돌려준다. {@code vstock.event.llm-provider=fake}일 때만 등록된다
 * (테스트와 로컬 확인용). 기본 활성 프로파일이 local이라 프로파일 대신 설정값으로 켠다.
 *
 * <p>일정은 요청 시점 이후 첫 장 시작부터 정해진 날 수만큼 떨어진 날에 잡고, 반응값은 페르소나 성향과 사건 강도로 정한다.
 */
@Component
@ConditionalOnProperty(prefix = "vstock.event", name = "llm-provider", havingValue = "fake")
public class FakeEventLlmClient implements EventLlmClient {

    private record Sample(int dayOffset, String dependencyType, String category, String title, String body,
                          String affectedSector, int intensity, int durationDays) {
    }

    // 비종속 5개, 종속 3개
    private static final List<Sample> SAMPLES = List.of(
            new Sample(0, "INDEPENDENT", "POLICY", "정부, 디지털 산업 육성에 5조 원 투입 발표",
                    "정부가 디지털 전환을 앞당기기 위해 IT 기업 연구개발 지원을 크게 늘리기로 했다.", "IT", 3, 7),
            new Sample(21, "DEPENDENT", "RATE_CHANGE", "중앙은행, 기준금리 0.25%p 인상",
                    "물가 상승 압력이 이어지자 중앙은행이 기준금리를 올렸다. 금융권 수익성 개선 기대가 나온다.", "FINANCE", 3, 10),
            new Sample(48, "INDEPENDENT", "PANDEMIC", "신종 호흡기 감염병 확산 우려",
                    "해외에서 시작된 감염병이 국내에서도 확인되면서 의료 수요가 늘고 있다.", "MEDICAL", 4, 14),
            new Sample(95, "INDEPENDENT", "DISASTER", "남부 해안 대형 태풍 상륙",
                    "대형 태풍이 남부 해안에 상륙해 물류와 생산 차질이 이어지고 있다.", null, 4, 5),
            new Sample(140, "DEPENDENT", "EARNINGS", "주요 IT 기업 분기 실적 시장 예상 상회",
                    "주요 IT 기업이 시장 예상을 웃도는 분기 실적을 발표했다.", "IT", 2, 3),
            new Sample(190, "INDEPENDENT", "WAR", "인접 지역 군사 충돌 발생",
                    "인접 지역에서 군사 충돌이 일어나 금융시장 전반에 불안 심리가 퍼지고 있다.", null, 5, 10),
            new Sample(250, "INDEPENDENT", "TECHNOLOGY", "차세대 의료 영상 기술 상용화 승인",
                    "보건 당국이 새 의료 영상 기술의 상용화를 승인했다.", "MEDICAL", 2, 7),
            new Sample(310, "DEPENDENT", "RATE_CHANGE", "중앙은행, 기준금리 동결",
                    "중앙은행이 경기 둔화를 고려해 기준금리를 동결했다.", "FINANCE", 1, 5));

    @Override
    public AnnualEventScheduleResponse generateAnnualSchedule(AnnualEventScheduleRequest request) {
        LocalDate firstDay = request.from().toLocalTime().isAfter(request.marketOpenTime())
                ? request.from().toLocalDate().plusDays(1)
                : request.from().toLocalDate();
        return new AnnualEventScheduleResponse(SAMPLES.stream()
                .map(s -> new EventItem(s.dependencyType(), s.category(), s.title(), s.body(), s.affectedSector(),
                        s.intensity(), s.durationDays(),
                        firstDay.plusDays(s.dayOffset()).atTime(request.marketOpenTime()).toString()))
                .toList());
    }

    @Override
    public DailyReactionResponse generateDailyReactions(DailyReactionRequest request) {
        return new DailyReactionResponse(request.events().stream()
                .flatMap(event -> request.personas().stream().map(persona -> new ReactionItem(event.eventId(), persona,
                        sensitivity(Persona.valueOf(persona), event.intensity()), delay(Persona.valueOf(persona)))))
                .toList());
    }

    // 성향 기준값 × (0.6 + 0.1 × 강도)
    private static BigDecimal sensitivity(Persona persona, int intensity) {
        BigDecimal base = switch (persona) {
            case AGGRESSIVE -> new BigDecimal("1.4");
            case CONSERVATIVE -> new BigDecimal("0.6");
            case MOMENTUM -> new BigDecimal("1.1");
        };
        return base.multiply(new BigDecimal("0.6").add(new BigDecimal("0.1").multiply(BigDecimal.valueOf(intensity))))
                .setScale(3, RoundingMode.HALF_UP);
    }

    private static int delay(Persona persona) {
        return switch (persona) {
            case AGGRESSIVE -> 10;
            case CONSERVATIVE -> 120;
            case MOMENTUM -> 45;
        };
    }
}
