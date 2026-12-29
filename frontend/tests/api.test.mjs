import test from 'node:test';
import assert from 'node:assert/strict';
import {createApiClient, createMemoryTokenStore, createStorageTokenStore, TOKEN_KEY} from '../src/api/client.mjs';
import {createVstockApi, dailyStats, liveAccount, toAccount, toLeaderboardRow, toOrder, toStock} from '../src/api/vstock.mjs';
import {direction, pct} from '../src/lib/format.mjs';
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

test('종목 목록은 GET /stocks 한 번으로 받고 종목 코드와 기준가를 쓴다', async () => {
  const {fetcher, calls} = fakeServer({
    'GET /stocks': () => ({body: {stocks: [
      {stockId: 1, name: '브이스톡', symbol: 'VSTK', sector: 'IT', currentPrice: 10100, basePrice: 10000},
      {stockId: 2, name: '메디', symbol: null, sector: 'MEDICAL', currentPrice: 5000, basePrice: 5000},
    ]}}),
  });
  const stocks = await createVstockApi(createApiClient({fetcher})).fetchStocks();
  assert.equal(calls.length, 1);
  assert.deepEqual(stocks.map(s => [s.id, s.symbol, s.sector, s.previousClose]), [[1, 'VSTK', 'IT', 10000], [2, null, '의료', 5000]]);
  assert.equal(calls[0].headers.Authorization, undefined);
});

test('종목 목록 응답이 깨졌으면 오류다', async () => {
  const {fetcher} = fakeServer({'GET /stocks': () => ({body: {stocks: [{name: 'x'}]}})});
  await assert.rejects(createVstockApi(createApiClient({fetcher})).fetchStocks(), /종목 목록 응답/);
});

test('기준가가 있으면 일봉보다 기준가를 전일 종가로 쓴다', () => {
  const stock = toStock({stockId: 1, name: 'A', sector: 'IT', currentPrice: 110, basePrice: 95});
  const today = Date.parse('2026-12-01T00:00:00+09:00') / 1000;
  const stats = dailyStats(stock, [{time: today - 86400, open: 90, high: 101, low: 88, close: 100, volume: 5}],
    Date.parse('2026-12-01T05:00:00Z'));
  assert.equal(stats.previousClose, 95);
});

test('계좌 요약과 보유 종목을 함께 받아 하나의 계좌로 합친다', async () => {
  const {fetcher, calls} = fakeServer({
    'GET /users/me/account': () => ({body: {balance: 900000, reservedCash: 30000, availableCash: 870000, stockValuation: 110000,
      totalAsset: 1010000, investment: 1000000, profit: 10000, returnRate: 1.00}}),
    'GET /users/me/stocks': () => ({body: {stocks: [{stockId: 1, stockName: '브이스톡', quantity: 10, reservedQuantity: 3,
      availableQuantity: 7, averagePrice: 10000, currentPrice: 11000, purchaseAmount: 100000, valuation: 110000, profit: 10000, returnRate: 10.00}]}}),
  });
  const result = await signedInApi(fetcher).fetchAccount(account);
  assert.equal(result.availableCash, 870000);
  assert.equal(result.returnRate, 1);
  assert.deepEqual(result.holdings.map(h => [h.stockId, h.quantity, h.reserved, h.available]), [[1, 10, 3, 7]]);
  assert.ok(calls.every(call => call.headers.Authorization === 'Bearer jwt-1'));
});

test('계좌는 다른 계정의 토큰으로 조회하지 않는다', async () => {
  const {fetcher, calls} = fakeServer({});
  await assert.rejects(signedInApi(fetcher).fetchAccount(otherAccount), error => error.code === 'USER_MISMATCH');
  assert.equal(calls.length, 0);
});

