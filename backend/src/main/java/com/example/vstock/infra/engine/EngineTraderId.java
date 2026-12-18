package com.example.vstock.infra.engine;

/**
 * 엔진 {@code userId} 변환. 엔진은 {@code userId}를 취소 요청의 소유자 확인에만 쓴다.
 * 회원과 봇은 DB에서 다른 테이블이라 ID가 겹칠 수 있으므로 봇은 큰 오프셋을 더해 구분한다.
 *
 * <ul>
 *   <li>회원: {@code users.user_id}</li>
 *   <li>봇: {@code BOT_OFFSET + bots.bot_id}</li>
 * </ul>
 */
public final class EngineTraderId {

    public static final long BOT_OFFSET = 1_000_000_000_000_000_000L;

    private EngineTraderId() {
    }

    public static long ofUser(long userId) {
        if (userId <= 0 || userId >= BOT_OFFSET) {
            throw new IllegalArgumentException("엔진에 보낼 수 없는 회원 ID입니다. userId=" + userId);
        }
        return userId;
    }

    public static long ofBot(long botId) {
        if (botId <= 0 || botId > Long.MAX_VALUE - BOT_OFFSET) {
            throw new IllegalArgumentException("엔진에 보낼 수 없는 봇 ID입니다. botId=" + botId);
        }
        return BOT_OFFSET + botId;
    }
}
