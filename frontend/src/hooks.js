import {useCallback, useEffect, useMemo, useRef, useState} from 'react';
import {dailyStats, toOrderBook} from './api/vstock.mjs';
import {epochToServerTime, mergeCandle, seriesFromResponse} from './lib/chart.mjs';
import {createOrderFeed, initialFeedState, ORDER_IDLE_REFRESH_MS} from './lib/order-feed.mjs';
import {favoritesKey, readFavorites, toggleFavorite, writeFavorites} from './lib/favorites.mjs';

/** 스트림이 다시 연결될 때마다 바뀌는 값. 끊긴 동안 놓친 변경을 REST로 다시 받는 데 쓴다. */
export function useReconnectKey(stream) {
  const [key, setKey] = useState(0);
  useEffect(() => stream?.onConnect(() => setKey(value => value + 1)), [stream]);
  return key;
}

/** 현재가 메시지를 종목에 반영한다. 당일 통계는 체결 단위로 누적한다. */
export function applyPrice(stock, message) {
  if (!Number.isSafeInteger(message?.price) || message.price <= 0) return stock;
  const quantity = Number.isSafeInteger(message.quantity) && message.quantity > 0 ? message.quantity : 0;
  const session = stock.session.traded
    ? {traded: true, high: Math.max(stock.session.high, message.price), low: Math.min(stock.session.low, message.price), volume: stock.session.volume + quantity}
    : {traded: true, high: message.price, low: message.price, volume: quantity};
  return {...stock, price: message.price, session};
}

/** 종목 목록 + 전일 종가·당일 통계 + 실시간 현재가. */
export function useStocks(api, stream, enabled) {
  const [stocks, setStocks] = useState(null), [error, setError] = useState('');
  const reconnect = useReconnectKey(stream);
  useEffect(() => {
    if (!enabled) return;
    let active = true;
    (async () => {
      try {
        const base = await api.fetchStocks();
        const withStats = await Promise.all(base.map(async stock => {
          try { return dailyStats(stock, (await api.fetchCandles(stock.id, '1d', {limit: 2})).candles); }
          catch { return stock; }
        }));
        if (active) { setStocks(withStats); setError(''); }
      } catch (failure) { if (active) setError(failure.message); }
    })();
    return () => { active = false; };
  }, [api, enabled, reconnect]);

  const ids = stocks?.map(s => s.id).join(',') || '';
  useEffect(() => {
    if (!stream || !ids) return;
    const unsubscribers = ids.split(',').map(Number).map(id => stream.subscribePrice(id, message => {
      if (message?.stockId !== id) return;
      setStocks(current => current?.map(stock => stock.id === id ? applyPrice(stock, message) : stock));
    }));
    return () => unsubscribers.forEach(stop => stop());
  }, [stream, ids]);
  return {stocks, error};
}

/**
 * 선택한 종목·간격의 봉. 구독을 먼저 걸고 REST 스냅샷을 받은 뒤, 그동안 쌓인 스트림 메시지를
 * seq 규칙(REST의 seq 이하는 버림)으로 합친다.
 */
export function useCandles(api, stream, stockId, period) {
  const [chart, setChart] = useState({candles: [], seq: 0, loading: true, error: ''});
  const reconnect = useReconnectKey(stream);
  useEffect(() => {
    if (!stockId) return;
    let active = true, ready = false;
    const buffer = [];
    setChart(previous => ({...previous, candles: [], seq: 0, loading: true, error: ''}));
    const stop = stream?.subscribeCandles(stockId, period, candle => {
      if (!active) return;
      if (!ready) { buffer.push(candle); return; }
      setChart(previous => { const next = mergeCandle(previous, candle); return next === previous ? previous : {...previous, ...next}; });
    });
    api.fetchCandles(stockId, period).then(response => {
      if (!active) return;
      let series = seriesFromResponse(response);
      for (const candle of buffer) series = mergeCandle(series, candle);
      ready = true;
      setChart({...series, loading: false, error: ''});
    }).catch(failure => { if (active) setChart({candles: [], seq: 0, loading: false, error: failure.message}); });
    return () => { active = false; stop?.(); };
  }, [api, stream, stockId, period, reconnect]);
  return chart;
}

export const CHART_NEWS_REFRESH_MS = 5 * 60 * 1000;
export const CHART_NEWS_LIMIT = 100; // 서버 최대

