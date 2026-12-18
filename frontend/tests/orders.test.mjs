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
