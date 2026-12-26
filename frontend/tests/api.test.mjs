import test from 'node:test';
import assert from 'node:assert/strict';
import {createApiClient, createMemoryTokenStore, createStorageTokenStore, TOKEN_KEY} from '../src/api/client.mjs';
import {createVstockApi, dailyStats, toOrder, toStock} from '../src/api/vstock.mjs';
import {cancelResultMessage, loadPendingOrder, savePendingOrder} from '../src/lib/orders.mjs';
import {createSessionSync, randomId} from '../src/lib/session.mjs';

const account = {userId: 1, email: 'a@b.c'};
const otherAccount = {userId: 2, email: 'b@b.c'};
const intent = {order: {stockId: 1, side: 'buy', quantity: 3, price: 100}, key: 'intent-1'};
const placedOrder = {orderId: 7, userId: 1, stockId: 1, type: 'BUY', status: 'PENDING', quantity: 3, filledQuantity: 0, price: 100};
const tokenOf = (who, accessToken = `jwt-${who.userId}`) => ({accessToken, ...who, expiresAt: Number.MAX_SAFE_INTEGER});
const me = who => ({body: {...who, name: '회원', balance: 10_000_000, investment: 10_000_000}});
const loginResponse = (who, accessToken = `jwt-${who.userId}`) => ({body: {accessToken, tokenType: 'Bearer', expiresIn: 3600, ...who}});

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

/** account로 로그인해 둔 API. */
function signedInApi(fetcher, {tokenStore = createMemoryTokenStore(tokenOf(account)), ...options} = {}) {
  return createVstockApi(createApiClient({fetcher, tokenStore, ...options}));
}

test('로그인은 JSON으로 보내고 받은 토큰을 Bearer 헤더로 싣는다', async () => {
  const {fetcher, calls} = fakeServer({
    'POST /auth/login': () => loginResponse(account),
    'GET /users/me': () => me(account),
    'POST /orders': () => ({status: 201, body: placedOrder}),
  });
  const tokenStore = createMemoryTokenStore();
  const api = createVstockApi(createApiClient({fetcher, tokenStore, now: () => 1_000}));
  assert.deepEqual(await api.login('a@b.c', 'p&w=1'), account);
  const login = calls.find(c => c.path === '/auth/login');
  assert.equal(login.headers['Content-Type'], 'application/json');
  assert.equal(login.headers.Authorization, undefined);
  assert.deepEqual(JSON.parse(login.body), {email: 'a@b.c', password: 'p&w=1'});
  assert.deepEqual(tokenStore.get(), {accessToken: 'jwt-1', ...account, expiresAt: 1_000 + 3_600_000});

  const session = await api.fetchSession({email: 'A@b.c'});
  assert.deepEqual(session, account);
  assert.equal(calls.at(-1).headers.Authorization, 'Bearer jwt-1');
  const order = await api.createOrder(intent, session);
  assert.equal(calls.at(-1).headers.Authorization, 'Bearer jwt-1');
  assert.equal(calls.at(-1).headers['X-Expected-User-Id'], '1');
  assert.equal(calls.at(-1).headers['Idempotency-Key'], intent.key);
  assert.deepEqual(JSON.parse(calls.at(-1).body), {stockId: 1, type: 'BUY', quantity: 3, price: 100});
  assert.equal(order.id, 7);
  assert.equal(order.remaining, 3);
});

test('형식이 다른 로그인 응답은 토큰으로 저장하지 않는다', async () => {
  for (const body of [{}, {...loginResponse(account).body, tokenType: 'Basic'}, {...loginResponse(account).body, expiresIn: 0},
    {...loginResponse(account).body, userId: 'x'}]) {
    const {fetcher} = fakeServer({'POST /auth/login': () => ({body})});
    const tokenStore = createMemoryTokenStore();
    const api = createVstockApi(createApiClient({fetcher, tokenStore}));
    await assert.rejects(api.login('a@b.c', 'pw'), /로그인 응답을 읽지 못했어요/);
    assert.equal(tokenStore.get(), null);
  }
});

test('로그인 실패와 주문 409는 사용자 문구로 바꾼다', async () => {
  const {fetcher} = fakeServer({
    'POST /auth/login': () => ({status: 401}),
    'POST /orders': () => ({status: 409, body: {status: 409, error: 'Conflict'}}),
  });
  await assert.rejects(createVstockApi(createApiClient({fetcher})).login('a@b.c', 'x'),
    {status: 401, message: '이메일 또는 비밀번호가 맞지 않아요.'});
  await assert.rejects(signedInApi(fetcher).createOrder(intent, account), {status: 409, message: '주문 가능한 잔고가 부족해요.'});
});

