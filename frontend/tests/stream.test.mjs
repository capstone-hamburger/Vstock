import assert from 'node:assert/strict';
import test from 'node:test';
import {createMarketStream, createOrderStream, topics} from '../src/api/stream.mjs';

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
  assert.equal(topics.orderbook(3), 'orderbook:3');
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

function orderStreamSetup({tickets = ['t1', 't2', 't3'], ...options} = {}) {
  FakeEventSource.instances = [];
  const timers = [];
  const events = {orders: [], notifications: [], connects: 0, statuses: [], authErrors: []};
  const queue = [...tickets];
  const stream = createOrderStream({
    userId: 7, EventSourceType: FakeEventSource, retryMs: 1000,
    fetchTicket: async () => { const next = queue.shift(); if (next instanceof Error) throw next; return next; },
    onOrder: order => events.orders.push(order), onNotification: item => events.notifications.push(item), onConnect: () => events.connects++,
    onStatus: value => events.statuses.push(value), onAuthError: error => events.authErrors.push(error),
    setTimer: (fn, ms) => { timers.push({fn, ms}); return timers.length; }, clearTimer: () => {},
    ...options,
  });
  const tick = () => new Promise(resolve => setImmediate(resolve));
  return {stream, events, timers, tick, last: () => FakeEventSource.instances.at(-1), all: () => FakeEventSource.instances};
}

test('주문 알림은 티켓을 받아 /stream?ticket=으로 연결하고 내 토픽만 받는다', async () => {
  const {stream, events, tick, last} = orderStreamSetup();
  stream.start();
  await tick();
  assert.equal(last().url, '/stream?ticket=t1');
  last().open();
  assert.equal(events.connects, 1);
  assert.deepEqual(events.statuses, [true]);
  last().emit('orders:7', {orderId: 3, status: 'CANCELED'});
  last().emit('orders:8', {orderId: 4});
  last().emit('orders:7', 'not json');
  assert.deepEqual(events.orders, [{orderId: 3, status: 'CANCELED'}]);
});

test('같은 연결로 내 알림도 받는다', async () => {
  const {stream, events, tick, last} = orderStreamSetup();
  stream.start();
  await tick();
  last().open();
  last().emit('notifications:7', {notificationId: 1, type: 'NEWS'});
  last().emit('notifications:8', {notificationId: 2, type: 'NEWS'});
  last().emit('notifications:7', 'not json');
  assert.deepEqual(events.notifications, [{notificationId: 1, type: 'NEWS'}]);
  assert.deepEqual(events.orders, []);
});

test('끊기면 바로 닫고 새 티켓으로 다시 연결하며 다시 연결될 때도 onConnect를 부른다', async () => {
  const {stream, events, timers, tick, last, all} = orderStreamSetup();
  stream.start();
  await tick();
  last().open();
  const first = last();
  first.fail(0);
  assert.equal(first.closed, true);
  assert.deepEqual(events.statuses, [true, false]);
  assert.equal(timers.length, 1);
  timers[0].fn();
  await tick();
  assert.equal(all().length, 2);
  assert.equal(last().url, '/stream?ticket=t2');
  last().open();
  assert.equal(events.connects, 2);
});

test('티켓 요청이 401이면 다시 시도하지 않고 알린다', async () => {
  const lost = Object.assign(new Error('expired'), {status: 401});
  const {stream, events, timers, tick, all} = orderStreamSetup({tickets: [lost]});
  stream.start();
  await tick();
  assert.equal(events.authErrors.length, 1);
  assert.equal(timers.length, 0);
  assert.equal(all().length, 0);
});

test('티켓 요청이 일시적으로 실패하면 간격을 늘려 다시 시도한다', async () => {
  const down = Object.assign(new Error('down'), {status: 503});
  const {stream, timers, tick, last} = orderStreamSetup({tickets: [down, down, 't3']});
  stream.start();
  await tick();
  timers[0].fn();
  await tick();
  assert.deepEqual(timers.map(t => t.ms), [1000, 2000]);
  timers[1].fn();
  await tick();
  assert.equal(last().url, '/stream?ticket=t3');
});

test('멈추면 받던 티켓으로 연결하지 않는다', async () => {
  const {stream, tick, all} = orderStreamSetup();
  stream.start();
  stream.stop();
  await tick();
  assert.equal(all().length, 0);
});

test('호가 토픽을 구독한다', () => {
  const {stream, flush, last} = setup();
  const books = [];
  stream.start();
  stream.subscribeOrderbook(1, book => books.push(book));
  flush();
  assert.equal(last().url, `/stream?topics=${encodeURIComponent('orderbook:1')}`);
  last().emit('orderbook:1', {stockId: 1, asks: [], bids: []});
  assert.equal(books.length, 1);
});
