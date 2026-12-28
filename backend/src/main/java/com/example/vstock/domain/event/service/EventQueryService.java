package com.example.vstock.domain.event.service;

import com.example.vstock.domain.event.dto.EventResponse;
import com.example.vstock.domain.event.dto.EventSummaryResponse;
import com.example.vstock.domain.event.dto.FindEventListResponse;
import com.example.vstock.domain.event.entity.Event;
import com.example.vstock.domain.event.entity.EventStatus;
import com.example.vstock.domain.event.repository.EventRepository;
import com.example.vstock.domain.stock.entity.Sector;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 사건(뉴스) 조회. 공개된 사건(PUBLISHED·EXPIRED)만 보여 준다.
 * SCHEDULED는 아직 일어나지 않은 미래 사건이라 목록에도 상세에도 절대 나오지 않는다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class EventQueryService {

    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;
    static final Set<EventStatus> VISIBLE_STATUSES = EnumSet.of(EventStatus.PUBLISHED, EventStatus.EXPIRED);

    private final EventRepository eventRepository;

    public FindEventListResponse findEvents(LocalDateTime from, LocalDateTime to, Sector sector, Integer page,
                                            Integer size) {
        int pageNumber = page == null ? 0 : page;
        int pageSize = size == null ? DEFAULT_SIZE : size;
        if (pageNumber < 0 || pageSize < 1 || pageSize > MAX_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "page는 0 이상, size는 1~100이어야 합니다.");
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from은 to보다 늦을 수 없습니다.");
        }
        Page<Event> events = eventRepository.findTimeline(VISIBLE_STATUSES, from, to, sector,
                PageRequest.of(pageNumber, pageSize));
        return new FindEventListResponse(events.getContent().stream().map(EventSummaryResponse::from).toList(),
                pageNumber, pageSize, events.getTotalElements(), events.hasNext());
    }

    public EventResponse findEvent(Long eventId) {
        return eventRepository.findByEventIdAndStatusIn(eventId, VISIBLE_STATUSES)
                .filter(event -> event.getStatus().isVisible())
                .map(EventResponse::from)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "사건을 찾을 수 없습니다."));
    }
}
