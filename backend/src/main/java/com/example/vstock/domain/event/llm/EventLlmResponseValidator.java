package com.example.vstock.domain.event.llm;

import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.event.entity.DependencyType;
import com.example.vstock.domain.event.entity.Event;
import com.example.vstock.domain.event.entity.EventCategory;
import com.example.vstock.domain.event.entity.EventReactionParam;
import com.example.vstock.domain.event.llm.ReactionDraft.PreviousValue;
import com.example.vstock.domain.event.llm.ReactionDraft.ReactionKey;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleResponse;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleResponse.EventItem;
import com.example.vstock.domain.event.llm.dto.DailyReactionResponse;
import com.example.vstock.domain.event.llm.dto.DailyReactionResponse.ReactionItem;
import com.example.vstock.domain.llm.entity.LlmValidationResult;
import com.example.vstock.domain.stock.entity.Sector;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * LLM 응답을 그대로 믿지 않고 순서대로 검증한다.
 *
 * <ol>
 *   <li>형식: 필수 값 누락, enum에 없는 값, 모르는 사건 → FAIL_FORMAT (응답 전체를 버린다)</li>
 *   <li>범위: 벗어난 값은 경계값으로 보정한다 → FAIL_RANGE (보정해서 쓴다)</li>
 *   <li>변경 폭: 직전 적용값 대비 민감도 0.3, 지연 60분까지만 바꾼다 → FAIL_DELTA (보정해서 쓴다)</li>
 *   <li>비종속 비율: 연간 일정의 INDEPENDENT가 50% 미만이면 FAIL_FORMAT</li>
 * </ol>
 * 보정이 여러 번 일어나면 나중 단계의 결과를 남긴다. 예외를 던지지 않는다.
 */
@Component
public class EventLlmResponseValidator {

    public static final double MIN_INDEPENDENT_RATIO = 0.5;
    public static final BigDecimal MAX_SENSITIVITY_CHANGE = new BigDecimal("0.300");
    public static final int MAX_DELAY_CHANGE_MINUTES = 60;
    private static final int TITLE_MAX_LENGTH = 200;

    /**
     * @param now 생성 시각. 일정은 now 이후, 1년 이내로 보정한다
     */
    public EventLlmValidation<EventDraft> validateAnnualSchedule(AnnualEventScheduleResponse response,
                                                                 LocalDateTime now) {
        if (response == null || response.events() == null || response.events().isEmpty()) {
            return EventLlmValidation.formatFailure("사건이 없습니다.");
        }
        List<EventDraft> drafts = new ArrayList<>();
        boolean clamped = false;
        LocalDateTime latest = now.plusYears(1);
        for (int i = 0; i < response.events().size(); i++) {
            EventItem item = response.events().get(i);
            String problem = findFormatProblem(item);
            if (problem != null) {
                return EventLlmValidation.formatFailure("사건 " + i + ": " + problem);
            }
            LocalDateTime scheduledAt = LocalDateTime.parse(item.scheduledAt());
            String title = item.title().strip();
            int intensity = Math.clamp(item.intensity(), Event.MIN_INTENSITY, Event.MAX_INTENSITY);
            int durationDays = Math.clamp(item.durationDays(), Event.MIN_DURATION_DAYS, Event.MAX_DURATION_DAYS);
            LocalDateTime clampedAt = scheduledAt.isBefore(now) ? now : scheduledAt.isAfter(latest) ? latest : scheduledAt;
            String clampedTitle = title.length() > TITLE_MAX_LENGTH ? title.substring(0, TITLE_MAX_LENGTH) : title;
            clamped |= intensity != item.intensity() || durationDays != item.durationDays()
                    || !clampedAt.equals(scheduledAt) || !clampedTitle.equals(title);
            drafts.add(new EventDraft(DependencyType.valueOf(item.dependencyType()),
                    EventCategory.valueOf(item.category()), clampedTitle, item.body().strip(),
                    sectorOf(item.affectedSector()), intensity, durationDays, clampedAt));
        }
        long independent = drafts.stream().filter(d -> d.dependencyType() == DependencyType.INDEPENDENT).count();
        if (independent < drafts.size() * MIN_INDEPENDENT_RATIO) {
            return EventLlmValidation.formatFailure(
                    "비종속 사건 비율이 50%% 미만입니다 (%d/%d).".formatted(independent, drafts.size()));
        }
        return new EventLlmValidation<>(clamped ? LlmValidationResult.FAIL_RANGE : LlmValidationResult.PASS, drafts,
                clamped ? "범위를 벗어난 값을 보정했습니다." : "");
    }

