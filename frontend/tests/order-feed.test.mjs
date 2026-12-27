import test from 'node:test';
import assert from 'node:assert/strict';
import {appendPage, createOrderFeed, findCancelTarget, mergeFirstPage, verifyCancellation} from '../src/lib/order-feed.mjs';
import {ApiError} from '../src/api/client.mjs';
import {isOpen} from '../src/lib/orders.mjs';

const o = (id, status = 'PENDING') => ({id, status, quantity: 1, filled: 0, remaining: status === 'PENDING' ? 1 : 0});
const ids = list => list.map(order => order.id);

/** 시간과 타이머를 손으로 움직이는 시계. */
function fakeClock() {
  let time = 0, seq = 0;
  const timers = new Map();
  return {
    now: () => time,
    setTimer: (fn, ms) => { timers.set(++seq, {fn, at: time + ms}); return seq; },
    clearTimer: id => timers.delete(id),
    pending: () => timers.size,
    advance(ms) {
      time += ms;
      for (const [id, timer] of [...timers]) if (timer.at <= time) { timers.delete(id); timer.fn(); }
    },
  };
}

/** load 호출을 기록하고, 테스트가 응답 시점을 정한다. */
function deferredLoader() {
  const calls = [];
  const load = query => new Promise((resolve, reject) => calls.push({query, resolve, reject}));
  return {load, calls};
}

const flush = () => new Promise(resolve => setImmediate(resolve));

function pagedLoader(orders) {
  const calls = [];
  const load = async ({cursor, size = 20}) => {
    calls.push({cursor, size});
    const rows = orders.filter(order => cursor == null || order.id < cursor);
    return {orders: rows.slice(0, size), nextCursor: rows.length > size ? rows[size - 1].id : null};
  };
  return {load, calls};
}

test('탭을 떠난 동안 주문 21건이 추가되면 새 커서로 더보기해 중간 주문도 받는다', async () => {
  const orders = [o(2), o(1)];
  const {load} = pagedLoader(orders);
  const feed = createOrderFeed({load});
  await feed.start();
  for (let id = 3; id <= 23; id++) orders.unshift(o(id));
  await feed.resume();
  assert.equal(feed.state.nextCursor, 4);
  await feed.loadMore();
  assert.deepEqual(ids(feed.state.orders), ids(orders));
});

test('첫 페이지 밖 주문의 잔량·평균가·취소 가능 여부를 갱신하고 종결 후에는 추가 요청을 멈춘다', async () => {
  const orders = Array.from({length: 21}, (_, i) => o(21 - i));
  const {load, calls} = pagedLoader(orders);
  const feed = createOrderFeed({load});
  await feed.start();
  await feed.loadMore();
  orders[20] = {...o(1), quantity: 5, filled: 2, remaining: 3, averagePrice: 1000, cancelable: false};
  await feed.resume();
  assert.deepEqual(feed.state.orders.at(-1), orders[20]);
  orders[20] = {...o(1, 'COMPLETE'), quantity: 5, filled: 5, averagePrice: 1100, cancelable: false};
  await feed.resume();
  assert.deepEqual(feed.state.orders.at(-1), orders[20]);
  const count = calls.length;
  await feed.resume();
  assert.equal(calls.length, count + 1);
});

test('미체결이 여러 구간에 걸쳐도 한 번에 최대 100건씩 한 구간만 추가 조회한다', async () => {
  const orders = Array.from({length: 121}, (_, i) => o(121 - i));
  const {load, calls} = pagedLoader(orders);
  const feed = createOrderFeed({load});
  await feed.start();
  while (feed.state.nextCursor != null) await feed.loadMore();
  calls.length = 0;
  await feed.resume();
  orders.pop();
  await feed.resume();
  assert.deepEqual(calls, [{cursor: null, size: 20}, {cursor: 102, size: 100}, {cursor: null, size: 20}, {cursor: 2, size: 1}]);
  assert.deepEqual(ids(feed.state.orders), ids(orders));
});