/**
 * 차트에 표시할 뉴스. 차트 첫 봉 이후 공개된 뉴스 중 그 종목 섹터와 시장 전체 뉴스만 고른다.
 * 뉴스는 장이 열릴 때 공개되므로 5분마다 다시 받는다. 보조 정보라 실패해도 차트는 그대로 두고 빈 목록으로 본다.
 * loadNews는 api.fetchNews, fromEpoch는 차트 첫 봉의 time(epoch 초).
 */
export function useChartNews(loadNews, sectorCode, fromEpoch) {
  const [news, setNews] = useState([]);
  useEffect(() => {
    setNews([]);
    if (!loadNews || !sectorCode || !Number.isSafeInteger(fromEpoch)) return;
    let active = true;
    const load = () => loadNews({from: epochToServerTime(fromEpoch), size: CHART_NEWS_LIMIT})
      .then(result => { if (active) setNews(result.items.filter(item => item.sectorCode === null || item.sectorCode === sectorCode)); })
      .catch(() => { /* 뉴스 없이 차트만 보여 준다 */ });
    load();
    const timer = setInterval(load, CHART_NEWS_REFRESH_MS);
    return () => { active = false; clearInterval(timer); };
  }, [loadNews, sectorCode, fromEpoch]);
  return news;
}

/**
 * 선택한 종목의 호가. 구독을 먼저 걸고 REST 스냅샷을 받는다. 스냅샷보다 먼저 온 스트림 메시지가 있으면
 * 그쪽이 더 새 값이라 스냅샷을 버린다. 스트림은 바뀐 경우에만 오므로 다시 연결되면 스냅샷을 다시 받는다.
 * 반환: {book, loading, error}. book은 {asks, bids}.
 */
export function useOrderBook(api, stream, stockId) {
  const [state, setState] = useState({book: null, loading: true, error: ''});
  const reconnect = useReconnectKey(stream);
  useEffect(() => {
    if (!stockId) return;
    let active = true, streamed = false;
    setState(previous => ({book: previous.book?.stockId === stockId ? previous.book : null, loading: true, error: ''}));
    const stop = stream?.subscribeOrderbook(stockId, message => {
      if (!active || message?.stockId !== stockId) return;
      streamed = true;
      setState({book: toOrderBook(message), loading: false, error: ''});
    });
    api.fetchOrderBook(stockId).then(book => {
      if (active && !streamed) setState({book, loading: false, error: ''});
    }).catch(failure => {
      if (active && !streamed) setState(previous => ({...previous, loading: false, error: failure.message}));
    });
    return () => { active = false; stop?.(); };
  }, [api, stream, stockId, reconnect]);
  return state;
}

/** 화면이 보이는 동안 ms마다 fn을 부른다. */
function useVisibleInterval(fn, ms) {
  const latest = useRef(fn);
  latest.current = fn;
  useEffect(() => {
    const timer = setInterval(() => { if (!pageHidden()) latest.current(); }, ms);
    const onVisibility = () => { if (!pageHidden()) latest.current(); };
    document.addEventListener('visibilitychange', onVisibility);
    return () => { clearInterval(timer); document.removeEventListener('visibilitychange', onVisibility); };
  }, [ms]);
}

export const ACCOUNT_REFRESH_MS = 30000;
const ACCOUNT_COALESCE_MS = 300;

/**
 * 내 계좌(잔고·예약금·보유 종목). 주문 알림처럼 계좌가 바뀌는 신호가 오면 refresh()를 부르고,
 * 짧은 간격의 요청은 하나로 합친다. 평가액은 화면에서 실시간 현재가로 다시 계산한다(liveAccount).
 * 반환: {account, error, refresh}. 처음 받기 전이면 account는 null.
 */
export function useAccount(api, session, {onSessionLost} = {}) {
  const [state, setState] = useState({account: null, error: ''});
  const lost = useRef(onSessionLost);
  lost.current = onSessionLost;
  const pending = useRef({timer: null, running: false, again: false});
  const load = useCallback(async () => {
    const control = pending.current;
    if (control.running) { control.again = true; return; }
    control.running = true;
    try {
      const account = await api.fetchAccount(session);
      setState({account, error: ''});
    } catch (failure) {
      if (failure?.status === 401 || failure?.code === 'USER_MISMATCH') { lost.current?.(failure); return; }
      setState(previous => ({...previous, error: failure.message}));
    } finally {
      control.running = false;
      if (control.again) { control.again = false; load(); }
    }
  }, [api, session]);
  const refresh = useCallback(() => {
    const control = pending.current;
    if (control.timer !== null) return;
    control.timer = setTimeout(() => { control.timer = null; load(); }, ACCOUNT_COALESCE_MS);
  }, [load]);
  useEffect(() => {
    load();
    const control = pending.current;
    return () => { if (control.timer !== null) clearTimeout(control.timer); control.timer = null; };
  }, [load]);
  useVisibleInterval(refresh, ACCOUNT_REFRESH_MS);
  return {...state, refresh};
}

