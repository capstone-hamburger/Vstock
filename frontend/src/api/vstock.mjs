// Vstock 백엔드 API 호출과 응답 변환. 화면 컴포넌트는 서버 응답 형태를 직접 다루지 않고 여기서 만든 값을 쓴다.
import {ApiError, orderResultUnknown, sessionChanged} from './client.mjs';

// 서버가 제공하는 봉 간격(CandleInterval). 분(1m)과 달(1M)을 대소문자로 구분한다.
export const CANDLE_INTERVALS = ['1m', '10m', '1h', '1d', '1M'];
export const CHART_LIMIT = 120; // 서버 기본 300, 최대 1000
const ENGINE_UNAVAILABLE_MESSAGE = '체결 엔진에 연결되지 않았습니다.';

const sectorLabels = {FINANCE: '금융', IT: 'IT', MEDICAL: '의료'};
const sectorColors = {FINANCE: '#f0ab50', IT: '#6c8ef5', MEDICAL: '#67b99c'};

/** GET /stocks/{id} 응답 → 화면용 종목. previousClose·당일 통계는 일봉으로 따로 채운다. */
export function toStock(response) {
  return {
    id: response.stockId,
    name: response.name,
    sector: sectorLabels[response.sector] || response.sector,
    sectorCode: response.sector,
    color: sectorColors[response.sector] || '#3182f6',
    price: response.currentPrice,
    previousClose: response.currentPrice,
    session: {traded: false, high: null, low: null, volume: 0},
  };
}

/** POST /orders, DELETE /orders/{id} 응답 → 화면용 주문. */
export function toOrder(response) {
  return {
    id: response.orderId,
    userId: response.userId,
    stockId: response.stockId,
    side: response.type === 'SELL' ? 'sell' : 'buy',
    status: response.status, // PENDING | COMPLETE | CANCELED
    quantity: response.quantity,
    filled: response.filledQuantity,
    remaining: Math.max(0, response.quantity - response.filledQuantity),
    price: response.price,
    createdAt: response.createdAt,
  };
}

/** 봉 시작 시각(epoch 초)이 KST 기준 오늘인지. */
export function isTodayKst(epochSeconds, now = Date.now()) {
  const day = value => new Date(value + 9 * 3600 * 1000).toISOString().slice(0, 10);
  return day(epochSeconds * 1000) === day(now);
}

/** 일봉(시간 오름차순)으로 전일 종가와 당일 고가·저가·거래량을 계산한다. */
export function dailyStats(stock, dailyCandles, now = Date.now()) {
  const last = dailyCandles.at(-1);
  const today = last && isTodayKst(last.time, now) ? last : null;
  const previous = today ? dailyCandles.at(-2) : last;
  return {
    ...stock,
    previousClose: previous?.close ?? today?.open ?? stock.price,
    session: today
      ? {traded: today.volume > 0, high: today.high, low: today.low, volume: today.volume}
      : {traded: false, high: null, low: null, volume: 0},
  };
}

export function createVstockApi(client) {
  const {request} = client;

  async function login(email, password) {
    try {
      await request('/auth/login', {method: 'POST', form: {email, password}});
    } catch (error) {
      if (error.status === 401) throw new ApiError('이메일 또는 비밀번호가 맞지 않아요.', 401);
      if (error.status === 400) throw new ApiError('비밀번호가 너무 길어요. 다시 확인해 주세요.', 400);
      throw error;
    } finally {
      // 로그인 성공 시 세션 ID와 CSRF 토큰이 바뀐다.
      client.clearCsrf();
    }
  }

  async function fetchSession(expected) {
    const {userId, email} = await client.fetchCsrf();
    if (userId === null) throw new ApiError('로그인이 필요해요.', 401);
    if (expected.userId !== undefined ? userId !== expected.userId : email.toLowerCase() !== expected.email.toLowerCase()) {
      throw sessionChanged();
    }
    return {userId, email};
  }

  async function logout(session) {
    try { await request('/auth/logout', {method: 'POST', session}); }
    finally { client.clearCsrf(); }
  }

  async function fetchStock(stockId) {
    return toStock(await request(`/stocks/${encodeURIComponent(stockId)}`));
  }

  /**
   * 종목 목록. 서버에 목록 API(GET /stocks)가 아직 없어 1번부터 404가 나올 때까지 차례로 조회한다.
   * 목록 API가 생기면 이 함수만 바꾼다.
   */
  async function fetchStocks({maxProbe = 20} = {}) {
    const stocks = [];
    for (let id = 1; id <= maxProbe; id++) {
      try { stocks.push(await fetchStock(id)); }
      catch (error) { if (error.status === 404) break; throw error; }
    }
    return stocks;
  }

  /** GET /stocks/{id}/candles. 응답의 candles는 시간 오름차순이고 마지막 봉은 진행 중일 수 있다. */
  async function fetchCandles(stockId, interval, {limit = CHART_LIMIT, before} = {}) {
    if (!CANDLE_INTERVALS.includes(interval)) throw new RangeError(`지원하지 않는 봉 간격입니다: ${interval}`);
    const query = new URLSearchParams({interval, limit: String(limit)});
    if (before != null) query.set('before', String(before));
    const data = await request(`/stocks/${encodeURIComponent(stockId)}/candles?${query}`);
    if (!data || !Array.isArray(data.candles)) throw new ApiError('차트 응답을 읽지 못했어요.');
    return data;
  }

  function orderHeaders(session) {
    if (!session?.userId) throw sessionChanged();
    return {'X-Expected-User-Id': String(session.userId)};
  }

  async function createOrder({order: {stockId, side, quantity, price}, key}, session) {
    if (typeof key !== 'string' || !key.trim()) throw new ApiError('주문 재시도 키를 확인하지 못했어요.');
    try {
      const data = await request('/orders', {
        method: 'POST', json: {stockId, type: side === 'sell' ? 'SELL' : 'BUY', quantity, price},
        session, headers: orderHeaders(session), idempotencyKey: key,
      });
      if (!Number.isSafeInteger(data?.orderId) || data.orderId <= 0 || data.userId !== session.userId) {
        throw orderResultUnknown();
      }
      return toOrder(data);
    } catch (error) {
      if (error.code === 'USER_MISMATCH') throw sessionChanged();
      // 엔진 미연결로 확정된 실패는 백엔드가 같은 키로 재생한다.
      if (error.status === 503 && error.message === ENGINE_UNAVAILABLE_MESSAGE) throw error;
      if (error.status >= 500) throw orderResultUnknown();
      if (error.status === 409) throw new ApiError(side === 'sell' ? '매도 가능한 주식 수량이 부족해요.' : '주문 가능한 잔고가 부족해요.', 409);
      if (error.status === 404) throw new ApiError('종목 또는 회원 정보를 찾지 못했어요.', 404);
      throw error;
    }
  }

  async function cancelOrder(orderId, session) {
    try {
      const data = await request(`/orders/${encodeURIComponent(orderId)}`, {
        method: 'DELETE', session, headers: orderHeaders(session),
      });
      if (data?.userId !== session.userId) throw sessionChanged();
      return toOrder(data);
    } catch (error) {
      if (error.code === 'USER_MISMATCH') throw sessionChanged();
      if (error.status === 409) throw new ApiError('이미 체결됐거나 취소된 주문이에요.', 409);
      if (error.status === 404) throw new ApiError('주문을 찾지 못했어요.', 404);
      throw error;
    }
  }

  return {login, logout, fetchSession, clearCsrf: client.clearCsrf, fetchStock, fetchStocks, fetchCandles, createOrder, cancelOrder};
}