test('미체결에서 사라진 주문은 전체에 남아 있어도 취소 확인창에서 사용하지 않는다', () => {
  const open = {loaded: true, orders: [o(4)], nextCursor: null};
  const all = {orders: [o(2)]};
  assert.equal(findCancelTarget(2, open, all), undefined);
  assert.equal(findCancelTarget(2, {...open, nextCursor: 4}, all), all.orders[0], '아직 조회하지 않은 범위');
});

test('취소 확인 시 대상 주문을 다시 받아 누락·종결·취소 불가·잔량 변경을 차단한다', async () => {
  const order = {...o(3), quantity: 2, remaining: 2};
  const {load, calls} = pagedLoader([o(4), order]);
  await verifyCancellation(order, load);
  assert.deepEqual(calls, [{cursor: 4, size: 1}]);
  for (const latest of [o(2), o(3, 'COMPLETE'), {...order, cancelable: false}]) {
    await assert.rejects(verifyCancellation(order, pagedLoader([latest]).load), /취소할 수 없어요/);
  }
  await assert.rejects(verifyCancellation(order, pagedLoader([o(3)]).load), /잔량/);
});

test('재조회 전 커서의 더보기 응답이 늦게 와도 끝난 미체결 주문을 되살리지 않는다', async () => {
  const {load, calls} = deferredLoader();
  const feed = createOrderFeed({load});
  const start = feed.start();
  calls[0].resolve({orders: [o(4), o(3)], nextCursor: 3});
  await start;
  const more = feed.loadMore();
  const refresh = feed.resume();
  calls[2].resolve({orders: [o(4)], nextCursor: null});
  await refresh;
  calls[1].resolve({orders: [o(2), o(1)], nextCursor: null});
  await more;
  assert.deepEqual(ids(feed.state.orders), [4]);
  assert.equal(feed.state.nextCursor, null);
  assert.equal(feed.state.loadingMore, false);
});

test('응답이 뒤집혀도 다음 페이지가 남아 있으면 더보기를 새 커서로 한 번 다시 시도한다', async () => {
  const {load, calls} = deferredLoader();
  const feed = createOrderFeed({load});
  const start = feed.start();
  calls[0].resolve({orders: [o(4), o(3)], nextCursor: 3});
  await start;
  const more = feed.loadMore();
  const refresh = feed.resume();
  calls[2].resolve({orders: [o(7), o(6)], nextCursor: 6});
  await refresh;
  calls[1].resolve({orders: [o(2), o(1)], nextCursor: null});
  await flush();
  assert.deepEqual(calls[3].query, {cursor: 6});
  calls[3].resolve({orders: [o(5), o(4)], nextCursor: 4});
  await more;
  assert.deepEqual(ids(feed.state.orders), [7, 6, 5, 4]);
  assert.equal(feed.state.nextCursor, 4);
  assert.equal(feed.state.loadingMore, false);
});

test('빈 목록도 재조회 실패 시 오류를 표시하고 복구되면 지운다', async () => {
  const {load, calls} = deferredLoader();
  const feed = createOrderFeed({load});
  const start = feed.start();
  calls[0].resolve({orders: [], nextCursor: null});
  await start;
  const refresh = feed.resume();
  calls[1].reject(new Error('갱신 실패'));
  await refresh;
  assert.equal(feed.state.status, 'error');
  assert.equal(feed.state.error, '갱신 실패');
  const retry = feed.resume();
  calls[2].resolve({orders: [], nextCursor: null});
  await retry;
  assert.equal(feed.state.status, 'ready');
  assert.equal(feed.state.error, '');
});

test('첫 페이지 재조회는 더보기로 불러온 오래된 주문과 커서를 유지한다', () => {
  const current = {loaded: true, orders: [o(5), o(4), o(3), o(2), o(1)], nextCursor: null};
  const merged = mergeFirstPage(current, {orders: [o(6), o(5)], nextCursor: 5});
  assert.deepEqual(ids(merged.orders), [6, 5, 4, 3, 2, 1]);
  assert.equal(merged.nextCursor, null, '이미 끝까지 불러왔으면 끝 상태를 유지');
  assert.deepEqual(mergeFirstPage({loaded: true, orders: [o(2), o(1)], nextCursor: null}, {orders: [o(3)], nextCursor: null}).orders.map(x => x.id), [3],
    '다음 페이지가 없으면 첫 페이지가 전부다');
  assert.deepEqual(mergeFirstPage({loaded: false, orders: [], nextCursor: null}, {orders: [o(9)], nextCursor: 9}), {orders: [o(9)], nextCursor: 9});
});

