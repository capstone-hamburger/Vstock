import {useEffect, useMemo, useRef, useState} from 'react';
import {dailyStats} from './api/vstock.mjs';
import {mergeCandle, seriesFromResponse} from './lib/chart.mjs';
import {createOrderFeed, initialFeedState, ORDER_IDLE_REFRESH_MS} from './lib/order-feed.mjs';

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
