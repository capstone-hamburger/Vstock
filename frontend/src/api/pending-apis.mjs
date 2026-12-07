// 화면에 필요하지만 백엔드에 아직 없는 API. 준비 상태 표시와 README의 요청 목록이 이 값을 함께 쓴다.
export const pendingApis = {
  signup: {method: 'POST', path: '/auth/signup', purpose: '회원가입'},
  stockList: {method: 'GET', path: '/stocks', purpose: '종목 목록 (현재는 /stocks/{id}를 1번부터 차례로 조회)'},
  account: {method: 'GET', path: '/users/me/account', purpose: '잔고·예약금·평가액'},
  holdings: {method: 'GET', path: '/users/me/stocks', purpose: '보유 종목과 평균 매입가'},
  orders: {method: 'GET', path: '/users/me/orders', purpose: '내 주문 목록·체결 수량·평균 체결가 (서버가 404면 준비 중으로 표시)'},
  orderTrades: {method: 'GET', path: '/users/me/orders/{orderId}/trades', purpose: '주문별 체결 목록'},
  orderEvents: {method: 'SUB', path: '/user/queue/orders', purpose: '내 주문 체결·취소 알림'},
  orderbook: {method: 'SUB', path: '/topic/stocks/{id}/orderbook', purpose: '호가 데이터 (경로만 있고 발행 데이터 없음)'},
  equityHistory: {method: 'GET', path: '/users/me/equity-history', purpose: '일별 자산 기록'},
  competitions: {method: 'GET', path: '/competitions', purpose: '투자 대회와 순위'},
  news: {method: 'GET', path: '/news', purpose: '시장 뉴스'},
  company: {method: 'GET', path: '/stocks/{id}/profile', purpose: '기업 소개'},
};