test('더보기는 이미 들어온 주문을 건너뛰고 뒤에 붙인다', () => {
  const next = appendPage({orders: [o(5), o(4)], nextCursor: 4}, {orders: [o(4), o(3)], nextCursor: 3});
  assert.deepEqual(ids(next.orders), [5, 4, 3]);
  assert.equal(next.nextCursor, 3);
});

test('재조회는 최소 2초 간격을 지키고 그사이 요청은 한 번으로 합친다', async () => {
  const clock = fakeClock(), {load, calls} = deferredLoader();
  const feed = createOrderFeed({load, ...clock});
  feed.start();
  assert.equal(calls.length, 1);
  calls[0].resolve({orders: [o(1)], nextCursor: null});
  await flush();
  assert.deepEqual(ids(feed.state.orders), [1]);

  clock.advance(500);
  feed.refresh(); feed.refresh(); feed.refresh();
  assert.equal(calls.length, 1, '2초 전에는 보내지 않는다');
  assert.equal(clock.pending(), 1, '예약은 하나만');
  clock.advance(1499);
  assert.equal(calls.length, 1);
  clock.advance(1);
  assert.equal(calls.length, 2, '간격이 지나면 한 번 보낸다');
  assert.deepEqual(calls[1].query, {cursor: null});
});

test('진행 중인 요청이 있으면 끝난 뒤 한 번만 다시 보내고, 주문·취소 직후(force)는 간격을 기다리지 않는다', async () => {
  const clock = fakeClock(), {load, calls} = deferredLoader();
  const feed = createOrderFeed({load, ...clock});
  feed.start();
  feed.refresh({force: true}); feed.refresh({force: true}); feed.refresh();
  assert.equal(calls.length, 1, '진행 중에는 새로 보내지 않는다');
  calls[0].resolve({orders: [o(1)], nextCursor: null});
  await flush();
  assert.equal(calls.length, 2, '끝난 뒤 한 번 더 받는다(force라 바로)');
  calls[1].resolve({orders: [o(2), o(1)], nextCursor: null});
  await flush();
  assert.equal(calls.length, 2, '합친 요청은 한 번만');
  assert.deepEqual(ids(feed.state.orders), [2, 1]);
});

test('화면이 숨겨진 동안은 요청하지 않고, 탭에 돌아오면 간격을 기다리지 않고 바로 받는다', async () => {
  const clock = fakeClock(), {load, calls} = deferredLoader();
  let hidden = false;
  const feed = createOrderFeed({load, ...clock, isPaused: () => hidden});
  feed.start();
  calls[0].resolve({orders: [], nextCursor: null});
  await flush();
  hidden = true;
  clock.advance(5000);
  feed.refresh(); feed.refresh({force: true});
  assert.equal(calls.length, 1);
  assert.equal(clock.pending(), 0, '숨겨진 동안 예약도 하지 않는다');
  hidden = false;
  clock.advance(100);
  feed.resume();
  assert.equal(calls.length, 2, '숨겨진 동안 바뀐 주문(다른 기기 주문 등)을 바로 받는다');
  calls[1].resolve({orders: [], nextCursor: null});
  await flush();
  feed.resume();
  assert.equal(calls.length, 3, '방금 받았어도 탭에 돌아오면 다시 받는다');
});

test('서버에 API가 없으면(404) 준비 중 상태가 되고, 세션 오류는 로그인 화면으로 넘긴다', async () => {
  const clock = fakeClock();
  const missing = createOrderFeed({load: async () => { throw new ApiError('대상을 찾지 못했어요.', 404); }, ...clock});
  missing.start();
  await flush();
  assert.equal(missing.state.status, 'unavailable');

  const lost = [];
  const expired = createOrderFeed({load: async () => { throw new ApiError('로그인이 필요해요.', 401); }, onSessionLost: error => lost.push(error.status), ...clock});
  expired.start();
  await flush();
  assert.deepEqual(lost, [401]);

  const broken = createOrderFeed({load: async () => { throw new ApiError('요청을 처리하지 못했어요. (500)', 500); }, ...clock});
  broken.start();
  await flush();
  assert.equal(broken.state.status, 'error');
  assert.equal(broken.state.error, '요청을 처리하지 못했어요. (500)');
});