test('회원가입은 JSON으로 보내고 중복·입력 오류를 안내한다', async () => {
  let route = {status: 201, body: {userId: 3, email: 'new@b.c', name: '새회원', balance: 10_000_000, investment: 10_000_000}};
  const {fetcher, calls} = fakeServer({'POST /users': () => route});
  const api = createVstockApi(createApiClient({fetcher}));
  assert.equal((await api.signup({email: 'new@b.c', password: 'password1', name: '새회원'})).userId, 3);
  assert.deepEqual(JSON.parse(calls.at(-1).body), {email: 'new@b.c', password: 'password1', name: '새회원'});
  assert.equal(calls.at(-1).headers.Authorization, undefined);
  route = {status: 409};
  await assert.rejects(api.signup({email: 'new@b.c', password: 'password1', name: '새회원'}), {status: 409, message: '이미 가입된 이메일이에요.'});
  route = {status: 400};
  await assert.rejects(api.signup({email: 'x', password: 'p', name: ''}), {status: 400, message: /입력값을 확인해 주세요/});
});

test('토큰이 401을 받으면 지우고, 만료된 토큰은 보내지 않는다', async () => {
  const {fetcher, calls} = fakeServer({'DELETE /orders/5': () => ({status: 401})});
  const tokenStore = createMemoryTokenStore(tokenOf(account));
  const api = signedInApi(fetcher, {tokenStore});
  await assert.rejects(api.cancelOrder(5, account), {status: 401});
  assert.equal(tokenStore.get(), null);
  await assert.rejects(api.cancelOrder(5, account), {status: 401});
  assert.equal(calls.length, 1, '토큰이 없으면 요청하지 않는다');

  const expired = createMemoryTokenStore({...tokenOf(account), expiresAt: 999});
  const expiredApi = signedInApi(fetcher, {tokenStore: expired, now: () => 1_000});
  await assert.rejects(expiredApi.createOrder(intent, account), {status: 401, message: '로그인이 필요해요.'});
  assert.equal(expired.get(), null);
  assert.equal(calls.length, 1);
});

test('401 응답 사이 다른 탭이 새로 로그인했으면 새 토큰은 지우지 않는다', async () => {
  const tokenStore = createMemoryTokenStore(tokenOf(account));
  const {fetcher} = fakeServer({'DELETE /orders/5': () => { tokenStore.set(tokenOf(otherAccount)); return {status: 401}; }});
  await assert.rejects(signedInApi(fetcher, {tokenStore}).cancelOrder(5, account), {status: 401});
  assert.equal(tokenStore.get().userId, otherAccount.userId);
});

test('주문 취소 200은 응답 상태가 CANCELED일 때만 취소 완료로 안내한다', async () => {
  for (const [status, message] of [
    ['CANCELED', '취소 완료'],
    ['PENDING', '취소 요청 접수, 확인 중'],
    ['COMPLETE', '이미 체결 완료'],
    ['UNKNOWN', '취소 결과를 확인하지 못했어요.'],
  ]) {
    const {fetcher, calls} = fakeServer({
      'DELETE /orders/7': () => ({body: {...placedOrder, status, filledQuantity: status === 'COMPLETE' ? 3 : 1}}),
    });
    assert.equal(cancelResultMessage(await signedInApi(fetcher).cancelOrder(7, account)), `주문 #7 · ${message}`);
    assert.equal(calls.at(-1).headers.Authorization, 'Bearer jwt-1');
    assert.equal(calls.at(-1).headers['X-Expected-User-Id'], '1');
  }
});

test('주문 취소 409와 503은 서버 안내를 유지하고 메시지가 없으면 중립적으로 안내한다', async () => {
  for (const [status, message, expected] of [
    [409, '엔진 접수 또는 취소 처리가 아직 끝나지 않은 주문입니다.'],
    [503, '체결 엔진에 연결되지 않았습니다.'],
    [409, undefined, '지금 처리할 수 없는 요청이에요.'],
    [503, undefined, '요청을 처리하지 못했어요. (503)'],
  ]) {
    const {fetcher} = fakeServer({'DELETE /orders/7': () => ({status, body: {message}})});
    await assert.rejects(signedInApi(fetcher).cancelOrder(7, account), {status, message: expected ?? message});
  }
});

