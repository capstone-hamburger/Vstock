// Vstock 백엔드 API 호출과 응답 변환. 화면 컴포넌트는 서버 응답 형태를 직접 다루지 않고 여기서 만든 값을 쓴다.
import {ApiError, orderResultUnknown, sessionChanged} from './client.mjs';
import {fromList} from '../lib/notifications.mjs';

// 서버가 제공하는 봉 간격(CandleInterval). 분(1m)과 달(1M)을 대소문자로 구분한다.
export const CANDLE_INTERVALS = ['1m', '10m', '1h', '1d', '1M'];
export const CHART_LIMIT = 120; // 서버 기본 300, 최대 1000
const ENGINE_UNAVAILABLE_MESSAGE = '체결 엔진에 연결되지 않았습니다.';

const sectorLabels = {FINANCE: '금융', IT: 'IT', MEDICAL: '의료'};
const sectorColors = {FINANCE: '#f0ab50', IT: '#6c8ef5', MEDICAL: '#67b99c'};

/**
 * GET /stocks, GET /stocks/{id}의 종목 → 화면용 종목.
 * previousClose는 서버 기준가(basePrice: 장중엔 전일 종가)이고, 당일 통계는 일봉으로 따로 채운다.
 */
export function toStock(response) {
  const basePrice = Number.isSafeInteger(response.basePrice) && response.basePrice > 0 ? response.basePrice : null;
  return {
    id: response.stockId,
    name: response.name,
    symbol: typeof response.symbol === 'string' && response.symbol ? response.symbol : null,
    sector: sectorLabels[response.sector] || response.sector,
    sectorCode: response.sector,
    color: sectorColors[response.sector] || '#3182f6',
    price: response.currentPrice,
    basePrice,
    previousClose: basePrice ?? response.currentPrice,
    session: {traded: false, high: null, low: null, volume: 0},
  };
}

const safeInt = value => Number.isSafeInteger(value) ? value : 0;
const rate = value => Number.isFinite(Number(value)) ? Number(value) : 0;
const signedRate = (value, profit) => {
  const r = rate(value);
  return r === 0 && profit < 0 ? -0 : r;
};

/** GET /users/me/account + GET /users/me/stocks → 화면용 계좌. 금액은 원, 수익률은 %. */
export function toAccount(summary, holdings) {
  const profit = safeInt(summary.profit);
  return {
    balance: safeInt(summary.balance),
    reservedCash: safeInt(summary.reservedCash),
    availableCash: safeInt(summary.availableCash),
    stockValuation: safeInt(summary.stockValuation),
    totalAsset: safeInt(summary.totalAsset),
    investment: safeInt(summary.investment),
    profit,
    returnRate: signedRate(summary.returnRate, profit),
    holdings: holdings.map(item => {
      const itemProfit = safeInt(item.profit);
      return {
        stockId: item.stockId,
        stockName: item.stockName ?? null,
        quantity: safeInt(item.quantity),
        reserved: safeInt(item.reservedQuantity),
        available: safeInt(item.availableQuantity),
        averagePrice: safeInt(item.averagePrice),
        currentPrice: safeInt(item.currentPrice),
        purchaseAmount: safeInt(item.purchaseAmount),
        valuation: safeInt(item.valuation),
        profit: itemProfit,
        returnRate: signedRate(item.returnRate, itemProfit),
      };
    }),
  };
}

const returnRateOf = (profit, base) => base > 0 ? Math.round(profit / base * 10000) / 100 : 0;

/**
 * 받은 계좌를 실시간 현재가로 다시 평가한다. 현금·예약금·원금은 그대로 두고 주식 평가액·손익·수익률만 바꾼다.
 * 서버와 같은 규칙(수익률은 소수 둘째 자리 반올림, 원금이 0이면 0)이다.
 */
export function liveAccount(account, stocks = []) {
  if (!account) return null;
  const prices = new Map(stocks.map(stock => [stock.id, stock.price]));
  const holdings = account.holdings.map(item => {
    const price = Number.isSafeInteger(prices.get(item.stockId)) ? prices.get(item.stockId) : item.currentPrice;
    const valuation = price * item.quantity, profit = valuation - item.purchaseAmount;
    return {...item, currentPrice: price, valuation, profit, returnRate: returnRateOf(profit, item.purchaseAmount)};
  });
  const stockValuation = holdings.reduce((sum, item) => sum + item.valuation, 0);
  const totalAsset = account.balance + stockValuation, profit = totalAsset - account.investment;
  return {...account, holdings, stockValuation, totalAsset, profit, returnRate: returnRateOf(profit, account.investment)};
}

