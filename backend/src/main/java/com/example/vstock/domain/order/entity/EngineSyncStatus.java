package com.example.vstock.domain.order.entity;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 주문의 엔진 동기화 단계. 엔진과 DB는 한 트랜잭션으로 묶을 수 없어서, 엔진에 요청을 보낸 뒤 결과를
 * DB에 반영하기 전까지의 상태를 남겨 재시작·재연결 때 다시 맞춘다.
 */
@Getter
@RequiredArgsConstructor
public enum EngineSyncStatus {
    QUEUED("엔진에 전송하기 전"),
    SUBMITTING("엔진 접수 결과 대기"),
    REPLAYING("재적재 결과 대기"),
    SYNCED("엔진 결과 반영 완료"),
    CANCELING("엔진 취소 결과 대기"),
    RECONCILE_REQUIRED("엔진 결과 유실, 수동 확인 필요");

    private final String description;
}
