// 주문 상태와 주문 입력 검증. 서버 OrderStatus는 PENDING(대기) · COMPLETE(체결) · CANCELED(취소)다.

export const isOpen = order => order.status === 'PENDING' && order.remaining > 0;

export function cancelResultMessage({id, status}) {
  if (status === 'CANCELED') return `주문 #${id} · 취소 완료`;
  if (status === 'PENDING') return `주문 #${id} · 취소 요청 접수, 확인 중`;
  if (status === 'COMPLETE') return `주문 #${id} · 이미 체결 완료`;
  return `주문 #${id} · 취소 결과를 확인하지 못했어요.`;
}

export function orderStatus(order) {
  if (isOpen(order)) return order.filled > 0 ? '부분 체결' : '미체결';
  if (order.status === 'COMPLETE' || order.filled >= order.quantity) return '체결 완료';
  if (order.status === 'CANCELED') return order.filled > 0 ? '일부 체결 · 잔여 취소' : '취소 완료';
  return order.status;
}

/** 서버 검증(@Positive, 금액 long 범위)과 같은 조건. 잔고·보유 수량은 서버가 409로 판단한다. */
export function validOrder({quantity, price}) {
  const q = Number(quantity), p = Number(price);
  return Number.isSafeInteger(q) && q > 0 && q <= 2147483647
    && Number.isSafeInteger(p) && p > 0 && Number.isSafeInteger(q * p);
}

/** 이 브라우저에서 접수한 주문을 최신 응답으로 갱신하고 최신순으로 정렬한다. */
export function upsertOrder(orders, order) {
  return [order, ...orders.filter(o => o.id !== order.id)].sort((a, b) => b.id - a.id);
}

const key = owner => `vstock-orders:${owner}`;

export function loadOrders(storage, session) {
  try {
    const saved = JSON.parse(storage?.getItem(key(session.userId)) ?? storage?.getItem(key(session.email)));
    return Array.isArray(saved) ? saved.filter(o => o && Number.isSafeInteger(o.id) && o.userId === session.userId) : [];
  } catch { return []; }
}

export function saveOrders(storage, session, orders) {
  try { storage?.setItem(key(session.userId), JSON.stringify(orders.slice(0, 100))); } catch { /* 저장소를 못 쓰면 메모리에만 둔다 */ }
}

const pendingKey = session => `vstock-pending-order:${session.userId}`;

export function loadPendingOrder(storage, session) {
  try {
    const intent = JSON.parse(storage?.getItem(pendingKey(session)));
    const order = intent?.order;
    return typeof intent?.key === 'string' && intent.key.trim() && order && validOrder(order)
      && Number.isSafeInteger(order.stockId) && order.stockId > 0 && ['buy', 'sell'].includes(order.side) ? intent : null;
  } catch { return null; }
}

export function savePendingOrder(storage, session, intent) {
  try {
    if (intent) storage?.setItem(pendingKey(session), JSON.stringify(intent));
    else storage?.removeItem(pendingKey(session));
  } catch { /* 저장소를 못 쓰면 메모리에만 둔다 */ }
}
