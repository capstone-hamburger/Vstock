import test from 'node:test';
import assert from 'node:assert/strict';
import {createApiClient} from '../src/api/client.mjs';
import {createVstockApi, dailyStats, toOrder, toStock} from '../src/api/vstock.mjs';
import {cancelResultMessage, loadPendingOrder, savePendingOrder} from '../src/lib/orders.mjs';
import {createSessionSync, randomId} from '../src/lib/session.mjs';

const account = {userId: 1, email: 'a@b.c'};
const otherAccount = {userId: 2, email: 'b@b.c'};
const intent = {order: {stockId: 1, side: 'buy', quantity: 3, price: 100}, key: 'intent-1'};
const placedOrder = {orderId: 7, userId: 1, stockId: 1, type: 'BUY', status: 'PENDING', quantity: 3, filledQuantity: 0, price: 100};
const csrf = (token, session) => ({body: {token, headerName: 'X-CSRF-TOKEN', ...session}});

function fakeServer(routes) {
  const calls = [];
  const fetcher = async (path, init) => {
    calls.push({path, ...init});
    const handler = routes[`${init.method} ${path.split('?')[0]}`];
    const {status = 200, body} = handler ? handler(init, calls) : {status: 404};
    return {status, ok: status >= 200 && status < 300, text: async () => body === undefined ? '' : JSON.stringify(body)};
  };
  return {fetcher, calls};
}

test('로그인은 CSRF 토큰을 받아 URL 인코딩 폼으로 보내고, 성공 후 토큰을 다시 받는다', async () => {
  let token = 0;
  const {fetcher, calls} = fakeServer({
    'GET /auth/csrf': () => csrf(`t${++token}`, token === 1 ? {userId: null, email: null} : account),
    'POST /auth/login': () => ({status: 204}),
    'POST /orders': () => ({status: 201, body: placedOrder}),
  });
  const api = createVstockApi(createApiClient({fetcher}));
  await api.login('a@b.c', 'p&w=1');
  const login = calls.find(c => c.path === '/auth/login');
  assert.equal(login.headers['Content-Type'], 'application/x-www-form-urlencoded');
  assert.equal(login.headers['X-CSRF-TOKEN'], 't1');
  assert.equal(login.body, 'email=a%40b.c&password=p%26w%3D1');
  const session = await api.fetchSession({email: 'A@b.c'});
  assert.deepEqual(session, account);
  const order = await api.createOrder(intent, session);
  assert.equal(calls.at(-1).headers['X-CSRF-TOKEN'], 't2', '로그인 뒤에는 새 토큰을 써야 한다');
  assert.equal(calls.at(-1).headers['X-Expected-User-Id'], '1');
  assert.equal(calls.at(-1).headers['Idempotency-Key'], intent.key);
  assert.deepEqual(JSON.parse(calls.at(-1).body), {stockId: 1, type: 'BUY', quantity: 3, price: 100});
  assert.equal(order.id, 7);
  assert.equal(order.remaining, 3);
});

test('같은 회원의 주문 취소는 403 후 CSRF 토큰을 한 번 갱신한다', async () => {
  let token = 0, attempts = 0;
  const {fetcher, calls} = fakeServer({
    'GET /auth/csrf': () => csrf(`t${++token}`, account),
    'DELETE /orders/5': init => (++attempts === 1 ? {status: 403} : {status: 200, body: {orderId: 5, userId: 1, stockId: 1, type: 'SELL', status: 'CANCELED', quantity: 2, filledQuantity: 1, price: 9, createdAt: null}}),
  });
  const api = createVstockApi(createApiClient({fetcher}));
  const order = await api.cancelOrder(5, account);
  assert.deepEqual(calls.filter(({method}) => method === 'DELETE').map(({headers}) => [
    headers['X-CSRF-TOKEN'], headers['X-Expected-User-Id'],
  ]), [['t1', '1'], ['t2', '1']]);
  assert.equal(order.status, 'CANCELED');
  assert.equal(order.side, 'sell');
});

