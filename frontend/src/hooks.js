import {useEffect, useState} from 'react';
import {dailyStats} from './api/vstock.mjs';
import {mergeCandle, seriesFromResponse} from './lib/chart.mjs';

/** 소켓이 다시 연결될 때마다 바뀌는 값. 끊긴 동안 놓친 변경을 REST로 다시 받는 데 쓴다. */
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
 * 선택한 종목·간격의 봉. 구독을 먼저 걸고 REST 스냅샷을 받은 뒤, 그동안 쌓인 소켓 메시지를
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
