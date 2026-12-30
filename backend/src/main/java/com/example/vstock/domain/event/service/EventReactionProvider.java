package com.example.vstock.domain.event.service;

import com.example.vstock.domain.bot.entity.Persona;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 봇이 사건 반응값을 읽어 가는 연결 지점. 봇 러너가 이 값을 어떻게 쓸지는 다음 작업에서 정한다.
 */
public interface EventReactionProvider {

    /**
     * at에 진행 중인(이미 공개된) 사건과, 그 사건에 대한 persona의 반응값(at의 날짜 이전 가장 최근 값).
     * 반응값이 아직 없으면(장중에 공개된 사건 등) 기본값(민감도 1.0, 지연 0분)을 준다.
     */
    List<ActiveEventReaction> findActiveReactions(Persona persona, LocalDateTime at);
}