test('주문 취소 200은 응답 상태가 CANCELED일 때만 취소 완료로 안내한다', async () => {
  for (const [status, message] of [
    ['CANCELED', '취소 완료'],
    ['PENDING', '취소 요청 접수, 확인 중'],
    ['COMPLETE', '이미 체결 완료'],
    ['UNKNOWN', '취소 결과를 확인하지 못했어요.'],
  ]) {
    const {fetcher} = fakeServer({
      'GET /auth/csrf': () => csrf('t', account),
      'DELETE /orders/7': () => ({body: {...placedOrder, status, filledQuantity: status === 'COMPLETE' ? 3 : 1}}),
    });
    const api = createVstockApi(createApiClient({fetcher}));
    assert.equal(cancelResultMessage(await api.cancelOrder(7, account)), `주문 #7 · ${message}`);
  }
});

test('주문 취소 409와 503은 서버 안내를 유지하고 메시지가 없으면 중립적으로 안내한다', async () => {
  for (const [status, message, expected] of [
    [409, '엔진 접수 또는 취소 처리가 아직 끝나지 않은 주문입니다.'],
    [503, '체결 엔진에 연결되지 않았습니다.'],
    [409, undefined, '지금 처리할 수 없는 요청이에요.'],
    [503, undefined, '요청을 처리하지 못했어요. (503)'],
  ]) {
    const {fetcher} = fakeServer({
      'GET /auth/csrf': () => csrf('t', account),
      'DELETE /orders/7': () => ({status, body: {message}}),
    });
    const api = createVstockApi(createApiClient({fetcher}));
    await assert.rejects(api.cancelOrder(7, account), {status, message: expected ?? message});
  }
});

test('다른 탭이 계정을 바꿔 403이 오면 갱신된 회원으로 주문을 다시 보내지 않는다', async () => {
  let cookieOwner = account;
  const {fetcher, calls} = fakeServer({
    'GET /auth/csrf': () => csrf(`t${cookieOwner.userId}`, cookieOwner),
    'POST /orders': init => ({status: init.headers['X-CSRF-TOKEN'] === `t${cookieOwner.userId}` ? 201 : 403, body: placedOrder}),
  });
  const api = createVstockApi(createApiClient({fetcher}));
  const session = await api.fetchSession(account);
  cookieOwner = otherAccount;

  await assert.rejects(api.createOrder(intent, session), {code: 'USER_MISMATCH'});
  assert.deepEqual(calls.map(({method, path}) => `${method} ${path}`), ['GET /auth/csrf', 'POST /orders', 'GET /auth/csrf']);
  await assert.rejects(api.fetchSession(account), {code: 'USER_MISMATCH'});
});

test('다른 탭의 로그인·로그아웃 신호가 먼저 오거나 이벤트가 늦어도 기존 세션을 사용할 수 없다', async () => {
  const tab = new EventTarget();
  const otherTab = new EventTarget();
  const values = new Map();
  const localStorage = {setItem: (key, value) => values.set(key, value), getItem: key => values.get(key) ?? null};
  tab.localStorage = otherTab.localStorage = localStorage;
  const current = createSessionSync(tab), other = createSessionSync(otherTab);
  const session = {...account, revision: current.announce()};
  const isCurrentSession = saved => saved.revision === current.revision();
  const {fetcher, calls} = fakeServer({'GET /auth/csrf': () => csrf('t1', account)});
  const api = createVstockApi(createApiClient({fetcher, isCurrentSession}));
  let signedOut = false;
  const unsubscribe = current.subscribe(() => { signedOut = !isCurrentSession(session); });

  await api.fetchSession(session);
  const revision = other.announce();
  await assert.rejects(api.createOrder(intent, session), {code: 'USER_MISMATCH'});
  assert.equal(calls.length, 1);
  assert.equal(signedOut, false);
  const event = new Event('storage');
  event.key = [...values.keys()][0];
  event.newValue = revision;
  tab.dispatchEvent(event);
  assert.equal(signedOut, true);
  unsubscribe();
});

