package com.example.vstock.infra.llm;

import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleRequest;
import com.example.vstock.domain.event.llm.dto.DailyReactionRequest;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 사건(뉴스)을 만드는 프롬프트와 응답 형식. 응답 값은 {@code EventLlmResponseValidator}가 다시 검증한다.
 * 가상 시장이라 실존 기업·인물·국가 이름을 쓰지 않게 한다.
 */
final class EventPrompt {

    private EventPrompt() {
    }

    static String annual(AnnualEventScheduleRequest request) {
        return """
                너는 가상 주식시장 시뮬레이션의 1년치 사건(뉴스) 일정을 만든다.
                사건은 주가를 직접 바꾸지 않는다. 투자자 봇들이 뉴스에 반응해 주문을 내고, 그 체결로 가격이 움직인다.

                [규칙]
                - 기간: %s 이후 ~ %s 이전. 각 사건은 그날 장 시작 시각(%s)에 공개된다.
                - 사건 수: 12~24개. 기간 전체에 고르게 퍼뜨린다.
                - dependencyType
                  - INDEPENDENT: 시장 흐름과 무관하게 일어나는 사건(자연재해, 정부 정책, 전쟁·분쟁, 감염병, 기술 변화 등)
                  - DEPENDENT: 시장·기업 상황에서 나오는 사건(금리 변경, 실적 발표 등)
                  - INDEPENDENT가 전체의 절반 이상이어야 한다. 이 조건을 어기면 응답 전체를 버린다.
                - category: %s 중 하나
                - affectedSector: %s 중 하나. 시장 전체에 영향을 주는 사건이면 빈 문자열("")
                - intensity: 1(작음)~5(매우 큼) 정수. 3 이하가 대부분이고 5는 드물게.
                - durationDays: 사건 영향이 이어지는 날 수, 1~30 정수
                - scheduledAt: ISO-8601 날짜·시각(예: 2027-07-14T09:00:00)
                - title: 뉴스 제목, 40자 이내
                - body: 뉴스 본문, 2~4문장. 사실을 전하는 기사체로 쓰고 투자 권유는 하지 않는다.
                - 가상 세계다. 실존 기업·인물·국가·지명은 쓰지 않는다.
                """.formatted(request.from(), request.to(), request.marketOpenTime(),
                String.join(", ", request.categories()), String.join(", ", request.sectors()));
    }

    static Map<String, Object> annualSchema() {
        List<String> fields = List.of("dependencyType", "category", "title", "body", "affectedSector", "intensity",
                "durationDays", "scheduledAt");
        Map<String, Object> event = Map.of(
                "type", "OBJECT",
                "properties", Map.of(
                        "dependencyType", Map.of("type", "STRING", "enum", List.of("DEPENDENT", "INDEPENDENT")),
                        "category", Map.of("type", "STRING"),
                        "title", Map.of("type", "STRING"),
                        "body", Map.of("type", "STRING"),
                        "affectedSector", Map.of("type", "STRING"),
                        "intensity", Map.of("type", "INTEGER"),
                        "durationDays", Map.of("type", "INTEGER"),
                        "scheduledAt", Map.of("type", "STRING")),
                "required", fields,
                "propertyOrdering", fields);
        return Map.of(
                "type", "OBJECT",
                "properties", Map.of("events", Map.of("type", "ARRAY", "items", event)),
                "required", List.of("events"));
    }

    static String daily(DailyReactionRequest request) {
        String events = request.events().stream()
                .map(e -> "- eventId %d: [%s/%s] %s (섹터 %s, 강도 %d, %d일 중 %d일째)".formatted(e.eventId(),
                        e.dependencyType(), e.category(), e.title(),
                        e.affectedSector() == null ? "시장 전체" : e.affectedSector(), e.intensity(), e.durationDays(),
                        e.elapsedDays() + 1))
                .collect(Collectors.joining("\n"));
        String personas = request.personas().stream()
                .map(name -> "- %s: %s".formatted(name, BotParameterPrompt.traits(Persona.valueOf(name))))
                .collect(Collectors.joining("\n"));
        String previous = request.previousReactions().isEmpty() ? "- 없음"
                : request.previousReactions().stream()
                .map(r -> "- eventId %d / %s: sensitivity %s, delayMinutes %d (%s)".formatted(r.eventId(), r.persona(),
                        r.sensitivity().toPlainString(), r.delayMinutes(), r.appliedDate()))
                .collect(Collectors.joining("\n"));
        return """
                너는 가상 주식시장에서 투자자 봇들이 오늘(%s) 진행 중인 사건에 얼마나, 얼마나 빨리 반응할지 정한다.

                [진행 중인 사건]
                %s

                [봇 페르소나]
                %s

                [직전 반응값]
                %s

                [규칙]
                - 사건마다 모든 페르소나의 값을 하나씩 낸다. eventId와 persona는 위 목록의 값만 쓴다.
                - sensitivity: 0.0(무반응)~2.0(강하게 반응). 1.0이 보통이다. 사건 강도, 페르소나 성향, 사건이 지난 날 수(오래될수록 약해짐)를 반영한다.
                - delayMinutes: 사건 공개 후 반응하기까지 걸리는 분, 0~240 정수. 성향이 급할수록 짧다.
                - 직전 값이 있으면 하루에 sensitivity는 0.3, delayMinutes는 60분 넘게 바꾸지 않는다.
                """.formatted(request.date(), events, personas, previous);
    }

    static Map<String, Object> dailySchema() {
        List<String> fields = List.of("eventId", "persona", "sensitivity", "delayMinutes");
        Map<String, Object> reaction = Map.of(
                "type", "OBJECT",
                "properties", Map.of(
                        "eventId", Map.of("type", "INTEGER"),
                        "persona", Map.of("type", "STRING"),
                        "sensitivity", Map.of("type", "NUMBER"),
                        "delayMinutes", Map.of("type", "INTEGER")),
                "required", fields,
                "propertyOrdering", fields);
        return Map.of(
                "type", "OBJECT",
                "properties", Map.of("reactions", Map.of("type", "ARRAY", "items", reaction)),
                "required", List.of("reactions"));
    }
}
