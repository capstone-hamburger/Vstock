import test from 'node:test';
import assert from 'node:assert/strict';
import {aggregateCandles, bucketStart, chartTime, clusterMarkers, epochToServerTime, mergeCandle, newsMarkers, seriesFromResponse, serverTimeToEpoch} from '../src/lib/chart.mjs';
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

test('서버 시각 문자열(KST)과 epoch 초를 서로 바꾼다', () => {
  const epoch = serverTimeToEpoch('2027-01-04T09:00:00');
  assert.equal(epoch, Date.UTC(2027, 0, 4, 0, 0, 0) / 1000);
  assert.equal(serverTimeToEpoch('2027-01-04T09:00'), epoch);
  assert.equal(epochToServerTime(epoch), '2027-01-04T09:00:00');
  assert.equal(serverTimeToEpoch('어제'), null);
  assert.equal(serverTimeToEpoch(null), null);
});

test('뉴스는 공개 시각이 속한 봉에, 그 봉이 없으면 다음 봉에 붙고 차트 범위 밖이면 빠진다', () => {
  const at = text => serverTimeToEpoch(`2027-01-04T${text}:00`);
  const candle = time => ({time, open: 100, high: 100, low: 100, close: 100, volume: 1});
  const candles = [candle(at('09:00')), candle(at('09:01')), candle(at('09:05'))];
  const news = [
    {id: 1, publishedAt: '2027-01-04T09:00:30'},
    {id: 2, publishedAt: '2027-01-04T09:00:00'},
    {id: 3, publishedAt: '2027-01-04T09:03:00'}, // 09:03~09:04 체결 없음 → 09:05 봉
    {id: 4, publishedAt: '2027-01-04T08:59:00'}, // 첫 봉보다 앞
    {id: 5, publishedAt: '2027-01-04T09:06:00'}, // 마지막 봉보다 뒤
    {id: 6, publishedAt: 'bad'},
  ];

  assert.deepEqual(newsMarkers(candles, news, '1m').map(m => [m.index, m.items.map(n => n.id)]), [[0, [2, 1]], [2, [3]]]);
  assert.deepEqual(newsMarkers([], news, '1m'), []);
});

test('일봉에서는 같은 날 뉴스가 그날 봉 하나에 모인다', () => {
  const day = serverTimeToEpoch('2027-01-04T00:00:00');
  const candles = [{time: day, open: 1, high: 1, low: 1, close: 1, volume: 1}, {time: day + 86400, open: 1, high: 1, low: 1, close: 1, volume: 1}];
  const markers = newsMarkers(candles, [{id: 1, publishedAt: '2027-01-04T09:00:00'}, {id: 2, publishedAt: '2027-01-04T15:00:00'}, {id: 3, publishedAt: '2027-01-05T09:00:00'}], '1d');
  assert.deepEqual(markers.map(m => [m.index, m.items.length]), [[0, 2], [1, 1]]);
});

test('화면에서 겹치는 뉴스 표시는 하나로 묶고 멀리 떨어진 표시는 따로 둔다', () => {
  const markers = [{index: 10, items: [{id: 1}]}, {index: 11, items: [{id: 2}]}, {index: 12, items: [{id: 3}]}, {index: 30, items: [{id: 4}]}];
  // 봉 간격 6: 10·11·12번은 6씩 떨어져 겹치고, 30번은 108 떨어져 있다
  assert.deepEqual(clusterMarkers(markers, 6).map(c => [c.index, c.indices, c.items.map(n => n.id)]),
    [[12, [10, 11, 12], [1, 2, 3]], [30, [30], [4]]]);
  // 봉 간격이 넓으면(일봉 등) 이웃해도 따로 둔다
  assert.equal(clusterMarkers(markers, 20).length, 4);
  assert.deepEqual(clusterMarkers([], 6), []);
});