test('회원 불일치 409는 잔고 부족으로 표시하지 않는다', async () => {
  const {fetcher} = fakeServer({
    'GET /auth/csrf': () => csrf('t1', account),
    'POST /orders': () => ({status: 409, body: {code: 'USER_MISMATCH'}}),
  });
  const api = createVstockApi(createApiClient({fetcher}));
  await assert.rejects(api.createOrder(intent, account), {code: 'USER_MISMATCH', message: '로그인 세션이 바뀌었어요. 다시 로그인해 주세요.'});
});

test('회원 필드가 없는 토큰이나 이메일만으로 주문을 보내지 않는다', async () => {
  const {fetcher, calls} = fakeServer({
    'GET /auth/csrf': () => csrf('legacy'),
  });
  const api = createVstockApi(createApiClient({fetcher}));
  const saved = {email: account.email};
  await assert.rejects(api.fetchSession(saved), {message: '서버에서 로그인 계정을 확인하지 못했어요.'});
  await assert.rejects(api.createOrder(intent, saved), {code: 'USER_MISMATCH'});
  await assert.rejects(api.createOrder(intent, account), {message: '서버에서 로그인 계정을 확인하지 못했어요.'});
  await assert.rejects(api.createOrder({...intent, key: ''}, account), {message: '주문 재시도 키를 확인하지 못했어요.'});
  assert.deepEqual(calls.map(({method, path}) => `${method} ${path}`), ['GET /auth/csrf', 'GET /auth/csrf']);
});

test('CSRF 갱신 결과가 비로그인이면 주문을 재전송하지 않는다', async () => {
  let token = 0;
  const {fetcher, calls} = fakeServer({
    'GET /auth/csrf': () => csrf(`t${++token}`, token === 1 ? account : {userId: null, email: null}),
    'POST /orders': () => ({status: 403}),
  });
  const api = createVstockApi(createApiClient({fetcher}));
  await assert.rejects(api.createOrder(intent, account), {status: 401});
  assert.deepEqual(calls.map(({method, path}) => `${method} ${path}`), ['GET /auth/csrf', 'POST /orders', 'GET /auth/csrf']);
});

test('403 이후 토큰 갱신에 실패하면 주문 자체가 거절된 것으로 처리하지 않는다', async () => {
  let lookups = 0;
  const {fetcher, calls} = fakeServer({
    'GET /auth/csrf': () => ++lookups === 2 ? {status: 404} : csrf(`t${lookups}`, account),
    'POST /orders': init => init.headers['X-CSRF-TOKEN'] === 't1' ? {status: 403} : {status: 201, body: placedOrder},
  });
  const api = createVstockApi(createApiClient({fetcher}));
  await assert.rejects(api.createOrder(intent, account), {status: 0});
  assert.equal((await api.createOrder(intent, account)).id, 7);
  const orders = calls.filter(({method}) => method === 'POST');
  assert.equal(orders.length, 2);
  assert.equal(orders[0].body, orders[1].body);
  assert.deepEqual(orders.map(({headers}) => headers['Idempotency-Key']), [intent.key, intent.key]);
});

test('주문 전송 뒤 타임아웃, 서버 오류, 회원이 다른 응답은 접수 여부를 확정하지 않는다', async () => {
  let response;
  const {fetcher} = fakeServer({
    'GET /auth/csrf': () => csrf('t1', account),
    'POST /orders': () => response,
  });
  const api = createVstockApi(createApiClient({fetcher}));
  for (const result of [
    {status: 408},
    {status: 503},
    {status: 503, body: {message: 'Service Unavailable'}},
    {status: 201, body: {...placedOrder, userId: otherAccount.userId}},
  ]) {
    response = result;
    await assert.rejects(api.createOrder(intent, account), {code: 'ORDER_RESULT_UNKNOWN'});
  }
});

