// 상단 알림(뉴스 공개·내 주문 체결). 서버 목록(GET /users/me/notifications)과 SSE(notifications:{userId})를 합친다.

export const NOTIFICATION_LIMIT = 20;
export const emptyNotifications = Object.freeze({items: [], unread: 0});

const positiveId = value => Number.isSafeInteger(value) && value > 0;

/** 서버 알림 한 건 → 화면용. 읽을 수 없으면 null. */
export function toNotification(response) {
  if (!response || !positiveId(response.notificationId)) return null;
  return {
    id: response.notificationId,
    type: response.type === 'NEWS' ? 'news' : 'trade',
    title: String(response.title ?? ''),
    message: String(response.message ?? ''),
    targetId: positiveId(response.targetId) ? response.targetId : null,
    stockId: positiveId(response.stockId) ? response.stockId : null,
    createdAt: String(response.createdAt ?? ''),
  };
}

/** 목록 응답 → {items, unread}. unread는 20개를 넘을 수 있다. */
export function fromList(data) {
  const items = (Array.isArray(data?.notifications) ? data.notifications : []).map(toNotification).filter(Boolean)
    .sort((a, b) => b.id - a.id).slice(0, NOTIFICATION_LIMIT);
  const unread = Number.isSafeInteger(data?.unreadCount) && data.unreadCount >= items.length ? data.unreadCount : items.length;
  return {items, unread};
}

/** SSE로 받은 새 알림을 맨 위에 넣는다. 이미 있는 알림이면 그대로 둔다. */
export function addNotification(state, notification) {
  if (!notification || state.items.some(item => item.id === notification.id)) return state;
  const items = [notification, ...state.items].sort((a, b) => b.id - a.id).slice(0, NOTIFICATION_LIMIT);
  return {items, unread: state.unread + 1};
}

/** 읽은 알림(upTo 이하)을 지운 뒤의 상태. 읽는 사이에 온 알림은 남는다. */
export function clearUpTo(state, upTo) {
  const items = state.items.filter(item => item.id > upTo);
  const removed = state.items.length - items.length;
  return {items, unread: Math.max(items.length, state.unread - removed)};
}

/** 지금 보이는 알림 중 가장 큰 ID. 없으면 null. */
export function newestId(state) {
  return state.items.length ? Math.max(...state.items.map(item => item.id)) : null;
}
