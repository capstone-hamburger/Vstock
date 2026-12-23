import assert from 'node:assert/strict';
import test from 'node:test';
import {createMarketStream, topics} from '../src/api/stream.mjs';

class FakeEventSource {
  static instances = [];
  constructor(url) {
    this.url = url; this.readyState = 0; this.closed = false; this.handlers = new Map();
    FakeEventSource.instances.push(this);
  }
  addEventListener(name, handler) { this.handlers.set(name, handler); }
  close() { this.closed = true; this.readyState = 2; }
  open() { this.readyState = 1; this.onopen?.(); }
  emit(name, data) { this.handlers.get(name)?.({data: typeof data === 'string' ? data : JSON.stringify(data)}); }
  fail(readyState) { this.readyState = readyState; this.onerror?.(); }
}

function setup(options = {}) {
  FakeEventSource.instances = [];
  const queue = [];
  const statuses = [];
  const stream = createMarketStream({
    EventSourceType: FakeEventSource, schedule: task => queue.push(task), onStatus: value => statuses.push(value), ...options,
  });
  const flush = () => { while (queue.length) queue.shift()(); };
  const last = () => FakeEventSource.instances.at(-1);
  return {stream, statuses, flush, last, all: () => FakeEventSource.instances};
}

test('토픽 이름은 서버와 같은 형식이다', () => {
  assert.equal(topics.price(1), 'price:1');
  assert.equal(topics.candles(2, '1m'), 'candles:2:1m');
});

test('같은 틱의 구독을 모아 한 번만 연결하고 토픽을 쿼리에 싣는다', () => {
  const {stream, flush, all, last} = setup();
  stream.start();
  stream.subscribePrice(2, () => {});
  stream.subscribePrice(1, () => {});
  stream.subscribeCandles(1, '1m', () => {});
  flush();
  assert.equal(all().length, 1);
  assert.equal(last().url, `/stream?topics=${encodeURIComponent('candles:1:1m,price:1,price:2')}`);
});

test('구독이 없으면 연결하지 않는다', () => {
  const {stream, flush, all} = setup();
  stream.start();
  flush();
  assert.equal(all().length, 0);
});

test('토픽 이름의 이벤트를 해당 구독자에게만 전달한다', () => {
  const {stream, flush, last} = setup();
  const prices = [], candles = [];
  stream.start();
  stream.subscribePrice(1, m => prices.push(m));
  stream.subscribeCandles(1, '1m', m => candles.push(m));
  flush();
  last().open();
  last().emit('price:1', {stockId: 1, price: 10});
  last().emit('candles:1:1m', {time: 60, close: 10});
  last().emit('price:1', 'not json');
  assert.deepEqual(prices, [{stockId: 1, price: 10}]);
  assert.deepEqual(candles, [{time: 60, close: 10}]);
});

test('같은 토픽의 구독자가 여럿이면 모두 받고 마지막이 빠져야 토픽이 사라진다', () => {
  const {stream, flush, all, last} = setup();
  const a = [], b = [];
  stream.start();
  const stopA = stream.subscribePrice(1, m => a.push(m));
  stream.subscribePrice(1, m => b.push(m));
  flush();
  last().open();
  stopA();
  flush();
  assert.equal(all().length, 1, '아직 구독자가 남아 있어 다시 연결하지 않는다');
  last().emit('price:1', {price: 1});
  assert.deepEqual(a, []);
  assert.deepEqual(b, [{price: 1}]);
});

test('봉 간격을 바꾸면 한 번만 다시 연결하고 이전 연결을 닫는다', () => {
  const {stream, flush, all} = setup();
  stream.start();
  const stop = stream.subscribeCandles(1, '1m', () => {});
  stream.subscribePrice(1, () => {});
  flush();
  const first = all()[0];
  first.open();
  stop();
  stream.subscribeCandles(1, '10m', () => {});
  flush();
  assert.equal(all().length, 2);
  assert.equal(first.closed, true);
  assert.match(all()[1].url, /candles%3A1%3A10m/);
});

test('토픽이 그대로면 다시 연결하지 않는다', () => {
  const {stream, flush, all} = setup();
  stream.start();
  const stop = stream.subscribePrice(1, () => {});
  flush();
  all()[0].open();
  stop();
  stream.subscribePrice(1, () => {});
  flush();
  assert.equal(all().length, 1);
});

test('첫 연결과 끊겼다 복구된 연결에서만 onConnect를 부르고 토픽 변경에서는 부르지 않는다', () => {
  const {stream, flush, all, statuses} = setup();
  let calls = 0;
  stream.onConnect(() => { calls += 1; });
  stream.start();
  stream.subscribePrice(1, () => {});
  flush();
  all()[0].open();
  assert.equal(calls, 1);
  assert.equal(stream.connected, true);

  stream.subscribePrice(2, () => {});
  flush();
  all()[1].open();
  assert.equal(calls, 1, '토픽 변경으로 다시 연결한 것은 복구가 아니다');

  all()[1].fail(0); // 브라우저가 스스로 다시 연결하는 중
  assert.equal(stream.connected, false);
  all()[1].open();
  assert.equal(calls, 2);
  assert.deepEqual(statuses, [true, false, true]);
});

test('서버가 거절해 연결이 닫히면 일정 시간 뒤 다시 시도한다', async () => {
  const {stream, flush, all} = setup({retryMs: 5});
  stream.start();
  stream.subscribePrice(1, () => {});
  flush();
  all()[0].fail(2);
  assert.equal(all()[0].closed, true);
  await new Promise(resolve => setTimeout(resolve, 30));
  assert.equal(all().length, 2);
  stream.stop();
});

test('stop은 연결을 닫고 이후 구독 변경으로 다시 연결하지 않는다', () => {
  const {stream, flush, all} = setup();
  stream.start();
  stream.subscribePrice(1, () => {});
  flush();
  all()[0].open();
  stream.stop();
  assert.equal(all()[0].closed, true);
  assert.equal(stream.connected, false);
  stream.subscribePrice(2, () => {});
  flush();
  assert.equal(all().length, 1);
});

test('이미 닫은 연결의 늦은 이벤트는 무시한다', () => {
  const {stream, flush, all} = setup();
  const seen = [];
  stream.start();
  const stop = stream.subscribePrice(1, m => seen.push(m));
  flush();
  const old = all()[0];
  old.open();
  stop();
  stream.subscribePrice(2, () => {});
  flush();
  old.onerror?.();
  assert.equal(stream.connected, true, '닫은 연결의 오류가 새 연결의 상태를 바꾸지 않는다');
  assert.deepEqual(seen, []);
});