test('백엔드가 엔진 미연결로 확정한 503은 주문 실패를 표시한다', async () => {
  const message = '체결 엔진에 연결되지 않았습니다.';
  const {fetcher} = fakeServer({
    'GET /auth/csrf': () => csrf('t1', account),
    'POST /orders': () => ({status: 503, body: {message}}),
  });
  const api = createVstockApi(createApiClient({fetcher}));
  await assert.rejects(api.createOrder(intent, account), {status: 503, message});
});

test('로그아웃은 회원을 확인하고 주문용 비교 헤더를 보내지 않는다', async () => {
  const {fetcher, calls} = fakeServer({
    'GET /auth/csrf': () => csrf('t1', account),
    'POST /auth/logout': () => ({status: 204}),
  });
  const api = createVstockApi(createApiClient({fetcher}));
  await api.logout(account);
  assert.equal(calls.at(-1).headers['X-Expected-User-Id'], undefined);
  assert.equal(calls.at(-1).headers['Idempotency-Key'], undefined);
  await assert.rejects(api.logout(otherAccount), {code: 'USER_MISMATCH'});
  assert.equal(calls.filter(({path}) => path === '/auth/logout').length, 1);
});

test('서버 저장 뒤 응답 본문이 끊기면 다시 열어도 같은 주문과 키로 결과를 확인한다', async () => {
  const saved = new Map();
  const storage = {getItem: key => saved.get(key), setItem: (key, value) => saved.set(key, value), removeItem: key => saved.delete(key)};
  const orders = new Map();
  const calls = [];
  const fetcher = async (_path, {method, headers, body}) => {
    if (method === 'GET') return Response.json(csrf('t1', account).body);
    const key = headers['Idempotency-Key'];
    calls.push({key, body});
    if (orders.has(key)) return Response.json(orders.get(key), {status: 201});
    orders.set(key, placedOrder);
    return {status: 201, ok: true, text: async () => { throw new Error('응답 연결 끊김'); }};
  };
  const placedIntent = {...intent, key: randomId()};
  savePendingOrder(storage, account, placedIntent);
  const api = createVstockApi(createApiClient({fetcher}));
  await assert.rejects(api.createOrder(placedIntent, account), {code: 'ORDER_RESULT_UNKNOWN', message: '처리 결과 확인 중'});
  assert.equal(loadPendingOrder(storage, otherAccount), null);

  const restoredApi = createVstockApi(createApiClient({fetcher}));
  const result = await restoredApi.createOrder(loadPendingOrder(storage, account), account);
  assert.equal(result.id, 7);
  assert.equal(orders.size, 1);
  assert.deepEqual(calls, [calls[0], calls[0]]);
  assert.equal(calls[1].key, placedIntent.key);
  savePendingOrder(storage, account, null);
  assert.equal(loadPendingOrder(storage, account), null);
});

test('같은 회원의 주문 POST가 403 후 재시도할 때도 멱등 키와 예상 회원을 유지한다', async () => {
  let token = 0, attempts = 0;
  const {fetcher, calls} = fakeServer({
    'GET /auth/csrf': () => csrf(`t${++token}`, account),
    'POST /orders': () => ++attempts === 1 ? {status: 403} : {status: 201, body: placedOrder},
  });
  const api = createVstockApi(createApiClient({fetcher}));
  await api.createOrder(intent, account);
  assert.deepEqual(calls.filter(call => call.method === 'POST').map(({headers}) => [
    headers['X-CSRF-TOKEN'], headers['Idempotency-Key'], headers['X-Expected-User-Id'],
  ]), [['t1', intent.key, '1'], ['t2', intent.key, '1']]);
});

test('주문 409와 로그인 401은 사용자 문구로 바꾼다', async () => {
  const {fetcher} = fakeServer({
    'GET /auth/csrf': (_init, calls) => csrf('t', calls.length === 1 ? {userId: null, email: null} : account),
    'POST /auth/login': () => ({status: 401}),
    'POST /orders': () => ({status: 409, body: {status: 409, error: 'Conflict'}}),
  });
  const api = createVstockApi(createApiClient({fetcher}));
  await assert.rejects(api.login('a@b.c', 'x'), {status: 401, message: '이메일 또는 비밀번호가 맞지 않아요.'});
  await assert.rejects(api.createOrder(intent, account), {status: 409, message: '주문 가능한 잔고가 부족해요.'});
});