    /**
     * @param activeEventIds 오늘 진행 중인 사건. 다른 사건의 반응값은 형식 오류다
     * @param previous       사건 × 페르소나의 직전 적용값. 없으면 변경 폭을 제한하지 않는다
     */
    public EventLlmValidation<ReactionDraft> validateDailyReactions(DailyReactionResponse response,
                                                                   Set<Long> activeEventIds,
                                                                   Map<ReactionKey, PreviousValue> previous) {
        if (response == null || response.reactions() == null || response.reactions().isEmpty()) {
            return EventLlmValidation.formatFailure("반응값이 없습니다.");
        }
        List<ReactionDraft> drafts = new ArrayList<>();
        Set<ReactionKey> seen = new HashSet<>();
        boolean rangeClamped = false;
        boolean deltaLimited = false;
        for (int i = 0; i < response.reactions().size(); i++) {
            ReactionItem item = response.reactions().get(i);
            String problem = findFormatProblem(item, activeEventIds);
            if (problem != null) {
                return EventLlmValidation.formatFailure("반응값 " + i + ": " + problem);
            }
            ReactionKey key = new ReactionKey(item.eventId(), Persona.valueOf(item.persona()));
            if (!seen.add(key)) {
                return EventLlmValidation.formatFailure("반응값 " + i + ": 같은 사건·페르소나가 두 번 있습니다.");
            }

            BigDecimal sensitivity = clamp(item.sensitivity().setScale(3, RoundingMode.HALF_UP),
                    EventReactionParam.MIN_SENSITIVITY, EventReactionParam.MAX_SENSITIVITY);
            int delay = Math.clamp(item.delayMinutes(), EventReactionParam.MIN_DELAY_MINUTES,
                    EventReactionParam.MAX_DELAY_MINUTES);
            rangeClamped |= sensitivity.compareTo(item.sensitivity()) != 0 || delay != item.delayMinutes();

            PreviousValue before = previous.get(key);
            if (before != null) {
                BigDecimal limitedSensitivity = clamp(sensitivity, before.sensitivity().subtract(MAX_SENSITIVITY_CHANGE),
                        before.sensitivity().add(MAX_SENSITIVITY_CHANGE));
                int limitedDelay = Math.clamp(delay, before.delayMinutes() - MAX_DELAY_CHANGE_MINUTES,
                        before.delayMinutes() + MAX_DELAY_CHANGE_MINUTES);
                deltaLimited |= limitedSensitivity.compareTo(sensitivity) != 0 || limitedDelay != delay;
                sensitivity = limitedSensitivity;
                delay = limitedDelay;
            }
            drafts.add(new ReactionDraft(key.eventId(), key.persona(), sensitivity, delay));
        }
        LlmValidationResult result = deltaLimited ? LlmValidationResult.FAIL_DELTA
                : rangeClamped ? LlmValidationResult.FAIL_RANGE : LlmValidationResult.PASS;
        return new EventLlmValidation<>(result, drafts, switch (result) {
            case FAIL_DELTA -> "직전 값 대비 변경 폭을 제한했습니다.";
            case FAIL_RANGE -> "범위를 벗어난 값을 보정했습니다.";
            default -> "";
        });
    }

    private static String findFormatProblem(EventItem item) {
        if (item == null) {
            return "비어 있습니다.";
        }
        if (isBlank(item.title()) || isBlank(item.body())) {
            return "제목이나 본문이 없습니다.";
        }
        if (item.intensity() == null || item.durationDays() == null) {
            return "강도나 지속 기간이 없습니다.";
        }
        if (!isEnum(DependencyType.class, item.dependencyType())) {
            return "사건 종류가 올바르지 않습니다: " + item.dependencyType();
        }
        if (!isEnum(EventCategory.class, item.category())) {
            return "분류가 올바르지 않습니다: " + item.category();
        }
        if (!isBlank(item.affectedSector()) && !isEnum(Sector.class, item.affectedSector())) {
            return "섹터가 올바르지 않습니다: " + item.affectedSector();
        }
        if (isBlank(item.scheduledAt())) {
            return "예정 시각이 없습니다.";
        }
        try {
            LocalDateTime.parse(item.scheduledAt());
        } catch (DateTimeParseException e) {
            return "예정 시각 형식이 올바르지 않습니다: " + item.scheduledAt();
        }
        return null;
    }

    private static String findFormatProblem(ReactionItem item, Set<Long> activeEventIds) {
        if (item == null) {
            return "비어 있습니다.";
        }
        if (item.eventId() == null || !activeEventIds.contains(item.eventId())) {
            return "진행 중인 사건이 아닙니다: " + (item == null ? null : item.eventId());
        }
        if (!isEnum(Persona.class, item.persona())) {
            return "페르소나가 올바르지 않습니다: " + item.persona();
        }
        if (item.sensitivity() == null || item.delayMinutes() == null) {
            return "민감도나 지연 시간이 없습니다.";
        }
        return null;
    }

    private static Sector sectorOf(String value) {
        return isBlank(value) ? null : Sector.valueOf(value);
    }

    private static BigDecimal clamp(BigDecimal value, BigDecimal min, BigDecimal max) {
        return value.max(min).min(max);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static <E extends Enum<E>> boolean isEnum(Class<E> type, String value) {
        if (value == null) {
            return false;
        }
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equals(value)) {
                return true;
            }
        }
        return false;
    }
}
