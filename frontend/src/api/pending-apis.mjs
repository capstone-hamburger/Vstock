// 화면에 필요하지만 백엔드에 아직 없는 API. 준비 상태 표시와 README의 요청 목록이 이 값을 함께 쓴다.
export const pendingApis = {
  orders: {method: 'GET', path: '/users/me/orders', purpose: '내 주문 목록·체결 수량·평균 체결가 (서버가 404면 준비 중으로 표시)'},
  orderTrades: {method: 'GET', path: '/users/me/orders/{orderId}/trades', purpose: '주문별 체결 목록'},
  competitions: {method: 'GET', path: '/competitions', purpose: '투자 대회와 순위'},
  news: {method: 'GET', path: '/news', purpose: '시장 뉴스'},
};
