package com.example.vstock.domain.event.controller;

import com.example.vstock.domain.event.dto.EventResponse;
import com.example.vstock.domain.event.dto.FindEventListResponse;
import com.example.vstock.domain.event.service.EventQueryService;
import com.example.vstock.domain.stock.entity.Sector;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 시장 사건(뉴스). 인증 없이 볼 수 있고, 공개된 사건만 나온다. */
@RestController
@RequiredArgsConstructor
public class EventController {

    private final EventQueryService eventQueryService;

    /** 공개 시각 기준 타임라인. from·to는 ISO-8601 날짜·시각(예: 2027-01-01T00:00:00, 한국 시간). */
    @GetMapping("/events")
    public FindEventListResponse findEvents(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(required = false) Sector sector,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return eventQueryService.findEvents(from, to, sector, page, size);
    }

    @GetMapping("/events/{eventId}")
    public EventResponse findEvent(@PathVariable Long eventId) {
        return eventQueryService.findEvent(eventId);
    }
}