/** 최근 days일의 일별 자산 기록. 하루 한 번(폐장 때) 쌓이므로 화면을 열 때 한 번 받는다. */
export function useEquityHistory(api, session, days = 30, {onSessionLost} = {}) {
  const [state, setState] = useState({history: null, error: ''});
  const lost = useRef(onSessionLost);
  lost.current = onSessionLost;
  useEffect(() => {
    let active = true;
    api.fetchEquityHistory({days}, session)
      .then(history => { if (active) setState({history, error: ''}); })
      .catch(failure => {
        if (!active) return;
        if (failure?.status === 401 || failure?.code === 'USER_MISMATCH') { lost.current?.(failure); return; }
        setState({history: null, error: failure.message});
      });
    return () => { active = false; };
  }, [api, session, days]);
  return state;
}

const pageHidden = () => typeof document !== 'undefined' && document.hidden;

/**
 * 서버 주문 목록 한 갈래(order-feed.mjs). load가 바뀌면 새로 만든다.
 * 화면이 숨겨진 동안은 요청하지 않고, 다시 보이면 바로 한 번 받는다.
 */
export function useOrderFeed(load, {keep, onSessionLost} = {}) {
  const [state, setState] = useState(initialFeedState);
  const callbacks = useRef({keep, onSessionLost});
  callbacks.current = {keep, onSessionLost};
  const feed = useMemo(() => createOrderFeed({
    load, onChange: setState, isPaused: pageHidden,
    keep: order => callbacks.current.keep?.(order) ?? true,
    onSessionLost: error => callbacks.current.onSessionLost?.(error),
  }), [load]);
  useEffect(() => {
    feed.start();
    const onVisibility = () => { if (!pageHidden()) feed.resume(); };
    document.addEventListener('visibilitychange', onVisibility);
    return () => { feed.stop(); document.removeEventListener('visibilitychange', onVisibility); };
  }, [feed]);
  return {...state, feed};
}

/**
 * 미체결 주문이 있는 종목의 현재가 메시지(체결이 일어났다는 신호)마다 refresh를 부른다.
 * 스트림이 다시 연결되면 끊긴 동안의 변경을 받기 위해 한 번 부른다. 간격 제한과 중복 합치기는 refresh가 한다.
 * 미체결이 없어도 같은 회원이 다른 기기에서 낸 주문을 보이게 하려고, 화면이 보이는 동안 idleMs마다 부른다.
 */
export function useOrderPolling(stream, stockIds, refresh, {enabled = true, idleMs = ORDER_IDLE_REFRESH_MS} = {}) {
  const latest = useRef(refresh);
  latest.current = refresh;
  const ids = [...new Set(stockIds)].sort((a, b) => a - b).join(',');
  useEffect(() => stream?.onConnect(() => latest.current()), [stream]);
  useEffect(() => {
    if (!enabled) return;
    const timer = setInterval(() => { if (!pageHidden()) latest.current(); }, idleMs);
    return () => clearInterval(timer);
  }, [enabled, idleMs]);
  useEffect(() => {
    if (!stream || !ids) return;
    const stops = ids.split(',').map(Number).map(id => stream.subscribePrice(id, message => {
      if (message?.stockId === id) latest.current();
    }));
    return () => stops.forEach(stop => stop());
  }, [stream, ids]);
}

const browserStorage = (() => { try { return window.localStorage; } catch { return null; } })();

/**
 * 회원별 관심 종목(이 브라우저에만 저장). 다른 탭에서 바꾸면 storage 이벤트로 따라간다.
 * @returns {[number[], (stockId: number) => void]}
 */
export function useFavorites(userId, storage = browserStorage) {
  const [favorites, setFavorites] = useState(() => readFavorites(storage, userId));
  useEffect(() => {
    setFavorites(readFavorites(storage, userId));
    const onStorage = event => { if (event.key === null || event.key === favoritesKey(userId)) setFavorites(readFavorites(storage, userId)); };
    window.addEventListener('storage', onStorage);
    return () => window.removeEventListener('storage', onStorage);
  }, [storage, userId]);
  const toggle = useCallback(stockId => {
    setFavorites(current => {
      const next = toggleFavorite(current, stockId);
      writeFavorites(storage, userId, next);
      return next;
    });
  }, [storage, userId]);
  return [favorites, toggle];
}