test('계좌를 실시간 현재가로 다시 평가한다', () => {
  const base = toAccount({balance: 900000, reservedCash: 0, availableCash: 900000, stockValuation: 100000, totalAsset: 1000000,
    investment: 1000000, profit: 0, returnRate: 0}, [{stockId: 1, quantity: 10, reservedQuantity: 0, availableQuantity: 10,
    averagePrice: 10000, currentPrice: 10000, purchaseAmount: 100000, valuation: 100000, profit: 0, returnRate: 0}]);
  const live = liveAccount(base, [{id: 1, price: 12345}]);
  assert.equal(live.holdings[0].valuation, 123450);
  assert.equal(live.holdings[0].returnRate, 23.45);
  assert.equal(live.stockValuation, 123450);
  assert.equal(live.totalAsset, 1023450);
  assert.equal(live.returnRate, 2.35);
  assert.equal(liveAccount(base, []).totalAsset, 1000000);
  assert.equal(liveAccount(null), null);
});

test('미세 손실(-80원 / 1,000만 원)은 실시간 계산과 서버 0 응답 모두 -0.00%로 표시된다', () => {
  const base = toAccount({balance: 9_990_000, reservedCash: 0, availableCash: 9_990_000, stockValuation: 10_000, totalAsset: 10_000_000,
    investment: 10_000_000, profit: 0, returnRate: 0}, [{stockId: 1, quantity: 1, reservedQuantity: 0, availableQuantity: 1,
    averagePrice: 10_000, currentPrice: 10_000, purchaseAmount: 10_000, valuation: 10_000, profit: 0, returnRate: 0}]);
  const live = liveAccount(base, [{id: 1, price: 9_920}]);
  assert.equal(live.profit, -80);
  assert.ok(Object.is(live.returnRate, -0));
  assert.equal(pct(live.returnRate, live.profit), '-0.00%');

  const fromServer = toAccount({balance: 9_990_000, reservedCash: 0, availableCash: 9_990_000, stockValuation: 9_920, totalAsset: 9_999_920,
    investment: 10_000_000, profit: -80, returnRate: 0}, [{stockId: 1, quantity: 1, reservedQuantity: 0, availableQuantity: 1,
    averagePrice: 10_000_000, currentPrice: 9_999_920, purchaseAmount: 10_000_000, valuation: 9_999_920, profit: -80, returnRate: 0}]);
  assert.ok(Object.is(fromServer.returnRate, -0));
  assert.equal(pct(fromServer.returnRate), '-0.00%');
  assert.ok(Object.is(fromServer.holdings[0].returnRate, -0));
  assert.equal(pct(fromServer.holdings[0].returnRate), '-0.00%');

  assert.ok(Object.is(base.returnRate, 0));
  assert.equal(pct(base.returnRate, base.profit), '+0.00%');

  const lossRow = toLeaderboardRow({rank: 2, name: '손실', totalAsset: 9_999_920, baseAsset: 10_000_000, returnRate: 0, tradingDays: 1, me: false});
  assert.ok(Object.is(lossRow.returnPct, -0));
  assert.equal(pct(lossRow.returnPct), '-0.00%');
  assert.equal(direction(lossRow.returnPct), 'down');

  const flatRow = toLeaderboardRow({rank: 1, name: '본전', totalAsset: 10_000_000, baseAsset: 10_000_000, returnRate: 0, tradingDays: 1, me: false});
  assert.ok(Object.is(flatRow.returnPct, 0));
  assert.equal(pct(flatRow.returnPct), '+0.00%');
  assert.equal(direction(flatRow.returnPct), 'up');
});

test('호가·기업 소개·자산 기록을 받아 화면 형태로 바꾼다', async () => {
  const {fetcher} = fakeServer({
    'GET /stocks/1/orderbook': () => ({body: {stockId: 1, asks: [{price: 10010, quantity: 5}, {price: 'x'}], bids: [{price: 9990, quantity: 3}]}}),
    'GET /stocks/1/profile': () => ({body: {stockId: 1, name: '브이스톡', symbol: 'VSTK', sector: 'IT', sectorName: 'IT', description: '  '}}),
    'GET /users/me/equity-history': () => ({body: {history: [{date: '2026-12-26', balance: 1, stockValuation: 2, totalAsset: 3,
      investment: 3, profit: 0, returnRate: 0.00}]}}),
  });
  const vstock = signedInApi(fetcher);
  assert.deepEqual(await vstock.fetchOrderBook(1), {stockId: 1, asks: [{price: 10010, quantity: 5}], bids: [{price: 9990, quantity: 3}]});
  const company = await vstock.fetchCompany(1);
  assert.equal(company.symbol, 'VSTK');
  assert.equal(company.description, null);
  assert.deepEqual((await vstock.fetchEquityHistory({days: 30}, account)).map(p => [p.date, p.totalAsset]), [['2026-12-26', 3]]);
});