/** GET /users/me/equity-history의 하루 → 화면용 기록. */
export function toEquityPoint(response) {
  const profit = safeInt(response.profit);
  return {date: response.date, totalAsset: safeInt(response.totalAsset), balance: safeInt(response.balance),
    stockValuation: safeInt(response.stockValuation), investment: safeInt(response.investment),
    profit, returnRate: signedRate(response.returnRate, profit)};
}

/** GET /competitions의 대회 → 화면용 대회. */
export function toCompetition(response) {
  return {
    id: response.competitionId, months: response.months, label: response.label,
    status: response.status === 'ENDED' ? 'ended' : 'active',
    startDate: response.startDate, endDate: response.endDate, participantCount: safeInt(response.participantCount),
  };
}

/** 순위표 한 줄 → 화면용 줄. 발표용 데이터(presentation.mjs)와 같은 형태다. */
export function toLeaderboardRow(response) {
  const equity = safeInt(response.totalAsset), baseAsset = safeInt(response.baseAsset);
  return {
    entry: `${response.rank}-${response.name}`, rank: safeInt(response.rank), name: response.name ?? '',
    returnPct: signedRate(response.returnRate, equity - baseAsset),
    equity, baseAsset, days: safeInt(response.tradingDays),
    isUser: response.me === true,
  };
}

export const EVENT_CATEGORY_LABELS = {
  RATE_CHANGE: '금리', EARNINGS: '실적', DISASTER: '재해', POLICY: '정책', WAR: '분쟁', PANDEMIC: '감염병', TECHNOLOGY: '기술',
};
export const EVENT_SECTORS = ['FINANCE', 'IT', 'MEDICAL'];
export const EVENT_PAGE_SIZE = 20;

/**
 * 사건(뉴스) 응답 → 화면용 뉴스. 목록(GET /events)과 상세(GET /events/{id}) 공통이고, 상세에만 body·durationDays·status가 있다.
 * affectedSector가 null이면 시장 전체 뉴스(sector: null)다.
 */
export function toNews(response) {
  const sectorCode = typeof response.affectedSector === 'string' && response.affectedSector ? response.affectedSector : null;
  return {
    id: response.eventId, category: response.category, categoryLabel: EVENT_CATEGORY_LABELS[response.category] || response.category || '기타',
    title: response.title ?? '', body: typeof response.body === 'string' ? response.body : null,
    sectorCode, sector: sectorCode ? sectorLabels[sectorCode] || sectorCode : '시장 전체',
    intensity: Math.min(5, Math.max(1, safeInt(response.intensity) || 1)), durationDays: safeInt(response.durationDays) || null,
    publishedAt: response.publishedAt ?? '', ongoing: response.status === undefined ? null : response.status === 'PUBLISHED',
  };
}

const toLevels = levels => Array.isArray(levels)
  ? levels.filter(level => Number.isSafeInteger(level?.price) && Number.isSafeInteger(level?.quantity))
    .map(level => ({price: level.price, quantity: level.quantity}))
  : [];

/** 호가 응답(REST, orderbook:{id} 스트림 공통) → {stockId, asks(낮은 가격부터), bids(높은 가격부터)}. */
export function toOrderBook(response) {
  return {stockId: response?.stockId ?? null, asks: toLevels(response?.asks), bids: toLevels(response?.bids)};
}

/**
 * 주문 응답 → 화면용 주문. POST /orders·DELETE /orders/{id}의 주문 응답과
 * GET /users/me/orders의 항목(OrderSummaryResponse)을 함께 받는다.
 * 목록 항목에만 있는 값(stockName, remainingQuantity, averageFilledPrice, cancelable)이 없으면 null로 둔다.
 */
export function toOrder(response) {
  const filled = response.filledQuantity ?? 0;
  return {
    id: response.orderId,
    userId: response.userId ?? null,
    stockId: response.stockId,
    stockName: response.stockName ?? null,
    side: response.type === 'SELL' ? 'sell' : 'buy',
    status: response.status, // PENDING | COMPLETE | CANCELED | REJECTED
    quantity: response.quantity,
    filled,
    // 서버 규칙: PENDING이면 quantity - filledQuantity, 그 외 0
    remaining: Number.isSafeInteger(response.remainingQuantity) ? response.remainingQuantity
      : response.status === 'PENDING' ? Math.max(0, response.quantity - filled) : 0,
    averagePrice: Number.isFinite(response.averageFilledPrice) ? response.averageFilledPrice : null,
    cancelable: typeof response.cancelable === 'boolean' ? response.cancelable : null,
    price: response.price,
    createdAt: response.createdAt,
  };
}