test('종목 목록은 404가 나올 때까지 차례로 조회한다', async () => {
  const {fetcher} = fakeServer({
    'GET /stocks/1': () => ({body: {stockId: 1, name: '브이스톡', sector: 'IT', currentPrice: 10000}}),
    'GET /stocks/2': () => ({body: {stockId: 2, name: '메디', sector: 'MEDICAL', currentPrice: 5000}}),
  });
  const stocks = await createVstockApi(createApiClient({fetcher})).fetchStocks();
  assert.deepEqual(stocks.map(s => [s.id, s.sector]), [[1, 'IT'], [2, '의료']]);
});

test('일봉으로 전일 종가와 당일 통계를 계산한다 (KST 기준)', () => {
  const stock = toStock({stockId: 1, name: 'A', sector: 'IT', currentPrice: 110});
  const now = Date.parse('2026-12-01T05:00:00Z'); // KST 14:00
  const today = Date.parse('2026-12-01T00:00:00+09:00') / 1000, yesterday = today - 86400;
  const withToday = dailyStats(stock, [
    {time: yesterday, open: 90, high: 101, low: 88, close: 100, volume: 5},
    {time: today, open: 100, high: 112, low: 99, close: 110, volume: 7},
  ], now);
  assert.equal(withToday.previousClose, 100);
  assert.deepEqual(withToday.session, {traded: true, high: 112, low: 99, volume: 7});
  const noToday = dailyStats(stock, [{time: yesterday, open: 90, high: 101, low: 88, close: 100, volume: 5}], now);
  assert.equal(noToday.previousClose, 100);
  assert.equal(noToday.session.traded, false);
  assert.equal(dailyStats(stock, [], now).previousClose, 110);
});

test('주문 응답의 체결 수량으로 잔여 수량을 계산한다', () => {
  assert.equal(toOrder({orderId: 1, userId: 1, stockId: 1, type: 'BUY', status: 'PENDING', quantity: 10, filledQuantity: 4, price: 1}).remaining, 6);
});

const summary = {
  orderId: 12, stockId: 1, stockName: '브이스톡', type: 'BUY', status: 'PENDING', price: 10000,
  quantity: 10, filledQuantity: 4, remainingQuantity: 6, averageFilledPrice: 10000, cancelable: false, createdAt: '2026-12-08T00:06:12',
};

test('주문 목록은 필터·커서를 쿼리로 보내고 회원을 확인한 뒤 화면용 주문으로 바꾼다', async () => {
  const {fetcher, calls} = fakeServer({
    'GET /auth/csrf': () => csrf('t1', account),
    'GET /users/me/orders': () => ({body: {orders: [summary], nextCursor: 11}}),
  });
  const api = createVstockApi(createApiClient({fetcher}));
  const page = await api.fetchMyOrders({status: ['PENDING', 'REJECTED'], cursor: 20, size: 50}, account);
  const call = calls.at(-1);
  assert.equal(call.path, '/users/me/orders?size=50&status=PENDING%2CREJECTED&cursor=20');
  assert.equal(call.method, 'GET');
  assert.equal(call.headers['X-Expected-User-Id'], '1');
  assert.equal(call.headers['X-CSRF-TOKEN'], undefined, '조회에는 CSRF 토큰을 싣지 않는다');
  assert.equal(page.nextCursor, 11);
  assert.deepEqual(page.orders[0], {
    id: 12, userId: null, stockId: 1, stockName: '브이스톡', side: 'buy', status: 'PENDING', quantity: 10, filled: 4,
    remaining: 6, averagePrice: 10000, cancelable: false, price: 10000, createdAt: '2026-12-08T00:06:12',
  });
  assert.equal((await api.fetchMyOrders({}, account)).nextCursor, 11);
  assert.equal(calls.at(-1).path, '/users/me/orders?size=20');
  await assert.rejects(api.fetchMyOrders({status: 'OPEN'}, account), RangeError);
});