test('다른 탭이 다른 계정으로 로그인하면 기존 회원으로 주문을 보내지 않는다', async () => {
  let owner = account;
  const {fetcher, calls} = fakeServer({
    'GET /users/me': () => me(owner),
    'POST /orders': () => ({status: 201, body: placedOrder}),
  });
  const tokenStore = createMemoryTokenStore(tokenOf(account));
  const api = signedInApi(fetcher, {tokenStore});
  const session = await api.fetchSession(account);
  tokenStore.set(tokenOf(otherAccount)); owner = otherAccount;

  await assert.rejects(api.createOrder(intent, session), {code: 'USER_MISMATCH'});
  await assert.rejects(api.fetchSession(account), {code: 'USER_MISMATCH'});
  assert.deepEqual(calls.map(({method, path}) => `${method} ${path}`), ['GET /users/me', 'GET /users/me']);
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
  const {fetcher, calls} = fakeServer({'GET /users/me': () => me(account)});
  const api = signedInApi(fetcher, {isCurrentSession});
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
  const {fetcher} = fakeServer({'POST /orders': () => ({status: 409, body: {code: 'USER_MISMATCH'}})});
  await assert.rejects(signedInApi(fetcher).createOrder(intent, account),
    {code: 'USER_MISMATCH', message: '로그인 세션이 바뀌었어요. 다시 로그인해 주세요.'});
});

test('토큰이 없거나 회원 정보가 빠진 응답·세션으로는 주문을 보내지 않는다', async () => {
  const {fetcher, calls} = fakeServer({'GET /users/me': () => ({body: {email: account.email}})});
  const api = signedInApi(fetcher);
  const saved = {email: account.email};
  await assert.rejects(api.fetchSession(saved), {message: '서버에서 로그인 계정을 확인하지 못했어요.'});
  await assert.rejects(api.createOrder(intent, saved), {code: 'USER_MISMATCH'});
  await assert.rejects(api.createOrder({...intent, key: ''}, account), {message: '주문 재시도 키를 확인하지 못했어요.'});
  const anonymous = createVstockApi(createApiClient({fetcher}));
  await assert.rejects(anonymous.fetchSession(account), {status: 401});
  await assert.rejects(anonymous.createOrder(intent, account), {status: 401});
  assert.deepEqual(calls.map(({method, path}) => `${method} ${path}`), ['GET /users/me']);
});

test('주문 전송 뒤 타임아웃, 서버 오류, 회원이 다른 응답은 접수 여부를 확정하지 않는다', async () => {
  let response;
  const {fetcher} = fakeServer({'POST /orders': () => response});
  const api = signedInApi(fetcher);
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
  const {fetcher} = fakeServer({'POST /orders': () => ({status: 503, body: {message}})});
  await assert.rejects(signedInApi(fetcher).createOrder(intent, account), {status: 503, message});
});

test('로그아웃은 서버를 호출하지 않고 이 회원의 토큰만 지운다', async () => {
  const {fetcher, calls} = fakeServer({});
  const tokenStore = createMemoryTokenStore(tokenOf(otherAccount));
  const api = signedInApi(fetcher, {tokenStore});
  await assert.rejects(api.logout(account), {code: 'USER_MISMATCH'});
  assert.equal(tokenStore.get().userId, otherAccount.userId, '다른 탭에서 로그인한 계정의 토큰은 남긴다');
  await api.logout(otherAccount);
  assert.equal(tokenStore.get(), null);
  assert.equal(calls.length, 0);
});

test('토큰은 Web Storage에 저장해 다시 열어도 쓰고, 깨진 값은 로그인되지 않은 것으로 본다', () => {
  const values = new Map();
  const storage = {getItem: key => values.get(key) ?? null, setItem: (key, value) => values.set(key, value), removeItem: key => values.delete(key)};
  const store = createStorageTokenStore(storage);
  store.set(tokenOf(account));
  assert.deepEqual(createApiClient({tokenStore: createStorageTokenStore(storage)}).currentToken(), tokenOf(account));
  values.set(TOKEN_KEY, '{broken');
  assert.equal(createApiClient({tokenStore: store}).currentToken(), null);
  assert.equal(createStorageTokenStore({getItem() { throw new Error('blocked'); }}).get(), null);
});

