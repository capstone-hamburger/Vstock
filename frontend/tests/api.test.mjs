import test from 'node:test';
import assert from 'node:assert/strict';
import {createApiClient} from '../src/api/client.mjs';
import {createVstockApi, dailyStats, toOrder, toStock} from '../src/api/vstock.mjs';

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
    'GET /auth/csrf': () => ({body: {token: `t${++token}`, headerName: 'X-CSRF-TOKEN', parameterName: '_csrf'}}),
    'POST /auth/login': () => ({status: 204}),
    'POST /orders': () => ({status: 201, body: {orderId: 7, userId: 1, stockId: 1, type: 'BUY', status: 'PENDING', quantity: 3, filledQuantity: 0, price: 100, createdAt: '2026-12-01T10:00:00'}}),
  });
  const api = createVstockApi(createApiClient({fetcher}));
  await api.login('a@b.c', 'p&w=1');
  const login = calls.find(c => c.path === '/auth/login');
  assert.equal(login.headers['Content-Type'], 'application/x-www-form-urlencoded');
  assert.equal(login.headers['X-CSRF-TOKEN'], 't1');
  assert.equal(login.body, 'email=a%40b.c&password=p%26w%3D1');
  const order = await api.createOrder({stockId: 1, side: 'buy', quantity: 3, price: 100});
  assert.equal(calls.at(-1).headers['X-CSRF-TOKEN'], 't2', '로그인 뒤에는 새 토큰을 써야 한다');
  assert.deepEqual(JSON.parse(calls.at(-1).body), {stockId: 1, type: 'BUY', quantity: 3, price: 100});
  assert.equal(order.id, 7);
  assert.equal(order.remaining, 3);
});

test('403이면 CSRF 토큰을 한 번 다시 받아 재시도한다', async () => {
  let token = 0, attempts = 0;
  const {fetcher} = fakeServer({
    'GET /auth/csrf': () => ({body: {token: `t${++token}`, headerName: 'X-CSRF-TOKEN'}}),
    'DELETE /orders/5': init => (++attempts === 1 ? {status: 403} : {status: 200, body: {orderId: 5, userId: 1, stockId: 1, type: 'SELL', status: 'CANCELED', quantity: 2, filledQuantity: 1, price: 9, createdAt: null}}),
  });
  const api = createVstockApi(createApiClient({fetcher}));
  const order = await api.cancelOrder(5);
  assert.equal(attempts, 2);
  assert.equal(order.status, 'CANCELED');
  assert.equal(order.side, 'sell');
});

test('주문 409와 로그인 401은 사용자 문구로 바꾼다', async () => {
  const {fetcher} = fakeServer({
    'GET /auth/csrf': () => ({body: {token: 't', headerName: 'X-CSRF-TOKEN'}}),
    'POST /auth/login': () => ({status: 401}),
    'POST /orders': () => ({status: 409, body: {status: 409, error: 'Conflict'}}),
  });
  const api = createVstockApi(createApiClient({fetcher}));
  await assert.rejects(api.login('a@b.c', 'x'), {status: 401, message: '이메일 또는 비밀번호가 맞지 않아요.'});
  await assert.rejects(api.createOrder({stockId: 1, side: 'buy', quantity: 1, price: 1}), {status: 409, message: '주문 가능한 잔고가 부족해요.'});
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
