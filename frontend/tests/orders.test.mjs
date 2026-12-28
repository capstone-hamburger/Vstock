import test from 'node:test';
import assert from 'node:assert/strict';
import {canCancel, isOpen, orderStatus, upsertOrder, validOrder} from '../src/lib/orders.mjs';

const order = (status, quantity, filled) => ({id: 1, status, quantity, filled, remaining: quantity - filled});

test('서버 주문 상태를 화면 문구로 바꾼다', () => {
  assert.equal(orderStatus(order('PENDING', 5, 0)), '미체결');
  assert.equal(orderStatus(order('PENDING', 5, 2)), '부분 체결');
  assert.equal(orderStatus(order('COMPLETE', 5, 5)), '체결 완료');
  assert.equal(orderStatus(order('CANCELED', 5, 0)), '취소 완료');
  assert.equal(orderStatus(order('CANCELED', 5, 2)), '일부 체결 · 잔여 취소');
  assert.equal(orderStatus(order('REJECTED', 5, 0)), '주문 거부');
  assert.equal(orderStatus({...order('REJECTED', 5, 2), remaining: 0}), '일부 체결 · 잔여 거부');
  assert.equal(isOpen(order('CANCELED', 5, 0)), false);
});

test('서버가 cancelable=false로 준 미체결 주문은 취소할 수 없다', () => {
  assert.equal(canCancel({...order('PENDING', 5, 0), cancelable: true}), true);
  assert.equal(canCancel({...order('PENDING', 5, 0), cancelable: false}), false);
  assert.equal(canCancel({...order('PENDING', 5, 0), cancelable: null}), true, '주문·취소 응답에는 값이 없어 미체결이면 허용');
  assert.equal(canCancel({...order('COMPLETE', 5, 5), cancelable: true}), false);
});

test('주문 입력은 양의 정수 가격·수량만 허용한다', () => {
  assert.equal(validOrder({quantity: 1, price: 1}), true);
  assert.equal(validOrder({quantity: 0, price: 1}), false);
  assert.equal(validOrder({quantity: 1.5, price: 1}), false);
  assert.equal(validOrder({quantity: 1, price: -3}), false);
});

test('같은 주문 ID는 최신 응답으로 교체하고 최신순으로 정렬한다', () => {
  const list = upsertOrder([{id: 1, status: 'PENDING'}, {id: 2, status: 'PENDING'}], {id: 1, status: 'CANCELED'});
  assert.deepEqual(list.map(o => [o.id, o.status]), [[2, 'PENDING'], [1, 'CANCELED']]);
});

test('주문 가격은 입력한 금액 이하의 가장 가까운 호가로 맞춘다', async () => {
  const {snapToTick, TICK_SIZE} = await import('../src/lib/orders.mjs');
  assert.equal(TICK_SIZE, 10);
  assert.equal(snapToTick(10025), 10020);
  assert.equal(snapToTick('10029'), 10020);
  assert.equal(snapToTick(10020), 10020);
  assert.equal(snapToTick(10020.9), 10020);
  assert.equal(snapToTick(7), 10);
  assert.equal(snapToTick(0), null);
  assert.equal(snapToTick(''), null);
  assert.equal(snapToTick('abc'), null);
});

test('+/− 버튼은 한 호가씩 움직이고 호가 사이 값은 가까운 호가로 간다', async () => {
  const {stepTick} = await import('../src/lib/orders.mjs');
  assert.equal(stepTick(10020, 1), 10030);
  assert.equal(stepTick(10020, -1), 10010);
  assert.equal(stepTick(10025, 1), 10030);
  assert.equal(stepTick(10025, -1), 10020);
  assert.equal(stepTick(10, -1), 10);
  assert.equal(stepTick('', 1), 10);
});

test('상·하한가는 서버처럼 기준가 ±30%를 호가 안쪽으로 맞춘다', async () => {
  const {priceLimits} = await import('../src/lib/orders.mjs');
  assert.deepEqual(priceLimits(10000), {lower: 7000, upper: 13000});
  assert.deepEqual(priceLimits(10260), {lower: 7190, upper: 13330});
  assert.deepEqual(priceLimits(9995), {lower: 7000, upper: 12990});
  assert.equal(priceLimits(null), null);
  assert.equal(priceLimits(0), null);
});

test('주문 가격은 호가로 내린 뒤 상·하한가 안으로 맞추고 이유를 알려 준다', async () => {
  const {adjustOrderPrice} = await import('../src/lib/orders.mjs');
  const limits = {lower: 7000, upper: 13000};
  assert.deepEqual(adjustOrderPrice(20000, limits), {price: 13000, reason: 'upper'});
  assert.deepEqual(adjustOrderPrice(13005, limits), {price: 13000, reason: 'tick'});
  assert.deepEqual(adjustOrderPrice(5000, limits), {price: 7000, reason: 'lower'});
  assert.deepEqual(adjustOrderPrice(10025, limits), {price: 10020, reason: 'tick'});
  assert.deepEqual(adjustOrderPrice(10020, limits), {price: 10020, reason: null});
  assert.deepEqual(adjustOrderPrice(20000, null), {price: 20000, reason: null});
  assert.deepEqual(adjustOrderPrice('', limits), {price: null, reason: null});
});
