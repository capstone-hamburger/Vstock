import test from 'node:test';
import assert from 'node:assert/strict';
import {addNotification, clearUpTo, emptyNotifications, fromList, newestId, toNotification} from '../src/lib/notifications.mjs';

const raw = (id, type = 'TRADE') => ({notificationId: id, type, title: `제목${id}`, message: `내용${id}`, targetId: id * 10, stockId: type === 'NEWS' ? null : 1, createdAt: '2026-12-30T10:00:05'});

test('서버 알림을 화면용으로 바꾸고 읽을 수 없는 항목은 버린다', () => {
  assert.deepEqual(toNotification(raw(3, 'NEWS')), {id: 3, type: 'news', title: '제목3', message: '내용3', targetId: 30, stockId: null, createdAt: '2026-12-30T10:00:05'});
  assert.equal(toNotification(raw(4)).type, 'trade');
  assert.equal(toNotification({notificationId: 0}), null);
  assert.equal(toNotification(null), null);
  const list = fromList({notifications: [raw(1), {bad: true}, raw(5)], unreadCount: 31});
  assert.deepEqual(list.items.map(item => item.id), [5, 1]);
  assert.equal(list.unread, 31);
  assert.equal(fromList({notifications: [raw(1)], unreadCount: -1}).unread, 1);
});

test('SSE로 온 알림은 맨 위에 쌓고 20개까지만 두며 같은 알림은 두 번 세지 않는다', () => {
  let state = emptyNotifications;
  for (let id = 1; id <= 22; id++) state = addNotification(state, toNotification(raw(id)));
  assert.equal(state.items.length, 20);
  assert.equal(state.items[0].id, 22);
  assert.equal(state.unread, 22);
  assert.equal(addNotification(state, toNotification(raw(22))), state);
  assert.equal(addNotification(state, null), state);
  assert.equal(newestId(state), 22);
  assert.equal(newestId(emptyNotifications), null);
});

test('읽은 알림까지만 지우고 읽는 사이에 온 알림은 남긴다', () => {
  let state = fromList({notifications: [raw(1), raw(2), raw(3)], unreadCount: 3});
  state = addNotification(state, toNotification(raw(4)));
  const cleared = clearUpTo(state, 3);
  assert.deepEqual(cleared.items.map(item => item.id), [4]);
  assert.equal(cleared.unread, 1);
  // 20개 밖에 남은 알림이 있으면 그만큼 개수가 남는다
  assert.equal(clearUpTo({items: state.items, unread: 30}, 4).unread, 26);
});