test('스트림 티켓은 로그인한 회원의 토큰으로 받는다', async () => {
  const {fetcher, calls} = fakeServer({'POST /users/me/stream-tickets': () => ({status: 201, body: {ticket: 'abc', expiresIn: 30}})});
  assert.equal(await signedInApi(fetcher).createStreamTicket(account), 'abc');
  assert.equal(calls[0].headers.Authorization, 'Bearer jwt-1');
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

test('대회 목록과 순위표를 화면 형태로 바꾸고 로그인했으면 토큰을 싣는다', async () => {
  const competition = {competitionId: 'MONTHLY-2026-12-01', period: 'MONTHLY', months: 1, label: '1개월 투자대회', status: 'ACTIVE',
    startDate: '2026-12-01', endDate: '2026-12-31', participantCount: 3};
  const {fetcher, calls} = fakeServer({
    'GET /competitions': () => ({body: {competitions: [competition]}}),
    'GET /competitions/MONTHLY-2026-12-01/leaderboard': () => ({body: {competition,
      entries: [{rank: 1, name: '나', totalAsset: 1010000, baseAsset: 1000000, returnRate: 1.0, tradingDays: 2, me: true},
        {rank: 2, name: '먼저 온 사람', totalAsset: 990000, baseAsset: 1000000, returnRate: -1.0, tradingDays: 20, me: false}],
      me: {rank: 1, name: '나', totalAsset: 1010000, baseAsset: 1000000, returnRate: 1.0, tradingDays: 2, me: true}}}),
  });
  const vstock = signedInApi(fetcher);
  assert.deepEqual(await vstock.fetchCompetitions(), [{id: 'MONTHLY-2026-12-01', months: 1, label: '1개월 투자대회', status: 'active',
    startDate: '2026-12-01', endDate: '2026-12-31', participantCount: 3}]);
  assert.equal(calls[0].headers.Authorization, undefined);
  const board = await vstock.fetchLeaderboard('MONTHLY-2026-12-01', {}, account);
  assert.ok(!calls[1].path.includes('cohort'));
  assert.equal(calls[1].headers.Authorization, 'Bearer jwt-1');
  assert.deepEqual(board.rows.map(r => [r.rank, r.name, r.returnPct, r.equity, r.days, r.isUser]),
    [[1, '나', 1, 1010000, 2, true], [2, '먼저 온 사람', -1, 990000, 20, false]]);
  assert.equal(board.me.rank, 1);
  assert.equal('cohort' in board.rows[0], false);
  await vstock.fetchLeaderboard('MONTHLY-2026-12-01', {}, null);
  assert.equal(calls[2].headers.Authorization, undefined);
});

test('장 시간 연장은 로그인한 회원의 토큰으로 바꾼다', async () => {
  const extendedHours = {extended: true, openTime: '04:00', closeTime: '23:59'};
  const {fetcher, calls} = fakeServer({
    'GET /stocks/market-hours': () => ({body: {extended: false, openTime: '09:00', closeTime: '17:00'}}),
    'PUT /stocks/market-hours': () => ({body: extendedHours}),
  });
  const api = signedInApi(fetcher);
  assert.equal((await api.fetchMarketHours()).extended, false);
  assert.equal(calls[0].headers.Authorization, undefined);
  assert.deepEqual(await api.updateMarketHours(true, account), extendedHours);
  assert.equal(calls[1].headers.Authorization, 'Bearer jwt-1');
  assert.deepEqual(JSON.parse(calls[1].body), {extended: true});
});

test('뉴스 목록은 섹터와 페이지를 넘기고 시장 전체 뉴스는 시장 전체로 표시한다', async () => {
  const {fetcher, calls} = fakeServer({
    'GET /events': () => ({body: {events: [
      {eventId: 2, category: 'RATE_CHANGE', title: '기준금리 인상', affectedSector: null, intensity: 2, publishedAt: '2027-01-04T09:00:00'},
      {eventId: 1, category: 'POLICY', title: '정부, 디지털 산업 지원', affectedSector: 'IT', intensity: 9, publishedAt: '2027-01-01T09:00:00'},
    ], page: 0, size: 20, totalCount: 21, hasNext: true}}),
  });
  const vstock = createVstockApi(createApiClient({fetcher, tokenStore: createMemoryTokenStore()}));

  const all = await vstock.fetchNews();
  assert.ok(calls[0].path.startsWith('/events?') && !calls[0].path.includes('sector='));
  assert.equal(calls[0].headers.Authorization, undefined);
  assert.equal(all.hasNext, true);
  assert.deepEqual(all.items.map(n => [n.id, n.categoryLabel, n.sector, n.sectorCode, n.intensity, n.body]),
    [[2, '금리', '시장 전체', null, 2, null], [1, '정책', 'IT', 'IT', 5, null]]);

  await vstock.fetchNews({sector: 'MEDICAL', page: 1});
  const query = new URLSearchParams(calls[1].path.split('?')[1]);
  assert.equal(query.get('sector'), 'MEDICAL');
  assert.equal(query.get('page'), '1');

  await vstock.fetchNews({from: '2027-01-04T09:00:00', size: 100});
  const range = new URLSearchParams(calls[2].path.split('?')[1]);
  assert.equal(range.get('from'), '2027-01-04T09:00:00');
  assert.equal(range.get('to'), null);
  assert.equal(range.get('size'), '100');
});

test('뉴스 상세는 본문과 진행 상태를 받고, 형식이 다르면 오류다', async () => {
  const {fetcher} = fakeServer({
    'GET /events/1': () => ({body: {eventId: 1, dependencyType: 'INDEPENDENT', category: 'PANDEMIC', title: '감염병 확산',
      body: '보건 당국이 경계 단계를 올렸다.', affectedSector: 'MEDICAL', intensity: 4, durationDays: 10,
      publishedAt: '2027-02-01T09:00:00', status: 'EXPIRED'}}),
    'GET /events': () => ({body: {events: [{title: 'id 없음'}]}}),
  });
  const vstock = createVstockApi(createApiClient({fetcher, tokenStore: createMemoryTokenStore()}));

  const news = await vstock.fetchNewsDetail(1);
  assert.deepEqual([news.categoryLabel, news.sector, news.body, news.durationDays, news.ongoing],
    ['감염병', '의료', '보건 당국이 경계 단계를 올렸다.', 10, false]);
  await assert.rejects(vstock.fetchNewsDetail(3), error => error.status === 404);
  await assert.rejects(vstock.fetchNews(), /뉴스 목록 응답을 읽지 못했어요/);
});

test('내 알림을 받고 읽은 알림까지 지운다', async () => {
  const {fetcher, calls} = fakeServer({
    'GET /users/me/notifications': () => ({body: {notifications: [
      {notificationId: 9, type: 'NEWS', title: '새 뉴스 · 기술 변화 · IT', message: '브이스톡 신기술', targetId: 70, stockId: null, createdAt: '2026-12-30T10:00:00'},
      {notificationId: 8, type: 'TRADE', title: '브이스톡 매수 체결', message: '10주 · 10,780원', targetId: 55, stockId: 1, createdAt: '2026-12-30T09:59:00'}],
      unreadCount: 2}}),
    'DELETE /users/me/notifications': () => ({status: 204}),
  });
  const vstock = signedInApi(fetcher);
  const list = await vstock.fetchNotifications(account);
  assert.equal(calls[0].headers.Authorization, 'Bearer jwt-1');
  assert.deepEqual(list.items.map(item => [item.id, item.type, item.title]), [[9, 'news', '새 뉴스 · 기술 변화 · IT'], [8, 'trade', '브이스톡 매수 체결']]);
  assert.equal(list.unread, 2);
  await vstock.clearNotifications(9, account);
  assert.equal(calls[1].method, 'DELETE');
  assert.equal(calls[1].path, '/users/me/notifications?upTo=9');
});