test('서버 저장 뒤 응답 본문이 끊기면 다시 열어도 같은 주문과 키로 결과를 확인한다', async () => {
  const saved = new Map();
  const storage = {getItem: key => saved.get(key), setItem: (key, value) => saved.set(key, value), removeItem: key => saved.delete(key)};
  const orders = new Map();
  const calls = [];
  const fetcher = async (_path, {headers, body}) => {
    const key = headers['Idempotency-Key'];
    calls.push({key, body});
    if (orders.has(key)) return Response.json(orders.get(key), {status: 201});
    orders.set(key, placedOrder);
    return {status: 201, ok: true, text: async () => { throw new Error('응답 연결 끊김'); }};
  };
  const placedIntent = {...intent, key: randomId()};
  savePendingOrder(storage, account, placedIntent);
  const api = signedInApi(fetcher);
  await assert.rejects(api.createOrder(placedIntent, account), {code: 'ORDER_RESULT_UNKNOWN', message: '처리 결과 확인 중'});
  assert.equal(loadPendingOrder(storage, otherAccount), null);

  const restoredApi = signedInApi(fetcher);
  const result = await restoredApi.createOrder(loadPendingOrder(storage, account), account);
  assert.equal(result.id, 7);
  assert.equal(orders.size, 1);
  assert.deepEqual(calls, [calls[0], calls[0]]);
  assert.equal(calls[1].key, placedIntent.key);
  savePendingOrder(storage, account, null);
  assert.equal(loadPendingOrder(storage, account), null);
});

test('종목·차트 같은 공개 조회에는 토큰을 싣지 않는다', async () => {
  const {fetcher, calls} = fakeServer({'GET /stocks/1': () => ({body: {stockId: 1, name: '브이스톡', sector: 'IT', currentPrice: 10000}})});
  await signedInApi(fetcher).fetchStock(1);
  assert.equal(calls.at(-1).headers.Authorization, undefined);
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
    'GET /users/me/orders': () => ({body: {orders: [summary], nextCursor: 11}}),
  });
  const api = signedInApi(fetcher);
  const page = await api.fetchMyOrders({status: ['PENDING', 'REJECTED'], cursor: 20, size: 50}, account);
  const call = calls.at(-1);
  assert.equal(call.path, '/users/me/orders?size=50&status=PENDING%2CREJECTED&cursor=20');
  assert.equal(call.method, 'GET');
  assert.equal(call.headers['X-Expected-User-Id'], '1');
  assert.equal(call.headers.Authorization, 'Bearer jwt-1');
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
  const {fetcher, calls} = fakeServer({
    'GET /users/me/orders': () => ({body: {orders: [], nextCursor: null}}),
  });
  const tokenStore = createMemoryTokenStore(tokenOf(otherAccount));
  const api = signedInApi(fetcher, {tokenStore});
  await assert.rejects(api.fetchMyOrders({}, account), {code: 'USER_MISMATCH'});
  tokenStore.remove();
  await assert.rejects(api.fetchMyOrders({}, account), {status: 401});
  assert.equal(calls.filter(c => c.path.startsWith('/users/me/orders')).length, 0);
});

test('주문 목록 응답이 온 사이 다른 탭에서 계정이 바뀌면 응답을 버린다', async () => {
  let current = true;
  const {fetcher} = fakeServer({
    'GET /users/me/orders': () => { current = false; return {body: {orders: [summary], nextCursor: null}}; },
  });
  const api = signedInApi(fetcher, {isCurrentSession: () => current});
  await assert.rejects(api.fetchMyOrders({}, account), {code: 'USER_MISMATCH'});
});

test('서버에 주문 목록 API가 없으면 404를 그대로 알리고, 형식이 다른 응답은 거절한다', async () => {
  let route = null;
  const {fetcher} = fakeServer({
    'GET /users/me/orders': () => route,
  });
  const api = signedInApi(fetcher);
  route = {status: 404};
  await assert.rejects(api.fetchMyOrders({}, account), {status: 404});
  route = {body: {orders: [{...summary, orderId: 'x'}], nextCursor: null}};
  await assert.rejects(api.fetchMyOrders({}, account), /주문 내역 응답/);
});

test('주문별 체결 목록을 받아 시각·가격·수량으로 바꾼다', async () => {
  const {fetcher, calls} = fakeServer({
    'GET /users/me/orders/12/trades': () => ({body: {orderId: 12, trades: [
      {tradeId: 301, price: 10250, quantity: 3, executedAt: '2026-12-08T09:01:02.120'},
      {tradeId: 302, price: 10260, quantity: 4, executedAt: '2026-12-08T09:01:02.120'},
    ]}}),
  });
  const api = signedInApi(fetcher);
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
