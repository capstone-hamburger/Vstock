import test from 'node:test';
import assert from 'node:assert/strict';
import {aggregateCandles, bucketStart, chartTime, mergeCandle, seriesFromResponse} from '../src/lib/chart.mjs';
import {applyPrice} from '../src/hooks.js';

const candle = (time, close, seq, extra = {}) => ({time, open: close, high: close, low: close, close, volume: 1, finalized: false, seq, ...extra});

test('REST seq 이하의 소켓 봉은 버리고, 큰 seq는 같은 time 봉을 교체한다', () => {
  let series = seriesFromResponse({candles: [candle(60, 100, 0, {finalized: true}), candle(120, 101, 5)]});
  assert.equal(series.seq, 5);
  assert.equal(mergeCandle(series, candle(120, 99, 5)), series, '같은 seq는 이미 반영된 값');
  series = mergeCandle(series, candle(120, 102, 6));
  assert.deepEqual(series.candles.map(c => c.close), [100, 102]);
  series = mergeCandle(series, candle(180, 103, 7));
  assert.deepEqual(series.candles.map(c => c.time), [60, 120, 180]);
});

test('잘못된 봉은 무시한다', () => {
  const series = {candles: [], seq: 0};
  assert.equal(mergeCandle(series, {time: 1, open: 1, high: 0, low: 1, close: 1, volume: 1, seq: 1}), series);
});

test('KST 기준으로 일·월 봉 경계를 계산하고 1분봉을 합친다', () => {
  const t = Date.parse('2026-12-01T09:05:00+09:00') / 1000;
  assert.equal(bucketStart(t, '1d'), Date.parse('2026-12-01T00:00:00+09:00') / 1000);
  assert.equal(bucketStart(t, '1M'), Date.parse('2026-12-01T00:00:00+09:00') / 1000);
  const merged = aggregateCandles([candle(t, 10, 0), {...candle(t + 60, 12, 0), high: 13, volume: 2}], '10m');
  assert.equal(merged.length, 1);
  assert.deepEqual([merged[0].open, merged[0].high, merged[0].close, merged[0].volume], [10, 13, 12, 3]);
  assert.equal(chartTime({time: t}, '1m'), '09:05');
  assert.equal(chartTime({time: t}, '1d', true), '2026.12.01');
});

test('현재가 메시지로 가격과 당일 고가·저가·거래량을 갱신한다', () => {
  let stock = {id: 1, price: 100, session: {traded: false, high: null, low: null, volume: 0}};
  stock = applyPrice(stock, {stockId: 1, price: 105, quantity: 3, executedAt: 0});
  stock = applyPrice(stock, {stockId: 1, price: 98, quantity: 2, executedAt: 1});
  assert.equal(stock.price, 98);
  assert.deepEqual(stock.session, {traded: true, high: 105, low: 98, volume: 5});
});