test('더보기는 커서로 다음 페이지를 받고, 주문·취소 응답은 다음 재조회 전에 바로 반영한다', async () => {
  const clock = fakeClock(), {load, calls} = deferredLoader();
  const feed = createOrderFeed({load, keep: order => order.status === 'PENDING', ...clock});
  feed.start();
  calls[0].resolve({orders: [o(9), o(8)], nextCursor: 8});
  await flush();
  const more = feed.loadMore();
  feed.loadMore();
  assert.equal(calls.length, 2, '불러오는 중에는 중복 요청하지 않는다');
  assert.deepEqual(calls[1].query, {cursor: 8});
  calls[1].resolve({orders: [o(7)], nextCursor: null});
  await more;
  assert.deepEqual(ids(feed.state.orders), [9, 8, 7]);
  assert.equal(feed.state.nextCursor, null);

  feed.apply(o(10));
  assert.deepEqual(ids(feed.state.orders), [10, 9, 8, 7]);
  feed.apply(o(8, 'CANCELED'));
  assert.deepEqual(ids(feed.state.orders), [10, 9, 7], '미체결 목록에서는 끝난 주문을 뺀다');
});

test('취소 응답이 PENDING(확인 중)이면 미체결 목록에 남기고, 재조회에서 CANCELED가 되면 반영한다', async () => {
  const server = [o(6), o(5)];
  const load = status => async ({cursor}) => {
    const rows = server.filter(order => (status == null || order.status === status) && (cursor == null || order.id < cursor));
    return {orders: rows, nextCursor: null};
  };
  const open = createOrderFeed({load: load('PENDING'), keep: isOpen});
  const all = createOrderFeed({load: load()});
  await open.start(); await all.start();

  // 취소 요청은 접수됐지만 엔진 결과가 아직 없어 서버가 PENDING을 돌려준 경우
  const accepted = o(5);
  open.apply(accepted); all.apply(accepted);
  await open.refresh({force: true}); await all.refresh({force: true});
  assert.deepEqual(ids(open.state.orders), [6, 5], '확인 중인 주문은 미체결 목록에 남는다');
  assert.equal(all.state.orders.find(order => order.id === 5).status, 'PENDING');

  server[1] = o(5, 'CANCELED');
  await open.refresh({force: true}); await all.refresh({force: true});
  assert.deepEqual(ids(open.state.orders), [6], '취소가 확정되면 미체결 목록에서 빠진다');
  assert.equal(all.state.orders.find(order => order.id === 5).status, 'CANCELED');
});

test('멈춘 뒤 도착한 응답과 예약은 버린다', async () => {
  const clock = fakeClock(), {load, calls} = deferredLoader();
  const changes = [];
  const feed = createOrderFeed({load, ...clock, onChange: state => changes.push(state)});
  feed.start();
  calls[0].resolve({orders: [], nextCursor: null});
  await flush();
  feed.refresh();
  feed.stop();
  assert.equal(clock.pending(), 0);
  const seen = changes.length;
  clock.advance(5000);
  assert.equal(calls.length, 1);
  assert.equal(changes.length, seen);
});

test('알림으로 받은 주문은 받은 범위 안에서만 반영한다', async () => {
  const {load, calls} = deferredLoader();
  const feed = createOrderFeed({load, minIntervalMs: 0});
  assert.equal(feed.applyEvent(o(30)), false); // 첫 페이지 전
  feed.start();
  calls[0].resolve({orders: [o(30), o(25), o(20)], nextCursor: 20});
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(feed.applyEvent(o(31)), true);
  assert.equal(feed.applyEvent(o(25, 'CANCELED')), true);
  assert.equal(feed.applyEvent(o(10)), false); // 아직 받지 않은 페이지
  assert.deepEqual(ids(feed.state.orders), [31, 30, 25, 20]);
  assert.equal(feed.state.orders.find(order => order.id === 25).status, 'CANCELED');
  feed.stop();
});
