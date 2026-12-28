package com.example.vstock.domain.event.entity;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 사건 공개 상태. SCHEDULED → PUBLISHED → EXPIRED 순서로만 바뀐다.
 * SCHEDULED는 아직 일어나지 않은 미래 사건이라 어떤 API로도 노출하지 않는다.
 */
@Getter
@RequiredArgsConstructor
public enum EventStatus {
    SCHEDULED("예정"),
    PUBLISHED("공개"),
    EXPIRED("종료");

    private final String description;

    /** 사용자에게 보여도 되는 상태인지. */
    public boolean isVisible() {
        return this != SCHEDULED;
    }
}