test('주문 목록은 로그인한 회원이 다르거나 비로그인이면 요청하지 않는다', async () => {
  let owner = otherAccount;
  const {fetcher, calls} = fakeServer({
    'GET /auth/csrf': () => csrf('t', owner),
    'GET /users/me/orders': () => ({body: {orders: [], nextCursor: null}}),
  });
  const api = createVstockApi(createApiClient({fetcher}));
  await assert.rejects(api.fetchMyOrders({}, account), {code: 'USER_MISMATCH'});
  api.clearCsrf(); owner = {userId: null, email: null};
  await assert.rejects(api.fetchMyOrders({}, account), {status: 401});
  assert.equal(calls.filter(c => c.path.startsWith('/users/me/orders')).length, 0);
});

test('주문 목록 응답이 온 사이 다른 탭에서 계정이 바뀌면 응답을 버린다', async () => {
  let current = true;
  const {fetcher} = fakeServer({
    'GET /auth/csrf': () => csrf('t', account),
    'GET /users/me/orders': () => { current = false; return {body: {orders: [summary], nextCursor: null}}; },
  });
  const api = createVstockApi(createApiClient({fetcher, isCurrentSession: () => current}));
  await assert.rejects(api.fetchMyOrders({}, account), {code: 'USER_MISMATCH'});
});

test('서버에 주문 목록 API가 없으면 404를 그대로 알리고, 형식이 다른 응답은 거절한다', async () => {
  let route = null;
  const {fetcher} = fakeServer({
    'GET /auth/csrf': () => csrf('t', account),
    'GET /users/me/orders': () => route,
  });
  const api = createVstockApi(createApiClient({fetcher}));
  route = {status: 404};
  await assert.rejects(api.fetchMyOrders({}, account), {status: 404});
  route = {body: {orders: [{...summary, orderId: 'x'}], nextCursor: null}};
  await assert.rejects(api.fetchMyOrders({}, account), /주문 내역 응답/);
});

test('주문별 체결 목록을 받아 시각·가격·수량으로 바꾼다', async () => {
  const {fetcher, calls} = fakeServer({
    'GET /auth/csrf': () => csrf('t', account),
    'GET /users/me/orders/12/trades': () => ({body: {orderId: 12, trades: [
      {tradeId: 301, price: 10250, quantity: 3, executedAt: '2026-12-08T09:01:02.120'},
      {tradeId: 302, price: 10260, quantity: 4, executedAt: '2026-12-08T09:01:02.120'},
    ]}}),
  });
  const api = createVstockApi(createApiClient({fetcher}));
  const trades = await api.fetchOrderTrades(12, account);
  assert.equal(calls.at(-1).headers['X-Expected-User-Id'], '1');
  assert.deepEqual(trades, [
    {id: 301, price: 10250, quantity: 3, executedAt: '2026-12-08T09:01:02.120'},
    {id: 302, price: 10260, quantity: 4, executedAt: '2026-12-08T09:01:02.120'},
  ]);
  await assert.rejects(api.fetchOrderTrades(13, account), {status: 404});
});

test('목록에 없는 값은 주문 응답 규칙으로 채운다 (끝난 주문 잔량 0, 평균가·취소 가능 여부 없음)', () => {
  const canceled = toOrder({orderId: 1, userId: 1, stockId: 1, type: 'SELL', status: 'CANCELED', quantity: 10, filledQuantity: 4, price: 1});
  assert.equal(canceled.remaining, 0);
  assert.equal(canceled.averagePrice, null);
  assert.equal(canceled.cancelable, null);
  assert.equal(toOrder({...summary, status: 'REJECTED', remainingQuantity: 0, averageFilledPrice: null}).averagePrice, null);
});