/** GET /users/me/orders/{orderId}/trades의 체결 한 건 → 화면용 체결. */
export function toTrade(response) {
  return {id: response.tradeId, price: response.price, quantity: response.quantity, executedAt: response.executedAt};
}

export const ORDER_PAGE_SIZE = 20;
const ORDER_STATUSES = ['PENDING', 'COMPLETE', 'CANCELED', 'REJECTED'];
const positiveId = value => Number.isSafeInteger(value) && value > 0;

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
    // 서버 기준가가 있으면 그 값을 쓴다(봉이 없는 날에도 맞다). 없으면 일봉으로 추정한다.
    previousClose: stock.basePrice ?? previous?.close ?? today?.open ?? stock.price,
    session: today
      ? {traded: today.volume > 0, high: today.high, low: today.low, volume: today.volume}
      : {traded: false, high: null, low: null, volume: 0},
  };
}

export function createVstockApi(client) {
  const {request} = client;

  /** POST /auth/login. 받은 액세스 토큰을 저장하고 토큰의 회원({userId, email})을 반환한다. */
  async function login(email, password) {
    let data;
    try {
      data = await request('/auth/login', {method: 'POST', json: {email, password}});
    } catch (error) {
      if (error.status === 401) throw new ApiError('이메일 또는 비밀번호가 맞지 않아요.', 401);
      if (error.status === 400) throw new ApiError('이메일과 비밀번호를 입력해 주세요.', 400);
      throw error;
    }
    return client.saveToken(data);
  }

  /** POST /users. 가입만 하고 로그인은 하지 않는다. */
  async function signup({email, password, name}) {
    try {
      const data = await request('/users', {method: 'POST', json: {email, password, name}});
      if (!positiveId(data?.userId)) throw new ApiError('회원가입 응답을 읽지 못했어요.');
      return data;
    } catch (error) {
      if (error.status === 409) throw new ApiError('이미 가입된 이메일이에요.', 409);
      if (error.status === 400) {
        throw new ApiError('입력값을 확인해 주세요. 비밀번호는 8자 이상 72바이트 이하, 이름은 20자 이하예요.', 400);
      }
      throw error;
    }
  }

  /**
   * GET /users/me로 저장된 토큰의 회원을 확인한다. expected에 userId가 있으면 ID로, 없으면 이메일로 비교한다.
   */
  async function fetchSession(expected) {
    const token = client.currentToken();
    if (!token) throw new ApiError('로그인이 필요해요.', 401);
    const me = await request('/users/me', {auth: true});
    if (!positiveId(me?.userId) || typeof me.email !== 'string' || me.email.trim() === '' || me.userId !== token.userId) {
      throw new ApiError('서버에서 로그인 계정을 확인하지 못했어요.');
    }
    const {userId, email} = me;
    if (expected.userId !== undefined ? userId !== expected.userId : email.toLowerCase() !== expected.email.toLowerCase()) {
      throw sessionChanged();
    }
    return {userId, email};
  }

  /** 서버는 토큰을 저장하지 않으므로 로그아웃은 이 회원의 토큰을 지우는 것이다. */
  async function logout(session) {
    client.clearToken(session);
  }

  async function fetchStock(stockId) {
    return toStock(await request(`/stocks/${encodeURIComponent(stockId)}`));
  }

  /** GET /stocks. 종목 ID 오름차순. */
  async function fetchStocks() {
    const data = await request('/stocks');
    if (!data || !Array.isArray(data.stocks) || !data.stocks.every(stock => positiveId(stock?.stockId))) {
      throw new ApiError('종목 목록 응답을 읽지 못했어요.');
    }
    return data.stocks.map(toStock);
  }

  /** GET /stocks/{id}/profile. 기업 소개 문구가 아직 없으면 description은 null이다. */
  async function fetchCompany(stockId) {
    const data = await request(`/stocks/${encodeURIComponent(stockId)}/profile`);
    if (data?.stockId !== stockId) throw new ApiError('기업 소개 응답을 읽지 못했어요.');
    return {
      stockId, name: data.name, symbol: data.symbol || null,
      sector: data.sectorName || sectorLabels[data.sector] || data.sector,
      description: typeof data.description === 'string' && data.description.trim() ? data.description : null,
    };
  }

  /** GET /stocks/{id}/orderbook. 이후 변경은 스트림의 orderbook:{id}로 같은 형태를 받는다. */
  async function fetchOrderBook(stockId) {
    const data = await request(`/stocks/${encodeURIComponent(stockId)}/orderbook`);
    if (data?.stockId !== stockId) throw new ApiError('호가 응답을 읽지 못했어요.');
    return toOrderBook(data);
  }

  async function mine(path, session, read) {
    try {
      return read(await request(path, {session}));
    } catch (error) {
      if (error.code === 'USER_MISMATCH') throw sessionChanged();
      throw error;
    }
  }

  /** GET /users/me/account와 GET /users/me/stocks를 함께 받아 계좌 하나로 합친다. */
  async function fetchAccount(session) {
    const [summary, holdings] = await Promise.all([
      mine('/users/me/account', session, data => {
        if (!data || !Number.isSafeInteger(data.availableCash)) throw new ApiError('계좌 응답을 읽지 못했어요.');
        return data;
      }),
      mine('/users/me/stocks', session, data => {
        if (!data || !Array.isArray(data.stocks) || !data.stocks.every(item => positiveId(item?.stockId))) {
          throw new ApiError('보유 종목 응답을 읽지 못했어요.');
        }
        return data.stocks;
      }),
    ]);
    return toAccount(summary, holdings);
  }

  /** GET /users/me/equity-history. 폐장한 날의 기록만 날짜 오름차순으로 있다. */
  async function fetchEquityHistory({days = 30} = {}, session) {
    return mine(`/users/me/equity-history?days=${encodeURIComponent(days)}`, session, data => {
      if (!data || !Array.isArray(data.history)) throw new ApiError('자산 기록 응답을 읽지 못했어요.');
      return data.history.map(toEquityPoint);
    });
  }

  /** GET /competitions. 오늘 진행 중인 대회, 주기가 짧은 순서. */
  async function fetchCompetitions() {
    const data = await request('/competitions');
    if (!data || !Array.isArray(data.competitions) || !data.competitions.every(c => typeof c?.competitionId === 'string')) {
      throw new ApiError('대회 목록 응답을 읽지 못했어요.');
    }
    return data.competitions.map(toCompetition);
  }

  /**
   * GET /competitions/{id}/leaderboard. 모든 참가자를 한 순위로 받는다(대회 도중 가입자도 나누지 않음).
   * session을 넘기면 토큰을 실어 본인 줄(me)을 함께 받는다. 상위 size명 밖이어도 me는 온다.
   */
  async function fetchLeaderboard(competitionId, {size = 50} = {}, session = null) {
    const query = new URLSearchParams({size: String(size)});
    try {
      const data = await request(`/competitions/${encodeURIComponent(competitionId)}/leaderboard?${query}`, session ? {session} : {});
      if (!data || !Array.isArray(data.entries) || data.competition?.competitionId !== competitionId) {
        throw new ApiError('대회 순위 응답을 읽지 못했어요.');
      }
      return {
        competition: toCompetition(data.competition),
        rows: data.entries.map(toLeaderboardRow), me: data.me ? toLeaderboardRow(data.me) : null,
      };
    } catch (error) {
      if (error.code === 'USER_MISMATCH') throw sessionChanged();
      throw error;
    }
  }

  /** POST /users/me/stream-tickets. 주문 알림 스트림(/stream?ticket=)에 한 번 쓰는 30초짜리 티켓. */
  async function createStreamTicket(session) {
    try {
      const data = await request('/users/me/stream-tickets', {method: 'POST', session});
      if (typeof data?.ticket !== 'string' || !data.ticket) throw new ApiError('스트림 티켓 응답을 읽지 못했어요.');
      return data.ticket;
    } catch (error) {
      if (error.code === 'USER_MISMATCH') throw sessionChanged();
      throw error;
    }
  }

  /** GET /users/me/notifications. 최근 알림 20개(최신순)와 남은 알림 수 → {items, unread}. */
  async function fetchNotifications(session) {
    try {
      const data = await request('/users/me/notifications', {session});
      if (!data || !Array.isArray(data.notifications)) throw new ApiError('알림 응답을 읽지 못했어요.');
      return fromList(data);
    } catch (error) {
      if (error.code === 'USER_MISMATCH') throw sessionChanged();
      throw error;
    }
  }

  /** DELETE /users/me/notifications?upTo=. 읽은 알림(upTo 이하)을 지운다. */
  async function clearNotifications(upTo, session) {
    try {
      await request(`/users/me/notifications?${new URLSearchParams({upTo: String(upTo)})}`, {method: 'DELETE', session});
    } catch (error) {
      if (error.code === 'USER_MISMATCH') throw sessionChanged();
      throw error;
    }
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

  /**
   * GET /users/me/orders. 최신순 커서 페이지. 회원은 서버가 토큰에서 정하고, 화면이 아는 회원과 같은지는
   * 요청 전후로 확인한다(client.request의 session 규칙). status는 문자열 하나나 배열.
   */
  async function fetchMyOrders({status, stockId, cursor, size = ORDER_PAGE_SIZE} = {}, session) {
    const statuses = [].concat(status ?? []);
    if (statuses.some(value => !ORDER_STATUSES.includes(value))) throw new RangeError(`지원하지 않는 주문 상태입니다: ${statuses}`);
    const query = new URLSearchParams({size: String(size)});
    if (statuses.length) query.set('status', statuses.join(','));
    if (stockId != null) query.set('stockId', String(stockId));
    if (cursor != null) query.set('cursor', String(cursor));
    try {
      const data = await request(`/users/me/orders?${query}`, {session, headers: orderHeaders(session)});
      if (!data || !Array.isArray(data.orders) || !data.orders.every(order => positiveId(order?.orderId))) {
        throw new ApiError('주문 내역 응답을 읽지 못했어요.');
      }
      return {orders: data.orders.map(toOrder), nextCursor: positiveId(data.nextCursor) ? data.nextCursor : null};
    } catch (error) {
      if (error.code === 'USER_MISMATCH') throw sessionChanged();
      throw error;
    }
  }

  /** GET /users/me/orders/{orderId}/trades. 체결 시각 오름차순. 본인 주문이 아니거나 없으면 404. */
  async function fetchOrderTrades(orderId, session) {
    try {
      const data = await request(`/users/me/orders/${encodeURIComponent(orderId)}/trades`, {session, headers: orderHeaders(session)});
      if (data?.orderId !== orderId || !Array.isArray(data.trades) || !data.trades.every(trade => positiveId(trade?.tradeId))) {
        throw new ApiError('체결 내역 응답을 읽지 못했어요.');
      }
      return data.trades.map(toTrade);
    } catch (error) {
      if (error.code === 'USER_MISMATCH') throw sessionChanged();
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
      if (error.status === 404) throw new ApiError('주문을 찾지 못했어요.', 404);
      throw error;
    }
  }

  /**
   * GET /events. 공개된 뉴스, 최근 공개 순. sector는 'FINANCE' | 'IT' | 'MEDICAL' | null(전체).
   * from·to는 서버 LocalDateTime 문자열(KST)이고 공개 시각 범위다.
   */
  async function fetchNews({sector = null, from = null, to = null, page = 0, size = EVENT_PAGE_SIZE} = {}) {
    const query = new URLSearchParams({page: String(page), size: String(size)});
    if (sector) query.set('sector', sector);
    if (from) query.set('from', from);
    if (to) query.set('to', to);
    const data = await request(`/events?${query}`);
    if (!data || !Array.isArray(data.events) || !data.events.every(e => Number.isSafeInteger(e?.eventId))) {
      throw new ApiError('뉴스 목록 응답을 읽지 못했어요.');
    }
    return {items: data.events.map(toNews), hasNext: data.hasNext === true, totalCount: safeInt(data.totalCount)};
  }

  /** GET /events/{id}. 본문이 있는 뉴스 상세. 공개 전이거나 없으면 404. */
  async function fetchNewsDetail(eventId) {
    const data = await request(`/events/${encodeURIComponent(eventId)}`);
    if (!data || data.eventId !== eventId) throw new ApiError('뉴스 응답을 읽지 못했어요.');
    return toNews(data);
  }

  /** GET /stocks/market-hours. 적용 중인 장 시간({extended, openTime, closeTime}). */
  const fetchMarketHours = () => request('/stocks/market-hours');

  /** PUT /stocks/market-hours. 장 시간 연장을 켜거나 끈다. */
  const updateMarketHours = (extended, session) => request('/stocks/market-hours', {method: 'PUT', json: {extended}, session});

  return {
    login, signup, logout, fetchSession, fetchStock, fetchStocks, fetchCompany, fetchOrderBook, fetchCandles,
    createOrder, cancelOrder, fetchMyOrders, fetchOrderTrades, fetchAccount, fetchEquityHistory, createStreamTicket,
    fetchCompetitions, fetchLeaderboard, fetchMarketHours, updateMarketHours, fetchNews, fetchNewsDetail,
    fetchNotifications, clearNotifications,
  };
}
